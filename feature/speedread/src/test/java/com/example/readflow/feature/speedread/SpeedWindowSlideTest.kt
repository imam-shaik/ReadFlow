package com.example.readflow.feature.speedread

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.SpeedTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The book is three import windows long - one three-token sentence each. */
private const val WINDOW_ONE = "One two three."
private const val WINDOW_TWO = "Four five six."
private const val WINDOW_THREE = "Seven eight nine."

/** Ceiling on [driveUntil]'s spins: virtual time they may advance in total. */
private const val DRIVE_MAX_SPINS = 500

/** Ceiling on [driveUntil]'s real time: background hops must finish inside it. */
private const val DRIVE_WALL_CLOCK_MS = 10_000

private val PAGE_0 = ReadingLocation.Pdf(page = 0)
private val PAGE_1 = ReadingLocation.Pdf(page = 1)
private val PAGE_2 = ReadingLocation.Pdf(page = 2)

/**
 * RP-119 (D11) - a long book is longer than one import window. Playback must
 * slide from the exhausted window into the engine's `next` slice and stop only
 * at the genuine end of the book, and a stop inside a later window must map
 * back to a reader position inside *that* window, not the first one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedWindowSlideTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: SlideFakeSession? = null
    private val store = ViewModelStore()

    /** The first token of every window the screen showed, in order. */
    private val trace = mutableListOf<String>()
    private var wordsLog: Job? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        settingsRepository = SettingsRepository(context)
        appScope = CoroutineScope(UnconfinedTestDispatcher())
            sessionRecorder = SessionRecorder(
                sessionDao = db.sessionDao(),
                dailyStatDao = db.dailyStatDao(),
                goalDao = db.goalDao(),
                appScope = appScope,
            )
        runBlocking { db.bookDao().insert(seedBook()) }
        trace.clear()
    }

    @After
    fun tearDown() {
        wordsLog?.cancel()
        wordsLog = null
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun playbackSlidesThroughEveryWindowAndStopsOnlyAtTheRealEnd() {
        val vm = readyViewModel()
        vm.setGrouping(1)
        assertEquals(
            "one window is loaded to start with",
            listOf("One", "two", "three."),
            vm.state.value.words,
        )
        watchWindows(vm)
        vm.play()
        finishCountdown()
        driveUntilDone(vm)

        assertEquals(
            "each window is fetched once, in order",
            listOf(PAGE_0, PAGE_1, PAGE_2),
            fake!!.windowRequests,
        )
        assertEquals(
            "every slice is fetched with the same window budget",
            List(3) { SpeedViewModel.SPEED_WINDOW_CHARS },
            fake!!.windowBudgets,
        )
        assertTrue("window two was on screen (trace=$trace)", trace.contains("Four"))
        assertTrue("window three was on screen (trace=$trace)", trace.contains("Seven"))
        assertEquals("the book ends on its last token", 2, vm.state.value.index)
    }

    @Test
    fun theStopPositionIsMappedAgainstTheWindowBeingRead() {
        val vm = readyViewModel()
        // Window one, token zero - the only flush so far, awaited, so the
        // "already persisted" marker really is 0 when the slide happens.
        runBlocking { vm.flushExitPositionNow() }
        assertEquals(listOf(PAGE_0 to 0), fake!!.afterTokens)

        vm.play()
        finishCountdown()
        // Token zero of window two: the same index as the stop above, in a
        // window whose base the marker has never seen.
        driveUntil("window two on screen at its first token", spinMs = 50) {
            vm.state.value.words.firstOrNull() == "Four" && vm.state.value.index == 0
        }
        vm.pause()
        runBlocking { vm.flushExitPositionNow() }

        assertTrue("window two was fetched", fake!!.windowRequests.contains(PAGE_1))
        assertTrue(
            "the stop maps from window two (calls=${fake!!.afterTokens})",
            fake!!.afterTokens.contains(PAGE_1 to 0),
        )
        assertFalse(
            "the book has not ended - only its second window is behind us",
            vm.state.value.done,
        )
    }

    @Test
    fun theWindowIsBudgetedInTokensNotCharacters() {
        assertEquals(
            "RP-119 budgets a slice in tokens: about two thousand",
            2_000,
            SpeedViewModel.SPEED_WINDOW_TOKENS,
        )
        assertEquals(
            "that budget is what the engine is asked for, in characters",
            12_000,
            SpeedViewModel.SPEED_WINDOW_CHARS,
        )
    }

    // ---- helpers ------------------------------------------------------------

    /** Log the window on screen until [tearDown] cancels the collector. */
    private fun watchWindows(vm: SpeedViewModel) {
        wordsLog = CoroutineScope(mainDispatcher).launch {
            vm.state.map { it.words.firstOrNull() }
                .distinctUntilChanged()
                .collect { if (it != null) trace += it }
        }
    }

    /**
     * Virtual time until [predicate] holds. Each spin advances a little and
     * runs what came due, so no state update can slip past a collector; a
     * small [spinMs] keeps a short-lived state (a freshly slid window's first
     * token) observable instead of stepping straight over it.
     */
    private fun driveUntil(
        what: String,
        spinMs: Long = 500,
        predicate: () -> Boolean,
    ) {
        // Two budgets: the virtual spins advance the scheduler, but sliding to
        // the next window hops to Dispatchers.Default, a real thread that only
        // makes progress while this loop yields to it - so spins alone can run
        // out before the work they are waiting for has landed.
        val wallClockDeadline = System.currentTimeMillis() + DRIVE_WALL_CLOCK_MS
        var spins = 0
        while (!predicate() &&
            spins < DRIVE_MAX_SPINS &&
            System.currentTimeMillis() < wallClockDeadline
        ) {
            mainDispatcher.scheduler.advanceTimeBy(spinMs)
            mainDispatcher.scheduler.runCurrent()
            Thread.sleep(1)
            spins++
        }
        assertTrue("never reached: $what", predicate())
    }

    private fun driveUntilDone(vm: SpeedViewModel) =
        driveUntil("the end of the book") { vm.state.value.done }

    /**
     * One countdown tick of virtual time. `advanceTimeBy` runs everything due
     * *strictly before* the new clock, so the task scheduled exactly on the
     * boundary still needs `runCurrent()` to fire.
     */
    private fun finishCountdown() {
        mainDispatcher.scheduler.advanceTimeBy(SpeedTiming.COUNTDOWN_TOTAL_MS)
        mainDispatcher.scheduler.runCurrent()
    }

    private fun readyViewModel(): SpeedViewModel {
        val vm = createViewModel()
        awaitWords(vm)
        vm.clockMs = { mainDispatcher.scheduler.currentTime }
        return vm
    }

    private fun createViewModel(): SpeedViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = SlideFakeSession(bookId, PAGE_0)
                return SpeedViewModel(
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                    bookRepository = bookRepository,
                    settingsRepository = settingsRepository,
                    annotationRepository = AnnotationRepository(db.annotationDao()),
                    engineFactory = DocumentEngineFactory { _, _ -> Result.success(fake!!) },
                    sessionRecorder = sessionRecorder,
                    appScope = appScope,
                ) as T
            }
        }
        return ViewModelProvider(store, factory)[SpeedViewModel::class.java]
    }

    private fun awaitWords(vm: SpeedViewModel, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (vm.state.value.words.isNotEmpty()) return
            Thread.sleep(25)
        }
        throw AssertionError("speed reader never loaded text: ${vm.state.value.message}")
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Long Book",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 100,
        totalWords = 25_000,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    /** Serves the three windows above, chained the way an engine chains them. */
    private class SlideFakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        private var location: ReadingLocation = start
        private val _progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 100, fraction = 0f),
        )

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        /** Every window base the speed screen asked for, in order. */
        val windowRequests = mutableListOf<ReadingLocation>()

        /** The character budget every one of those windows was fetched with. */
        val windowBudgets = mutableListOf<Int>()

        /** Every (window base, token index) the exit mapping was asked about. */
        val afterTokens = mutableListOf<Pair<ReadingLocation, Int>>()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow {
            windowRequests += from
            windowBudgets += maxChars
            return when (from) {
                PAGE_0 -> TextWindow(text = WINDOW_ONE, from = from, next = PAGE_1)
                PAGE_1 -> TextWindow(text = WINDOW_TWO, from = from, next = PAGE_2)
                else -> TextWindow(text = WINDOW_THREE, from = from, next = null)
            }
        }

        override suspend fun locationAfterTokens(
            from: ReadingLocation,
            tokensRead: Int,
        ): ReadingLocation? {
            afterTokens += from to tokensRead
            return from
        }

        override suspend fun renderRegion(
            page: Int,
            region: com.example.readflow.model.NormRect,
            scale: Float,
        ) = null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: com.example.readflow.document.HighlightStyle,
        ): Boolean = true

        override suspend fun removeHighlight(id: String) = Unit

        override fun close() = Unit
    }
}

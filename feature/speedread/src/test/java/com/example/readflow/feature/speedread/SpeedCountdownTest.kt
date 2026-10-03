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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

/**
 * RP-111 - the F11 3-2-1 countdown before play: a fresh start counts 3 → 2 → 1
 * through the pure [SpeedTiming.countdownTick] clock and only then runs
 * playback; pause/stop/skip and a resume after pause never re-arm it.
 *
 * The ViewModel's clock is pointed at the test scheduler, so the tick
 * boundaries are stepped with virtual time instead of sleeping three seconds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedCountdownTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: CountdownFakeSession? = null
    private val store = ViewModelStore()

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
    }

    @After
    fun tearDown() {
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- RP-111: the gate itself -------------------------------------------

    @Test
    fun play_startsAtThree_andMovesNoWordUntilTheGateEnds() {
        val vm = readyViewModel()

        vm.play()

        assertEquals("the gate must open on 3 (RP-111)", 3, vm.state.value.countdown)
        assertFalse("no word may move during the gate", vm.state.value.playing)
        assertEquals(0, vm.state.value.index)
    }

    @Test
    fun countdown_runsThreeTwoOne_thenStartsPlayback() {
        val vm = readyViewModel()

        vm.play()
        assertEquals(3, vm.state.value.countdown)

        advanceOneTick()
        assertEquals("tick 2 after one tick", 2, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)

        advanceOneTick()
        assertEquals("tick 1 after two ticks", 1, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)

        advanceOneTick()
        assertEquals("the gate retires itself", 0, vm.state.value.countdown)
        assertTrue("playback starts only after 3-2-1", vm.state.value.playing)
    }

    @Test
    fun togglePlay_duringTheGate_skipsStraightToPlayback() {
        val vm = readyViewModel()

        vm.play()
        assertEquals(3, vm.state.value.countdown)

        vm.togglePlay()

        assertEquals("the skipped gate must retire", 0, vm.state.value.countdown)
        assertTrue("a press during the gate starts playback now", vm.state.value.playing)
    }

    @Test
    fun pause_duringTheGate_cancelsItWithoutStartingPlayback() {
        val vm = readyViewModel()

        vm.play()
        vm.pause()
        assertEquals(0, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)

        // A cancelled gate must never fire playback later.
        finishCountdown()
        assertFalse("a cancelled gate cannot start playback (RP-111)", vm.state.value.playing)
        assertEquals(0, vm.state.value.countdown)
    }

    // ---- RP-111: when the gate must NOT run ---------------------------------

    @Test
    fun resumeAfterPause_playsImmediately_withoutCountingAgain() {
        val vm = readyViewModel()

        vm.play()
        finishCountdown()
        assertTrue(vm.state.value.playing)

        vm.pause()
        assertFalse(vm.state.value.playing)

        vm.play()
        assertEquals("a resume is not a fresh start (RP-111)", 0, vm.state.value.countdown)
        assertTrue(vm.state.value.playing)
    }

    @Test
    fun stop_thenPlay_countsAgain() {
        val vm = readyViewModel()

        vm.play()
        finishCountdown()
        vm.stop()
        assertFalse(vm.state.value.playing)

        vm.play()
        assertEquals("stopped sessions are fresh again (RP-111)", 3, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * One countdown tick of virtual time. `advanceTimeBy` runs everything due
     * *strictly before* the new clock, so the task scheduled exactly on the
     * boundary still needs `runCurrent()` to fire - without it the gate never
     * resumes and the test would assert a frozen clock.
     */
    private fun advanceOneTick() {
        mainDispatcher.scheduler.advanceTimeBy(SpeedTiming.COUNTDOWN_TICK_MS)
        mainDispatcher.scheduler.runCurrent()
    }

    /** Virtual time through the whole gate, landing with playback started. */
    private fun finishCountdown() {
        mainDispatcher.scheduler.advanceTimeBy(SpeedTiming.COUNTDOWN_TOTAL_MS)
        mainDispatcher.scheduler.runCurrent()
    }

    private fun readyViewModel(): SpeedViewModel {
        val vm = createViewModel()
        awaitWords(vm)
        // Virtual time drives both the delay and the countdown's clock, so the
        // pure countdownTick boundaries are what the test actually steps over.
        vm.clockMs = { mainDispatcher.scheduler.currentTime }
        return vm
    }

    private fun createViewModel(): SpeedViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = CountdownFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Countdown Book",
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

    /** Minimal N6-contract fake: enough for the countdown tests to load text. */
    private class CountdownFakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        private var location: ReadingLocation = start
        private val _progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 100, fraction = 0f),
        )

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = SAMPLE_TEXT, from = from, next = null)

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

        private companion object {
            const val SAMPLE_TEXT = "One two three four five six seven eight nine ten."
        }
    }
}

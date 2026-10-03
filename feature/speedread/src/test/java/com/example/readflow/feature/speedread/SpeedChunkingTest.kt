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

/** Three three-word sentences - a plain five-word chunk runs straight over them. */
private const val FIXTURE = "One two three. Four five six. Seven eight nine."

/** F11.3/F11.1 chunk size under test; `RsvpTimeline.chunkSize` passes it through. */
private const val GROUPING = 5

/**
 * RP-118 - F11.4 dynamic chunking: a displayed chunk is a phrase, so it stops
 * at a sentence instead of running through it. The scheduler takes its chunk
 * ends from the pure `SpeedTiming.chunkEnds` table (which is `groupTokens`
 * flattened for indexing), and this test watches the indexes the scheduler
 * actually displays.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedChunkingTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: ChunkFakeSession? = null
    private val store = ViewModelStore()

    /** Every (index, done) state the screen showed while playing, in order. */
    private val trace = mutableListOf<Pair<Int, Boolean>>()
    private var indexLog: Job? = null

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
        indexLog?.cancel()
        indexLog = null
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun playbackStartsEveryChunkAtASentenceBoundary() {
        val vm = readyViewModel()
        vm.setGrouping(GROUPING)
        val structured = SpeedTiming.tokenizeStructured(FIXTURE)
        // Fixture guard: without boundary-aware grouping the chunk 0..5 would
        // carry "three." and "Four five" together - the defect RP-118 names.
        assertTrue("the fixture must straddle a plain five-word chunk", structured[2].endsSentence)
        assertEquals(GROUPING, vm.state.value.grouping)

        watchIndex(vm)
        vm.play()
        finishCountdown()
        driveUntilDone(vm)

        assertEquals(
            "three-word sentences cut the five-word chunk short (trace=$trace)",
            listOf(0, 3, 6),
            chunkStarts(),
        )
        assertEquals("the scheduler parks on the final word", structured.lastIndex, vm.state.value.index)
        assertNoChunkStraddles(structured, chunkStarts())
    }

    @Test
    fun groupingOneShowsEveryTokenOnItsOwn() {
        val vm = readyViewModel()
        vm.setGrouping(1)
        watchIndex(vm)
        vm.play()
        finishCountdown()
        driveUntilDone(vm)

        val structured = SpeedTiming.tokenizeStructured(FIXTURE)
        assertEquals(structured.indices.toList(), chunkStarts())
        assertNoChunkStraddles(structured, chunkStarts())
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * Every chunk the scheduler showed must sit inside one sentence, clause or
     * paragraph and never exceed the grouping. The chunk that follows each
     * start is the next start (or, for the last one, the end of the window).
     */
    private fun assertNoChunkStraddles(tokens: List<SpeedTiming.Token>, starts: List<Int>) {
        assertTrue("playback must have shown a chunk", starts.isNotEmpty())
        starts.forEachIndexed { i, from ->
            val to = starts.getOrNull(i + 1) ?: tokens.size
            assertTrue("a chunk shows at least one token (start $from)", to > from)
            assertTrue("a chunk never exceeds the grouping ($from..$to)", to - from <= GROUPING)
            (from until to - 1).forEach { inside ->
                val boundary = tokens[inside].endsSentence ||
                    tokens[inside].endsParagraph ||
                    tokens[inside].endsClause
                assertFalse(
                    "token $inside ends a boundary but the chunk runs on to $to",
                    boundary,
                )
            }
        }
    }

    /**
     * The indexes playback *displayed*: every traced state with `done` still
     * false. The trailing park on the final word arrives with `done` true, so
     * it never masquerades as a chunk start - even when the last chunk is that
     * word on its own.
     */
    private fun chunkStarts(): List<Int> = trace.filterNot { it.second }.map { it.first }

    /** Log every distinct state until [tearDown] cancels the collector. */
    private fun watchIndex(vm: SpeedViewModel) {
        indexLog = CoroutineScope(mainDispatcher).launch {
            vm.state.map { it.index to it.done }.distinctUntilChanged().collect { trace += it }
        }
    }

    /**
     * Virtual time through the whole window. Each spin advances a little and
     * runs what came due, so no index update can slip past the logger.
     */
    private fun driveUntilDone(vm: SpeedViewModel) {
        var spins = 0
        while (!vm.state.value.done && spins < 500) {
            mainDispatcher.scheduler.advanceTimeBy(500)
            mainDispatcher.scheduler.runCurrent()
            spins++
        }
        assertTrue("playback must reach the end of the window", vm.state.value.done)
    }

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
                fake = ChunkFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Chunk Book",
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

    /** The fake serves the fixture window above: three three-word sentences. */
    private class ChunkFakeSession(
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
            TextWindow(text = FIXTURE, from = from, next = null)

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

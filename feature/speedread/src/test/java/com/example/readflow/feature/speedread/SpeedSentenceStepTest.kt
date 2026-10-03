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

/** Two sentences in paragraph 1, a blank line, then paragraph 2. */
private const val SENTENCE_PARAGRAPH = "One two three. Four five six.\n\nPara two here. End of it."

/**
 * RP-112 - F11's sentence/paragraph step controls, wired from the pure RP-040
 * boundary APIs:
 *
 * - `previousSentence` walks back one sentence at a a time and never leaves
 *   the window;
 * - `previousParagraph` lands on the start of the paragraph being read;
 * - a step pauses playback, so the deadline scheduler cannot overwrite the
 *   index it just set;
 * - and the structured tokenizer is display-neutral (the words on screen are
 *   still exactly `tokenize`'s tokens).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedSentenceStepTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: StepFakeSession? = null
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

    @Test
    fun wordsOnScreen_areExactlyWhatTheStringTokenizerProduces() {
        val vm = readyViewModel()

        assertEquals(
            "the structured tokenizer must be display-neutral (RP-112)",
            SpeedTiming.tokenize(SENTENCE_PARAGRAPH),
            vm.state.value.words,
        )
    }

    @Test
    fun previousSentence_walksBackOneSentenceAtATime() {
        val vm = readyViewModel()

        // Index 8 sits in the third sentence ("Para two here.").
        repeat(8) { vm.nextWord() }
        assertEquals(8, vm.state.value.index)

        vm.previousSentence()
        assertEquals("back to the start of sentence 2", 3, vm.state.value.index)

        vm.previousSentence()
        assertEquals("and then sentence 1", 0, vm.state.value.index)
    }

    @Test
    fun previousSentence_atTheWindowStart_staysPut() {
        val vm = readyViewModel()

        vm.previousSentence()

        assertEquals("stepping back at the top never leaves the text", 0, vm.state.value.index)
    }

    @Test
    fun previousParagraph_landsOnTheParagraphBeingRead() {
        val vm = readyViewModel()

        // Index 9 is inside paragraph 2; the step rewinds to its first word.
        repeat(9) { vm.nextWord() }
        val paragraphStart = vm.state.value.words.indexOf("Para")
        assertEquals("fixture must contain the paragraph start word", 6, paragraphStart)

        vm.previousParagraph()
        assertEquals("paragraph-back lands on the paragraph start", paragraphStart, vm.state.value.index)

        vm.previousParagraph()
        assertEquals("already at the start - no further move", paragraphStart, vm.state.value.index)
    }

    @Test
    fun previousParagraph_insideTheFirstParagraph_rewindsToZero() {
        val vm = readyViewModel()

        repeat(4) { vm.nextWord() }
        vm.previousParagraph()

        assertEquals(0, vm.state.value.index)
    }

    @Test
    fun step_pausesPlayback_soTheSchedulerCannotOverwriteTheIndex() {
        val vm = readyViewModel()

        vm.play()
        finishCountdown()
        assertTrue("the gate must have started playback", vm.state.value.playing)

        vm.previousSentence()

        assertFalse("a step is a pause-worthy manual control (RP-112)", vm.state.value.playing)
        assertEquals(0, vm.state.value.index)
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * One countdown tick of virtual time. `advanceTimeBy` runs everything due
     * *strictly before* the new clock, so the task scheduled exactly on the
     * boundary still needs `runCurrent()` to fire.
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
        vm.clockMs = { mainDispatcher.scheduler.currentTime }
        return vm
    }

    private fun createViewModel(): SpeedViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = StepFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Step Book",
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

    /** The fake serves the fixture window above, with a paragraph break. */
    private class StepFakeSession(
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
            TextWindow(text = SENTENCE_PARAGRAPH, from = from, next = null)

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

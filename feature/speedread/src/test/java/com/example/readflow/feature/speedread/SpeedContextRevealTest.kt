package com.example.readflow.feature.speedread

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-113 - F11's context reveal: long-press on the word area pauses playback
 * and shows the sentence being read plus one on each side
 * (`SpeedTiming.contextWindow`), Close keeps the reader paused, and Resume
 * continues - re-running the 3-2-1 gate only when nothing had played yet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedContextRevealTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: RevealFakeSession? = null
    private val store = ViewModelStore()

    /** What a reveal at index 0 shows: sentence 1 plus the one after it. */
    private val revealAtStart = "One two three. Four five six."

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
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

    // ---- RP-113: the gesture and the panel ---------------------------------

    @Test
    fun longPress_revealsTheSurroundingSentences_andPausesPlayback() {
        val vm = readyViewModel()
        vm.play()
        finishCountdown()
        assertTrue("playback must be running before the reveal", vm.state.value.playing)

        composeRule.setContent { SpeedReadingScreen(onBack = {}, viewModel = vm) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertEquals(
            "the reveal must show the surrounding sentences (RP-113)",
            revealAtStart,
            vm.state.value.revealedContext,
        )
        assertFalse("the reveal pauses playback", vm.state.value.playing)
        composeRule.onNodeWithText(revealAtStart).assertIsDisplayed()
    }

    @Test
    fun closeButton_hidesTheReveal_andKeepsTheReaderPaused() {
        val vm = readyViewModel()
        vm.play()
        finishCountdown()

        composeRule.setContent { SpeedReadingScreen(onBack = {}, viewModel = vm) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.speed_context_close))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(revealAtStart).assertDoesNotExist()
        assertNull("Close must hide the reveal (RP-113)", vm.state.value.revealedContext)
        assertFalse("Close does not resume on its own", vm.state.value.playing)
    }

    // ---- RP-113 / RP-111 interaction ---------------------------------------

    @Test
    fun resumeFromContext_afterPlaying_continuesWithoutCountingDownAgain() {
        val vm = readyViewModel()
        vm.play()
        finishCountdown()

        vm.toggleContextReveal()
        assertEquals(revealAtStart, vm.state.value.revealedContext)

        vm.resumeFromContext()

        assertNull(vm.state.value.revealedContext)
        assertTrue("Resume picks playback back up", vm.state.value.playing)
        assertEquals("a resume keeps the gate retired (RP-111)", 0, vm.state.value.countdown)
    }

    @Test
    fun resumeFromContext_beforeAnyPlayback_isAFreshStartAndCountsDown() {
        val vm = readyViewModel()

        vm.toggleContextReveal()
        assertEquals(revealAtStart, vm.state.value.revealedContext)

        vm.resumeFromContext()

        assertNull(vm.state.value.revealedContext)
        assertEquals("nothing has played yet, so the gate greets it", 3, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)
    }

    @Test
    fun toggleContextReveal_pressedTwice_closesTheReveal() {
        val vm = readyViewModel()

        vm.toggleContextReveal()
        assertEquals(revealAtStart, vm.state.value.revealedContext)

        vm.toggleContextReveal()

        assertNull("a second long-press closes the reveal", vm.state.value.revealedContext)
    }

    // ---- helpers ------------------------------------------------------------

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
                fake = RevealFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Reveal Book",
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

    /** Two sentences in paragraph 1, a blank line, then paragraph 2. */
    private class RevealFakeSession(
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
            TextWindow(text = REVEAL_FIXTURE, from = from, next = null)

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

    private companion object {
        const val REVEAL_FIXTURE = "One two three. Four five six.\n\nPara two here. End of it."
    }
}

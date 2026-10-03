package com.example.readflow.feature.speedread

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-117 - F11's controls and gestures: the ±10/±25 WPM steps the Controls
 * clause lists, and swipe ←/→ stepping a *sentence* rather than a word.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedGestureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: GestureFakeSession? = null
    private val store = ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadFlowDatabase::class.java,
        )
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(ApplicationProvider.getApplicationContext()),
        )
        settingsRepository = SettingsRepository(ApplicationProvider.getApplicationContext())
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

    // ---- RP-117: swipe ←/→ = sentence back/forward -------------------------

    @Test
    fun horizontalSwipe_stepsOneSentenceAtATime() {
        val vm = readyViewModel()
        setScreenContent(vm)
        // "One two three." is sentence 1 - a swipe must cross it in one move,
        // which a word step could never do (it would land on index 1).
        val sentenceTwoStart = 3

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals("swipe ← steps forward a sentence", sentenceTwoStart, vm.state.value.index)
        assertNoTapFollowedTheSwipe(vm)

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals("swipe → steps back a sentence", 0, vm.state.value.index)
    }

    @Test
    fun horizontalSwipe_atTheStartOfTheWindow_neverMovesBeforeIt() {
        val vm = readyViewModel()
        setScreenContent(vm)

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { swipeRight() }
        composeRule.waitForIdle()

        assertEquals(0, vm.state.value.index)
    }

    // ---- RP-117: swipe ↑/↓ = the ±25 WPM step ------------------------------

    @Test
    fun verticalSwipe_changesTheSpeedByTheCoarseStep() {
        val vm = readyViewModel()
        setScreenContent(vm)
        val start = vm.state.value.wpm

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        assertEquals("swipe ↑ raises the speed by 25", start + 25, vm.state.value.wpm)
        assertNoTapFollowedTheSwipe(vm)

        composeRule.onNodeWithTag(WORD_AREA_TAG).performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals("swipe ↓ lowers it again", start, vm.state.value.wpm)
    }

    // ---- RP-117: the ±10/±25 step buttons ----------------------------------

    @Test
    fun stepButtons_offerBothTheFineAndTheCoarseStep() {
        val vm = readyViewModel()
        setScreenContent(vm)
        val start = vm.state.value.wpm
        composeRule.onAllNodesWithText("-10 wpm").assertCountEquals(1)
        composeRule.onAllNodesWithText("+10 wpm").assertCountEquals(1)
        composeRule.onAllNodesWithText("-25 wpm").assertCountEquals(1)
        composeRule.onAllNodesWithText("+25 wpm").assertCountEquals(1)

        composeRule.onNodeWithText("-10 wpm").performClick()
        composeRule.waitForIdle()
        assertEquals(start - 10, vm.state.value.wpm)

        composeRule.onNodeWithText("+25 wpm").performClick()
        composeRule.waitForIdle()
        assertEquals(start + 15, vm.state.value.wpm)
    }

    /**
     * A swipe is a swipe: the tap detector must not also read it, or every
     * speed change would fire the tap too and start the 3-2-1 countdown.
     */
    private fun assertNoTapFollowedTheSwipe(vm: SpeedViewModel) {
        assertEquals("a swipe must not also start playback", 0, vm.state.value.countdown)
        assertFalse("a swipe must not also start playback", vm.state.value.playing)
    }

    // ---- helpers ------------------------------------------------------------

    private fun setScreenContent(vm: SpeedViewModel) {
        composeRule.setContent { SpeedReadingScreen(onBack = {}, viewModel = vm) }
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
                fake = GestureFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Gesture Book",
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

    private class GestureFakeSession(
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
            TextWindow(text = GESTURE_FIXTURE, from = from, next = null)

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
        /** Sentence 1 = "One two three.", sentence 2 = "Four five six.". */
        const val GESTURE_FIXTURE = "One two three. Four five six.\n\nPara two here. End of it."
    }
}

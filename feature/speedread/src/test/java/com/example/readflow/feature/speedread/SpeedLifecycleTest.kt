package com.example.readflow.feature.speedread

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-115 - F11's lifecycle rules: the reader pauses when the screen goes away
 * (background, screen off, interruption) and holds the display awake only while
 * words are actually streaming.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: LifecycleFakeSession? = null
    private val store = ViewModelStore()

    /** Stand-in for the screen's own lifecycle, driven straight from the test. */
    private val owner = TestLifecycleOwner()

    /** Stand-in for the composition's root view, so the flag can be read back. */
    private val hostView = View(ApplicationProvider.getApplicationContext())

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
        // A screen that has been created, started and resumed - the state the
        // composition is in while the reader is actually looking at it.
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    @After
    fun tearDown() {
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- RP-115: auto-pause -------------------------------------------------

    @Test
    fun backgroundingWhilePlaying_pausesPlayback() {
        val vm = readyViewModel()
        setScreenContent(vm)
        vm.play()
        finishCountdown()
        assertTrue("playback must be running first", vm.state.value.playing)
        val indexBefore = vm.state.value.index

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        composeRule.waitForIdle()

        assertFalse("backgrounding must stop the reader (F11)", vm.state.value.playing)
        assertEquals(
            "backgrounding pauses; it must not restart the window like Stop does",
            indexBefore,
            vm.state.value.index,
        )
    }

    @Test
    fun backgroundingDuringTheCountdown_cancelsTheGate() {
        val vm = readyViewModel()
        setScreenContent(vm)
        vm.play()
        assertEquals("the 3-2-1 gate is running", 3, vm.state.value.countdown)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        composeRule.waitForIdle()

        assertEquals("the gate is cancelled with it", 0, vm.state.value.countdown)
        assertFalse(vm.state.value.playing)
    }

    @Test
    fun returningToTheForeground_doesNotResumeOnItsOwn() {
        val vm = readyViewModel()
        setScreenContent(vm)
        vm.play()
        finishCountdown()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        composeRule.waitForIdle()
        assertFalse(vm.state.value.playing)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        composeRule.waitForIdle()

        assertFalse("the reader decides when to start again", vm.state.value.playing)
    }

    @Test
    fun backgroundingWhileIdle_leavesTheReaderQuiet() {
        val vm = readyViewModel()
        setScreenContent(vm)
        vm.nextWord()
        val index = vm.state.value.index

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        composeRule.waitForIdle()

        assertFalse(vm.state.value.playing)
        assertEquals("an idle session is not disturbed", index, vm.state.value.index)
    }

    // ---- RP-115: keep screen on --------------------------------------------

    @Test
    fun keepScreenOn_isHeldOnlyWhileWordsStream() {
        val vm = readyViewModel()
        setScreenContent(vm)
        composeRule.waitForIdle()
        assertFalse("nothing is playing yet", hostView.keepScreenOn)

        vm.play()
        finishCountdown()
        composeRule.waitForIdle()
        assertTrue("the display must not sleep mid-sentence", hostView.keepScreenOn)

        vm.pause()
        composeRule.waitForIdle()
        assertFalse("a paused reader is touching the screen", hostView.keepScreenOn)
    }

    // ---- helpers ------------------------------------------------------------

    private fun setScreenContent(vm: SpeedViewModel) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalView provides hostView,
            ) {
                SpeedReadingScreen(onBack = {}, viewModel = vm)
            }
        }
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
                fake = LifecycleFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Lifecycle Book",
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

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class LifecycleFakeSession(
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
            TextWindow(text = LIFECYCLE_FIXTURE, from = from, next = null)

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
        const val LIFECYCLE_FIXTURE = "One two three. Four five six.\n\nPara two here. End of it."
    }
}

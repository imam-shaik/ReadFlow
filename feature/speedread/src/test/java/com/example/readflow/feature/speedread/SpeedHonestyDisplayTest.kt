package com.example.readflow.feature.speedread

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.example.readflow.model.RsvpTimeline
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.example.readflow.feature.speedread.R as SpeedR

/**
 * RP-120 - F11's honesty rule (K8, spec 7.4) at the screen level: speed and
 * comprehension are shown *separately*, the effective speed is
 * `speed x comprehension %` from the pure `RsvpTimeline.effectiveWpm`, and an
 * unrated run never quotes an effective speed at all - which would claim 100 %
 * comprehension the reader never gave.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedHonestyDisplayTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: HonestyFakeSession? = null
    private val store = ViewModelStore()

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

    @Test
    fun anUnratedRunClaimsNoEffectiveSpeed() {
        val vm = readyViewModel()
        setScreenContent(vm)

        assertNull("nothing has rated comprehension yet", vm.state.value.comprehensionPercent)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_unrated))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_rate))
            .assertIsDisplayed()
        // The whole point: no number may stand in for a comprehension nobody gave.
        composeRule
            .onAllNodesWithText(string(SpeedR.string.speed_effective_wpm_format, 0).substringBefore(' '), substring = true)
            .assertCountEquals(0)
    }
    @Test
    fun ratingComprehensionShowsSpeedAndEffectiveWpmSeparately() {
        val vm = readyViewModel()
        // Park the speed away from every chip label so each "n wpm" belongs to
        // exactly one node - the preset chips reuse the same format string.
        vm.setWpm(333)
        setScreenContent(vm)
        vm.setComprehension(80)
        composeRule.waitForIdle()

        val effective = RsvpTimeline.effectiveWpm(333, 80)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_format, 80))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_effective_wpm_format, effective))
            .assertIsDisplayed()
        // The raw speed is still on its own, unchanged - both numbers, separate.
        composeRule
            .onAllNodesWithText(string(SpeedR.string.speed_wpm_format, 333))
            .assertCountEquals(1)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_unrated))
            .assertDoesNotExist()
    }

    @Test
    fun ratingFromTheDialogIsWhatTheScreenThenShows() {
        val vm = readyViewModel()
        setScreenContent(vm)

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_rate))
            .performClick()
        composeRule.waitForIdle()
        // The control lives inside the reading area, where a tap normally
        // toggles playback: pressing it opens the dialog and nothing else.
        assertFalse("the rate control must not start playback", vm.state.value.playing)
        assertEquals("no countdown may begin either", 0, vm.state.value.countdown)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertIsDisplayed()
        // The dialog quotes the effective speed live, at the value the reader
        // is about to save - the honesty number is never hidden behind a step.
        val preview = RsvpTimeline.effectiveWpm(vm.state.value.wpm, DEFAULT_COMPREHENSION_PERCENT)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_effective_wpm_format, preview))
            .assertIsDisplayed()

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_save))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(DEFAULT_COMPREHENSION_PERCENT, vm.state.value.comprehensionPercent)
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_format, DEFAULT_COMPREHENSION_PERCENT))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertDoesNotExist()
    }

    // ---- helpers ------------------------------------------------------------

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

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
                fake = HonestyFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Honesty Book",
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

    private class HonestyFakeSession(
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
            TextWindow(text = HONESTY_FIXTURE, from = from, next = null)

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
        const val HONESTY_FIXTURE = "One two three. Four five six."
    }
}

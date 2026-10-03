package com.example.readflow.feature.speedread

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-116 - F11's preset contract at the *screen* level: seven plain speed steps
 * (150/250/350/500/750/1000/1500) that move speed alone, and four readability
 * presets that move speed **and** words-per-chunk together. RP-051 proved the
 * model half; this proves the chips a reader actually taps are wired to it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedPresetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: PresetFakeSession? = null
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

    // ---- RP-116: what the screen offers ------------------------------------

    @Test
    fun screenOffersTheSevenSpecSpeedStepsAndFourReadabilityPresets() {
        val vm = readyViewModel()
        // Park the speed away from every chip label so each "n wpm" belongs to
        // exactly one node - the progress label otherwise repeats one of them.
        vm.setWpm(333)
        setScreenContent(vm)

        SPEED_STEPS.forEach { wpm ->
            composeRule.onAllNodesWithText(label(wpm)).assertCountEquals(1)
        }
        READABILITY.forEach { preset ->
            composeRule.onAllNodesWithText(preset.label).assertCountEquals(1)
        }
    }

    // ---- RP-116: what a tap does -------------------------------------------

    @Test
    fun aPlainSpeedStep_movesTheSpeedAndLeavesGroupingAlone() {
        val vm = readyViewModel()
        vm.setWpm(333)
        vm.setGrouping(3)
        setScreenContent(vm)

        composeRule.onNodeWithText(label(750)).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("the spec step lands on its own value", 750, vm.state.value.wpm)
        assertEquals(
            "F11.1 owns grouping - a speed step must not touch it",
            3,
            vm.state.value.grouping,
        )
    }

    @Test
    fun aReadabilityPreset_movesSpeedAndGroupingTogether() {
        val vm = readyViewModel()
        vm.setWpm(333)
        vm.setGrouping(2)
        setScreenContent(vm)

        READABILITY.forEach { preset ->
            composeRule.onNodeWithText(preset.label).performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(
                "${preset.label} lands on its own speed",
                preset.wpm,
                vm.state.value.wpm,
            )
            assertEquals(
                "${preset.label} carries its words-per-chunk half (F11.1)",
                preset.grouping,
                vm.state.value.grouping,
            )
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun label(wpm: Int) = "$wpm wpm"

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
                fake = PresetFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Preset Book",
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

    private class PresetFakeSession(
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
            TextWindow(text = PRESET_FIXTURE, from = from, next = null)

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
        const val PRESET_FIXTURE = "One two three. Four five six.\n\nPara two here. End of it."

        /** F11's Controls clause, in order. */
        val SPEED_STEPS = listOf(150, 250, 350, 500, 750, 1000, 1500)

        /** F11.1 readability presets: label, speed, words-per-chunk. */
        val READABILITY = listOf(
            Readability("Beginner", 300, 1),
            Readability("Intermediate", 450, 2),
            Readability("Advanced", 650, 3),
            Readability("Expert", 1100, 5),
        )

        data class Readability(val label: String, val wpm: Int, val grouping: Int)
    }
}

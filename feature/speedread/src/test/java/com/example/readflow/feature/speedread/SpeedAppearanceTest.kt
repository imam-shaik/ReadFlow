package com.example.readflow.feature.speedread

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
 * RP-122 (F11 appearance, spec `docs/BUILD_PLAN.md:335`): the speed display
 * must take its appearance from settings - theme, font, size, weight, ORP
 * colour, guide line and chunk width - instead of being a fixed screen. The
 * round trip is DataStore -> [SettingsRepository] -> [SpeedViewModel] state
 * -> layout, and it is asserted at both ends: the state carries what was
 * stored, and the layout obeys it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedAppearanceTest {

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
    private var fake: AppearanceFakeSession? = null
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
        // The DataStore outlives this class in the test JVM; leave every
        // appearance key at its default so the next class sees the same app.
        runBlocking { resetAppearance() }
    }

    @Test
    fun everyAppearanceOptionRoundTripsFromSettingsIntoTheState() = runBlocking {
        settingsRepository.setReaderTheme("SEPIA")
        settingsRepository.setTypeFontFamily("monospace")
        settingsRepository.setTypeFontSizePercent(130)
        settingsRepository.setSpeedFontWeight(SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD)
        settingsRepository.setSpeedDyslexiaFont(true)
        settingsRepository.setSpeedOrpColor(ORP_ACCENT_UNDER_TEST)
        settingsRepository.setSpeedGuideLines(false)
        settingsRepository.setSpeedChunkWidthPercent(50)

        val vm = createViewModel()
        awaitWords(vm)

        assertEquals(
            "every stored appearance option must reach the screen's state",
            SpeedAppearance(
                readerTheme = "SEPIA",
                fontFamily = "monospace",
                fontSizePercent = 130,
                fontWeight = SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD,
                dyslexiaFont = true,
                orpColor = ORP_ACCENT_UNDER_TEST,
                guideLines = false,
                chunkWidthPercent = 50,
            ),
            vm.state.value.appearance,
        )
    }

    @Test
    fun theStoredDefaultsAreWhatAnUntouchedScreenUses() = runBlocking {
        resetAppearance()

        val vm = createViewModel()
        awaitWords(vm)

        assertEquals(SpeedAppearance(), vm.state.value.appearance)
    }

    @Test
    fun theGuideLineIsDrawnAtFullWidthByDefault() {
        val vm = readyViewModel()
        setScreenContent(vm)

        composeRule.onNodeWithTag(GUIDE_TICK_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(WORD_AREA_TAG).assertWidthIsEqualTo(DEFAULT_WORD_AREA_WIDTH)
    }

    @Test
    fun guideLineOffAndHalfWidthReachTheLayout() {
        runBlocking {
            settingsRepository.setSpeedGuideLines(false)
            settingsRepository.setSpeedChunkWidthPercent(50)
        }

        val vm = readyViewModel()
        setScreenContent(vm)

        composeRule.onNodeWithTag(GUIDE_TICK_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(WORD_AREA_TAG).assertWidthIsEqualTo(HALF_WORD_AREA_WIDTH)
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun resetAppearance() {
        val defaults = SettingsRepository.AppSettings()
        settingsRepository.setReaderTheme(defaults.readerTheme)
        settingsRepository.setTypeFontFamily(defaults.typeFontFamily)
        settingsRepository.setTypeFontSizePercent(defaults.typeFontSizePercent)
        settingsRepository.setSpeedFontWeight(defaults.speedFontWeight)
        settingsRepository.setSpeedDyslexiaFont(defaults.speedDyslexiaFont)
        settingsRepository.setSpeedOrpColor(defaults.speedOrpColor)
        settingsRepository.setSpeedGuideLines(defaults.speedGuideLines)
        settingsRepository.setSpeedChunkWidthPercent(defaults.speedChunkWidthPercent)
    }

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
                fake = AppearanceFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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
        title = "Appearance Book",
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

    private class AppearanceFakeSession(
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
            TextWindow(text = APPEARANCE_FIXTURE, from = from, next = null)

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
        const val APPEARANCE_FIXTURE = "One two three. Four five six."

        /** A non-default accent, so the value cannot pass by coincidence. */
        const val ORP_ACCENT_UNDER_TEST = 0xFFFF5252.toInt()

        /**
         * RP-122 (F11 chunk width): the word box spans the reading column -
         * a 320 dp viewport minus the screen's 24 dp side padding - and half
         * the stored percentage of exactly that.
         */
        val DEFAULT_WORD_AREA_WIDTH = 272.dp
        val HALF_WORD_AREA_WIDTH = 136.dp
    }
}

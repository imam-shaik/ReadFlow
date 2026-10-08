package com.example.readflow.feature.reader

import android.content.Context
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.AnnotationJumpBus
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
import com.example.readflow.document.TypographyValues
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressMath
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 32 = a power of two, so i/32 is exact and derived pages land cleanly. */
private const val TOTAL_POSITIONS = 32

/**
 * RP-125 (WS-14.3): the reader used to freeze every non-typography setting at
 * `open()` and hardcode `volumeKeyTurn`. These tests flip settings on a live
 * DataStore while a book is open and require the Ready snapshot — and the
 * volume-key gate — to follow, with typography changes reaching the open
 * session without a reopen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderSettingsLiveTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    private var session: LiveSettingsFakeSession? = null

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
        annotationRepository = AnnotationRepository(db.annotationDao())
        settingsRepository = SettingsRepository(context)
        appScope = CoroutineScope(UnconfinedTestDispatcher())
        sessionRecorder = SessionRecorder(
            sessionDao = db.sessionDao(),
            dailyStatDao = db.dailyStatDao(),
            goalDao = db.goalDao(),
            appScope = appScope,
        )
    }

    @After
    fun tearDown() {
        // DataStore is process-wide in tests: restore the defaults this class
        // mutated so later test classes see the same starting settings.
        runBlocking {
            settingsRepository.setLeftHanded(false)
            settingsRepository.setVolumeKeyTurn(true)
            settingsRepository.setTypeFontSizePercent(null)
        }
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun settingsChange_whileReading_updatesTheReadySnapshot() {
        val vm = createViewModel()
        awaitReady(vm)
        assertFalse(
            "left-handed starts off",
            (vm.state.value as ReaderUiState.Ready).settings.leftHanded,
        )

        runBlocking { settingsRepository.setLeftHanded(true) }

        awaitCondition("the live setting must reach the open reader's snapshot") {
            (vm.state.value as? ReaderUiState.Ready)?.settings?.leftHanded == true
        }
    }

    @Test
    fun volumeKeyTurn_isStoredNotHardcoded_andGatesTheKey() {
        val vm = createViewModel()
        awaitReady(vm)
        assertTrue(
            "the default (on) must consume a turnable volume press",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )

        runBlocking { settingsRepository.setVolumeKeyTurn(false) }
        awaitCondition("the stored value must reach the snapshot") {
            (vm.state.value as? ReaderUiState.Ready)?.settings?.volumeKeyTurn == false
        }
        assertFalse(
            "with the setting off the key must stay with the system",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )

        runBlocking { settingsRepository.setVolumeKeyTurn(true) }
        awaitCondition("turning the setting back on must reach the snapshot") {
            (vm.state.value as? ReaderUiState.Ready)?.settings?.volumeKeyTurn == true
        }
        assertTrue(
            "the key must turn pages again",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )
    }

    @Test
    fun volumeKeyAutoRepeat_isIgnored() {
        val vm = createViewModel()
        awaitReady(vm)
        val repeat = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1, 0)
        assertFalse(
            "a held key's OS auto-repeat (repeatCount > 0) must not turn pages",
            vm.onKeyEvent(repeat),
        )
        assertTrue(
            "the first physical press still turns",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )
    }

    @Test
    fun typographyChange_reachesTheOpenSessionWithoutReopen() {
        val vm = createViewModel()
        awaitReady(vm)

        runBlocking { settingsRepository.setTypeFontSizePercent(150) }

        awaitCondition("the open session must receive the new typography") {
            engine().typographyApplied.any { it.fontSizePercent == 150 }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun engine(): LiveSettingsFakeSession =
        session ?: error("the engine session was never opened")

    private fun createViewModel(): ReaderViewModel {
        runBlocking { db.bookDao().insert(seedBook()) }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ ->
                    Result.success(
                        LiveSettingsFakeSession(bookId = bookId).also { session = it },
                    )
                },
                sessionRecorder = sessionRecorder,
                settingsRepository = settingsRepository,
                annotationJumpBus = AnnotationJumpBus(),
                fileStore = FileStore(ApplicationProvider.getApplicationContext<Context>()),
                appScope = appScope,
            ) as T
        }
        return ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    }

    private fun awaitReady(vm: ReaderViewModel, timeoutMs: Long = 5_000) {
        awaitCondition("reader never became Ready: ${vm.state.value}", timeoutMs) {
            vm.state.value is ReaderUiState.Ready
        }
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError(message)
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Live Settings",
        author = null,
        format = "EPUB",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.epub",
        readablePath = null,
        coverPath = null,
        totalPages = TOTAL_POSITIONS,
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

    /** N6 fake: reflow positions like NavigationFakeSession, plus typography recording. */
    private class LiveSettingsFakeSession(
        override val bookId: String,
    ) : DocumentSession {
        var closed: Boolean = false
        val typographyApplied = mutableListOf<TypographyValues>()

        private val positions = (0 until TOTAL_POSITIONS).map { index ->
            ReadingLocation.Reflow(
                locatorJson = """{"href":"chapter.xhtml#p$index"}""",
                position = index,
                totalProgression = index.toFloat() / TOTAL_POSITIONS,
            )
        }

        private var location: ReadingLocation = positions.first()

        private val _progress = MutableStateFlow(snapshotFor(location))

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
            _progress.value = snapshotFor(location)
        }

        override fun locationForPage(pageIndex: Int): ReadingLocation? = positions.getOrNull(pageIndex)

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "One two three four five.", from = from, next = null)

        override suspend fun renderRegion(page: Int, region: com.example.readflow.model.NormRect, scale: Float) = null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: com.example.readflow.document.HighlightStyle,
        ): Boolean = true

        override suspend fun removeHighlight(id: String) = Unit

        override fun applyTypography(values: TypographyValues) {
            typographyApplied += values
        }

        override fun close() {
            closed = true
        }

        private fun snapshotFor(location: ReadingLocation): ProgressSnapshot =
            ProgressMath.reflowSnapshot(
                position = (location as ReadingLocation.Reflow).position,
                totalProgression = location.totalProgression.toDouble(),
                totalPositions = TOTAL_POSITIONS,
            )
    }
}

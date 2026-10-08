package com.example.readflow.feature.reader

import android.content.Context
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.Mappers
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
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 32 = a power of two, so i/32 is exact and derived pages land cleanly. */
private const val TOTAL_POSITIONS = 32
private const val PDF_PAGES = 100
private const val SETTLE_MS = 150L

/**
 * RP-108 — the EPUB vs PDF navigation matrix. Before this, `step`, `goToPage`
 * and the volume keys cast `currentLocation()` to `ReadingLocation.Pdf`: an
 * EPUB jump fabricated a PDF page (silently ignored by the reflow engine) and
 * the volume key was consumed while turning nothing. Both formats must now
 * navigate, persist and be gated the same way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderFormatNavigationTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    private var session: NavigationFakeSession? = null
    private var bookmarksJob: Job? = null
    private var reflow: Boolean = false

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
        bookmarksJob?.cancel()
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- PDF (regression: the renderer-owned path must not change) ----------

    @Test
    fun pdf_goToPage_isAPdfPageTurn() {
        val vm = createViewModel(reflow = false)
        awaitReady(vm)

        vm.goToPage(42)
        awaitCondition("the renderer must be asked for page 41") {
            engine().visited.any { it is ReadingLocation.Pdf && it.page == 41 }
        }
        assertEquals(42, (vm.state.value as ReaderUiState.Ready).progress.currentPage)
    }

    @Test
    fun pdf_volumeKeyRefusesAtTheStartOfTheBook() {
        val vm = createViewModel(reflow = false)
        awaitReady(vm)

        assertFalse(
            "there is no page 0 to turn to, so the key must not be consumed",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)),
        )
    }

    // ---- EPUB (the fixes) ---------------------------------------------------

    @Test
    fun epub_goToPage_carriesALocatorNeverAPdfPage() {
        val vm = createViewModel(reflow = true)
        awaitReady(vm)

        vm.goToPage(3)
        awaitCondition("the engine must be asked for position 2") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 2 }
        }
        assertTrue(
            "a fabricated PDF page must never reach a reflow engine",
            engine().visited.none { it is ReadingLocation.Pdf },
        )
    }

    @Test
    fun epub_goToPage_persistsTheReflowLocation() {
        val vm = createViewModel(reflow = true)
        awaitReady(vm)

        vm.goToPage(3)
        vm.flushPosition()

        awaitCondition("the derived page must reach Room") {
            runBlocking { db.readingPositionDao().get(bookId) }?.currentPage == 3
        }
        val location = runBlocking {
            Mappers.locationFromJson(db.readingPositionDao().get(bookId)!!.locationJson)
        }
        assertTrue("position must round-trip as a reflow location", location is ReadingLocation.Reflow)
        assertEquals(2, (location as ReadingLocation.Reflow).position)
    }

    @Test
    fun epub_nextAndPreviousPage_stepByOneDerivedPage() {
        val vm = createViewModel(reflow = true)
        awaitReady(vm)

        vm.nextPage()
        awaitCondition("one step forward") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 1 }
        }

        vm.previousPage()
        awaitCondition("one step back") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 0 }
        }
    }

    @Test
    fun epub_volumeKeys_turnPagesAndReportConsumed() {
        val vm = createViewModel(reflow = true)
        awaitReady(vm)

        assertTrue(
            "the volume key must turn the page on EPUB too",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )
        awaitCondition("the volume key moved the reflow position") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 1 }
        }
    }

    @Test
    fun epub_withoutResolvedPositions_refusesTheTurn() {
        val vm = createViewModel(reflow = true, totalPositions = 0)
        awaitReady(vm)

        vm.goToPage(5)
        Thread.sleep(SETTLE_MS)
        assertTrue("nothing to jump to", engine().visited.isEmpty())

        assertFalse(
            "a refused turn must not swallow the volume key",
            vm.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)),
        )
        assertEquals(
            "the reader must still be where the engine left it",
            0,
            (vm.state.value as ReaderUiState.Ready).progress.currentPage,
        )
    }

    @Test
    fun epub_bookmarkAnchor_isReflowTyped() {
        val vm = createViewModel(reflow = true)
        awaitReady(vm)
        vm.goToPage(4)
        awaitCondition("position 3 shown") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 3 }
        }

        // WhileSubscribed: the bookmark flow is cold until someone collects it.
        bookmarksJob = CoroutineScope(UnconfinedTestDispatcher()).launch { vm.bookmarks.collect { } }

        vm.toggleBookmark()

        awaitCondition("the bookmark must be stored") { vm.bookmarks.value.isNotEmpty() }
        val bookmark = vm.bookmarks.value.first()
        assertTrue(
            "an EPUB bookmark must carry a reflow anchor, was ${bookmark.anchorJson}",
            bookmark.anchorJson.contains("reflow") || bookmark.anchorJson.contains("locator"),
        )
        assertNull(
            "the fake TOC is empty, so the label must stay null instead of an anchor key",
            bookmark.label,
        )
    }

    @Test
    fun pdf_bookmarkLabel_isTheChapterNotThePageKey() {
        val vm = createViewModel(
            reflow = false,
            toc = listOf(
                TocItem("Intro", ReadingLocation.Pdf(page = 0)),
                TocItem("Deep Dive", ReadingLocation.Pdf(page = 40)),
            ),
        )
        awaitReady(vm)
        vm.goToPage(42)
        awaitCondition("the renderer must be asked for page 41") {
            engine().visited.any { it is ReadingLocation.Pdf && it.page == 41 }
        }

        bookmarksJob = CoroutineScope(UnconfinedTestDispatcher()).launch { vm.bookmarks.collect { } }

        vm.toggleBookmark()
        awaitCondition("the bookmark must be stored") { vm.bookmarks.value.isNotEmpty() }
        val bookmark = vm.bookmarks.value.first()
        assertEquals(
            "F9.8: auto-labelled with the chapter it sits in, never a p-key",
            "Deep Dive",
            bookmark.label,
        )
        assertTrue(
            "the top bar must see the current location as bookmarked",
            vm.bookmarkedAtCurrentLocation(vm.bookmarks.value),
        )

        vm.toggleBookmark()
        awaitCondition("toggling again must remove it") { vm.bookmarks.value.isEmpty() }
        assertFalse(
            "identity survives the label change: the anchor still matches",
            vm.bookmarkedAtCurrentLocation(vm.bookmarks.value),
        )
    }

    @Test
    fun epub_bookmarkLabel_isTheChapterTitleNotTheProgressionKey() {
        val vm = createViewModel(
            reflow = true,
            toc = listOf(
                TocItem(
                    "Chapter One",
                    ReadingLocation.Reflow(
                        locatorJson = """{"href":"chapter.xhtml","type":"application/xhtml+xml"}""",
                        position = 0,
                        totalProgression = 0f,
                    ),
                ),
            ),
        )
        awaitReady(vm)
        vm.goToPage(4)
        awaitCondition("position 3 shown") {
            engine().visited.any { it is ReadingLocation.Reflow && it.position == 3 }
        }

        bookmarksJob = CoroutineScope(UnconfinedTestDispatcher()).launch { vm.bookmarks.collect { } }

        vm.toggleBookmark()
        awaitCondition("the bookmark must be stored") { vm.bookmarks.value.isNotEmpty() }
        assertEquals(
            "the fake position href chapter.xhtml#p3 maps to the Chapter One entry",
            "Chapter One",
            vm.bookmarks.value.first().label,
        )
    }

    // ---- helpers ------------------------------------------------------------

    private fun engine(): NavigationFakeSession =
        session ?: error("the engine session was never opened")

    private fun createViewModel(
        reflow: Boolean,
        totalPositions: Int = TOTAL_POSITIONS,
        toc: List<TocItem> = emptyList(),
    ): ReaderViewModel {
        this.reflow = reflow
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
                        NavigationFakeSession(
                            bookId = bookId,
                            reflow = reflow,
                            totalPositions = totalPositions,
                            toc = toc,
                        ).also { session = it },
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
        title = "Format Matrix",
        author = null,
        format = if (reflow) "EPUB" else "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = if (reflow) "/b1.epub" else "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = if (reflow) TOTAL_POSITIONS else PDF_PAGES,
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

    /**
     * N6 fake serving both formats: PDF (renderer-owned pages) and reflow
     * (engine-owned derived pages from a fixed position list, exactly like
     * [ProgressMath.reflowSnapshot] derives them for the real engine).
     */
    private class NavigationFakeSession(
        override val bookId: String,
        private val reflow: Boolean,
        totalPositions: Int,
        override val toc: List<TocItem> = emptyList(),
    ) : DocumentSession {
        var closed: Boolean = false
        val visited = mutableListOf<ReadingLocation>()

        private val totalPositions = totalPositions
        private val positions = (0 until totalPositions).map { index ->
            ReadingLocation.Reflow(
                locatorJson = """{"href":"chapter.xhtml#p$index"}""",
                position = index,
                totalProgression = index.toFloat() / totalPositions.coerceAtLeast(1),
            )
        }

        private var location: ReadingLocation =
            if (reflow) positions.firstOrNull() ?: ReadingLocation.Reflow("", 0, 0f)
            else ReadingLocation.Pdf(page = 0)

        private val _progress = MutableStateFlow(snapshotFor(location))

        override val progress: StateFlow<ProgressSnapshot> = _progress

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            if (location is ReadingLocation.Pdf && reflow) {
                error("a PDF page must never be sent to a reflow engine")
            }
            this.location = location
            visited += location
            _progress.value = snapshotFor(location)
        }

        override fun locationForPage(pageIndex: Int): ReadingLocation? =
            if (reflow) positions.getOrNull(pageIndex) else null

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = SAMPLE_TEXT, from = from, next = null)

        override suspend fun renderRegion(page: Int, region: com.example.readflow.model.NormRect, scale: Float) = null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: com.example.readflow.document.HighlightStyle,
        ): Boolean = true
        override suspend fun removeHighlight(id: String) = Unit

        override fun close() {
            closed = true
        }

        private fun snapshotFor(location: ReadingLocation): ProgressSnapshot = when (location) {
            is ReadingLocation.Pdf -> ProgressSnapshot(
                currentPage = location.page + 1,
                totalPages = PDF_PAGES,
                fraction = ProgressMath.pdfFraction(location.page, location.yFraction, PDF_PAGES),
            )
            is ReadingLocation.Reflow -> ProgressMath.reflowSnapshot(
                position = location.position,
                totalProgression = location.totalProgression.toDouble(),
                totalPositions = totalPositions,
            )
        }

        private companion object {
            const val SAMPLE_TEXT = "One two three four five."
        }
    }

}

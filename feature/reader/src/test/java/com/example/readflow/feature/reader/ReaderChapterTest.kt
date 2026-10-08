package com.example.readflow.feature.reader

import android.content.Context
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val CHAPTER_PDF_PAGES = 100
private const val CHAPTER_PDF_HALF = 50

/**
 * RP-130 (F6): chapter progress reaches the reader's Ready state — merged even
 * when the TOC lands after the first progress emission, updated on navigation,
 * and derived from a real position scan for reflowable books.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderChapterTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    private var session: ChapterFakeSession? = null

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
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- F6: chapter progress in the reader state ---------------------------

    @Test
    fun pdfChapter_mergesIntoReady_evenWhenTocLandsAfterFirstEmission() = runTest {
        val vm = createViewModel(
            toc = listOf(
                TocItem("Part One", ReadingLocation.Pdf(page = 0)),
                TocItem("Part Two", ReadingLocation.Pdf(page = CHAPTER_PDF_HALF)),
            ),
            initialLocation = ReadingLocation.Pdf(page = 25),
        )
        awaitReady(vm)

        val progress = readyProgress(vm)
        assertEquals("Part One", progress.chapterTitle)
        assertEquals(0, progress.chapterIndex)
        assertEquals(2, progress.chapterCount)
        assertEquals(
            "page 25 sits halfway through chapters 0-50",
            0.5f,
            progress.chapterFraction!!,
            0.001f,
        )
    }

    @Test
    fun navigatingIntoTheNextChapter_updatesTitleIndexAndFraction() = runTest {
        val vm = createViewModel(
            toc = listOf(
                TocItem("Part One", ReadingLocation.Pdf(page = 0)),
                TocItem("Part Two", ReadingLocation.Pdf(page = CHAPTER_PDF_HALF)),
            ),
            initialLocation = ReadingLocation.Pdf(page = 10),
        )
        awaitReady(vm)
        assertEquals("Part One", readyProgress(vm).chapterTitle)

        engine().goTo(ReadingLocation.Pdf(page = 60))
        advanceUntilIdle()

        val progress = readyProgress(vm)
        assertEquals("Part Two", progress.chapterTitle)
        assertEquals(1, progress.chapterIndex)
        assertEquals(2, progress.chapterCount)
        assertEquals(0.2f, progress.chapterFraction!!, 0.001f)
    }

    @Test
    fun emptyToc_leavesChapterSegmentsHidden() = runTest {
        val vm = createViewModel(
            toc = emptyList(),
            initialLocation = ReadingLocation.Pdf(page = 3),
        )
        awaitReady(vm)

        val progress = readyProgress(vm)
        assertNull(progress.chapterTitle)
        assertEquals(0, progress.chapterCount)
        assertNull("no boundary is known, so no fraction is invented", progress.chapterFraction)
    }

    @Test
    fun reflowChapter_boundsComeFromThePositionScan() = runTest {
        val positions = List(CHAPTER_PDF_PAGES) { index ->
            ReadingLocation.Reflow(
                locatorJson = """{"href":"${if (index < 50) "a.xhtml" else "b.xhtml"}"}""",
                position = index,
                totalProgression = index.toFloat() / CHAPTER_PDF_PAGES,
            )
        }
        val vm = createViewModel(
            toc = listOf(
                TocItem("Alpha", ReadingLocation.Reflow(locatorJson = """{"href":"a.xhtml"}""", position = 0, totalProgression = 0f)),
                TocItem("Beta", ReadingLocation.Reflow(locatorJson = """{"href":"b.xhtml"}""", position = 0, totalProgression = 0f)),
            ),
            initialLocation = positions[75],
            positions = positions,
        )
        awaitReady(vm)

        val progress = readyProgress(vm)
        assertEquals("Beta", progress.chapterTitle)
        assertEquals(1, progress.chapterIndex)
        assertEquals(2, progress.chapterCount)
        assertEquals(
            "chapter Beta spans scan positions 50..100",
            0.5f,
            progress.chapterFraction!!,
            0.001f,
        )
    }

    // ---- helpers ------------------------------------------------------------

    private fun readyProgress(vm: ReaderViewModel): ProgressSnapshot =
        (vm.state.value as? ReaderUiState.Ready)?.progress
            ?: error("reader never became Ready: ${vm.state.value}")

    private fun engine(): ChapterFakeSession =
        session ?: error("the engine session was never opened")

    private fun createViewModel(
        toc: List<TocItem>,
        initialLocation: ReadingLocation,
        positions: List<ReadingLocation> = emptyList(),
    ): ReaderViewModel {
        runBlocking { db.bookDao().insert(seedBook()) }
        val fake = ChapterFakeSession(toc = toc, positions = positions, location = initialLocation)
        session = fake
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ -> Result.success(fake) },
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
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (vm.state.value is ReaderUiState.Ready) return
            Thread.sleep(25)
        }
        throw AssertionError("reader never became Ready: ${vm.state.value}")
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Chapter Matrix",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = CHAPTER_PDF_PAGES,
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

    /** Fake engine serving a configurable TOC, location, and position list. */
    private class ChapterFakeSession(
        override val toc: List<TocItem>,
        private val positions: List<ReadingLocation>,
        private var location: ReadingLocation,
    ) : DocumentSession {
        override val bookId = "b1"

        private val _progress = MutableStateFlow(
            ProgressSnapshot(
                currentPage = currentPageOf(location),
                totalPages = CHAPTER_PDF_PAGES,
                fraction = fractionOf(location),
            ),
        )
        override val progress: StateFlow<ProgressSnapshot> = _progress

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
            _progress.value = ProgressSnapshot(
                currentPage = currentPageOf(location),
                totalPages = CHAPTER_PDF_PAGES,
                fraction = fractionOf(location),
            )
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

        override fun close() = Unit

        private companion object {
            fun currentPageOf(location: ReadingLocation): Int = when (location) {
                is ReadingLocation.Pdf -> location.page + 1
                is ReadingLocation.Reflow -> location.position + 1
            }

            fun fractionOf(location: ReadingLocation): Float = when (location) {
                is ReadingLocation.Pdf ->
                    ProgressMath.pdfFraction(location.page, location.yFraction, CHAPTER_PDF_PAGES)
                is ReadingLocation.Reflow -> location.totalProgression
            }
        }
    }
}

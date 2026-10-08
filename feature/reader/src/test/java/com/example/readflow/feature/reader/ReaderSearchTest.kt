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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val PDF_PAGES = 100

/**
 * RP-127 (F7): in-book search behaviour — typing settles before the engine is
 * queried, every published hit carries a list-local identity so duplicate
 * excerpts can key distinct result rows, and next/prev step through the
 * results with wrap-around.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderSearchTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    private var session: SearchFakeSession? = null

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

    // ---- F7: search behaviour ----------------------------------------------

    @Test
    fun typing_debouncesToTheFinalQuery() = runTest {
        val vm = createViewModel()
        awaitReady(vm)

        vm.onSearchQuery("t")
        advanceTimeBy(ReaderViewModel.SEARCH_DEBOUNCE_MS - 1)
        assertEquals(
            "the engine must not be queried before the settle window closes",
            emptyList<String>(),
            engine().searches,
        )

        vm.onSearchQuery("ta")
        advanceUntilIdle()
        assertEquals(
            "a burst of typing costs exactly one engine query: the final text",
            listOf("ta"),
            engine().searches,
        )
    }

    @Test
    fun duplicateExcerpts_publishDistinctIds_forStableComposeKeys() = runTest {
        val vm = createViewModel()
        awaitReady(vm)
        engine().hits = listOf(
            SearchHit(ReadingLocation.Pdf(page = 1), "the same tail", "2"),
            SearchHit(ReadingLocation.Pdf(page = 1), "the same tail", "2"),
        )

        vm.onSearchQuery("tail")
        advanceUntilIdle()

        val results = vm.searchResults.value
        assertEquals("both duplicates must be published", 2, results.size)
        assertTrue(
            "every published hit carries an identity for its result row",
            results.all { it.id.isNotBlank() },
        )
        assertEquals(
            "identical excerpt + location must still key distinctly",
            2,
            results.map { it.id }.toSet().size,
        )
    }

    @Test
    fun nextAndPrevious_wrapAroundAndJump() = runTest {
        val vm = createViewModel()
        awaitReady(vm)
        engine().hits = listOf(
            SearchHit(ReadingLocation.Pdf(page = 3), "first tail", "4"),
            SearchHit(ReadingLocation.Pdf(page = 5), "second tail", "6"),
            SearchHit(ReadingLocation.Pdf(page = 7), "third tail", "8"),
        )

        vm.onSearchQuery("tail")
        advanceUntilIdle()
        assertEquals("a fresh query starts before any hit", -1, vm.searchIndex.value)
        assertEquals(
            "Issue #8 preserved: results land on the first hit's page",
            ReadingLocation.Pdf(page = 3),
            engine().visited.lastOrNull(),
        )

        vm.nextSearchResult()
        assertEquals(0, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 3), engine().visited.lastOrNull())

        vm.nextSearchResult()
        assertEquals(1, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 5), engine().visited.lastOrNull())

        vm.nextSearchResult()
        assertEquals(2, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 7), engine().visited.lastOrNull())

        vm.nextSearchResult()
        assertEquals("next wraps to the first hit", 0, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 3), engine().visited.lastOrNull())

        vm.previousSearchResult()
        assertEquals("prev wraps backwards to the last hit", 2, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 7), engine().visited.lastOrNull())

        vm.previousSearchResult()
        assertEquals(1, vm.searchIndex.value)
        assertEquals(ReadingLocation.Pdf(page = 5), engine().visited.lastOrNull())
    }

    @Test
    fun closingSearch_clearsResultsAndTheStepIndex() = runTest {
        val vm = createViewModel()
        awaitReady(vm)
        engine().hits = listOf(SearchHit(ReadingLocation.Pdf(page = 1), "tail", "2"))

        vm.onSearchQuery("tail")
        advanceUntilIdle()
        vm.nextSearchResult()
        assertEquals(0, vm.searchIndex.value)

        vm.closeSearch()
        assertEquals("closing drops the results", 0, vm.searchResults.value.size)
        assertEquals("closing resets stepping", -1, vm.searchIndex.value)

        vm.nextSearchResult()
        assertEquals("stepping over an empty list is a no-op", -1, vm.searchIndex.value)
    }

    // ---- helpers ------------------------------------------------------------

    private fun engine(): SearchFakeSession =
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
                    Result.success(SearchFakeSession().also { session = it })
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
        title = "Search Matrix",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = PDF_PAGES,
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

    /** N6 fake recording engine queries and jumps; hits are configurable. */
    private class SearchFakeSession : DocumentSession {
        override val bookId = "b1"
        override val toc: List<TocItem> = emptyList()

        var hits: List<SearchHit> = emptyList()
        val searches = mutableListOf<String>()
        val visited = mutableListOf<ReadingLocation>()

        private var location: ReadingLocation = ReadingLocation.Pdf(page = 0)
        private val _progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = PDF_PAGES, fraction = 0f),
        )
        override val progress: StateFlow<ProgressSnapshot> = _progress

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
            visited += location
            _progress.value = when (location) {
                is ReadingLocation.Pdf -> ProgressSnapshot(
                    currentPage = location.page + 1,
                    totalPages = PDF_PAGES,
                    fraction = ProgressMath.pdfFraction(location.page, location.yFraction, PDF_PAGES),
                )
                is ReadingLocation.Reflow -> error("this fake serves PDF pages only")
            }
        }

        override fun locationForPage(pageIndex: Int): ReadingLocation? = null

        override suspend fun search(query: String): List<SearchHit> {
            searches += query
            return hits
        }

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
    }
}

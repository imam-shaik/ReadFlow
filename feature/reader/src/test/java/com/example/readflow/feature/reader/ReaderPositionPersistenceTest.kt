package com.example.readflow.feature.reader

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionEntity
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
import java.util.concurrent.TimeUnit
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-103/RP-104/RP-105/RP-106 — position persistence of the reader:
 * a forced flush writes immediately, teardown writes even though
 * `viewModelScope` is dead, a foreign (speed-read) write is adopted on resume,
 * and the stored furthest page never regresses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderPositionPersistenceTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private var fake: FakeSession? = null
    private val store = ViewModelStore()

    private companion object {
        /** Long enough for a pending debounce to have fired had it not been frozen. */
        const val SETTLE_MS = 150L
    }

    /** One test book: 100 pages, PDF, no saved position unless a test seeds one. */
    private val bookId = "b1"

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
        runBlocking { db.bookDao().insert(seedBook()) }
    }

    @After
    fun tearDown() {
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- RP-103: forced flush writes immediately ---------------------------

    @Test
    fun flushPosition_writesCurrentPage_withoutWaitingForTheDebounce() {
        seedPosition(page0 = 0, furthest = 1, updatedAt = 1L)
        val vm = createViewModel()
        awaitReady(vm)

        // Settles the debounce clock so the next navigation is a pending write.
        vm.flushPosition()
        awaitRow { it.currentPage == 1 }

        vm.goToPage(42)
        Thread.sleep(SETTLE_MS)
        assertEquals(
            "the debounced write must still be pending",
            1,
            runBlocking { db.readingPositionDao().get(bookId) }!!.currentPage,
        )

        // No virtual time passes here — only a forced flush can land this row.
        vm.flushPosition()
        val row = awaitRow(timeoutMs = 5_000) { it.currentPage == 42 }
        assertNotNull("forced flush must write the pending page (RP-103)", row)
        assertEquals(42, row!!.currentPage)
    }

    // ---- RP-104: onCleared persists with a dead viewModelScope --------------

    @Test
    fun onCleared_persistsPendingPosition_evenWithNoTimeLeft() {
        seedPosition(page0 = 0, furthest = 1, updatedAt = 1L)
        val vm = createViewModel()
        awaitReady(vm)

        // Settle the debounce clock, then schedule a write only +1 s could land.
        vm.flushPosition()
        awaitRow { it.currentPage == 1 }
        vm.goToPage(42)
        store.clear()

        val row = awaitRow(timeoutMs = 5_000) { it.currentPage == 42 }
        assertNotNull("onCleared must land the pending position (RP-104)", row)
        assertEquals(42, row!!.currentPage)
        assertTrue("the session must be closed exactly once", fakeSession().closed)
    }

    // ---- RP-106: furthest page is monotonic ---------------------------------

    @Test
    fun furthestPage_neverRegresses_belowTheStoredValue() {
        seedPosition(page0 = 99, furthest = 100, updatedAt = 1L)
        val vm = createViewModel()
        awaitReady(vm)
        assertEquals("open() must restore page 100", 100, vm.state.value.let {
            (it as ReaderUiState.Ready).progress.currentPage
        })

        vm.goToPage(5)
        vm.flushPosition()

        val row = awaitRow(timeoutMs = 5_000) { it.currentPage == 6 }
        assertNotNull(row)
        assertEquals(
            "furthest page must stay at the stored 100 (RP-106)",
            100,
            row!!.furthestPage,
        )
    }

    // ---- RP-105: adopt the position another surface wrote -------------------

    @Test
    fun onExternalPositionChanged_adoptsAFresherWrite() {
        seedPosition(page0 = 0, furthest = 1, updatedAt = 1L)
        val vm = createViewModel()
        awaitReady(vm)
        vm.goToPage(20)
        vm.flushPosition()
        awaitRow { it.currentPage == 20 }

        // Another surface (speed reading) lands a newer write at page 31.
        runBlocking {
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = bookId,
                    locationJson = Mappers.locationToJson(ReadingLocation.Pdf(page = 30)),
                    currentPage = 31,
                    fraction = 0.30f,
                    furthestPage = 100,
                    updatedAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(1),
                ),
            )
        }

        vm.onExternalPositionChanged()

        awaitCondition("the reader must follow the fresher foreign write (RP-105)") {
            (vm.state.value as ReaderUiState.Ready).progress.currentPage == 31
        }
    }

    @Test
    fun onExternalPositionChanged_ignoresAnOlderOrOwnWrite() {
        seedPosition(page0 = 0, furthest = 1, updatedAt = 1L)
        val vm = createViewModel()
        awaitReady(vm)
        vm.goToPage(20)
        vm.flushPosition()
        awaitRow { it.currentPage == 20 }
        val before = fakeSession().visited.size

        // A stale row (older than this session's own write) must be ignored.
        runBlocking {
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = bookId,
                    locationJson = Mappers.locationToJson(ReadingLocation.Pdf(page = 3)),
                    currentPage = 4,
                    fraction = 0.04f,
                    furthestPage = 100,
                    updatedAt = 1L,
                ),
            )
        }

        vm.onExternalPositionChanged()
        Thread.sleep(SETTLE_MS)

        assertEquals(
            "an older write must not yank the reader backwards (RP-105)",
            before,
            fakeSession().visited.size,
        )
        assertEquals(20, (vm.state.value as ReaderUiState.Ready).progress.currentPage)
    }

    // ---- helpers ------------------------------------------------------------

    private fun createViewModel(): ReaderViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(
                modelClass: Class<T>,
            ): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ -> Result.success(fakeSession()) },
                sessionRecorder = sessionRecorder,
                settingsRepository = settingsRepository,
                fileStore = FileStore(ApplicationProvider.getApplicationContext<Context>()),
                appScope = appScope,
            ) as T
        }
        return ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    }

    /** The state machine only reports Ready once the session reported progress. */
    private fun awaitReady(vm: ReaderViewModel, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (vm.state.value is ReaderUiState.Ready) return
            Thread.sleep(25)
        }
        throw AssertionError("reader never became Ready: ${vm.state.value}")
    }

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError(message)
    }

    private fun awaitRow(
        timeoutMs: Long = 3_000,
        predicate: (ReadingPositionEntity) -> Boolean,
    ): ReadingPositionEntity? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var row: ReadingPositionEntity? = null
        while (System.currentTimeMillis() < deadline) {
            row = runBlocking { db.readingPositionDao().get(bookId) }
            if (row != null && predicate(row)) return row
            Thread.sleep(25)
        }
        return row
    }

    private fun seedPosition(page0: Int, furthest: Int, updatedAt: Long) {
        runBlocking {
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = bookId,
                    locationJson = Mappers.locationToJson(ReadingLocation.Pdf(page = page0)),
                    currentPage = page0 + 1,
                    fraction = 0f,
                    furthestPage = furthest,
                    updatedAt = updatedAt,
                ),
            )
        }
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Persistence Book",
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

    /**
     * N6-contract fake: a 100-page PDF whose location changes are recorded, so
     * a test can assert what the reader actually asked the engine to show.
     */
    private class FakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        var closed: Boolean = false
            private set
        val visited = mutableListOf<ReadingLocation>()

        private var location: ReadingLocation = start
        private val _progress = MutableStateFlow(
            ProgressSnapshot(
                currentPage = (start as ReadingLocation.Pdf).page + 1,
                totalPages = TOTAL_PAGES,
                fraction = 0f,
            ),
        )

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
            visited += location
            _progress.value = ProgressSnapshot(
                currentPage = (location as ReadingLocation.Pdf).page + 1,
                totalPages = TOTAL_PAGES,
                fraction = location.page.toFloat() / TOTAL_PAGES,
            )
        }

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

        companion object {
            const val TOTAL_PAGES = 100
            const val SAMPLE_TEXT = "One two three four five."
        }
    }

    /** Built once per test so the reader and the assertions share the engine. */
    private fun fakeSession(): FakeSession =
        fake ?: FakeSession(bookId, ReadingLocation.Pdf(page = 0)).also { fake = it }
}

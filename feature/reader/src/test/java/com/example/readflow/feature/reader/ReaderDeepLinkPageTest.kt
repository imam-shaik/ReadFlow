package com.example.readflow.feature.reader

import android.content.Context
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
import com.example.readflow.data.repository.LocationJson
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
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** PDF pages for the fake; 1-based deep-link page 42 -> 0-based engine page 41. */
private const val PDF_PAGES = 100
private const val DEEP_LINK_PAGE = 42

/**
 * RP-205 (BUILD_PLAN 140): `readflow://book/{id}/page/{page}` rides as the
 * typed route's `page` argument (SavedStateHandle) and must win over the
 * saved position; without one the saved location still resumes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderDeepLinkPageTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    private var session: DeepLinkFakeSession? = null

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

    @Test
    fun deepLinkPage_landsOnTheRequestedPage() {
        val vm = createViewModel(deepLinkPage = DEEP_LINK_PAGE)
        awaitReady(vm)

        awaitCondition("the engine must be asked for the deep-linked page") {
            engine().visited.any { it is ReadingLocation.Pdf && it.page == DEEP_LINK_PAGE - 1 }
        }
        assertEquals(
            DEEP_LINK_PAGE,
            (vm.state.value as ReaderUiState.Ready).progress.currentPage,
        )
    }

    @Test
    fun deepLinkPage_winsOverTheSavedPosition() {
        runBlocking {
            bookRepository.savePosition(
                bookId = bookId,
                location = LocationJson(
                    Mappers.locationToJson(ReadingLocation.Pdf(page = 2)),
                ),
                currentPage = 3,
                fraction = 0.02f,
                furthestPage = 3,
                now = 1L,
            )
        }
        val vm = createViewModel(deepLinkPage = DEEP_LINK_PAGE)
        awaitReady(vm)

        awaitCondition("the deep link must win over the saved page-3 position") {
            engine().visited.any { it is ReadingLocation.Pdf && it.page == DEEP_LINK_PAGE - 1 }
        }
        assertTrue(
            "the saved position must not also jump (the deep link replaced it)",
            engine().visited.none { it is ReadingLocation.Pdf && it.page == 2 },
        )
    }

    @Test
    fun withoutDeepLinkPage_theSavedPositionResumes() {
        runBlocking {
            bookRepository.savePosition(
                bookId = bookId,
                location = LocationJson(
                    Mappers.locationToJson(ReadingLocation.Pdf(page = 2)),
                ),
                currentPage = 3,
                fraction = 0.02f,
                furthestPage = 3,
                now = 1L,
            )
        }
        val vm = createViewModel(deepLinkPage = null)
        awaitReady(vm)

        awaitCondition("the saved page must resume as before") {
            engine().visited.any { it is ReadingLocation.Pdf && it.page == 2 }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun engine(): DeepLinkFakeSession =
        session ?: error("the engine session was never opened")

    private fun createViewModel(deepLinkPage: Int?): ReaderViewModel {
        runBlocking { db.bookDao().insert(seedBook()) }
        val handleArgs = buildMap<String, Any> {
            put("bookId", bookId)
            if (deepLinkPage != null) put("page", deepLinkPage)
        }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(handleArgs),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ ->
                    Result.success(
                        DeepLinkFakeSession(bookId = bookId).also { session = it },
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
        title = "Deep Link Page",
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

    /** PDF fake recording every engine jump (same shape as the format matrix). */
    private class DeepLinkFakeSession(
        override val bookId: String,
    ) : DocumentSession {
        var closed: Boolean = false
        val visited = mutableListOf<ReadingLocation>()

        private var location: ReadingLocation = ReadingLocation.Pdf(page = 0)
        private val _progress = MutableStateFlow(snapshotFor(location))

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
            visited += location
            _progress.value = snapshotFor(location)
        }

        override fun locationForPage(pageIndex: Int): ReadingLocation? = null

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "One two three four five.", from = from, next = null)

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

        override fun close() {
            closed = true
        }

        private fun snapshotFor(location: ReadingLocation): ProgressSnapshot =
            ProgressSnapshot(
                currentPage = (location as ReadingLocation.Pdf).page + 1,
                totalPages = PDF_PAGES,
                fraction = ProgressMath.pdfFraction(location.page, location.yFraction, PDF_PAGES),
            )
    }
}

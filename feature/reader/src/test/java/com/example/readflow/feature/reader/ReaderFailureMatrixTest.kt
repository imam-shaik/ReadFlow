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
import com.example.readflow.model.AppError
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-107 failure matrix — every way the reader can fail must degrade to a typed
 * UI state (or a logged, contained coroutine failure), never to a crash, a
 * stuck Loading, or a leaked session:
 *  - engine open failures map onto `ReaderUiState.Error` with the right flags,
 *  - a failed open can be retried and succeed,
 *  - a double-tapped open supersedes instead of stacking sessions,
 *  - a background navigation failure is swallowed by `safeHandler`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderFailureMatrixTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

    /** Result the next `engineFactory.open` returns; a counter for leak checks. */
    private var engineResult: () -> Result<DocumentSession> =
        { Result.success(newSession()) }
    private val opened = mutableListOf<FakeSession>()
    private val sessions = mutableListOf<FakeSession>()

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

    @Test
    fun open_ioFailure_isRetryable() {
        engineResult = { Result.failure(AppError.Io("disk exploded")) }
        val vm = createViewModel()

        awaitCondition("an IO failure must surface as a retryable error") {
            vm.state.value is ReaderUiState.Error
        }
        val error = vm.state.value as ReaderUiState.Error
        assertEquals("disk exploded", error.message)
        assertTrue("IO failures are transient, so Retry must be offered", error.retryable)
        assertFalse("not a password problem", error.askPassword)
        assertTrue("nothing to close — no session was created", opened.isEmpty())
    }

    @Test
    fun open_passwordFailure_promptsInsteadOfRetrying() {
        engineResult = { Result.failure(AppError.PasswordRequired()) }
        val vm = createViewModel()

        awaitCondition("a password failure must surface as a prompt") {
            vm.state.value is ReaderUiState.Error
        }
        val error = vm.state.value as ReaderUiState.Error
        assertTrue("the user must be asked for the password", error.askPassword)
        assertFalse("blind retry cannot succeed without the password", error.retryable)
        assertEquals(AppError.PasswordRequired().userMessage, error.message)
    }

    @Test
    fun open_unknownFailure_leavesTheGenericCopyToTheScreenResource() {
        engineResult = { Result.failure(IllegalStateException("boom")) }
        val vm = createViewModel()

        awaitCondition("an unexpected failure must surface as an error") {
            vm.state.value is ReaderUiState.Error
        }
        val error = vm.state.value as ReaderUiState.Error
        assertNull(
            "unknown throwables carry no VM-authored copy; the screen resolves reader_open_failed",
            error.message,
        )
        assertFalse("an unknown failure must not promise a retry that may loop", error.retryable)
    }

    @Test
    fun open_afterAFailedOpen_canBeRetriedToSuccess() {
        engineResult = { Result.failure(AppError.Io()) }
        val vm = createViewModel()
        awaitCondition("first attempt fails") { vm.state.value is ReaderUiState.Error }

        engineResult = { Result.success(newSession()) }
        vm.open()

        awaitCondition("the retry must reach Ready — no stuck Loading") {
            vm.state.value is ReaderUiState.Ready
        }
        assertEquals(
            "the failed attempt must not have created a session to leak",
            1,
            opened.size,
        )
    }

    @Test
    fun open_tappedTwice_supersedesInsteadOfStackingSessions() {
        val vm = createViewModel()
        awaitReady(vm)
        val first = opened.single()

        vm.open()

        awaitCondition("the second open must own the session") { opened.size == 2 }
        assertTrue("the superseded session must be closed (no renderer leak)", first.closed)
        assertFalse("the live session must stay open", sessions.last().closed)
        assertTrue("the live session is the second one", sessions.last() !== first)
        awaitCondition("still Ready after the double open") {
            vm.state.value is ReaderUiState.Ready
        }
    }

    @Test
    fun backgroundNavigationFailure_isContainedAndTheReaderStaysUsable() {
        val vm = createViewModel()
        awaitReady(vm)
        val session = sessions.last()

        session.throwOnGoTo = true
        vm.goToPage(7)
        Thread.sleep(SETTLE_MS)

        val state = vm.state.value
        assertTrue(
            "a swallowed navigation failure must not clobber the last good state, was $state",
            state is ReaderUiState.Ready,
        )

        session.throwOnGoTo = false
        vm.goToPage(8)
        awaitCondition("the reader keeps working after a contained failure") {
            session.visited.any { it is ReadingLocation.Pdf && it.page == 7 }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun createViewModel(): ReaderViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ ->
                    engineResult().also { it.getOrNull()?.let { s -> sessions += s as FakeSession } }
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

    private fun newSession(): DocumentSession =
        FakeSession(bookId, ReadingLocation.Pdf(page = 0)).also { opened += it }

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
        title = "Failure Matrix",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = FakeSession.TOTAL_PAGES,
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

    /** N6 fake whose `goTo` can be made to throw for the contained-failure case. */
    private class FakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        var closed: Boolean = false
        var throwOnGoTo: Boolean = false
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
            if (throwOnGoTo) throw IllegalStateException("engine refused to render")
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

    private companion object {
        const val SETTLE_MS = 150L
    }
}

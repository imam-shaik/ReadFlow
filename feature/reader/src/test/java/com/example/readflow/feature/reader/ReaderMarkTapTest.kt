package com.example.readflow.feature.reader

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.IndexState
import com.example.readflow.model.NormRect
import com.example.readflow.model.PdfAnchor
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-109 (F9.2): tapping a persisted mark opens its mini-menu — the PDF page
 * hit-test picks the mark under the finger (and never steals a plain tap), and
 * a decoration id resolves to that live mark so colour/note/delete act on the
 * right row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderMarkTapTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private var fake: FakeSession? = null
    private val store = ViewModelStore()
    private var overlayCollector: Job? = null

    private val bookId = "b1"

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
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
        overlayCollector?.cancel()
        overlayCollector = null
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun pageTap_onAMarkRect_opensItsMenu_whilePlainTapsPageTurn() {
        val markId = runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(
                        page = 5,
                        rects = listOf(NormRect(l = 0.4f, t = 0.4f, r = 0.6f, b = 0.5f)),
                        quote = "marked words",
                    ),
                ),
                sortKey = 1.0,
                quote = "marked words",
                color = MARK_COLOUR,
            ).id
        }
        val vm = createViewModel()
        awaitReady(vm)
        // The overlays flow only runs while someone collects it (exactly as the
        // reader does), so the hit-test has rects to test against.
        overlayCollector = CoroutineScope(UnconfinedTestDispatcher()).launch {
            vm.pdfHighlightOverlays.collect {}
        }
        awaitCondition("the mark's overlay rect must be flowing") {
            vm.pdfHighlightOverlays.value.isNotEmpty()
        }

        assertFalse(
            "a tap away from every mark must fall through to the page zone",
            vm.onMarkTap(page = 5, normX = 0.05f, normY = 0.05f),
        )
        assertNull("a plain tap must not open a menu", vm.selectedMark.value)

        assertFalse(
            "another page has no marks, so its taps still turn the page",
            vm.onMarkTap(page = 6, normX = 0.5f, normY = 0.45f),
        )
        assertNull("a plain tap must not open a menu", vm.selectedMark.value)

        assertTrue(
            "a tap inside the mark rect must claim the tap",
            vm.onMarkTap(page = 5, normX = 0.5f, normY = 0.45f),
        )
        assertEquals(markId, awaitMark(vm)?.id)
    }

    @Test
    fun decorationTap_onADeletedOrForeignId_opensNoMenu() {
        val vm = createViewModel()
        awaitReady(vm)

        vm.onMarkTapped("does-not-exist")
        awaitCondition("an unknown id must leave the menu closed") {
            vm.selectedMark.value == null
        }
    }

    @Test
    fun menuDismiss_clearsTheSelectedMark() {
        val markId = runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.UNDERLINE,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(page = 2, rects = listOf(NormRect(0.1f, 0.1f, 0.3f, 0.2f)), quote = null),
                ),
                sortKey = 1.0,
                quote = null,
                color = MARK_COLOUR,
            ).id
        }
        val vm = createViewModel()
        awaitReady(vm)

        vm.onMarkTapped(markId)
        assertNotNull(awaitMark(vm))

        vm.dismissMarkMenu()
        awaitCondition("dismiss must close the menu") { vm.selectedMark.value == null }
    }

    // ---- harness ----------------------------------------------------------

    private fun createViewModel(): ReaderViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = BookRepository(
                    db.bookDao(),
                    db.readingPositionDao(),
                    db.annotationDao(),
                    db.sessionDao(),
                    db.collectionDao(),
                    db,
                    FileStore(ApplicationProvider.getApplicationContext<Context>()),
                ),
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ -> Result.success(fakeSession()) },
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

    private fun awaitMark(vm: ReaderViewModel, timeoutMs: Long = 3_000) =
        awaitConditionValue(timeoutMs) { vm.selectedMark.value }

    private fun awaitCondition(message: String, timeoutMs: Long = 3_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError(message)
    }

    private fun <T> awaitConditionValue(timeoutMs: Long, predicate: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            predicate()?.let { return it }
            Thread.sleep(25)
        }
        return null
    }

    private fun seedBook() = BookEntity(
        id = bookId,
        title = "Mark Tap Book",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 40,
        totalWords = 8_000,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    /** N6-contract fake: enough of a session for the reader to reach Ready. */
    private class FakeSession(
        override val bookId: String,
    ) : DocumentSession {
        private val _progress = MutableStateFlow(ProgressSnapshot(currentPage = 1, totalPages = 40, fraction = 0f))
        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()
        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)
        override suspend fun goTo(location: ReadingLocation) = Unit
        override suspend fun search(query: String): List<SearchHit> = emptyList()
        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "Marked.", from = from, next = null)
        override suspend fun renderRegion(page: Int, region: NormRect, scale: Float) = null
        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: HighlightStyle,
        ): Boolean = true
        override suspend fun removeHighlight(id: String) = Unit
        override fun close() = Unit
    }

    private fun fakeSession(): FakeSession =
        fake ?: FakeSession(bookId).also { fake = it }

    private companion object {
        const val MARK_COLOUR = 0xFF64B5F6.toInt()
    }
}

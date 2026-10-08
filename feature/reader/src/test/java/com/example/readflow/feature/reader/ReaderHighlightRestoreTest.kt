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
import com.example.readflow.model.ReflowAnchor
import java.util.concurrent.CopyOnWriteArrayList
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

/**
 * RP-109 — persisted text marks must come back on reopen: a mark's anchor
 * (D8 `PdfAnchor` / `ReflowAnchor`) has to become a location the engine can
 * decorate, for both formats, in their own style, without one unreadable row
 * aborting the rest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderHighlightRestoreTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private var fake: FakeSession? = null
    private val store = ViewModelStore()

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
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun reopen_reappliesPdfAndReflowMarks_inTheirOwnAnchorAndStyle() {
        runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(
                        page = 7,
                        rects = listOf(NormRect(l = 0.1f, t = 0.2f, r = 0.6f, b = 0.3f)),
                        quote = "pdf words",
                    ),
                ),
                sortKey = 1.0,
                quote = "pdf words",
                color = COLOUR_YELLOW,
            )
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.UNDERLINE,
                anchorJson = Mappers.reflowAnchorToJson(
                    ReflowAnchor(locatorJson = EPUB_LOCATOR_JSON, quote = "epub words"),
                ),
                sortKey = 2.0,
                quote = "epub words",
                color = COLOUR_BLUE,
            )
        }

        val vm = createViewModel()
        awaitReady(vm)

        awaitCondition("both marks must be re-applied to the session") {
            (fake?.applied?.size ?: 0) >= 2
        }
        val applied = fake!!.applied

        val pdf = applied.first { it.location is ReadingLocation.Pdf }
        assertEquals("PDF mark anchors on its page", 7, (pdf.location as ReadingLocation.Pdf).page)
        assertEquals("PDF mark restores as a fill", HighlightStyle.FILL, pdf.style)
        assertEquals("PDF mark keeps its colour", COLOUR_YELLOW, pdf.color)

        val reflow = applied.first { it.location is ReadingLocation.Reflow }
        assertEquals(
            "EPUB mark anchors on its locator",
            EPUB_LOCATOR_JSON,
            (reflow.location as ReadingLocation.Reflow).locatorJson,
        )
        assertEquals("EPUB underline keeps its style", HighlightStyle.UNDERLINE, reflow.style)
        assertEquals("EPUB mark keeps its colour", COLOUR_BLUE, reflow.color)
    }

    @Test
    fun reopen_skipsAnUnreadableAnchor_withoutDroppingTheOtherMarks() {
        runBlocking {
            // Sorts first: the previous decoder threw here and the outer
            // runCatching aborted the whole loop, losing every later mark.
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = "{\"quote\":\"legacy\"}",
                sortKey = 1.0,
                quote = "legacy row",
                color = COLOUR_YELLOW,
            )
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(page = 3, rects = listOf(NormRect(0f, 0f, 0.5f, 0.1f)), quote = null),
                ),
                sortKey = 2.0,
                quote = null,
                color = COLOUR_GREEN,
            )
        }

        val vm = createViewModel()
        awaitReady(vm)

        awaitCondition("the readable mark must still be restored") {
            fake?.applied?.size == 1
        }
        assertEquals("must anchor on the readable row's page", 3, (fake!!.applied[0].location as ReadingLocation.Pdf).page)
    }

    /**
     * RP-134 — the row's scenario: ~1 000 marks stored against one book. The
     * open path must restore ALL of them (batching must never drop a mark,
     * exactly once each) and finish the whole open+restore within the named
     * budget, so a serial full-restore regression gets caught as a timeout.
     */
    @Test
    fun reopen_restoresThousandMarks_exactlyOnceWithinBudget() {
        runBlocking {
            repeat(THOUSAND_MARKS) { i ->
                annotationRepository.create(
                    bookId = bookId,
                    type = AnnotationType.HIGHLIGHT,
                    anchorJson = Mappers.pdfAnchorToJson(
                        PdfAnchor(
                            page = i % TOTAL_PAGES,
                            rects = listOf(NormRect(l = 0.1f, t = 0.1f, r = 0.4f, b = 0.2f)),
                            quote = null,
                        ),
                    ),
                    sortKey = i.toDouble(),
                    quote = null,
                    color = COLOUR_YELLOW,
                )
            }
        }

        val openedAt = System.currentTimeMillis()
        val vm = createViewModel()
        awaitReady(vm)
        awaitCondition("all $THOUSAND_MARKS marks must be restored", timeoutMs = RESTORE_TIMEOUT_MS) {
            (fake?.applied?.size ?: 0) >= THOUSAND_MARKS
        }
        val elapsedMs = System.currentTimeMillis() - openedAt

        val applied = fake!!.applied
        assertEquals("every stored mark reaches the session", THOUSAND_MARKS, applied.size)
        assertEquals("each mark applied exactly once", THOUSAND_MARKS, applied.mapTo(HashSet()) { it.id }.size)
        assertTrue(
            "open + restore must stay inside the budget (took ${elapsedMs}ms)",
            elapsedMs < OPEN_THOUSAND_MARKS_BUDGET_MS,
        )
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

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError(message)
    }

    private fun seedBook() = BookEntity(
        id = bookId,
        title = "Restore Book",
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

    /** N6-contract fake that records every decoration the reader asked for. */
    private class FakeSession(
        override val bookId: String,
    ) : DocumentSession {
        data class Applied(
            val id: String,
            val location: ReadingLocation,
            val color: Int,
            val style: HighlightStyle,
        )

        val applied = CopyOnWriteArrayList<Applied>()

        private val _progress = MutableStateFlow(ProgressSnapshot(currentPage = 1, totalPages = 40, fraction = 0f))
        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()
        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)

        override suspend fun goTo(location: ReadingLocation) = Unit

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "Restored.", from = from, next = null)

        override suspend fun renderRegion(page: Int, region: NormRect, scale: Float) = null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: HighlightStyle,
        ): Boolean {
            applied += Applied(id, location, color, style)
            return true
        }

        override suspend fun removeHighlight(id: String) = Unit
        override fun close() = Unit
    }

    private fun fakeSession(): FakeSession =
        fake ?: FakeSession(bookId).also { fake = it }

    private companion object {
        const val COLOUR_YELLOW = -0x100
        const val COLOUR_BLUE = -0xffff00
        const val COLOUR_GREEN = -0xff0001
        const val EPUB_LOCATOR_JSON = "{\"href\":\"chapter.xhtml\",\"type\":\"application/xhtml+xml\"}"
        const val TOTAL_PAGES = 40

        /** RP-134: the row's scale of marks. */
        const val THOUSAND_MARKS = 1_000

        /** RP-134: worst-case wait for the restore loop to drain all batches. */
        const val RESTORE_TIMEOUT_MS = 15_000L

        /** RP-134: named budget for open + full restore (guards gross regressions). */
        const val OPEN_THOUSAND_MARKS_BUDGET_MS = 30_000L
    }
}

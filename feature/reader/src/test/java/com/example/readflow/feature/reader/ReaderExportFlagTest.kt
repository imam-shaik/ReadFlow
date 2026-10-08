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
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * RP-123 — the annotated-PDF export must keep its OWN busy flag, separate from
 * the capture flag:
 *  - an export in flight lights `exportInFlight`, never `captureInFlight`
 *    (capture spinners/enabled-states belong to capture ops),
 *  - a capture in flight never lights `exportInFlight`, and does NOT block
 *    the export (the old shared flag made each op silently skip),
 *  - a failed export still clears its flag (a stuck flag = export disabled
 *    forever),
 *  - the export guard uses its own flag, so a second tap while one export
 *    runs is ignored exactly once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderExportFlagTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private val store = ViewModelStore()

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
    fun exportInFlight_reportsTheExportNotTheCapture() {
        val vm = createViewModel()
        awaitReady(vm)
        val session = sessions.last()
        session.gate = CompletableDeferred()

        vm.exportAnnotatedPdf(destinationUri())

        assertTrue("the export flag must light as soon as export starts", vm.exportInFlight.value)
        assertFalse(
            "the export must not wear the capture flag — capture spinners belong to capture",
            vm.captureInFlight.value,
        )

        session.gate!!.complete(Unit)
        awaitCondition("the export flag must clear when the export ends") {
            !vm.exportInFlight.value
        }
    }

    @Test
    fun aCaptureInFlight_neitherWearsTheExportFlagNorBlocksTheExport() {
        val vm = createViewModel()
        awaitReady(vm)
        val session = sessions.last()
        session.gate = CompletableDeferred()

        vm.saveDrawing(page = 0, strokes = listOf(sampleStroke()))

        assertTrue("the capture flag must light while the drawing saves", vm.captureInFlight.value)
        assertFalse(
            "a capture must not light the export flag",
            vm.exportInFlight.value,
        )

        vm.exportAnnotatedPdf(destinationUri())

        assertTrue(
            "an export must not be silently skipped just because a capture is running",
            vm.exportInFlight.value,
        )

        session.gate!!.complete(Unit)
        awaitCondition("both flags must clear once both ops end") {
            !vm.exportInFlight.value && !vm.captureInFlight.value
        }
    }

    @Test
    fun aFailedExport_clearsItsFlagAndReportsTheFailure() {
        val vm = createViewModel()
        awaitReady(vm)
        val session = sessions.last()
        session.throwOnRender = true

        vm.exportAnnotatedPdf(destinationUri())

        awaitCondition("a failed export must release its flag, not stick") {
            !vm.exportInFlight.value
        }
        assertTrue("the failure must still be reported to the UI", vm.exportFailed.value)
        assertFalse("the capture flag is not the export's business", vm.captureInFlight.value)
    }

    /**
     * RP-187: the copy step fails after the staged app-private PDF has been
     * written — the failure must log its cause and must not leave that
     * timestamped staged file behind as orphan data.
     */
    @Test
    fun aFailedExport_logsTheCauseAndLeavesNoStagedPdf() {
        val vm = createViewModel()
        awaitReady(vm)
        ShadowLog.clear()

        val stagedDir = FileStore(appContext()).annotationsDir
        stagedDir.listFiles()?.forEach { if (it.name.startsWith("$bookId-annotated-")) it.delete() }

        // SAF has no provider for this authority, so the copy step fails.
        vm.exportAnnotatedPdf(android.net.Uri.parse("content://readflow.test/export.pdf"))

        awaitCondition("the export must report its failure") { vm.exportFailed.value }

        val staged = stagedDir.listFiles().orEmpty().filter { it.name.startsWith("$bookId-annotated-") }
        assertTrue(
            "the failed export must clean up its staged PDF, found: ${staged.map { it.name }}",
            staged.isEmpty(),
        )
        assertTrue(
            "a failed export must log its cause",
            ShadowLog.getLogsForTag("ReadFlowReader").any { it.throwable != null },
        )
    }

    @Test
    fun aSecondExportTap_whileOneIsRunning_isIgnoredExactlyOnce() {
        val vm = createViewModel()
        awaitReady(vm)
        val session = sessions.last()
        session.gate = CompletableDeferred()

        vm.exportAnnotatedPdf(destinationUri())
        vm.exportAnnotatedPdf(destinationUri())

        Thread.sleep(SETTLE_MS)
        assertEquals(
            "the guard must use the export's own flag — one export, one render pass",
            1,
            session.renderCalls,
        )

        session.gate!!.complete(Unit)
        awaitCondition("the flag must clear after the single run") { !vm.exportInFlight.value }
    }

    // ---- helpers ------------------------------------------------------------

    private fun destinationUri() =
        android.net.Uri.fromFile(java.io.File(appContext().cacheDir, "export-out.pdf"))

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun sampleStroke() = InkStroke(
        points = listOf(NormPoint(0.1f, 0.1f), NormPoint(0.2f, 0.2f)),
        widthDp = 4f,
        colorArgb = 0xFF0000.toInt(),
    )

    private fun createViewModel(): ReaderViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = bookRepository,
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ ->
                    Result.success(newSession()).also { it.getOrNull()?.let { s -> sessions += s as FakeSession } }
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
        title = "Export Flags",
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

    /** N6 fake whose page render can be gated (in-flight window) or made to throw. */
    private class FakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        var closed: Boolean = false
        var gate: CompletableDeferred<Unit>? = null
        var throwOnRender: Boolean = false
        var renderCalls: Int = 0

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
            _progress.value = ProgressSnapshot(
                currentPage = (location as ReadingLocation.Pdf).page + 1,
                totalPages = TOTAL_PAGES,
                fraction = location.page.toFloat() / TOTAL_PAGES,
            )
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = SAMPLE_TEXT, from = from, next = null)

        override suspend fun renderRegion(page: Int, region: NormRect, scale: Float) = null

        override suspend fun renderFlattenedPage(
            page: Int,
            scale: Float,
            ink: List<InkStroke>,
        ): android.graphics.Bitmap? {
            renderCalls++
            gate?.await()
            if (throwOnRender) throw IllegalStateException("render exploded")
            return null
        }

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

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-150 (F9.1): an Annotation Center row tap must move the open reader to
 * the mark's anchor (PDF centred on the anchor rects, reflow on its locator)
 * and flash the mark — unless reduced motion says no flash (the jump still
 * happens) — while a stale id for another book never moves the reader.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Rp150JumpPulseTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private lateinit var jumpBus: AnnotationJumpBus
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
        jumpBus = AnnotationJumpBus()
        // Real DataStore prefs persist across tests in one process — the
        // reduced-motion test must not leak into the pulse tests.
        runBlocking {
            settingsRepository.setReduceMotion(false)
            db.bookDao().insert(seedBook())
        }
    }

    @After
    fun tearDown() {
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun pdfRowTapBeforeOpen_jumpsToTheAnchorRectsMiddle_andPulsesUntilTheDeadline() {
        val annotationId = runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(
                        page = 7,
                        rects = listOf(NormRect(l = 0.1f, t = 0.2f, r = 0.6f, b = 0.3f)),
                        quote = "pdf quote",
                    ),
                ),
                sortKey = 1.0,
                quote = "pdf quote",
                color = COLOUR_YELLOW,
            ).id
        }
        // Posted before the ViewModel exists: the slot must survive the open.
        jumpBus.post(annotationId)

        val vm = createViewModel()
        awaitReady(vm)

        awaitCondition("the tap must reach the engine's goTo") {
            (fake?.visited?.size ?: 0) >= 1
        }
        val jump = fake!!.visited.last() as ReadingLocation.Pdf
        assertEquals("anchors on the mark's page", 7, jump.page)
        assertEquals(
            "centres on the anchor rects' vertical middle",
            0.25f,
            jump.yFraction,
            0.0001f,
        )

        awaitCondition("the PDF pulse is published for the screen") {
            vm.pulseTarget.value != null
        }
        val pulse = vm.pulseTarget.value!!
        assertEquals("pulses the mark's own page", 7, pulse.page)
        assertEquals("over the mark's rects", 1, pulse.rects.size)

        mainDispatcher.scheduler.advanceTimeBy(ReaderViewModel.PULSE_DURATION_MS + 50)
        mainDispatcher.scheduler.runCurrent()
        assertNull("the pulse clears at its deadline", vm.pulseTarget.value)
    }

    @Test
    fun reflowRowTapAfterReady_flashesTheLocator_thenStopsFlashing() {
        val annotationId = runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.reflowAnchorToJson(
                    ReflowAnchor(locatorJson = EPUB_LOCATOR_JSON, quote = "epub quote"),
                ),
                sortKey = 1.0,
                quote = "epub quote",
                color = COLOUR_BLUE,
            ).id
        }

        val vm = createViewModel()
        awaitReady(vm)
        // Posted while the reader is already live (the normal pop-back path).
        jumpBus.post(annotationId)

        awaitCondition("the tap must jump to the locator") {
            (fake?.visited?.size ?: 0) >= 1
        }
        val jump = fake!!.visited.last() as ReadingLocation.Reflow
        assertEquals("anchors on the mark's locator", EPUB_LOCATOR_JSON, jump.locatorJson)

        awaitCondition("a temporary engine highlight flashes the mark") {
            fake!!.applied.any { it.id == ReaderViewModel.PULSE_HIGHLIGHT_ID }
        }
        val flash = fake!!.applied.first { it.id == ReaderViewModel.PULSE_HIGHLIGHT_ID }
        assertEquals("flashes as a fill", HighlightStyle.FILL, flash.style)
        assertEquals("flashes in the spec's mark colour", ReaderViewModel.DEFAULT_HIGHLIGHT_COLOR, flash.color)

        mainDispatcher.scheduler.advanceTimeBy(ReaderViewModel.PULSE_DURATION_MS + 50)
        mainDispatcher.scheduler.runCurrent()
        awaitCondition("the flash stops at its deadline") {
            fake!!.removed.contains(ReaderViewModel.PULSE_HIGHLIGHT_ID)
        }
    }

    @Test
    fun reducedMotion_jumpsWithoutTheFlash() {
        runBlocking { settingsRepository.setReduceMotion(true) }
        val annotationId = runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(
                        page = 3,
                        rects = listOf(NormRect(l = 0.1f, t = 0.1f, r = 0.5f, b = 0.2f)),
                        quote = "quiet quote",
                    ),
                ),
                sortKey = 1.0,
                quote = "quiet quote",
                color = COLOUR_YELLOW,
            ).id
        }
        jumpBus.post(annotationId)

        val vm = createViewModel()
        awaitReady(vm)
        awaitCondition("the jump still happens") { (fake?.visited?.size ?: 0) >= 1 }

        assertEquals(
            "reduced motion: no screen pulse",
            null,
            vm.pulseTarget.value,
        )
        assertTrue(
            "reduced motion: no engine flash",
            fake!!.applied.none { it.id == ReaderViewModel.PULSE_HIGHLIGHT_ID },
        )
    }

    @Test
    fun staleId_forAnotherBook_neverMovesThisReader() {
        val foreignId = runBlocking {
            annotationRepository.create(
                bookId = "b2",
                type = AnnotationType.HIGHLIGHT,
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(page = 1, rects = listOf(NormRect(0f, 0f, 0.5f, 0.1f)), quote = null),
                ),
                sortKey = 1.0,
                quote = null,
                color = COLOUR_YELLOW,
            ).id
        }
        jumpBus.post(foreignId)

        val vm = createViewModel()
        awaitReady(vm)
        // Give a wrong-book jump every chance to fire before asserting it did not.
        Thread.sleep(200)

        assertEquals("no engine movement", 0, fake!!.visited.size)
        assertNull("no pulse", vm.pulseTarget.value)
    }

    // ---- harness (mirrors ReaderHighlightRestoreTest) ----------------------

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
                annotationJumpBus = jumpBus,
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
        title = "Jump Book",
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

    /** N6-contract fake that records jumps, flashes and flash removals. */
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
        val visited = CopyOnWriteArrayList<ReadingLocation>()
        val removed = CopyOnWriteArrayList<String>()

        private val _progress = MutableStateFlow(ProgressSnapshot(currentPage = 1, totalPages = 40, fraction = 0f))
        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()
        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)

        override suspend fun goTo(location: ReadingLocation) {
            visited += location
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "Jumped.", from = from, next = null)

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

        override suspend fun removeHighlight(id: String) {
            removed += id
        }

        override fun close() = Unit
    }

    private fun fakeSession(): FakeSession =
        fake ?: FakeSession(bookId).also { fake = it }

    private companion object {
        const val COLOUR_YELLOW = -0x100
        const val COLOUR_BLUE = -0xffff00
        const val EPUB_LOCATOR_JSON = "{\"href\":\"chapter.xhtml\",\"type\":\"application/xhtml+xml\"}"
    }
}

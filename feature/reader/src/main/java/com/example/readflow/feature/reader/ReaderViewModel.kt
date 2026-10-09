package com.example.readflow.feature.reader

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.core.view.drawToBitmap
import android.view.KeyEvent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.LocationJson
import com.example.readflow.data.repository.SavedPosition
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.ReaderFragmentHost
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TocItem
import com.example.readflow.document.chapterLabelFor
import com.example.readflow.document.chapterProgressOf
import com.example.readflow.document.firstPositionsByHref
import com.example.readflow.model.ActiveTimeLedger
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import com.example.readflow.model.PdfAnchor
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.ReadingPace
import com.example.readflow.model.ReflowAnchor
import com.example.readflow.model.UniquePages
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Issue #8: the currently long-pressed PDF word — page + its 0..1 page-space
 * rect — until a highlight is created or the selection is replaced.
 */
data class PdfWordSelection(
    val page: Int,
    val words: List<String>,
    val rects: List<NormRect>,
)

/**
 * RP-150 (F9.1): the mark a jumped-to annotation should flash over — PDF
 * marks are drawn by the screen (Issue #8), so the pulse is a temporary
 * marker across [rects] on [page] until [PULSE_DURATION_MS] elapses.
 */
data class AnnotationPulse(
    val annotationId: String,
    val page: Int,
    val rects: List<NormRect>,
)

/**
 * RP-109: whatever the reader is currently marking — its anchor location, the
 * anchor JSON to persist, and the quoted text (selected words / engine text).
 * Shared by every mark the toolbar can create so highlights, strikes and notes
 * anchor identically.
 */
data class SelectionPayload(
    val location: ReadingLocation,
    val anchorJson: String,
    val quote: String?,
)

/**
 * RP-110 (F7): the 0-based page a scrub fraction lands on. Shared by the
 * scrubber's preview and its commit so the two can never disagree (rule 13 —
 * one formula, named, tested); a book with no page count reports 0 and the
 * caller keeps its position instead of guessing.
 */
fun pageIndexForFraction(fraction: Float, totalPages: Int): Int {
    if (totalPages <= 0) return 0
    return (fraction.coerceIn(0f, 1f) * (totalPages - 1)).roundToInt()
}

/**
 * RP-109 (F9.2): persisted mark type → engine style. NOTE/BOOKMARK/IMAGE never
 * map to a decoration (they carry no text mark), so they fall back to FILL.
 */
fun AnnotationType.toHighlightStyle(): HighlightStyle = when (this) {
    AnnotationType.UNDERLINE -> HighlightStyle.UNDERLINE
    AnnotationType.STRIKE -> HighlightStyle.STRIKE
    else -> HighlightStyle.FILL
}

/**
 * Issue #8 + RP-109: a persisted text mark's rects, drawn as an overlay while
 * reading. Rects come from the platform's glyph-accurate search bounds; [style]
 * decides how the overlay paints them (fill, underline, strike — PDF draws what
 * Readium cannot, ADR-006).
 */
data class PdfHighlightOverlay(
    val annotationId: String,
    val page: Int,
    val rects: List<NormRect>,
    val colorArgb: Int,
    val style: HighlightStyle = HighlightStyle.FILL,
)

/**
 * Issue #9: capture/tool state for the rendered PDF page. TEXT is the default
 * (tap zones + long-press word selection); DRAW and AREA replace the tap zones
 * with their tool layer; ERASER removes previously drawn strokes.
 */
enum class CaptureMode { NONE, TEXT, DRAW, ERASER, AREA }

/**
 * Issue #9: ink toolbar configuration — the user picks colour and width once
 * and every following stroke uses them until changed (issue #3 parity for ink).
 */
data class InkToolState(
    val colorArgb: Int = ReaderViewModel.DEFAULT_INK_COLOR,
    val widthDp: Float = ReaderViewModel.DEFAULT_INK_WIDTH_DP,
)

sealed interface ReaderUiState {
    data object Loading : ReaderUiState

    data class Ready(
        val book: Book,
        val progress: ProgressSnapshot,
        val settings: SettingsSnapshot,
        /** F6 time-left estimate source: rolling wpm from recent sessions. */
        val estimatedWpm: Int = ReadingPace.WPM_DEFAULT,
        val savedMessage: String? = null,
    ) : ReaderUiState

    data class Error(
        /** null = unknown failure; the screen resolves its generic copy. */
        val message: String?,
        val retryable: Boolean,
        val askPassword: Boolean = false,
    ) : ReaderUiState
}

/** Reader-relevant settings snapshot (hoisted once — UI never touches DataStore). */
data class SettingsSnapshot(
    val readerTheme: String,
    val tapZoneLeftPercent: Int,
    val tapZoneRightPercent: Int,
    val leftHanded: Boolean,
    val volumeKeyTurn: Boolean,
    /** F8: non-essential motion is removed when the user asks for reduced motion. */
    val reduceMotion: Boolean,
)

@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val bookRepository: BookRepository,
    private val annotationRepository: AnnotationRepository,
    private val engineFactory: DocumentEngineFactory,
    private val sessionRecorder: SessionRecorder,
    private val settingsRepository: SettingsRepository,
    /** RP-150 (F9.1): the Annotation Center's row tap, delivered as an id. */
    private val annotationJumpBus: AnnotationJumpBus,
    private val fileStore: com.example.readflow.data.files.FileStore,
    /** RP-104: writes that must outlive this scope (position flush on teardown). */
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    /**
     * RP-205 (BUILD_PLAN 140): `readflow://book/{id}/page/{page}` rides as the
     * typed route's optional `page` argument (null for every normal launch).
     */
    private val deepLinkPage: Int? = savedStateHandle[PAGE_ARG]

    /**
     * RP-107: every reader launch runs under this handler — a background failure
     * is logged (never delivered to the default handler, which would crash the
     * process) and the UI keeps the last good state instead of white-screening.
     */
    private val safeHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.w(LOG_TAG, "reader coroutine failed", throwable)
    }

    /** RP-107: one-shot guard so a double tap on Retry can't open two sessions. */
    private var openingJob: Job? = null

    private val _state = MutableStateFlow<ReaderUiState>(ReaderUiState.Loading)
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    /** F6: rolling reading speed for the "~N min left" label (loaded on open). */
    private var estimatedWpm: Int = ReadingPace.WPM_DEFAULT

    /** Fires once whenever position restore happens, so the UI can show "resumed" (F3). */
    private val _resumedAtPage = MutableStateFlow<Int?>(null)
    val resumedAtPage: StateFlow<Int?> = _resumedAtPage.asStateFlow()

    fun consumeResumedPage() {
        _resumedAtPage.value = null
    }

    private var session: DocumentSession? = null
    private var progressJob: Job? = null
    private var flushJob: Job? = null
    private var lastActivityReportAt: Long = 0L

    /**
     * RP-130 (F6): first scan position per reflow resource — the chapter starts.
     * The position list is static once the session is prepared, so the scan
     * runs once per session (off the main thread), keyed by the position count
     * it was built from, and every later emission reuses it.
     */
    private var reflowBounds: Map<String, Int> = emptyMap()
    private var reflowBoundsForPositions: Int? = null

    /**
     * RP-125 (WS-14.3): the last typography payload handed to the session, so
     * live settings changes re-apply only when the payload actually changed.
     */
    private var lastAppliedTypography: com.example.readflow.document.TypographyValues? = null

    /**
     * WS-7.3: small in-memory page window (current ±2); the rest streams on demand.
     * Evicted bitmaps are dropped, never `recycle()`d — the UI may still draw the
     * last-shown bitmap while a newer page loads, and on API ≥ 26 (minSdk 28)
     * bitmap pixels live on the GC-managed heap, so recycling is unsafe and pointless.
     */
    private val pageCache = object : LinkedHashMap<Int, Bitmap>(
        CACHE_INITIAL_CAPACITY, CACHE_LOAD_FACTOR, true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Bitmap>): Boolean =
            size > PAGE_CACHE_MAX_ENTRIES
    }

    /**
     * RP-110 (F7): scrubber preview renders, cached apart from [pageCache].
     * The two live at different scales, so sharing one map would serve a
     * thumbnail where the reader expects a full page (or evict the page the
     * reader is actually looking at while the user drags).
     */
    private val thumbnailCache = object : LinkedHashMap<Int, Bitmap>(
        THUMBNAIL_CACHE_MAX_ENTRIES, CACHE_LOAD_FACTOR, true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Bitmap>): Boolean =
            size > THUMBNAIL_CACHE_MAX_ENTRIES
    }

    /**
     * RP-110 (F7): where the reader was before the last big jump — what the
     * bottom bar's "Back to where I was" chip restores.
     */
    private val _preJumpLocation = MutableStateFlow<ReadingLocation?>(null)
    val preJumpLocation: StateFlow<ReadingLocation?> = _preJumpLocation.asStateFlow()

    /** One jump (the restore itself) must not re-arm the chip it just cleared. */
    private var suppressPreJumpOnce = false

    /** Position-save debounce (D14: ~1 s). */
    private var persistJob: Job? = null

    /** Timestamp of the last successful position write (D14 max-interval guard). */
    private var lastPersistAt: Long = 0L

    /** WS-7 scroll tracking: last quantised offset published + trailing publish job. */
    private var lastScrollStep: Int = SCROLL_STEP_UNKNOWN
    private var lastScrollPublishAt: Long = 0L
    private var scrollTrailingJob: Job? = null

    private var uniqueTracker: UniquePages.Tracker = UniquePages.Tracker()

    /**
     * F6: the furthest page reached — **1-based** (same base as
     * `ProgressSnapshot.currentPage`; `ReadingLocation.Pdf.page` is 0-based and
     * must be converted before it is compared here). Seeded from the stored
     * value on open and never lowered (RP-106).
     */
    private var furthestPage: Int = 0

    /**
     * RP-105: epoch millis of the last position write this session made — a
     * returning reader adopts a saved position only when it is newer.
     */
    private var lastPersistAtEpochMs: Long = 0L

    /** F4/N6: EPUB sessions expose an engine-owned reader surface; PDF does not. */
    val readerHost: ReaderFragmentHost? get() = session?.readerFragmentHost

    // ---- Issue #8: PDF word selection + highlight overlays -----------------

    private val _pdfWordSelection = MutableStateFlow<PdfWordSelection?>(null)

    /** The long-pressed word on the rendered PDF page (null when none). */
    val pdfWordSelection: StateFlow<PdfWordSelection?> = _pdfWordSelection.asStateFlow()

    /**
     * Issue #3: the last-used highlight colour — remembered across highlights
     * AND across sessions, so new highlights reuse it until the user picks
     * another colour.
     */
    private val _lastHighlightColor = MutableStateFlow(DEFAULT_HIGHLIGHT_COLOR)

    /** Last-used highlight colour (observed by the UI colour bar + chips). */
    val lastHighlightColor: StateFlow<Int> = _lastHighlightColor.asStateFlow()

    /**
     * Persisted text marks with rects for the current book — drawn as overlays.
     * RP-109: fills, underlines and strikes all render through the same rects,
     * so one flow feeds every style the toolbar can create.
     */
    val pdfHighlightOverlays: StateFlow<List<PdfHighlightOverlay>> = annotationRepository
        .observe(bookId, null)
        .map { list ->
            list.filter { it.type in TEXT_MARK_TYPES }.mapNotNull { annotation ->
                runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }.getOrNull()
                    ?.takeIf { it.rects.isNotEmpty() }
                    ?.let { anchor ->
                        PdfHighlightOverlay(
                            annotationId = annotation.id,
                            page = anchor.page,
                            rects = anchor.rects,
                            colorArgb = annotation.color ?: DEFAULT_HIGHLIGHT_COLOR,
                            style = annotation.type.toHighlightStyle(),
                        )
                    }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Issue #8: long-press on the rendered page — highlights the word under the
     * point when the platform can map text geometry (API 31+ via the extension-13
     * renderer or API 35+ natively; scanned PDFs stay honestly unselectable).
     */
    fun onPdfWordTap(page: Int, normX: Float, normY: Float) {
        val s = session ?: return
        viewModelScope.launch(context = safeHandler) {
            val coarse = runCatching { s.wordAt(page, normX, normY) }.getOrNull()
                ?: return@launch
            // Audit gap fix: refine the anchor with glyph-accurate search bounds
            // so the highlight hugs the ink (multi-line words included); the
            // coarse line-box estimate remains the fallback. The same word often
            // appears several times per page — pick the occurrence nearest the point.
            var best: com.example.readflow.document.PdfTextHit? = null
            var bestDistance = Float.MAX_VALUE
            for (occurrence in 0 until MAX_OCCURRENCE_PROBES) {
                val hit = runCatching { s.wordRectsFor(page, coarse.word, occurrence) }.getOrNull() ?: break
                val rect = hit.rects.firstOrNull() ?: continue
                val dx = (rect.l + rect.r) / 2f - normX
                val dy = (rect.t + rect.b) / 2f - normY
                val distance = dx * dx + dy * dy
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = hit
                }
            }
            _pdfWordSelection.value = PdfWordSelection(
                page = page,
                words = listOf(coarse.word),
                rects = best?.rects ?: listOf(coarse.rect),
            )
        }
    }

    fun clearPdfWordSelection() {
        _pdfWordSelection.value = null
    }

    /**
     * Issue #3: remembers the picked highlight colour for every following
     * highlight (in this session and after a restart via DataStore).
     */
    fun onHighlightColorPicked(color: Int) {
        _lastHighlightColor.value = color
        viewModelScope.launch(context = safeHandler) { runCatching { settingsRepository.setLastHighlightColor(color) } }
    }

    /** Removes a highlight directly from the page overlay path (soft, undoable). */
    fun deleteHighlightById(id: String) {
        viewModelScope.launch(context = safeHandler) {
            annotationRepository.softDelete(id)
            session?.removeHighlight(id)
        }
        _selectedMark.value = null
    }

    // ---- RP-109: highlight mini-menu (F9.2) --------------------------------

    private val _selectedMark = MutableStateFlow<Annotation?>(null)

    /** The mark the mini-menu is open for (PDF page tap / EPUB decoration tap). */
    val selectedMark: StateFlow<Annotation?> = _selectedMark.asStateFlow()

    /**
     * Opens the mini-menu for [annotationId]. Only live text marks qualify, so a
     * decoration tapped after its row was deleted simply does nothing.
     */
    fun onMarkTapped(annotationId: String) {
        viewModelScope.launch(context = safeHandler) {
            _selectedMark.value = runCatching { annotationRepository.get(annotationId) }
                .getOrNull()
                ?.takeIf { it.type in TEXT_MARK_TYPES && it.deletedAt == null }
        }
    }

    /**
     * RP-109 (F9.2): hit-tests a tap on a rendered PDF page against the drawn
     * mark rects (0..1 page space). Returns true when a mark was hit — the
     * caller then skips the page-zone behaviour (chrome toggle / page turn).
     */
    fun onMarkTap(page: Int, normX: Float, normY: Float): Boolean {
        val hit = pdfHighlightOverlays.value.firstOrNull { overlay ->
            overlay.page == page &&
                overlay.rects.any { rect ->
                    normX in rect.l..rect.r && normY in rect.t..rect.b
                }
        } ?: return false
        onMarkTapped(hit.annotationId)
        return true
    }

    fun dismissMarkMenu() {
        _selectedMark.value = null
    }

    /**
     * RP-109: recolours an existing mark — the row is updated (the overlay flow
     * repaints PDF from it) and reflowable books get the decoration re-applied
     * in the new tint.
     */
    fun recolorMark(annotation: Annotation, color: Int) {
        _selectedMark.value = annotation.copy(color = color)
        viewModelScope.launch(context = safeHandler) {
            runCatching {
                annotationRepository.update(annotation.copy(color = color))
                val location = locationOfAnchor(annotation)
                if (location != null) {
                    session?.applyHighlight(
                        annotation.id,
                        location,
                        color,
                        annotation.type.toHighlightStyle(),
                    )
                }
            }
        }
    }

    /**
     * RP-109 (F9.3): attaches or replaces the note on an existing mark — the
     * mini-menu's "note" annotates the tapped mark rather than creating a
     * second standalone note. RP-157: reports the outcome; a failed update
     * rolls the optimistic note back so the editor's Retry re-runs an
     * honest write instead of showing success the database never saw.
     */
    suspend fun saveMarkNote(annotation: Annotation, text: String): Boolean {
        val note = text.trim().takeIf { it.isNotEmpty() && it.length <= MAX_NOTE_CHARS }
            ?: return false
        _selectedMark.value = annotation.copy(noteText = note)
        return try {
            annotationRepository.update(annotation.copy(noteText = note))
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            _selectedMark.value = annotation
            // See saveNote: caller cancellation propagates, Room-level
            // cancellation is a failed write reported to the editor.
            if (!kotlin.coroutines.coroutineContext.isActive) throw e
            false
        } catch (e: Exception) {
            _selectedMark.value = annotation
            false
        }
    }

    // ---- Issue #9: draw-on-page + area screenshot annotations ---------------

    private val _captureMode = MutableStateFlow(CaptureMode.NONE)

    /** Active tool over the rendered page (PDF only). */
    val captureMode: StateFlow<CaptureMode> = _captureMode.asStateFlow()

    /** Issue #9: ink colour + width chosen in the toolbar; applied to new strokes. */
    private val _inkTool = MutableStateFlow(InkToolState())

    /** Current ink tool state (colour + width) for the draw toolbar. */
    val inkTool: StateFlow<InkToolState> = _inkTool.asStateFlow()

    /**
     * Issue #9: live ink strokes for THIS book, from the IMAGE annotations'
     * persisted anchors — the page overlay draws them again after a page turn,
     * process death, or app restart (they previously vanished — user issue #5).
     */
    val inkStrokes: StateFlow<List<Pair<Int, List<InkStroke>>>> = annotationRepository
        .observe(bookId, AnnotationType.IMAGE)
        .map { list ->
            list.mapNotNull { annotation ->
                runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }.getOrNull()
                    ?.takeIf { anchor -> anchor.ink.isNotEmpty() }
                    ?.let { anchor -> anchor.page to anchor.ink }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _captureInFlight = MutableStateFlow(false)
    val captureInFlight: StateFlow<Boolean> = _captureInFlight.asStateFlow()

    /**
     * RP-123 (Issue #5): the annotated-PDF export's OWN busy flag. The export
     * used to share `_captureInFlight`, so it wore capture's spinners and was
     * silently skipped whenever a capture was running (and a capture was
     * skipped during an export) — two ops, one flag, both lied to the UI.
     */
    private val _exportInFlight = MutableStateFlow(false)
    val exportInFlight: StateFlow<Boolean> = _exportInFlight.asStateFlow()

    fun setCaptureMode(mode: CaptureMode) {
        _captureMode.value = mode
        if (mode == CaptureMode.NONE) _pdfWordSelection.value = null
    }

    /** Issue #9: toolbar colour/width pick for new ink. */
    fun setInkTool(colorArgb: Int, widthDp: Float) {
        _inkTool.value = InkToolState(colorArgb, widthDp)
    }

    /** Issue #9 (eraser): soft-deletes the drawing annotation holding [stroke]. */
    fun eraseStroke(page: Int, stroke: InkStroke) {
        viewModelScope.launch(context = safeHandler) {
            val target = annotationRepository.observe(bookId, AnnotationType.IMAGE).first()
                .firstOrNull { annotation ->
                    runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }.getOrNull()
                        ?.let { it.page == page && it.ink.any { s -> s == stroke } } == true
                } ?: return@launch
            annotationRepository.softDelete(target.id)
        }
    }

    /** Issue #9: erase everything drawn on [page] (one-tap cleanup). */
    fun clearInkOnPage(page: Int) {
        viewModelScope.launch(context = safeHandler) {
            annotationRepository.observe(bookId, AnnotationType.IMAGE).first()
                .filter { annotation ->
                    runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }.getOrNull()
                        ?.let { it.page == page && it.ink.isNotEmpty() } == true
                }
                .forEach { annotationRepository.softDelete(it.id) }
        }
    }

    /**
     * Issue #9 (F9.4-analogue for PDF): persists a freehand drawing both ways —
     * the strokes live in the IMAGE annotation's anchor (so the ink overlay
     * re-renders on every visit — user issue #5) AND a flattened PNG crop is
     * attached as media (so the drawing shows in the annotations list/export).
     * Points are 0..1 page-space coordinates; the crop maps onto a fresh ≥ 2×
     * re-render so the saved ink stays sharp.
     */
    fun saveDrawing(page: Int, strokes: List<InkStroke>) {
        val flat = strokes.flatMap { it.points }
        if (flat.size < DRAW_MIN_POINTS) return
        val s = session ?: return
        if (!_captureInFlight.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(context = safeHandler) {
            try {
                val minX = flat.minOf { it.x }
                val maxX = flat.maxOf { it.x }
                val minY = flat.minOf { it.y }
                val maxY = flat.maxOf { it.y }
                // Flattened crop with ink baked in — the list/export preview.
                val bitmap = s.renderFlattenedPage(page, CROP_RENDER_SCALE, strokes)
                var mediaPath: String? = null
                if (bitmap != null) {
                    val crop = android.graphics.Bitmap.createBitmap(
                        bitmap,
                        ((minX - INK_PADDING) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1),
                        ((minY - INK_PADDING) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1),
                        ((maxX - minX + 2 * INK_PADDING) * bitmap.width).toInt()
                            .coerceIn(1, bitmap.width),
                        ((maxY - minY + 2 * INK_PADDING) * bitmap.height).toInt()
                            .coerceIn(1, bitmap.height),
                    )
                    mediaPath = persistPng(crop, "$bookId-draw-${System.currentTimeMillis()}.png")
                }
                val location = ReadingLocation.Pdf(page = page)
                val snapshot = s.progress.value
                annotationRepository.create(
                    bookId = bookId,
                    type = AnnotationType.IMAGE,
                    anchorJson = Mappers.pdfAnchorToJson(
                        PdfAnchor(page = page, rects = emptyList(), quote = null, ink = strokes),
                    ),
                    sortKey = sortKeyFor(location, snapshot),
                    quote = null,
                    color = strokes.lastOrNull()?.colorArgb,
                    mediaPath = mediaPath,
                )
                _captureMode.value = CaptureMode.NONE
            } finally {
                _captureInFlight.value = false
            }
        }
    }

    /**
     * Issue #5: exports the annotated PDF — every page is re-rendered at the
     * export scale with the book's ink strokes baked in, written through
     * `PdfDocument`, and streamed to the user-picked SAF destination. No
     * storage permission (N-permissions); the original file is never modified
     * (N3: never touch user files — the export is a NEW document).
     */
    fun exportAnnotatedPdf(destination: android.net.Uri) {
        val s = session ?: return
        if (!_exportInFlight.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(context = safeHandler) {
            var staged: java.io.File? = null
            var completed = false
            var failed = false
            try {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val doc = android.graphics.pdf.PdfDocument()
                    try {
                        for (pageIndex in 0 until s.progress.value.totalPages) {
                            val bitmap = s.renderFlattenedPage(pageIndex, EXPORT_RENDER_SCALE, inkOnPage(pageIndex))
                                ?: continue
                            val pageInfo = android.graphics.pdf.PdfDocument.PageInfo
                                .Builder(bitmap.width, bitmap.height, pageIndex + EXPORT_PAGE_BASE)
                                .create()
                            val page = doc.startPage(pageInfo)
                            page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                            doc.finishPage(page)
                            bitmap.recycle()
                        }
                        // RP-187: tracked before any byte is written, so a
                        // half-written staged PDF can be cleaned up on failure.
                        val written = fileStore.annotationsDir
                            .resolve("$bookId-annotated-${System.currentTimeMillis()}.pdf")
                        staged = written
                        java.io.FileOutputStream(written).use { out ->
                            doc.writeTo(out)
                            out.fd.sync()
                        }
                        appContext.contentResolver.openOutputStream(destination, "wt")?.use { out ->
                            written.inputStream().use { it.copyTo(out) }
                            out.flush()
                        } ?: throw java.io.IOException("Couldn't open export destination")
                        written.delete()
                        completed = true
                    } finally {
                        doc.close()
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // RP-187: the cause is logged, never swallowed.
                android.util.Log.e(LOG_TAG, "annotated PDF export failed", e)
                failed = true
            } finally {
                // RP-187: a concluded export that never reached SAF owns no
                // staged file — its timestamped name would orphan it forever.
                if (!completed) staged?.let { runCatching { it.delete() } }
                _exportInFlight.value = false
            }
            _exportFailed.value = failed
        }
    }

    /** Issue #5: one-shot toast state for the annotated-PDF export. */
    private val _exportFailed = MutableStateFlow(false)
    val exportFailed: StateFlow<Boolean> = _exportFailed.asStateFlow()

    fun consumeExportFailure() {
        _exportFailed.value = false
    }

    /** Ink strokes recorded on [page] (from the live annotations stream). */
    private fun inkOnPage(page: Int): List<InkStroke> =
        inkStrokes.value.filter { it.first == page }.flatMap { it.second }

    /**
     * Issue #9 (F9.5): captures the dragged region as an area screenshot — the
     * PDF is re-rendered at ≥ 2× display density (sharp, re-croppable anchor)
     * and stored as a CROP annotation with the PdfAnchor rect.
     */
    fun saveAreaCrop(page: Int, rect: NormRect) {
        val s = session ?: return
        if (!_captureInFlight.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(context = safeHandler) {
            try {
                val bitmap = s.renderRegion(page, rect, CROP_RENDER_SCALE)
                if (bitmap != null) {
                    val location = ReadingLocation.Pdf(page = page)
                    val snapshot = s.progress.value
                    val mediaPath = persistPng(bitmap, "$bookId-crop-${System.currentTimeMillis()}.png")
                    annotationRepository.create(
                        bookId = bookId,
                        type = AnnotationType.CROP,
                        anchorJson = Mappers.pdfAnchorToJson(
                            PdfAnchor(page = page, rects = listOf(rect), quote = null),
                        ),
                        sortKey = sortKeyFor(location, snapshot),
                        quote = null,
                        mediaPath = mediaPath,
                    )
                }
                _captureMode.value = CaptureMode.NONE
            } finally {
                _captureInFlight.value = false
            }
        }
    }

    /**
     * Issue #9 gap fix (F9.5 reflow path): captures the EPUB container view at
     * screen resolution — the documented F9.5 limitation for toolkit-rendered
     * content — and stores it as a CROP annotation. The rect is 0..1 across the
     * captured view; the snapshot is taken on the UI thread (view capture), the
     * crop + write happen off it.
     */
    fun saveReflowAreaCrop(rect: NormRect, view: android.view.View) {
        val s = session ?: return
        if (!_captureInFlight.compareAndSet(expect = false, update = true)) return
        // View capture must happen on the UI thread while the view is live.
        val snapshot = runCatching { view.drawToBitmap() }.getOrNull()
        if (snapshot == null) {
            _captureInFlight.value = false
            return
        }
        viewModelScope.launch(context = safeHandler) {
            try {
                val l = (rect.l.coerceIn(0f, 1f) * snapshot.width).toInt()
                    .coerceIn(0, (snapshot.width - 1).coerceAtLeast(0))
                val t = (rect.t.coerceIn(0f, 1f) * snapshot.height).toInt()
                    .coerceIn(0, (snapshot.height - 1).coerceAtLeast(0))
                val w = ((rect.r - rect.l).coerceIn(0f, 1f) * snapshot.width).toInt()
                    .coerceIn(1, snapshot.width - l)
                val h = ((rect.b - rect.t).coerceIn(0f, 1f) * snapshot.height).toInt()
                    .coerceIn(1, snapshot.height - t)
                val crop = android.graphics.Bitmap.createBitmap(snapshot, l, t, w, h)
                val location = s.currentLocation()
                val progress = s.progress.value
                val mediaPath = persistPng(crop, "$bookId-crop-${System.currentTimeMillis()}.png")
                annotationRepository.create(
                    bookId = bookId,
                    type = AnnotationType.CROP,
                    anchorJson = anchorJsonFor(location),
                    sortKey = sortKeyFor(location, progress),
                    quote = null,
                    mediaPath = mediaPath,
                )
                _captureMode.value = CaptureMode.NONE
            } finally {
                _captureInFlight.value = false
            }
        }
    }

    /** Atomic image write into app-private annotation storage; returns the path.
     *  Format follows the file extension: .png → PNG, .webp → WebP. */
    private suspend fun persistImage(bitmap: android.graphics.Bitmap, name: String): String? {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val target = fileStore.annotationsDir.resolve(name)
            val bytes = java.io.ByteArrayOutputStream().use { out ->
                when {
                    name.endsWith(".webp") -> {
                        val format = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            android.graphics.Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            android.graphics.Bitmap.CompressFormat.WEBP
                        }
                        bitmap.compress(format, WEBP_QUALITY, out)
                    }
                    else -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
                }
                out.toByteArray()
            }
            fileStore.writeAtomic(target, bytes)
            target.absolutePath
        }
    }

    private suspend fun persistPng(bitmap: android.graphics.Bitmap, name: String): String? =
        persistImage(bitmap, name)

    /**
     * F9.4 image attach: decodes the user-picked image (Photo Picker — no
     * storage permission), downsamples to ≤ 2048 px on the long edge, and
     * re-encodes WebP — the re-encode strips all EXIF metadata (privacy §7.3).
     * Stored as an IMAGE annotation pinned at the current position.
     */
    fun attachImage(uri: android.net.Uri) {
        val s = session ?: return
        if (!_captureInFlight.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(context = safeHandler) {
            try {
                val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { decodeDownscaled(uri) }.getOrNull()
                } ?: return@launch
                val location = s.currentLocation()
                val progress = s.progress.value
                val mediaPath = persistImage(bitmap, "$bookId-image-${System.currentTimeMillis()}.webp")
                if (mediaPath != null) {
                    annotationRepository.create(
                        bookId = bookId,
                        type = AnnotationType.IMAGE,
                        anchorJson = anchorJsonFor(location),
                        sortKey = sortKeyFor(location, progress),
                        quote = null,
                        mediaPath = mediaPath,
                    )
                }
            } finally {
                _captureInFlight.value = false
            }
        }
    }

    /** Decodes [uri] sampled so the long edge is ≤ [ATTACH_MAX_EDGE_PX]. */
    private fun decodeDownscaled(uri: android.net.Uri): android.graphics.Bitmap? {
        val resolver = appContext.contentResolver
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { input ->
            android.graphics.BitmapFactory.decodeStream(input, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ATTACH_MAX_EDGE_PX) sample *= 2
        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use { input ->
            android.graphics.BitmapFactory.decodeStream(input, null, options)
        }
    }

    // ---- F9.8/F9.3: bookmarks & notes at the current position -------------

    /** Bookmarks for this book, keyed by id; the UI checks membership for the toggle state. */
    val bookmarks: StateFlow<List<Annotation>> = annotationRepository
        .observe(bookId, AnnotationType.BOOKMARK)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** True when a bookmark exists at the current location (top-bar toggle state). */
    fun bookmarkedAtCurrentLocation(bookmarks: List<Annotation>): Boolean {
        val s = session ?: return false
        val anchor = anchorJsonFor(s.currentLocation())
        return bookmarks.any { it.anchorJson == anchor }
    }

    /**
     * F9.8: toggle a bookmark at the current position. RP-126: the label is
     * the chapter it sits in (spec "auto-label with chapter"); identity is
     * the stored anchor, so toggling matches whatever the label says - a
     * chapter-less document behaves exactly the same. D9 display numbering
     * comes from the repository, not from the label.
     */
    fun toggleBookmark() {
        val s = session ?: return
        val location = s.currentLocation()
        val anchor = anchorJsonFor(location)
        val snapshot = s.progress.value
        viewModelScope.launch(context = safeHandler) {
            val existing = bookmarks.value.firstOrNull { it.anchorJson == anchor }
            if (existing != null) {
                annotationRepository.softDelete(existing.id)
            } else {
                annotationRepository.create(
                    bookId = bookId,
                    type = AnnotationType.BOOKMARK,
                    anchorJson = anchor,
                    sortKey = sortKeyFor(location, snapshot),
                    quote = null,
                    label = chapterLabelFor(_toc.value, location),
                )
            }
        }
    }

    /**
     * F9.3: save a standalone note pinned at the current position. RP-109: a
     * note written from the selection toolbar pins to that selection instead
     * (with its quote), so "Note" in the toolbar annotates exactly the marked
     * text rather than wherever the reader happens to be. RP-157: suspends
     * and reports the outcome so the dialog can save-then-close — a failed
     * write returns false and keeps the draft behind Retry.
     */
    suspend fun saveNote(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.length > MAX_NOTE_CHARS) return false
        val s = session ?: return false
        return try {
            val payload = resolveSelection(s)
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.NOTE,
                anchorJson = payload.anchorJson,
                sortKey = sortKeyFor(payload.location, s.progress.value),
                quote = payload.quote,
                noteText = trimmed,
            )
            s.clearSelection()
            _pdfWordSelection.value = null
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A cancellation of our caller (dialog dismissed mid-save) must
            // still propagate; a Room-level cancellation (database closed)
            // is a failed write while the caller is alive — reported false.
            if (!kotlin.coroutines.coroutineContext.isActive) throw e
            false
        } catch (e: Exception) {
            false
        }
    }

    // ---- F9.2: highlights from text selection ------------------------------

    /**
     * Re-applies every persisted text mark of this book to the fresh session.
     * RP-134: applied in [HIGHLIGHT_RESTORE_BATCH_SIZE]-mark batches with a
     * [yield] between them, so a book with ~1 000 marks cannot monopolise the
     * dispatcher for the whole restore - and nothing is capped or dropped:
     * every mark still reaches the session.
     */
    private fun restoreHighlights(s: DocumentSession) {
        viewModelScope.launch(context = safeHandler) {
            runCatching {
                annotationRepository.observeAllTypes(bookId).first()
                    .filter { it.type in TEXT_MARK_TYPES && it.deletedAt == null }
                    .chunked(HIGHLIGHT_RESTORE_BATCH_SIZE)
                    .forEach { batch ->
                        batch.forEach { annotation ->
                            val location = locationOfAnchor(annotation) ?: return@forEach
                            annotation.color?.let { colour ->
                                s.applyHighlight(
                                    annotation.id,
                                    location,
                                    colour,
                                    annotation.type.toHighlightStyle(),
                                )
                            }
                        }
                        yield()
                    }
            }
        }
    }

    /**
     * RP-109: a mark's anchor (D8 — `PdfAnchor` / `ReflowAnchor`) back into a
     * location the engine can decorate. `anchorJson` is NOT a ReadingLocation
     * blob: decoding it as one threw for the very first mark and the outer
     * `runCatching` swallowed it, so no decoration ever came back after a
     * reopen (red-verified before this fix). Rows whose anchor cannot be read
     * are skipped individually instead of aborting the whole restore.
     */
    private fun locationOfAnchor(annotation: Annotation): ReadingLocation? {
        val raw = annotation.anchorJson
        if (raw.isBlank()) return null
        runCatching { Mappers.reflowAnchorFromJson(raw) }.getOrNull()
            ?.takeIf { it.locatorJson.isNotBlank() }
            ?.let { anchor ->
                return ReadingLocation.Reflow(anchor.locatorJson, position = 0, totalProgression = 0f)
            }
        runCatching { Mappers.pdfAnchorFromJson(raw) }.getOrNull()
            ?.let { anchor -> return ReadingLocation.Pdf(page = anchor.page) }
        // Rows written by builds that stored a location instead of an anchor.
        return runCatching { Mappers.locationFromJson(raw) }.getOrNull()
    }

    /**
     * RP-109 (F9.2): creates a text mark from the current selection — the
     * long-pressed word's rects for PDF, the engine selection otherwise — with
     * the style the toolbar asked for. Persists via AnnotationRepository
     * (D8/D9), renders the decoration through the engine, then clears the
     * selection. Strike is refused on reflowable books because Readium 3.3.0
     * cannot draw one (ADR-006) — no unrenderable row is ever persisted.
     *
     * `color` is required for colourable marks (HIGHLIGHT/UNDERLINE/STRIKE) and
     * ignored for NOTE, which carries no decoration.
     */
    fun createAnnotation(type: AnnotationType, color: Int? = null) {
        val s = session ?: return
        viewModelScope.launch(context = safeHandler) {
            val payload = resolveSelection(s)
            if (type == AnnotationType.STRIKE && payload.location !is ReadingLocation.Pdf) {
                s.clearSelection()
                return@launch
            }
            val created = annotationRepository.create(
                bookId = bookId,
                type = type,
                anchorJson = payload.anchorJson,
                sortKey = sortKeyFor(payload.location, s.progress.value),
                quote = payload.quote,
                color = color,
            )
            if (type in TEXT_MARK_TYPES) {
                color?.let { s.applyHighlight(created.id, payload.location, it, type.toHighlightStyle()) }
            }
            s.clearSelection()
            _pdfWordSelection.value = null
        }
    }

    /**
     * RP-109 (F9.2): what Copy, Share and selection-search act on — the pressed
     * PDF words, else the engine's selected text — or null when the format
     * cannot report one (honest null: those actions are then not offered).
     */
    suspend fun selectionText(): String? {
        _pdfWordSelection.value?.words?.joinToString(" ")?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { session?.selectedText() }.getOrNull()
    }

    /**
     * RP-109: seeds the search with the current selection so the reader can
     * jump from a selected phrase to every other occurrence (F9/F7 hand-off).
     */
    fun searchSelection() {
        viewModelScope.launch(context = safeHandler) {
            val text = selectionText()?.takeIf { it.isNotBlank() } ?: return@launch
            onSearchQuery(text)
        }
    }

    /**
     * RP-109: whether the toolbar may offer Strike. PDF marks are painted by the
     * app's own overlay and can strike; Readium 3.3.0 has no strike style, so
     * EPUB never shows the action (ADR-006).
     */
    val strikeAvailable: Boolean
        get() = session?.currentLocation() is ReadingLocation.Pdf

    /** Anchored payload of whatever is currently selected (PDF words first). */
    private suspend fun resolveSelection(s: DocumentSession): SelectionPayload {
        val wordSelection = _pdfWordSelection.value
        if (wordSelection != null) {
            // Issue #8: anchor precisely on the pressed word(s).
            return SelectionPayload(
                location = ReadingLocation.Pdf(page = wordSelection.page),
                anchorJson = Mappers.pdfAnchorToJson(
                    PdfAnchor(page = wordSelection.page, rects = wordSelection.rects, quote = null),
                ),
                quote = wordSelection.words.joinToString(" ").takeIf { it.isNotBlank() },
            )
        }
        val location = s.currentSelection() ?: s.currentLocation()
        return SelectionPayload(
            location = location,
            anchorJson = anchorJsonFor(location),
            quote = runCatching { s.selectedText() }.getOrNull()?.takeIf { it.isNotBlank() },
        )
    }

    // ---- F7: table of contents & in-book search ---------------------------

    private val _toc = MutableStateFlow<List<TocItem>>(emptyList())

    /** TOC of the open document (PDF: outline if available; reflow: headings). */
    val toc: StateFlow<List<TocItem>> = _toc.asStateFlow()

    /** F7 search: incremental query → engine hits with snippets and page labels. */
    private val _searchResults = MutableStateFlow<List<SearchHit>>(emptyList())
    val searchResults: StateFlow<List<SearchHit>> = _searchResults.asStateFlow()

    /**
     * RP-127 (F7): which published hit next/prev are stepping from, or -1
     * before the first step. Reset whenever the query changes or closes.
     */
    private val _searchIndex = MutableStateFlow(-1)
    val searchIndex: StateFlow<Int> = _searchIndex.asStateFlow()

    private var searchJob: Job? = null

    fun onSearchQuery(query: String) {
        val s = session ?: return
        searchJob?.cancel()
        _searchIndex.value = -1
        if (query.isBlank()) {
            _searchResults.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch(context = safeHandler) {
            // RP-127 (F7): settle before searching; the cancel above makes a
            // burst of typing one query for the final text, not one per key.
            delay(SEARCH_DEBOUNCE_MS)
            val hits = runCatching { s.search(query) }.getOrDefault(emptyList())
            // RP-127: publish list-local identities so result rows keyed on
            // SearchHit.id can never collide on duplicate excerpts.
            _searchResults.value = hits.mapIndexed { index, hit -> hit.copy(id = index.toString()) }
            // Issue #8: land on the first hit's page so the on-page markers are
            // immediately visible without a manual jump.
            (hits.firstOrNull()?.location as? ReadingLocation.Pdf)?.let { hitLocation ->
                if ((s.currentLocation() as? ReadingLocation.Pdf)?.page != hitLocation.page) {
                    runCatching { goToLocation(hitLocation) }
                }
            }
        }
    }

    fun closeSearch() {
        searchJob?.cancel()
        _searchResults.value = emptyList()
        _searchIndex.value = -1
    }

    /**
     * RP-127 (F7): step forward through the published results, wrapping at the
     * end, and jump the reader there. From "no current hit" the first press
     * lands on the first result.
     */
    fun nextSearchResult() = stepSearchResult(+1)

    /** RP-127 (F7): like [nextSearchResult], but backwards and wrapping to the last hit. */
    fun previousSearchResult() = stepSearchResult(-1)

    private fun stepSearchResult(step: Int) {
        val results = _searchResults.value
        if (results.isEmpty()) return
        val current = _searchIndex.value
        val target = when {
            current < 0 && step > 0 -> 0
            current < 0 -> results.lastIndex
            else -> (current + step + results.size) % results.size
        }
        _searchIndex.value = target
        goToLocation(results[target].location)
    }

    /** Jump to a search hit / TOC entry — both carry a ReadingLocation. */
    fun goToLocation(location: ReadingLocation) {
        val s = session ?: return
        viewModelScope.launch(context = safeHandler) {
            val from = s.currentLocation()
            val fractionBefore = s.progress.value.fraction
            s.goTo(location)
            // RP-110 (F7): a jump across enough of the book remembers where the
            // reader came from, so the bottom bar can offer a way back. Both
            // engines publish progress synchronously inside goTo, so the delta
            // is real; the restore itself suppresses exactly one measurement.
            if (suppressPreJumpOnce) {
                suppressPreJumpOnce = false
            } else if (abs(s.progress.value.fraction - fractionBefore) >= BIG_JUMP_FRACTION) {
                _preJumpLocation.value = from
            }
            val snapshot = s.progress.value
            furthestPage = maxOf(furthestPage, snapshot.currentPage)
            resetScrollTracking()
            // Every format persists a jump: casting to Pdf here silently dropped
            // every EPUB TOC/search jump, so reflow positions never reached Room.
            schedulePersist(s, location)
        }
    }

    // ---- RP-150 (F9.1): Annotation Center row -> jump + pulse ----------------

    /**
     * RP-150: which PDF mark to flash — the screen draws PDF marks itself
     * (Issue #8), so it needs the page and rects; reflow flashes through the
     * engine instead and never sets this.
     */
    private val _pulseTarget = MutableStateFlow<AnnotationPulse?>(null)
    val pulseTarget: StateFlow<AnnotationPulse?> = _pulseTarget.asStateFlow()

    /** RP-150: the tapped row waiting for its session; consumed exactly once. */
    private var pendingJumpId: String? = null

    /** RP-150: clears one-shot pulses after [PULSE_DURATION_MS]. */
    private var pulseClearJob: Job? = null

    init {
        viewModelScope.launch(context = safeHandler) {
            annotationJumpBus.annotationId.collect { id ->
                if (id == null) return@collect
                // Consumed even when no session exists yet — pendingJumpId
                // carries it through open(); a stale id just misses in Room.
                annotationJumpBus.consume()
                pendingJumpId = id
                tryJumpToPending()
            }
        }
    }

    /**
     * RP-150 (F9.1): jump to the tapped annotation's anchor and pulse it.
     * No-op until the session exists — `open()` retries after the position
     * restore, so a tap that arrives mid-open still wins over the restore.
     */
    private fun tryJumpToPending() {
        val id = pendingJumpId ?: return
        if (session == null) return
        pendingJumpId = null
        viewModelScope.launch(context = safeHandler) {
            val annotation = runCatching { annotationRepository.get(id) }
                .getOrNull()
                ?.takeIf { it.deletedAt == null }
                ?: return@launch
            // A stale slot pointing at another book must never move this reader.
            if (annotation.bookId != bookId) return@launch
            val anchor = locationOfAnchor(annotation) ?: return@launch
            // The tap is a jump, not a resume — don't offer the resume chip.
            _resumedAtPage.value = null
            goToLocation(jumpLocationOf(annotation, anchor))
            startPulse(annotation)
        }
    }

    /**
     * RP-150: where the mark sits — PDF centres on the anchor rects' vertical
     * middle (yFraction is what the pager scrolls to), reflow rides its locator.
     */
    private fun jumpLocationOf(annotation: Annotation, location: ReadingLocation): ReadingLocation {
        if (location !is ReadingLocation.Pdf) return location
        val rects = runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }
            .getOrNull()?.rects
            .orEmpty()
        if (rects.isEmpty()) return location
        val middle = (rects.minOf { it.t } + rects.maxOf { it.b }) / 2f
        return location.copy(yFraction = middle.coerceIn(0f, 1f))
    }

    /**
     * RP-150 (F9.1): flash the mark for [PULSE_DURATION_MS] — reflow through a
     * temporary engine highlight, PDF by publishing [pulseTarget] (the screen
     * pulses the rects over the page). Reduced motion skips the flash only;
     * the jump itself always happens.
     */
    private suspend fun startPulse(annotation: Annotation) {
        pulseClearJob?.cancel()
        _pulseTarget.value = null
        val reduced = runCatching { settingsRepository.settings.first() }
            .getOrNull()?.reduceMotion == true
        if (reduced) return
        val s = session ?: return
        val location = locationOfAnchor(annotation) ?: return
        if (location is ReadingLocation.Pdf) {
            val rects = runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }
                .getOrNull()?.rects
                .orEmpty()
            if (rects.isEmpty()) return
            _pulseTarget.value = AnnotationPulse(annotation.id, location.page, rects)
            pulseClearJob = viewModelScope.launch(context = safeHandler) {
                delay(PULSE_DURATION_MS)
                _pulseTarget.value = null
            }
        } else {
            runCatching {
                s.applyHighlight(
                    PULSE_HIGHLIGHT_ID,
                    location,
                    DEFAULT_HIGHLIGHT_COLOR,
                    HighlightStyle.FILL,
                )
            }
            pulseClearJob = viewModelScope.launch(context = safeHandler) {
                delay(PULSE_DURATION_MS)
                runCatching { s.removeHighlight(PULSE_HIGHLIGHT_ID) }
            }
        }
    }

    /**
     * WS-7: the reader reports how far down the current PDF page is drawn (0..1).
     * Publishing on every frame would recompose the whole reader, so the value is
     * quantised to [SCROLL_FRACTION_STEPS] and rate-limited to one update per
     * [SCROLL_PUBLISH_MIN_INTERVAL_MS] — with a trailing publish so the last
     * position of a scroll is never dropped.
     */
    fun onPageScrolled(yFraction: Float) {
        val step = (yFraction.coerceIn(0f, 1f) * SCROLL_FRACTION_STEPS).roundToInt()
        if (step == lastScrollStep) return
        lastScrollStep = step
        val target = step / SCROLL_FRACTION_STEPS.toFloat()
        val now = SystemClock.elapsedRealtime()
        scrollTrailingJob?.cancel()
        if (now - lastScrollPublishAt >= SCROLL_PUBLISH_MIN_INTERVAL_MS) {
            publishScrollPosition(target)
        } else {
            scrollTrailingJob = viewModelScope.launch(context = safeHandler) {
                delay(SCROLL_PUBLISH_MIN_INTERVAL_MS - (now - lastScrollPublishAt))
                publishScrollPosition(target)
            }
        }
    }

    /** Applies the quantised scroll offset to the live location (re-reads the page). */
    private fun publishScrollPosition(yFraction: Float) {
        val s = session ?: return
        val location = s.currentLocation() as? ReadingLocation.Pdf ?: return
        if (location.yFraction == yFraction) return
        lastScrollPublishAt = SystemClock.elapsedRealtime()
        val updated = location.copy(yFraction = yFraction)
        viewModelScope.launch(context = safeHandler) {
            s.goTo(updated)
            schedulePersist(s, updated)
        }
    }

    /** Page navigation starts a new page at its top — forget the old scroll offset. */
    private fun resetScrollTracking() {
        lastScrollStep = SCROLL_STEP_UNKNOWN
        lastScrollPublishAt = 0L
        scrollTrailingJob?.cancel()
        scrollTrailingJob = null
    }

    private fun anchorJsonFor(location: ReadingLocation): String = when (location)
        {
        is ReadingLocation.Pdf -> Mappers.pdfAnchorToJson(
            PdfAnchor(page = location.page, rects = emptyList(), quote = null),
        )
        is ReadingLocation.Reflow -> Mappers.reflowAnchorToJson(
            ReflowAnchor(locatorJson = location.locatorJson),
        )
    }

    /** D9 reading-order key: PDF page + offset; reflow totalProgression (0..1). */
    private fun sortKeyFor(location: ReadingLocation, snapshot: ProgressSnapshot): Double =
        when (location) {
            is ReadingLocation.Pdf -> location.page.toDouble()
            is ReadingLocation.Reflow ->
                if (location.totalProgression > 0.0) location.totalProgression.toDouble()
                else snapshot.fraction.toDouble()
        }

    init {
        // Issue #3: the remembered highlight colour is available before open()
        // finishes so the first highlight already uses the last-picked colour.
        viewModelScope.launch(context = safeHandler) {
            runCatching { settingsRepository.settings.first() }.onSuccess { settings ->
                _lastHighlightColor.value = settings.lastHighlightColor
            }
        }
        // RP-125 (WS-14.3): settings are live — the Ready snapshot and the
        // open session follow DataStore changes instead of freezing at open().
        viewModelScope.launch(context = safeHandler) {
            settingsRepository.settings.collect { applySettings(it) }
        }
        open(password = null)
    }

    fun open(password: String? = null) {
        // RP-107: one open at a time — a retry double-tap supersedes the first
        // attempt instead of racing it for `session`.
        openingJob?.cancel()
        _state.value = ReaderUiState.Loading
        openingJob = viewModelScope.launch(context = safeHandler) {
            val book = bookRepository.get(bookId)
            if (book == null) {
                _state.value = ReaderUiState.Error(AppError.NotFound().userMessage, retryable = false)
                return@launch
            }
            val settings = settingsRepository.settings.first()
            val result = engineFactory.open(book, password = password)
            result.fold(
                onSuccess = { s ->
                    if (!isActive) {
                        // Superseded while opening — close the session we just
                        // built so the renderer/WebView never leaks (RP-107).
                        s.close()
                        return@launch
                    }
                    session?.close()
                    session = s
                    // RP-130: chapter starts belong to one session's position list.
                    reflowBounds = emptyMap()
                    reflowBoundsForPositions = null
                    // D.2: the user's typography rides with the session (reflow engines
                    // apply it at navigation start; other engines ignore it).
                    val openTypography = settings.toTypographyValues()
                    s.applyTypography(openTypography)
                    lastAppliedTypography = openTypography
                    bookRepository.markOpened(bookId, System.currentTimeMillis())
                    sessionRecorder.start(bookId)
                    // F10: real words-per-page density feeds the words-read estimate.
                    sessionRecorder.reportWordsPerPage(book.totalWords, book.totalPages)
                    estimatedWpm = sessionRecorder.rollingWpm()
                    flushJob?.cancel()
                    flushJob = viewModelScope.launch(context = safeHandler) {
                        while (true) {
                            delay(SessionRecorder.AUTO_FLUSH_INTERVAL_MS)
                            sessionRecorder.flush()
                        }
                    }
                    // RP-106: seed the session's monotonic max from the stored value.
                    furthestPage = maxOf(furthestPage, bookRepository.savedFurthestPage(bookId))
                    // RP-205 (BUILD_PLAN 140): a page deep link wins over the
                    // saved position - without one the saved location resumes.
                    // RP-205 (BUILD_PLAN 140): a page deep link wins over the
                    // saved position - without one the saved location resumes.
                    val saved = if (deepLinkPage == null) {
                        bookRepository.savedLocation(bookId)
                    } else {
                        null
                    }
                    if (saved != null) {
                        runCatching { s.goTo(saved) }
                        _resumedAtPage.value = when (saved) {
                            is ReadingLocation.Pdf -> saved.page + 1
                            is ReadingLocation.Reflow ->
                                if (snapshotProgressOf(s).totalPages > 0) {
                                    snapshotProgressOf(s).currentPage
                                } else {
                                    null
                                }
                        }
                    }
                    // F7: TOC is available as soon as the session is prepared.
                    _toc.value = runCatching { s.toc }.getOrDefault(emptyList())
                    val publishProgress: suspend (ProgressSnapshot) -> Unit = { snapshot ->
                        val location = runCatching { s.currentLocation() }.getOrNull()
                        val bounds = if (location is ReadingLocation.Reflow) {
                            reflowChapterStarts(s, snapshot.totalPages)
                        } else {
                            emptyMap()
                        }
                        val chapter = location?.let {
                            chapterProgressOf(_toc.value, it, snapshot.totalPages, bounds)
                        }
                        val ready = _state.value as? ReaderUiState.Ready
                        _state.value = ReaderUiState.Ready(
                            book = ready?.book ?: book,
                            progress = snapshot.copy(
                                chapterTitle = chapter?.title,
                                chapterIndex = chapter?.index ?: 0,
                                chapterCount = chapter?.count ?: 0,
                                chapterFraction = chapter?.fraction,
                            ),
                            settings = ready?.settings ?: settings.toSnapshot(),
                            estimatedWpm = estimatedWpm,
                        )
                        if (location is ReadingLocation.Reflow && location.locatorJson.isNotEmpty()) {
                            schedulePersist(s, location)
                        }
                    }
                    progressJob?.cancel()
                    progressJob = viewModelScope.launch(context = safeHandler) {
                        s.progress.collect { snapshot -> publishProgress(snapshot) }
                    }
                    publishProgress(s.progress.value)
                    // F9.2: persisted highlights re-render in the navigator.
                    restoreHighlights(s)
                    // RP-150 (F9.1): a row tap that arrived during open() jumps
                    // now - after the restore, so the tap wins over resuming.
                    tryJumpToPending()
                    // RP-205: land on the deep-linked page last, after the
                    // restore and any annotation jump (goToPage coerces into
                    // the session's real page range).
                    deepLinkPage?.let { goToPage(it) }
                },
                onFailure = { e ->
                    val appError = e as? AppError
                    _state.value = ReaderUiState.Error(
                        message = appError?.userMessage,
                        retryable = e is AppError.Io || e is AppError.WrongPassword,
                        askPassword = e is AppError.PasswordRequired || e is AppError.WrongPassword,
                    )
                },
            )
        }
    }

    /**
     * RP-130 (F6): the first position of each reflow resource — the chapter
     * starts [chapterProgressOf] reads. O(positions) JSON hops, so it runs once
     * per session off the main thread and is reused by every emission.
     */
    private suspend fun reflowChapterStarts(
        s: DocumentSession,
        totalPositions: Int,
    ): Map<String, Int> {
        if (totalPositions <= 0) return emptyMap()
        if (reflowBoundsForPositions == totalPositions) return reflowBounds
        val bounds = withContext(Dispatchers.Default) {
            firstPositionsByHref(totalPositions) { index ->
                runCatching { s.locationForPage(index) }.getOrNull()
            }
        }
        reflowBounds = bounds
        reflowBoundsForPositions = totalPositions
        return bounds
    }

    /**
     * F10 idle auto-pause: any user interaction re-arms the active-time clock.
     * Debounced so gesture-frequency reporting never becomes a write storm, and
     * the time-left estimate re-samples the rolling median at a coarse cadence.
     */
    fun onUserActivity() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastActivityReportAt < ActiveTimeLedger.IDLE_TIMEOUT_MS / ACTIVITY_REPORT_DIVISOR) return
        lastActivityReportAt = now
        sessionRecorder.onActivity()
        refreshPaceEstimate()
    }

    /** F6: re-samples the rolling median at the coarse [onUserActivity] cadence. */
    private fun refreshPaceEstimate() {
        viewModelScope.launch(context = safeHandler) {
            estimatedWpm = sessionRecorder.rollingWpm()
            (_state.value as? ReaderUiState.Ready)?.let { ready ->
                _state.value = ready.copy(estimatedWpm = estimatedWpm)
            }
        }
    }

    fun previousPage() {
        step(-1)
    }

    fun nextPage() {
        step(+1)
    }

    /**
     * RP-108 (F5): format-neutral page turn — PDF pages are this renderer's own
     * units, reflow pages are the engine's derived pages (`locationForPage`).
     *
     * @return true when the engine was actually asked to show another page, so
     * volume keys only consume the press they used (a refused turn — book ends,
     * no resolved positions — leaves the key to the system).
     */
    private fun step(delta: Int): Boolean {
        val s = session ?: return false
        val totalPages = s.progress.value.totalPages
        return when (val current = s.currentLocation()) {
            is ReadingLocation.Pdf -> {
                val target = current.page + delta
                if (target < 0 || totalPages <= 0 || target >= totalPages) {
                    false
                } else {
                    navigateTo(current.copy(page = target, yFraction = 0f))
                    true
                }
            }
            is ReadingLocation.Reflow -> {
                val target = (s.progress.value.currentPage - 1) + delta
                if (totalPages <= 0 || target < 0 || target >= totalPages) {
                    false
                } else {
                    val destination = s.locationForPage(target) ?: return false
                    navigateTo(destination)
                    true
                }
            }
        }
    }

    /**
     * WS-7.2 go-to-page: range validation lives here, the UI shows the dialog.
     * Both formats are served — an EPUB jump carries a locator (RP-108), never
     * a fabricated PDF page.
     */
    fun goToPage(page1Based: Int) {
        val s = session ?: return
        val totalPages = s.progress.value.totalPages
        val target = page1Based.coerceIn(1, totalPages.coerceAtLeast(1)) - 1
        when (val current = s.currentLocation()) {
            is ReadingLocation.Pdf ->
                navigateTo(current.copy(page = target, yFraction = 0f))
            is ReadingLocation.Reflow -> {
                if (totalPages <= 0) return
                val destination = s.locationForPage(target.coerceIn(0, totalPages - 1))
                    ?: return
                navigateTo(destination)
            }
        }
    }

    /**
     * Issues a page navigation in whatever units the format has. Bookkeeping
     * that used to assume `ReadingLocation.Pdf` (furthest page, unique pages,
     * forward/back) now runs off the derived page index, so an EPUB turn is
     * counted and persisted exactly like a PDF turn.
     */
    private fun navigateTo(location: ReadingLocation) {
        val s = session ?: return
        val now = System.currentTimeMillis()
        val totalPages = s.progress.value.totalPages
        val currentIndex = when (val current = s.currentLocation()) {
            is ReadingLocation.Pdf -> current.page
            is ReadingLocation.Reflow -> s.progress.value.currentPage - 1
        }
        val targetIndex = when (location) {
            is ReadingLocation.Pdf -> location.page
            is ReadingLocation.Reflow ->
                if (totalPages > 0) {
                    (location.totalProgression * totalPages).toInt().coerceIn(0, totalPages - 1)
                } else {
                    s.progress.value.currentPage - 1
                }
        }
        val forward = targetIndex > currentIndex
        resetScrollTracking()
        viewModelScope.launch(context = safeHandler) {
            s.goTo(location)
            furthestPage = maxOf(furthestPage, targetIndex + 1)
            schedulePersist(s, location)
            sessionRecorder.pageAdvanced()
            // WS-13.7: forward navigation off a page credits it when shown long enough.
            uniqueTracker = uniqueTracker.onPageShown(targetIndex, now, forward = forward)
            sessionRecorder.reportUniquePages(uniqueTracker.count)
        }
    }

    /**
     * D14: debounced position writes (~1 s) instead of one write per page turn.
     * A live session that keeps moving still writes at least every
     * [PERSIST_MAX_INTERVAL_MS], so a long continuous scroll can never lose more
     * than that window to process death.
     */
    private fun schedulePersist(session: DocumentSession, location: ReadingLocation) {
        persistJob?.cancel()
        persistJob = viewModelScope.launch(context = safeHandler) {
            val sinceLastWrite = SystemClock.elapsedRealtime() - lastPersistAt
            if (sinceLastWrite < PERSIST_MAX_INTERVAL_MS) delay(PERSIST_DEBOUNCE_MS)
            val snapshot = session.progress.value
            persistPosition(location, snapshot.currentPage, snapshot.fraction)
        }
    }

    /**
     * D14/RP-103: flushes the debounced position write plus the session
     * counters immediately. Awaiting form, so callers that must observe the
     * write (lifecycle pause/stop, speed-read entry) can run it to completion;
     * [flushPosition] is the fire-and-forget wrapper used by the UI.
     */
    suspend fun flushPositionNow() {
        val s = session ?: return
        persistJob?.cancel()
        persistJob = null
        val snapshot = s.progress.value
        persistPosition(s.currentLocation(), snapshot.currentPage, snapshot.fraction)
        // Credit the trailing page so the last read page is not lost.
        uniqueTracker = uniqueTracker.flush(System.currentTimeMillis())
        sessionRecorder.reportUniquePages(uniqueTracker.count)
        sessionRecorder.flush()
    }

    /**
     * RP-103: forced flush on lifecycle pause/stop and when the reader leaves
     * composition — a debounced write must never wait for the next tick that
     * process death (D14) would otherwise skip.
     */
    fun flushPosition() {
        if (session == null) return
        viewModelScope.launch(context = safeHandler) { flushPositionNow() }
    }

    /**
     * RP-105: adopts the stored position when another surface (speed reading)
     * wrote it after this session's own last write. Runs on ON_RESUME, so the
     * reader lands back within ±1 sentence of where the speed run stopped
     * instead of re-asserting its stale in-memory position.
     */
    fun onExternalPositionChanged() {
        val s = session ?: return
        viewModelScope.launch(context = safeHandler) {
            val saved: SavedPosition = bookRepository.savedPosition(bookId) ?: return@launch
            if (saved.updatedAt <= lastPersistAtEpochMs) return@launch
            if (saved.location == s.currentLocation()) return@launch
            s.goTo(saved.location)
            resetScrollTracking()
            val snapshot = s.progress.value
            furthestPage = maxOf(furthestPage, snapshot.currentPage)
        }
    }

    private suspend fun persistPosition(location: ReadingLocation, currentPage: Int, fraction: Float) {
        val now = System.currentTimeMillis()
        bookRepository.savePosition(
            bookId = bookId,
            location = LocationJson(Mappers.locationToJson(location)),
            currentPage = currentPage,
            fraction = fraction,
            furthestPage = maxOf(furthestPage, currentPage),
            now = now,
        )
        lastPersistAt = SystemClock.elapsedRealtime()
        lastPersistAtEpochMs = now
    }

    private fun snapshotProgressOf(s: DocumentSession) = s.progress.value

    /** Renders one page; scale is in page-pixel units (density-scaled). Cached in-memory. */
    suspend fun renderPage(page: Int, scale: Float): Bitmap? {
        val s = session ?: return null
        pageCache[page]?.let { return it }
        val bitmap = s.renderRegion(page, FULL_PAGE, scale) ?: return null
        pageCache[page] = bitmap
        return bitmap
    }

    /**
     * RP-110 (F7): the scrubber's preview render — a small, budget-clamped
     * bitmap of the page under the thumb, cached in its own window. Reflow
     * engines have no page renderer and return null; the preview then shows
     * the label alone (honest fallback, same as the reader body).
     */
    suspend fun renderThumbnail(page: Int): Bitmap? {
        val s = session ?: return null
        thumbnailCache[page]?.let { return it }
        val bitmap = s.renderRegion(page, FULL_PAGE, SCRUB_THUMBNAIL_SCALE) ?: return null
        thumbnailCache[page] = bitmap
        return bitmap
    }

    /**
     * RP-110 (F7): commit of a scrub drag. The fraction the preview showed is
     * mapped through [pageIndexForFraction] — the same helper the preview
     * uses — so the jump can never land on a different page than the one the
     * user was shown. A format with no page concept keeps its position.
     */
    fun goToFraction(fraction: Float) {
        val s = session ?: return
        val location = s.locationForPage(
            pageIndexForFraction(fraction, s.progress.value.totalPages),
        ) ?: return
        goToLocation(location)
    }

    /** RP-110 (F7): the chip's action — jump back, then stop offering it. */
    fun restorePreJump() {
        val target = _preJumpLocation.value ?: return
        suppressPreJumpOnce = true
        _preJumpLocation.value = null
        goToLocation(target)
    }

    /** RP-110 (F7): dismiss the chip without navigating. */
    fun clearPreJump() {
        _preJumpLocation.value = null
    }

    /** Volume keys turn pages (WS-9.5); returns true when the key was consumed. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        val settings = (_state.value as? ReaderUiState.Ready)?.settings ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return false
        // RP-143: OS auto-repeat must not turn pages as fast as the key repeats -
        // only the physical press counts (repeatCount > 0 means a held key).
        if (event.repeatCount > 0) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN ->
                if (settings.volumeKeyTurn) {
                    // RP-108: only a turn that actually happened consumes the press.
                    val turned = if (settings.leftHanded) step(+1) else step(-1)
                    if (turned) onUserActivity()
                    turned
                } else {
                    false // setting off: let the system handle volume normally
                }
            KeyEvent.KEYCODE_VOLUME_UP ->
                if (settings.volumeKeyTurn) {
                    val turned = if (settings.leftHanded) step(-1) else step(+1)
                    if (turned) onUserActivity()
                    turned
                } else {
                    false
                }
            else -> false
        }
    }

    /**
     * RP-125 (WS-14.3): one live settings emission — refresh the Ready
     * snapshot (tap zones, handedness, theme, motion, volume keys) and push a
     * changed typography payload to the open session. Identical payloads are
     * not re-applied, and any DataStore edit (a highlight colour, say) that
     * touches neither concern leaves the reader alone.
     */
    private fun applySettings(settings: com.example.readflow.data.repository.SettingsRepository.AppSettings) {
        val snapshot = settings.toSnapshot()
        val ready = _state.value as? ReaderUiState.Ready
        if (ready != null && ready.settings != snapshot) {
            _state.value = ready.copy(settings = snapshot)
        }
        val typography = settings.toTypographyValues()
        if (typography != lastAppliedTypography) {
            lastAppliedTypography = typography
            session?.applyTypography(typography)
        }
    }

    /** D.2: maps stored typography settings onto the neutral engine payload. */
    private fun com.example.readflow.data.repository.SettingsRepository.AppSettings.toTypographyValues() =
        com.example.readflow.document.TypographyValues(
            fontFamily = typeFontFamily,
            fontSizePercent = typeFontSizePercent,
            lineHeight = typeLineHeight,
            paragraphSpacing = typeParagraphSpacing,
            pageMargins = typePageMargins,
            justify = typeJustify,
            hyphenation = typeHyphenation,
        )

    /** D.2: live typography change from the settings screen (next open / current session). */
    fun setTypography(values: com.example.readflow.document.TypographyValues) {
        viewModelScope.launch(context = safeHandler) {
            val repo = settingsRepository
            repo.setTypeFontFamily(values.fontFamily)
            repo.setTypeFontSizePercent(values.fontSizePercent)
            repo.setTypeLineHeight(values.lineHeight)
            repo.setTypeParagraphSpacing(values.paragraphSpacing)
            repo.setTypePageMargins(values.pageMargins)
            repo.setTypeJustify(values.justify)
            repo.setTypeHyphenation(values.hyphenation)
        }
        session?.applyTypography(values)
        lastAppliedTypography = values
    }

    private fun com.example.readflow.data.repository.SettingsRepository.AppSettings.toSnapshot() =
        SettingsSnapshot(
            readerTheme = readerTheme,
            tapZoneLeftPercent = tapZoneLeftPercent,
            tapZoneRightPercent = tapZoneRightPercent,
            leftHanded = leftHanded,
            volumeKeyTurn = volumeKeyTurn,
            reduceMotion = reduceMotion,
        )

    /**
     * RP-104: teardown persists the position even though [viewModelScope] is
     * already cancelled. The values the session still owns are captured on this
     * (main) call, the session is closed, and the write + session-row settle
     * run on the application scope under `NonCancellable` — a back-navigation
     * can no longer drop the last page read (D14).
     */
    override fun onCleared() {
        openingJob?.cancel()
        flushJob?.cancel()
        progressJob?.cancel()
        persistJob?.cancel()
        scrollTrailingJob?.cancel()
        val s = session
        val location = s?.currentLocation()
        val snapshot = s?.progress?.value
        session = null
        s?.close()
        pageCache.clear()
        thumbnailCache.clear()
        if (location != null && snapshot != null) {
            appScope.launch(NonCancellable + safeHandler) {
                persistPosition(location, snapshot.currentPage, snapshot.fraction)
                // Credit the trailing page, then settle the session row itself.
                uniqueTracker = uniqueTracker.flush(System.currentTimeMillis())
                sessionRecorder.reportUniquePages(uniqueTracker.count)
                sessionRecorder.stop()
            }
        } else {
            sessionRecorder.stopAsync()
        }
    }

    companion object {
        /** RP-107: log tag for reader coroutine failures (never shown to the user). */
        private const val LOG_TAG = "ReadFlowReader"

        /**
         * RP-205 (BUILD_PLAN 140): the typed route's optional page argument
         * (`readflow://book/{id}/page/{page}`); matches `ReaderRoute.page`.
         */
        private const val PAGE_ARG = "page"

        private val FULL_PAGE = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)

        /** D14 debounce for position writes. */
        const val PERSIST_DEBOUNCE_MS = 1_000L

        /** D14: longest a moving session may go without a position write. */
        const val PERSIST_MAX_INTERVAL_MS = 15_000L

        /**
         * RP-127 (F7): how long a keystroke must settle before the engine is
         * queried. Each new keystroke cancels the pending search, so a burst
         * of typing costs exactly one engine query — the final text.
         */
        const val SEARCH_DEBOUNCE_MS = 250L

        /** F10: activity reports are debounced to idle-timeout / this divisor (30 s). */
        const val ACTIVITY_REPORT_DIVISOR = 3

        /** WS-7: in-page scroll is published in 5 % steps — bounds recomposition. */
        const val SCROLL_FRACTION_STEPS = 20

        /** WS-7: minimum gap between scroll-driven progress publishes. */
        const val SCROLL_PUBLISH_MIN_INTERVAL_MS = 150L

        /** WS-7: no in-page scroll has been published for the current page yet. */
        const val SCROLL_STEP_UNKNOWN = -1

        /** Bounded page window: current ±2 renders live; the rest streams on demand. */
        const val PAGE_CACHE_MAX_ENTRIES = 5

        const val CACHE_INITIAL_CAPACITY = PAGE_CACHE_MAX_ENTRIES

        const val CACHE_LOAD_FACTOR = 0.75f

        /**
         * RP-110 (F7): a jump of at least this share of the book counts as a
         * "big jump" and arms the back chip (10 % — a chapter turn or a scrub
         * across the bar, never a page flip).
         */
        const val BIG_JUMP_FRACTION = 0.1f

        /** RP-110 (F7): how long the back chip stays up unused. */
        const val BACK_CHIP_VISIBLE_MS = 8_000L

        /**
         * RP-110 (F7): scrubber preview scale in page-pixel units. Small enough
         * that a drag across the bar renders thumbnails, not full pages (the
         * engine additionally clamps into its render budget).
         */
        const val SCRUB_THUMBNAIL_SCALE = 0.5f

        /** RP-110: preview thumbnails kept alive while scrubbing. */
        const val THUMBNAIL_CACHE_MAX_ENTRIES = 8

        /** F9.3 note cap (spec: max 10 000 chars). */
        const val MAX_NOTE_CHARS = 10_000

        /** Issue #8: fallback tint for pre-colour highlight rows (spec yellow). */
        const val DEFAULT_HIGHLIGHT_COLOR = 0xFFFFEB3B.toInt()

        /**
         * RP-150 (F9.1): how long a jumped-to mark keeps flashing.
         */
        const val PULSE_DURATION_MS = 700L

        /**
         * RP-150: the temporary engine-highlight id used to flash a reflow
         * mark. Public only so the pulse contract test can pin it; nothing
         * outside this file may apply or remove it.
         */
        const val PULSE_HIGHLIGHT_ID = "rp150-jump-pulse"

        /**
         * RP-109 (F9.2): annotation types that mark text and therefore render
         * through `applyHighlight` + the page overlay. Everything else (note,
         * bookmark, image, crop) has no text mark to draw.
         */
        val TEXT_MARK_TYPES = setOf(
            AnnotationType.HIGHLIGHT,
            AnnotationType.UNDERLINE,
            AnnotationType.STRIKE,
        )

        /**
         * RP-134: marks the open-path restore applies per dispatcher turn before
         * yielding. One serial `forEach` over a book with ~1 000 marks starved
         * the main dispatcher for the whole restore; batches keep each turn
         * bounded (config, not a magic number) while still restoring every mark.
         */
        const val HIGHLIGHT_RESTORE_BATCH_SIZE = 100

        /** Issue #8: how many same-word occurrences the selection refinement probes. */
        const val MAX_OCCURRENCE_PROBES = 8

        /** Issue #9: default ink colour (indigo 500) for new drawing sessions. */
        const val DEFAULT_INK_COLOR = 0xFF3F51B5.toInt()

        /** Issue #9: default ink width in dips (≈ the legacy 4 px at ~1× density). */
        const val DEFAULT_INK_WIDTH_DP = 3f

        /** Issue #5: annotated-PDF export re-render scale (bounded by RenderBudget). */
        const val EXPORT_RENDER_SCALE = 2f

        /** Issue #5: PdfDocument pages number from 1 — the export's first page. */
        const val EXPORT_PAGE_BASE = 1

        /** Issue #9: area-crop/drawing re-render scale (spec F9.5: ≥ 2× density). */
        const val CROP_RENDER_SCALE = 2f

        /** Issue #9: ink bounding-box padding in page units. */
        const val INK_PADDING = 0.02f

        /** Issue #9: a drawing needs at least this many points to be savable. */
        const val DRAW_MIN_POINTS = 2

        /** Issue #9: PNG compression quality (lossless-ish for ink/sharp crops). */
        const val PNG_QUALITY = 100

        /** F9.4: WebP quality for attached images (photographic content). */
        const val WEBP_QUALITY = 90

        /** F9.4: attached images are downsampled to this long edge (spec §F9.4). */
        const val ATTACH_MAX_EDGE_PX = 2048

        /** Issue #9: full-page render rect for drawing captures. */
        val FULL_PAGE_RECT = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

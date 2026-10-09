package com.example.readflow.feature.reader

import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.animateZoomBy
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.stopTransformation
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.zoomBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.EditOff
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.asImageBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import com.example.readflow.document.HighlightStyle
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ReadingPace
import com.example.readflow.feature.reader.CaptureMode
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.components.ScrubberWithPreview
import com.example.readflow.ui.theme.Motion
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.ui.theme.StatusBarAppearance
import com.example.readflow.ui.theme.readerColors
import com.example.readflow.ui.theme.rememberReducedMotion
import com.example.readflow.feature.reader.R as ReaderR

/** Extra render resolution beyond density — keeps text crisp on high-DPI screens. */
private const val RENDER_QUALITY_FACTOR = 2f

/** Issue #8: tap-zone percents sum to this base (settings contract). */
private const val ZONE_PERCENT_BASE = 100

/** Issue #5: MIME for the annotated-PDF export (named, rule 13). */
private const val PDF_MIME_TYPE = "application/pdf"

/** Issue #5: suggested filename for the annotated-PDF export. */
private const val EXPORT_SUGGESTED_NAME = "ReadFlow-annotated.pdf"

/** Issue #2: bookmarks anchor 0-based; the sheet jumps 1-based. */
private const val BOOKMARK_PAGE_OFFSET = 1

/** Issue #9: persisted/preview ink widths divide the page width by this to get px. */
private const val INK_WIDTH_DIVISOR = 1000f

/** Issue #9: a dot's radius is its stroke width divided by this. */
private const val DOT_RADIUS_FACTOR = 2f

/** Issue #9: ink colour chips offered by the draw toolbar (spec-consistent set). */
private val INK_TOOL_COLOURS = listOf(
    0xFF3F51B5.toInt() to "indigo",
    0xFFE53935.toInt() to "red",
    0xFF43A047.toInt() to "green",
    0xFF212121.toInt() to "black",
)

/** Issue #9: draw-toolbar chip diameter. */
internal const val INK_CHIP_SIZE_DP = 28

/**
 * RP-141 (N7): the chip's TOUCH target - the visible circle above stays 28 dp
 * but the clickable box around it meets the 48 dp minimum.
 */
internal const val INK_CHIP_TARGET_DP = 48

/** Issue #9: width-preview dot diameter scale inside its chip. */
private const val INK_CHIP_WIDTH_SCALE_DP = 2

/** RP-140 (F7): each nesting level indents its TOC row by this much. */
private const val TOC_ROW_INDENT_DP = 16

/**
 * Issue #9: normalizes a display-space stroke to page space, running it through
 * the shared Catmull-Rom smoothing first — committed ink and the live preview
 * follow the exact same curve so what the user sees is what gets saved.
 */
private fun smoothedNorm(stroke: List<Offset>, boxWidth: Float, boxHeight: Float): List<com.example.readflow.model.NormPoint> {
    if (stroke.size < 2 || boxWidth <= 0f || boxHeight <= 0f) return emptyList()
    val norm = stroke.map { pt ->
        com.example.readflow.model.NormPoint(pt.x / boxWidth, (pt.y / boxHeight).coerceIn(0f, 1f))
    }
    return com.example.readflow.document.InkRenderer.smooth(norm)
}

/** Issue #9: ink stroke widths offered by the draw toolbar (dips, named per rule 13). */
private val INK_TOOL_WIDTHS_DP = listOf(2f, 3f, 5f, 8f)

/** Issue #9: alpha of the live ink preview drawn on the tool canvas. */
private const val LIVE_INK_ALPHA = 1f

/** Issue #9: eraser touch radius factor over the on-screen stroke width. */
private const val ERASER_RADIUS_FACTOR = 3f

/** Issue #1: icon count shown inline in the top bar before the overflow menu. */
private const val TOP_BAR_INLINE_ACTIONS = 4

/** Issue #8: live search-marker alpha over the page. */
private const val SEARCH_MARKER_ALPHA = 0.45f

/** RP-150 (F9.1): peak alpha of the jump-flash marker over the target mark. */
private const val PULSE_MARKER_ALPHA = 0.6f

/** RP-150: fade-in slice of the jump flash, ms. */
private const val PULSE_FADE_IN_MS = 120

/** RP-150: fade-out slice of the jump flash, ms (rest of the pulse is hold). */
private const val PULSE_FADE_OUT_MS = 220

/** Issue #8: persisted highlight overlay alpha (kept from the audit). */
private const val HIGHLIGHT_OVERLAY_ALPHA = 0.35f

/** Issue #8: tint of the live word selection before a colour is picked. */
private const val SELECTION_TINT_ARGB = 0xFF64B5F6.toInt()

/**
 * RP-127 (F7): tint of the temporary search-marker overlay — amber, so it
 * never reads as the blue word-selection tint while search is open.
 */
private const val SEARCH_MARKER_COLOR_ARGB = 0xFFFB8C00.toInt()

/** RP-109: MIME type of the selection text sent to the share sheet. */
private const val SHARE_MIME_TYPE = "text/plain"

/**
 * RP-109: rule thickness drawn for underline/strike marks on a PDF page,
 * in dp so it scales with density at draw time (RP-143: was raw px).
 */
private const val MARK_RULE_WIDTH_DP = 2f

/** RP-109: where the underline rule sits inside a word rect (0 top … 1 bottom). */
private const val UNDERLINE_RULE_POSITION = 0.92f

/** RP-109: where the strike rule sits inside a word rect (0 top … 1 bottom). */
private const val STRIKE_RULE_POSITION = 0.5f

/** Issue #9: a stroke shorter than this many points is ignored as noise. */
private const val DRAW_MIN_LIVE_POINTS = 2

/** Issue #9: fill tint of the area-selection rectangle. */
private const val AREA_TINT_ARGB = 0x3364B5F6

/** Issue #9: border colour of the area-selection rectangle. */
private const val AREA_BORDER_ARGB = 0xFF64B5F6.toInt()

/**
 * Issue #9: area-selection border width, in dp so it scales with density at
 * draw time (RP-143: was raw px).
 */
private const val AREA_BORDER_WIDTH_DP = 2f

/** RP-110 (F7): bottom-bar page label / chip dismiss target, at the N7 floor. */
private const val SCRUB_LABEL_MIN_HEIGHT = 48

/** RP-110 (F7): the back chip's own 48 dp dismiss target. */
internal const val SCRUB_CHIP_TARGET = 48

/** RP-110 (F7): scrubber preview thumbnail box, in dp (page-shaped, not screen). */
private const val SCRUB_THUMB_WIDTH_DP = 56

private const val SCRUB_THUMB_HEIGHT_DP = 79

/** WS-7: how long a saved scroll offset may wait for the page layout to settle. */
private const val RESUME_SCROLL_TIMEOUT_MS = 1_000L

/**
 * F13: background/content pair for the active reading theme. [isSystemInDarkTheme]
 * only matters for the Auto and High-contrast themes; every other theme picks its
 * own pair. Shared by the chrome and the dialogs drawn over it.
 */
@Composable
private fun readerThemeColors(settings: SettingsSnapshot?): Pair<Color, Color> {
    val theme = runCatching { ReaderTheme.valueOf(settings?.readerTheme ?: ReaderTheme.LIGHT.name) }
        .getOrDefault(ReaderTheme.LIGHT)
    return readerColors(theme = theme, darkSystem = isSystemInDarkTheme())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    onBack: () -> Unit,
    // RP-152 (F9.1): the center presents itself beside/over this screen, so
    // the reader only has to report the open request - the book id travels
    // with the reader route the center is hosted in.
    onOpenAnnotations: () -> Unit,
    onSpeedRead: (String) -> Unit,
    onOpenAppearance: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val resumedPage by viewModel.resumedAtPage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var chromeVisible by remember { mutableStateOf(true) }
    var externalLinkToConfirm by remember { mutableStateOf<String?>(null) }
    // RP-135 (F7): immersive reading - bars hidden (transient on edge swipe)
    // only while a book is actually on screen and the chrome overlay is away.
    // Loading/error keep normal bars; leaving the reader restores them via the
    // effect's dispose, so a hidden-bar window never leaks past this screen.
    ReaderSystemBars(chromeVisible = chromeVisible || state !is ReaderUiState.Ready)

    // D14/RP-103: the debounced write is forced the moment the reader is
    // backgrounded (ON_PAUSE/ON_STOP) — waiting for the next tick would lose up
    // to PERSIST_MAX_INTERVAL_MS to process death — and the position another
    // surface moved meanwhile (RP-105) is re-read on the way back (ON_RESUME).
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP,
                -> viewModel.flushPosition()

                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> viewModel.onExternalPositionChanged()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.flushPosition()
        }
    }

    // RP-105 entry race: the speed screen reads the saved position as soon as it
    // opens, so the reader's own write must be on disk before it navigates.
    val entryScope = rememberCoroutineScope()

    val loadingLabel = stringResource(ReaderR.string.reader_loading)
    when (val current = state) {
        ReaderUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.semantics { contentDescription = loadingLabel },
            )
        }

        is ReaderUiState.Error -> ErrorState(
            error = current,
            onRetry = { viewModel.open() },
            onUnlock = { password -> viewModel.open(password) },
        )

        is ReaderUiState.Ready -> ReadyReader(
            state = current,
            chromeVisible = chromeVisible,
            onToggleChrome = { chromeVisible = !chromeVisible },
            onBack = onBack,
            onPreviousPage = viewModel::previousPage,
            onNextPage = viewModel::nextPage,
            onGoToPage = viewModel::goToPage,
            onOpenAnnotations = onOpenAnnotations,
            onSpeedRead = {
                entryScope.launch {
                    viewModel.flushPositionNow()
                    onSpeedRead(viewModel.bookId)
                }
            },
            onOpenAppearance = onOpenAppearance,
            onKeyEvent = viewModel::onKeyEvent,
            onUserActivity = viewModel::onUserActivity,
            renderPage = viewModel::renderPage,
            readerHost = viewModel.readerHost,
            animatedPageTurns = !rememberReducedMotion(),
            onExternalLink = { url -> externalLinkToConfirm = url },
            bookmarks = viewModel.bookmarks,
            isBookmarked = viewModel::bookmarkedAtCurrentLocation,
            onToggleBookmark = viewModel::toggleBookmark,
            onSaveNote = viewModel::saveNote,
            toc = viewModel.toc,
            searchResults = viewModel.searchResults,
            onSearchQuery = viewModel::onSearchQuery,
            onCloseSearch = viewModel::closeSearch,
            onGoToLocation = viewModel::goToLocation,
            // RP-127 (F7): result stepping from the search sheet.
            onPreviousSearchResult = viewModel::previousSearchResult,
            onNextSearchResult = viewModel::nextSearchResult,
            // RP-109 (F9.2): selection toolbar — mark styles, text actions and
            // whether this format can honestly offer strike/text actions.
            onCreateAnnotation = viewModel::createAnnotation,
            onSelectionText = viewModel::selectionText,
            onSearchSelection = viewModel::searchSelection,
            strikeAvailable = viewModel.strikeAvailable,
            onPageScrolled = viewModel::onPageScrolled,
            // Issue #8: PDF word selection + persisted highlight overlays.
            pdfWordSelection = viewModel.pdfWordSelection,
            pdfHighlightOverlays = viewModel.pdfHighlightOverlays,
            // RP-150 (F9.1): the mark to flash after an Annotation Center jump.
            pulseTarget = viewModel.pulseTarget,
            onPdfWordTap = viewModel::onPdfWordTap,
            onClearPdfWordSelection = viewModel::clearPdfWordSelection,
            // Issue #9: draw + area-capture tools over the rendered PDF page.
            captureMode = viewModel.captureMode,
            captureInFlight = viewModel.captureInFlight,
            onSetCaptureMode = viewModel::setCaptureMode,
            onSaveDrawing = viewModel::saveDrawing,
            onEraseStroke = viewModel::eraseStroke,
            onClearInk = viewModel::clearInkOnPage,
            onSaveAreaCrop = viewModel::saveAreaCrop,
            onCaptureReflowArea = viewModel::saveReflowAreaCrop,
            onAttachImage = viewModel::attachImage,
            // Issue #9: ink tool + persisted strokes for the on-page overlay.
            inkTool = viewModel.inkTool,
            onSetInkTool = viewModel::setInkTool,
            inkStrokes = viewModel.inkStrokes,
            // Issue #3: last-used highlight colour, remembered across sessions.
            lastHighlightColor = viewModel.lastHighlightColor,
            onPickHighlightColor = viewModel::onHighlightColorPicked,
            onDeleteHighlight = viewModel::deleteHighlightById,
            // RP-109 (F9.2): mini-menu over a tapped mark (colour/note/delete).
            selectedMark = viewModel.selectedMark,
            onPageMarkTap = viewModel::onMarkTap,
            onDecorationTap = viewModel::onMarkTapped,
            onRecolorMark = viewModel::recolorMark,
            onSaveMarkNote = viewModel::saveMarkNote,
            onDismissMarkMenu = viewModel::dismissMarkMenu,
            // RP-110 (F7): scrubber with preview, the back chip and its actions.
            onGoToFraction = viewModel::goToFraction,
            preJumpLocation = viewModel.preJumpLocation,
            onRestorePreJump = viewModel::restorePreJump,
            onDismissPreJump = viewModel::clearPreJump,
            renderThumbnail = viewModel::renderThumbnail,
            // Issue #5: export the annotated PDF (ink flattened into pages).
            onExportAnnotatedPdf = viewModel::exportAnnotatedPdf,
            exportInFlight = viewModel.exportInFlight,
            exportFailed = viewModel.exportFailed,
            onConsumeExportFailure = viewModel::consumeExportFailure,
        )

        // Show the resume toast only over the ready reader.
        else -> Unit
    }

    LaunchedEffect(resumedPage) {
        if (resumedPage != null) {
            kotlinx.coroutines.delay(RESUME_SNACK_MS)
            viewModel.consumeResumedPage()
        }
    }

    // F4: engine-intercepted external links — confirm, then the system browser
    // opens them. ReadFlow itself never loads the network (N1).
    externalLinkToConfirm?.let { url ->
        // Drawn over the reader: same reading theme, not the app chrome.
        val (dialogBackground, dialogContent) = readerThemeColors(
            (state as? ReaderUiState.Ready)?.settings,
        )
        AlertDialog(
            onDismissRequest = { externalLinkToConfirm = null },
            containerColor = dialogBackground,
            titleContentColor = dialogContent,
            textContentColor = dialogContent,
            title = { Text(stringResource(ReaderR.string.reader_external_link_title)) },
            text = { Text(stringResource(ReaderR.string.reader_external_link_body, url)) },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = dialogContent,
                    ),
                    onClick = {
                        externalLinkToConfirm = null
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        runCatching { context.startActivity(intent) }
                    },
                ) { Text(stringResource(ReaderR.string.reader_external_link_open)) }
            },
            dismissButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = dialogContent,
                    ),
                    onClick = { externalLinkToConfirm = null },
                ) {
                    Text(stringResource(ReaderR.string.reader_cancel))
                }
            },
        )
    }
    resumedPage?.let { page ->
        // F13: an inverted pill on the reading background so it reads at any theme.
        val (toastBackground, toastContent) = readerThemeColors(
            (state as? ReaderUiState.Ready)?.settings,
        )
        val label = stringResource(ReaderR.string.reader_resumed_at_page, page)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Surface(
                color = toastContent,
                contentColor = toastBackground,
                tonalElevation = 3.dp,
                shape = MaterialTheme.shapes.medium,
                // RP-144 (F13): ride the status bar/cutout instead of a
                // hardcoded offset, and announce politely when the pill
                // appears so TalkBack readers learn where they landed.
                modifier = Modifier
                    .windowInsetsPadding(
                        WindowInsets.statusBars.union(WindowInsets.displayCutout),
                    )
                    .padding(top = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun ErrorState(
    error: ReaderUiState.Error,
    onRetry: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    EmptyState(
        title = stringResource(ReaderR.string.reader_unsupported_format),
        description = error.message ?: stringResource(ReaderR.string.reader_open_failed),
        icon = Icons.Default.Warning,
        modifier = Modifier.fillMaxSize(),
        action = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (error.askPassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(ReaderR.string.reader_enter_password)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = { onUnlock(password) },
                        enabled = password.isNotEmpty(),
                    ) { Text(stringResource(ReaderR.string.reader_unlock)) }
                }
                if (error.retryable) {
                    TextButton(onClick = onRetry) {
                        Text(stringResource(ReaderR.string.reader_retry))
                    }
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadyReader(
    state: ReaderUiState.Ready,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    onBack: () -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onGoToPage: (Int) -> Unit,
    onOpenAnnotations: () -> Unit,
    onSpeedRead: () -> Unit,
    // RP-140 (F7): the ? menu's "Appearance" - the settings appearance pane.
    onOpenAppearance: () -> Unit,
    onKeyEvent: (KeyEvent) -> Boolean,
    onUserActivity: () -> Unit,
    renderPage: suspend (Int, Float) -> android.graphics.Bitmap?,
    readerHost: com.example.readflow.document.ReaderFragmentHost?,
    animatedPageTurns: Boolean,
    onExternalLink: (String) -> Unit,
    bookmarks: StateFlow<List<com.example.readflow.model.Annotation>>,
    isBookmarked: (List<com.example.readflow.model.Annotation>) -> Boolean,
    onToggleBookmark: () -> Unit,
    onSaveNote: suspend (String) -> Boolean,
    toc: StateFlow<List<com.example.readflow.document.TocItem>>,
    searchResults: StateFlow<List<com.example.readflow.document.SearchHit>>,
    onSearchQuery: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onGoToLocation: (com.example.readflow.model.ReadingLocation) -> Unit,
    onPreviousSearchResult: () -> Unit,
    onNextSearchResult: () -> Unit,
    onCreateAnnotation: (com.example.readflow.model.AnnotationType, Int?) -> Unit,
    onSelectionText: suspend () -> String?,
    onSearchSelection: () -> Unit,
    strikeAvailable: Boolean,
    onPageScrolled: (Float) -> Unit,
    pdfWordSelection: StateFlow<PdfWordSelection?>,
    pdfHighlightOverlays: StateFlow<List<PdfHighlightOverlay>>,
    pulseTarget: StateFlow<AnnotationPulse?>,
    onPdfWordTap: (Int, Float, Float) -> Unit,
    onClearPdfWordSelection: () -> Unit,
    captureMode: StateFlow<CaptureMode>,
    captureInFlight: StateFlow<Boolean>,
    onSetCaptureMode: (CaptureMode) -> Unit,
    onSaveDrawing: (Int, List<InkStroke>) -> Unit,
    onEraseStroke: (Int, InkStroke) -> Unit,
    onClearInk: (Int) -> Unit,
    onSaveAreaCrop: (Int, NormRect) -> Unit,
    onCaptureReflowArea: (NormRect, android.view.View) -> Unit,
    onAttachImage: (android.net.Uri) -> Unit,
    inkTool: StateFlow<InkToolState>,
    onSetInkTool: (Int, Float) -> Unit,
    inkStrokes: StateFlow<List<Pair<Int, List<InkStroke>>>>,
    lastHighlightColor: StateFlow<Int>,
    onPickHighlightColor: (Int) -> Unit,
    onDeleteHighlight: (String) -> Unit,
    // RP-109 (F9.2): tapped-mark mini-menu — its state, the two entry points
    // (PDF page hit-test, EPUB decoration tap) and the actions it offers.
    selectedMark: StateFlow<com.example.readflow.model.Annotation?>,
    onPageMarkTap: (Int, Float, Float) -> Boolean,
    onDecorationTap: (String) -> Unit,
    onRecolorMark: (com.example.readflow.model.Annotation, Int) -> Unit,
    onSaveMarkNote: suspend (com.example.readflow.model.Annotation, String) -> Boolean,
    onDismissMarkMenu: () -> Unit,
    // RP-110 (F7): scrubber commit, back chip and the preview render.
    onGoToFraction: (Float) -> Unit,
    preJumpLocation: StateFlow<com.example.readflow.model.ReadingLocation?>,
    onRestorePreJump: () -> Unit,
    onDismissPreJump: () -> Unit,
    renderThumbnail: suspend (Int) -> android.graphics.Bitmap?,
    onExportAnnotatedPdf: (android.net.Uri) -> Unit,
    exportInFlight: StateFlow<Boolean>,
    exportFailed: StateFlow<Boolean>,
    onConsumeExportFailure: () -> Unit,
) {
    var noteOpen by rememberSaveable { mutableStateOf(false) }
    // RP-109 (F9.2): the mini-menu's note editor works on the tapped mark, so
    // it runs from its own state instead of the standalone-note dialog.
    var markNoteOpen by rememberSaveable { mutableStateOf(false) }
    var tocOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var highlightBarOpen by remember { mutableStateOf(false) }
    var bookmarksOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    // F9.4: attach an image to the book's annotations (Photo Picker — no
    // storage permission; N-permissions rule).
    val imagePicker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let(onAttachImage) }
    // Issue #5: "save PDF with changes" — the user picks the destination via
    // SAF; every page is exported with ink flattened in (N-permissions, N3).
    val exportLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument(PDF_MIME_TYPE),
    ) { uri -> uri?.let(onExportAnnotatedPdf) }
    // RP-128: these collectors live here (in the screen), not in the routing
    // shell above, so an emission no longer recomposes ReaderScreen's whole
    // when/effects block or the ReadyReader call. Each State is read - and
    // therefore subscribed - only by the nested scope that uses the value.
    val bookmarkList by bookmarks.collectAsStateWithLifecycle()
    val wordSelection by pdfWordSelection.collectAsStateWithLifecycle()
    val highlightOverlays by pdfHighlightOverlays.collectAsStateWithLifecycle()
    val pulse by pulseTarget.collectAsStateWithLifecycle()
    val captureModeNow by captureMode.collectAsStateWithLifecycle()
    val captureInFlightNow by captureInFlight.collectAsStateWithLifecycle()
    val inkToolNow by inkTool.collectAsStateWithLifecycle()
    val inkStrokeList by inkStrokes.collectAsStateWithLifecycle()
    val highlightColorNow by lastHighlightColor.collectAsStateWithLifecycle()
    val selectedMarkNow by selectedMark.collectAsStateWithLifecycle()
    val preJumpNow by preJumpLocation.collectAsStateWithLifecycle()
    val exportInFlightNow by exportInFlight.collectAsStateWithLifecycle()
    val exportFailedNow by exportFailed.collectAsStateWithLifecycle()
    val bookmarkOn = isBookmarked(bookmarkList)
    val progress = state.progress
    // RP-136 (predictive back): while a local overlay or tool owns the screen,
    // back dismisses it (top layer first) instead of popping the reader; with
    // nothing open the handler stays disabled for navigation's own callback.
    ReaderBackHandler(
        markMenuOpen = selectedMarkNow != null,
        wordSelectionOpen = wordSelection != null,
        actionBarOpen = highlightBarOpen,
        captureToolActive = captureModeNow == CaptureMode.DRAW ||
            captureModeNow == CaptureMode.ERASER ||
            captureModeNow == CaptureMode.AREA,
        onDismissMarkMenu = onDismissMarkMenu,
        onDismissWordSelection = onClearPdfWordSelection,
        onDismissActionBar = { highlightBarOpen = false },
        onDismissCaptureTool = { onSetCaptureMode(CaptureMode.NONE) },
    )
    val settings = state.settings
    val density = LocalDensity.current.density * RENDER_QUALITY_FACTOR
    // F13: the reader theme decides the chrome colours for every surface below —
    // background/content for the scaffold, bars, sheets and dialogs alike.
    val (background, content) = readerThemeColors(settings)
    // The top bar paints behind the status bar, so its icons must follow the
    // reading theme rather than the system UI mode.
    StatusBarAppearance(background)
    // F4: the engine-owned reader surface (EPUB) surfaces external links and
    // centre-taps for the chrome while this composable is alive.
    val hostScope = rememberCoroutineScope()
    androidx.compose.runtime.DisposableEffect(readerHost) {
        var linkJob: kotlinx.coroutines.Job? = null
        var tapJob: kotlinx.coroutines.Job? = null
        var markJob: kotlinx.coroutines.Job? = null
        readerHost?.let { host ->
            linkJob = hostScope.launch { host.externalLinkRequests.collect { onExternalLink(it) } }
            tapJob = hostScope.launch { host.centreTapRequests.collect { onToggleChrome() } }
            // RP-109 (F9.2): a tapped decoration opens that mark's mini-menu.
            markJob = hostScope.launch { host.decorationTapRequests.collect { onDecorationTap(it) } }
        }
        onDispose {
            linkJob?.cancel()
            tapJob?.cancel()
            markJob?.cancel()
        }
    }
    val pageLabel = stringResource(
        ReaderR.string.reader_page_of,
        progress.currentPage,
        progress.totalPages,
    )
    val unknownLabel = stringResource(ReaderR.string.reader_page_unknown)
    val pageLoadingLabel = stringResource(ReaderR.string.reader_loading)
    val percentLabel = stringResource(ReaderR.string.reader_percent, progress.percent)
    val pagesLeftLabel = stringResource(ReaderR.string.reader_pages_left, progress.pagesLeft)
    // F6: time-left from the book's word count and the rolling reading speed.
    val minutesLeft = ReadingPace.minutesLeft(
        ReadingPace.wordsLeft(state.book.totalWords, progress.fraction),
        state.estimatedWpm,
    )
    val timeLeftLabel = stringResource(ReaderR.string.reader_time_left, minutesLeft)
    // RP-130 (F6): "Chapter 4 of 12 · chapter 63 %" leads the status line when
    // the outline knows the chapter; an unknown fraction omits its segment.
    val chapterOfLabel = if (progress.chapterCount > 0) {
        stringResource(
            ReaderR.string.reader_chapter_of,
            progress.chapterIndex + 1,
            progress.chapterCount,
        )
    } else {
        null
    }
    val chapterFraction = progress.chapterFraction
    val chapterPercentLabel = chapterFraction?.let { fraction ->
        stringResource(ReaderR.string.reader_chapter_percent, ProgressMath.percent(fraction))
    }
    var goToOpen by remember { mutableStateOf(false) }
    // RP-138 (F3): the PDF fit mode lives with the chrome so the overflow
    // menu can offer it; the tick lets a mode change ask the page surface
    // (which owns the zoom) to snap back to fit.
    var pdfFitMode by rememberSaveable { mutableStateOf(PdfFitMode.WIDTH) }
    var zoomResetTick by remember { mutableIntStateOf(0) }

    val snackbarExportFailed = stringResource(ReaderR.string.reader_export_failed)
    val context = LocalContext.current
    // RP-109 (F9.2): Copy and Share act on the selection text — both live here
    // because the platform clipboard and the share sheet are UI concerns.
    val clipboard = LocalClipboardManager.current
    val shareSelection: (String) -> Unit = { text ->
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = SHARE_MIME_TYPE
            putExtra(android.content.Intent.EXTRA_TEXT, text)
        }
        context.startActivity(android.content.Intent.createChooser(send, null))
    }
    androidx.compose.runtime.LaunchedEffect(exportFailedNow) {
        if (exportFailedNow) {
            android.widget.Toast.makeText(context, snackbarExportFailed, android.widget.Toast.LENGTH_SHORT).show()
            onConsumeExportFailure()
        }
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Scaffold(
        modifier = Modifier
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { onKeyEvent(it.nativeKeyEvent) }
            // F10 idle auto-pause: any pointer presence counts as reading
            // activity. The Initial pass observes touches even where child
            // handlers (ink, scroll, tap zones) consume them; the VM debounces.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    onUserActivity()
                }
            },
        containerColor = background,
        topBar = {
            if (chromeVisible) {
                TopAppBar(
                    // RP-135 (F7): status bar and display cutout (landscape
                    // notch), explicit so the AC holds regardless of defaults.
                    windowInsets = WindowInsets.statusBars.union(
                        WindowInsets.displayCutout,
                    ),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = background,
                        titleContentColor = content,
                        navigationIconContentColor = content,
                        actionIconContentColor = content,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(ReaderR.string.reader_close_reader),
                            )
                        }
                    },
                    title = {
                        Text(
                            text = state.book.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                        )
                    },
                    actions = {
                        // Issue #1: the top bar previously rendered 12 IconButtons in
                        // one row — on common widths the back arrow overlapped the
                        // first actions. Only [TOP_BAR_INLINE_ACTIONS] high-frequency
                        // actions stay inline; the rest live in the overflow menu.
                        IconButton(onClick = { searchOpen = true }) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(ReaderR.string.reader_search),
                            )
                        }
                        // Issue #9: one toggle for the draw/text tool mode — the
                        // active tool's icon shows in its place.
                        IconButton(
                            onClick = {
                                onSetCaptureMode(
                                    when (captureModeNow) {
                                        CaptureMode.DRAW, CaptureMode.ERASER -> CaptureMode.TEXT
                                        CaptureMode.NONE, CaptureMode.TEXT, CaptureMode.AREA -> CaptureMode.DRAW
                                    },
                                )
                            },
                        ) {
                            Icon(
                                when (captureModeNow) {
                                    CaptureMode.DRAW, CaptureMode.ERASER -> Icons.Default.EditOff
                                    CaptureMode.NONE, CaptureMode.TEXT, CaptureMode.AREA -> Icons.Default.Draw
                                },
                                contentDescription = stringResource(
                                    if (captureModeNow == CaptureMode.DRAW || captureModeNow == CaptureMode.ERASER) {
                                        ReaderR.string.reader_text_mode
                                    } else {
                                        ReaderR.string.reader_draw_mode
                                    },
                                ),
                            )
                        }
                        // F9.2: highlight entry point — opens the colour toolbar
                        // anchored at the current selection (reflow) or page (PDF).
                        IconButton(onClick = { highlightBarOpen = true }) {
                            Icon(
                                Icons.Default.FormatColorFill,
                                contentDescription = stringResource(ReaderR.string.reader_highlight),
                            )
                        }
                        // F9.8: bookmark toggle with state-dependent icon + label (N7).
                        IconButton(onClick = onToggleBookmark) {
                            Icon(
                                if (bookmarkOn) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = stringResource(
                                    if (bookmarkOn) ReaderR.string.reader_remove_bookmark
                                    else ReaderR.string.reader_add_bookmark,
                                ),
                            )
                        }
                        // Issue #1: everything else — overflow menu.
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(ReaderR.string.reader_open_menu),
                                )
                            }
                            DropdownMenu(
                                expanded = overflowOpen,
                                onDismissRequest = { overflowOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_go_to_page)) },
                                    onClick = {
                                        overflowOpen = false
                                        goToOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_bookmarks)) },
                                    onClick = {
                                        overflowOpen = false
                                        bookmarksOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_add_note)) },
                                    onClick = {
                                        overflowOpen = false
                                        noteOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_attach_image)) },
                                    onClick = {
                                        overflowOpen = false
                                        imagePicker.launch(
                                            androidx.activity.result.PickVisualMediaRequest(
                                                androidx.activity.result.contract.ActivityResultContracts
                                                    .PickVisualMedia.ImageOnly,
                                            ),
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_area_screenshot)) },
                                    onClick = {
                                        overflowOpen = false
                                        onSetCaptureMode(
                                            if (captureModeNow == CaptureMode.AREA) CaptureMode.NONE else CaptureMode.AREA,
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_toc)) },
                                    onClick = {
                                        overflowOpen = false
                                        tocOpen = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_open_annotations)) },
                                    onClick = {
                                        overflowOpen = false
                                        onOpenAnnotations()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_speed_reading)) },
                                    onClick = {
                                        overflowOpen = false
                                        onSpeedRead()
                                    },
                                )
                                // RP-140 (F7): the ? menu carries Appearance
                                // between Speed read and the surface items -
                                // it lands on the settings appearance pane.
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_appearance)) },
                                    onClick = {
                                        overflowOpen = false
                                        onOpenAppearance()
                                    },
                                )
                                // RP-138 (F3): fit modes are a PDF surface
                                // control - the engine-owned EPUB view lays
                                // itself out, there is no mode to pick.
                                if (readerHost == null) {
                                    PdfFitModeItems(
                                        fitMode = pdfFitMode,
                                        onSelect = { mode ->
                                            overflowOpen = false
                                            pdfFitMode = mode
                                            zoomResetTick++
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(ReaderR.string.reader_export_annotated)) },
                                    // RP-123: the export's own flag disables the
                                    // item while one is running (the guard inside
                                    // the VM is the backstop; this is the visible
                                    // disabled state + a11y announcement).
                                    enabled = !exportInFlightNow,
                                    onClick = {
                                        overflowOpen = false
                                        exportLauncher.launch(EXPORT_SUGGESTED_NAME)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (chromeVisible) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(background)
                        // RP-135 (F7): the scrubber clears the gesture bar and
                        // side cutouts (landscape), while its background keeps
                        // bleeding edge-to-edge behind them.
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                            ),
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    // RP-110 (F7): after a jump big enough to lose the reader's
                    // place, one tap takes them back; it retires on its own so
                    // the bar never carries a stale offer.
                    if (preJumpNow != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = onRestorePreJump,
                                colors = ButtonDefaults.textButtonColors(contentColor = content),
                            ) {
                                Text(stringResource(ReaderR.string.reader_back_to_where_i_was))
                            }
                            IconButton(
                                onClick = onDismissPreJump,
                                modifier = Modifier.size(SCRUB_CHIP_TARGET.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(
                                        ReaderR.string.reader_dismiss_back_chip,
                                    ),
                                    tint = content,
                                )
                            }
                        }
                        LaunchedEffect(preJumpNow) {
                            kotlinx.coroutines.delay(ReaderViewModel.BACK_CHIP_VISIBLE_MS)
                            onDismissPreJump()
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        // N7: never invent a page number - an unresolvable position
                        // shows the honest "unknown" label, percent stays real.
                        // RP-110 (F7): the label doubles as the "Go to page"
                        // entry point at a 48 dp target, not overflow-menu-only.
                        TextButton(
                            onClick = { goToOpen = true },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = SCRUB_LABEL_MIN_HEIGHT.dp),
                        ) {
                            Text(
                                text = if (progress.pageKnown) pageLabel else unknownLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = content,
                            )
                        }
                        Text(
                            text = buildList {
                                chapterOfLabel?.let { add(it) }
                                chapterPercentLabel?.let { add(it) }
                                add(percentLabel)
                                if (progress.pageKnown) add(pagesLeftLabel)
                                add(timeLeftLabel)
                            }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = content,
                            // RP-143: at 200 % font scale this label must not
                            // grow the bottom bar - one line, ellipsised, and
                            // capped at the row's own height.
                            modifier = Modifier.heightIn(max = SCRUB_LABEL_MIN_HEIGHT.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // F8: progress animates on the standard token; reduced-motion
                    // snaps instantly instead - the user setting OR the system
                    // ANIMATOR_DURATION_SCALE=0 (RP-137 wires rememberReducedMotion).
                    val animatedFraction by animateFloatAsState(
                        targetValue = progress.fraction,
                        animationSpec = if (rememberReducedMotion()) {
                            snap()
                        } else {
                            tween(durationMillis = Motion.STANDARD_MS)
                        },
                        label = "readingProgress",
                    )
                    // RP-110 (F7): drag shows the target page under the thumb,
                    // release commits. The slider borrows the reading theme's
                    // ink so it reads on every reader theme instead of the
                    // one-size app primary colour.
                    MaterialTheme(
                        colorScheme = MaterialTheme.colorScheme.copy(
                            primary = content,
                            secondary = content,
                        ),
                    ) {
                        ScrubberWithPreview(
                            fraction = animatedFraction,
                            onCommit = onGoToFraction,
                            preview = { targetFraction ->
                                ScrubPreview(
                                    pageIndex = pageIndexForFraction(
                                        targetFraction,
                                        progress.totalPages,
                                    ),
                                    totalPages = progress.totalPages,
                                    renderThumbnail = renderThumbnail,
                                    background = background,
                                    content = content,
                                )
                            },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(background),
        ) {
            if (readerHost != null) {
                // F4/N6: engine-owned reader (EPUB). A native container the engine
                // fills with its navigator fragment; Compose draws chrome around it.
                // Issue #9 gap fix: area capture works here too — the container
                // view is captured (screen resolution; documented F9.5 limit).
                val containerRef = remember { mutableStateOf<android.widget.FrameLayout?>(null) }
                Box(Modifier.fillMaxSize()) {
                    EngineReaderContainer(
                        readerHost = readerHost,
                        animatedPageTurns = animatedPageTurns,
                        modifier = Modifier.fillMaxSize(),
                        onContainerCreated = { containerRef.value = it },
                    )
                    if (captureModeNow == CaptureMode.AREA) {
                        AreaSelectOverlay(
                            saving = captureInFlightNow,
                            onSave = { rect ->
                                val container = containerRef.value
                                if (container != null) {
                                    onCaptureReflowArea(rect, container)
                                }
                            },
                            onCancel = { onSetCaptureMode(CaptureMode.NONE) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            } else {
                // F8: PDF tap zones from settings, mirrored for left-handed mode.
                val previousZoneLabel = stringResource(ReaderR.string.reader_previous_page)
                val nextZoneLabel = stringResource(ReaderR.string.reader_next_page)
                val leftPercent = if (settings.leftHanded) settings.tapZoneRightPercent else settings.tapZoneLeftPercent
                val rightPercent = if (settings.leftHanded) settings.tapZoneLeftPercent else settings.tapZoneRightPercent
                val centreWeight = (ZONE_PERCENT_BASE - leftPercent - rightPercent).coerceAtLeast(0).coerceAtLeast(1)
                val page = progress.currentPage - 1
                // RP-138 (F3): the bitmap re-renders at the settled zoom (a
                // quarter-step of the visual scale) once a gesture ends; a
                // page change drops back to fit. The current bitmap stays on
                // screen until the sharper one lands, so settling never
                // flashes the loading spinner.
                var settledZoom by remember(page) { mutableFloatStateOf(ZOOM_MIN) }
                var bitmap by remember(page) { mutableStateOf<android.graphics.Bitmap?>(null) }
                LaunchedEffect(page, settledZoom) {
                    if (page in 0 until progress.totalPages) {
                        renderPage(page, density * settledZoom)?.let { bitmap = it }
                    }
                }
                val reducedMotion = rememberReducedMotion()
                val zoomScope = rememberCoroutineScope()
                val scrollState = rememberScrollState()
                LaunchedEffect(page) {
                    // The page's scroll range only exists once its bitmap has
                    // been laid out; settling re-renders a sharper bitmap at
                    // the same size, so this waits once per page and the
                    // resume/progress collectors below keep running across
                    // those re-renders.
                    snapshotFlow { bitmap }.first { it != null }
                    // Resume: land where the saved position said this page was read
                    // to; a freshly turned page always starts at its top.
                    val resumeAt = progress.yFraction
                    if (resumeAt > 0f) {
                        withTimeoutOrNull(RESUME_SCROLL_TIMEOUT_MS) {
                            snapshotFlow { scrollState.maxValue }.first { it > 0 }
                        }
                        if (scrollState.maxValue > 0) {
                            scrollState.scrollTo((scrollState.maxValue * resumeAt).roundToInt())
                        }
                    } else {
                        scrollState.scrollTo(0)
                    }
                    // WS-7: the engine's in-page fraction follows what is on screen.
                    snapshotFlow { scrollState.value }.collect { value ->
                        val range = scrollState.maxValue
                        onPageScrolled(if (range > 0) value.toFloat() / range else 0f)
                    }
                }
                if (bitmap == null) {
                    CircularProgressIndicator(
                        color = content,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .semantics { contentDescription = pageLoadingLabel },
                    )
                    return@Box
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // The tap zones cover at least the visible viewport, even when a
                    // short page leaves empty space below it.
                    val viewportHeight = maxHeight
                    // Issue #8: zone fractions for long-press → page-space mapping.
                    val leftFraction = leftPercent / ZONE_PERCENT_BASE.toFloat()
                    val centreFraction = centreWeight / ZONE_PERCENT_BASE.toFloat()
                    val rightStartFraction = leftFraction + centreFraction
                    // Issue #9: on-screen page box (px) for tool coordinate mapping.
                    var displaySize by remember { mutableStateOf(IntSize.Zero) }
                    // RP-138 (F3): pinch zoom state - visual scale about the
                    // box centre plus a bounded pan. The transform state owns
                    // the gesture maths (zoom holds the fingers' centroid,
                    // pan follows them) and drives double-tap animations too.
                    var zoomScale by remember(page) { mutableFloatStateOf(ZOOM_MIN) }
                    var zoomPan by remember(page) { mutableStateOf(Offset.Zero) }
                    val transformState = rememberTransformableState { centroid, zoomChange, panChange, _ ->
                        val boxW = displaySize.width.toFloat()
                        val boxH = displaySize.height.toFloat()
                        if (boxW > 0f && boxH > 0f) {
                            val oldZoom = zoomScale
                            val newZoom = clampZoom(oldZoom * zoomChange)
                            val anchor = if (centroid != Offset.Unspecified) {
                                centroid
                            } else {
                                Offset(boxW / 2f, boxH / 2f)
                            }
                            val followed = zoomPan + panChange * oldZoom
                            zoomPan = clampPan(
                                pan = panAfterZoom(followed, anchor, boxW, boxH, oldZoom, newZoom),
                                zoom = newZoom,
                                boxWidthPx = boxW,
                                boxHeightPx = boxH,
                                viewportWidthPx = constraints.maxWidth.toFloat(),
                                viewportHeightPx = constraints.maxHeight.toFloat(),
                            )
                            zoomScale = newZoom
                        }
                    }
                    // The bitmap sharpens when a gesture settles - never
                    // mid-pinch - and fit-mode/page resets land here too.
                    LaunchedEffect(page, transformState) {
                        snapshotFlow { transformState.isTransformInProgress to zoomScale }
                            .collect { (inProgress, scale) ->
                                if (!inProgress) {
                                    settledZoom =
                                        (scale * ZOOM_SETTLE_DIVISIONS).roundToInt() /
                                            ZOOM_SETTLE_DIVISIONS.toFloat()
                                }
                            }
                    }
                    // A fit-mode change or a new page snaps back to fit.
                    LaunchedEffect(page, zoomResetTick) {
                        transformState.stopTransformation()
                        zoomScale = ZOOM_MIN
                        zoomPan = Offset.Zero
                    }
                    // Issue #9: ink captured in the active draw session (display px).
                    var strokes by remember(page) {
                        mutableStateOf(listOf<List<Offset>>(emptyList()))
                    }
                    var liveStroke by remember(page) { mutableStateOf(listOf<Offset>()) }
                    // Issue #9: leaving draw mode with unsaved ink discards it —
                    // committed strokes live in the repository the moment they are saved.
                    val drawingActive = captureModeNow == CaptureMode.DRAW || captureModeNow == CaptureMode.ERASER
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState),
                    ) {
                        // Issue #7: a short page used to stick to the top because the
                        // outer box only set a MIN height — the image filled from the
                        // top and the empty space pooled below. The page box now fills
                        // the viewport and CENTRES the page content vertically; a tall
                        // page simply overflows and scrolls from its top as before.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = viewportHeight),
                            contentAlignment = Alignment.Center,
                        ) {
                            // RP-138 (F3): the box takes the image footprint in
                            // every fit mode (overlays and ink map off this
                            // size, so they stay in page space) and carries the
                            // pinch zoom as a graphics layer - scale about the
                            // centre with a bounded pan.
                            val pageAspect =
                                bitmap!!.width.toFloat() / bitmap!!.height.toFloat()
                            val fitModifier = when (pdfFitMode) {
                                PdfFitMode.WIDTH -> Modifier.fillMaxWidth()
                                PdfFitMode.HEIGHT -> Modifier
                                    .height(viewportHeight)
                                    .aspectRatio(pageAspect)
                                PdfFitMode.ACTUAL -> Modifier
                                    .width(
                                        with(LocalDensity.current) {
                                            (
                                                bitmap!!.width /
                                                    (RENDER_QUALITY_FACTOR * settledZoom)
                                                ).toDp()
                                        },
                                    )
                                    .aspectRatio(pageAspect)
                            }
                            Box(
                                Modifier
                                    .then(fitModifier)
                                    // Issue #9: tools map drag coords to page space via
                                    // this on-screen box.
                                    .onSizeChanged { displaySize = it }
                                    .graphicsLayer {
                                        scaleX = zoomScale
                                        scaleY = zoomScale
                                        translationX = zoomPan.x
                                        translationY = zoomPan.y
                                    }
                                    .transformable(
                                        state = transformState,
                                        canPan = { zoomScale > ZOOM_MIN },
                                        // While a draw tool is live its drags
                                        // draw ink - zoom steps aside.
                                        enabled = captureModeNow == CaptureMode.NONE ||
                                            captureModeNow == CaptureMode.TEXT,
                                    ),
                            ) {
                                Image(
                                    bitmap = bitmap!!.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    alignment = Alignment.TopCenter,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onSizeChanged { displaySize = it },
                                )
                                // Issue #8/#9: overlays in page space — persisted
                                // highlights, the live word selection, search-hit
                                // markers, and the committed ink strokes.
                                val pageOverlays = highlightOverlays.filter { it.page == page }
                                val selection = wordSelection?.takeIf { it.page == page }
                                val searchRects = if (searchOpen) searchResults.collectAsStateWithLifecycle().value else emptyList()
                                // RP-150 (F9.1): the Annotation Center's jump flash —
                                // a one-shot alpha over the target mark's own rects.
                                val pulseRects = pulse?.takeIf { it.page == page }?.rects.orEmpty()
                                val pulseAlpha = remember { Animatable(0f) }
                                LaunchedEffect(pulse) {
                                    if (pulse == null) {
                                        pulseAlpha.snapTo(0f)
                                    } else {
                                        pulseAlpha.snapTo(0f)
                                        pulseAlpha.animateTo(0f, keyframes {
                                            durationMillis =
                                                ReaderViewModel.PULSE_DURATION_MS.toInt()
                                            0f at 0
                                            PULSE_MARKER_ALPHA at PULSE_FADE_IN_MS
                                            PULSE_MARKER_ALPHA at
                                                (ReaderViewModel.PULSE_DURATION_MS.toInt() -
                                                    PULSE_FADE_OUT_MS)
                                            0f at ReaderViewModel.PULSE_DURATION_MS.toInt()
                                        })
                                    }
                                }
                                if (
                                    pageOverlays.isNotEmpty() || selection != null ||
                                    searchRects.isNotEmpty() || pulseRects.isNotEmpty() ||
                                    inkStrokeList.any { it.first == page }
                                ) {
                                    Canvas(Modifier.matchParentSize()) {
                                        val displayWidth = size.width
                                        val displayHeight =
                                            displayWidth * bitmap!!.height / bitmap!!.width
                                        fun drawNorm(rect: NormRect, color: Color) {
                                            drawRect(
                                                color = color,
                                                topLeft = Offset(
                                                    rect.l * displayWidth,
                                                    rect.t * displayHeight,
                                                ),
                                                size = Size(
                                                    (rect.r - rect.l) * displayWidth,
                                                    (rect.b - rect.t) * displayHeight,
                                                ),
                                            )
                                        }
                                        // RP-109 (F9.2): fill, underline and strike all
                                        // hang off the same rect — the rule sits on the
                                        // baseline edge (underline) or through the middle
                                        // (strike) so both read as marks on the text.
                                        fun drawRule(rect: NormRect, yFraction: Float, color: Color) {
                                            val y = (rect.t + (rect.b - rect.t) * yFraction) * displayHeight
                                            drawLine(
                                                color = color,
                                                start = Offset(rect.l * displayWidth, y),
                                                end = Offset(rect.r * displayWidth, y),
                                                strokeWidth = MARK_RULE_WIDTH_DP.dp.toPx(),
                                            )
                                        }
                                        pageOverlays.forEach { overlay ->
                                            val markColor = Color(overlay.colorArgb)
                                            overlay.rects.forEach { rect ->
                                                when (overlay.style) {
                                                    HighlightStyle.FILL -> drawNorm(
                                                        rect,
                                                        markColor.copy(alpha = HIGHLIGHT_OVERLAY_ALPHA),
                                                    )
                                                    HighlightStyle.UNDERLINE -> drawRule(
                                                        rect,
                                                        UNDERLINE_RULE_POSITION,
                                                        markColor,
                                                    )
                                                    HighlightStyle.STRIKE -> drawRule(
                                                        rect,
                                                        STRIKE_RULE_POSITION,
                                                        markColor,
                                                    )
                                                }
                                            }
                                        }
                                        // Issue #8: live markers over THIS page's search hits.
                                        searchRects.forEach { hit ->
                                            hit.rects.forEach { rect ->
                                                drawNorm(
                                                    rect,
                                                    Color(SEARCH_MARKER_COLOR_ARGB)
                                                        .copy(alpha = SEARCH_MARKER_ALPHA),
                                                )
                                            }
                                        }
                                        // RP-150 (F9.1): flash the mark the
                                        // Annotation Center row jumped to.
                                        pulseRects.forEach { rect ->
                                            drawNorm(
                                                rect,
                                                Color(ReaderViewModel.DEFAULT_HIGHLIGHT_COLOR)
                                                    .copy(alpha = pulseAlpha.value),
                                            )
                                        }
                                        selection?.rects?.forEach { rect ->
                                            drawNorm(rect, Color(SELECTION_TINT_ARGB))
                                        }
                                        // Issue #9: committed ink re-renders on every visit —
                                        // smoothed exactly like the live preview.
                                        inkStrokeList.filter { it.first == page }.forEach { (_, pageInk) ->
                                            pageInk.forEach { stroke ->
                                                val smoothed = com.example.readflow.document.InkRenderer.smooth(stroke.points)
                                                if (smoothed.size < DRAW_MIN_LIVE_POINTS) {
                                                    smoothed.firstOrNull()?.let { p ->
                                                        drawCircle(
                                                            color = Color(stroke.colorArgb),
                                                            radius = stroke.widthDp * displayWidth / INK_WIDTH_DIVISOR / DOT_RADIUS_FACTOR,
                                                            center = Offset(p.x * displayWidth, p.y * displayHeight),
                                                        )
                                                    }
                                                    return@forEach
                                                }
                                                for (i in 1 until smoothed.size) {
                                                    drawLine(
                                                        color = Color(stroke.colorArgb),
                                                        start = Offset(
                                                            smoothed[i - 1].x * displayWidth,
                                                            smoothed[i - 1].y * displayHeight,
                                                        ),
                                                        end = Offset(
                                                            smoothed[i].x * displayWidth,
                                                            smoothed[i].y * displayHeight,
                                                        ),
                                                        strokeWidth = stroke.widthDp * displayWidth / INK_WIDTH_DIVISOR,
                                                        cap = StrokeCap.Round,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            // Issue #9: draw/eraser tool layer — replaces the tap zones
                            // while active so drags draw ink or erase strokes.
                            if (drawingActive) {
                                // Smoothing: the input path is resampled through the
                                // Catmull-Rom spline shared with InkRenderer so the live
                                // line matches the committed ink.
                                fun smoothedDisplay(stroke: List<Offset>): List<Offset> {
                                    if (stroke.size <= 2) return stroke
                                    val norm = stroke.map { pt ->
                                        com.example.readflow.model.NormPoint(
                                            pt.x / displaySize.width.coerceAtLeast(1),
                                            pt.y / displaySize.height.coerceAtLeast(1),
                                        )
                                    }
                                    return com.example.readflow.document.InkRenderer.smooth(norm)
                                        .map { p -> Offset(p.x * displaySize.width, p.y * displaySize.height) }
                                }
                                Canvas(
                                    Modifier
                                        .matchParentSize()
                                        .pointerInput(page, captureModeNow) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown()
                                                // Palm rejection (stylus guide): when a stylus
                                                // is in the gesture, additional LARGE touch
                                                // pointers are treated as palms and ignored.
                                                val stylus = down.type == PointerType.Stylus
                                                val points = mutableListOf(down.position)
                                                // RP-129: one delete per stroke per gesture — the
                                                // set is born with the gesture and dedupes every
                                                // later re-hit (per point or per motion event).
                                                val erased = mutableSetOf<InkStroke>()
                                                if (captureModeNow == CaptureMode.ERASER) {
                                                    // Erase by hit-test: any committed ink point
                                                    // under the eraser radius loses its stroke.
                                                    val radius = size.width * inkToolNow.widthDp /
                                                        INK_WIDTH_DIVISOR * ERASER_RADIUS_FACTOR
                                                    InkErasePolicy.strokesToErase(
                                                        strokes = inkStrokeList
                                                            .filter { it.first == page }
                                                            .flatMap { it.second },
                                                        hitX = down.position.x,
                                                        hitY = down.position.y,
                                                        canvasWidth = size.width.toFloat(),
                                                        canvasHeight = size.height.toFloat(),
                                                        radiusPx = radius,
                                                        erased = erased,
                                                    ).forEach { onEraseStroke(page, it) }
                                                }
                                                drag(down.id) { change ->
                                                    change.consume()
                                                    if (stylus && change.type != PointerType.Stylus) return@drag
                                                    if (captureModeNow == CaptureMode.DRAW) {
                                                        points.add(change.position)
                                                    } else {
                                                        val radius = size.width * inkToolNow.widthDp /
                                                            INK_WIDTH_DIVISOR * ERASER_RADIUS_FACTOR
                                                        InkErasePolicy.strokesToErase(
                                                            strokes = inkStrokeList
                                                                .filter { it.first == page }
                                                                .flatMap { it.second },
                                                            hitX = change.position.x,
                                                            hitY = change.position.y,
                                                            canvasWidth = size.width.toFloat(),
                                                            canvasHeight = size.height.toFloat(),
                                                            radiusPx = radius,
                                                            erased = erased,
                                                        ).forEach { onEraseStroke(page, it) }
                                                    }
                                                }
                                                if (captureModeNow == CaptureMode.DRAW && points.size >= DRAW_MIN_LIVE_POINTS) {
                                                    strokes = strokes + listOf(points.toList())
                                                }
                                            }
                                        },
                                ) {
                                    fun drawStrokePath(pointsPx: List<Offset>, widthPx: Float, argb: Int) {
                                        if (pointsPx.size < DRAW_MIN_LIVE_POINTS) return
                                        for (i in 1 until pointsPx.size) {
                                            drawLine(
                                                color = Color(argb).copy(alpha = LIVE_INK_ALPHA),
                                                start = pointsPx[i - 1],
                                                end = pointsPx[i],
                                                strokeWidth = widthPx,
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                    strokes.forEach { stroke ->
                                        drawStrokePath(
                                            smoothedDisplay(stroke),
                                            inkToolNow.widthDp * size.width / INK_WIDTH_DIVISOR,
                                            inkToolNow.colorArgb,
                                        )
                                    }
                                    drawStrokePath(
                                        smoothedDisplay(liveStroke),
                                        inkToolNow.widthDp * size.width / INK_WIDTH_DIVISOR,
                                        inkToolNow.colorArgb,
                                    )
                                }
                                // Ink toolbar: undo, page-clear, save, exit.
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    IconButton(onClick = {
                                        val last = strokes.lastOrNull() ?: return@IconButton
                                        strokes = strokes.dropLast(1)
                                        liveStroke = emptyList()
                                    }, enabled = strokes.isNotEmpty()) {
                                        Icon(
                                            Icons.Default.Undo,
                                            contentDescription = stringResource(ReaderR.string.reader_ink_undo),
                                        )
                                    }
                                    INK_TOOL_COLOURS.forEach { (colour, name) ->
                                        Box(
                                            modifier = Modifier
                                                .size(INK_CHIP_TARGET_DP.dp)
                                                .clickable(onClick = { onSetInkTool(colour, inkToolNow.widthDp) })
                                                .inkChipSemantics(name),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(INK_CHIP_SIZE_DP.dp)
                                                    .background(
                                                        Color(colour),
                                                        androidx.compose.foundation.shape.CircleShape,
                                                    ),
                                            )
                                        }
                                    }
                                    INK_TOOL_WIDTHS_DP.forEach { width ->
                                        Box(
                                            modifier = Modifier
                                                .size(INK_CHIP_TARGET_DP.dp)
                                                .clickable(onClick = { onSetInkTool(inkToolNow.colorArgb, width) })
                                                .inkChipSemantics(width.toString()),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(
                                                Modifier
                                                    .size((width * INK_CHIP_WIDTH_SCALE_DP).dp)
                                                    .background(
                                                        Color(inkToolNow.colorArgb),
                                                        androidx.compose.foundation.shape.CircleShape,
                                                    ),
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            val boxW = displaySize.width.coerceAtLeast(1).toFloat()
                                            val boxH = displaySize.height.coerceAtLeast(1).toFloat()
                                            val ink = strokes.map { stroke ->
                                                InkStroke(
                                                    points = smoothedNorm(stroke, boxW, boxH),
                                                    widthDp = inkToolNow.widthDp,
                                                    colorArgb = inkToolNow.colorArgb,
                                                )
                                            }.filter { it.points.isNotEmpty() }
                                            if (ink.isNotEmpty()) {
                                                onSaveDrawing(page, ink)
                                                strokes = listOf(emptyList())
                                                liveStroke = emptyList()
                                            }
                                        },
                                        enabled = displaySize != IntSize.Zero && strokes.any { it.isNotEmpty() } && !captureInFlightNow,
                                    ) { Text(stringResource(ReaderR.string.reader_capture_save)) }
                                    TextButton(
                                        onClick = {
                                            onSetCaptureMode(
                                                if (captureModeNow == CaptureMode.ERASER) CaptureMode.DRAW else CaptureMode.ERASER,
                                            )
                                        },
                                    ) {
                                        Icon(
                                            Icons.Default.CleaningServices,
                                            contentDescription = stringResource(ReaderR.string.reader_ink_eraser),
                                        )
                                        Text(stringResource(ReaderR.string.reader_ink_eraser))
                                    }
                                    TextButton(onClick = { onSetCaptureMode(CaptureMode.TEXT) }) {
                                        Text(stringResource(ReaderR.string.reader_text_mode))
                                    }
                                }
                            }
                            // Issue #9: area-select layer — drag a rect, save crops
                            // the page from a fresh ≥ 2× re-render (F9.5). y normalizes
                            // over the on-screen IMAGE height (cross-issue 4+9 fix).
                            if (captureModeNow == CaptureMode.AREA) {
                                AreaSelectOverlay(
                                    saving = captureInFlightNow,
                                    contentHeightPx = displaySize.height,
                                    onSave = { rect -> onSaveAreaCrop(page, rect) },
                                    onCancel = { onSetCaptureMode(CaptureMode.NONE) },
                                    modifier = Modifier.matchParentSize(),
                                )
                            }
                            // Tap zones live inside the scrollable content: a vertical
                            // drag anywhere scrolls, a tap still turns the page.
                            // Issue #8: a long press selects the word under the point
                            // (zone-local offset → page-space via the zone fractions).
                            // Issue #6: TEXT mode is the explicit default - while a draw
                            // tool is active the zones step aside so drags draw ink.
                            // RP-136 (F7): the zone row defers to the system-gesture
                            // strips - back-swipe and predictive back keep priority
                            // over our edge tap zones (spec: "system gestures &
                            // predictive back unaffected").
                            // RP-139 (F8): the same row carries the swipe - a
                            // horizontal drag turns the page (after the inset, so
                            // the system strips stay out of it), while a vertical
                            // drag bubbles up to the page's own scroll; it steps
                            // aside while the page is magnified, where horizontal
                            // drags pan the zoom.
                            if (captureModeNow == CaptureMode.NONE || captureModeNow == CaptureMode.TEXT) Row(
                                modifier = Modifier
                                    .matchParentSize()
                                    .windowInsetsPadding(
                                        WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal),
                                    )
                                    .pdfSwipeTurn(
                                        enabled = zoomScale <= ZOOM_MIN,
                                        minDistancePx = with(LocalDensity.current) {
                                            SWIPE_TURN_MIN_DISTANCE_DP.dp.toPx()
                                        },
                                        onTurn = { turn ->
                                            if (turn == SwipeTurn.PREVIOUS) onPreviousPage()
                                            else onNextPage()
                                        },
                                    ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(leftPercent.toFloat().coerceAtLeast(MIN_ZONE_SPAN))
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { offset ->
                                                    // RP-109 (F9.2): a tap that hits
                                                    // an existing mark opens its
                                                    // mini-menu instead of turning.
                                                    // RP-138 (F3): the visual point is
                                                    // mapped back through the zoom
                                                    // transform first.
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = offset.x / w * leftFraction,
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, leftFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    val hit = onPageMarkTap(page, point.x, point.y)
                                                    if (!hit) onPreviousPage()
                                                },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    // Audit cross-issue fix: map y over the IMAGE
                                                    // rect, not the zone box - on short pages the
                                                    // zones extend below the image and the raw
                                                    // fraction compressed the coordinate.
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = offset.x / w * leftFraction,
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, leftFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    onPdfWordTap(page, point.x, point.y)
                                                },
                                            )
                                        }
                                        .pageTurnZoneSemantics(previousZoneLabel) {
                                            onPreviousPage()
                                        },
                                )
                                Box(
                                    Modifier
                                        .weight(centreWeight.toFloat())
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = leftFraction + offset.x / w * centreFraction,
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, centreFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    val hit = onPageMarkTap(page, point.x, point.y)
                                                    if (!hit) onToggleChrome()
                                                },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = leftFraction + offset.x / w * centreFraction,
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, centreFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    onPdfWordTap(page, point.x, point.y)
                                                },
                                                // RP-138 (F3): double-tap in the
                                                // reading area toggles fit <-> zoom
                                                // around the tapped point (instant
                                                // under reduced motion).
                                                onDoubleTap = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val anchor = zonePointToLocal(
                                                        fx = leftFraction + offset.x / w * centreFraction,
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, centreFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    val target =
                                                        if (zoomScale > ZOOM_MIN) ZOOM_MIN else ZOOM_DOUBLE_TAP
                                                    val factor = target / zoomScale
                                                    if (reducedMotion) {
                                                        zoomScope.launch {
                                                            transformState.zoomBy(factor, anchor)
                                                        }
                                                    } else {
                                                        zoomScope.launch {
                                                            transformState.animateZoomBy(
                                                                zoomFactor = factor,
                                                                centroid = anchor,
                                                            )
                                                        }
                                                    }
                                                },
                                            )
                                        },
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(rightPercent.toFloat().coerceAtLeast(MIN_ZONE_SPAN))
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = rightStartFraction + offset.x / w * (1f - rightStartFraction),
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, 1f - rightStartFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    val hit = onPageMarkTap(page, point.x, point.y)
                                                    if (!hit) onNextPage()
                                                },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    val point = pageFractionAfterZoom(
                                                        fx = rightStartFraction + offset.x / w * (1f - rightStartFraction),
                                                        fy = offset.y / imgH,
                                                        rowWidthPx = zoneRowWidthPx(w, 1f - rightStartFraction),
                                                        boxWidthPx = displaySize.width.coerceAtLeast(1).toFloat(),
                                                        boxHeightPx = imgH,
                                                        zoom = zoomScale,
                                                        pan = zoomPan,
                                                    )
                                                    onPdfWordTap(page, point.x, point.y)
                                                },
                                            )
                                        }
                                        .pageTurnZoneSemantics(nextZoneLabel) {
                                            onNextPage()
                                        },
                                )
                            }
                        }
                    }
                    // Issue #8 + RP-109 (F9.2): floating selection toolbar over
                    // the pressed word — mark it, act on its text, or dismiss.
                    wordSelection?.takeIf { it.page == page }?.let { sel ->
                        val selectedText = sel.words.joinToString(" ")
                        SelectionToolbar(
                            background = background,
                            content = content,
                            previewText = selectedText,
                            selectedColor = highlightColorNow,
                            strikeAvailable = strikeAvailable,
                            showTextActions = true,
                            onColor = { colour ->
                                // The ViewModel consumes (and clears) the selection
                                // while building the anchor — clearing here first
                                // would lose the word anchor and downgrade the mark
                                // to a page-level one.
                                onPickHighlightColor(colour)
                                onCreateAnnotation(
                                    com.example.readflow.model.AnnotationType.HIGHLIGHT,
                                    colour,
                                )
                            },
                            onUnderline = {
                                onCreateAnnotation(
                                    com.example.readflow.model.AnnotationType.UNDERLINE,
                                    highlightColorNow,
                                )
                            },
                            onStrike = {
                                onCreateAnnotation(
                                    com.example.readflow.model.AnnotationType.STRIKE,
                                    highlightColorNow,
                                )
                            },
                            onNote = { noteOpen = true },
                            onCopy = { clipboard.setText(AnnotatedString(selectedText)) },
                            onSearch = onSearchSelection,
                            onShare = { shareSelection(selectedText) },
                            onDismiss = onClearPdfWordSelection,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 16.dp),
                        )
                    }
                }
            }
        }
    }

    if (goToOpen) {
        GoToPageDialog(
            totalPages = progress.totalPages,
            background = background,
            content = content,
            onGo = { page -> goToOpen = false; onGoToPage(page) },
            onDismiss = { goToOpen = false },
        )
    }

    if (noteOpen) {
        NoteDialog(
            background = background,
            content = content,
            onSave = onSaveNote,
            onSaved = { noteOpen = false },
            onDismiss = { noteOpen = false },
        )
    }

    // RP-109 (F9.2): tapping a persisted mark — a PDF rect hit-test in the page
    // zones, or a decoration tap on EPUB — opens its mini-menu: recolour in one
    // tap, attach or edit its note, or delete it.
    selectedMarkNow?.takeIf { !markNoteOpen }?.let { mark ->
        HighlightMiniMenu(
            background = background,
            content = content,
            selectedColor = mark.color ?: highlightColorNow,
            notePreview = mark.noteText,
            onColor = { colour -> onRecolorMark(mark, colour) },
            onNote = { markNoteOpen = true },
            onDelete = { onDeleteHighlight(mark.id) },
            onDismiss = onDismissMarkMenu,
        )
    }
    if (markNoteOpen) {
        selectedMarkNow?.let { mark ->
            NoteDialog(
                background = background,
                content = content,
                initialText = mark.noteText.orEmpty(),
                onSave = { text -> onSaveMarkNote(mark, text) },
                onSaved = {
                    markNoteOpen = false
                    onDismissMarkMenu()
                },
                onDismiss = { markNoteOpen = false },
            )
        }
    }

    // F9.2: five highlight colours (yellow/blue/green/purple/red per spec).
    // Issue #3: the last-used colour is preselected and one tap re-applies it;
    // picking a colour remembers it for every following highlight.
    // RP-109 (F9.2): the dialog's Copy/Search/Share act on the engine's
    // selected text, read once when the bar opens. A null result means the
    // format cannot report text (ADR-006) — those actions then stay hidden
    // instead of firing on something we do not have.
    var selectionBarText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(highlightBarOpen) {
        selectionBarText = if (highlightBarOpen) onSelectionText() else null
    }

    if (highlightBarOpen) {
        SelectionActionBar(
            background = background,
            content = content,
            previewText = selectionBarText,
            selectedColor = highlightColorNow,
            strikeAvailable = strikeAvailable,
            showTextActions = selectionBarText != null,
            onColor = { colour ->
                highlightBarOpen = false
                onPickHighlightColor(colour)
                onCreateAnnotation(com.example.readflow.model.AnnotationType.HIGHLIGHT, colour)
            },
            onUnderline = {
                highlightBarOpen = false
                onCreateAnnotation(
                    com.example.readflow.model.AnnotationType.UNDERLINE,
                    highlightColorNow,
                )
            },
            onStrike = {
                highlightBarOpen = false
                onCreateAnnotation(
                    com.example.readflow.model.AnnotationType.STRIKE,
                    highlightColorNow,
                )
            },
            onNote = { highlightBarOpen = false; noteOpen = true },
            onCopy = { selectionBarText?.let { clipboard.setText(AnnotatedString(it)) } },
            onSearch = { highlightBarOpen = false; onSearchSelection() },
            onShare = { selectionBarText?.let(shareSelection) },
            onDismiss = { highlightBarOpen = false },
        )
    }

    // Issue #2: visual bookmark list — page, label, added date; tap navigates.
    if (bookmarksOpen) {
        BookmarksSheet(
            bookmarks = bookmarkList,
            background = background,
            content = content,
            onJump = { page ->
                bookmarksOpen = false
                onGoToPage(page)
            },
            onDismiss = { bookmarksOpen = false },
        )
    }

    if (tocOpen) {
        TocSheet(
            toc = toc.collectAsStateWithLifecycle().value,
            // RP-140 (F7): the chapter only counts while one is known -
            // chapterIndex defaults to 0 before the first chapter resolves.
            chapterIndex = progress.chapterTitle?.let { progress.chapterIndex },
            background = background,
            content = content,
            onJump = { location ->
                tocOpen = false
                onGoToLocation(location)
            },
            onDismiss = { tocOpen = false },
        )
    }

    if (searchOpen) {
        SearchSheet(
            onQuery = onSearchQuery,
            results = searchResults.collectAsStateWithLifecycle().value,
            background = background,
            content = content,
            onJump = { location ->
                searchOpen = false
                onGoToLocation(location)
            },
            onPrevious = onPreviousSearchResult,
            onNext = onNextSearchResult,
            onClose = {
                searchOpen = false
                onCloseSearch()
            },
        )
    }
}

/**
 * F9.3: standalone note editor — max 10 000 chars, empty text disables save.
 * RP-157: the draft is `rememberSaveable` (rotation/process death keep it),
 * a save runs to completion before the dialog closes (save-then-close), and
 * a failed save keeps the draft open behind the spec's failure line + Retry
 * (Design §114 — never silently discard user writing).
 */
@Composable
internal fun NoteDialog(
    background: Color,
    content: Color,
    onSave: suspend (String) -> Boolean,
    onSaved: () -> Unit,
    onDismiss: () -> Unit,
    initialText: String = "",
) {
    var text by rememberSaveable(initialText) { mutableStateOf(initialText) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_add_note)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        if (it.length <= NOTE_MAX_CHARS) {
                            text = it
                            failed = false
                        }
                    },
                    label = { Text(stringResource(ReaderR.string.reader_note_hint)) },
                    minLines = MIN_NOTE_LINES,
                    maxLines = MAX_NOTE_LINES,
                )
                if (failed) {
                    Text(
                        text = stringResource(ReaderR.string.reader_note_save_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() && !saving,
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = {
                    scope.launch {
                        saving = true
                        val saved = onSave(text.trim())
                        saving = false
                        if (saved) onSaved() else failed = true
                    }
                },
            ) {
                Text(
                    stringResource(
                        if (failed) ReaderR.string.reader_retry else ReaderR.string.reader_save,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = onDismiss,
            ) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

@Composable
private fun GoToPageDialog(
    totalPages: Int,
    background: Color,
    content: Color,
    onGo: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val page = text.toIntOrNull()
    val valid = page != null && page in 1..totalPages
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_go_to_page)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isDigit() }.take(MAX_PAGE_INPUT_CHARS) },
                    label = { Text(stringResource(ReaderR.string.reader_go_to_page_field, totalPages)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = { onGo(page ?: 1) },
            ) {
                Text(stringResource(ReaderR.string.reader_go))
            }
        },
        dismissButton = {
            TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = onDismiss,
            ) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}


/**
 * Issue #2: the visual bookmark list. Each row shows the page label, the
 * bookmark's auto label, and its date; tapping navigates to that page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarksSheet(
    bookmarks: List<com.example.readflow.model.Annotation>,
    background: Color,
    content: Color,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = background,
        contentColor = content,
    ) {
        if (bookmarks.isEmpty()) {
            Text(
                text = stringResource(ReaderR.string.reader_bookmarks_empty),
                modifier = Modifier.padding(24.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
            ) {
                items(bookmarks, key = { it.id }) { bookmark ->
                    val page = runCatching {
                        com.example.readflow.data.local.Mappers.pdfAnchorFromJson(bookmark.anchorJson).page
                    }.getOrNull() ?: 0
                    TextButton(
                        onClick = { onJump(page + BOOKMARK_PAGE_OFFSET) },
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(ReaderR.string.reader_search_page, (page + BOOKMARK_PAGE_OFFSET).toString()),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                text = bookmark.label ?: stringResource(ReaderR.string.reader_bookmark_unlabelled),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * F7: TOC bottom sheet — the engine's nested entries, the current chapter
 * marked, tap to jump. The body lives in [TocSheetContent] so the nested
 * rows and the active chapter can be rendered directly in tests (this
 * wrapper is a separate dialog window, like [SearchSheet]'s split).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TocSheet(
    toc: List<com.example.readflow.document.TocItem>,
    chapterIndex: Int?,
    background: Color,
    content: Color,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = background,
        contentColor = content,
    ) {
        TocSheetContent(
            toc = toc,
            chapterIndex = chapterIndex,
            content = content,
            onJump = onJump,
        )
    }
}

/**
 * RP-140 (F7): the sheet's body. Entries flatten parent-before-children
 * (PDF outlines nest; each level indents), and the row the engine's
 * [chapterIndex] points at carries the selected state TalkBack announces
 * plus a bolder, primary-coloured label — never colour alone. [chapterIndex]
 * is null while no chapter is known, which marks nothing.
 */
@Composable
internal fun TocSheetContent(
    toc: List<com.example.readflow.document.TocItem>,
    chapterIndex: Int?,
    content: Color,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
) {
    if (toc.isEmpty()) {
        Text(
            text = stringResource(ReaderR.string.reader_toc_empty),
            modifier = Modifier.padding(24.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val rows = tocRows(toc)
    val activeIndex = chapterIndex?.let { activeTocRowIndex(rows, it) } ?: -1
    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        itemsIndexed(
            rows,
            key = { _, row -> row.item.title + row.item.location.hashCode() },
        ) { index, row ->
            val isActive = index == activeIndex
            TextButton(
                onClick = { onJump(row.item.location) },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (isActive) MaterialTheme.colorScheme.primary else content,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (row.depth * TOC_ROW_INDENT_DP).dp)
                    .semantics { selected = isActive },
            ) {
                Text(
                    text = row.item.title.ifBlank { stringResource(ReaderR.string.reader_toc_entry_blank) },
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Start,
                    fontWeight = if (isActive) FontWeight.Bold else null,
                )
            }
        }
    }
}

/**
 * F7: search bottom sheet — incremental query, snippet + page label, next/
 * prev stepping, tap to jump. The body lives in [SearchSheetContent] so it can
 * be rendered directly in tests (this wrapper is a separate dialog window).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchSheet(
    onQuery: (String) -> Unit,
    results: List<com.example.readflow.document.SearchHit>,
    background: Color,
    content: Color,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        containerColor = background,
        contentColor = content,
    ) {
        SearchSheetContent(
            onQuery = onQuery,
            results = results,
            content = content,
            onJump = onJump,
            onPrevious = onPrevious,
            onNext = onNext,
        )
    }
}

/**
 * RP-127 (F7): the search sheet's body. Result rows key on [SearchHit.id] —
 * the list-local identity the reader assigns when publishing — so duplicate
 * excerpts at one location cannot collide as keys; the next/prev controls are
 * labelled for TalkBack (N7) and only step while there are results.
 */
@Composable
internal fun SearchSheetContent(
    onQuery: (String) -> Unit,
    results: List<com.example.readflow.document.SearchHit>,
    content: Color,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    // RP-143 (focus order): opening Search must put the cursor in the field -
    // TalkBack and IME users otherwise start with focus nowhere.
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { searchFocus.requestFocus() }
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onQuery(it)
            },
            label = { Text(stringResource(ReaderR.string.reader_search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .focusRequester(searchFocus),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrevious, enabled = results.isNotEmpty()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.NavigateBefore,
                    contentDescription = stringResource(ReaderR.string.reader_search_prev),
                    tint = content,
                )
            }
            IconButton(onClick = onNext, enabled = results.isNotEmpty()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                    contentDescription = stringResource(ReaderR.string.reader_search_next),
                    tint = content,
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp,
            ),
        ) {
            items(results, key = { it.id }) { hit ->
                TextButton(
                    onClick = { onJump(hit.location) },
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            text = hit.excerpt,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = MAX_SEARCH_SNIPPET_LINES,
                        )
                        Text(
                            text = stringResource(ReaderR.string.reader_search_page, hit.pageLabel),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Issue #9 (shared): drag-to-select rectangle overlay used by both the PDF page
 * (crop re-rendered at ≥ 2×, F9.5) and the EPUB container view (captured at
 * screen resolution — the documented F9.5 limitation). Reports the selection as
 * a [NormRect] in the overlay's own coordinate space; the owner maps it to
 * page/view space via [contentHeightPx] when the two differ.
 */
@Composable
private fun AreaSelectOverlay(
    saving: Boolean,
    onSave: (NormRect) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    contentHeightPx: Int = 0,
) {
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    Box(modifier.onSizeChanged { overlaySize = it }) {
        Canvas(
            Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragStart = offset
                            dragEnd = offset
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            dragEnd = change.position
                        },
                    )
                },
        ) {
            val start = dragStart
            val end = dragEnd
            if (start != null && end != null) {
                drawRect(
                    color = Color(AREA_TINT_ARGB),
                    topLeft = Offset(minOf(start.x, end.x), minOf(start.y, end.y)),
                    size = Size(
                        kotlin.math.abs(end.x - start.x),
                        kotlin.math.abs(end.y - start.y),
                    ),
                )
                drawRect(
                    color = Color(AREA_BORDER_ARGB),
                    topLeft = Offset(minOf(start.x, end.x), minOf(start.y, end.y)),
                    size = Size(
                        kotlin.math.abs(end.x - start.x),
                        kotlin.math.abs(end.y - start.y),
                    ),
                    style = Stroke(AREA_BORDER_WIDTH_DP.dp.toPx()),
                )
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                enabled = !saving && dragStart != null && dragEnd != null,
                onClick = {
                    val start = dragStart ?: return@TextButton
                    val end = dragEnd ?: return@TextButton
                    val w = overlaySize.width.coerceAtLeast(1).toFloat()
                    // y normalizes over the owner's content height when given (the
                    // PDF image rect), else over this overlay's own height (EPUB:
                    // overlay covers the container exactly).
                    val h = (if (contentHeightPx > 0) contentHeightPx else overlaySize.height)
                        .coerceAtLeast(1).toFloat()
                    val rect = NormRect(
                        l = (minOf(start.x, end.x) / w).coerceIn(0f, 1f),
                        t = (minOf(start.y, end.y) / h).coerceIn(0f, 1f),
                        r = (maxOf(start.x, end.x) / w).coerceIn(0f, 1f),
                        b = (maxOf(start.y, end.y) / h).coerceIn(0f, 1f),
                    )
                    onSave(rect)
                    dragStart = null
                    dragEnd = null
                },
            ) {
                Text(
                    if (saving) stringResource(ReaderR.string.reader_capture_saving)
                    else stringResource(ReaderR.string.reader_capture_save),
                )
            }
            TextButton(onClick = onCancel) {
                Text(stringResource(ReaderR.string.reader_capture_cancel))
            }
        }
    }
}

/**
 * F4/N6: native container filled by the engine's reader host. Installs once per
 * container view — rotation (and any engine rebuild) produces a new container id,
 * so a stale fragment is handed back to the engine to re-install instead of staying
 * bound to a container that no longer exists (blank screen). Taps/gestures inside
 * belong to the engine (its input listeners surface centre-taps and external links
 * back to this screen).
 */
/**
 * RP-143: Readium must host its fragments in a [androidx.fragment.app.FragmentActivity];
 * the view context is usually the activity itself but may be a wrapper, so
 * unwrap the chain instead of casting blindly (a non-activity context used to
 * throw ClassCastException at the point of install).
 */
internal fun android.content.Context.findFragmentActivity(): androidx.fragment.app.FragmentActivity? {
    var current: android.content.Context? = this
    while (current != null) {
        if (current is androidx.fragment.app.FragmentActivity) return current
        current = (current as? android.content.ContextWrapper)?.baseContext
    }
    return null
}

@Composable
private fun EngineReaderContainer(
    readerHost: com.example.readflow.document.ReaderFragmentHost,
    animatedPageTurns: Boolean,
    modifier: Modifier = Modifier,
    onContainerCreated: (android.widget.FrameLayout) -> Unit = {},
) {
    val view = LocalView.current
    AndroidView(
        factory = { ctx ->
            android.widget.FrameLayout(ctx).apply {
                id = android.view.View.generateViewId()
            }.also(onContainerCreated)
        },
        update = { container ->
            val activity = view.context.findFragmentActivity()
            if (activity != null && readerHost.installedContainerId != container.id) {
                readerHost.install(
                    activity = activity,
                    containerId = container.id,
                    animatedPageTurns = animatedPageTurns,
                )
            }
        },
        modifier = modifier,
    )
}

private const val MAX_PAGE_INPUT_CHARS = 6

private const val MAX_SEARCH_SNIPPET_LINES = 3
private const val NOTE_MAX_CHARS = 10_000
private const val MIN_NOTE_LINES = 4
private const val MAX_NOTE_LINES = 10
private const val RESUME_SNACK_MS = 2_000L

/**
 * RP-110 (F7): what a scrub release will land on - the target page's
 * thumbnail plus its page label. A reflow engine has no page renderer and
 * returns null, so EPUB honestly shows the label alone (the same fallback the
 * reader body uses) instead of a fake thumbnail.
 */
@Composable
private fun ScrubPreview(
    pageIndex: Int,
    totalPages: Int,
    renderThumbnail: suspend (Int) -> android.graphics.Bitmap?,
    background: Color,
    content: Color,
) {
    val label = stringResource(ReaderR.string.reader_page_of, pageIndex + 1, totalPages)
    val thumbnail by produceState<android.graphics.Bitmap?>(
        initialValue = null,
        key1 = pageIndex,
    ) {
        value = runCatching { renderThumbnail(pageIndex) }.getOrNull()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bitmap = thumbnail
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(SCRUB_THUMB_WIDTH_DP.dp)
                    .height(SCRUB_THUMB_HEIGHT_DP.dp)
                    .padding(end = 8.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = content,
        )
    }
}

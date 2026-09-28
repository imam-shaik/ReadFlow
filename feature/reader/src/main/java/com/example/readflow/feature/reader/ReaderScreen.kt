package com.example.readflow.feature.reader

import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
import com.example.readflow.model.NormRect
import com.example.readflow.model.ReadingPace
import com.example.readflow.feature.reader.CaptureMode
import com.example.readflow.feature.reader.NormPoint
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.ui.theme.StatusBarAppearance
import com.example.readflow.ui.theme.readerColors
import com.example.readflow.feature.reader.R as ReaderR

/** Extra render resolution beyond density — keeps text crisp on high-DPI screens. */
private const val RENDER_QUALITY_FACTOR = 2f

/** Issue #8: tap-zone percents sum to this base (settings contract). */
private const val ZONE_PERCENT_BASE = 100

/** Issue #8: alpha of highlight rects drawn over the rendered page. */
private const val HIGHLIGHT_OVERLAY_ALPHA = 0.35f

/** Issue #8: tint of the live word selection before a colour is picked. */
private const val SELECTION_TINT_ARGB = 0xFF64B5F6.toInt()

/** Issue #8: selected-word preview length cap in the chip row. */
private const val MAX_SELECTION_PREVIEW_CHARS = 24

/** Issue #9: ink colour for freehand drawing (indigo 500). */
private const val DRAW_INK_ARGB = 0xFF3F51B5.toInt()

/** Issue #9: ink stroke width in px on the display box. */
private const val DRAW_STROKE_WIDTH = 4f

/** Issue #9: a stroke shorter than this many points is ignored as noise. */
private const val DRAW_MIN_LIVE_POINTS = 2

/** Issue #9: fill tint of the area-selection rectangle. */
private const val AREA_TINT_ARGB = 0x3364B5F6

/** Issue #9: border colour of the area-selection rectangle. */
private const val AREA_BORDER_ARGB = 0xFF64B5F6.toInt()

/** Issue #9: area-selection border width in px. */
private const val AREA_BORDER_WIDTH = 2f

/** Issue #9: minimum normalized width/height of a savable area crop. */
private const val AREA_MIN_SIZE = 0.02f

/** F13: reader-chrome progress track alpha over the reading background. */
private const val PROGRESS_TRACK_ALPHA = 0.25f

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
    onOpenAnnotations: (String) -> Unit,
    onSpeedRead: (String) -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val resumedPage by viewModel.resumedAtPage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var chromeVisible by remember { mutableStateOf(true) }
    var externalLinkToConfirm by remember { mutableStateOf<String?>(null) }

    // D14: flush the debounced position write when the reader leaves composition.
    DisposableEffect(Unit) {
        onDispose { viewModel.flushPosition() }
    }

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
            onOpenAnnotations = { onOpenAnnotations(viewModel.bookId) },
            onSpeedRead = { onSpeedRead(viewModel.bookId) },
            onKeyEvent = viewModel::onKeyEvent,
            renderPage = viewModel::renderPage,
            readerHost = viewModel.readerHost,
            animatedPageTurns = !current.settings.reduceMotion,
            onExternalLink = { url -> externalLinkToConfirm = url },
            bookmarks = viewModel.bookmarks.collectAsStateWithLifecycle().value,
            isBookmarked = viewModel::bookmarkedAtCurrentLocation,
            onToggleBookmark = viewModel::toggleBookmark,
            onSaveNote = viewModel::saveNote,
            toc = viewModel.toc,
            searchResults = viewModel.searchResults,
            onSearchQuery = viewModel::onSearchQuery,
            onCloseSearch = viewModel::closeSearch,
            onGoToLocation = viewModel::goToLocation,
            onCreateHighlight = viewModel::createHighlight,
            onPageScrolled = viewModel::onPageScrolled,
            // Issue #8: PDF word selection + persisted highlight overlays.
            pdfWordSelection = viewModel.pdfWordSelection.collectAsStateWithLifecycle().value,
            pdfHighlightOverlays = viewModel.pdfHighlightOverlays.collectAsStateWithLifecycle().value,
            onPdfWordTap = viewModel::onPdfWordTap,
            onClearPdfWordSelection = viewModel::clearPdfWordSelection,
            // Issue #9: draw + area-capture tools over the rendered PDF page.
            captureMode = viewModel.captureMode.collectAsStateWithLifecycle().value,
            captureInFlight = viewModel.captureInFlight.collectAsStateWithLifecycle().value,
            onSetCaptureMode = viewModel::setCaptureMode,
            onSaveDrawing = viewModel::saveDrawing,
            onSaveAreaCrop = viewModel::saveAreaCrop,
            onCaptureReflowArea = viewModel::saveReflowAreaCrop,
            onAttachImage = viewModel::attachImage,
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
                modifier = Modifier.padding(top = 48.dp),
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
        description = error.message,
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
    onKeyEvent: (KeyEvent) -> Boolean,
    renderPage: suspend (Int, Float) -> android.graphics.Bitmap?,
    readerHost: com.example.readflow.document.ReaderFragmentHost?,
    animatedPageTurns: Boolean,
    onExternalLink: (String) -> Unit,
    bookmarks: List<com.example.readflow.model.Annotation>,
    isBookmarked: (List<com.example.readflow.model.Annotation>) -> Boolean,
    onToggleBookmark: () -> Unit,
    onSaveNote: (String) -> Unit,
    toc: StateFlow<List<com.example.readflow.document.TocItem>>,
    searchResults: StateFlow<List<com.example.readflow.document.SearchHit>>,
    onSearchQuery: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onGoToLocation: (com.example.readflow.model.ReadingLocation) -> Unit,
    onCreateHighlight: (Int) -> Unit,
    onPageScrolled: (Float) -> Unit,
    pdfWordSelection: PdfWordSelection?,
    pdfHighlightOverlays: List<PdfHighlightOverlay>,
    onPdfWordTap: (Int, Float, Float) -> Unit,
    onClearPdfWordSelection: () -> Unit,
    captureMode: CaptureMode,
    captureInFlight: Boolean,
    onSetCaptureMode: (CaptureMode) -> Unit,
    onSaveDrawing: (Int, List<NormPoint>, Int) -> Unit,
    onSaveAreaCrop: (Int, NormRect) -> Unit,
    onCaptureReflowArea: (NormRect, android.view.View) -> Unit,
    onAttachImage: (android.net.Uri) -> Unit,
) {
    var noteOpen by remember { mutableStateOf(false) }
    var tocOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var highlightBarOpen by remember { mutableStateOf(false) }
    // F9.4: attach an image to the book's annotations (Photo Picker — no
    // storage permission; N-permissions rule).
    val imagePicker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let(onAttachImage) }
    val bookmarkOn = isBookmarked(bookmarks)
    val progress = state.progress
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
        readerHost?.let { host ->
            linkJob = hostScope.launch { host.externalLinkRequests.collect { onExternalLink(it) } }
            tapJob = hostScope.launch { host.centreTapRequests.collect { onToggleChrome() } }
        }
        onDispose {
            linkJob?.cancel()
            tapJob?.cancel()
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
    var goToOpen by remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Scaffold(
        modifier = Modifier
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { onKeyEvent(it.nativeKeyEvent) },
        containerColor = background,
        topBar = {
            if (chromeVisible) {
                TopAppBar(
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
                        IconButton(onClick = { goToOpen = true }) {
                            Icon(
                                Icons.Default.Numbers,
                                contentDescription = stringResource(ReaderR.string.reader_go_to_page),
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
                        // F9.3: standalone note pinned at the current position.
                        IconButton(onClick = { noteOpen = true }) {
                            Icon(
                                Icons.Default.EditNote,
                                contentDescription = stringResource(ReaderR.string.reader_add_note),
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
                        // F9.4: attach an image annotation (Photo Picker).
                        IconButton(
                            onClick = {
                                imagePicker.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        androidx.activity.result.contract.ActivityResultContracts
                                            .PickVisualMedia.ImageOnly,
                                    ),
                                )
                            },
                        ) {
                            Icon(
                                Icons.Default.AddPhotoAlternate,
                                contentDescription = stringResource(ReaderR.string.reader_attach_image),
                            )
                        }
                        // Issue #9: draw + area-screenshot tools over the PDF page.
                        IconButton(
                            onClick = {
                                onSetCaptureMode(
                                    if (captureMode == CaptureMode.DRAW) CaptureMode.NONE else CaptureMode.DRAW,
                                )
                            },
                        ) {
                            Icon(
                                Icons.Default.Draw,
                                contentDescription = stringResource(ReaderR.string.reader_draw_mode),
                            )
                        }
                        IconButton(
                            onClick = {
                                onSetCaptureMode(
                                    if (captureMode == CaptureMode.AREA) CaptureMode.NONE else CaptureMode.AREA,
                                )
                            },
                        ) {
                            Icon(
                                Icons.Default.Crop,
                                contentDescription = stringResource(ReaderR.string.reader_area_screenshot),
                            )
                        }
                        // F7: TOC + search entries in the top bar (F7 top-bar spec).
                        IconButton(onClick = { searchOpen = true }) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(ReaderR.string.reader_search),
                            )
                        }
                        IconButton(onClick = { tocOpen = true }) {
                            Icon(
                                Icons.Default.MenuBook,
                                contentDescription = stringResource(ReaderR.string.reader_toc),
                            )
                        }
                        IconButton(onClick = onOpenAnnotations) {
                            Icon(
                                Icons.Default.CollectionsBookmark,
                                contentDescription = stringResource(ReaderR.string.reader_open_annotations),
                            )
                        }
                        IconButton(onClick = onSpeedRead) {
                            Icon(
                                Icons.Default.Speed,
                                contentDescription = stringResource(ReaderR.string.reader_speed_reading),
                            )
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
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        // N7: never invent a page number — an unresolvable position
                        // shows the honest "unknown" label, percent stays real.
                        Text(
                            text = if (progress.pageKnown) pageLabel else unknownLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = content,
                        )
                        Text(
                            text = if (progress.pageKnown) {
                                "$percentLabel · $pagesLeftLabel · $timeLeftLabel"
                            } else {
                                "$percentLabel · $timeLeftLabel"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = content,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        color = content,
                        trackColor = content.copy(alpha = PROGRESS_TRACK_ALPHA),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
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
                    if (captureMode == CaptureMode.AREA) {
                        AreaSelectOverlay(
                            saving = captureInFlight,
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
                val centreWeight = (100 - leftPercent - rightPercent).coerceAtLeast(0).coerceAtLeast(1)
                val page = progress.currentPage - 1
                val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = page) {
                    value = if (page in 0 until progress.totalPages) {
                        renderPage(page, density)
                    } else {
                        null
                    }
                }
                val scrollState = rememberScrollState()
                LaunchedEffect(page, bitmap) {
                    if (bitmap == null) return@LaunchedEffect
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
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState),
                    ) {
                        // F8 tall pages: the content scrolls, so the bottom of the page
                        // is reachable (FillWidth without a scroll used to cut it off).
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = viewportHeight),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    // Issue #9: tools map drag coords to page space via
                                    // this on-screen box.
                                    .onSizeChanged { displaySize = it },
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
                                // Issue #8: persisted highlight rects under the page.
                                val pageOverlays = pdfHighlightOverlays.filter { it.page == page }
                                val selection = pdfWordSelection?.takeIf { it.page == page }
                                if (pageOverlays.isNotEmpty() || selection != null) {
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
                                        pageOverlays.forEach { overlay ->
                                            overlay.rects.forEach { rect ->
                                                drawNorm(
                                                    rect,
                                                    Color(overlay.colorArgb).copy(
                                                        alpha = HIGHLIGHT_OVERLAY_ALPHA,
                                                    ),
                                                )
                                            }
                                        }
                                        selection?.rects?.forEach { rect ->
                                            drawNorm(rect, Color(SELECTION_TINT_ARGB))
                                        }
                                    }
                                }
                            }
                            // Issue #9: freehand ink layer — replaces the tap zones
                            // while the tool is active so drags draw ink.
                            if (captureMode == CaptureMode.DRAW) {
                                var strokes by remember(page) {
                                    mutableStateOf(listOf<List<Offset>>(emptyList()))
                                }
                                var liveStroke by remember(page) { mutableStateOf(listOf<Offset>()) }
                                Canvas(
                                    Modifier
                                        .matchParentSize()
                                        .pointerInput(page) {
                                            detectDragGestures(
                                                onDragStart = { offset -> liveStroke = listOf(offset) },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    liveStroke = liveStroke + change.position
                                                },
                                                onDragEnd = {
                                                    if (liveStroke.size >= DRAW_MIN_LIVE_POINTS) {
                                                        strokes = strokes + listOf(liveStroke)
                                                    }
                                                    liveStroke = emptyList()
                                                },
                                            )
                                        },
                                ) {
                                    fun drawStroke(stroke: List<Offset>) {
                                        if (stroke.size < DRAW_MIN_LIVE_POINTS) return
                                        for (i in 1 until stroke.size) {
                                            drawLine(
                                                color = Color(DRAW_INK_ARGB),
                                                start = stroke[i - 1],
                                                end = stroke[i],
                                                strokeWidth = DRAW_STROKE_WIDTH,
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                    strokes.forEach(::drawStroke)
                                    drawStroke(liveStroke)
                                }
                                // Ink toolbar: confirm (map to page space, crop from a
                                // fresh re-render) or cancel.
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    TextButton(
                                        onClick = {
                                            val boxW = displaySize.width.coerceAtLeast(1).toFloat()
                                            val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                            val normStrokes = strokes.map { stroke ->
                                                stroke.map { pt ->
                                                    NormPoint(pt.x / boxW, (pt.y / imgH).coerceIn(0f, 1f))
                                                }
                                            }
                                            onSaveDrawing(
                                                page,
                                                normStrokes.flatten(),
                                                DRAW_INK_ARGB,
                                            )
                                            strokes = listOf(emptyList())
                                            liveStroke = emptyList()
                                        },
                                        enabled = displaySize != IntSize.Zero && strokes.any { it.isNotEmpty() },
                                    ) { Text(stringResource(ReaderR.string.reader_capture_save)) }
                                    TextButton(onClick = { onSetCaptureMode(CaptureMode.NONE) }) {
                                        Text(stringResource(ReaderR.string.reader_capture_cancel))
                                    }
                                }
                            }
                            // Issue #9: area-select layer — drag a rect, save crops
                            // the page from a fresh ≥ 2× re-render (F9.5). y normalizes
                            // over the on-screen IMAGE height (cross-issue 4+9 fix).
                            if (captureMode == CaptureMode.AREA) {
                                AreaSelectOverlay(
                                    saving = captureInFlight,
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
                            // Issue #9: while a capture tool is active the zones step
                            // aside so drags draw ink / select the area instead.
                            if (captureMode == CaptureMode.NONE) Row(modifier = Modifier.matchParentSize()) {
                                Box(
                                    modifier = Modifier
                                        .weight(leftPercent.toFloat().coerceAtLeast(0.01f))
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { onPreviousPage() },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    // Audit cross-issue fix: map y over the IMAGE
                                                    // rect, not the zone box — on short pages the
                                                    // zones extend below the image and the raw
                                                    // fraction compressed the coordinate.
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    onPdfWordTap(
                                                        page,
                                                        offset.x / w * leftFraction,
                                                        (offset.y / imgH).coerceIn(0f, 1f),
                                                    )
                                                },
                                            )
                                        }
                                        .semantics { contentDescription = previousZoneLabel },
                                )
                                Box(
                                    Modifier
                                        .weight(centreWeight.toFloat())
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { onToggleChrome() },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    onPdfWordTap(
                                                        page,
                                                        leftFraction + offset.x / w * centreFraction,
                                                        (offset.y / imgH).coerceIn(0f, 1f),
                                                    )
                                                },
                                            )
                                        },
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(rightPercent.toFloat().coerceAtLeast(0.01f))
                                        .fillMaxHeight()
                                        .pointerInput(page) {
                                            detectTapGestures(
                                                onTap = { onNextPage() },
                                                onLongPress = { offset ->
                                                    val w = size.width.coerceAtLeast(1).toFloat()
                                                    val imgH = displaySize.height.coerceAtLeast(1).toFloat()
                                                    onPdfWordTap(
                                                        page,
                                                        rightStartFraction + offset.x / w * (1f - rightStartFraction),
                                                        (offset.y / imgH).coerceIn(0f, 1f),
                                                    )
                                                },
                                            )
                                        }
                                        .semantics { contentDescription = nextZoneLabel },
                                )
                            }
                        }
                    }
                    // Issue #8: colour chips for the pressed word — highlight it or
                    // dismiss. A long press on empty margin clears the selection.
                    pdfWordSelection?.takeIf { it.page == page }?.let { sel ->
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = sel.words.joinToString(" ").take(MAX_SELECTION_PREVIEW_CHARS),
                                style = MaterialTheme.typography.labelMedium,
                                color = content,
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .padding(end = 4.dp),
                            )
                            HIGHLIGHT_COLOURS.forEach { (colour, name) ->
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            color = Color(colour),
                                            shape = androidx.compose.foundation.shape.CircleShape,
                                        )
                                        .clickable(onClick = {
                                            // createHighlight consumes (and clears) the
                                            // selection itself — clearing here first would
                                            // lose the word anchor and downgrade to page-level.
                                            onCreateHighlight(colour)
                                        })
                                        .semantics { contentDescription = name },
                                )
                            }
                        }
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
            onSave = { text -> noteOpen = false; onSaveNote(text) },
            onDismiss = { noteOpen = false },
        )
    }

    // F9.2: five highlight colours (yellow/blue/green/purple/red per spec).
    if (highlightBarOpen) {
        HighlightColourBar(
            background = background,
            content = content,
            onPick = { colour ->
                highlightBarOpen = false
                onCreateHighlight(colour)
            },
            onDismiss = { highlightBarOpen = false },
        )
    }

    if (tocOpen) {
        TocSheet(
            toc = toc.collectAsStateWithLifecycle().value,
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
            onClose = {
                searchOpen = false
                onCloseSearch()
            },
        )
    }
}

/** F9.3: standalone note editor — max 10 000 chars, empty text disables save. */
@Composable
private fun NoteDialog(
    background: Color,
    content: Color,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_add_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= NOTE_MAX_CHARS) text = it },
                label = { Text(stringResource(ReaderR.string.reader_note_hint)) },
                minLines = MIN_NOTE_LINES,
                maxLines = MAX_NOTE_LINES,
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = { onSave(text.trim()) },
            ) { Text(stringResource(ReaderR.string.reader_save)) }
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

/** F9.2 highlight colours (spec: yellow, blue, green, purple, red). */
private val HIGHLIGHT_COLOURS = listOf(
    0xFFFFEB3B.toInt() to "yellow",
    0xFF64B5F6.toInt() to "blue",
    0xFF81C784.toInt() to "green",
    0xFFBA68C8.toInt() to "purple",
    0xFFE57373.toInt() to "red",
)

/** F9.2: colour picker row for new highlights; labels serve TalkBack (N7). */
@Composable
private fun HighlightColourBar(
    background: Color,
    content: Color,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_highlight)) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HIGHLIGHT_COLOURS.forEach { (colour, name) ->
                    Box(
                        modifier = Modifier
                            .padding(4.dp)
                            .size(48.dp)
                            .background(
                                color = Color(colour),
                                shape = androidx.compose.foundation.shape.CircleShape,
                            )
                            .clickable(onClick = { onPick(colour) })
                            .semantics { contentDescription = name },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = onDismiss,
            ) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

/** F7: TOC bottom sheet — flat list of the engine's TOC entries, tap to jump. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TocSheet(
    toc: List<com.example.readflow.document.TocItem>,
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
        if (toc.isEmpty()) {
            Text(
                text = stringResource(ReaderR.string.reader_toc_empty),
                modifier = Modifier.padding(24.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp),
            ) {
                items(toc, key = { it.title + it.location.hashCode() }) { entry ->
                    TextButton(
                        onClick = { onJump(entry.location) },
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = entry.title.ifBlank { stringResource(ReaderR.string.reader_toc_entry_blank) },
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }
        }
    }
}

/** F7: search bottom sheet — incremental query, snippet + page label, tap to jump. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchSheet(
    onQuery: (String) -> Unit,
    results: List<com.example.readflow.document.SearchHit>,
    background: Color,
    content: Color,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onClose,
        containerColor = background,
        contentColor = content,
    ) {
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
                .padding(horizontal = 16.dp),
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp,
            ),
        ) {
            items(results, key = { it.location.hashCode() + it.excerpt.hashCode() }) { hit ->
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
                    style = Stroke(AREA_BORDER_WIDTH),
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
            if (readerHost.installedContainerId != container.id) {
                readerHost.install(
                    activity = view.context as androidx.fragment.app.FragmentActivity,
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

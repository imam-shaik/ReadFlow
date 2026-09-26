package com.example.readflow.feature.reader

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.flow.StateFlow as VmStateFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.ReadingPace
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.ui.theme.readerColors
import com.example.readflow.feature.reader.R as ReaderR

/** Extra render resolution beyond density — keeps text crisp on high-DPI screens. */
private const val RENDER_QUALITY_FACTOR = 2f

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
        AlertDialog(
            onDismissRequest = { externalLinkToConfirm = null },
            title = { Text(stringResource(ReaderR.string.reader_external_link_title)) },
            text = { Text(stringResource(ReaderR.string.reader_external_link_body, url)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        externalLinkToConfirm = null
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        runCatching { context.startActivity(intent) }
                    },
                ) { Text(stringResource(ReaderR.string.reader_external_link_open)) }
            },
            dismissButton = {
                TextButton(onClick = { externalLinkToConfirm = null }) {
                    Text(stringResource(ReaderR.string.reader_cancel))
                }
            },
        )
    }
    resumedPage?.let { page ->
        val label = stringResource(ReaderR.string.reader_resumed_at_page, page)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            androidx.compose.material3.Surface(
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
) {
    var noteOpen by remember { mutableStateOf(false) }
    var tocOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var highlightBarOpen by remember { mutableStateOf(false) }
    val bookmarkOn = isBookmarked(bookmarks)
    val progress = state.progress
    val settings = state.settings
    val density = LocalDensity.current.density * RENDER_QUALITY_FACTOR
    val (background, content) = readerColors(
        theme = runCatching { ReaderTheme.valueOf(settings.readerTheme) }
            .getOrDefault(ReaderTheme.LIGHT),
        darkSystem = settings.readerTheme == ReaderTheme.DARK.name,
    )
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
                        Text(
                            text = if (progress.totalPages > 0) pageLabel else "—",
                            style = MaterialTheme.typography.labelSmall,
                            color = content,
                        )
                        Text(
                            text = "$percentLabel · $pagesLeftLabel · $timeLeftLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = content,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress.fraction },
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
                EngineReaderContainer(
                    readerHost = readerHost,
                    animatedPageTurns = animatedPageTurns,
                    modifier = Modifier.fillMaxSize(),
                )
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
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    CircularProgressIndicator()
                    return@Box
                }
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(leftPercent.toFloat().coerceAtLeast(0.01f))
                            .fillMaxHeight()
                            .clickable(onClick = onPreviousPage)
                            .semantics { contentDescription = previousZoneLabel },
                    )
                    Box(
                        Modifier
                            .weight(centreWeight.toFloat())
                            .fillMaxHeight()
                            .clickable(onClick = onToggleChrome),
                    )
                    Box(
                        modifier = Modifier
                            .weight(rightPercent.toFloat().coerceAtLeast(0.01f))
                            .fillMaxHeight()
                            .clickable(onClick = onNextPage)
                            .semantics { contentDescription = nextZoneLabel },
                    )
                }
            }
        }
    }

    if (goToOpen) {
        GoToPageDialog(
            totalPages = progress.totalPages,
            onGo = { page -> goToOpen = false; onGoToPage(page) },
            onDismiss = { goToOpen = false },
        )
    }

    if (noteOpen) {
        NoteDialog(
            onSave = { text -> noteOpen = false; onSaveNote(text) },
            onDismiss = { noteOpen = false },
        )
    }

    // F9.2: five highlight colours (yellow/blue/green/purple/red per spec).
    if (highlightBarOpen) {
        HighlightColourBar(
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
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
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
                onClick = { onSave(text.trim()) },
            ) { Text(stringResource(ReaderR.string.reader_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

@Composable
private fun GoToPageDialog(
    totalPages: Int,
    onGo: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val page = text.toIntOrNull()
    val valid = page != null && page in 1..totalPages
    AlertDialog(
        onDismissRequest = onDismiss,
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
            TextButton(enabled = valid, onClick = { onGo(page ?: 1) }) {
                Text(stringResource(ReaderR.string.reader_go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

@Composable
private fun PdfPageArea(
    progress: com.example.readflow.model.ProgressSnapshot,
    density: Float,
    renderPage: suspend (Int, Float) -> android.graphics.Bitmap?,
    onToggleChrome: () -> Unit,
) {
    val page = progress.currentPage - 1
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = page) {
        value = if (page in 0 until progress.totalPages) {
            renderPage(page, density)
        } else {
            null
        }
    }

    // F3: pinch + double-tap zoom, 1×..5× (min/max named constants, rule 13).
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(ZOOM_MIN, ZOOM_MAX)
        offsetX += panChange.x
        offsetY += panChange.y
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .transformable(transformState),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY,
                    )
                    .clickable(onClick = onToggleChrome),
            )
        } else {
            CircularProgressIndicator()
        }
    }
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
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ReaderR.string.reader_highlight)) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HIGHLIGHT_COLOURS.forEach { (colour, name) ->
                    Box(
                        modifier = Modifier
                            .padding(4.dp)
                            .size(48.dp)
                            .background(
                                color = androidx.compose.ui.graphics.Color(colour),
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
            TextButton(onClick = onDismiss) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

/** F7: TOC bottom sheet — flat list of the engine's TOC entries, tap to jump. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TocSheet(
    toc: List<com.example.readflow.document.TocItem>,
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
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
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = entry.title.ifBlank { stringResource(ReaderR.string.reader_toc_entry_blank) },
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Start,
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
    onJump: (com.example.readflow.model.ReadingLocation) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onClose) {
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
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * F4/N6: native container filled by the engine's reader host. Installs once per
 * host instance; taps/gestures inside belong to the engine (its input listeners
 * surface centre-taps and external links back to this screen).
 */
@Composable
private fun EngineReaderContainer(
    readerHost: com.example.readflow.document.ReaderFragmentHost,
    animatedPageTurns: Boolean,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    AndroidView(
        factory = { ctx ->
            android.widget.FrameLayout(ctx).apply {
                id = android.view.View.generateViewId()
            }
        },
        update = { container ->
            if (!readerHost.isInstalled) {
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
/** F3 zoom bounds: 1×..5× (spec: max ≥ 5×). */
private const val ZOOM_MIN = 1f
private const val ZOOM_MAX = 5f

private const val MAX_SEARCH_SNIPPET_LINES = 3
private const val NOTE_MAX_CHARS = 10_000
private const val MIN_NOTE_LINES = 4
private const val MAX_NOTE_LINES = 10
private const val RESUME_SNACK_MS = 2_000L

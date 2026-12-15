package com.example.readflow.feature.annotations

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.components.UndoSnackbar
import com.example.readflow.ui.components.showUndoSnackbar
import com.example.readflow.ui.components.AnnotationRow as SharedAnnotationRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.example.readflow.feature.annotations.R as AnnotationsR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnotationsScreen(
    onBack: () -> Unit,
    onJumpToAnnotation: (annotationId: String) -> Unit,
    viewModel: AnnotationsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(AnnotationsR.string.annotations_undo)
    val deletedMessage = stringResource(AnnotationsR.string.annotations_deleted)
    val batchDeletedMessage = stringResource(
        AnnotationsR.string.annotations_deleted_batch,
        state.pendingUndoIds.size,
    )
    val savedMessage = stringResource(AnnotationsR.string.annotations_export_done)
    val failedMessage = stringResource(AnnotationsR.string.annotations_export_failed)

    // Issue #5: export via the storage-access framework — the user picks the
    // destination, so the app needs no storage permissions (N-permissions).
    val pdfLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PDF_MIME),
    ) { uri -> uri?.let(viewModel::exportPdf) }
    val markdownLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(MARKDOWN_MIME),
    ) { uri -> uri?.let(viewModel::exportMarkdown) }
    val jsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(JSON_MIME),
    ) { uri -> uri?.let(viewModel::exportJson) }
    val htmlLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(HTML_MIME),
    ) { uri -> uri?.let(viewModel::exportHtml) }

    LaunchedEffect(state.exportReady) {
        if (state.exportReady != null) {
            snackbarHostState.showSnackbar(savedMessage)
            viewModel.consumeExportReady()
        }
    }
    LaunchedEffect(state.exportFailed) {
        if (state.exportFailed) {
            snackbarHostState.showSnackbar(failedMessage)
            viewModel.consumeExportFailure()
        }
    }

    // F9.6 (RP-156): keyed on undoRevision — a rapid second delete re-fires
    // the effect for the new batch instead of being swallowed (RP-160).
    LaunchedEffect(state.undoRevision) {
        if (state.pendingUndoIds.isNotEmpty()) {
            runUndoSnackbar(
                host = snackbarHostState,
                message = if (state.pendingUndoIds.size == 1) deletedMessage else batchDeletedMessage,
                actionLabel = undoLabel,
                onUndo = viewModel::undoDelete,
                onExpire = viewModel::clearUndo,
            )
        }
    }

    val displayedItems = (state.items as? ResultState.Success)?.data.orEmpty()

    // F9.6 (RP-156): both confirmations are dialogs; the triggering id is
    // rememberSaveable, so a rotation re-shows the open dialog instead of
    // silently losing it (and with it, the chance to cancel).
    var confirmDeleteAll by rememberSaveable { mutableStateOf(false) }
    var promptDeleteId by rememberSaveable { mutableStateOf("") }
    val promptAnnotation = displayedItems.firstOrNull { it.id == promptDeleteId }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text(stringResource(AnnotationsR.string.annotations_delete_all_title)) },
            text = {
                Text(
                    stringResource(
                        AnnotationsR.string.annotations_delete_all_body,
                        displayedItems.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteAll = false
                        viewModel.deleteAllInCurrentView()
                    },
                ) {
                    Text(stringResource(AnnotationsR.string.annotations_delete_all_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text(stringResource(AnnotationsR.string.annotations_delete_cancel))
                }
            },
        )
    }
    promptAnnotation?.let { annotation ->
        AlertDialog(
            onDismissRequest = { promptDeleteId = "" },
            title = { Text(stringResource(AnnotationsR.string.annotations_delete_attachments_title)) },
            text = { Text(stringResource(AnnotationsR.string.annotations_delete_attachments_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        promptDeleteId = ""
                        viewModel.delete(annotation)
                    },
                ) {
                    Text(stringResource(AnnotationsR.string.annotations_delete_all_confirm))
                }
            },
            dismissButton = {
                Row {
                    if (annotation.noteText != null) {
                        TextButton(
                            onClick = {
                                promptDeleteId = ""
                                viewModel.deleteKeepingNote(annotation)
                            },
                        ) {
                            Text(stringResource(AnnotationsR.string.annotations_delete_keep_note))
                        }
                    }
                    TextButton(onClick = { promptDeleteId = "" }) {
                        Text(stringResource(AnnotationsR.string.annotations_delete_cancel))
                    }
                }
            },
        )
    }

    Scaffold(
        // RP-173 (spec §7.1): the shared UndoSnackbar renders both the undo
        // window and the plain export messages (no action label ⇒ no button).
        snackbarHost = { SnackbarHost(snackbarHostState) { data -> UndoSnackbar(data) } },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(AnnotationsR.string.annotations_back),
                        )
                    }
                },
                title = { Text(stringResource(AnnotationsR.string.annotations_title)) },
                actions = {
                    // RP-174: visible loading state for the export write —
                    // the menu already disables while in flight.
                    if (state.exportInFlight) {
                        val exportingLabel =
                            stringResource(AnnotationsR.string.annotations_exporting)
                        CircularProgressIndicator(
                            modifier = Modifier
                                .testTag(EXPORT_PROGRESS_TAG)
                                .size(20.dp)
                                .semantics { contentDescription = exportingLabel },
                            strokeWidth = 2.dp,
                        )
                    }
                    ExportMenu(
                        enabled = !state.exportInFlight,
                        onPdf = { pdfLauncher.launch(PDF_SUGGESTED_NAME) },
                        onMarkdown = { markdownLauncher.launch(MARKDOWN_SUGGESTED_NAME) },
                        onJson = { jsonLauncher.launch(JSON_SUGGESTED_NAME) },
                        onHtml = { htmlLauncher.launch(HTML_SUGGESTED_NAME) },
                    )
                    // F9.6 (RP-156): "Delete all in tab" — always behind an
                    // explicit confirmation, disabled when nothing is shown.
                    IconButton(
                        onClick = { confirmDeleteAll = true },
                        enabled = displayedItems.isNotEmpty(),
                        modifier = Modifier.testTag(ANNOTATION_DELETE_ALL_TAG),
                    ) {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = stringResource(AnnotationsR.string.annotations_delete_all),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(stringResource(AnnotationsR.string.annotations_search_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
            )

            val filters = listOf<Pair<AnnotationType?, String>>(
                null to stringResource(AnnotationsR.string.annotations_filter_all),
                AnnotationType.HIGHLIGHT to stringResource(AnnotationsR.string.annotations_filter_highlight),
                AnnotationType.UNDERLINE to stringResource(AnnotationsR.string.annotations_filter_underline),
                AnnotationType.NOTE to stringResource(AnnotationsR.string.annotations_filter_note),
                AnnotationType.IMAGE to stringResource(AnnotationsR.string.annotations_filter_image),
                AnnotationType.CROP to stringResource(AnnotationsR.string.annotations_filter_crop),
                AnnotationType.BOOKMARK to stringResource(AnnotationsR.string.annotations_filter_bookmark),
                AnnotationType.OBJECT to stringResource(AnnotationsR.string.annotations_filter_object),
            )
            LazyRow(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filters, key = { it.first?.name ?: "ALL" }) { (type, label) ->
                    val count = type?.let { state.counts[it] } ?: state.counts.values.sum()
                    FilterChip(
                        selected = state.filter == type,
                        onClick = { viewModel.setFilter(type) },
                        label = {
                            Text(if (count > 0) "$label ($count)" else label)
                        },
                    )
                }
            }

            // F9.1: filter by colour …
            val colourOptions = listOf<Pair<Int?, String>>(
                null to stringResource(AnnotationsR.string.annotations_colour_any),
                COLOUR_YELLOW to stringResource(AnnotationsR.string.annotations_colour_yellow),
                COLOUR_BLUE to stringResource(AnnotationsR.string.annotations_colour_blue),
                COLOUR_GREEN to stringResource(AnnotationsR.string.annotations_colour_green),
                COLOUR_PURPLE to stringResource(AnnotationsR.string.annotations_colour_purple),
                COLOUR_RED to stringResource(AnnotationsR.string.annotations_colour_red),
            )
            LazyRow(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(colourOptions, key = { it.first?.toString() ?: "ANY_COLOUR" }) { (colour, label) ->
                    FilterChip(
                        selected = state.colourFilter == colour,
                        onClick = { viewModel.setColourFilter(colour) },
                        label = { Text(label) },
                        leadingIcon = if (colour == null) null else {{
                            Box(
                                modifier = Modifier
                                    .size(COLOUR_DOT_DP.dp)
                                    .background(Color(colour), CircleShape),
                            )
                        }},
                    )
                }
            }

            // … date … and sort (reading order is the spec default).
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FacetDropdownChip(
                    currentLabel = stringResource(
                        when (state.dateFilter) {
                            AnnotationDateFilter.ANY -> AnnotationsR.string.annotations_date_any
                            AnnotationDateFilter.LAST_7_DAYS -> AnnotationsR.string.annotations_date_last_7
                            AnnotationDateFilter.LAST_30_DAYS -> AnnotationsR.string.annotations_date_last_30
                        },
                    ),
                    isSelected = state.dateFilter != AnnotationDateFilter.ANY,
                    options = buildList {
                        add(
                            stringResource(AnnotationsR.string.annotations_date_any) to {
                                viewModel.setDateFilter(AnnotationDateFilter.ANY)
                            },
                        )
                        add(
                            stringResource(AnnotationsR.string.annotations_date_last_7) to {
                                viewModel.setDateFilter(AnnotationDateFilter.LAST_7_DAYS)
                            },
                        )
                        add(
                            stringResource(AnnotationsR.string.annotations_date_last_30) to {
                                viewModel.setDateFilter(AnnotationDateFilter.LAST_30_DAYS)
                            },
                        )
                    },
                )
                FacetDropdownChip(
                    currentLabel = stringResource(
                        when (state.sort) {
                            AnnotationSort.READING_ORDER -> AnnotationsR.string.annotations_sort_reading_order
                            AnnotationSort.DATE -> AnnotationsR.string.annotations_sort_date
                        },
                    ),
                    isSelected = state.sort == AnnotationSort.DATE,
                    options = buildList {
                        add(
                            stringResource(AnnotationsR.string.annotations_sort_reading_order) to {
                                viewModel.setSort(AnnotationSort.READING_ORDER)
                            },
                        )
                        add(
                            stringResource(AnnotationsR.string.annotations_sort_date) to {
                                viewModel.setSort(AnnotationSort.DATE)
                            },
                        )
                    },
                )
            }

            AnnotationsResultBody(
                items = state.items,
                objectReadOnlyReasons = state.objectReadOnlyReasons,
                onJumpToAnnotation = onJumpToAnnotation,
                onRowDelete = { annotation ->
                    // F9.6 (RP-156): a row carrying a note/image confirms
                    // first; plain rows delete directly into the undo
                    // snackbar like before.
                    if (annotation.noteText != null || annotation.mediaPath != null) {
                        promptDeleteId = annotation.id
                    } else {
                        viewModel.delete(annotation)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * RP-188 (spec 4.1): the list body for every result state. Loading keeps the
 * search and filter controls visible above it (only the list area spins);
 * failures use the error presentation below - never the empty-state copy.
 * Internal so the test can render each state directly without a live VM.
 */
@Composable
internal fun AnnotationsResultBody(
    items: ResultState<List<Annotation>>,
    modifier: Modifier = Modifier,
    objectReadOnlyReasons: Map<String, ObjectPayloadReadOnlyReason> = emptyMap(),
    onJumpToAnnotation: (String) -> Unit,
    onRowDelete: (Annotation) -> Unit,
) {
    when (items) {
        is ResultState.Loading -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }

        is ResultState.Success -> LazyColumn(
            modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items.data, key = { it.id }) { annotation ->
                AnnotationRow(
                    annotation = annotation,
                    objectReadOnlyReason = objectReadOnlyReasons[annotation.id],
                    // RP-150 (F9.1): tapping the row jumps the reader
                    // to this mark; the delete chip below keeps its own
                    // click target.
                    onJump = { onJumpToAnnotation(annotation.id) },
                    onDelete = { onRowDelete(annotation) },
                )
            }
        }

        is ResultState.Empty -> {
            val noneYet = items.reason == EmptyReason.NO_ANNOTATIONS
            EmptyState(
                title = stringResource(
                    if (noneYet) AnnotationsR.string.annotations_empty_title
                    else AnnotationsR.string.annotations_no_results_title,
                ),
                description = stringResource(
                    if (noneYet) AnnotationsR.string.annotations_empty_body
                    else AnnotationsR.string.annotations_no_results_body,
                ),
                icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                modifier = modifier,
            )
        }

        // RP-188: a failure never borrows the empty-state strings - the
        // title says the load failed and the body carries the real reason.
        is ResultState.Error,
        is ResultState.PermissionDenied,
        is ResultState.Unsupported,
        -> AnnotationsProblemState(
            description = when (items) {
                is ResultState.Error -> items.error.userMessage
                    ?: stringResource(AnnotationsR.string.annotations_error_body)
                is ResultState.Unsupported -> items.reason.ifBlank {
                    stringResource(AnnotationsR.string.annotations_error_body)
                }
                else -> stringResource(AnnotationsR.string.annotations_error_body)
            },
            modifier = modifier,
        )
    }
}

/**
 * RP-188: the shared failure presentation - error title, honest body and an
 * error icon, so a broken load never reads as "you have no annotations".
 */
@Composable
private fun AnnotationsProblemState(
    description: String,
    modifier: Modifier = Modifier,
) {
    EmptyState(
        title = stringResource(AnnotationsR.string.annotations_error_title),
        description = description,
        icon = Icons.Outlined.ErrorOutline,
        modifier = modifier,
    )
}

@Composable
private fun ExportMenu(
    enabled: Boolean,
    onPdf: () -> Unit,
    onMarkdown: () -> Unit,
    onJson: () -> Unit,
    onHtml: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = stringResource(AnnotationsR.string.annotations_export),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(AnnotationsR.string.annotations_export_pdf)) },
                onClick = {
                    expanded = false
                    onPdf()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(AnnotationsR.string.annotations_export_markdown)) },
                onClick = {
                    expanded = false
                    onMarkdown()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(AnnotationsR.string.annotations_export_json)) },
                onClick = {
                    expanded = false
                    onJson()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(AnnotationsR.string.annotations_export_html)) },
                onClick = {
                    expanded = false
                    onHtml()
                },
            )
        }
    }
}

/** Issue #9: max preview height for drawing/screenshot cards. */
private const val CAPTURE_PREVIEW_MAX_DP = 240

/** Vertical space above the Phase 15 object read-only notice. */
private const val OBJECT_READ_ONLY_NOTICE_TOP_PADDING_DP = 4

/** F9.1: diameter of the colour dot in filter chips and row badges. */
private const val COLOUR_DOT_DP = 12

/**
 * F9.2 highlight colours (spec: yellow, blue, green, purple, red) — the same
 * five the reader's selection toolbar writes into `Annotation.color`, so the
 * colour facet matches what the reader can actually produce.
 */
private val COLOUR_YELLOW = 0xFFFFEB3B.toInt()
private val COLOUR_BLUE = 0xFF64B5F6.toInt()
private val COLOUR_GREEN = 0xFF81C784.toInt()
private val COLOUR_PURPLE = 0xFFBA68C8.toInt()
private val COLOUR_RED = 0xFFE57373.toInt()

/** TalkBack name for a stored colour, or null for colours outside the palette. */
private fun colourNameResource(colour: Int): Int? = when (colour) {
    COLOUR_YELLOW -> AnnotationsR.string.annotations_colour_yellow
    COLOUR_BLUE -> AnnotationsR.string.annotations_colour_blue
    COLOUR_GREEN -> AnnotationsR.string.annotations_colour_green
    COLOUR_PURPLE -> AnnotationsR.string.annotations_colour_purple
    COLOUR_RED -> AnnotationsR.string.annotations_colour_red
    else -> null
}

/** F9.1 row date — locale-aware, no hardcoded pattern (edgecase §124). */
private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun formatAnnotationDate(epochMillis: Long): String =
    DATE_FORMATTER.format(
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate(),
    )

/**
 * F9.1: a chip showing the active facet value that opens its options.
 * [isSelected] drives Material's checkmark so the chip reads as "menu" when
 * the facet is idle and "active" once it narrows the list.
 */
@Composable
private fun FacetDropdownChip(
    currentLabel: String,
    isSelected: Boolean,
    options: List<Pair<String, () -> Unit>>,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = isSelected,
            onClick = { expanded = true },
            label = { Text(currentLabel) },
            trailingIcon = {
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (label, pick) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        pick()
                    },
                )
            }
        }
    }
}

/** Named SAF constants (rule 13) — MIME types and suggested export filenames. */
private const val PDF_MIME = "application/pdf"
private const val MARKDOWN_MIME = "text/markdown"
private const val JSON_MIME = "application/json"
private const val HTML_MIME = "text/html"
private const val PDF_SUGGESTED_NAME = "ReadFlow-annotations.pdf"
private const val MARKDOWN_SUGGESTED_NAME = "ReadFlow-annotations.md"
private const val JSON_SUGGESTED_NAME = "ReadFlow-annotations.json"
private const val HTML_SUGGESTED_NAME = "ReadFlow-annotations.html"

/**
 * RP-173 (spec §7.1): the row layout lives in core:ui's shared AnnotationRow —
 * the hand-rolled duplicate is gone. This maps the domain entity onto its
 * primitives: type icon, colour name, the capture preview (Coil stays in the
 * feature layer) and the delete chip with its test tag.
 */
@Composable
private fun AnnotationRow(
    annotation: Annotation,
    objectReadOnlyReason: ObjectPayloadReadOnlyReason?,
    onJump: () -> Unit,
    onDelete: () -> Unit,
) {
    val colour = annotation.color
    val colourName = if (colour != null) {
        colourNameResource(colour)?.let { stringResource(it) }
    } else {
        null
    }
    val typeLabel = stringResource(annotation.type.toLabelRes())
    val mediaPath = annotation.mediaPath
    val mediaContentMode = annotation.objectMediaContentMode(objectReadOnlyReason)
    val hasCapture = mediaContentMode == AnnotationMediaContentMode.CAPTURE ||
        mediaContentMode == AnnotationMediaContentMode.CAPTURE_AND_READ_ONLY
    // RP-188: the row's merged semantics swallow child labels - name the
    // attachment in the shared row's TalkBack string too.
    val attachmentDescription = if (hasCapture) {
        stringResource(AnnotationsR.string.annotations_attachment_preview_cd)
    } else {
        null
    }
    val capturePath = mediaPath.takeIf { hasCapture }
    val capturePreview: (@Composable () -> Unit)? = if (capturePath != null) {
        {
            AsyncImage(
                model = java.io.File(capturePath),
                // RP-188: an attached capture must not be silent for TalkBack.
                contentDescription = stringResource(
                    AnnotationsR.string.annotations_attachment_preview_cd,
                ),
                modifier = Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth()
                    .heightIn(max = CAPTURE_PREVIEW_MAX_DP.dp),
            )
        }
    } else {
        null
    }
    val readOnlyContent = objectReadOnlyReason?.let { reason ->
        stringResource(AnnotationsR.string.annotations_object_read_only_state) to
            stringResource(reason.messageResource())
    }
    val rowMediaContent: (@Composable () -> Unit)? = when (mediaContentMode) {
        AnnotationMediaContentMode.NONE -> null
        AnnotationMediaContentMode.CAPTURE -> capturePreview
        AnnotationMediaContentMode.READ_ONLY -> {
            val (stateLabel, message) = readOnlyContent!!
            val notice: @Composable () -> Unit = {
                ObjectReadOnlyNotice(stateLabel = stateLabel, message = message)
            }
            notice
        }
        AnnotationMediaContentMode.CAPTURE_AND_READ_ONLY -> {
            val (stateLabel, message) = readOnlyContent!!
            val preview: @Composable () -> Unit = requireNotNull(capturePreview)
            val combined: @Composable () -> Unit = {
                Column {
                    preview()
                    ObjectReadOnlyNotice(stateLabel = stateLabel, message = message)
                }
            }
            combined
        }
    }
    // Include the warning in the shared row's merged TalkBack description as
    // well as its visible text, so the row announces why it is read-only.
    val mediaDescription = listOfNotNull(
        attachmentDescription,
        readOnlyContent?.first,
        readOnlyContent?.second,
    ).joinToString(", ").ifBlank { null }
    SharedAnnotationRow(
        displayNumber = annotation.displayNumber,
        numberText = stringResource(AnnotationsR.string.annotations_numbered, annotation.displayNumber),
        typeIcon = annotation.type.rowIcon(),
        typeLabel = typeLabel,
        quote = annotation.quote,
        notePreview = annotation.noteText,
        onClick = onJump,
        metaLabel = listOfNotNull(
            annotation.label,
            formatAnnotationDate(annotation.createdAt),
        ).joinToString(" · "),
        dotColor = colour?.let { Color(it) },
        dotColorName = colourName,
        typeText = typeLabel,
        mediaContent = rowMediaContent,
        mediaDescription = mediaDescription,
        trailing = {
            AssistChip(
                onClick = onDelete,
                modifier = Modifier.testTag("${ANNOTATION_DELETE_TAG_PREFIX}${annotation.id}"),
                label = { Text(stringResource(AnnotationsR.string.annotations_delete)) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                    )
                },
            )
        },
    )
}

/**
 * Phase 15: an OBJECT row whose payload cannot be interpreted by this build
 * stays visible, but is clearly marked read-only with a specific reason.
 */
@Composable
private fun ObjectReadOnlyNotice(
    stateLabel: String,
    message: String,
) {
    Column(modifier = Modifier.padding(top = OBJECT_READ_ONLY_NOTICE_TOP_PADDING_DP.dp)) {
        Text(
            text = stateLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.error,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // The shared row merges descendants, so this state is also exposed
            // by the row node that screen readers announce.
            modifier = Modifier.semantics { stateDescription = stateLabel },
        )
    }
}

/** Human-readable explanation for each codec outcome. */
private fun ObjectPayloadReadOnlyReason.messageResource(): Int = when (this) {
    ObjectPayloadReadOnlyReason.MISSING ->
        AnnotationsR.string.annotations_object_read_only_missing
    ObjectPayloadReadOnlyReason.MALFORMED ->
        AnnotationsR.string.annotations_object_read_only_malformed
    ObjectPayloadReadOnlyReason.UNSUPPORTED_VERSION ->
        AnnotationsR.string.annotations_object_read_only_unsupported
    ObjectPayloadReadOnlyReason.TOO_LARGE ->
        AnnotationsR.string.annotations_object_read_only_too_large
}

/** Spec §7.1 icon per annotation type (N7: icon + text accompany the colour). */
private fun AnnotationType.rowIcon(): ImageVector = when (this) {
    AnnotationType.HIGHLIGHT -> Icons.Default.FormatColorFill
    AnnotationType.UNDERLINE -> Icons.Default.FormatUnderlined
    AnnotationType.STRIKE -> Icons.Default.FormatStrikethrough
    AnnotationType.NOTE -> Icons.Default.EditNote
    AnnotationType.IMAGE -> Icons.Default.Image
    AnnotationType.CROP -> Icons.Default.Crop
    AnnotationType.BOOKMARK -> Icons.Default.Bookmark
    AnnotationType.OBJECT -> Icons.Default.Draw
}

/** RP-176: type labels come from resources, never from `enum .name`. */
private fun AnnotationType.toLabelRes(): Int = when (this) {
    AnnotationType.HIGHLIGHT -> AnnotationsR.string.annotations_type_highlight
    AnnotationType.UNDERLINE -> AnnotationsR.string.annotations_type_underline
    AnnotationType.STRIKE -> AnnotationsR.string.annotations_type_strike
    AnnotationType.NOTE -> AnnotationsR.string.annotations_type_note
    AnnotationType.IMAGE -> AnnotationsR.string.annotations_type_image
    AnnotationType.CROP -> AnnotationsR.string.annotations_type_crop
    AnnotationType.BOOKMARK -> AnnotationsR.string.annotations_type_bookmark
    AnnotationType.OBJECT -> AnnotationsR.string.annotations_type_object
}

/**
 * RP-147 (spec §7.1 UndoSnackbar, F9.6): the delete-undo window is the spec's
 * 10 seconds — `Motion.UNDO_SNACKBAR_MS` — so the snackbar must be requested
 * with `SnackbarDuration.Long` through `showUndoSnackbar`. The screen used to
 * call `showSnackbar` with no duration, which takes Material 3's `Indefinite`
 * (no window at all) instead of the spec's. Reports back through [onUndo]
 * when the action is tapped and [onExpire] when it times out.
 */
internal suspend fun runUndoSnackbar(
    host: SnackbarHostState,
    message: String,
    actionLabel: String,
    onUndo: () -> Unit,
    onExpire: () -> Unit,
) {
    val result = host.showUndoSnackbar(message = message, actionLabel = actionLabel)
    if (result == SnackbarResult.ActionPerformed) onUndo() else onExpire()
}

/** RP-156 (spec F9.6) test hooks: per-row delete chip + the sweep action. */
internal const val ANNOTATION_DELETE_TAG_PREFIX = "annotation_delete_"
internal const val ANNOTATION_DELETE_ALL_TAG = "annotation_delete_all"

/** RP-174: visible export-in-flight indicator in the top bar. */
internal const val EXPORT_PROGRESS_TAG = "annotations_export_progress"

// ---- RP-177 previews (Rule 8) --------------------------------------------

@Preview(showBackground = true)
@Composable
private fun FacetDropdownChipPreview() {
    MaterialTheme {
        FacetDropdownChip(
            currentLabel = "Highlights (2)",
            isSelected = true,
            options = listOf("All" to {}, "Highlights" to {}),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ExportMenuPreview() {
    MaterialTheme {
        ExportMenu(
            enabled = true,
            onPdf = {},
            onMarkdown = {},
            onJson = {},
            onHtml = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ObjectReadOnlyNoticePreview() {
    MaterialTheme {
        Column(Modifier.padding(16.dp)) {
            ObjectReadOnlyNotice(
                stateLabel = stringResource(
                    AnnotationsR.string.annotations_object_read_only_state,
                ),
                message = stringResource(
                    AnnotationsR.string.annotations_object_read_only_malformed,
                ),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AnnotationRowPreview() {
    MaterialTheme {
        Column(Modifier.padding(16.dp)) {
            AnnotationRow(
                annotation = Annotation(
                    id = "preview-1",
                    bookId = "b1",
                    type = AnnotationType.HIGHLIGHT,
                    anchorJson = "{}",
                    sortKey = 1.0,
                    quote = "You do not rise to the level of your goals.",
                    noteText = "Great chapter opener",
                    color = 0xFFFFEB3B.toInt(),
                    mediaPath = null,
                    label = "Chapter 1",
                    createdAt = 1_700_000_000_000L,
                    updatedAt = 1_700_000_000_000L,
                    displayNumber = 1,
                ),
                objectReadOnlyReason = null,
                onJump = {},
                onDelete = {},
            )
        }
    }
}

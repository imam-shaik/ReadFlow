package com.example.readflow.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.IndexState
import com.example.readflow.model.LibraryFilter
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ResultState
import androidx.compose.ui.tooling.preview.Preview
import com.example.readflow.ui.components.BookCard
import com.example.readflow.ui.components.ConfirmDialog
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.components.FormatChip
import com.example.readflow.ui.components.ProgressBarWithLabel
import com.example.readflow.ui.components.ShimmerBox
import com.example.readflow.ui.components.UndoSnackbar
import kotlinx.coroutines.delay
import com.example.readflow.feature.library.R as LibraryR

/** RP-172: which collection-management dialog the top bar raised. */
private sealed interface CollectionDialogRequest {
    data object Create : CollectionDialogRequest
    data class Rename(val collectionId: String, val currentName: String) : CollectionDialogRequest
    data class Delete(val collectionId: String) : CollectionDialogRequest
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenBook: (String) -> Unit,
    onOpenBookDetail: (String) -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) viewModel.importBooks(uris) }

    // F1.2 import summary sheet: "3 added, 1 duplicate, 1 failed: why".
    state.importSummary?.let { summary ->
        ModalBottomSheet(onDismissRequest = viewModel::consumeImportSummary) {
            ImportSummaryContent(
                summary = summary,
                onDismiss = viewModel::consumeImportSummary,
            )
        }
    }

    var deleteDialogForSelection by remember { mutableStateOf(false) }
    if (deleteDialogForSelection) {
        RemoveBookDialog(
            title = stringResource(LibraryR.string.library_delete_confirm_title, state.selectedIds.size),
            onRemoveWithNotes = {
                deleteDialogForSelection = false
                viewModel.deleteSelection(deleteNotes = true)
            },
            onRemoveKeepNotes = {
                deleteDialogForSelection = false
                viewModel.deleteSelection(deleteNotes = false)
            },
            onDismiss = { deleteDialogForSelection = false },
        )
    }

    // Issue (audit): the row overflow-menu Delete used to open the book instead of
    // removing it. The menu now raises the same notes-choice dialog as bulk removal.
    var deleteDialogFor by remember { mutableStateOf<Book?>(null) }
    deleteDialogFor?.let { book ->
        RemoveBookDialog(
            title = stringResource(LibraryR.string.library_delete_one_confirm_title, book.title),
            onRemoveWithNotes = {
                deleteDialogFor = null
                viewModel.deleteBook(book, deleteNotes = true)
            },
            onRemoveKeepNotes = {
                deleteDialogFor = null
                viewModel.deleteBook(book, deleteNotes = false)
            },
            onDismiss = { deleteDialogFor = null },
        )
    }

    // RP-172 (F1.4): collection create/rename/delete — the ViewModel CRUD
    // APIs existed but nothing on screen could reach them.
    var collectionDialog by remember { mutableStateOf<CollectionDialogRequest?>(null) }
    when (val request = collectionDialog) {
        CollectionDialogRequest.Create -> CollectionNameDialog(
            title = stringResource(LibraryR.string.book_detail_new_collection_title),
            confirmLabel = stringResource(LibraryR.string.book_detail_new_collection_create),
            onConfirm = { name ->
                collectionDialog = null
                viewModel.createCollection(name)
            },
            onDismiss = { collectionDialog = null },
        )

        is CollectionDialogRequest.Rename -> CollectionNameDialog(
            title = stringResource(LibraryR.string.library_collection_rename_title),
            confirmLabel = stringResource(LibraryR.string.library_collection_rename_save),
            initialName = request.currentName,
            onConfirm = { name ->
                collectionDialog = null
                viewModel.renameCollection(request.collectionId, name)
            },
            onDismiss = { collectionDialog = null },
        )

        is CollectionDialogRequest.Delete -> ConfirmDialog(
            title = stringResource(LibraryR.string.library_collection_delete_title),
            body = stringResource(LibraryR.string.library_collection_delete_body),
            confirmLabel = stringResource(LibraryR.string.library_collection_delete),
            onConfirm = {
                collectionDialog = null
                viewModel.deleteCollection(request.collectionId)
            },
            onDismiss = { collectionDialog = null },
            dismissLabel = stringResource(LibraryR.string.library_remove_cancel),
        )

        null -> Unit
    }

    // F1.6 (Wave C): undoable removal — one snackbar with an Undo action; letting
    // it expire finalises the removal (purge runs after the 24 h window).
    // RP-160: the window is keyed on `undoRevision` — a second delete inside an
    // open window restarts it, and consumeUndo only finalises the revision this
    // snackbar showed, so a rapid delete is never swallowed or cleared early.
    val removedLabel = stringResource(LibraryR.string.library_removed_snackbar)
    val undoLabel = stringResource(LibraryR.string.library_undo)
    LaunchedEffect(state.undoRevision) {
        if (state.undoPending) {
            val shownRevision = state.undoRevision
            val result = snackbarHostState.showSnackbar(
                message = removedLabel,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Long,
            )
            when (result) {
                SnackbarResult.ActionPerformed -> viewModel.undoRemoval()
                SnackbarResult.Dismissed -> viewModel.consumeUndo(shownRevision)
            }
        }
    }

    // RP-155 (F1.4): the SelectionBar needs the selection's favourite state
    // (all-favourite ⇒ the star must UNfavourite) and the collection list for
    // its add-to-collection menu — both derived from state already on screen.
    val selectedBooks = when (val booksState = state.books) {
        is ResultState.Success -> booksState.data.filter { it.id in state.selectedIds }
        else -> emptyList()
    }
    val selectionAllFavorite = selectedBooks.isNotEmpty() && selectedBooks.all { it.favorite }

    Scaffold(
        // RP-173 (spec §7.1): the shared UndoSnackbar renders the undo window.
        snackbarHost = { SnackbarHost(snackbarHostState) { data -> UndoSnackbar(data) } },
        topBar = {
            if (state.selectedIds.isNotEmpty()) {
                SelectionBar(
                    count = state.selectedIds.size,
                    allFavorite = selectionAllFavorite,
                    collections = state.collections,
                    onToggleFavorite = { viewModel.setFavoritesForSelection(favorite = !selectionAllFavorite) },
                    onAddToCollection = viewModel::addSelectionToCollection,
                    onDelete = { deleteDialogForSelection = true },
                    onCancel = viewModel::clearSelection,
                )
            } else {
                LibraryTopBar(
                    gridView = state.gridView,
                    onToggleGrid = { viewModel.setGridView(!state.gridView) },
                    onSort = viewModel::setSort,
                    sort = state.sort,
                    statusFilter = state.statusFilter,
                    onStatusFilter = viewModel::setStatusFilter,
                    formats = BookFormat.entries.toSet(),
                    activeFormats = state.formats,
                    onToggleFormat = viewModel::toggleFormatFilter,
                    onImport = { importLauncher.launch(BookImporter.IMPORT_MIME_TYPES) },
                    collections = state.collections,
                    activeCollectionId = state.collectionFilterId,
                    onCollectionFilter = viewModel::setCollectionFilter,
                    onManageCollection = { collectionDialog = it },
                )
            }
        },
        floatingActionButton = {
            if (state.books is ResultState.Success || state.books is ResultState.Empty) {
                FloatingActionButton(
                    onClick = { importLauncher.launch(BookImporter.IMPORT_MIME_TYPES) },
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(LibraryR.string.library_import))
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // RP-146: search and filters stay mounted for every state. They
            // used to live inside `if (books is Success)`, so a query or
            // filter that emptied the list also removed the only controls
            // that could undo it (the zero-results trap).
            // RP-168: the field reacts per keystroke; only the query hits the
            // repository after SEARCH_DEBOUNCE_MS of quiet. The key on
            // rememberSaveable re-seeds the field whenever an external clear
            // (clear icon, clearSearchAndFilters) resets state.query.
            var searchInput by rememberSaveable(state.query) { mutableStateOf(state.query) }
            LaunchedEffect(searchInput) {
                if (searchInput != state.query) {
                    delay(SEARCH_DEBOUNCE_MS)
                    viewModel.setQuery(searchInput)
                }
            }
            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(stringResource(LibraryR.string.library_search_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchInput.isNotEmpty()) {
                        // Clear both layers at once: the pending debounce must
                        // not re-apply the old text after the reset.
                        IconButton(
                            onClick = {
                                searchInput = ""
                                viewModel.setQuery("")
                            },
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }
                },
                singleLine = true,
            )
            FilterRow(
                statusFilter = state.statusFilter,
                onStatusFilter = viewModel::setStatusFilter,
                activeFormats = state.formats,
                onToggleFormat = viewModel::toggleFormatFilter,
            )
            // RP-171: import-in-flight feedback — `state.importInFlight` was
            // written by the ViewModel but never read here, and the
            // "Importing." resource sat unused since the baseline snapshot.
            // RP-174: determinate bar once the worker publishes position/total.
            if (state.importInFlight) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(LibraryR.string.library_importing),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    val importTotal = state.importTotal
                    val importPosition = state.importPosition
                    if (importTotal != null && importTotal > 0 && importPosition != null) {
                        LinearProgressIndicator(
                            progress = {
                                (importPosition.toFloat() / importTotal).coerceIn(0f, 1f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(IMPORT_PROGRESS_TAG),
                        )
                    } else {
                        LinearProgressIndicator(
                            Modifier
                                .fillMaxWidth()
                                .testTag(IMPORT_PROGRESS_TAG),
                        )
                    }
                }
            }

            when (val books = state.books) {
                is ResultState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                is ResultState.Success -> {
                    Column(Modifier.fillMaxSize()) {
                        if (state.continueReading.isNotEmpty()) {
                            ContinueReadingSection(
                                books = state.continueReading,
                                cardMeta = state.cardMeta,
                                onOpenBook = onOpenBook,
                            )
                        }
                        Box(Modifier.weight(1f)) {
                            if (state.gridView) {
                                BookGrid(
                                    books = books.data,
                                    selectedIds = state.selectedIds,
                                    selectionMode = state.selectedIds.isNotEmpty(),
                                    cardMeta = state.cardMeta,
                                    onOpenBook = onOpenBook,
                                    onToggleSelect = viewModel::toggleSelected,
                                )
                            } else {
                                BookList(
                                    books = books.data,
                                    selectedIds = state.selectedIds,
                                    selectionMode = state.selectedIds.isNotEmpty(),
                                    cardMeta = state.cardMeta,
                                    onOpenBook = onOpenBook,
                                    onToggleSelect = viewModel::toggleSelected,
                                    onToggleFavorite = viewModel::toggleFavorite,
                                    onDeleteRequest = { book -> deleteDialogFor = book },
                                    onOpenDetail = onOpenBookDetail,
                                    onSetStatus = viewModel::setBookStatus,
                                )
                            }
                        }
                    }
                }

                is ResultState.Empty -> {
                    val noBooks = books.reason == EmptyReason.NO_BOOKS
                    EmptyState(
                        title = stringResource(
                            if (noBooks) LibraryR.string.library_empty_title
                            else LibraryR.string.library_no_results_title,
                        ),
                        description = stringResource(
                            if (noBooks) LibraryR.string.library_empty_body
                            else LibraryR.string.library_no_results_body,
                        ),
                        icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                        modifier = Modifier.fillMaxSize(),
                        action = {
                            if (noBooks) {
                                TextButton(
                                    onClick = { importLauncher.launch(BookImporter.IMPORT_MIME_TYPES) },
                                ) {
                                    Text(stringResource(LibraryR.string.library_import))
                                }
                            } else {
                                // RP-146: NO_RESULTS must offer the way out.
                                TextButton(onClick = viewModel::clearSearchAndFilters) {
                                    Text(stringResource(LibraryR.string.library_clear_filters))
                                }
                            }
                        },
                    )
                }

                // RP-158: a failed query gets its own branch — title, body and
                // (when retryable) a Retry that re-subscribes the query.
                is ResultState.Error -> EmptyState(
                    title = stringResource(LibraryR.string.library_error_title),
                    description = stringResource(LibraryR.string.library_load_failed_body),
                    icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                    modifier = Modifier.fillMaxSize(),
                    action = {
                        if (books.retryable) {
                            TextButton(onClick = viewModel::retryLoad) {
                                Text(stringResource(LibraryR.string.library_retry))
                            }
                        }
                    },
                )

                else -> EmptyState(
                    title = stringResource(LibraryR.string.library_error_title),
                    description = stringResource(LibraryR.string.library_import_failed),
                    icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryTopBar(
    gridView: Boolean,
    onToggleGrid: () -> Unit,
    onSort: (LibraryFilter.Sort) -> Unit,
    sort: LibraryFilter.Sort,
    statusFilter: LibraryFilter.StatusFilter,
    onStatusFilter: (LibraryFilter.StatusFilter) -> Unit,
    formats: Set<BookFormat>,
    activeFormats: Set<BookFormat>,
    onToggleFormat: (BookFormat) -> Unit,
    onImport: () -> Unit,
    collections: List<com.example.readflow.model.BookCollection>,
    activeCollectionId: String?,
    onCollectionFilter: (String?) -> Unit,
    onManageCollection: (CollectionDialogRequest) -> Unit,
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    var filterMenuOpen by remember { mutableStateOf(false) }
    var collectionsMenuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text(stringResource(LibraryR.string.library_title)) },
        actions = {
            IconButton(onClick = onToggleGrid) {
                Icon(
                    if (gridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                    contentDescription = stringResource(LibraryR.string.library_view_toggle),
                )
            }
            Box {
                IconButton(onClick = { sortMenuOpen = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(LibraryR.string.library_sort))
                }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    LibraryFilter.Sort.entries.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when (option) {
                                        LibraryFilter.Sort.RECENT -> stringResource(LibraryR.string.library_sort_recent)
                                        LibraryFilter.Sort.TITLE -> stringResource(LibraryR.string.library_sort_title)
                                        LibraryFilter.Sort.AUTHOR -> stringResource(LibraryR.string.library_sort_author)
                                        LibraryFilter.Sort.PROGRESS -> stringResource(LibraryR.string.library_sort_progress)
                                        LibraryFilter.Sort.ADDED -> stringResource(LibraryR.string.library_sort_added)
                                    },
                                )
                            },
                            trailingIcon = {
                                if (option == sort) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                }
                            },
                            onClick = {
                                sortMenuOpen = false
                                onSort(option)
                            },
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { filterMenuOpen = true }) {
                    Icon(Icons.Default.FilterList, contentDescription = stringResource(LibraryR.string.library_filter))
                }
                DropdownMenu(expanded = filterMenuOpen, onDismissRequest = { filterMenuOpen = false }) {
                    LibraryFilter.StatusFilter.entries.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when (option) {
                                        LibraryFilter.StatusFilter.ALL -> stringResource(LibraryR.string.library_filter_all)
                                        LibraryFilter.StatusFilter.READING -> stringResource(LibraryR.string.library_filter_reading)
                                        LibraryFilter.StatusFilter.NOT_STARTED -> stringResource(LibraryR.string.library_filter_not_started)
                                        LibraryFilter.StatusFilter.FINISHED -> stringResource(LibraryR.string.library_filter_finished)
                                        LibraryFilter.StatusFilter.FAVORITES -> stringResource(LibraryR.string.library_filter_favorites)
                                    },
                                )
                            },
                            trailingIcon = {
                                if (option == statusFilter) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                }
                            },
                            onClick = {
                                filterMenuOpen = false
                                onStatusFilter(option)
                            },
                        )
                    }
                    formats.forEach { format ->
                        DropdownMenuItem(
                            text = { Text(format.label) },
                            trailingIcon = {
                                if (format in activeFormats) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                }
                            },
                            onClick = {
                                filterMenuOpen = false
                                onToggleFormat(format)
                            },
                        )
                    }
                }
            }
            // C.3: collections filter — pick one collection or the whole library.
            // RP-172: the menu is ALWAYS reachable — on a library with zero
            // collections it is the only entry point to "New collection".
            val activeCollection = collections.firstOrNull { it.id == activeCollectionId }
            Box {
                IconButton(onClick = { collectionsMenuOpen = true }) {
                    Icon(
                        Icons.Default.Bookmarks,
                        contentDescription = stringResource(LibraryR.string.library_collections),
                    )
                }
                DropdownMenu(expanded = collectionsMenuOpen, onDismissRequest = { collectionsMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(LibraryR.string.library_collections_all)) },
                        trailingIcon = {
                            if (activeCollectionId == null) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null)
                            }
                        },
                        onClick = {
                            collectionsMenuOpen = false
                            onCollectionFilter(null)
                        },
                    )
                    collections.forEach { collection ->
                        DropdownMenuItem(
                            text = { Text(collection.name) },
                            trailingIcon = {
                                if (collection.id == activeCollectionId) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                }
                            },
                            onClick = {
                                collectionsMenuOpen = false
                                onCollectionFilter(collection.id)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(LibraryR.string.library_collection_new)) },
                        onClick = {
                            collectionsMenuOpen = false
                            onManageCollection(CollectionDialogRequest.Create)
                        },
                    )
                    if (activeCollection != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(LibraryR.string.library_collection_rename)) },
                            onClick = {
                                collectionsMenuOpen = false
                                onManageCollection(
                                    CollectionDialogRequest.Rename(activeCollection.id, activeCollection.name),
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(LibraryR.string.library_collection_delete)) },
                            onClick = {
                                collectionsMenuOpen = false
                                onManageCollection(CollectionDialogRequest.Delete(activeCollection.id))
                            },
                        )
                    }
                }
            }
            IconButton(onClick = onImport) {
                Icon(Icons.Default.Upload, contentDescription = stringResource(LibraryR.string.library_import))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    count: Int,
    allFavorite: Boolean,
    collections: List<com.example.readflow.model.BookCollection>,
    onToggleFavorite: () -> Unit,
    onAddToCollection: (String) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    // RP-155 (F1.4): favourite is a toggle — all-favourite ⇒ the star offers
    // the UNfavourite action (state is also carried by icon shape + label,
    // not colour alone). Add-to-collection opens a menu of existing
    // collections (hidden when there are none — CRUD lives in RP-172).
    var addMenuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text(stringResource(LibraryR.string.library_selection_count, count)) },
        navigationIcon = {
            IconButton(onClick = onCancel) {
                Icon(Icons.Default.Close, contentDescription = stringResource(LibraryR.string.library_selection_cancel))
            }
        },
        actions = {
            IconButton(onClick = onToggleFavorite) {
                if (allFavorite) {
                    Icon(
                        Icons.Outlined.StarBorder,
                        contentDescription = stringResource(LibraryR.string.library_selection_unfavorite),
                    )
                } else {
                    Icon(Icons.Default.Star, contentDescription = stringResource(LibraryR.string.library_selection_favorite))
                }
            }
            if (collections.isNotEmpty()) {
                Box {
                    IconButton(onClick = { addMenuOpen = true }) {
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = stringResource(LibraryR.string.library_selection_add_to_collection),
                        )
                    }
                    DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                        collections.forEach { collection ->
                            DropdownMenuItem(
                                text = { Text(collection.name) },
                                onClick = {
                                    addMenuOpen = false
                                    onAddToCollection(collection.id)
                                },
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = stringResource(LibraryR.string.library_selection_delete))
            }
        },
    )
}

@Composable
private fun FilterRow(
    statusFilter: LibraryFilter.StatusFilter,
    onStatusFilter: (LibraryFilter.StatusFilter) -> Unit,
    activeFormats: Set<BookFormat>,
    onToggleFormat: (BookFormat) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // RP-153: status + active-format chips share one scrollable
                // row so a phone-width screen never clips an active facet.
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip48(
            selected = statusFilter == LibraryFilter.StatusFilter.ALL,
            onClick = { onStatusFilter(LibraryFilter.StatusFilter.ALL) },
            label = stringResource(LibraryR.string.library_filter_all),
            modifier = Modifier.testTag(STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.ALL.name),
        )
        FilterChip48(
            selected = statusFilter == LibraryFilter.StatusFilter.READING,
            onClick = { onStatusFilter(LibraryFilter.StatusFilter.READING) },
            label = stringResource(LibraryR.string.library_filter_reading),
            modifier = Modifier.testTag(STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.READING.name),
        )
        // RP-185 (F1.4): NOT_STARTED is a LibraryFilter facet but had no chip,
        // so the status was unreachable from the filter row.
        FilterChip48(
            selected = statusFilter == LibraryFilter.StatusFilter.NOT_STARTED,
            onClick = { onStatusFilter(LibraryFilter.StatusFilter.NOT_STARTED) },
            label = stringResource(LibraryR.string.library_filter_not_started),
            modifier = Modifier.testTag(STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.NOT_STARTED.name),
        )
        FilterChip48(
            selected = statusFilter == LibraryFilter.StatusFilter.FINISHED,
            onClick = { onStatusFilter(LibraryFilter.StatusFilter.FINISHED) },
            label = stringResource(LibraryR.string.library_filter_finished),
            modifier = Modifier.testTag(STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.FINISHED.name),
        )
        FilterChip48(
            selected = statusFilter == LibraryFilter.StatusFilter.FAVORITES,
            onClick = { onStatusFilter(LibraryFilter.StatusFilter.FAVORITES) },
            label = stringResource(LibraryR.string.library_filter_favorites),
            modifier = Modifier.testTag(STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.FAVORITES.name),
        )
        BookFormat.entries.filter { it in activeFormats }.forEach { format ->
            FilterChip48(
                selected = true,
                onClick = { onToggleFormat(format) },
                label = format.label,
                modifier = Modifier.testTag(FORMAT_FILTER_CHIP_TAG_PREFIX + format.name),
            )
        }
    }
}

/**
 * N7 / Design §108 (RP-167): the chip keeps its Material 3 visual pill while
 * the container supplies the ≥48 dp touch target (same container pattern as
 * `core:ui` `ColourPicker`). The container is the announced control
 * (`contentDescription` + `selected` state); the inner chip clears its
 * semantics so TalkBack sees one labelled button instead of two, and keeps
 * its own onClick so taps inside the pill hit the chip itself.
 */
@Composable
private fun FilterChip48(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .defaultMinSize(
                minWidth = TOUCH_TARGET_MIN_DP.dp,
                minHeight = TOUCH_TARGET_MIN_DP.dp,
            )
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = { Text(label) },
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** F1.4: horizontal "Continue reading" section above the main list. */
@Composable
private fun ContinueReadingSection(
    books: List<Book>,
    cardMeta: Map<String, BookCardMeta>,
    onOpenBook: (String) -> Unit,
) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(
            text = stringResource(LibraryR.string.library_continue_reading),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(books, key = { it.id }) { book ->
                ContinueBookCard(
                    book = book,
                    meta = cardMeta[book.id] ?: BookCardMeta.of(book),
                    onClick = { onOpenBook(book.id) },
                )
            }
        }
    }
}

/**
 * F1.4 continue card: cover, title and resume label under a purpose-based
 * label ("Continue reading {title}" — a11y spec). Width is sp-based so the
 * card grows with font scale like every other cover (Issue #10).
 *
 * RP-173 (spec §7.1): renders through the shared BookCard — author, format
 * chip and canonical progress label — with the purpose label kept as the
 * card's a11y name.
 */
@Composable
private fun ContinueBookCard(
    book: Book,
    meta: BookCardMeta,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    val cardWidth = with(density) { CONTINUE_CARD_WIDTH_SP.sp.toDp() }
    val cardLabel = stringResource(LibraryR.string.library_continue_reading_open, book.title)
    BookCard(
        title = book.title,
        author = book.author,
        formatLabel = book.format.label,
        progressLabel = progressLabelFor(book, meta),
        cover = { CoverThumb(book, fillMaxWidth = true) },
        onClick = onClick,
        a11yLabel = cardLabel,
        modifier = Modifier.width(cardWidth),
    )
}

@Composable
private fun BookList(
    books: List<Book>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    cardMeta: Map<String, BookCardMeta>,
    onOpenBook: (String) -> Unit,
    onToggleSelect: (String?) -> Unit,
    onToggleFavorite: (Book) -> Unit,
    onDeleteRequest: (Book) -> Unit,
    onOpenDetail: (String) -> Unit,
    onSetStatus: (String, BookStatus) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(books, key = { it.id }) { book ->
            BookRow(
                book = book,
                meta = cardMeta[book.id] ?: BookCardMeta.of(book),
                selected = book.id in selectedIds,
                selectionMode = selectionMode,
                onClick = {
                    if (selectionMode) onToggleSelect(book.id) else onOpenBook(book.id)
                },
                onLongClick = { onToggleSelect(book.id) },
                onToggleFavorite = { onToggleFavorite(book) },
                onDeleteRequest = { onDeleteRequest(book) },
                onOpenDetail = { onOpenDetail(book.id) },
                onSetStatus = { status -> onSetStatus(book.id, status) },
            )
        }
    }
}

@Composable
private fun BookGrid(
    books: List<Book>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    cardMeta: Map<String, BookCardMeta>,
    onOpenBook: (String) -> Unit,
    onToggleSelect: (String?) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(GRID_MIN_WIDTH_DP.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        gridItems(books, key = { it.id }) { book ->
            GridBookCard(
                book = book,
                meta = cardMeta[book.id] ?: BookCardMeta.of(book),
                selected = book.id in selectedIds,
                selectionMode = selectionMode,
                onClick = {
                    if (selectionMode) onToggleSelect(book.id) else onOpenBook(book.id)
                },
                onLongClick = { onToggleSelect(book.id) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(
    book: Book,
    meta: BookCardMeta,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDeleteRequest: () -> Unit,
    onOpenDetail: () -> Unit,
    onSetStatus: (BookStatus) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val progressText = progressLabelFor(book, meta)
    // F1.5 (RP-165): the card contract is cover, title, chip, PROGRESS BAR.
    // progressLabelFor only returns a progress label once reading has started
    // (currentPage > 0 and totalPages > 0 guards), and skeleton / indexing /
    // failed states are excluded below — everything else keeps the text label.
    val showProgressBar = progressText != null &&
        book.indexProgress == null &&
        book.indexState != IndexState.FAILED
    val a11y = buildString {
        append(book.title)
        book.author?.let { append(", $it") }
        // The bar announces its own label (ProgressBarWithLabel semantics);
        // fold the text into the row description only when no bar shows, or
        // TalkBack would read the progress twice.
        if (!showProgressBar) progressText?.let { append(". $it") }
        if (selected) append(", selected")
    }
    Row(
        // Issue #13: card treatment — tonal surface with rounded corners so rows
        // read as distinct, tappable items instead of flat table lines.
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 12.dp, horizontal = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = a11y },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverThumb(book)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val author = book.author
            if (!author.isNullOrBlank()) {
                Text(
                    text = author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            // Issue #3: every card carries the concrete reading state — pages,
            // percent, date added — not just a progress line when one exists.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FormatChip(book.format.label)
                Text(
                    text = stringResource(LibraryR.string.book_date_added, meta.dateLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Total pages show here only before reading starts — once started,
                // the progress line below carries current/total pages (no duplication).
                if (book.progress.currentPage <= 0 && book.progress.totalPages > 0) {
                    Text(
                        text = stringResource(
                            LibraryR.string.book_pages_total,
                            book.progress.totalPages,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            // F1.5 (RP-164): page counts show a skeleton until the indexer
            // fills them in — then the live label replaces it.
            if (book.indexState == IndexState.PENDING && progressText == null) {
                ShimmerBox(
                    modifier = Modifier
                        .width(COUNT_SKELETON_WIDTH_DP.dp)
                        .height(COUNT_SKELETON_HEIGHT_DP.dp)
                        .testTag(COUNT_SKELETON_TAG),
                )
            } else if (showProgressBar) {
                // F1.5 (RP-165): shared spec §7.1 bar carries the progress.
                ProgressBarWithLabel(
                    fraction = book.progress.fraction,
                    label = progressText.orEmpty(),
                    modifier = Modifier.testTag(CARD_PROGRESS_TAG),
                )
            } else {
                Text(
                    text = progressText
                        ?: stringResource(LibraryR.string.book_not_started),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (selectionMode) {
            Checkbox(checked = selected, onCheckedChange = { onClick() })
        } else {
            if (book.favorite) {
                // N7 / Design §108 (RP-167): 20 dp heart inside a 48 dp
                // touch container — same pattern as core:ui ColourPicker.
                val unfavLabel = stringResource(LibraryR.string.book_action_unfavorite)
                Box(
                    modifier = Modifier
                        .size(TOUCH_TARGET_MIN_DP.dp)
                        .clickable(onClick = onToggleFavorite)
                        .semantics { contentDescription = unfavLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Favorite,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(FAVORITE_ICON_SIZE_DP.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    // RP-185: this ⋮ opens the book-actions menu (open, favourite,
                    // finish, delete) — it never offered "Select books", so the
                    // announced label must describe the menu itself.
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(LibraryR.string.library_open_menu))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(LibraryR.string.book_detail_open)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onOpenDetail()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (book.favorite) stringResource(LibraryR.string.book_action_unfavorite)
                                else stringResource(LibraryR.string.book_action_favorite),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (book.favorite) Icons.Default.FavoriteBorder else Icons.Default.Favorite,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onToggleFavorite()
                        },
                    )
                    // F6 (RP-130): manual finish / reset — the reader's savePosition
                    // only ever upgrades, so a manual COMPLETED sticks while a
                    // manual reset yields to a genuinely completed position.
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (book.status == BookStatus.COMPLETED) {
                                    stringResource(LibraryR.string.book_action_mark_unread)
                                } else {
                                    stringResource(LibraryR.string.book_action_mark_finished)
                                },
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (book.status == BookStatus.COMPLETED) {
                                    Icons.Default.Refresh
                                } else {
                                    Icons.Default.CheckCircle
                                },
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onSetStatus(
                                if (book.status == BookStatus.COMPLETED) {
                                    BookStatus.NOT_STARTED
                                } else {
                                    BookStatus.COMPLETED
                                },
                            )
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(LibraryR.string.book_action_delete)) },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onDeleteRequest()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridBookCard(
    book: Book,
    meta: BookCardMeta,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val progressText = progressLabelFor(book, meta)
    // F1.5 (RP-165): grid tile renders the same shared progress bar as the row.
    val showProgressBar = progressText != null &&
        book.indexProgress == null &&
        book.indexState != IndexState.FAILED
    val a11y = buildString {
        append(book.title)
        book.author?.let { append(", $it") }
        if (!showProgressBar) progressText?.let { append(". $it") }
        if (selected) append(", selected")
    }
    Column(
        // Issue #13: matching card treatment for grid tiles.
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(
                if (selected) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                } else {
                    Modifier
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp)
            .semantics(mergeDescendants = true) { contentDescription = a11y },
    ) {
        CoverThumb(book, fillMaxWidth = true)
        Spacer(Modifier.height(6.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FormatChip(book.format.label)
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
            }
        }
        Spacer(Modifier.height(2.dp))
        // Issue #3: date added belongs on every card (grid included).
        Text(
            text = stringResource(LibraryR.string.book_date_added, meta.dateLabel),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        // F1.5 (RP-164): grid tile carries the same indexing skeleton.
        if (book.indexState == IndexState.PENDING && progressText == null) {
            ShimmerBox(
                modifier = Modifier
                    .width(COUNT_SKELETON_WIDTH_DP.dp)
                    .height(COUNT_SKELETON_HEIGHT_DP.dp)
                    .testTag(COUNT_SKELETON_TAG),
            )
        } else if (showProgressBar) {
            // F1.5 (RP-165): shared spec §7.1 bar carries the progress.
            ProgressBarWithLabel(
                fraction = book.progress.fraction,
                label = progressText.orEmpty(),
                modifier = Modifier.testTag(CARD_PROGRESS_TAG),
            )
        } else {
            Text(
                text = progressText ?: stringResource(LibraryR.string.book_not_started),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun CoverThumb(book: Book, fillMaxWidth: Boolean = false) {
    // Issue #10: text (sp) scales with density × fontScale while plain dp scales
    // with density only, so fixed-dp covers sheared against growing type (and
    // MainActivity's 75–200 % preference multiplies density). Sizing via
    // `sp.toDp()` keeps covers growing exactly with the surrounding text.
    val density = LocalDensity.current
    val gridHeight = with(density) { GRID_COVER_HEIGHT_DP.sp.toDp() }
    val listWidth = with(density) { LIST_COVER_WIDTH_DP.sp.toDp() }
    val listHeight = with(density) { LIST_COVER_HEIGHT_DP.sp.toDp() }
    // RP-179: explicit bounded size on BOTH axes — a heightIn(min=…) would
    // leave maxHeight unbounded and Coil could decode the full-resolution
    // bitmap for a 48 dp thumbnail.
    val size = if (fillMaxWidth) {
        Modifier.fillMaxWidth().height(gridHeight)
    } else {
        Modifier.size(listWidth, listHeight)
    }
    // A11y spec (BUILD_PLAN L417): covers announce "Cover of {title}" — the
    // shimmer branch below stays decorative because it is a placeholder, not
    // a cover yet (RP-164 decision, guarded by LibraryCoverA11yTest).
    val coverLabel = stringResource(LibraryR.string.book_cover_of, book.title)
    // Local capture: Book lives in another module, so book.coverPath cannot be
    // smart-cast and File(String) saw String? (Java platform-type warning).
    val coverPath = book.coverPath
    if (coverPath != null) {
        AsyncImage(
            model = java.io.File(coverPath),
            contentDescription = coverLabel,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = size.then(Modifier.clip(MaterialTheme.shapes.small)),
        )
    } else if (book.indexState == IndexState.PENDING) {
        // F2 (RP-164): the cover is still generating — shimmer placeholder.
        ShimmerBox(
            modifier = size.testTag(COVER_SHIMMER_TAG),
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = size.semantics { contentDescription = coverLabel },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * F6 card label: `n / N pages · 42 % · 147 left · ~2 h 18 min`, the indexing
 * state (WS-6.3) or null when the book has not been started.
 */
@Composable
private fun progressLabelFor(book: Book, meta: BookCardMeta): String? {
    if (book.indexState == IndexState.FAILED) {
        return stringResource(LibraryR.string.book_card_index_failed)
    }
    book.indexProgress?.let { position ->
        return stringResource(
            LibraryR.string.book_card_indexing,
            position,
            book.indexProgressTotal ?: position,
        )
    }
    if (book.progress.currentPage <= 0) return null
    val totalPages = book.progress.totalPages
    if (totalPages <= 0) return null
    // RP-168: numbers come from the ViewModel-precomputed meta — only the
    // resource strings and branches stay in composition.
    val pagesLeft = meta.pagesLeft
    val percent = meta.percent
    val minutes = meta.minutesLeft
    return if (minutes > 0) {
        if (minutes >= MINUTES_PER_HOUR) {
            stringResource(
                LibraryR.string.book_card_progress,
                book.progress.currentPage,
                totalPages,
                percent,
                pagesLeft,
                stringResource(LibraryR.string.book_time_hours_minutes, minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR),
            )
        } else {
            stringResource(
                LibraryR.string.book_card_progress,
                book.progress.currentPage,
                totalPages,
                percent,
                pagesLeft,
                stringResource(LibraryR.string.book_time_minutes, minutes),
            )
        }
    } else {
        stringResource(
            LibraryR.string.book_card_progress_pages,
            book.progress.currentPage,
            totalPages,
            percent,
            pagesLeft,
        )
    }
}

@Composable
private fun ImportSummaryContent(
    summary: ImportSummary,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(LibraryR.string.library_summary_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = stringResource(LibraryR.string.library_summary_added, summary.added),
            style = MaterialTheme.typography.bodyLarge,
        )
        if (summary.duplicates > 0) {
            Text(
                text = stringResource(LibraryR.string.library_summary_duplicates, summary.duplicates),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        summary.failures.forEach { failure ->
            Text(
                text = stringResource(LibraryR.string.library_summary_failed_reason, failure),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(LibraryR.string.library_summary_done))
        }
    }
}

/** Grid tile minimum width (rule 13 — named layout constant). */
private const val GRID_MIN_WIDTH_DP = 150

/** Grid cover height. */
private const val GRID_COVER_HEIGHT_DP = 160

/** List cover size. */
/**
 * F1.6 removal dialog: the user chooses between deleting notes with the book or
 * keeping a notes archive; cancelling is always available. Originals untouched (N3).
 */
@Composable
internal fun RemoveBookDialog(
    title: String,
    onRemoveWithNotes: () -> Unit,
    onRemoveKeepNotes: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(stringResource(LibraryR.string.library_remove_body))
        },
        confirmButton = {
            TextButton(onClick = onRemoveWithNotes) {
                Text(stringResource(LibraryR.string.library_remove_with_notes))
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Column {
                TextButton(onClick = onRemoveKeepNotes) {
                    Text(stringResource(LibraryR.string.library_remove_keep_notes))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(LibraryR.string.library_remove_cancel))
                }
            }
        },
    )
}

/** RP-172 (F1.4): name entry for create/rename; the confirm button mirrors the
 *  repository's blank-name guard, and duplicate names are rejected repo-side. */
@Composable
private fun CollectionNameDialog(
    title: String,
    confirmLabel: String,
    initialName: String = "",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(LibraryR.string.book_detail_new_collection_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(COLLECTION_NAME_FIELD_TAG),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name) },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(LibraryR.string.library_remove_cancel))
            }
        },
    )
}

private const val LIST_COVER_WIDTH_DP = 48
private const val LIST_COVER_HEIGHT_DP = 64

/** RP-164 (F1.5): test tags + skeleton geometry for the indexing placeholders. */
internal const val COUNT_SKELETON_TAG = "library_count_skeleton"
internal const val COVER_SHIMMER_TAG = "library_cover_shimmer"
private const val COUNT_SKELETON_WIDTH_DP = 112
private const val COUNT_SKELETON_HEIGHT_DP = 16

/** RP-165 (F1.5): test tag for the shared progress bar inside a card. */
internal const val CARD_PROGRESS_TAG = "library_card_progress"

/** RP-171: test tag for the import-in-flight banner. */
internal const val IMPORT_PROGRESS_TAG = "library_import_progress"

/** RP-172: test tag for the name field in the collection create/rename dialog. */
internal const val COLLECTION_NAME_FIELD_TAG = "library_collection_name_field"

/** N7 / Design §108 (RP-167): minimum interactive touch target. */
private const val TOUCH_TARGET_MIN_DP = 48

/** Visual heart size inside the 48 dp favourite container (§108). */
private const val FAVORITE_ICON_SIZE_DP = 20

/** Minutes per hour for the time-left label. */
private const val MINUTES_PER_HOUR = 60

/** F1.4 continue-card width in sp — scales with font size (Issue #10). */
private const val CONTINUE_CARD_WIDTH_SP = 96

/** Issue #3: compact locale-aware date shown on every library card. */
internal val DATE_FORMATTER = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)

/** RP-168: quiet period before the search field's text hits the repository. */
internal const val SEARCH_DEBOUNCE_MS = 300L

/** RP-153: test hook for the visible active-format chip in [FilterRow]. */
internal const val FORMAT_FILTER_CHIP_TAG_PREFIX = "library_format_chip_"

/** RP-185: test hook for the status chips in [FilterRow]. */
internal const val STATUS_FILTER_CHIP_TAG_PREFIX = "library_status_chip_"

// ---- RP-177 previews (Rule 8) --------------------------------------------

private fun previewBook(
    id: String = "preview-1",
    title: String = "Atomic Habits",
    author: String? = "James Clear",
    currentPage: Int = 42,
): Book = Book(
    id = id,
    title = title,
    author = author,
    format = BookFormat.PDF,
    sha256 = "0".repeat(64),
    sizeBytes = 1_024L,
    storedPath = "/data/user/0/preview/atomic.pdf",
    readablePath = null,
    coverPath = null,
    totalPages = 320,
    totalWords = 64_000,
    status = BookStatus.READING,
    favorite = true,
    importedAt = 1_700_000_000_000L,
    lastOpenedAt = null,
    languageTag = "en",
    indexState = IndexState.READY,
    progress = ProgressSnapshot(
        currentPage = currentPage,
        totalPages = 320,
        fraction = currentPage / 320f,
    ),
)

@Preview(showBackground = true)
@Composable
private fun FilterRowPreview() {
    MaterialTheme {
        FilterRow(
            statusFilter = LibraryFilter.StatusFilter.READING,
            onStatusFilter = {},
            activeFormats = setOf(BookFormat.PDF),
            onToggleFormat = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun BookRowPreview() {
    val book = previewBook()
    MaterialTheme {
        Column(Modifier.padding(16.dp)) {
            BookRow(
                book = book,
                meta = BookCardMeta.of(book),
                selected = false,
                selectionMode = false,
                onClick = {},
                onLongClick = {},
                onToggleFavorite = {},
                onDeleteRequest = {},
                onOpenDetail = {},
                onSetStatus = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun GridBookCardPreview() {
    val book = previewBook()
    MaterialTheme {
        Box(Modifier.padding(16.dp)) {
            GridBookCard(
                book = book,
                meta = BookCardMeta.of(book),
                selected = false,
                selectionMode = false,
                onClick = {},
                onLongClick = {},
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ContinueBookCardPreview() {
    val book = previewBook()
    MaterialTheme {
        ContinueBookCard(
            book = book,
            meta = BookCardMeta.of(book),
            onClick = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun CollectionNameDialogPreview() {
    MaterialTheme {
        CollectionNameDialog(
            title = "Rename collection",
            confirmLabel = "Rename",
            initialName = "Sci-Fi",
            onConfirm = {},
            onDismiss = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun RemoveBookDialogPreview() {
    MaterialTheme {
        RemoveBookDialog(
            title = "Atomic Habits",
            onRemoveWithNotes = {},
            onRemoveKeepNotes = {},
            onDismiss = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ImportSummaryContentPreview() {
    MaterialTheme {
        ImportSummaryContent(
            summary = ImportSummary(
                added = 3,
                duplicates = 1,
                failures = listOf("damaged.epub"),
            ),
            onDismiss = {},
        )
    }
}

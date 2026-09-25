package com.example.readflow.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import com.example.readflow.ui.components.EmptyState
import java.io.File
import com.example.readflow.feature.library.R as LibraryR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenBook: (String) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) viewModel.importBooks(uris) }

    val duplicateMessage = stringResource(LibraryR.string.library_duplicate)
    val importFailed = stringResource(LibraryR.string.library_import_failed)
    LaunchedEffect(state.message) {
        val message = state.message
        if (message != null) {
            snackbarHostState.showSnackbar(
                when {
                    message == LibraryViewModel.DUPLICATE_MESSAGE -> duplicateMessage
                    message == LibraryViewModel.IMPORT_FAILED_MESSAGE -> importFailed
                    else -> message
                },
            )
            viewModel.consumeMessage()
        }
    }

    // F1.2 import summary sheet: "3 added, 1 duplicate, 1 failed: why".
    state.importSummary?.let { summary ->
        ModalBottomSheet(onDismissRequest = viewModel::consumeImportSummary) {
            ImportSummaryContent(
                summary = summary,
                onDismiss = viewModel::consumeImportSummary,
            )
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(LibraryR.string.library_title)) },
                actions = {
                    IconButton(onClick = { importLauncher.launch(BookImporter.IMPORT_MIME_TYPES) }) {
                        Icon(Icons.Default.Upload, contentDescription = stringResource(LibraryR.string.library_import))
                    }
                },
            )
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
            if (state.books is ResultState.Success) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::setQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(stringResource(LibraryR.string.library_search_hint)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.query.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setQuery("") }) {
                                Icon(Icons.Default.Close, contentDescription = null)
                            }
                        }
                    },
                    singleLine = true,
                )
            }

            when (val books = state.books) {
                is ResultState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                is ResultState.Success -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(books.data, key = { it.id }) { book ->
                        BookRow(
                            book = book,
                            onClick = { onOpenBook(book.id) },
                            onToggleFavorite = { viewModel.toggleFavorite(book) },
                            onDelete = { viewModel.deleteBook(book) },
                        )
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
                                androidx.compose.material3.TextButton(
                                    onClick = { importLauncher.launch(BookImporter.IMPORT_MIME_TYPES) },
                                ) {
                                    Text(stringResource(LibraryR.string.library_import))
                                }
                            }
                        },
                    )
                }

                else -> EmptyState(
                    title = stringResource(LibraryR.string.library_error_title),
                    description = (books as? ResultState.Error)?.error?.userMessage
                        ?: stringResource(LibraryR.string.library_import_failed),
                    icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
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
        androidx.compose.material3.Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(LibraryR.string.library_summary_done))
        }
    }
}

@Composable
private fun BookRow(
    book: Book,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (book.coverPath != null) {
            AsyncImage(
                model = File(book.coverPath),
                contentDescription = null,
                modifier = Modifier
                    .width(48.dp)
                    .height(64.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        val author = book.author
        Column(Modifier.weight(1f)) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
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
            Text(
                text = if (book.progress.currentPage <= 0) {
                    stringResource(LibraryR.string.book_not_started)
                } else {
                    stringResource(LibraryR.string.book_progress_percent, book.percent)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (book.favorite) {
            Icon(
                Icons.Default.Favorite,
                contentDescription = stringResource(LibraryR.string.book_action_unfavorite),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(20.dp)
                    .clickable(onClick = onToggleFavorite),
            )
            Spacer(Modifier.width(4.dp))
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = null)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
                DropdownMenuItem(
                    text = { Text(stringResource(LibraryR.string.book_action_delete)) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

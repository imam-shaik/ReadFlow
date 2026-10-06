package com.example.readflow.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.readflow.feature.library.R as LibraryR

/**
 * C.1: book detail — metadata, progress, favourite, cover regeneration,
 * collection membership and the undoable removal (F1.6).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    onBack: () -> Unit,
    onOpenBook: (String) -> Unit,
    viewModel: BookDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val removedLabel = stringResource(LibraryR.string.library_removed_snackbar)
    val undoLabel = stringResource(LibraryR.string.library_undo)
    LaunchedEffect(state.undoPending) {
        if (state.undoPending) {
            val result = snackbarHostState.showSnackbar(
                message = removedLabel,
                actionLabel = undoLabel,
                duration = SnackbarDuration.Long,
            )
            when (result) {
                SnackbarResult.ActionPerformed -> viewModel.undoRemoval()
                SnackbarResult.Dismissed -> viewModel.consumeUndo()
            }
        }
    }

    var showRemoveDialog by remember { mutableStateOf(false) }
    var showNewCollection by remember { mutableStateOf(false) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.book?.title.orEmpty(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(LibraryR.string.book_detail_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when (state.status) {
            BookDetailStatus.Loading -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.padding(32.dp))
            }

            BookDetailStatus.NotFound -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(LibraryR.string.book_detail_missing),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(32.dp),
                )
            }

            BookDetailStatus.Ready -> {
                val book = state.book ?: return@Scaffold
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CoverImage(
                            coverPath = book.coverPath,
                            title = book.title,
                            modifier = Modifier
                                .width(DETAIL_COVER_WIDTH_DP.dp)
                                .height(DETAIL_COVER_HEIGHT_DP.dp),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = book.title,
                                style = MaterialTheme.typography.titleLarge,
                            )
                            book.author?.takeIf { it.isNotBlank() }?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = book.format.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    // Progress card (F6 semantics shared with the library cards).
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val total = book.progress.totalPages
                        if (total > 0) {
                            LinearProgressIndicator(
                                progress = {
                                    (book.progress.currentPage.toFloat() / total).coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = stringResource(
                                    LibraryR.string.book_detail_progress,
                                    book.progress.currentPage,
                                    total,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            Text(
                                text = stringResource(LibraryR.string.book_detail_not_indexed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Metadata card.
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        book.totalPages?.let {
                            MetadataRow(stringResource(LibraryR.string.book_detail_pages), it.toString())
                        }
                        book.totalWords?.let {
                            MetadataRow(stringResource(LibraryR.string.book_detail_words), it.toString())
                        }
                        MetadataRow(
                            stringResource(LibraryR.string.book_detail_added),
                            DATE_FORMATTER.format(
                                java.time.Instant.ofEpochMilli(book.importedAt)
                                    .atZone(java.time.ZoneId.systemDefault()),
                            ),
                        )
                        book.lastOpenedAt?.let {
                            MetadataRow(
                                stringResource(LibraryR.string.book_detail_last_opened),
                                DATE_FORMATTER.format(
                                    java.time.Instant.ofEpochMilli(it)
                                        .atZone(java.time.ZoneId.systemDefault()),
                                ),
                            )
                        }
                    }

                    // Actions.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // RP-174: regeneration reports in flight — the button
                        // disables and spins until the regenerator returns.
                        OutlinedButton(
                            onClick = viewModel::regenerateCover,
                            enabled = !state.regenerateCoverInFlight,
                        ) {
                            if (state.regenerateCoverInFlight) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(stringResource(LibraryR.string.book_detail_regenerate_cover))
                        }
                        OutlinedButton(onClick = viewModel::toggleFavorite) {
                            Icon(
                                if (book.favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = null,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (book.favorite) LibraryR.string.book_action_unfavorite
                                    else LibraryR.string.book_action_favorite,
                                ),
                            )
                        }
                    }
                    Button(onClick = { onOpenBook(book.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(LibraryR.string.book_detail_read))
                    }
                    OutlinedButton(
                        onClick = { showRemoveDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(LibraryR.string.book_action_delete))
                    }

                    // Collections (C.3): membership chips + create-and-add.
                    Text(
                        text = stringResource(LibraryR.string.book_detail_collections),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    state.collections.forEach { membership ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = membership.contains,
                                onCheckedChange = { checked ->
                                    if (checked) viewModel.addTo(membership.id) else viewModel.removeFrom(membership.id)
                                },
                            )
                            Text(membership.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    OutlinedButton(onClick = { showNewCollection = true }) {
                        Text(stringResource(LibraryR.string.book_detail_new_collection))
                    }
                }
            }
        }
    }

    if (showRemoveDialog) {
        RemoveBookDialog(
            title = stringResource(LibraryR.string.library_delete_one_confirm_title, state.book?.title.orEmpty()),
            onRemoveWithNotes = {
                showRemoveDialog = false
                viewModel.remove(deleteNotes = true)
            },
            onRemoveKeepNotes = {
                showRemoveDialog = false
                viewModel.remove(deleteNotes = false)
            },
            onDismiss = { showRemoveDialog = false },
        )
    }

    if (showNewCollection) {
        NewCollectionDialog(
            onCreate = { name ->
                showNewCollection = false
                viewModel.createCollectionAndAdd(name)
            },
            onDismiss = { showNewCollection = false },
        )
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CoverImage(coverPath: String?, title: String, modifier: Modifier = Modifier) {
    if (coverPath != null) {
        AsyncImage(
            model = java.io.File(coverPath),
            contentDescription = title,
            modifier = modifier,
        )
    } else {
        androidx.compose.material3.Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = modifier,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** C.1: name entry for a new collection; blank names are rejected by the repo. */
@Composable
private fun NewCollectionDialog(
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(LibraryR.string.book_detail_new_collection_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(LibraryR.string.book_detail_new_collection_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onCreate(name) },
            ) {
                Text(stringResource(LibraryR.string.book_detail_new_collection_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(LibraryR.string.library_remove_cancel))
            }
        },
    )
}

/** Named layout constants (rule 13). */
private const val DETAIL_COVER_WIDTH_DP = 96
private const val DETAIL_COVER_HEIGHT_DP = 144

// ---- RP-177 previews (Rule 8) --------------------------------------------

@Preview(showBackground = true)
@Composable
private fun MetadataRowPreview() {
    MaterialTheme {
        Column(Modifier.padding(16.dp)) {
            MetadataRow(label = "Pages", value = "320")
            MetadataRow(label = "Words", value = "64,000")
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CoverImagePreview() {
    MaterialTheme {
        CoverImage(
            coverPath = null,
            title = "No cover",
            modifier = Modifier.size(
                DETAIL_COVER_WIDTH_DP.dp,
                DETAIL_COVER_HEIGHT_DP.dp,
            ),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun NewCollectionDialogPreview() {
    MaterialTheme {
        NewCollectionDialog(onCreate = {}, onDismiss = {})
    }
}

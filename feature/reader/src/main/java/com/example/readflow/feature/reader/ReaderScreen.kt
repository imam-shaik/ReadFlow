package com.example.readflow.feature.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.ui.components.EmptyState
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
    var chromeVisible by remember { mutableStateOf(true) }

    when (val current = state) {
        ReaderUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.semantics {
                    contentDescription = "Opening book"
                },
            )
        }

        is ReaderUiState.Error -> EmptyState(
            title = stringResource(ReaderR.string.reader_unsupported_format),
            description = current.message,
            icon = Icons.Default.Warning,
            modifier = Modifier.fillMaxSize(),
            action = {
                if (current.retryable) {
                    androidx.compose.material3.TextButton(onClick = viewModel::open) {
                        Text(stringResource(ReaderR.string.reader_retry))
                    }
                }
            },
        )

        is ReaderUiState.Ready -> ReadyReader(
            state = current,
            chromeVisible = chromeVisible,
            onToggleChrome = { chromeVisible = !chromeVisible },
            onBack = onBack,
            onPreviousPage = viewModel::previousPage,
            onNextPage = viewModel::nextPage,
            onOpenAnnotations = { onOpenAnnotations(viewModel.bookId) },
            onSpeedRead = { onSpeedRead(viewModel.bookId) },
            renderPage = viewModel::renderPage,
        )
    }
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
    onOpenAnnotations: () -> Unit,
    onSpeedRead: () -> Unit,
    renderPage: suspend (Int, Float) -> android.graphics.Bitmap?,
) {
    val progress = state.progress
    val density = LocalDensity.current.density * RENDER_QUALITY_FACTOR
    val pageLabel = stringResource(
        ReaderR.string.reader_page_of,
        progress.currentPage,
        progress.totalPages,
    )
    val percentLabel = stringResource(ReaderR.string.reader_percent, progress.percent)

    Scaffold(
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
                        IconButton(onClick = onOpenAnnotations) {
                            Icon(
                                Icons.Default.Numbers,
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
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (progress.totalPages > 0) pageLabel else "—",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text = percentLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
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
                .background(Color(0xFF2A2A2E)),
            contentAlignment = Alignment.Center,
        ) {
            val page = progress.currentPage - 1
            val bitmap by produceState<android.graphics.Bitmap?>(
                initialValue = null,
                key1 = page,
                key2 = state.book.id,
            ) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggleChrome),
                )
            } else {
                CircularProgressIndicator()
            }

            // Tap zones: left third = previous, right third = next (spec F8, D14).
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onPreviousPage)
                        .semantics {
                            contentDescription = "Previous page"
                        },
                )
                Box(Modifier.weight(1f).fillMaxHeight())
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onNextPage)
                        .semantics {
                            contentDescription = "Next page"
                        },
                )
            }
        }
    }
}

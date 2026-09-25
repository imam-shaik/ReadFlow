package com.example.readflow.feature.speedread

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.feature.speedread.R as SpeedR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedReadingScreen(
    onBack: () -> Unit,
    viewModel: SpeedViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(SpeedR.string.speed_back),
                        )
                    }
                },
                title = { Text(stringResource(SpeedR.string.speed_title)) },
            )
        },
    ) { padding ->
        when {
            state.loading -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            state.message != null && state.words.isEmpty() -> EmptyState(
                title = stringResource(SpeedR.string.speed_title),
                description = state.message.orEmpty(),
                icon = Icons.Default.PlayArrow,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (state.done) {
                        stringResource(SpeedR.string.speed_done)
                    } else {
                        stringResource(
                            SpeedR.string.speed_word_progress,
                            state.index + 1,
                            state.words.size,
                        )
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = state.currentWord,
                        style = MaterialTheme.typography.displayLarge,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(SpeedR.string.speed_wpm_format, state.wpm),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            text = "${(state.fraction * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = state.wpm.toFloat(),
                        onValueChange = { viewModel.setWpm(it.toInt()) },
                        valueRange = com.example.readflow.model.SpeedTiming.MIN_WPM.toFloat()
                            ..com.example.readflow.model.SpeedTiming.MAX_WPM.toFloat(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = viewModel::previousWord) {
                        Icon(
                            Icons.Default.SkipPrevious,
                            contentDescription = stringResource(SpeedR.string.speed_previous_word),
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    FilledIconButton(
                        onClick = viewModel::togglePlay,
                        modifier = Modifier.size(72.dp),
                    ) {
                        Icon(
                            imageVector = if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (state.playing) {
                                stringResource(SpeedR.string.speed_pause)
                            } else {
                                stringResource(SpeedR.string.speed_play)
                            },
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    IconButton(onClick = viewModel::nextWord) {
                        Icon(
                            Icons.Default.SkipNext,
                            contentDescription = stringResource(SpeedR.string.speed_next_word),
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    IconButton(onClick = viewModel::stop) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = stringResource(SpeedR.string.speed_stop),
                        )
                    }
                }
            }
        }
    }
}

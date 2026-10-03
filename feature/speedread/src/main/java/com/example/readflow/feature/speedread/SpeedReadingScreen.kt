package com.example.readflow.feature.speedread

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.RsvpTimeline
import com.example.readflow.model.SpeedTiming
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.feature.speedread.R as SpeedR
import kotlinx.coroutines.launch

/** WPM step per swipe-up/down (F11.6: ±25 WPM). */
private const val SWIPE_WPM_STEP = 25

/** RP-113: stable handle on the gesture surface for the UI test. */
internal const val WORD_AREA_TAG = "speed_word_area"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedReadingScreen(
    onBack: () -> Unit,
    viewModel: SpeedViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // RP-105: the exit position must be on disk before the reader below (or
    // above) us reads it, so Back awaits the flush instead of racing it.
    val backScope = rememberCoroutineScope()
    val flushAndGoBack: () -> Unit = {
        backScope.launch {
            viewModel.flushExitPositionNow()
            onBack()
        }
    }

    // RP-115 (F11 auto-pause): backgrounding the app — or letting the screen go
    // dark, which reports the same lifecycle event — must not let the reader
    // burn through words nobody is watching. ON_START deliberately does *not*
    // resume: the reader decides when to start again (RP-111 keeps the gate
    // retired for that resume).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) viewModel.onBackgrounded()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // RP-115 (F11 keep screen on): streamed words outrun the user's touches, so
    // the display must not sleep mid-sentence. The flag is held only while
    // playback runs — a paused reader is touching the screen anyway.
    val hostView = LocalView.current
    DisposableEffect(state.playing) {
        hostView.keepScreenOn = state.playing
        onDispose { hostView.keepScreenOn = false }
    }

    // RP-113 (F11): pause → show the surrounding sentences → resume. It floats
    // above whatever branch of the screen is below, so it also works over an
    // error or a loading state that raced the reveal.
    state.revealedContext?.let { revealed ->
        AlertDialog(
            onDismissRequest = viewModel::dismissContext,
            title = { Text(stringResource(SpeedR.string.speed_context_title)) },
            text = { Text(revealed) },
            confirmButton = {
                TextButton(onClick = viewModel::resumeFromContext) {
                    Text(stringResource(SpeedR.string.speed_context_resume))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissContext) {
                    Text(stringResource(SpeedR.string.speed_context_close))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = flushAndGoBack) {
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
                // Top row: progress + warm-up badge.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                    if (state.warmup) {
                        Text(
                            text = stringResource(SpeedR.string.speed_warmup),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }

                // RSVP display with fixed centre guide + ORP emphasis (F11.3).
                val word = state.currentWord
                val orp = state.orpIndex
                val annotated: AnnotatedString = remember(word, orp) {
                    buildAnnotatedString {
                        if (word.isEmpty() || orp <= 0) {
                            append(word)
                        } else {
                            append(word.take(orp))
                            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                                append(word.substring(orp, orp + 1))
                            }
                            append(word.drop(orp + 1))
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .testTag(WORD_AREA_TAG)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { viewModel.togglePlay() },
                                onDoubleTap = { viewModel.stop() },
                                // RP-113 (F11): long-press is the context reveal;
                                // it used to step a word, which the word buttons
                                // already do.
                                onLongPress = { viewModel.toggleContextReveal() },
                            )
                        }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures { change, amount ->
                                if (amount < -SWIPE_WPM_STEP.toFloat()) {
                                    viewModel.setWpm(state.wpm + SWIPE_WPM_STEP)
                                    change.consume()
                                } else if (amount > SWIPE_WPM_STEP.toFloat()) {
                                    viewModel.setWpm(state.wpm - SWIPE_WPM_STEP)
                                    change.consume()
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures { change, amount ->
                                if (amount > SWIPE_WPM_STEP.toFloat()) {
                                    viewModel.previousWord()
                                    change.consume()
                                } else if (amount < -SWIPE_WPM_STEP.toFloat()) {
                                    viewModel.nextWord()
                                    change.consume()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.countdown > 0) {
                        // RP-111: the 3-2-1 gate takes the stage in place of the
                        // word; each tick is announced politely so a screen
                        // reader follows the countdown without a focus hunt.
                        val tickLabel = stringResource(SpeedR.string.speed_countdown, state.countdown)
                        Text(
                            text = state.countdown.toString(),
                            style = MaterialTheme.typography.displayLarge,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics {
                                contentDescription = tickLabel
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // Fixed centre guide tick above the ORP letter.
                            Box(
                                modifier = Modifier
                                    .size(width = 2.dp, height = 12.dp)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.displayMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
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
                        valueRange = RsvpTimeline.MIN_WPM.toFloat()..RsvpTimeline.MAX_WPM.toFloat(),
                    )
                    // F11.5 Controls: the spec's plain speed steps.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RsvpTimeline.WpmPreset.entries.forEach { preset ->
                            AssistChip(
                                onClick = { viewModel.applyWpmPreset(preset) },
                                label = {
                                    Text(stringResource(SpeedR.string.speed_wpm_format, preset.wpm))
                                },
                            )
                        }
                    }
                    // F11.1 readability presets: speed + words-per-chunk pair.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RsvpTimeline.Preset.entries.forEach { preset ->
                            AssistChip(
                                onClick = { viewModel.applyPreset(preset) },
                                label = {
                                    Text(
                                        when (preset) {
                                            RsvpTimeline.Preset.BEGINNER -> stringResource(SpeedR.string.speed_preset_beginner)
                                            RsvpTimeline.Preset.INTERMEDIATE -> stringResource(SpeedR.string.speed_preset_intermediate)
                                            RsvpTimeline.Preset.ADVANCED -> stringResource(SpeedR.string.speed_preset_advanced)
                                            RsvpTimeline.Preset.EXPERT -> stringResource(SpeedR.string.speed_preset_expert)
                                        },
                                    )
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    // F11.3 grouping selector 1–5.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(SpeedR.string.speed_grouping),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        (SpeedTiming.MIN_GROUPING..SpeedTiming.MAX_GROUPING).forEach { size ->
                            AssistChip(
                                onClick = { viewModel.setGrouping(size) },
                                label = { Text(stringResource(SpeedR.string.speed_grouping_value, size)) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    // F11.8 honesty notice above ~900 wpm.
                    if (state.wpm >= RsvpTimeline.COMPREHENSION_NOTICE_WPM) {
                        Text(
                            text = stringResource(SpeedR.string.speed_too_fast_notice, RsvpTimeline.COMPREHENSION_NOTICE_WPM),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                // F11 boundary controls: sentence-back and paragraph-back
                // (RP-112) sit above the word-level row so the existing
                // controls keep their place; RP-114 parks the bookmark here
                // too - the word row is already full.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = viewModel::previousSentence) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(SpeedR.string.speed_previous_sentence),
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    IconButton(onClick = viewModel::previousParagraph) {
                        Icon(
                            Icons.Default.Replay,
                            contentDescription = stringResource(SpeedR.string.speed_paragraph_back),
                        )
                    }
                    Spacer(Modifier.size(16.dp))
                    // RP-114 (F11): bookmark the word being read; the pressed
                    // state comes from the repo, so it survives a recreation.
                    IconButton(onClick = viewModel::bookmarkCurrentWord) {
                        Icon(
                            imageVector = if (state.bookmarked) {
                                Icons.Default.Bookmark
                            } else {
                                Icons.Default.BookmarkBorder
                            },
                            contentDescription = stringResource(
                                if (state.bookmarked) {
                                    SpeedR.string.speed_bookmark_remove
                                } else {
                                    SpeedR.string.speed_bookmark_word
                                },
                            ),
                        )
                    }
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

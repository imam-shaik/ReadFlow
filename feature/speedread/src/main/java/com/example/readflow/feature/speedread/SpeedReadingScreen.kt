package com.example.readflow.feature.speedread

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.tooling.preview.Preview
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
import kotlin.math.abs
import kotlinx.coroutines.launch

/** WPM step per swipe-up/down (F11 Controls: ±25 WPM). */
private const val WPM_COARSE_STEP = 25

/** F11 Controls: the plain fine step, offered as a button next to the coarse one. */
private const val WPM_FINE_STEP = 10

/**
 * How far a pointer has to travel before the drag counts as a swipe (F11
 * gestures). A *distance*, so it is declared in dp - well past the touch slop,
 * so a tap's jitter can never be mistaken for one.
 */
private val SWIPE_DRAG_THRESHOLD = 24.dp

/** RP-113: stable handle on the gesture surface for the UI test. */
internal const val WORD_AREA_TAG = "speed_word_area"

/**
 * RP-120 (F11 honesty): where the comprehension slider starts when nobody has
 * rated this run yet - the reader sees it, moves it and saves what they mean;
 * nothing is recorded until they do.
 */
internal const val DEFAULT_COMPREHENSION_PERCENT = 100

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

    // RP-120 (F11 honesty K8): optional self-rated comprehension for the
    // reader's own book (spec 7.4 - never an auto-generated quiz). The dialog
    // quotes the effective speed live at the value being dragged, so what the
    // reader is about to save is exactly what the row will show.
    var showComprehensionDialog by rememberSaveable { mutableStateOf(false) }
    if (showComprehensionDialog) {
        var draft by rememberSaveable { mutableIntStateOf(DEFAULT_COMPREHENSION_PERCENT) }
        AlertDialog(
            onDismissRequest = { showComprehensionDialog = false },
            title = { Text(stringResource(SpeedR.string.speed_comprehension_title)) },
            text = {
                Column {
                    Text(
                        text = stringResource(SpeedR.string.speed_comprehension_format, draft),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    // Hoisted: the semantics lambda below is not composable,
                    // so the label has to be resolved before it runs.
                    val sliderLabel = stringResource(SpeedR.string.speed_comprehension_slider_desc)
                    Slider(
                        value = draft.toFloat(),
                        onValueChange = { draft = it.toInt().coerceIn(0, 100) },
                        valueRange = 0f..100f,
                        modifier = Modifier.semantics { contentDescription = sliderLabel },
                    )
                    Text(
                        text = stringResource(
                            SpeedR.string.speed_effective_wpm_format,
                            RsvpTimeline.effectiveWpm(state.wpm, draft),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.setComprehension(draft)
                        showComprehensionDialog = false
                    },
                ) {
                    Text(stringResource(SpeedR.string.speed_comprehension_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showComprehensionDialog = false }) {
                    Text(stringResource(SpeedR.string.speed_comprehension_cancel))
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

                // RSVP display with fixed centre guide + ORP emphasis (F11.1).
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
                        // The tap detector sits *outside* the drag detector: a
                        // still finger moves nothing, so the drag claims no event
                        // and the tap goes through; past the slop the drag
                        // consumes them, which cancels the tap. A swipe can
                        // therefore never also start or stop playback.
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
                            // RP-117 (F11): one swipe, one step. The detector
                            // hands over a *per-event* distance, so the travel is
                            // summed here and a gesture may step exactly once.
                            val thresholdPx = SWIPE_DRAG_THRESHOLD.toPx()
                            var travelledX = 0f
                            var travelledY = 0f
                            var stepped = false
                            detectDragGestures(
                                onDragStart = {
                                    travelledX = 0f
                                    travelledY = 0f
                                    stepped = false
                                },
                                onDrag = { _, amount ->
                                    travelledX += amount.x
                                    travelledY += amount.y
                                    if (!stepped &&
                                        (abs(travelledX) >= thresholdPx || abs(travelledY) >= thresholdPx)
                                    ) {
                                        stepped = true
                                        when {
                                            // ←/→ steps a whole sentence (F11);
                                            // the word buttons already step words.
                                            abs(travelledX) >= abs(travelledY) ->
                                                if (travelledX < 0) {
                                                    viewModel.nextSentence()
                                                } else {
                                                    viewModel.previousSentence()
                                                }
                                            travelledY < 0 -> viewModel.stepWpm(WPM_COARSE_STEP)
                                            else -> viewModel.stepWpm(-WPM_COARSE_STEP)
                                        }
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // RP-120 (F11 honesty K8): the speed the reader set and the
                    // comprehension they rated stay separate numbers, and the
                    // effective speed appears only once the second one exists.
                    // It rides the top of this fixed-height area instead of the
                    // column above: the control rows below this box have no
                    // vertical slack on a compact phone, so any added height
                    // would push the preset chips out of touch range. The word
                    // and the countdown stay centred below it.
                    HonestyRow(
                        comprehensionPercent = state.comprehensionPercent,
                        effectiveWpm = state.effectiveWpm,
                        onRateClick = { showComprehensionDialog = true },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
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
                    // F11 Controls: the spec's plain speed steps - the
                    // ±10/±25 buttons (RP-117) lead, the preset chips follow.
                    // They share the scrolling row so a row of buttons adds no
                    // height and the readability presets below keep their place.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(-WPM_COARSE_STEP, -WPM_FINE_STEP, WPM_FINE_STEP, WPM_COARSE_STEP).forEach { delta ->
                            TextButton(
                                onClick = { viewModel.stepWpm(delta) },
                                modifier = Modifier.height(48.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (delta < 0) SpeedR.string.speed_wpm_step_down
                                        else SpeedR.string.speed_wpm_step_up,
                                        abs(delta),
                                    ),
                                )
                            }
                        }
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
                    // F11.1 grouping selector 1–5.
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
                    // F11 honesty notice (Training) above ~900 wpm.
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

/**
 * RP-120 (F11 honesty K8): the two numbers the spec refuses to merge - the
 * speed the reader set and the comprehension they rated - plus the effective
 * speed that follows from both. While nobody has rated comprehension the row
 * says so and quotes *no* effective speed: unmeasured is not 100 %.
 */
@Composable
internal fun HonestyRow(
    comprehensionPercent: Int?,
    effectiveWpm: Int?,
    onRateClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Stacked, not side by side: rated + effective + button in one line is
    // wider than a compact phone, and the rating control would scroll out of
    // reach - the one thing a reader needs to be able to tap here.
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (comprehensionPercent != null) {
                    stringResource(SpeedR.string.speed_comprehension_format, comprehensionPercent)
                } else {
                    stringResource(SpeedR.string.speed_comprehension_unrated)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (effectiveWpm != null) {
                Spacer(Modifier.size(12.dp))
                Text(
                    text = stringResource(SpeedR.string.speed_effective_wpm_format, effectiveWpm),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        TextButton(
            onClick = onRateClick,
            modifier = Modifier.height(48.dp),
        ) {
            Text(stringResource(SpeedR.string.speed_comprehension_rate))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HonestyRowUnratedPreview() {
    MaterialTheme {
        HonestyRow(comprehensionPercent = null, effectiveWpm = null, onRateClick = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun HonestyRowRatedPreview() {
    MaterialTheme {
        HonestyRow(comprehensionPercent = 80, effectiveWpm = 266, onRateClick = {})
    }
}

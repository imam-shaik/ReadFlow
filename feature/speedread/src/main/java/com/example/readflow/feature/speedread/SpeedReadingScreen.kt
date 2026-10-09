package com.example.readflow.feature.speedread

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.RsvpTimeline
import com.example.readflow.model.SpeedTiming
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.theme.ReadFlowTypography
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.ui.theme.readerColors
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

/** RP-122 (F11): stable handle on the fixed centre guide tick for the UI test. */
internal const val GUIDE_TICK_TAG = "speed_guide_tick"

/**
 * RP-122 (F11): how much fainter the secondary labels on the reading page
 * are than its text colour — every reader theme is contrast-checked ≥4.5:1
 * at full strength (F13), so the variant keeps ≥3:1 at this alpha.
 */
private const val PAGE_TEXT_VARIANT_ALPHA = 0.72f

/** RP-122 (F11 font): reflow family names that map to a platform face here. */
private const val FONT_FAMILY_SERIF = "serif"
private const val FONT_FAMILY_MONOSPACE = "monospace"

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
        when (val phase = state.phase) {
            SpeedPhase.Loading -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            is SpeedPhase.Unavailable -> EmptyState(
                title = stringResource(SpeedR.string.speed_title),
                description = phase.message,
                icon = Icons.Default.PlayArrow,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )

            SpeedPhase.Ready -> {
                // RP-122 (F11 appearance): the reading page takes the
                // reader's own theme - the same pairs the reader paints its
                // page with - and the whole content area is re-tinted from
                // it, so text, labels, chips and buttons all belong to the
                // page instead of to the app chrome behind it.
                val appearance = state.appearance
                val pageTheme = runCatching { ReaderTheme.valueOf(appearance.readerTheme) }
                    .getOrDefault(ReaderTheme.LIGHT)
                val (pageBackground, pageInk) = readerColors(pageTheme, isSystemInDarkTheme())
                val pageVariant = pageInk.copy(alpha = PAGE_TEXT_VARIANT_ALPHA)
                // The ORP accent is a stored ARGB; the default is "no accent",
                // where the letter simply keeps the page's text colour.
                val orpAccent = appearance.orpColor
                    .takeIf { it != SettingsRepository.AppSettings.ORP_COLOR_FOLLOW_TEXT }
                    ?.let { Color(it) }
                val pageScheme = MaterialTheme.colorScheme.copy(
                    background = pageBackground,
                    onBackground = pageInk,
                    surface = pageBackground,
                    onSurface = pageInk,
                    surfaceVariant = pageBackground,
                    onSurfaceVariant = pageVariant,
                    primary = orpAccent ?: pageInk,
                    onPrimary = pageBackground,
                    primaryContainer = orpAccent ?: pageInk,
                    onPrimaryContainer = pageBackground,
                    secondary = pageVariant,
                    secondaryContainer = pageBackground,
                    onSecondaryContainer = pageInk,
                    tertiary = pageVariant,
                    outline = pageVariant,
                    outlineVariant = pageVariant,
                    // Every reader theme is contrast-checked against its own
                    // ink (F13); the app's error red is not, so the too-fast
                    // notice keeps the page's text colour instead.
                    error = pageInk,
                    onError = pageBackground,
                )
                MaterialTheme(colorScheme = pageScheme) {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        color = pageBackground,
                        contentColor = pageInk,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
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
                val annotated: AnnotatedString = remember(word, orp, orpAccent) {
                    buildAnnotatedString {
                        if (word.isEmpty() || orp <= 0) {
                            append(word)
                        } else {
                            append(word.take(orp))
                            withStyle(
                                SpanStyle(
                                    fontWeight = FontWeight.ExtraBold,
                                    color = orpAccent ?: Color.Unspecified,
                                ),
                            ) {
                                append(word.substring(orp, orp + 1))
                            }
                            append(word.drop(orp + 1))
                        }
                    }
                }
                // RP-122 (F11 appearance): font family, size and weight from
                // settings. The dyslexia option wins over a stored family -
                // it is the explicit choice the reader just made.
                val displayStyle = MaterialTheme.typography.displayMedium
                val wordStyle = remember(displayStyle, appearance) {
                    val sized = appearance.fontSizePercent
                        ?.let { percent ->
                            displayStyle.copy(
                                fontSize = (displayStyle.fontSize.value * percent / 100f).sp,
                            )
                        } ?: displayStyle
                    val weighted = when (appearance.fontWeight) {
                        SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_MEDIUM ->
                            sized.copy(fontWeight = FontWeight.Medium)
                        SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD ->
                            sized.copy(fontWeight = FontWeight.Bold)
                        else -> sized
                    }
                    if (appearance.dyslexiaFont) {
                        weighted.copy(fontFamily = ReadFlowTypography.dyslexiaFriendly)
                    } else {
                        when (appearance.fontFamily) {
                            FONT_FAMILY_SERIF -> weighted.copy(fontFamily = FontFamily.Serif)
                            FONT_FAMILY_MONOSPACE -> weighted.copy(fontFamily = FontFamily.Monospace)
                            else -> weighted
                        }
                    }
                }
                // RP-122 (F11 chunk width): the window may narrow to half the
                // reading column; the store coerces, and this coerces again
                // so a value from an old archive can never break the layout.
                val chunkWidthFraction = appearance.chunkWidthPercent
                    .coerceIn(
                        SettingsRepository.AppSettings.MIN_SPEED_CHUNK_WIDTH_PERCENT,
                        SettingsRepository.AppSettings.MAX_SPEED_CHUNK_WIDTH_PERCENT,
                    ) / 100f
                Box(
                    modifier = Modifier
                        .fillMaxWidth(chunkWidthFraction)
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
                            // RP-122 (F11 guide lines): the fixed centre tick
                            // above the ORP letter, drawn in the ORP accent so
                            // the eye lands where the letter does.
                            if (appearance.guideLines) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 2.dp, height = 12.dp)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .testTag(GUIDE_TICK_TAG),
                                )
                            }
                            Text(
                                text = annotated,
                                style = wordStyle,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Column(Modifier.fillMaxWidth()) {
                    // RP-202 (N7): hoisted - the semantics lambda is not
                    // composable, so the label must resolve before it runs
                    // (same rule as the comprehension slider at line ~205).
                    val wpmLabel = stringResource(SpeedR.string.speed_wpm_format, state.wpm)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = wpmLabel,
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
                        modifier = Modifier.semantics { contentDescription = wpmLabel },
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
                    // RP-141: the icon flips between bookmark and remove, but
                    // TalkBack needs the *state* stated once - the semantics
                    // lambda is not composable, so the label is hoisted.
                    val bookmarkStateLabel = stringResource(
                        if (state.bookmarked) {
                            SpeedR.string.speed_state_bookmarked
                        } else {
                            SpeedR.string.speed_state_not_bookmarked
                        },
                    )
                    IconButton(
                        onClick = viewModel::bookmarkCurrentWord,
                        modifier = Modifier.semantics { stateDescription = bookmarkStateLabel },
                    ) {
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
                    // RP-141: the action label ("Play"/"Pause") already flips
                    // with the icon; the state it describes ("Playing"/
                    // "Paused") rides alongside it for screen readers.
                    val playStateLabel = stringResource(
                        if (state.playing) {
                            SpeedR.string.speed_state_playing
                        } else {
                            SpeedR.string.speed_state_paused
                        },
                    )
                    FilledIconButton(
                        onClick = viewModel::togglePlay,
                        modifier = Modifier
                            .size(72.dp)
                            .semantics { stateDescription = playStateLabel },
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

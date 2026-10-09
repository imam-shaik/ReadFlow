package com.example.readflow.feature.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.feature.goals.R as GoalsR
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalProgress
import com.example.readflow.model.GoalStatus
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Named constant (rule 13): one Extend +7 days step per action. */
private const val EXTEND_DAYS_STEP = 7

/**
 * RP-195 (D17): goal days are stored `yyyy-MM-dd`, and D17 requires
 * locale-aware date formatting. The same `ofLocalizedDate(FormatStyle.MEDIUM)`
 * contract `LibraryScreen` and `AnnotationsScreen` already use — one formatter,
 * never a hardcoded pattern, so a non-English locale gets its own order.
 */
private val GOAL_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * ISO day key → the string the calc card shows; an unparsable key is passed
 * through untouched rather than rendering an empty cell or throwing mid-layout.
 */
internal fun formatGoalDay(iso: String): String =
    runCatching { GOAL_DAY_FORMATTER.format(GoalEngine.parseDay(iso)) }.getOrDefault(iso)

/**
 * F12.2 goal detail: calculation card (start/target dates, days since, pages
 * since, calendar + reading days left, pages/day, minutes/day, ahead/behind
 * with the neutral behind-pace reframe) + the lifecycle actions and the
 * completion summary sheet (B.4).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalDetailScreen(
    onBack: () -> Unit,
    viewModel: GoalDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showEdit by remember { mutableStateOf(false) }
    var showConfirmDone by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.bookTitle.ifBlank { stringResource(GoalsR.string.goals_title) }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(GoalsR.string.goal_action_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when (state.status) {
            GoalDetailStatus.Loading -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.padding(32.dp))
            }

            GoalDetailStatus.NotFound -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(GoalsR.string.goal_missing),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(32.dp),
                )
            }

            GoalDetailStatus.Ready -> {
                val goal = state.goal ?: return@Scaffold
                val calc = state.calculation
                GoalDetailContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    bookTitle = state.bookTitle,
                    paused = goal.pausedAt != null,
                    status = goal.status,
                    startDate = goal.startDate,
                    targetDate = calc?.targetDate.orEmpty(),
                    daysSince = calc?.daysSinceStart ?: 0,
                    pagesSince = calc?.pagesSinceStart ?: 0,
                    calendarDaysLeft = calc?.calendarDaysLeft ?: 0,
                    readingDaysLeft = calc?.readingDaysLeft ?: 0,
                    dailyTargetPages = calc?.dailyTargetPages ?: 0,
                    dailyMinutes = calc?.dailyMinutes,
                    progressState = calc?.progressState,
                    totalPages = state.totalPages,
                    currentPage = state.currentPage,
                    onEdit = { showEdit = true },
                    onPause = viewModel::pause,
                    onResume = viewModel::resume,
                    onExtend = viewModel::extendBy,
                    onMarkDone = { showConfirmDone = true },
                )
                if (showEdit) {
                    EditGoalDialog(
                        // RP-189: the VM's effective days — never a fabricated 1
                        // for a date-authoritative goal.
                        currentDays = state.targetDays,
                        currentMask = goal.readingDaysMask,
                        currentMinutes = goal.minutesPerDay,
                        onSave = { days, mask, minutes, clearMinutes ->
                            viewModel.edit(days, mask, minutes, clearMinutes)
                            showEdit = false
                        },
                        onDismiss = { showEdit = false },
                    )
                }
                if (showConfirmDone) {
                    AlertDialog(
                        onDismissRequest = { showConfirmDone = false },
                        title = { Text(stringResource(GoalsR.string.goal_confirm_done_title)) },
                        text = { Text(stringResource(GoalsR.string.goal_confirm_done_body)) },
                        confirmButton = {
                            TextButton(onClick = {
                                showConfirmDone = false
                                viewModel.markDone()
                            }) {
                                Text(stringResource(GoalsR.string.goal_mark_done))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showConfirmDone = false }) {
                                Text(stringResource(GoalsR.string.goals_dialog_cancel))
                            }
                        },
                    )
                }
                state.completedSummary?.let { summary ->
                    CompletionSheet(
                        daysTaken = summary.daysTaken,
                        pagesRead = summary.pagesRead,
                        pausedDays = summary.pausedDays,
                        onDismiss = viewModel::dismissSummary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GoalDetailContent(
    modifier: Modifier = Modifier,
    bookTitle: String,
    paused: Boolean,
    status: GoalStatus,
    startDate: String,
    targetDate: String,
    daysSince: Int,
    pagesSince: Int,
    calendarDaysLeft: Int,
    readingDaysLeft: Int,
    dailyTargetPages: Int,
    dailyMinutes: Int?,
    progressState: GoalProgress?,
    totalPages: Int,
    currentPage: Int,
    onEdit: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onExtend: (Int) -> Unit,
    onMarkDone: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(bookTitle, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = when {
                            paused -> stringResource(GoalsR.string.goal_paused)
                            status == GoalStatus.DONE -> stringResource(GoalsR.string.goals_met)
                            else -> stringResource(GoalsR.string.goal_status_active)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (paused) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    val fraction = if (totalPages > 0) {
                        (currentPage.toFloat() / totalPages).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    // RP-203: the description comes from resources (D17) — a
                    // literal here would be untranslatable and untranslated.
                    val progressDescription = stringResource(
                        GoalsR.string.goal_progress_cd,
                        (fraction * 100).toInt(),
                    )
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = progressDescription },
                    )
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // RP-195 (F12.2): the window reads as dates first, so the
                    // counts below have something to be counted between.
                    DetailRow(stringResource(GoalsR.string.goal_start_date), formatGoalDay(startDate))
                    DetailRow(stringResource(GoalsR.string.goal_target_date), formatGoalDay(targetDate))
                    DetailRow(stringResource(GoalsR.string.goal_days_since), daysSince.toString())
                    DetailRow(stringResource(GoalsR.string.goal_pages_since), pagesSince.toString())
                    DetailRow(
                        stringResource(GoalsR.string.goal_calendar_days_left),
                        calendarDaysLeft.toString(),
                    )
                    DetailRow(stringResource(GoalsR.string.goal_reading_days_left), readingDaysLeft.toString())
                    DetailRow(stringResource(GoalsR.string.goal_daily_pages), dailyTargetPages.toString())
                    DetailRow(
                        stringResource(GoalsR.string.goal_daily_minutes),
                        // RP-055: an unknown estimate reads as unknown, never 0.
                        dailyMinutes?.toString()
                            ?: stringResource(GoalsR.string.goal_daily_minutes_unknown),
                    )
                    // RP-195: one exhaustive mapping instead of a `when` over
                    // enum names with an `else` that silently turned "no
                    // calculation yet" into "On track". A null verdict shows
                    // nothing — the card claims a pace only when the engine
                    // produced one.
                    val paceText: String? = when (progressState) {
                        GoalProgress.AHEAD -> stringResource(GoalsR.string.goal_state_ahead)
                        GoalProgress.BEHIND -> stringResource(GoalsR.string.goal_state_behind)
                        GoalProgress.DONE -> stringResource(GoalsR.string.goal_state_done)
                        GoalProgress.ON_TRACK -> stringResource(GoalsR.string.goal_state_on_track)
                        null -> null
                    }
                    if (paceText != null) {
                        Text(
                            text = paceText,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (progressState == GoalProgress.BEHIND) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                        if (progressState == GoalProgress.BEHIND) {
                            // F12.2: "when behind, show the new daily target in
                            // neutral language" — the reframe, not a second
                            // telling-off under "Behind pace".
                            Text(
                                text = pluralStringResource(
                                    GoalsR.plurals.goal_pace_neutral,
                                    dailyTargetPages,
                                    dailyTargetPages,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (paused) {
                    Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(GoalsR.string.goal_resume))
                    }
                } else {
                    OutlinedButton(onClick = onPause, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(GoalsR.string.goal_pause))
                    }
                }
                OutlinedButton(onClick = { onExtend(EXTEND_DAYS_STEP) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(GoalsR.string.goal_extend, EXTEND_DAYS_STEP))
                }
                OutlinedButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(GoalsR.string.goal_edit))
                }
                if (status == GoalStatus.ACTIVE || status == GoalStatus.PAUSED) {
                    Button(onClick = onMarkDone, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(GoalsR.string.goal_mark_done))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * F12.2 edit: targets and reading days; mask edits re-arm reminders (F12.3).
 * RP-189: `onSave` receives `null` for every field the user did NOT change —
 * the repository treats `null` as "keep the stored value", which is what
 * preserves a finish-by date across a days/mask/minutes edit.
 * RP-062: `null` cannot also mean "clear", so an emptied minutes field is
 * reported with an explicit `clearMinutes` flag (F12.1's target is optional
 * and clearing it has to work); an empty field is *not* the same as typing 0,
 * which stores the zero-minute target the goal model allows.
 */
@Composable
private fun EditGoalDialog(
    currentDays: Int,
    currentMask: Int,
    currentMinutes: Int?,
    onSave: (targetDays: Int?, mask: Int?, minutes: Int?, clearMinutes: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var daysText by remember { mutableStateOf(currentDays.toString()) }
    var minutesText by remember { mutableStateOf(currentMinutes?.toString().orEmpty()) }
    var mask by remember { mutableStateOf(currentMask) }
    val days = daysText.toIntOrNull()?.takeIf { it > 0 }
    // RP-062: digits parse as-is — blank means "no target" (clear below) and
    // "0" is the explicit zero-minute target, matching the create dialog.
    val minutes = minutesText.toIntOrNull()
    val clearMinutes = minutesText.isBlank() && currentMinutes != null
    val changed = days != null && days != currentDays || mask != currentMask || minutes != currentMinutes

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(GoalsR.string.goal_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = daysText,
                    onValueChange = { input -> daysText = input.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(GoalsR.string.goals_dialog_days)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ReadingDaysPicker(mask = mask, onChange = { mask = it })
                OutlinedTextField(
                    value = minutesText,
                    onValueChange = { input -> minutesText = input.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(GoalsR.string.goals_dialog_minutes)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = changed,
                onClick = {
                    onSave(
                        // RP-189: pass a field only when it was edited; an
                        // unchanged value must not count as an explicit write.
                        days.takeIf { it != currentDays },
                        mask.takeIf { it != currentMask },
                        minutes.takeIf { it != currentMinutes },
                        // RP-062: emptied field on a goal that had a target.
                        clearMinutes,
                    )
                },
            ) {
                Text(stringResource(GoalsR.string.goal_edit_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(GoalsR.string.goals_dialog_cancel))
            }
        },
    )
}

/** B.4: completion summary — captured at the done transition, never recomputed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompletionSheet(
    daysTaken: Int,
    pagesRead: Int,
    pausedDays: Int,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(GoalsR.string.goal_completed_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(GoalsR.string.goal_completed_days, daysTaken), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(GoalsR.string.goal_completed_pages, pagesRead), style = MaterialTheme.typography.bodyLarge)
            if (pausedDays > 0) {
                Text(
                    stringResource(GoalsR.string.goal_completed_paused, pausedDays),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            Button(onClick = onDismiss, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(GoalsR.string.goal_completed_close))
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun GoalDetailContentPreview() {
    MaterialTheme {
        GoalDetailContent(
            bookTitle = "The Pragmatic Programmer",
            paused = false,
            status = GoalStatus.ACTIVE,
            startDate = "2026-09-27",
            targetDate = "2026-11-12",
            daysSince = 4,
            pagesSince = 61,
            calendarDaysLeft = 46,
            readingDaysLeft = 6,
            dailyTargetPages = 15,
            dailyMinutes = 30,
            progressState = GoalProgress.AHEAD,
            totalPages = 352,
            currentPage = 61,
            onEdit = {},
            onPause = {},
            onResume = {},
            onExtend = {},
            onMarkDone = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun GoalDetailContentPausedPreview() {
    MaterialTheme {
        GoalDetailContent(
            bookTitle = "A Book With A Rather Long Title That Wraps",
            paused = true,
            status = GoalStatus.PAUSED,
            startDate = "2026-09-27",
            targetDate = "2026-10-31",
            daysSince = 9,
            pagesSince = 40,
            calendarDaysLeft = 24,
            readingDaysLeft = 3,
            dailyTargetPages = 22,
            dailyMinutes = 44,
            progressState = GoalProgress.BEHIND,
            totalPages = 352,
            currentPage = 101,
            onEdit = {},
            onPause = {},
            onResume = {},
            onExtend = {},
            onMarkDone = {},
        )
    }
}

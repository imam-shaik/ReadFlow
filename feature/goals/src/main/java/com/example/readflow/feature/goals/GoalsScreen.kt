package com.example.readflow.feature.goals

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalStatus
import com.example.readflow.model.ResultState
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.theme.ReadFlowTheme
import com.example.readflow.feature.goals.R as GoalsR

/** F12.2 wizard modes (rule 13): named, not magic flags. */
private const val GOAL_MODE_DAYS = 0
private const val GOAL_MODE_DATE = 1

/** Milliseconds per day for the epoch-day conversion of the date picker value. */
private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000

/** RP-207: the reminder switch's test hook — its label and switch are siblings. */
internal const val REMINDER_SWITCH_TAG = "goals_reminder_switch"

/** RP-198: the wizard's default reminder time — 20:00, minutes of day. */
private const val DEFAULT_REMINDER_MINUTES = 20 * 60

/**
 * RP-198 / ADR-002: is [POST_NOTIFICATIONS] currently granted? Pre-Tiramisu
 * always is — the permission does not exist there, so nothing is ever asked.
 */
@Composable
private fun notificationsPermissionGranted(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            LocalContext.current,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

/** RP-198 / F12.3: a way out of a denied state — straight to the OS screen. */
private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    }.onFailure {
        // Some OEM builds lack the exact screen - fall back to app details.
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalsScreen(
    onOpenGoal: (String) -> Unit = {},
    viewModel: GoalsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var dialogOpen by remember { mutableStateOf(false) }

    // RP-198: the real grant state is hoisted so the system dialog's result
    // flows back into the wizard (the callback is no longer a no-op).
    val initiallyGranted = notificationsPermissionGranted()
    var notificationsGranted by remember { mutableStateOf(initiallyGranted) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        // ADR-002: reminders degrade honestly when denied — the wizard banner
        // re-reads this state on the next recomposition.
        notificationsGranted = granted
    }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        // Issue #12: the M3 default body padding re-applies the status-bar inset
        // on top of the TopAppBar's own height — the page started a status bar
        // too low, skipping space at the top. Zero insets; the TopAppBar handles
        // the status bar itself (same contract as the AppNavHost shell).
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        topBar = { TopAppBar(title = { Text(stringResource(GoalsR.string.goals_title)) }) },
        floatingActionButton = {
            if (state.books.isNotEmpty()) {
                FloatingActionButton(onClick = { dialogOpen = true }) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(GoalsR.string.goals_new))
                }
            }
        },
    ) { padding ->
        when (val goals = state.goals) {
            is ResultState.Loading -> Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.padding(32.dp))
            }

            is ResultState.Success -> LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(goals.data, key = { it.goal.id }) { item ->
                    GoalCard(
                        item = item,
                        onOpen = { onOpenGoal(item.goal.id) },
                        onCancel = { viewModel.cancelGoal(item.goal.id) },
                    )
                }
            }

            else -> EmptyState(
                title = stringResource(GoalsR.string.goals_empty_title),
                description = stringResource(GoalsR.string.goals_empty_body),
                icon = Icons.Default.Add,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
        }
    }

    if (dialogOpen) {
        NewGoalDialog(
            books = state.books,
            notificationsGranted = notificationsGranted,
            remindersExist = state.remindersExist,
            onCreate = { bookId, days, minutes, reminderMinutes, mask, dateIso, startDateIso ->
                viewModel.createGoal(
                    bookId = bookId,
                    targetDays = days,
                    minutesPerDay = minutes,
                    reminderTimeMinutes = reminderMinutes,
                    readingDaysMask = mask,
                    targetDateIso = dateIso,
                    startDateIso = startDateIso,
                )
                dialogOpen = false
            },
            onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded,
            onDismiss = { dialogOpen = false },
        )
    }
}

@Composable
internal fun GoalCard(
    item: GoalListItem,
    onOpen: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.bookTitle.ifBlank { "#" },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when {
                        item.pace.goalMet -> stringResource(GoalsR.string.goals_met)
                        item.pace.onPace -> stringResource(GoalsR.string.goals_on_track)
                        else -> stringResource(GoalsR.string.goals_behind)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (item.pace.onPace) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            val goalDays = item.pace.goalDays
            Text(
                text = stringResource(
                    GoalsR.string.goals_progress_format,
                    item.pace.achievedDays,
                    goalDays,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            LinearProgressIndicator(
                progress = {
                    if (goalDays > 0) (item.pace.achievedDays.toFloat() / goalDays).coerceIn(0f, 1f) else 0f
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                if (item.goal.status == GoalStatus.ACTIVE) {
                    TextButton(onClick = onCancel) {
                        Icon(Icons.Default.Delete, contentDescription = null)
                        Text(stringResource(GoalsR.string.goals_cancel))
                    }
                }
            }
        }
    }
}

/**
 * F12.1: reading-day selection now lives in [ReadingDaysPicker.kt] and is shared
 * with the goal-detail editor.
 *
 * RP-196: the start date is editable (default today). RP-207: every rule that
 * can block creation is [GoalEngine.draftError] — one verdict drives the
 * button, the reason line and the ViewModel's own guard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewGoalDialog(
    books: List<com.example.readflow.model.Book>,
    /** RP-198: hoisted so the system dialog's result is seen here too. */
    notificationsGranted: Boolean = notificationsPermissionGranted(),
    /** RP-198 / F12.3: the app's first reminder is the only opt-in that asks. */
    remindersExist: Boolean = false,
    onCreate: (
        bookId: String,
        days: Int,
        minutes: Int?,
        reminderMinutes: Int?,
        mask: Int,
        dateIso: String?,
        startDateIso: String?,
    ) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedBookId by remember { mutableStateOf<String?>(null) }
    var bookQuery by remember { mutableStateOf("") }
    var daysText by remember { mutableStateOf("") }
    var minutesText by remember { mutableStateOf("") }
    var reminderEnabled by remember { mutableStateOf(false) }
    // RP-198: the time is a picked value (minutes of day), never free text.
    var reminderMinutesOfDay by remember { mutableStateOf(DEFAULT_REMINDER_MINUTES) }
    var showTimePicker by remember { mutableStateOf(false) }
    // RP-198: explain-first flow — only the first-ever opt-in opens the step.
    var showReminderExplain by remember { mutableStateOf(false) }
    var permissionExplained by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // F12.1: reading days — chips per weekday, presets for common patterns.
    var readingDaysMask by remember { mutableStateOf(GoalEngine.MASK_EVERY_DAY) }
    // F12.2: finish-by-days vs finish-by-date.
    var goalMode by remember { mutableStateOf(GOAL_MODE_DAYS) }
    var dateMillis by remember { mutableStateOf<Long?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    // RP-196: editable start, defaulting to today ("I started this last week").
    var startDateMillis by remember {
        mutableStateOf(GoalEngine.today().toEpochDay() * MILLIS_PER_DAY)
    }
    var showStartDatePicker by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val days = daysText.toIntOrNull()
    // Only the date mode produces a date target — a leftover pick must not
    // override the typed day count after switching modes.
    val selectedDateIso: String? = if (goalMode == GOAL_MODE_DATE) {
        dateMillis?.let { java.time.LocalDate.ofEpochDay(it / MILLIS_PER_DAY).toString() }
    } else {
        null
    }
    val reminderMinutes = if (reminderEnabled) reminderMinutesOfDay else null
    val startDay = java.time.LocalDate.ofEpochDay(startDateMillis / MILLIS_PER_DAY)
    val startDateIso = startDay.toString()
    // RP-207: one pure verdict decides the button, the reason line and — in
    // GoalsViewModel.createGoal — whether the goal is committed at all.
    val draftError = GoalEngine.draftError(
        GoalEngine.GoalDraft(
            readingDaysMask = readingDaysMask,
            startDate = startDay,
            targetDays = if (goalMode == GOAL_MODE_DAYS) days else null,
            finishDate = selectedDateIso?.let { java.time.LocalDate.parse(it) },
            reminderEnabled = reminderEnabled,
            reminderMinutesOfDay = reminderMinutes,
        ),
    )
    // Nothing typed yet is not a complaint — the button just stays off.
    val targetEntered = if (goalMode == GOAL_MODE_DAYS) daysText.isNotBlank() else selectedDateIso != null
    val shownError = draftError.takeUnless {
        it == GoalEngine.DraftError.TARGET_NOT_POSITIVE && !targetEntered
    }
    val canCreate = selectedBookId != null && draftError == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(GoalsR.string.goals_dialog_title)) },
        text = {
            // RP-196: the wizard keeps growing (it now starts with a date) —
            // the body scrolls so nothing is clipped out of a small dialog.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                ) {
                    val selected = books.firstOrNull { it.id == selectedBookId }
                    OutlinedTextField(
                        value = selected?.title ?: bookQuery,
                        onValueChange = {
                            bookQuery = it
                            selectedBookId = null
                            expanded = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable),
                        label = { Text(stringResource(GoalsR.string.goals_dialog_book)) },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                        },
                        singleLine = true,
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                    ) {
                        books
                            .filter {
                                bookQuery.isBlank() ||
                                    it.title.contains(bookQuery, ignoreCase = true)
                            }
                            .forEach { book ->
                                DropdownMenuItem(
                                    text = { Text(book.title) },
                                    onClick = {
                                        selectedBookId = book.id
                                        bookQuery = book.title
                                        expanded = false
                                    },
                                )
                            }
                    }
                }
                // F12.2: two ways to set the finish line — a duration in days or a
                // concrete calendar date. The derived counterpart is always previewed
                // so the reader sees exactly what they commit to (pure GoalEngine math).
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = goalMode == GOAL_MODE_DAYS,
                        onClick = { goalMode = GOAL_MODE_DAYS },
                        label = { Text(stringResource(GoalsR.string.goal_mode_days)) },
                    )
                    FilterChip(
                        selected = goalMode == GOAL_MODE_DATE,
                        onClick = { goalMode = GOAL_MODE_DATE },
                        label = { Text(stringResource(GoalsR.string.goal_mode_date)) },
                    )
                }
                // RP-196: always visible — the finish previews are counted from
                // this day, not from "now".
                OutlinedTextField(
                    value = startDateIso,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(GoalsR.string.goal_start_date)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { showStartDatePicker = true }) {
                            Icon(
                                Icons.Default.DateRange,
                                contentDescription = stringResource(GoalsR.string.goal_pick_start_date),
                            )
                        }
                    },
                )
                if (goalMode == GOAL_MODE_DAYS) {
                    OutlinedTextField(
                        value = daysText,
                        onValueChange = { input -> daysText = input.filter(Char::isDigit).take(3) },
                        label = { Text(stringResource(GoalsR.string.goals_dialog_days)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        supportingText = {
                            val days = daysText.toIntOrNull()
                            if (days != null && days > 0) {
                                Text(
                                    stringResource(
                                        GoalsR.string.goal_finish_on,
                                        GoalEngine.finishByDate(startDay, days).toString(),
                                    ),
                                )
                            }
                        },
                    )
                } else {
                    OutlinedTextField(
                        value = selectedDateIso ?: "",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(GoalsR.string.goal_finish_by_date)) },
                        placeholder = { Text(stringResource(GoalsR.string.goal_finish_by_date_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            IconButton(onClick = { showDatePicker = true }) {
                                Icon(
                                    Icons.Default.DateRange,
                                    contentDescription = stringResource(GoalsR.string.goal_pick_date),
                                )
                            }
                        },
                    )
                }
                ReadingDaysPicker(
                    mask = readingDaysMask,
                    onChange = { readingDaysMask = it },
                )
                OutlinedTextField(
                    value = minutesText,
                    onValueChange = { input -> minutesText = input.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(GoalsR.string.goals_dialog_minutes)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(GoalsR.string.goals_dialog_reminder),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = reminderEnabled,
                        onCheckedChange = { enabled ->
                            reminderEnabled = enabled
                            // RP-198 / ADR-002: ask only at the app's FIRST
                            // reminder opt-in, and only after the explain step —
                            // never on every toggle.
                            if (enabled && !notificationsGranted && !remindersExist && !permissionExplained) {
                                showReminderExplain = true
                            } else if (!enabled) {
                                showReminderExplain = false
                            }
                        },
                        modifier = Modifier.testTag(REMINDER_SWITCH_TAG),
                    )
                }
                if (reminderEnabled) {
                    if (showReminderExplain) {
                        ReminderExplainRow(
                            onNotNow = {
                                permissionExplained = true
                                showReminderExplain = false
                            },
                            onContinue = {
                                permissionExplained = true
                                showReminderExplain = false
                                onRequestNotificationPermission()
                            },
                        )
                    } else if (!notificationsGranted) {
                        ReminderPermissionBanner(
                            onOpenSettings = { openNotificationSettings(context) },
                        )
                    }
                    OutlinedTextField(
                        value = reminderTimeLabel(reminderMinutesOfDay),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(GoalsR.string.goals_reminder_time)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            IconButton(onClick = { showTimePicker = true }) {
                                Icon(
                                    Icons.Default.Schedule,
                                    contentDescription = stringResource(GoalsR.string.goals_reminder_pick_time),
                                )
                            }
                        },
                    )
                }
                // RP-207: the reason the button is off, in one red line.
                if (shownError != null) {
                    Text(
                        text = stringResource(draftErrorText(shownError)),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
                Button(
                    enabled = canCreate,
                    onClick = {
                        val bookId = selectedBookId ?: return@Button
                        onCreate(
                            bookId,
                            days ?: 1,
                            minutesText.toIntOrNull(),
                            if (reminderEnabled) reminderMinutes else null,
                            readingDaysMask,
                            selectedDateIso,
                            startDateIso,
                        )
                    },
                ) {
                Text(stringResource(GoalsR.string.goals_dialog_create))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(stringResource(GoalsR.string.goals_dialog_cancel))
            }
        },
    )

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = dateMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    dateMillis = datePickerState.selectedDateMillis
                    showDatePicker = false
                }) {
                    Text(stringResource(GoalsR.string.goal_date_select))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(GoalsR.string.goals_dialog_cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showStartDatePicker) {
        val startDatePickerState = rememberDatePickerState(initialSelectedDateMillis = startDateMillis)
        DatePickerDialog(
            onDismissRequest = { showStartDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    startDateMillis = startDatePickerState.selectedDateMillis ?: startDateMillis
                    showStartDatePicker = false
                }) {
                    Text(stringResource(GoalsR.string.goal_date_select))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartDatePicker = false }) {
                    Text(stringResource(GoalsR.string.goals_dialog_cancel))
                }
            },
        ) {
            DatePicker(state = startDatePickerState)
        }
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = reminderMinutesOfDay / 60,
            initialMinute = reminderMinutesOfDay % 60,
            is24Hour = true,
        )
        TimePickerDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    reminderMinutesOfDay = timePickerState.hour * 60 + timePickerState.minute
                    showTimePicker = false
                }) {
                    Text(stringResource(GoalsR.string.goal_date_select))
                }
            },
            title = { Text(stringResource(GoalsR.string.goals_reminder_time)) },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text(stringResource(GoalsR.string.goals_dialog_cancel))
                }
            },
        ) {
            TimePicker(state = timePickerState)
        }
    }
}

/** RP-198: minutes of day → 24h label — ISO local time, locale-independent. */
private fun reminderTimeLabel(minutesOfDay: Int): String =
    java.time.LocalTime.of(minutesOfDay / 60, minutesOfDay % 60).toString()

/**
 * RP-198 / F12.3: the explain step — why we ask, shown before any system
 * prompt, non-blocking (the switch and Create stay usable either way).
 */
@Composable
internal fun ReminderExplainRow(onNotNow: () -> Unit, onContinue: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(GoalsR.string.goals_reminder_permission_explain),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(onClick = onNotNow) {
                Text(stringResource(GoalsR.string.goals_reminder_permission_not_now))
            }
            TextButton(onClick = onContinue) {
                Text(stringResource(GoalsR.string.goals_reminder_permission_continue))
            }
        }
    }
}

/**
 * RP-198 / F12.3: the denied banner — colour AND text (N7), non-blocking,
 * with a way out to the OS notification settings.
 */
@Composable
internal fun ReminderPermissionBanner(onOpenSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(GoalsR.string.goals_reminder_permission_banner),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(GoalsR.string.goals_reminder_permission_open_settings))
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ReminderExplainRowPreview() {
    ReadFlowTheme {
        ReminderExplainRow(onNotNow = {}, onContinue = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun ReminderPermissionBannerPreview() {
    ReadFlowTheme {
        ReminderPermissionBanner(onOpenSettings = {})
    }
}

/** RP-207: the one line that says what to change. */
private fun draftErrorText(error: GoalEngine.DraftError): Int = when (error) {
    GoalEngine.DraftError.NO_READING_DAYS -> GoalsR.string.goal_error_reading_days
    GoalEngine.DraftError.TARGET_NOT_POSITIVE -> GoalsR.string.goal_error_target_positive
    GoalEngine.DraftError.START_IN_FUTURE -> GoalsR.string.goal_error_start_future
    GoalEngine.DraftError.FINISH_IN_PAST -> GoalsR.string.goal_error_finish_past
    GoalEngine.DraftError.REMINDER_TIME_INVALID -> GoalsR.string.goal_error_reminder_time
}

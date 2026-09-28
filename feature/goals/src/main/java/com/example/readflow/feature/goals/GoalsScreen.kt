package com.example.readflow.feature.goals

import android.Manifest
import android.os.Build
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.ResultState
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.feature.goals.R as GoalsR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalsScreen(
    viewModel: GoalsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var dialogOpen by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> /* Reminders degrade honestly when denied (ADR-002). */ }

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
            onCreate = { bookId, days, minutes, reminderMinutes, mask ->
                viewModel.createGoal(bookId, days, minutes, reminderMinutes, mask)
                dialogOpen = false
            },
            onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded,
            onDismiss = { dialogOpen = false },
        )
    }
}

@Composable
private fun GoalCard(
    item: GoalListItem,
    onCancel: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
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
                if (item.goal.status.name == "ACTIVE") {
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
 * F12.1 reading-day selection: Mon–Sun filter chips + Every-day / Weekdays /
 * Weekends presets. Mask semantics shared with [GoalEngine.dayMatches].
 */
@Composable
private fun ReadingDaysPicker(
    mask: Int,
    onChange: (Int) -> Unit,
) {
    val dayLabels = listOf(
        GoalsR.string.goal_day_m to 0,
        GoalsR.string.goal_day_t to 1,
        GoalsR.string.goal_day_w to 2,
        GoalsR.string.goal_day_t2 to 3,
        GoalsR.string.goal_day_f to 4,
        GoalsR.string.goal_day_s to 5,
        GoalsR.string.goal_day_s2 to 6,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = mask == GoalEngine.MASK_EVERY_DAY,
                onClick = { onChange(GoalEngine.MASK_EVERY_DAY) },
                label = { Text(stringResource(GoalsR.string.goal_days_every)) },
            )
            FilterChip(
                selected = mask == GoalEngine.MASK_WEEKDAYS_MON_FRI,
                onClick = { onChange(GoalEngine.MASK_WEEKDAYS_MON_FRI) },
                label = { Text(stringResource(GoalsR.string.goal_days_weekdays)) },
            )
            FilterChip(
                selected = mask == GoalEngine.MASK_WEEKENDS,
                onClick = { onChange(GoalEngine.MASK_WEEKENDS) },
                label = { Text(stringResource(GoalsR.string.goal_days_weekends)) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            dayLabels.forEach { (labelRes, bit) ->
                val selected = (mask shr bit) and 1 == 1
                FilterChip(
                    selected = selected,
                    onClick = {
                        val updated = if (selected) mask and (1 shl bit).inv() else mask or (1 shl bit)
                        onChange(updated)
                    },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewGoalDialog(
    books: List<com.example.readflow.model.Book>,
    onCreate: (bookId: String, days: Int, minutes: Int?, reminderMinutes: Int?, mask: Int) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedBookId by remember { mutableStateOf<String?>(null) }
    var bookQuery by remember { mutableStateOf("") }
    var daysText by remember { mutableStateOf("") }
    var minutesText by remember { mutableStateOf("") }
    var reminderEnabled by remember { mutableStateOf(false) }
    var reminderHour by remember { mutableStateOf("20") }
    var reminderMinute by remember { mutableStateOf("00") }
    // F12.1: reading days — chips per weekday, presets for common patterns.
    var readingDaysMask by remember { mutableStateOf(GoalEngine.MASK_EVERY_DAY) }
    var expanded by remember { mutableStateOf(false) }
    val days = daysText.toIntOrNull()
    val canCreate = selectedBookId != null && days != null && days > 0
    val reminderMinutes = if (reminderEnabled) {
        val hour = reminderHour.toIntOrNull()?.coerceIn(0, 23)
        val minute = reminderMinute.toIntOrNull()?.coerceIn(0, 59)
        if (hour != null && minute != null) hour * 60 + minute else null
    } else {
        null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(GoalsR.string.goals_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                OutlinedTextField(
                    value = daysText,
                    onValueChange = { input -> daysText = input.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(GoalsR.string.goals_dialog_days)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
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
                            if (enabled) onRequestNotificationPermission()
                        },
                    )
                }
                if (reminderEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = reminderHour,
                            onValueChange = { input ->
                                reminderHour = input.filter(Char::isDigit).take(2)
                            },
                            label = { Text(stringResource(GoalsR.string.goals_reminder_hour)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = reminderMinute,
                            onValueChange = { input ->
                                reminderMinute = input.filter(Char::isDigit).take(2)
                            },
                            label = { Text(stringResource(GoalsR.string.goals_reminder_minute)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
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
                            days ?: return@Button,
                            minutesText.toIntOrNull(),
                            if (reminderEnabled) reminderMinutes else null,
                            readingDaysMask,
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
}

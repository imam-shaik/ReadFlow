package com.example.readflow.feature.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.DailyStat
import com.example.readflow.model.DashboardWindows
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.HeatCell
import com.example.readflow.model.StatWindow
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.ui.components.HeatMap
import com.example.readflow.ui.components.HeatMapDay
import com.example.readflow.ui.components.ProgressBarWithLabel
import com.example.readflow.ui.components.StatCard
import com.example.readflow.ui.theme.ReadFlowTheme
import com.example.readflow.feature.goals.R as GoalsR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    viewModel: GoalsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        topBar = { TopAppBar(title = { Text(stringResource(GoalsR.string.stats_title)) }) },
    ) { padding ->
        StatsContent(state.stats, Modifier.padding(padding))
    }
}

/**
 * RP-193 (F10 dashboard): streak current/longest, today/week/month/all-time
 * windows, per-book stats, calendar heat-map and the trailing-7-day bars —
 * extracted from [StatsScreen] so the panel is testable without Hilt.
 */
@Composable
internal fun StatsContent(
    stats: StatsUiState,
    modifier: Modifier = Modifier,
) {
    if (stats.recent.isEmpty() && stats.streakDays == 0) {
        EmptyState(
            title = stringResource(GoalsR.string.stats_empty_title),
            description = stringResource(GoalsR.string.stats_empty_body),
            icon = Icons.Default.BarChart,
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                title = stringResource(GoalsR.string.stats_streak_title),
                value = pluralStringResource(GoalsR.plurals.stats_days, stats.streakDays, stats.streakDays),
                modifier = Modifier.weight(1f),
            )
            StatCard(
                title = stringResource(GoalsR.string.stats_longest_title),
                value = pluralStringResource(GoalsR.plurals.stats_days, stats.streakLongest, stats.streakLongest),
                modifier = Modifier.weight(1f),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WindowCard(
                title = stringResource(GoalsR.string.stats_window_today),
                window = stats.windows.today,
                modifier = Modifier.weight(1f),
            )
            WindowCard(
                title = stringResource(GoalsR.string.stats_window_week),
                window = stats.windows.week,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WindowCard(
                title = stringResource(GoalsR.string.stats_window_month),
                window = stats.windows.month,
                modifier = Modifier.weight(1f),
            )
            WindowCard(
                title = stringResource(GoalsR.string.stats_window_all),
                window = stats.windows.allTime,
                modifier = Modifier.weight(1f),
            )
        }

        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = pluralStringResource(
                        GoalsR.plurals.stats_heat_title,
                        GoalsViewModel.HEAT_WEEKS,
                        GoalsViewModel.HEAT_WEEKS,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                HeatMap(
                    days = stats.heatCells.map { HeatMapDay(label = it.localDate, intensity = it.intensity) },
                    contentDescriptionText = pluralStringResource(
                        GoalsR.plurals.stats_heat_description,
                        GoalsViewModel.HEAT_WEEKS,
                        GoalsViewModel.HEAT_WEEKS,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (stats.perBook.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(GoalsR.string.stats_per_book_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    stats.perBook.forEach { book -> BookStatsRow(book) }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(GoalsR.string.stats_window_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (stats.recent.isEmpty()) {
                    Text(
                        text = stringResource(GoalsR.string.stats_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    stats.recent.forEach { stat -> DayBarRow(stat) }
                }
            }
        }
    }
}

@Composable
private fun WindowCard(
    title: String,
    window: StatWindow,
    modifier: Modifier = Modifier,
) {
    Card(modifier) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = stringResource(
                    GoalsR.string.stats_window_value_format,
                    window.minutes,
                    window.pages,
                    window.words,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookStatsRow(book: BookStatsUi) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
        )
        if (book.totalPages > 0) {
            ProgressBarWithLabel(
                fraction = book.progressFraction,
                label = stringResource(GoalsR.string.stats_book_pages_format, book.currentPage, book.totalPages),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            text = stringResource(GoalsR.string.stats_window_value_format, book.minutes, book.pages, book.words),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            book.avgWpm?.let { wpm ->
                Text(
                    text = stringResource(GoalsR.string.stats_book_wpm_format, wpm),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = pluralStringResource(GoalsR.plurals.stats_book_sessions, book.sessions, book.sessions),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DayBarRow(stat: DailyStat) {
    val minutes = (stat.activeMs / GoalEngine.MS_PER_MINUTE).toInt()
    val maxScale = GoalEngine.DEFAULT_QUALIFYING_MINUTES
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stat.localDate, style = MaterialTheme.typography.labelSmall)
            Text(
                text = stringResource(GoalsR.string.stats_day_minutes, minutes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.fillMaxWidth()) {
            LinearProgressIndicator(
                progress = { (minutes.toFloat() / maxScale).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
            )
        }
    }
}

@Preview(name = "Stats dashboard", showBackground = true)
@Composable
private fun StatsContentPreview() {
    ReadFlowTheme {
        StatsContent(
            stats = StatsUiState(
                streakDays = 5,
                streakLongest = 12,
                windows = DashboardWindows(
                    today = StatWindow(32, 4, 900),
                    week = StatWindow(140, 22, 4100),
                    month = StatWindow(480, 70, 14200),
                    allTime = StatWindow(2400, 310, 72000),
                ),
                heatCells = List(10) { HeatCell(localDate = "2026-10-0$it", intensity = it / 9f) },
                recent = listOf(
                    DailyStat("2026-10-05", 6 * 60_000L, 8, 1900, 2, true),
                    DailyStat("2026-10-06", 12 * 60_000L, 14, 3400, 3, true),
                    DailyStat("2026-10-07", 32 * 60_000L, 4, 900, 1, true),
                ),
                perBook = listOf(
                    BookStatsUi(
                        bookId = "b1",
                        title = "Atomic Habits",
                        progressFraction = 0.42f,
                        currentPage = 107,
                        totalPages = 254,
                        minutes = 45,
                        pages = 22,
                        words = 11000,
                        avgWpm = 230,
                        sessions = 3,
                    ),
                ),
            ),
        )
    }
}

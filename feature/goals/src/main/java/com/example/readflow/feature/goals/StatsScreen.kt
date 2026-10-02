package com.example.readflow.feature.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.model.DailyStat
import com.example.readflow.ui.components.EmptyState
import com.example.readflow.feature.goals.R as GoalsR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    viewModel: GoalsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val stats = state.stats

    Scaffold(
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        topBar = { TopAppBar(title = { Text(stringResource(GoalsR.string.stats_title)) }) },
    ) { padding ->
        if (stats.recent.isEmpty() && stats.streakDays == 0) {
            EmptyState(
                title = stringResource(GoalsR.string.stats_empty_title),
                description = stringResource(GoalsR.string.stats_empty_body),
                icon = Icons.Default.BarChart,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(GoalsR.string.stats_streak_format, stats.streakDays),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(GoalsR.string.stats_today_format, stats.todayMinutes),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        stats.recent.forEach { stat ->
                            DayBarRow(stat)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayBarRow(stat: DailyStat) {
    val minutes = (stat.activeMs / com.example.readflow.model.GoalEngine.MS_PER_MINUTE).toInt()
    val maxScale = com.example.readflow.model.GoalEngine.DEFAULT_QUALIFYING_MINUTES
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

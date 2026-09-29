package com.example.readflow.feature.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import com.example.readflow.model.GoalEngine
import com.example.readflow.feature.goals.R as GoalsR

/**
 * F12.1 reading-day selection: Mon–Sun filter chips + Every-day / Weekdays /
 * Weekends presets. Mask semantics shared with [GoalEngine.dayMatches].
 * Shared by the goal wizard and the goal-detail editor.
 */
@Composable
internal fun ReadingDaysPicker(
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

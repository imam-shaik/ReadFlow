package com.example.readflow.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/** Design-system sizes (rule 13: named constants). */
private object ProgressSpec {
    val RING_SIZE = 64.dp
    val RING_STROKE = 6.dp
    val HEAT_CELL = 16.dp
    val HEAT_SPACING = 2.dp
    val HEAT_CORNER = 3.dp
}

/**
 * Linear progress with its canonical label (spec §7.1, F6). The label doubles as
 * the accessibility state description so TalkBack reads "42 %, 107 of 254 pages".
 */
@Composable
fun ProgressBarWithLabel(
    fraction: Float,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = label
        },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Circular goal-progress ring (spec §7.1 GoalRing; F12.2). Shows the fraction filled
 * with the centre [label]; announces "label, fraction percent" to TalkBack.
 */
@Composable
fun GoalRing(
    fraction: Float,
    label: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val a11y = "$label, ${(clamped * 100).toInt()} percent"
    Box(
        modifier = modifier
            .size(ProgressSpec.RING_SIZE)
            .semantics { contentDescription = a11y },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(ProgressSpec.RING_SIZE)) {
            val stroke = ProgressSpec.RING_STROKE.toPx()
            val inset = stroke / 2
            val diameter = size.minDimension - stroke
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(diameter, diameter),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * clamped,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(diameter, diameter),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Stat card (spec §7.1 StatCard; F10 dashboard tiles). */
@Composable
fun StatCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.semantics(mergeDescendants = true) {
        contentDescription = "$title: $value"
    }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One heat-map cell value (F10 calendar): [intensity] 0..1 drives colour alpha. */
data class HeatMapDay(
    val label: String,
    val intensity: Float,
)

/**
 * Calendar heat-map (spec §7.1 HeatMap; F10). Renders [days] left-to-right, top-to-
 * bottom in 7 rows (week-days) — colour-independent because [HeatMapDay.label] is
 * exposed as state description; empty days are drawn hollow.
 */
@Composable
fun HeatMap(
    days: List<HeatMapDay>,
    contentDescriptionText: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val cell = ProgressSpec.HEAT_CELL
    val spacing = ProgressSpec.HEAT_SPACING
    val rows = (days.size + HeatMapColumns - 1) / HeatMapColumns
    // RP-193: the Canvas has no intrinsic size — give it the exact box the
    // grid needs, or callers inherit a 0-height (invisible) heat map.
    val gridHeight = (((cell + spacing) * rows) - spacing).coerceAtLeast(0.dp)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(gridHeight)
            .semantics { contentDescription = contentDescriptionText },
    ) {
        val cellPx = cell.toPx()
        val gapPx = spacing.toPx()
        days.forEachIndexed { index, day ->
            val col = index % HeatMapColumns
            val row = index / HeatMapColumns
            val topLeft = Offset(
                x = col * (cellPx + gapPx),
                y = row * (cellPx + gapPx),
            )
            val intensity = day.intensity.coerceIn(0f, 1f)
            if (intensity <= 0f) {
                drawRoundRect(
                    color = color.copy(alpha = 0.12f),
                    topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(cellPx, cellPx),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                        ProgressSpec.HEAT_CORNER.toPx(),
                    ),
                )
            } else {
                drawRoundRect(
                    color = color.copy(alpha = 0.25f + 0.75f * intensity),
                    topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(cellPx, cellPx),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                        ProgressSpec.HEAT_CORNER.toPx(),
                    ),
                )
            }
        }
        // RP-175: no `check(rows >= 1)` here — an empty range (new account,
        // cleared history) is legitimate and the grid simply draws nothing;
        // gridHeight above already coerces to 0.dp for it.
    }
}

private const val HeatMapColumns = 7

@Preview(name = "Progress bar with label")
@Composable
private fun ProgressBarPreview() {
    ReadFlowTheme {
        ProgressBarWithLabel(
            fraction = 0.42f,
            label = "Page 107 of 254 · 42 % · 147 left",
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(name = "Goal ring")
@Composable
private fun GoalRingPreview() {
    ReadFlowTheme {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GoalRing(fraction = 0.7f, label = "70 %")
            GoalRing(fraction = 1f, label = "Done")
        }
    }
}

@Preview(name = "Stat cards")
@Composable
private fun StatCardPreview() {
    ReadFlowTheme {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(title = "Today", value = "32 min")
            StatCard(title = "Streak", value = "5 days")
        }
    }
}

@Preview(name = "Heat map")
@Composable
private fun HeatMapPreview() {
    ReadFlowTheme {
        HeatMap(
            days = List(28) { HeatMapDay(label = "day $it", intensity = (it % 5) / 4f) },
            contentDescriptionText = "Reading activity, last 4 weeks",
            modifier = Modifier.padding(16.dp),
        )
    }
}

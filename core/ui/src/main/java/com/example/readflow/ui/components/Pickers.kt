package com.example.readflow.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/** Colour-picker sizes (rule 13). */
private object PickerSpec {
    val SWATCH = 40.dp
    val SWATCH_SPACING = 12.dp
    val TOUCH_TARGET = 48.dp
}

/**
 * Highlight colour picker (spec F9.2): the 5 canonical highlight colours. Selection
 * is announced as "selected" state and the colour name is exposed (N7 — never
 * colour-only UI); touch targets are ≥48 dp.
 */
@Composable
fun ColourPicker(
    colors: List<Color>,
    colorNames: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(PickerSpec.SWATCH_SPACING),
    ) {
        colors.forEachIndexed { index, color ->
            val name = colorNames.getOrElse(index) { "Colour ${index + 1}" }
            Box(
                Modifier
                    .size(PickerSpec.TOUCH_TARGET)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(index) }
                    .semantics {
                        contentDescription = name
                        selected = index == selectedIndex
                        // RP-186 (N7): a tappable, stateful swatch with no role
                        // reads as plain text to TalkBack — same contract the
                        // reader's ink chips got in RP-141.
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(PickerSpec.SWATCH)
                        .background(color, CircleShape),
                )
            }
        }
    }
}

/**
 * Scrubber with preview (spec F7/F9.1): drag shows [preview] content above the
 * track; value commits on release only (onValueChange updates local drag state,
 * onValueChangeFinished commits). Falls back to direct assignment when [preview]
 * is null.
 */
@Composable
fun ScrubberWithPreview(
    fraction: Float,
    onCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
    preview: (@Composable (Float) -> Unit)? = null,
) {
    var dragValue by remember { mutableFloatStateOf(fraction) }
    var dragging by remember { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        if (dragging && preview != null) {
            preview(dragValue.coerceIn(0f, 1f))
        }
        Slider(
            value = if (dragging) dragValue else fraction,
            onValueChange = {
                dragValue = it
                dragging = true
            },
            onValueChangeFinished = {
                onCommit(dragValue.coerceIn(0f, 1f))
                dragging = false
            },
        )
    }
}

@Preview(name = "Colour picker", showBackground = true)
@Composable
private fun ColourPickerPreview() {
    ReadFlowTheme {
        ColourPicker(
            colors = listOf(
                Color(0xFFFFD54F),
                Color(0xFF64B5F6),
                Color(0xFF81C784),
                Color(0xFFBA68C8),
                Color(0xFFE57373),
            ),
            colorNames = listOf("Yellow", "Blue", "Green", "Purple", "Red"),
            selectedIndex = 0,
            onSelect = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Preview(name = "Scrubber with preview", showBackground = true)
@Composable
private fun ScrubberPreview() {
    ReadFlowTheme {
        ScrubberWithPreview(
            fraction = 0.4f,
            onCommit = {},
            preview = { f ->
                Surface(tonalElevation = 2.dp) {
                    Text(
                        text = "Page ${(f * 254).toInt() + 1} of 254",
                        modifier = Modifier.padding(12.dp),
                    )
                }
            },
            modifier = Modifier.padding(16.dp),
        )
    }
}

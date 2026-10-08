package com.example.readflow.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/**
 * One annotation list row (spec §7.1 AnnotationRow; F9.1). Primitives keep the
 * component decoupled from the data model; the feature layer maps entities —
 * including the optional colour name, capture preview and trailing action
 * (RP-173: the annotation centre's delete chip arrives through [trailing], kept
 * OUTSIDE the merged surface so its test tag and click action stay standalone).
 *
 * The merged label reads like the spec sample: "Highlight 3, yellow, page 24,
 * {quote}, note: {note}" — colour never alone (N7).
 */
@Composable
fun AnnotationRow(
    displayNumber: Int,
    typeIcon: ImageVector,
    typeLabel: String,
    quote: String?,
    notePreview: String?,
    metaLabel: String,
    modifier: Modifier = Modifier,
    numberText: String = displayNumber.toString(),
    dotColor: Color? = null,
    dotColorName: String? = null,
    typeText: String? = null,
    mediaContent: (@Composable () -> Unit)? = null,
    mediaDescription: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    // Colour-independent indicator (N7): icon + text always accompany the dot;
    // the colour name lands in the merged label so TalkBack hears it once.
    val a11y = buildString {
        append("$typeLabel $displayNumber")
        dotColorName?.let { append(", $it") }
        append(", $metaLabel")
        quote?.let { append(", $it") }
        notePreview?.let { append(", note: $it") }
        // RP-188: the merged surface swallows child semantics, so an image
        // attachment must be named here or TalkBack never hears it.
        mediaDescription?.let { append(", $it") }
    }
    Row(modifier = modifier, verticalAlignment = Alignment.Top) {
        Surface(
            tonalElevation = 1.dp,
            shape = MaterialTheme.shapes.medium,
            onClick = onClick ?: {},
            enabled = onClick != null,
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) { contentDescription = a11y },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Number badge + colour dot (dot described in the merged label).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (dotColor != null) {
                        Box(
                            Modifier
                                .size(DotSize)
                                .background(dotColor, CircleShape),
                        )
                    }
                    Text(
                        text = numberText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Icon(
                    imageVector = typeIcon,
                    contentDescription = null, // type announced via a11y string above
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.weight(1f)) {
                    if (!quote.isNullOrBlank()) {
                        Text(
                            text = quote,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (!notePreview.isNullOrBlank()) {
                        Text(
                            text = notePreview,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    mediaContent?.invoke()
                    Text(
                        text = metaLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (typeText != null) {
                        Text(
                            text = typeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        // RP-173: trailing slot stays outside the merged surface so its own
        // semantics (test tag, click) are not swallowed by the row label.
        trailing?.invoke()
    }
}

private val DotSize = 10.dp

@Preview(name = "Annotation rows", showBackground = true)
@Composable
private fun AnnotationRowPreview() {
    ReadFlowTheme {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnnotationRow(
                displayNumber = 1,
                numberText = "#1",
                typeIcon = Icons.Default.FormatColorFill,
                typeLabel = "Highlight",
                quote = "You do not rise to the level of your goals.",
                notePreview = "Great chapter opener",
                metaLabel = "Page 24 · 12 May",
                dotColor = Color(0xFFFFD54F),
                dotColorName = "yellow",
                typeText = "Highlight",
                onClick = {},
            )
            AnnotationRow(
                displayNumber = 2,
                numberText = "#2",
                typeIcon = Icons.Default.Bookmark,
                typeLabel = "Bookmark",
                quote = null,
                notePreview = null,
                metaLabel = "Chapter 4 · 13 May",
                typeText = "Bookmark",
                trailing = { Box(Modifier.size(24.dp)) }, // delete-chip slot
            )
        }
    }
}

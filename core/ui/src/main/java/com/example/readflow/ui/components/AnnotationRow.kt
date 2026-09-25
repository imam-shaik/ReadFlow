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
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Notes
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/** One annotation list row (spec §7.1 AnnotationRow; F9.1). Primitives keep the
 *  component decoupled from the data model; the feature layer maps entities. */
@Composable
fun AnnotationRow(
    displayNumber: Int,
    typeIcon: ImageVector,
    typeLabel: String,
    quote: String?,
    notePreview: String?,
    metaLabel: String,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    // Colour-independent indicator (N7): icon + text always accompany the dot.
    val a11y = "$typeLabel $displayNumber, $metaLabel" +
        (quote?.let { ", $it" } ?: "") +
        (notePreview?.let { ", note: $it" } ?: "")
    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.medium,
        onClick = onClick ?: {},
        enabled = onClick != null,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = a11y },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$displayNumber",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (dotColor != null) {
                    Box(
                        Modifier
                            .padding(top = 4.dp)
                            .size(DotSize)
                            .background(dotColor, CircleShape),
                    )
                }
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
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!notePreview.isNullOrBlank()) {
                    Text(
                        text = notePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = metaLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
                typeIcon = Icons.Default.FormatColorFill,
                typeLabel = "Highlight",
                quote = "You do not rise to the level of your goals.",
                notePreview = "Great chapter opener",
                metaLabel = "Page 24 · 12 May",
                dotColor = Color(0xFFFFD54F),
                onClick = {},
            )
            AnnotationRow(
                displayNumber = 2,
                typeIcon = Icons.Default.Bookmark,
                typeLabel = "Bookmark",
                quote = null,
                notePreview = null,
                metaLabel = "Chapter 4 · 13 May",
                onClick = {},
            )
        }
    }
}

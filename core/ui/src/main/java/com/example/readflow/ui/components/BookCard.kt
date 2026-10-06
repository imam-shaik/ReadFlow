package com.example.readflow.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/**
 * Book card (spec §7.1 component library; F1.5). Cover is a composable slot so
 * callers own image loading (Coil stays out of :core:ui). Progress row shows the
 * canonical `n / N pages · 42 % · 147 left` label (F6).
 *
 * [a11yLabel] lets a caller with a purpose-based label (e.g. "Continue reading
 * {title}") keep it as the card's TalkBack name (N107) instead of the
 * descriptive default built from title/author/progress.
 */
@Composable
fun BookCard(
    title: String,
    author: String?,
    formatLabel: String,
    progressLabel: String?,
    cover: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    a11yLabel: String? = null,
) {
    val cardLabel = a11yLabel ?: buildString {
        append(title)
        author?.let { append(", $it") }
        progressLabel?.let { append(". $it") }
    }
    Card(
        onClick = onClick,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = cardLabel },
    ) {
        Column(Modifier.padding(12.dp)) {
            cover()
            Spacer(Modifier.height(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!author.isNullOrBlank()) {
                Text(
                    text = author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FormatChip(formatLabel)
            }
            if (progressLabel != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = progressLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** Format badge (PDF/EPUB/DOCX/DOC) — colour-independent, text-based (N7). */
@Composable
fun FormatChip(label: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(ChipCornerRadiusDp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** Design-system corner token for small badges (§7.1 radii set 8/12/20/28). */
private val ChipCornerRadiusDp = 8.dp

@Preview(name = "BookCard — light")
@Composable
private fun BookCardPreviewLight() {
    ReadFlowTheme(darkTheme = false) {
        BookCard(
            title = "Atomic Habits",
            author = "James Clear",
            formatLabel = "EPUB",
            progressLabel = "107 / 254 pages · 42 % · 147 left",
            cover = {
                Box(CoverPreviewSize) // placeholder cover block
            },
            onClick = {},
        )
    }
}

@Preview(name = "BookCard — dark")
@Composable
private fun BookCardPreviewDark() {
    ReadFlowTheme(darkTheme = true) {
        BookCard(
            title = "The Pragmatic Programmer",
            author = null,
            formatLabel = "PDF",
            progressLabel = null,
            cover = {
                Box(CoverPreviewSize) // placeholder cover block
            },
            onClick = {},
        )
    }
}

private val CoverPreviewSize = Modifier
    .fillMaxWidth()
    .height(120.dp)

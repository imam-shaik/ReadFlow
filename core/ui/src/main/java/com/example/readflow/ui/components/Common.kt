package com.example.readflow.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.ui.theme.ReadFlowTheme

/**
 * Empty/error state component (spec §7.1) with purpose-based label (Design §107).
 *
 * RP-186: the label used to be an extra `semantics { contentDescription }`
 * on this column, which does not merge descendants — TalkBack focused that
 * CD node ("title. description") and then the title and description [Text]s
 * again, announcing the same words three times. The texts themselves are
 * the label now: each is read exactly once, and the action slot keeps its
 * own semantics (the reader's password field lives there).
 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action?.invoke()
    }
}

@Preview(name = "Empty state", showBackground = true)
@Composable
private fun EmptyStatePreview() {
    ReadFlowTheme {
        EmptyState(
            title = "No books yet",
            description = "Import a PDF, EPUB, DOC or DOCX.",
            icon = Icons.Default.Info,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Preview(name = "Empty state with action", showBackground = true)
@Composable
private fun EmptyStateWithActionPreview() {
    ReadFlowTheme {
        EmptyState(
            title = "No matches",
            description = "Try a different title, author or filter.",
            icon = Icons.Default.Info,
            modifier = Modifier.fillMaxWidth(),
            action = { Button(onClick = {}) { Text("Clear search & filters") } },
        )
    }
}

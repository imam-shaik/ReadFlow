package com.example.readflow.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.example.readflow.ui.theme.ReadFlowTheme

/**
 * Destructive-action confirm dialog (edgecase §129; F1.6, F9.6). Destructive
 * confirmations always require an explicit tap — never a swipe-only flow.
 */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String,
    destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            Button(onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

/**
 * Undo snackbar (spec §7.1 UndoSnackbar; F9.6). Hosts show it via
 * `snackbarHostState.showSnackbar(message, actionLabel, SnackbarDuration.Long)` —
 * `SnackbarDuration.Long` is 10 s, matching `Motion.UNDO_SNACKBAR_MS`.
 * Messages without an action label (e.g. export confirmations) render the
 * plain body, exactly like Material's default host.
 */
@Composable
fun UndoSnackbar(
    data: SnackbarData,
    modifier: Modifier = Modifier,
) {
    val actionLabel = data.visuals.actionLabel
    Snackbar(
        modifier = modifier,
        action = if (actionLabel != null) {
            {
                TextButton(onClick = { data.performAction() }) {
                    Text(actionLabel)
                }
            }
        } else {
            null
        },
    ) { Text(data.visuals.message) }
}

/** Convenience matching the 10-second undo window (F9.6). */
suspend fun SnackbarHostState.showUndoSnackbar(message: String, actionLabel: String) =
    showSnackbar(message = message, actionLabel = actionLabel, duration = SnackbarDuration.Long)

@Preview(name = "Confirm dialog (destructive)", showBackground = true)
@Composable
private fun ConfirmDialogPreview() {
    ReadFlowTheme {
        ConfirmDialog(
            title = "Remove book?",
            body = "Remove from ReadFlow. Your original file is not affected.",
            confirmLabel = "Remove",
            onConfirm = {},
            onDismiss = {},
            dismissLabel = "Cancel",
        )
    }
}

@Preview(name = "Undo snackbar (with action)", showBackground = true)
@Composable
private fun UndoSnackbarPreview() {
    ReadFlowTheme {
        UndoSnackbar(
            data = object : SnackbarData {
                override val visuals = object : SnackbarVisuals {
                    override val message = "Book removed"
                    override val actionLabel = "Undo"
                    override val withDismissAction = false
                    override val duration = SnackbarDuration.Long
                }

                override fun performAction() = Unit
                override fun dismiss() = Unit
            },
        )
    }
}

package com.example.readflow.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

/**
 * RP-136 (F7/F8 predictive back): back must close the reader's local overlay
 * layers first instead of popping the whole screen.
 *
 * The floating overlays this covers - the persisted-mark mini-menu, the PDF
 * word-selection toolbar and the selection action bar, plus an active
 * ink/capture tool - are plain composed surfaces with no back handling of
 * their own, so without this handler one back press destroyed the reader's
 * place. Dialogs (`AlertDialog`) and sheets (`ModalBottomSheet`) already
 * register their own back callbacks above this one (dispatcher is LIFO) and
 * are therefore dismissed first by themselves.
 *
 * With no layer open the handler stays disabled and navigation's
 * predictive-back callback (`enableOnBackInvokedCallback`, RP-136 manifest)
 * animates the pop as usual.
 *
 * Dismiss priority when several layers read as open: mark menu, then word
 * toolbar, then action bar, then the capture tool - the same top-to-bottom
 * order they are drawn in.
 */
@Composable
internal fun ReaderBackHandler(
    markMenuOpen: Boolean,
    wordSelectionOpen: Boolean,
    actionBarOpen: Boolean,
    captureToolActive: Boolean,
    onDismissMarkMenu: () -> Unit,
    onDismissWordSelection: () -> Unit,
    onDismissActionBar: () -> Unit,
    onDismissCaptureTool: () -> Unit,
) {
    val layerOpen = markMenuOpen || wordSelectionOpen || actionBarOpen || captureToolActive
    BackHandler(enabled = layerOpen) {
        when {
            markMenuOpen -> onDismissMarkMenu()
            wordSelectionOpen -> onDismissWordSelection()
            actionBarOpen -> onDismissActionBar()
            else -> onDismissCaptureTool()
        }
    }
}

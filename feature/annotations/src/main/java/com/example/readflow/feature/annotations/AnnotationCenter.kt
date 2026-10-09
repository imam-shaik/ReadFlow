package com.example.readflow.feature.annotations

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/** Test tag for the compact (phone) presentation — a modal bottom sheet. */
const val ANNOTATION_SHEET_TAG = "annotation_center_sheet"

/** Test tag for the wide (≥600 dp) presentation — a docked side pane. */
const val ANNOTATION_PANE_TAG = "annotation_center_pane"

/**
 * F9.1 (spec 310): below this window width the Annotation Center is a modal
 * bottom sheet; at or above it the center docks beside the reader. 600 dp is
 * the spec's compact/expanded breakpoint (BUILD_PLAN 420), matched by the
 * reader's own two-page-spread threshold.
 */
private const val PANE_MIN_WIDTH_DP = 600

/** Width of the docked side pane; the reader keeps the rest of the window. */
internal const val PANE_WIDTH_DP = 360

/**
 * Cap on the modal sheet's height. The sheet's own content is a
 * fill-max-size scaffold, so without a cap it would rise over the whole
 * window and hide the reader it is supposed to sit on top of.
 */
private const val SHEET_MAX_HEIGHT_DP = 560

/**
 * RP-152 (F9.1): the Annotation Center is no longer a navigation
 * destination of its own — it presents itself over or beside the reader,
 * chosen from the live window width.
 *
 * The center is a *slot* rather than a view model: [center] receives the
 * two callbacks it needs (close, jump) so this host owns only layout, which
 * is what the adaptive contract is about. [content] is the screen the center
 * presents itself over/beside — the reader in production.
 *
 * Compact: [content] fills the window and [center] opens as a modal bottom
 * sheet. A jump dismisses the sheet first, because the sheet covers the very
 * anchor it jumps to. Wide: [content] and the docked pane share one row, so
 * a jump is already visible next to the pane and the pane stays open.
 *
 * @param visible whether the center is currently presented.
 * @param onClose requested dismissal (scrim tap, back press, close button).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnotationCenterHost(
    visible: Boolean,
    onClose: () -> Unit,
    onJumpToAnnotation: (annotationId: String) -> Unit,
    modifier: Modifier = Modifier,
    center: @Composable (onClose: () -> Unit, onJumpToAnnotation: (String) -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        if (maxWidth >= PANE_MIN_WIDTH_DP.dp) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
                if (visible) {
                    Surface(
                        modifier = Modifier
                            .width(PANE_WIDTH_DP.dp)
                            .fillMaxHeight()
                            .testTag(ANNOTATION_PANE_TAG),
                    ) {
                        center(onClose, onJumpToAnnotation)
                    }
                }
            }
        } else {
            Box(Modifier.fillMaxSize()) { content() }
            if (visible) {
                ModalBottomSheet(
                    onDismissRequest = onClose,
                    modifier = Modifier.testTag(ANNOTATION_SHEET_TAG),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = SHEET_MAX_HEIGHT_DP.dp),
                    ) {
                        center(
                            onClose,
                            { annotationId ->
                                onJumpToAnnotation(annotationId)
                                onClose()
                            },
                        )
                    }
                }
            }
        }
    }
}

// ---- RP-177 previews (Rule 8) ---------------------------------------------

@Preview(showBackground = true, widthDp = 399, heightDp = 844)
@Composable
private fun AnnotationCenterSheetPreview() {
    MaterialTheme {
        AnnotationCenterHost(
            visible = true,
            onClose = {},
            onJumpToAnnotation = {},
            center = { _, _ -> Text("Annotations") },
            content = { Text("Reader") },
        )
    }
}

@Preview(showBackground = true, widthDp = 1024, heightDp = 768)
@Composable
private fun AnnotationCenterPanePreview() {
    MaterialTheme {
        AnnotationCenterHost(
            visible = true,
            onClose = {},
            onJumpToAnnotation = {},
            center = { _, _ -> Text("Annotations") },
            content = { Text("Reader") },
        )
    }
}

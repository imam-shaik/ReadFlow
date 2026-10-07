package com.example.readflow.feature.reader

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * RP-139 (F8): swipe page turn for the paged reading surface. F8 pairs
 * "swipe left/right in paged mode" with "vertical scroll in continuous mode";
 * the PDF reader is the paged surface (one page at a time, scrolled within
 * the page), so a horizontal drag turns the page while the vertical scroll
 * below keeps handling the in-page scroll. Reflowable content is toolkit-
 * owned (N6) and stays with the engine.
 */

/**
 * F8: a deliberate horizontal drag of at least this distance turns the page;
 * shorter drags are scroll noise and touch slop, never a turn.
 */
internal const val SWIPE_TURN_MIN_DISTANCE_DP = 48f

/** Direction a completed swipe maps to; null from [swipeTurn] means no turn. */
internal enum class SwipeTurn { PREVIOUS, NEXT }

/**
 * Pure decision: the accumulated horizontal drag in pixels (positive = finger
 * travelling right) turns the page once its magnitude reaches
 * [minDistancePx]. Finger left advances (NEXT), finger right goes back
 * (PREVIOUS) - the direction the content is being dragged.
 */
internal fun swipeTurn(totalDragPx: Float, minDistancePx: Float): SwipeTurn? = when {
    totalDragPx <= -minDistancePx -> SwipeTurn.NEXT
    totalDragPx >= minDistancePx -> SwipeTurn.PREVIOUS
    else -> null
}

/**
 * Horizontal swipe -> page turn, for the reader's zone row. The detector
 * lives on that row (inside the scrollable content, after the
 * `systemGestures` inset padding) so the existing arbitration is preserved:
 *
 * - a vertical drag is never consumed here and bubbles up to the page's own
 *   `verticalScroll`, which cancels this detector through event consumption;
 * - the zones' tap/long-press detectors below fire on up/timeout without
 *   horizontal movement, so taps and long-presses still win - a consumed
 *   horizontal move cancels them instead, so a swipe is never also a tap;
 * - a pinch is claimed by the page's `transformable` (zoom change consumes
 *   the stream) before this horizontal detector can accumulate;
 * - drags starting inside the system-gesture strips never reach the node
 *   (the row's inset padding bounds it), so back-swipe keeps priority.
 *
 * The detector is disabled while the page is magnified: horizontal drags pan
 * the zoomed page then. Callbacks are captured when the detector (re)starts -
 * the keys are the enabled flag and the threshold, both stable per gesture
 * context - matching the zone `pointerInput(page)` pattern beside it.
 */
internal fun Modifier.pdfSwipeTurn(
    enabled: Boolean,
    minDistancePx: Float,
    onTurn: (SwipeTurn) -> Unit,
): Modifier = pointerInput(enabled, minDistancePx) {
    if (!enabled) return@pointerInput
    var totalDragPx = 0f
    detectHorizontalDragGestures(
        onDragStart = { totalDragPx = 0f },
        onHorizontalDrag = { _, dragAmount -> totalDragPx += dragAmount },
        onDragEnd = { swipeTurn(totalDragPx, minDistancePx)?.let(onTurn) },
        onDragCancel = { totalDragPx = 0f },
    )
}

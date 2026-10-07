package com.example.readflow.feature.reader

import androidx.compose.ui.geometry.Offset
import kotlin.math.max

/**
 * RP-138 (F3): pinch/double-tap zoom and fit-mode maths for the PDF page
 * surface. The page stack (image + overlays) carries a graphics-layer
 * transform: scale about the box centre plus a translation. All helpers here
 * are pure so the transform and its inverse stay unit-testable.
 */

/** F3: pinch magnification bounds - fit (1x) minimum, 5x maximum. */
internal const val ZOOM_MIN = 1f
internal const val ZOOM_MAX = 5f

/** F3: a double-tap toggles between fit (1x) and this magnification. */
internal const val ZOOM_DOUBLE_TAP = 2.5f

/**
 * Bitmap re-renders after a gesture settle to quarter-steps of the visual
 * zoom - enough sharpness without a fresh render for every jitter.
 */
internal const val ZOOM_SETTLE_DIVISIONS = 4

/**
 * Smallest tap-zone span fraction, mirroring the zone weight coerce in the
 * reader so the row width recovered from a zone never divides by zero.
 */
internal const val MIN_ZONE_SPAN = 0.01f

/** F3: fit modes for the PDF page surface. */
internal enum class PdfFitMode { WIDTH, HEIGHT, ACTUAL }

/** Clamp pinch magnification to the spec window [1x, 5x]. */
internal fun clampZoom(zoom: Float): Float = zoom.coerceIn(ZOOM_MIN, ZOOM_MAX)

/** Recover the full zone-row width from one zone's width and its span. */
internal fun zoneRowWidthPx(zoneWidthPx: Float, zoneSpanFraction: Float): Float =
    zoneWidthPx / zoneSpanFraction.coerceAtLeast(MIN_ZONE_SPAN)

/**
 * Bound the translation so the scaled page cannot be dragged clear of the
 * viewport: at most half the overflow on each axis, never negative slack.
 */
internal fun clampPan(
    pan: Offset,
    zoom: Float,
    boxWidthPx: Float,
    boxHeightPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
): Offset {
    val maxX = max(0f, (boxWidthPx * zoom - viewportWidthPx) / 2f)
    val maxY = max(0f, (boxHeightPx * zoom - viewportHeightPx) / 2f)
    return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
}

/** Map a local (pre-transform) box point to its visual position. */
internal fun visualPoint(
    local: Offset,
    boxWidthPx: Float,
    boxHeightPx: Float,
    zoom: Float,
    pan: Offset,
): Offset {
    val centreX = boxWidthPx / 2f
    val centreY = boxHeightPx / 2f
    return Offset(
        (local.x - centreX) * zoom + centreX + pan.x,
        (local.y - centreY) * zoom + centreY + pan.y,
    )
}

/** Map a visual box point back to its local (pre-transform) position. */
internal fun localPoint(
    visual: Offset,
    boxWidthPx: Float,
    boxHeightPx: Float,
    zoom: Float,
    pan: Offset,
): Offset {
    val centreX = boxWidthPx / 2f
    val centreY = boxHeightPx / 2f
    return Offset(
        (visual.x - pan.x - centreX) / zoom + centreX,
        (visual.y - pan.y - centreY) / zoom + centreY,
    )
}

/**
 * The translation after zooming between magnifications with [anchor] (a local
 * box point) held visually still - the maths behind a pinch centred on the
 * fingers and behind a tap-centred double-tap.
 */
internal fun panAfterZoom(
    pan: Offset,
    anchor: Offset,
    boxWidthPx: Float,
    boxHeightPx: Float,
    oldZoom: Float,
    newZoom: Float,
): Offset {
    val centreX = boxWidthPx / 2f
    val centreY = boxHeightPx / 2f
    return Offset(
        pan.x + (anchor.x - centreX) * (oldZoom - newZoom),
        pan.y + (anchor.y - centreY) * (oldZoom - newZoom),
    )
}

/**
 * A zone-relative point (row fraction on X, image-box fraction on Y - the
 * convention the tap zones already use) in visual space, mapped back to the
 * local box position a gesture anchor or word tap needs.
 */
internal fun zonePointToLocal(
    fx: Float,
    fy: Float,
    rowWidthPx: Float,
    boxWidthPx: Float,
    boxHeightPx: Float,
    zoom: Float,
    pan: Offset,
): Offset {
    // The gutter can go negative when the row is inset from the page box
    // (system-gesture padding); a negative gutter would shift edge taps, so
    // it never pushes the mapped point outside the box.
    val gutter = max(0f, (rowWidthPx - boxWidthPx) / 2f)
    val visual = Offset(
        fx * rowWidthPx - gutter,
        fy * boxHeightPx,
    )
    return localPoint(visual, boxWidthPx, boxHeightPx, zoom, pan)
}

/**
 * Undo the zoom transform for a zone tap: page fraction 0..1 for the word/
 * mark hit-test. At zoom 1 with no pan and a full-width page this is the
 * identity, preserving pre-zoom tap behaviour exactly.
 */
internal fun pageFractionAfterZoom(
    fx: Float,
    fy: Float,
    rowWidthPx: Float,
    boxWidthPx: Float,
    boxHeightPx: Float,
    zoom: Float,
    pan: Offset,
): Offset {
    val local = zonePointToLocal(fx, fy, rowWidthPx, boxWidthPx, boxHeightPx, zoom, pan)
    return Offset(
        (local.x / boxWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f),
        (local.y / boxHeightPx.coerceAtLeast(1f)).coerceIn(0f, 1f),
    )
}

package com.example.readflow.model

import kotlin.math.sqrt

/**
 * Bitmap render budget (edgecase §123/§124: named constants, never magic numbers).
 *
 * Rendering a PDF page at `density × 2` yields 40–70 MB bitmaps on high-DPI
 * screens — the GC stalls and the process is killed. Every page render is clamped
 * so a single bitmap stays inside [MAX_PAGE_PIXELS] while never upscaling past
 * what the caller asked for.
 */
object RenderBudget {

    /** Maximum pixels in one rendered page: 2.5 MP ≈ 10 MB of ARGB_8888. */
    const val MAX_PAGE_PIXELS = 2_500_000

    /** Scale floor: a caller asking for a very small render keeps its intent. */
    const val MIN_SCALE = 0.1f

    /**
     * Largest scale ≤ [requestedScale] for which
     * `width × height × scale² ≤ maxPixels`.
     *
     * @param sourceWidth source width in pixels (PDF user units × render scale base).
     * @param sourceHeight source height in pixels.
     * @param requestedScale caller's desired scale (density-driven).
     * @param maxPixels pixel ceiling for the produced bitmap.
     */
    fun clampScale(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedScale: Float,
        maxPixels: Int = MAX_PAGE_PIXELS,
    ): Float {
        val width = sourceWidth.coerceAtLeast(1)
        val height = sourceHeight.coerceAtLeast(1)
        val requested = requestedScale.coerceAtLeast(MIN_SCALE)
        val budgetScale = sqrt(maxPixels.toDouble() / (width.toDouble() * height))
            .toFloat()
            .coerceAtLeast(MIN_SCALE)
        return minOf(requested, budgetScale)
    }
}

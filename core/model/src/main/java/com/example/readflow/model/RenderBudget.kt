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

    /** Scale floor: a caller asking for a very small render keeps its intent.
     *  It only ever lifts [requestedScale] — it never lifts the answer above
     *  the pixel ceiling (RP-044). */
    const val MIN_SCALE = 0.1f

    /**
     * Largest scale ≤ [requestedScale] for which
     * `width × height × scale² ≤ maxPixels`.
     *
     * @param sourceWidth source width in pixels (PDF user units × render scale base).
     * @param sourceHeight source height in pixels.
     * @param requestedScale caller's desired scale (density-driven).
     * @param maxPixels pixel ceiling for the produced bitmap; must be positive.
     */
    fun clampScale(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedScale: Float,
        maxPixels: Int = MAX_PAGE_PIXELS,
    ): Float {
        val width = sourceWidth.coerceAtLeast(1)
        val height = sourceHeight.coerceAtLeast(1)
        // Keep the caller's intent, then let the budget cut it down.
        val requested = requestedScale.coerceAtLeast(MIN_SCALE)
        // RP-044: the budget scale is deliberately NOT floored. A 400 MP source
        // cannot be rendered at 0.1 without becoming 4 MP, so the ceiling wins
        // over MIN_SCALE — the floor protects small renders, not the answer.
        val budgetScale = sqrt(maxPixels.toDouble() / (width.toDouble() * height)).toFloat()
        return minOf(requested, budgetScale)
    }
}

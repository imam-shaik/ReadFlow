package com.example.readflow.model.annotation

/**
 * Page-space metrics shared by the reader overlay, the PDF exporter, and the
 * annotation preview (F14.2 / F14.4).
 *
 * Object sizes are stored in device-independent units (dp/sp) so a stroke keeps
 * the same visual weight on every screen. One dp is rendered as
 * `1 / PAGE_UNITS_PER_DP` of the page width, which is the same convention the
 * legacy ink pipeline uses (`InkRenderer.STROKE_WIDTH_DIVISOR`): an authoring
 * object and a legacy ink stroke therefore weigh the same on the same page.
 *
 * The conversion lives in the pure model so the reader overlay and the export
 * can never drift apart.
 */
object AnnotationObjectMetrics {

    /** Page-width units per dp/sp. */
    const val PAGE_UNITS_PER_DP: Float = 1000f

    /** Multiplier that turns a glyph size into its line height. */
    const val TEXT_LINE_HEIGHT_FACTOR: Float = 1.25f

    /** Stroke width as a fraction of the page width. */
    fun strokeWidthFraction(widthDp: Float): Float {
        require(widthDp.isFinite() && widthDp >= 0f) { "stroke width must be finite and non-negative" }
        return widthDp / PAGE_UNITS_PER_DP
    }

    /** Glyph size as a fraction of the page width. */
    fun textSizeFraction(fontSizeSp: Float): Float {
        require(fontSizeSp.isFinite() && fontSizeSp > 0f) { "font size must be finite and positive" }
        return fontSizeSp / PAGE_UNITS_PER_DP
    }

    /** Line height as a fraction of the page width. */
    fun textLineHeightFraction(fontSizeSp: Float): Float =
        textSizeFraction(fontSizeSp) * TEXT_LINE_HEIGHT_FACTOR

    /**
     * Average absolute scale of a transform.
     *
     * Stroke and glyph sizes are isotropic in pixels, so a scaled object keeps
     * a proportional outline. The mean of the two axis scales is used because
     * the model allows non-uniform scaling.
     */
    fun averageScale(transform: ObjectTransform): Float =
        (kotlin.math.abs(transform.scaleX) + kotlin.math.abs(transform.scaleY)) / 2f
}

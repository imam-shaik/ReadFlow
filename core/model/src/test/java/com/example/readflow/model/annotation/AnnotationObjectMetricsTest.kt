package com.example.readflow.model.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.2/F14.4: shared page-space metrics for authoring objects. */
class AnnotationObjectMetricsTest {

    @Test
    fun `stroke width fraction follows the page units per dp rule`() {
        assertEquals(4f / 1000f, AnnotationObjectMetrics.strokeWidthFraction(4f), 1e-9f)
        assertEquals(0f, AnnotationObjectMetrics.strokeWidthFraction(0f), 1e-9f)
    }

    @Test
    fun `text size fraction follows the page units per dp rule`() {
        assertEquals(16f / 1000f, AnnotationObjectMetrics.textSizeFraction(16f), 1e-9f)
    }

    @Test
    fun `text line height is the glyph size times the line height factor`() {
        assertEquals(
            AnnotationObjectMetrics.textSizeFraction(16f) * AnnotationObjectMetrics.TEXT_LINE_HEIGHT_FACTOR,
            AnnotationObjectMetrics.textLineHeightFraction(16f),
            1e-9f,
        )
    }

    @Test
    fun `average scale is the mean of the absolute axis scales`() {
        val transform = ObjectTransform(scaleX = 2f, scaleY = 4f)
        assertEquals(3f, AnnotationObjectMetrics.averageScale(transform), 1e-6f)
    }

    @Test
    fun `negative or non finite sizes are rejected`() {
        val invalidWidths = listOf(-1f, Float.NaN, Float.POSITIVE_INFINITY)
        invalidWidths.forEach { width ->
            val failed = runCatching { AnnotationObjectMetrics.strokeWidthFraction(width) }.isFailure
            assertTrue("width $width must be rejected", failed)
        }
        val invalidSizes = listOf(0f, -2f, Float.NaN)
        invalidSizes.forEach { size ->
            val failed = runCatching { AnnotationObjectMetrics.textSizeFraction(size) }.isFailure
            assertTrue("size $size must be rejected", failed)
        }
    }
}

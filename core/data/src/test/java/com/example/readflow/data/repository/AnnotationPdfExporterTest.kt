package com.example.readflow.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-029: `ensureRoom` began a fresh page for an over-tall image but did not
 * clamp the drawn rect — a capture taller than the content box was drawn past
 * the bottom padding and clipped. Images must contain-fit the content box,
 * aspect kept.
 *
 * NOTE: the full `export()` path drives `android.graphics.pdf.PdfDocument`,
 * whose native document is unusable under Robolectric (`startPage` throws
 * "document is closed!" on a fresh instance — verified with a probe), so the
 * PDF write itself is covered by androidTest/manual runs only; these tests
 * pin the clamp math that decides the drawn rect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationPdfExporterTest {

    private val maxWidth = AnnotationPdfExporter.PAGE_WIDTH - AnnotationPdfExporter.PAGE_SIDE_PADDING * 2
    private val maxHeight =
        AnnotationPdfExporter.PAGE_HEIGHT - AnnotationPdfExporter.PAGE_TOP_PADDING - AnnotationPdfExporter.PAGE_BOTTOM_PADDING

    @Test
    fun imageFitSize_widthFitsWhenImageIsWide() {
        val (w, h) = imageFitSize(1000, 500, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(maxWidth, w, 0.01f)
        assertEquals(maxWidth * 500 / 1000, h, 0.01f)
    }

    @Test
    fun imageFitSize_clampsTallImage_toContentBox() {
        val (w, h) = imageFitSize(100, 10_000, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals("tall images must be clamped to the content box", maxHeight, h, 0.01f)
        assertEquals("aspect kept — width shrinks with it", 100f * maxHeight / 10_000f, w, 0.01f)
        assertTrue("clamped image must be narrower than full width", w < maxWidth)
    }

    @Test
    fun imageFitSize_squareFitsTighterAxis() {
        // Content box is 483×722 — the width is the tighter axis for a square.
        val (w, h) = imageFitSize(1000, 1000, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(maxWidth, w, 0.01f)
        assertEquals(maxWidth, h, 0.01f)
        // Box rotated (722 wide × 483 tall) — now the height is tighter.
        val (w2, h2) = imageFitSize(1000, 1000, maxWidth = maxHeight, maxHeight = maxWidth)
        assertEquals(maxWidth, w2, 0.01f)
        assertEquals(maxWidth, h2, 0.01f)
    }
}

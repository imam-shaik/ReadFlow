package com.example.readflow.feature.reader

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-138 (F3): pinch/double-tap zoom maths - bounds, pan clamping, and the
 * zone-to-page inverse that keeps taps landing on the right word while the
 * page is magnified. At zoom 1 with no pan the inverse must be the identity
 * so pre-zoom tap behaviour is preserved exactly.
 */
class PdfZoomMathTest {

    @Test
    fun clampZoom_enforcesSpecBounds() {
        assertEquals("below fit clamps up", 1f, clampZoom(0.4f), 0f)
        assertEquals("above 5x clamps down", 5f, clampZoom(9.75f), 0f)
        assertEquals("in range passes through", 2.3f, clampZoom(2.3f), 0f)
    }

    @Test
    fun zoneRowWidthPx_recoversRowFromZoneWidthAndSpan() {
        assertEquals("quarter-zone", 864f, zoneRowWidthPx(216f, 0.25f), 0f)
        assertEquals("zero span coerces to minimum", 21600f, zoneRowWidthPx(216f, 0f), 0f)
    }

    @Test
    fun clampPan_noPanWhileContentFitsViewport() {
        val pan = clampPan(
            pan = Offset(40f, -40f),
            zoom = 1f,
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            viewportWidthPx = 1000f,
            viewportHeightPx = 2000f,
        )
        assertEquals("nothing to pan (x)", 0f, pan.x, 0f)
        assertEquals("nothing to pan (y)", 0f, pan.y, 0f)
    }

    @Test
    fun clampPan_boundsToHalfOverflowAtZoom() {
        // Scaled 2x of 1000 over a 1000 viewport => +/-500 slack on X;
        // scaled height 2000 == viewport 2000 => no Y slack.
        val pan = clampPan(
            pan = Offset(9999f, -9999f),
            zoom = 2f,
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            viewportWidthPx = 1000f,
            viewportHeightPx = 2000f,
        )
        assertEquals(500f, pan.x, 0f)
        assertEquals(0f, pan.y, 0f)

        val panNegative = clampPan(
            pan = Offset(-9999f, 9999f),
            zoom = 2f,
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            viewportWidthPx = 1000f,
            viewportHeightPx = 2000f,
        )
        assertEquals(-500f, panNegative.x, 0f)
    }

    @Test
    fun pageFractionAfterZoom_identityAtFit() {
        val result = pageFractionAfterZoom(
            fx = 0.25f,
            fy = 0.4f,
            rowWidthPx = 1080f,
            boxWidthPx = 1080f,
            boxHeightPx = 2000f,
            zoom = 1f,
            pan = Offset.Zero,
        )
        assertEquals("x unchanged", 0.25f, result.x, 0f)
        assertEquals("y unchanged", 0.4f, result.y, 0f)
    }

    @Test
    fun pageFractionAfterZoom_centredBoxMapsRowFractionToImage() {
        // Height-fit page: the image box is narrower than the zone row and
        // centred, so the row fraction must shift by the side gutter.
        val result = pageFractionAfterZoom(
            fx = 0.5f,
            fy = 0.5f,
            rowWidthPx = 1000f,
            boxWidthPx = 600f,
            boxHeightPx = 1000f,
            zoom = 1f,
            pan = Offset.Zero,
        )
        assertEquals("row centre == image centre", 0.5f, result.x, 0f)
        assertEquals(0.5f, result.y, 0f)

        val leftEdge = pageFractionAfterZoom(
            fx = 0.2f,
            fy = 0.5f,
            rowWidthPx = 1000f,
            boxWidthPx = 600f,
            boxHeightPx = 1000f,
            zoom = 1f,
            pan = Offset.Zero,
        )
        // Row x=200px sits 100px left of the image (gutter 200) => outside
        // the page, clamped to the left edge.
        assertEquals("left gutter clamps to 0", 0f, leftEdge.x, 0f)
    }

    @Test
    fun pageFractionAfterZoom_undoesZoomAndPan() {
        // Local box point (300, 400) on a 1000x1000 page, zoom 2, pan
        // (-100, 50): its visual position is (0, 350); feeding that back
        // through the inverse must recover the local fraction (0.3, 0.4).
        val visual = visualPoint(
            local = Offset(300f, 400f),
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            zoom = 2f,
            pan = Offset(-100f, 50f),
        )
        assertEquals(0f, visual.x, 0f)
        assertEquals(350f, visual.y, 0f)

        val result = pageFractionAfterZoom(
            fx = visual.x / 1000f,
            fy = visual.y / 1000f,
            rowWidthPx = 1000f,
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            zoom = 2f,
            pan = Offset(-100f, 50f),
        )
        assertEquals("local x recovered", 0.3f, result.x, 0f)
        assertEquals("local y recovered", 0.4f, result.y, 0f)
    }

    @Test
    fun pageFractionAfterZoom_clampsToPageEdges() {
        val result = pageFractionAfterZoom(
            fx = 1.4f,
            fy = -0.2f,
            rowWidthPx = 1000f,
            boxWidthPx = 1000f,
            boxHeightPx = 1000f,
            zoom = 1f,
            pan = Offset.Zero,
        )
        assertEquals(1f, result.x, 0f)
        assertEquals(0f, result.y, 0f)
    }

    @Test
    fun panAfterZoom_holdsTheAnchorPointVisuallyStill() {
        val box = 1000f
        val anchor = Offset(200f, 600f)
        val before = visualPoint(anchor, box, box, 1f, Offset.Zero)
        val pan = panAfterZoom(
            pan = Offset.Zero,
            anchor = anchor,
            boxWidthPx = box,
            boxHeightPx = box,
            oldZoom = 1f,
            newZoom = 2f,
        )
        val after = visualPoint(anchor, box, box, 2f, pan)
        assertEquals("anchor x fixed", before.x, after.x, 0f)
        assertEquals("anchor y fixed", before.y, after.y, 0f)
    }

    @Test
    fun panAfterZoom_doubleTapBackToFitLandsHome() {
        // Zoom in at the centre then double-tap out again: pan returns to 0.
        val box = 1000f
        val centre = Offset(box / 2f, box / 2f)
        val zoomIn = panAfterZoom(Offset.Zero, centre, box, box, 1f, ZOOM_DOUBLE_TAP)
        val zoomOut = panAfterZoom(zoomIn, centre, box, box, ZOOM_DOUBLE_TAP, 1f)
        assertEquals("pan reset on fit", Offset.Zero, zoomOut)
    }
}

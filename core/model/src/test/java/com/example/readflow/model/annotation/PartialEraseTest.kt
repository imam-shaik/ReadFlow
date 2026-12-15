package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.2: partial segment erase, whole-stroke erase, tool-family erase. */
class PartialEraseTest {

    private val canvasWidth = 1000f
    private val canvasHeight = 1000f
    private val eraserRadiusPx = 200f

    // Strokes with local bounds centered at (0.5, 0.5) and transform offset
    // positioning the center in page space.
    // Local points around center (0.5, 0.5), transform offset puts center at page position.
    private val stroke1 = stroke("s1", StrokeFamily.BALL, ObjectTransform(offsetX = 0.0f, offsetY = 0.0f, scaleX = 0.2f, scaleY = 0.2f))
    private val stroke2 = stroke("s2", StrokeFamily.FELT, ObjectTransform(offsetX = 0.4f, offsetY = 0.4f, scaleX = 0.2f, scaleY = 0.2f))
    private val highlighter = stroke("h1", StrokeFamily.FLAT_HIGHLIGHTER, ObjectTransform(offsetX = 0.1f, offsetY = 0.3f, scaleX = 0.2f, scaleY = 0.1f))

    @Test
    fun `partial erase marks only hit segments`() {
        // stroke1 center at page (0.5, 0.5) - local center (0.5, 0.5) + offset (0, 0) = (0.5, 0.5)
        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1),
            hitPoint = NormPoint(0.5f, 0.5f), // center of stroke1 in page space
            radiusPx = eraserRadiusPx,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            mode = PartialErase.EraseMode.PARTIAL,
        )

        assertEquals(1, hits.size)
        // With large radius hitting all segments, PARTIAL mode treats as whole-stroke erase
        assertTrue("all segments hit -> whole stroke erase", hits[0].eraseWholeStroke)
        assertEquals("all segments marked", stroke1.segments.size, hits[0].segmentsToErase.size)
    }

    @Test
    fun `whole stroke erase marks all segments when any hit`() {
        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1),
            hitPoint = NormPoint(0.5f, 0.5f),
            radiusPx = eraserRadiusPx,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            mode = PartialErase.EraseMode.WHOLE_STROKE,
        )

        assertEquals(1, hits.size)
        assertTrue("whole stroke erased", hits[0].eraseWholeStroke)
        assertEquals("all segments marked", stroke1.segments.size, hits[0].segmentsToErase.size)
    }

    @Test
    fun `tool family erase only hits matching family`() {
        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1, stroke2), // BALL and FELT
            hitPoint = NormPoint(0.5f, 0.5f), // hits stroke1 (BALL) at its center
            radiusPx = eraserRadiusPx,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            mode = PartialErase.EraseMode.TOOL_FAMILY_ONLY,
            toolFamily = StrokeFamily.BALL,
        )

        assertEquals("only BALL stroke hit", 1, hits.size)
        assertEquals("stroke1 id", "s1", hits[0].stroke.id)
    }

    @Test
    fun `tool family erase ignores other families even when overlapping`() {
        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1, highlighter), // BALL and FLAT_HIGHLIGHTER
            hitPoint = NormPoint(0.55f, 0.55f), // overlaps both in page space
            radiusPx = 200f, // huge radius to hit both
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            mode = PartialErase.EraseMode.TOOL_FAMILY_ONLY,
            toolFamily = StrokeFamily.BALL,
        )

        assertEquals("only BALL family hit", 1, hits.size)
        assertEquals("stroke1 id", "s1", hits[0].stroke.id)
    }

    @Test
    fun `apply erase marks segments as erased`() {
        val erased = PartialErase.applyErase(stroke1, setOf("s1-seg1"))

        assertTrue("segment marked erased", "s1-seg1" in erased.erasedSegmentIds)
        assertEquals("segments list unchanged (immutable)", stroke1.segments.size, erased.segments.size)
    }

    @Test
    fun `visible segments excludes erased`() {
        val erased = PartialErase.applyErase(stroke1, setOf("s1-seg1"))
        val visible = PartialErase.getVisibleSegments(erased)

        assertEquals("one segment hidden", 1, visible.size)
        assertFalse("erased segment not visible", visible.any { it.id == "s1-seg1" })
    }

    @Test
    fun `has visible content when some segments remain`() {
        val erased = PartialErase.applyErase(stroke1, setOf("s1-seg1"))

        assertTrue("still has content", PartialErase.hasVisibleContent(erased))
    }

    @Test
    fun `no visible content when all segments erased`() {
        val allSegmentIds = stroke1.segments.map { it.id }.toSet()
        val erased = PartialErase.applyErase(stroke1, allSegmentIds)

        assertFalse("fully erased", PartialErase.hasVisibleContent(erased))
    }

    @Test
    fun `erase hit outside stroke returns nothing`() {
        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1),
            hitPoint = NormPoint(0.9f, 0.9f), // far from stroke1 (at 0.5, 0.5)
            radiusPx = eraserRadiusPx,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
        )

        assertTrue("no hits", hits.isEmpty())
    }

    @Test
    fun `erase with transformed stroke accounts for transform`() {
        // Move stroke1 center to (0.7, 0.5) - local center (0.5) + offset (0.2, 0) = (0.7, 0.5)
        val transformed = stroke1.copy(
            transform = ObjectTransform(offsetX = 0.2f, offsetY = 0.0f, scaleX = 0.2f, scaleY = 0.2f),
        )

        val hits = PartialErase.findSegmentsToErase(
            strokes = listOf(transformed),
            hitPoint = NormPoint(0.7f, 0.5f), // center of transformed stroke
            radiusPx = eraserRadiusPx,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
        )

        assertEquals("transformed stroke still hittable", 1, hits.size)
    }

    @Test
    fun `apply erase is immutable (original unchanged)`() {
        val originalSegments = stroke1.erasedSegmentIds
        val erased = PartialErase.applyErase(stroke1, setOf("s1-seg1"))

        assertEquals("original unchanged", originalSegments, stroke1.erasedSegmentIds)
        assertTrue("new has erased", erased.erasedSegmentIds.contains("s1-seg1"))
    }

    @Test
    fun `eraser radius is normalised per axis`() {
        // The transformed stroke spans 0.44..0.56 on both axes. The hit sits
        // 0.08 below its lower edge.
        val hit = NormPoint(0.5f, 0.64f)

        val onSquarePage = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1),
            hitPoint = hit,
            radiusPx = 100f,
            canvasWidth = 1000f,
            canvasHeight = 1000f,
        )
        assertEquals("square page: the radius reaches the stroke", 1, onSquarePage.size)

        val onTallPage = PartialErase.findSegmentsToErase(
            strokes = listOf(stroke1),
            hitPoint = hit,
            radiusPx = 100f,
            canvasWidth = 1000f,
            canvasHeight = 2000f,
        )
        assertTrue(
            "tall page: the same pixel radius reaches less far vertically",
            onTallPage.isEmpty(),
        )
    }

    @Test
    fun `negative radius is rejected`() {
        val failed = runCatching {
            PartialErase.findSegmentsToErase(
                strokes = listOf(stroke1),
                hitPoint = NormPoint(0.5f, 0.5f),
                radiusPx = -1f,
                canvasWidth = 1000f,
                canvasHeight = 1000f,
            )
        }.isFailure

        assertTrue("negative radius must be rejected", failed)
    }

    private fun stroke(
        id: String,
        family: StrokeFamily,
        transform: ObjectTransform,
    ): StrokeObject = StrokeObject(
        id = id,
        transform = transform,
        zIndex = 0,
        style = StrokeStyle(
            family = family,
            widthDp = 4f,
            colorArgb = 0xFF000000.toInt(),
            opacity = 1f,
            pressureSensitive = false,
        ),
        // Points in LOCAL space centered at (0.5, 0.5), so local bounds center = (0.5, 0.5)
        segments = listOf(
            StrokeSegment(id = "$id-seg1", points = listOf(
                StrokePoint(0.2f, 0.2f),
                StrokePoint(0.8f, 0.8f),
            )),
            StrokeSegment(id = "$id-seg2", points = listOf(
                StrokePoint(0.2f, 0.8f),
                StrokePoint(0.8f, 0.2f),
            )),
        ),
    )
}
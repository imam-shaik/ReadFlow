package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.3: freeform and rectangular lasso selection hit-testing. */
class LassoSelectionTest {

    private val stroke1 = stroke("s1", 0, NormRect(0.1f, 0.1f, 0.3f, 0.3f))
    private val stroke2 = stroke("s2", 1, NormRect(0.5f, 0.5f, 0.7f, 0.7f))
    private val shape1 = shape("sh1", 2, NormRect(0.2f, 0.2f, 0.4f, 0.4f))
    private val text1 = text("t1", 3, NormRect(0.8f, 0.8f, 0.9f, 0.9f))
    private val allObjects = listOf<AnnotationObject>(stroke1, stroke2, shape1, text1)

    @Test
    fun `rectangular lasso selects intersecting objects`() {
        val lasso = LassoMode.Rectangular(
            start = NormPoint(0.15f, 0.15f),
            end = NormPoint(0.35f, 0.35f),
        )

        val selected = LassoSelection.select(allObjects, lasso)

        assertTrue("stroke1 intersects", "s1" in selected)
        assertTrue("shape1 intersects", "sh1" in selected)
        assertEquals(2, selected.size)
    }

    @Test
    fun `rectangular lasso selects contained objects`() {
        val lasso = LassoMode.Rectangular(
            start = NormPoint(0.0f, 0.0f),
            end = NormPoint(0.5f, 0.5f),
        )

        val selected = LassoSelection.selectContained(allObjects, lasso)

        assertTrue("stroke1 fully contained", "s1" in selected)
        assertTrue("shape1 fully contained", "sh1" in selected)
        assertEquals(2, selected.size)
    }

    @Test
    fun `rectangular lasso handles reverse drag direction`() {
        val lasso = LassoMode.Rectangular(
            start = NormPoint(0.5f, 0.5f),
            end = NormPoint(0.0f, 0.0f),
        )

        val selected = LassoSelection.select(allObjects, lasso)

        assertTrue("stroke1 selected regardless of drag direction", "s1" in selected)
        assertTrue("shape1 selected regardless of drag direction", "sh1" in selected)
    }

    @Test
    fun `freeform lasso selects via bounding box`() {
        val lasso = LassoMode.Freeform(points = listOf(
            NormPoint(0.0f, 0.0f),
            NormPoint(0.4f, 0.0f),
            NormPoint(0.4f, 0.4f),
            NormPoint(0.0f, 0.4f),
        ))

        val selected = LassoSelection.select(allObjects, lasso)

        assertTrue("stroke1 in freeform bbox", "s1" in selected)
        assertTrue("shape1 in freeform bbox", "sh1" in selected)
        assertEquals(2, selected.size)
    }

    @Test
    fun `freeform lasso rejects fewer than 3 points`() {
        val error = runCatching {
            LassoMode.Freeform(points = listOf(NormPoint(0f, 0f), NormPoint(1f, 1f)))
        }.exceptionOrNull()

        assertNotNull("less than 3 points must be rejected", error)
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `empty lasso selects nothing`() {
        // Lasso far from all objects (text1 is at 0.8-0.9, lasso at 0.95-1.0)
        val lasso = LassoMode.Rectangular(
            start = NormPoint(0.95f, 0.95f),
            end = NormPoint(1.0f, 1.0f),
        )

        val selected = LassoSelection.select(allObjects, lasso)

        assertTrue("no objects in distant lasso", selected.isEmpty())
    }

    @Test
    fun `objects exactly on lasso edge are selected`() {
        // stroke1 bounds: [0.1, 0.1, 0.3, 0.3]
        // lasso: [0.3, 0.3, 0.5, 0.5] — touches at corner
        val lasso = LassoMode.Rectangular(
            start = NormPoint(0.3f, 0.3f),
            end = NormPoint(0.5f, 0.5f),
        )

        val selected = LassoSelection.select(allObjects, lasso)

        assertTrue("edge-touch counts as intersect", "s1" in selected)
    }

    private fun stroke(id: String, z: Int, bounds: NormRect): StrokeObject =
        StrokeObject(
            id = id,
            transform = ObjectTransform.IDENTITY,
            zIndex = z,
            style = StrokeStyle(
                family = StrokeFamily.BALL,
                widthDp = 2f,
                colorArgb = 0xFF000000.toInt(),
                opacity = 1f,
                pressureSensitive = false,
            ),
            segments = listOf(StrokeSegment(id = "$id-seg", points = listOf(
                StrokePoint(bounds.l, bounds.t),
                StrokePoint(bounds.r, bounds.b),
            ))),
        )

    private fun shape(id: String, z: Int, bounds: NormRect): ShapeObject =
        ShapeObject(
            id = id,
            transform = ObjectTransform.IDENTITY,
            zIndex = z,
            kind = ShapeKind.RECTANGLE,
            bounds = bounds,
            style = ShapeStyle(
                strokeColorArgb = 0xFF000000.toInt(),
                fillColorArgb = null,
                strokeWidthDp = 2f,
                opacity = 1f,
            ),
        )

    private fun text(id: String, z: Int, bounds: NormRect): TextObject =
        TextObject(
            id = id,
            transform = ObjectTransform.IDENTITY,
            zIndex = z,
            bounds = bounds,
            text = "test",
            style = TextStyle(
                colorArgb = 0xFF000000.toInt(),
                fontSizeSp = 16f,
                fontFamily = null,
                bold = false,
                italic = false,
                backgroundColorArgb = null,
                alignment = TextAlignment.START,
            ),
        )
}
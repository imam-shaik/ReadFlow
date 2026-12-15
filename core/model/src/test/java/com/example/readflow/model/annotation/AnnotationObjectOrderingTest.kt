package com.example.readflow.model.annotation

import com.example.readflow.model.NormRect
import org.junit.Assert.assertEquals
import org.junit.Test

/** F14.1/F14.3: deterministic z-order, painting order, and front/back moves. */
class AnnotationObjectOrderingTest {

    private fun shape(id: String, zIndex: Int) = ShapeObject(
        id = id,
        transform = ObjectTransform.IDENTITY,
        zIndex = zIndex,
        kind = ShapeKind.RECTANGLE,
        bounds = NormRect(0f, 0f, 1f, 1f),
        style = ShapeStyle(
            strokeColorArgb = 0,
            fillColorArgb = null,
            strokeWidthDp = 1f,
            opacity = 1f,
        ),
    )

    @Test
    fun `rendering order is top to bottom`() {
        val bottom = shape("b", 0)
        val top = shape("t", 1)

        val ordered = AnnotationObjectGeometry.orderedForRendering(listOf(bottom, top))

        assertEquals(listOf("t", "b"), ordered.map { it.id })
    }

    @Test
    fun `painting order is bottom to top`() {
        val bottom = shape("b", 0)
        val top = shape("t", 1)

        val ordered = AnnotationObjectGeometry.orderedForPainting(listOf(top, bottom))

        assertEquals(listOf("b", "t"), ordered.map { it.id })
    }

    @Test
    fun `the z-index tie break is the same for painting and hit testing`() {
        val low = shape("a", 1)
        val high = shape("b", 1)

        val rendering = AnnotationObjectGeometry.orderedForRendering(listOf(low, high))
        val painting = AnnotationObjectGeometry.orderedForPainting(listOf(low, high))

        assertEquals("the higher id is the topmost object", "b", rendering.first().id)
        assertEquals("the higher id is painted last", "b", painting.last().id)
    }

    @Test
    fun `bring to front moves the selection to the end and renumbers`() {
        val objects = listOf(shape("a", 0), shape("b", 1), shape("c", 2))

        val result = AnnotationObjectGeometry.bringToFront(objects, setOf("a"))

        assertEquals(listOf("b", "c", "a"), result.map { it.id })
        assertEquals(listOf(0, 1, 2), result.map { it.zIndex })
    }

    @Test
    fun `send to back moves the selection to the start and renumbers`() {
        val objects = listOf(shape("a", 0), shape("b", 1), shape("c", 2))

        val result = AnnotationObjectGeometry.sendToBack(objects, setOf("c"))

        assertEquals(listOf("c", "a", "b"), result.map { it.id })
        assertEquals(listOf(0, 1, 2), result.map { it.zIndex })
    }

    @Test
    fun `unknown ids are ignored by the front and back moves`() {
        val objects = listOf(shape("a", 0), shape("b", 1))

        val result = AnnotationObjectGeometry.bringToFront(objects, setOf("missing"))

        assertEquals(listOf("a", "b"), result.map { it.id })
        assertEquals(listOf(0, 1), result.map { it.zIndex })
    }
}

package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.3: deterministic, reversible transform math with stable pivot. */
class TransformHandlesTest {

    private val startBounds = NormRect(0.2f, 0.2f, 0.6f, 0.6f) // 0.4 x 0.4 at center 0.4, 0.4
    private val identity = ObjectTransform.IDENTITY

    @Test
    fun `pure move translates transform without changing scale or rotation`() {
        val delta = NormPoint(0.1f, -0.05f)
        val moved = TransformHandles.applyMove(identity, delta)

        assertEquals(0.1f, moved.offsetX, 0.0001f)
        assertEquals(-0.05f, moved.offsetY, 0.0001f)
        assertEquals(1f, moved.scaleX, 0.0001f)
        assertEquals(1f, moved.scaleY, 0.0001f)
        assertEquals(0f, moved.rotationDegrees, 0.0001f)
    }

    @Test
    fun `move is reversible by applying negative delta`() {
        val delta = NormPoint(0.1f, 0.2f)
        val moved = TransformHandles.applyMove(identity, delta)
        val back = TransformHandles.applyMove(moved, NormPoint(-delta.x, -delta.y))

        assertEquals(ObjectTransform.IDENTITY, back)
    }

    @Test
    fun `resize from right edge scales around center`() {
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.MIDDLE_RIGHT,
            startBounds = startBounds,
            currentTransform = identity,
            delta = NormPoint(0.1f, 0f), // drag right
            pageAspectRatio = 1f,
        )

        assertTrue("scaleX increased", result.newTransform.scaleX > 1f)
        assertEquals("scaleY unchanged", 1f, result.newTransform.scaleY, 0.0001f)
        assertNotNull("bounds computed", result.newBounds)
        assertTrue("bounds widened", result.newBounds!!.width() > startBounds.width())
    }

    @Test
    fun `resize from left edge scales around center (opposite direction)`() {
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.MIDDLE_LEFT,
            startBounds = startBounds,
            currentTransform = identity,
            delta = NormPoint(-0.1f, 0f), // drag left
            pageAspectRatio = 1f,
        )

        assertTrue("scaleX increased", result.newTransform.scaleX > 1f)
        // The center should stay approximately the same (pivot at center)
        val newCenterX = (result.newBounds!!.l + result.newBounds!!.r) / 2f
        val oldCenterX = (startBounds.l + startBounds.r) / 2f
        assertEquals("center X stable", oldCenterX, newCenterX, 0.01f)
    }

    @Test
    fun `corner resize preserves aspect ratio`() {
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.TOP_RIGHT,
            startBounds = startBounds,
            currentTransform = identity,
            delta = NormPoint(0.1f, -0.1f), // drag up-right
            pageAspectRatio = 1f,
        )

        // Both scales should change equally (uniform)
        assertEquals("uniform scale", result.newTransform.scaleX, result.newTransform.scaleY, 0.001f)
        assertTrue("scale > 1", result.newTransform.scaleX > 1f)
    }

    @Test
    fun `resize respects minimum scale`() {
        val tiny = NormRect(0.49f, 0.49f, 0.51f, 0.51f) // very small
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.MIDDLE_LEFT,
            startBounds = tiny,
            currentTransform = identity,
            delta = NormPoint(-10f, 0f), // huge drag to shrink
            pageAspectRatio = 1f,
        )

        assertTrue("scale clamped to minimum", result.newTransform.scaleX >= TransformHandles.MIN_SCALE)
    }

    @Test
    fun `rotation changes rotationDegrees modulo 360`() {
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.ROTATE,
            startBounds = startBounds,
            currentTransform = identity,
            delta = NormPoint(0.2f, 0f),
            pageAspectRatio = 1f,
        )

        assertTrue("rotation applied", result.newTransform.rotationDegrees != 0f)
        assertTrue("rotation in range", result.newTransform.rotationDegrees in -360f..360f)
    }

    @Test
    fun `transform with existing rotation applies correctly`() {
        val rotated = ObjectTransform(rotationDegrees = 90f)
        // With 90-degree rotation: cos=0, sin=1.
        // Local +X = page +Y. To scale from right (local +X), drag in page +Y.
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.MIDDLE_RIGHT,
            startBounds = startBounds,
            currentTransform = rotated,
            delta = NormPoint(0f, 0.1f), // drag down in page space = right in local space
            pageAspectRatio = 1f,
        )

        assertTrue("scale applied on top of rotation", result.newTransform.scaleX > 1f)
        assertEquals("rotation preserved", 90f, result.newTransform.rotationDegrees, 0.0001f)
    }

    @Test
    fun `non-uniform page aspect ratio handled`() {
        val result = TransformHandles.applyHandleDrag(
            handle = TransformHandle.MIDDLE_RIGHT,
            startBounds = startBounds,
            currentTransform = identity,
            delta = NormPoint(0.1f, 0f),
            pageAspectRatio = 2f, // wide page
        )

        // Should still produce valid bounds
        assertNotNull(result.newBounds)
        assertTrue(result.newBounds!!.width() > startBounds.width())
    }

    @Test
    fun `serializable transform round-trip`() {
        val json = Json { encodeDefaults = true }
        val original = ObjectTransform(
            offsetX = 0.1f,
            offsetY = -0.2f,
            scaleX = 1.5f,
            scaleY = 1.5f,
            rotationDegrees = 45f,
        )

        val encoded = json.encodeToString(ObjectTransform.serializer(), original)
        val decoded = json.decodeFromString(ObjectTransform.serializer(), encoded)

        assertEquals(original.offsetX, decoded.offsetX, 0.0001f)
        assertEquals(original.offsetY, decoded.offsetY, 0.0001f)
        assertEquals(original.scaleX, decoded.scaleX, 0.0001f)
        assertEquals(original.scaleY, decoded.scaleY, 0.0001f)
        assertEquals(original.rotationDegrees, decoded.rotationDegrees, 0.0001f)
    }
}
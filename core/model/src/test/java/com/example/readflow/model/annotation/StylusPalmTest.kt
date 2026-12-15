package com.example.readflow.model.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.2/F14.6: stylus/palm arbitration heuristics. */
class StylusPalmTest {

    private val config = StylusPalm.Config()
    private val emptyState = StylusPalm.GestureState()

    @Test
    fun `first stylus down becomes active and is processed`() {
        val (newState, process) = StylusPalm.onPointerDown(
            emptyState, 1, StylusPalm.PointerType.STYLUS, config = config,
        )

        assertTrue("stylus processed", process)
        assertEquals("stylus is active", 1, newState.activeStylusId)
        assertTrue("started with stylus", newState.startedWithStylus)
    }

    @Test
    fun `touch after stylus with large area is rejected as palm`() {
        val withStylus = emptyState.withStylus(1)
        val (newState, process) = StylusPalm.onPointerDown(
            withStylus, 2, StylusPalm.PointerType.TOUCH, touchArea = 200f, config = config,
        )

        assertFalse("palm rejected", process)
        assertTrue("palm ID recorded", newState.palmIds.contains(2))
        assertEquals("stylus still active", 1, newState.activeStylusId)
    }

    @Test
    fun `touch after stylus with small area is processed (fingertip)`() {
        val withStylus = emptyState.withStylus(1)
        val (newState, process) = StylusPalm.onPointerDown(
            withStylus, 2, StylusPalm.PointerType.TOUCH, touchArea = 50f, config = config,
        )

        assertTrue("small touch processed", process)
        assertFalse("not marked as palm", newState.palmIds.contains(2))
    }

    @Test
    fun `touch before stylus is processed normally`() {
        val (state1, process1) = StylusPalm.onPointerDown(emptyState, 1, StylusPalm.PointerType.TOUCH, config = config)
        assertTrue("first touch processed", process1)

        val (state2, process2) = StylusPalm.onPointerDown(state1, 2, StylusPalm.PointerType.STYLUS, config = config)
        assertTrue("stylus after touch processed", process2)
        assertEquals("stylus becomes active", 2, state2.activeStylusId)
    }

    @Test
    fun `palm pointer movement is ignored`() {
        val withPalm = emptyState.withPalmId(2)
        assertFalse("palm move ignored", StylusPalm.onPointerMove(withPalm, 2))
        assertTrue("stylus move processed", StylusPalm.onPointerMove(withPalm, 1))
    }

    @Test
    fun `pointer up removes palm ID`() {
        val withPalm = emptyState.withPalmId(2)
        val newState = StylusPalm.onPointerUp(withPalm, 2)

        assertFalse("palm ID removed", newState.palmIds.contains(2))
    }

    @Test
    fun `pointer up clears active stylus`() {
        val withStylus = emptyState.withStylus(1)
        val newState = StylusPalm.onPointerUp(withStylus, 1)

        assertNull("stylus cleared", newState.activeStylusId)
        assertFalse("no longer has stylus", newState.hasStylus)
    }

    @Test
    fun `touch area threshold configurable`() {
        val lowThreshold = StylusPalm.Config(palmTouchAreaThreshold = 50f)
        val withStylus = emptyState.withStylus(1)

        val (_, process1) = StylusPalm.onPointerDown(withStylus, 2, StylusPalm.PointerType.TOUCH, touchArea = 100f, config = lowThreshold)
        assertFalse("large touch rejected with low threshold", process1)

        val highThreshold = StylusPalm.Config(palmTouchAreaThreshold = 500f)
        val (_, process2) = StylusPalm.onPointerDown(withStylus, 3, StylusPalm.PointerType.TOUCH, touchArea = 100f, config = highThreshold)
        assertTrue("same touch processed with high threshold", process2)
    }

    @Test
    fun `palm rejection can be disabled`() {
        val disabled = StylusPalm.Config(enabled = false)
        val withStylus = emptyState.withStylus(1)

        val (_, process) = StylusPalm.onPointerDown(withStylus, 2, StylusPalm.PointerType.TOUCH, touchArea = 1000f, config = disabled)
        assertTrue("large touch processed when disabled", process)
    }

    @Test
    fun `mouse and eraser pointers always processed`() {
        val withStylus = emptyState.withStylus(1)

        val (_, processMouse) = StylusPalm.onPointerDown(withStylus, 2, StylusPalm.PointerType.MOUSE, config = config)
        assertTrue("mouse processed", processMouse)

        val (_, processEraser) = StylusPalm.onPointerDown(withStylus, 3, StylusPalm.PointerType.ERASER, config = config)
        assertTrue("eraser processed", processEraser)
    }

    @Test
    fun `touch area from major or minor axes`() {
        // 10mm x 10mm ≈ 100 dp² on mdpi
        val area = StylusPalm.touchArea(10f, 10f)
        assertTrue(area > 78f && area < 79f)

        // Circular approximation: size=10
        val area2 = StylusPalm.touchArea(10f)
        assertEquals(area, area2, 0.01f)
    }

    @Test
    fun `max stylus pointers enforced`() {
        val strictConfig = StylusPalm.Config(maxStylusPointers = 1)
        val withStylus = emptyState.withStylus(1)

        val (_, process) = StylusPalm.onPointerDown(withStylus, 2, StylusPalm.PointerType.STYLUS, config = strictConfig)
        assertFalse("second stylus rejected", process)
    }
}
package com.example.readflow.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * RP-150 (F9.1): the jump slot is single-shot — post fills it, consume clears
 * it, a blank id is ignored, and a newer post replaces an unconsumed one.
 */
class AnnotationJumpBusTest {

    private val bus = AnnotationJumpBus()

    @Test
    fun postThenConsume_isSingleShot() {
        bus.post("a1")
        assertEquals("a1", bus.annotationId.value)
        bus.consume()
        assertNull(bus.annotationId.value)
    }

    @Test
    fun blankId_isIgnored() {
        bus.post("  ")
        assertNull(bus.annotationId.value)
    }

    @Test
    fun newerPost_replacesUnconsumedSlot() {
        bus.post("a1")
        bus.post("a2")
        assertEquals("a2", bus.annotationId.value)
    }
}

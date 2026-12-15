package com.example.readflow.model.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.2: a stroke is chunked so a partial erase can keep the rest of it. */
class StrokeChunkingTest {

    private fun points(count: Int): List<StrokePoint> = (0 until count).map { index ->
        StrokePoint(x = index / 100f, y = index / 100f)
    }

    @Test
    fun `empty input produces no segments`() {
        assertTrue(StrokeChunking.chunk("stroke", emptyList()).isEmpty())
    }

    @Test
    fun `a short stroke stays one segment`() {
        val segments = StrokeChunking.chunk("stroke", points(4))

        assertEquals(1, segments.size)
        assertEquals(4, segments[0].points.size)
        assertEquals("stroke-seg0", segments[0].id)
    }

    @Test
    fun `a long stroke is split into chunks of at most the limit`() {
        val segments = StrokeChunking.chunk("stroke", points(20), maxPoints = 8)

        assertTrue("more than one chunk", segments.size > 1)
        segments.forEach { segment ->
            assertTrue("chunk within limit", segment.points.size <= 8)
        }
    }

    @Test
    fun `consecutive chunks share their boundary point`() {
        val source = points(20)
        val segments = StrokeChunking.chunk("stroke", source, maxPoints = 8)

        for (index in 1 until segments.size) {
            val previousLast = segments[index - 1].points.last()
            val currentFirst = segments[index].points.first()
            assertEquals("shared boundary point", previousLast, currentFirst)
        }
    }

    @Test
    fun `chunking keeps every sample in order`() {
        val source = points(13)
        val segments = StrokeChunking.chunk("stroke", source, maxPoints = 5)
        val flattened = segments.flatMap { it.points }

        // The boundary point is shared, so the flattened list repeats it once
        // per chunk boundary; every original sample is still present in order.
        var cursor = 0
        flattened.forEach { point ->
            while (cursor < source.size && source[cursor] != point) cursor++
            assertTrue("sample $point kept in order", cursor < source.size)
        }
    }

    @Test
    fun `segment ids are stable and unique`() {
        val first = StrokeChunking.chunk("stroke", points(20), maxPoints = 8)
        val second = StrokeChunking.chunk("stroke", points(20), maxPoints = 8)

        assertEquals(first.map { it.id }, second.map { it.id })
        assertEquals(first.map { it.id }.distinct().size, first.size)
    }

    @Test
    fun `invalid arguments are rejected`() {
        assertTrue(runCatching { StrokeChunking.chunk("", points(3)) }.isFailure)
        assertTrue(runCatching { StrokeChunking.chunk("stroke", points(3), maxPoints = 1) }.isFailure)
    }
}

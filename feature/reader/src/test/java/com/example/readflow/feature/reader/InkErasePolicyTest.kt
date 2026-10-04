package com.example.readflow.feature.reader

import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-129 (Issue #9): the eraser used to report a stroke once per ink point
 * under the radius on every motion event, and each report was a full
 * repository read plus a soft-delete write in the ViewModel. These tests pin
 * the write count: exactly one delete per stroke per gesture.
 */
class InkErasePolicyTest {

    private fun stroke(vararg xs: Float) = InkStroke(
        points = xs.map { NormPoint(it, 0.5f) },
        widthDp = 8f,
        colorArgb = 0xFF112233.toInt(),
    )

    private fun erase(
        strokes: List<InkStroke>,
        hitX: Float,
        hitY: Float,
        erased: MutableSet<InkStroke>,
    ) = InkErasePolicy.strokesToErase(
        strokes = strokes,
        hitX = hitX,
        hitY = hitY,
        canvasWidth = 100f,
        canvasHeight = 100f,
        radiusPx = 10f,
        erased = erased,
    )

    @Test
    fun `ten points of one stroke hit by one event produce a single delete`() {
        val s = stroke(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
        val erased = mutableSetOf<InkStroke>()
        assertEquals(listOf(s), erase(listOf(s), 50f, 50f, erased))
    }

    @Test
    fun `ten motion events over one stroke delete it exactly once`() {
        val s = stroke(0.5f)
        val erased = mutableSetOf<InkStroke>()
        var writes = 0
        repeat(10) { writes += erase(listOf(s), 50f, 50f, erased).size }
        assertEquals(1, writes)
    }

    @Test
    fun `two strokes under one hit each delete once`() {
        val a = stroke(0.5f)
        val b = stroke(0.5001f)
        val erased = mutableSetOf<InkStroke>()
        var writes = 0
        repeat(5) { writes += erase(listOf(a, b), 50f, 50f, erased).size }
        assertEquals(2, writes)
    }

    @Test
    fun `a new gesture erases the stroke again`() {
        val s = stroke(0.5f)
        assertEquals(listOf(s), erase(listOf(s), 50f, 50f, mutableSetOf()))
        assertEquals(listOf(s), erase(listOf(s), 50f, 50f, mutableSetOf()))
    }

    @Test
    fun `a stroke missed by the first hit still erases when the eraser reaches it`() {
        val s = stroke(0.5f)
        val erased = mutableSetOf<InkStroke>()
        assertEquals(emptyList<InkStroke>(), erase(listOf(s), 10f, 10f, erased))
        assertEquals(listOf(s), erase(listOf(s), 50f, 50f, erased))
    }

    @Test
    fun `a stroke is erased when only one of its points is under the radius`() {
        val s = stroke(0.99f, 0.5f)
        val erased = mutableSetOf<InkStroke>()
        assertEquals(listOf(s), erase(listOf(s), 50f, 50f, erased))
    }
}

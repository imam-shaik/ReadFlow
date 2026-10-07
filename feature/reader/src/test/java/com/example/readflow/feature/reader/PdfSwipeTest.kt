package com.example.readflow.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * RP-139 (F8): the paged-mode swipe - a deliberate horizontal drag turns the
 * page in the direction the finger travelled (left = forward, right = back),
 * and anything shorter than the threshold is scroll noise, never a turn.
 */
class PdfSwipeTest {

    private val threshold = 48f

    @Test
    fun dragPastThreshold_turnsInSwipeDirection() {
        assertEquals("finger left advances", SwipeTurn.NEXT, swipeTurn(-320f, threshold))
        assertEquals("finger right goes back", SwipeTurn.PREVIOUS, swipeTurn(640f, threshold))
    }

    @Test
    fun exactThreshold_countsAsASwipe() {
        assertEquals("at the threshold, forward", SwipeTurn.NEXT, swipeTurn(-threshold, threshold))
        assertEquals("at the threshold, back", SwipeTurn.PREVIOUS, swipeTurn(threshold, threshold))
    }

    @Test
    fun shortDrag_isNotASwipe() {
        assertNull("no movement", swipeTurn(0f, threshold))
        assertNull("just short of the threshold, left", swipeTurn(-47.99f, threshold))
        assertNull("just short of the threshold, right", swipeTurn(47.99f, threshold))
        assertNull("touch slop only", swipeTurn(-18f, threshold))
    }
}

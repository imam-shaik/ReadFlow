package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F6 acceptance criteria: every formula tested (first/last/1-page/zero/missing). */
class ProgressMathTest {

    @Test
    fun `first page has no pages left beyond total`() {
        assertEquals(253, ProgressMath.pagesLeft(currentPage = 1, totalPages = 254))
    }

    @Test
    fun `last page has zero pages left`() {
        assertEquals(0, ProgressMath.pagesLeft(currentPage = 254, totalPages = 254))
    }

    @Test
    fun `stale current page beyond total clamps to zero`() {
        assertEquals(0, ProgressMath.pagesLeft(currentPage = 300, totalPages = 254))
    }

    @Test
    fun `missing totals yield zero pages left`() {
        assertEquals(0, ProgressMath.pagesLeft(currentPage = 1, totalPages = 0))
    }

    @Test
    fun `one page book is 100 percent on page one`() {
        assertEquals(100, ProgressMath.percent(fraction = 1f))
    }

    @Test
    fun `percent ignores stale fractions outside the valid range`() {
        assertEquals(0, ProgressMath.percent(fraction = -0.4f))
        assertEquals(100, ProgressMath.percent(fraction = 1.7f))
    }

    @Test
    fun `zero-length book is zero percent`() {
        assertEquals(0, ProgressMath.percent(fraction = 0f))
    }

    @Test
    fun `time left rounds up part minutes`() {
        // 500 words at 230 wpm = 2.17 min → 3 minutes (a part-minute still needs its minute)
        assertEquals(3, ProgressMath.timeLeftMinutes(wordsLeft = 500, wpm = 230))
    }

    @Test
    fun `time left at exact division is exact`() {
        assertEquals(2, ProgressMath.timeLeftMinutes(wordsLeft = 460, wpm = 230))
    }

    @Test
    fun `time left guards zero and negative inputs`() {
        assertEquals(0, ProgressMath.timeLeftMinutes(wordsLeft = 0, wpm = 230))
        assertEquals(0, ProgressMath.timeLeftMinutes(wordsLeft = 100, wpm = 0))
        assertEquals(0, ProgressMath.timeLeftMinutes(wordsLeft = -5, wpm = 230))
    }

    @Test
    fun `words left from total and fraction`() {
        assertEquals(500, ProgressMath.wordsLeft(totalWords = 1_000, fraction = 0.5f))
        assertEquals(0, ProgressMath.wordsLeft(totalWords = 1_000, fraction = 1f))
    }

    @Test
    fun `words left with missing totals is zero`() {
        assertEquals(0, ProgressMath.wordsLeft(totalWords = null, fraction = 0.2f))
    }

    @Test
    fun `completion at last page`() {
        assertTrue(ProgressMath.isCompleted(currentPage = 254, totalPages = 254, fraction = 0.98f))
    }

    @Test
    fun `completion at 98 percent`() {
        assertTrue(ProgressMath.isCompleted(currentPage = 1, totalPages = 254, fraction = 0.98f))
    }

    @Test
    fun `not completed below threshold`() {
        assertFalse(ProgressMath.isCompleted(currentPage = 1, totalPages = 254, fraction = 0.97f))
    }

    @Test
    fun `missing totals never auto-complete`() {
        assertFalse(ProgressMath.isCompleted(currentPage = 1, totalPages = 0, fraction = 1f))
    }

    @Test
    fun `one page book completes on page one`() {
        assertTrue(ProgressMath.isCompleted(currentPage = 1, totalPages = 1, fraction = 1f))
    }
}

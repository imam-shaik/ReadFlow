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

    // ---- D7/F6 reflow progress ------------------------------------------

    @Test
    fun `reflow percent comes from total progression, not the locator position`() {
        // A locator can carry a position while totalProgression is the truth
        // (and vice versa) — the fraction must follow totalProgression.
        val snapshot = ProgressMath.reflowSnapshot(
            position = 107,
            totalProgression = 0.25,
            totalPositions = 254,
        )
        assertEquals(0.25f, snapshot.fraction, EPSILON)
        assertEquals(25, ProgressMath.percent(snapshot.fraction))
        // 25 % of 254 positions = page 64 (0-based 63 + 1).
        assertEquals(64, snapshot.currentPage)
        assertEquals(254, snapshot.totalPages)
    }

    @Test
    fun `reflow page derived from progression clamps to the last page`() {
        val end = ProgressMath.reflowSnapshot(position = null, totalProgression = 1.0, totalPositions = 254)
        assertEquals(254, end.currentPage)
        assertEquals(1f, end.fraction, EPSILON)

        val past = ProgressMath.reflowSnapshot(position = null, totalProgression = 1.7, totalPositions = 254)
        assertEquals(254, past.currentPage)
        assertEquals(1f, past.fraction, EPSILON)
    }

    @Test
    fun `reflow falls back to the position when progression is missing`() {
        val snapshot = ProgressMath.reflowSnapshot(
            position = 106,
            totalProgression = null,
            totalPositions = 254,
        )
        assertEquals(107, snapshot.currentPage)
        // 106 of 254 pages read → 41 %, never the off-by-one 42 %.
        assertEquals(41, ProgressMath.percent(snapshot.fraction))
    }

    @Test
    fun `reflow keeps the percent when no positions are resolvable`() {
        val snapshot = ProgressMath.reflowSnapshot(position = null, totalProgression = 0.42, totalPositions = 0)
        assertEquals(0, snapshot.currentPage)
        assertEquals(0, snapshot.totalPages)
        assertEquals(42, ProgressMath.percent(snapshot.fraction))
    }

    @Test
    fun `reflow without position or progression is honestly empty`() {
        val snapshot = ProgressMath.reflowSnapshot(position = null, totalProgression = null, totalPositions = 120)
        assertEquals(0, snapshot.currentPage)
        assertEquals(120, snapshot.totalPages)
        assertEquals(0, ProgressMath.percent(snapshot.fraction))
    }

    @Test
    fun `reflow clamps a stale position beyond the book`() {
        val snapshot = ProgressMath.reflowSnapshot(position = 900, totalProgression = null, totalPositions = 254)
        assertEquals(254, snapshot.currentPage)
        assertEquals(1f, snapshot.fraction, EPSILON)
    }

    @Test
    fun `reflow ignores a non-finite progression`() {
        val snapshot = ProgressMath.reflowSnapshot(
            position = 9,
            totalProgression = Double.NaN,
            totalPositions = 100,
        )
        assertEquals(10, snapshot.currentPage)
        assertEquals(0.09f, snapshot.fraction, EPSILON)
    }

    // ---- WS-7 PDF progress ----------------------------------------------

    @Test
    fun `pdf percent counts the current page from its top, not past it`() {
        // Page 107 of 254 scrolled to the top: 106/254 → 41 %, not 107/254 → 42 %.
        val fraction = ProgressMath.pdfFraction(pageIndex = 106, yFraction = 0f, totalPages = 254)
        assertEquals(41, ProgressMath.percent(fraction))
    }

    @Test
    fun `pdf fraction advances with the in-page scroll`() {
        val middle = ProgressMath.pdfFraction(pageIndex = 106, yFraction = 0.5f, totalPages = 254)
        assertEquals(106.5f / 254f, middle, EPSILON)
    }

    @Test
    fun `pdf fraction reaches one at the bottom of the last page`() {
        val fraction = ProgressMath.pdfFraction(pageIndex = 253, yFraction = 1f, totalPages = 254)
        assertEquals(1f, fraction, EPSILON)
        assertTrue(ProgressMath.isCompleted(currentPage = 254, totalPages = 254, fraction = fraction))
    }

    @Test
    fun `reaching the last page reports completion even at its top`() {
        // User contract (issue #7): on the final page there is nothing left to
        // page toward — a 2-page book on page 2 must read 100 %, not 50 %.
        assertEquals(1f, ProgressMath.pdfFraction(pageIndex = 1, yFraction = 0f, totalPages = 2), EPSILON)
        assertEquals(1f, ProgressMath.pdfFraction(pageIndex = 253, yFraction = 0.3f, totalPages = 254), EPSILON)
        val fraction = ProgressMath.pdfFraction(pageIndex = 1, yFraction = 0f, totalPages = 2)
        assertTrue(ProgressMath.isCompleted(currentPage = 2, totalPages = 2, fraction = fraction))
    }

    @Test
    fun `pdf fraction is zero on the first page`() {
        assertEquals(0f, ProgressMath.pdfFraction(pageIndex = 0, yFraction = 0f, totalPages = 254), EPSILON)
    }

    @Test
    fun `one page book is complete as soon as it is opened`() {
        assertEquals(1f, ProgressMath.pdfFraction(pageIndex = 0, yFraction = 0f, totalPages = 1), EPSILON)
    }

    @Test
    fun `pdf fraction guards missing totals and stale inputs`() {
        assertEquals(0f, ProgressMath.pdfFraction(pageIndex = 5, yFraction = 0.5f, totalPages = 0), EPSILON)
        assertEquals(0f, ProgressMath.pdfFraction(pageIndex = -3, yFraction = -1f, totalPages = 254), EPSILON)
        // Page past the end clamps into the book instead of reporting > 100 %.
        assertEquals(1f, ProgressMath.pdfFraction(pageIndex = 999, yFraction = 1f, totalPages = 254), EPSILON)
    }

    private companion object {
        const val EPSILON = 0.0001f
    }
}

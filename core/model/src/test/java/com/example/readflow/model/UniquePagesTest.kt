package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WS-13.7: unique-page counting rules (display >= 3 s + forward navigation). */
class UniquePagesTest {

    @Test
    fun `page shown less than threshold is never credited`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(page = 1, nowMs = 0, forward = true)
        tracker = tracker.onPageShown(page = 2, nowMs = UniquePages.MIN_DISPLAY_MS - 1, forward = true)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `page shown at threshold is credited on forward move`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(1, 0, forward = true)
        tracker = tracker.onPageShown(2, UniquePages.MIN_DISPLAY_MS, forward = true)
        assertEquals(1, tracker.count)
        tracker = tracker.flush(UniquePages.MIN_DISPLAY_MS * 2)
        assertEquals(2, tracker.count)
    }

    @Test
    fun `backwards navigation never credits the page left behind`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(5, 0, forward = true)
        tracker = tracker.onPageShown(4, UniquePages.MIN_DISPLAY_MS * 10, forward = false)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `page entered backwards is never credited even when left forwards`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(5, 0, forward = true)
        // Arriving on 4 by going back: 4 was not "reached by forward
        // navigation", so the spec's unique-page rule excludes it.
        tracker = tracker.onPageShown(4, 1_000, forward = false)
        // Leaving 4 forward after a long dwell must still credit nothing.
        tracker = tracker.onPageShown(5, 1_000 + UniquePages.MIN_DISPLAY_MS * 3, forward = true)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `page entered forwards is credited when it is left forwards in time`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(5, 0, forward = false)
        tracker = tracker.onPageShown(4, 1_000, forward = true)
        tracker = tracker.onPageShown(5, 1_000 + UniquePages.MIN_DISPLAY_MS * 2, forward = true)
        assertEquals(1, tracker.count)
    }

    @Test
    fun `flush does not credit a backwards entered page`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(5, 0, forward = true)
        tracker = tracker.onPageShown(4, 1_000, forward = false)
        tracker = tracker.flush(1_000 + UniquePages.MIN_DISPLAY_MS * 4)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `rereading the same page does not double count`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(1, 0, forward = true)
        tracker = tracker.onPageShown(2, UniquePages.MIN_DISPLAY_MS, forward = true)
        tracker = tracker.onPageShown(1, UniquePages.MIN_DISPLAY_MS * 2, forward = false)
        tracker = tracker.onPageShown(2, UniquePages.MIN_DISPLAY_MS * 3, forward = true)
        tracker = tracker.flush(UniquePages.MIN_DISPLAY_MS * 4)
        assertEquals(2, tracker.count)
    }

    @Test
    fun `fast skimming through pages credits nothing`() {
        var tracker = UniquePages.Tracker()
        var now = 0L
        for (page in 1..50) {
            tracker = tracker.onPageShown(page, now, forward = true)
            now += UniquePages.MIN_DISPLAY_MS - 1
        }
        tracker = tracker.flush(now)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `flush credits the trailing page when threshold met`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(9, 0, forward = true)
        tracker = tracker.flush(UniquePages.MIN_DISPLAY_MS)
        assertEquals(1, tracker.count)
    }

    @Test
    fun `flush below threshold credits nothing`() {
        var tracker = UniquePages.Tracker()
        tracker = tracker.onPageShown(9, 0, forward = true)
        tracker = tracker.flush(UniquePages.MIN_DISPLAY_MS - 1)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `empty tracker flush is a no-op`() {
        val tracker = UniquePages.Tracker().flush(1000)
        assertEquals(0, tracker.count)
    }

    @Test
    fun `mixed session accumulates only qualifying pages`() {
        var tracker = UniquePages.Tracker()
        // 1 shown 4 s then forward → credited
        tracker = tracker.onPageShown(1, 0, forward = true)
        tracker = tracker.onPageShown(2, 4_000, forward = true)
        // 2 shown 1 s then forward → not credited
        tracker = tracker.onPageShown(3, 5_000, forward = true)
        // 3 shown 10 s then backward → not credited
        tracker = tracker.onPageShown(2, 15_000, forward = false)
        // 2 shown 1 s then forward → not credited
        tracker = tracker.onPageShown(4, 16_000, forward = true)
        // 4 shown 10 s, flush → credited
        tracker = tracker.flush(26_000)
        assertEquals(setOf(1, 4), tracker.uniquePages)
    }

    @Test
    fun `sequential reading session counts every page once`() {
        var tracker = UniquePages.Tracker()
        var now = 0L
        for (page in 1..100) {
            tracker = tracker.onPageShown(page, now, forward = true)
            now += 4_000
        }
        tracker = tracker.flush(now)
        assertEquals(100, tracker.count)
        assertFalse(tracker.uniquePages.isEmpty())
        assertTrue(tracker.uniquePages.all { it in 1..100 })
    }
}

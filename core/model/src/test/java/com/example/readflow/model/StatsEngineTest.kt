package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for pure stats accumulation (spec F12). */
class StatsEngineTest {

    private val day = "2026-09-24"

    @Test
    fun merge_startsFromZeroWhenNoPreviousDay() {
        val merged = StatsEngine.merge(null, day, addActiveMs = 5 * GoalEngine.MS_PER_MINUTE, addPages = 2, addWords = 0, addSessions = 1)
        assertEquals(day, merged.localDate)
        assertEquals(5 * GoalEngine.MS_PER_MINUTE, merged.activeMs)
        assertEquals(2, merged.pages)
        assertEquals(1, merged.sessions)
        assertFalse(merged.goalMet)
    }

    @Test
    fun merge_accumulatesDeltas() {
        val first = StatsEngine.merge(null, day, 60_000, 1, 0, 1)
        val second = StatsEngine.merge(first, day, 60_000, 3, 10, 0)
        assertEquals(120_000, second.activeMs)
        assertEquals(4, second.pages)
        assertEquals(10, second.words)
        assertEquals(1, second.sessions)
    }

    @Test
    fun merge_goalMetFlipsWhenQualifyingByPages() {
        val quiet = StatsEngine.merge(null, day, 60_000, 1, 0, 1)
        assertFalse(quiet.goalMet)
        val pages = StatsEngine.merge(quiet, day, 0, GoalEngine.MIN_QUALIFYING_PAGES, 0, 0)
        assertTrue(pages.goalMet)
        val minutes = StatsEngine.merge(quiet, day, GoalEngine.MIN_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE, 0, 0, 0)
        assertTrue(minutes.goalMet)
    }

    @Test
    fun merge_neverGoesNegative() {
        val merged = StatsEngine.merge(null, day, addActiveMs = -50, addPages = -3, addWords = -1, addSessions = -2)
        assertEquals(0, merged.activeMs)
        assertEquals(0, merged.pages)
        assertEquals(0, merged.words)
        assertEquals(0, merged.sessions)
    }

    @Test
    fun minutesOf_roundsDown() {
        assertEquals(0, StatsEngine.minutesOf(59_999))
        assertEquals(10, StatsEngine.minutesOf(10 * GoalEngine.MS_PER_MINUTE))
    }
}

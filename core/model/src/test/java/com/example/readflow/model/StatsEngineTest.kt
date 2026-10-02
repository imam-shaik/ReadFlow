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
        // RP-031: the default bar is 5 minutes — exactly 5 qualifies (was: fixed 10).
        assertTrue(merged.goalMet)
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
        val minutes = StatsEngine.merge(quiet, day, GoalEngine.DEFAULT_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE, 0, 0, 0)
        assertTrue(minutes.goalMet)
    }

    /** RP-031: merge forwards the goal's minutes into the qualify bar. */
    @Test
    fun merge_goalMet_usesGoalMinutesThreshold() {
        val merged = StatsEngine.merge(
            null,
            day,
            addActiveMs = 7 * GoalEngine.MS_PER_MINUTE,
            addPages = 0,
            addWords = 0,
            addSessions = 1,
            goalMinutes = 10,
        )
        assertTrue("7 min against a 10-min goal qualifies (RP-031)", merged.goalMet)
        // Same session without a goal keeps the default 5-minute bar (qualifies too)…
        val noGoal = StatsEngine.merge(
            null,
            day,
            addActiveMs = 4 * GoalEngine.MS_PER_MINUTE,
            addPages = 0,
            addWords = 0,
            addSessions = 1,
            goalMinutes = null,
        )
        assertFalse("4 min with no goal is under the 5-minute default", noGoal.goalMet)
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

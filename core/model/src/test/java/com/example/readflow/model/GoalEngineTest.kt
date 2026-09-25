package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Unit tests for pure goal logic (spec F11, AGENTS rule 7). */
class GoalEngineTest {

    private val monday = LocalDate.of(2026, 9, 21) // a Monday

    @Test
    fun qualifies_byMinutes() {
        assertTrue(GoalEngine.qualifies(GoalEngine.MIN_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE, 0))
        assertFalse(GoalEngine.qualifies(GoalEngine.MIN_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE - 1, 0))
    }

    @Test
    fun qualifies_byPages_evenWithFewMinutes() {
        assertTrue(GoalEngine.qualifies(60_000L, GoalEngine.MIN_QUALIFYING_PAGES))
        assertFalse(GoalEngine.qualifies(60_000L, GoalEngine.MIN_QUALIFYING_PAGES - 1))
    }

    @Test
    fun goalStatus_doneAtThreshold() {
        assertEquals(GoalStatus.ACTIVE, GoalEngine.goalStatus(6, 7))
        assertEquals(GoalStatus.DONE, GoalEngine.goalStatus(7, 7))
        assertEquals(GoalStatus.ACTIVE, GoalEngine.goalStatus(0, 0))
    }

    @Test
    fun pace_countsAchievedDaysSinceStart() {
        val days = setOf(monday, monday.plusDays(1), monday.plusDays(3))
        val pace = GoalEngine.pace(monday, monday.plusDays(3), days, goalDays = 5)
        assertEquals(3, pace.achievedDays)
        assertEquals(4, pace.expectedDays)
        assertFalse(pace.goalMet)
        assertFalse(pace.onPace)
    }

    @Test
    fun pace_goalMet() {
        val days = setOf(monday, monday.plusDays(1), monday.plusDays(2))
        val pace = GoalEngine.pace(monday, monday.plusDays(2), days, goalDays = 3)
        assertTrue(pace.goalMet)
        assertTrue(pace.onPace)
    }

    @Test
    fun streak_consecutiveDays() {
        val days = setOf(monday.minusDays(3), monday, monday.plusDays(1))
        // gap before monday breaks it; from today=monday+1 streak = 2
        assertEquals(2, GoalEngine.currentStreak(monday.plusDays(1), days))
        // streak survives an unfinished today (today not yet in daysRead)
        assertEquals(2, GoalEngine.currentStreak(monday.plusDays(2), days))
        assertEquals(0, GoalEngine.currentStreak(monday.minusDays(10), days))
    }

    @Test
    fun dayMask_mondayBit0() {
        assertTrue(GoalEngine.dayMatches(GoalEngine.defaultDaysMask(), monday))
        assertFalse(GoalEngine.dayMatches(0b0000001, monday.plusDays(1))) // Tuesday not set
        assertTrue(GoalEngine.dayMatches(0b0000010, monday.plusDays(1)))
    }

    @Test
    fun deltaPages_neverNegative() {
        assertEquals(0, GoalEngine.deltaPages(3, 10))
        assertEquals(7, GoalEngine.deltaPages(17, 10))
    }
}

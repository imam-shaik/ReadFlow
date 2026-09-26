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

    // ---- F12.2 calculation -------------------------------------------------

    private val mondayBase = LocalDate.of(2026, 9, 21) // a Monday

    @Test
    fun calculation_dailyTarget_isCeilOfRemainingOverReadingDays() {
        // Start Monday, target next Sunday (7 days, all selected): 13 pages over 7 days → 2/day.
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 13,
            pagesReadSinceStart = 0,
            minutesPerPage = 2.0,
        )
        assertEquals(7, calc.readingDaysLeft)
        assertEquals(2, calc.dailyTargetPages)
        assertEquals(4, calc.dailyMinutes) // ceil(2 pages × 2 min)
        assertEquals(0, calc.daysSinceStart)
    }

    @Test
    fun calculation_targetDate_constrainsReadingDays() {
        // Fri → next Mon with weekdays-only mask: Fri, Sat?, no — mask Mon-Fri ⇒ Fri+Mon = 2 days.
        val friday = LocalDate.of(2026, 9, 25)
        val nextMonday = LocalDate.of(2026, 9, 28)
        val calc = GoalEngine.calculation(
            today = friday,
            startDay = friday,
            targetDays = null,
            targetDate = nextMonday,
            readingDaysMask = GoalEngine.MASK_WEEKDAYS_MON_FRI,
            currentPage = 0,
            startPage = 0,
            totalPages = 100,
            pagesReadSinceStart = 0,
            minutesPerPage = 2.0,
        )
        assertEquals(2, calc.readingDaysLeft)
        assertEquals(50, calc.dailyTargetPages)
    }

    @Test
    fun calculation_daysSinceStart_countsCalendarDays() {
        val calc = GoalEngine.calculation(
            today = mondayBase.plusDays(5),
            startDay = mondayBase,
            targetDays = 30,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 40,
            startPage = 0,
            totalPages = 200,
            pagesReadSinceStart = 40,
            minutesPerPage = 2.0,
        )
        assertEquals(5, calc.daysSinceStart)
        assertEquals(40, calc.pagesSinceStart)
    }

    @Test
    fun calculation_doneWhenNoPagesRemain() {
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 100,
            startPage = 0,
            totalPages = 100,
            pagesReadSinceStart = 100,
            minutesPerPage = 2.0,
        )
        assertEquals(GoalProgress.DONE, calc.progressState)
        assertEquals(0, calc.dailyMinutes)
    }

    @Test
    fun calculation_unselectedDaysNeitherExtendNorBreak() {
        // Weekends-only mask, Sunday start: only Sunday counts in [Sun, Sun].
        val sunday = LocalDate.of(2026, 9, 27)
        val calc = GoalEngine.calculation(
            today = sunday,
            startDay = sunday,
            targetDays = 1,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_WEEKENDS,
            currentPage = 0,
            startPage = 0,
            totalPages = 10,
            pagesReadSinceStart = 0,
            minutesPerPage = 1.0,
        )
        assertEquals(1, calc.readingDaysLeft)
        assertEquals(10, calc.dailyTargetPages)
    }
}

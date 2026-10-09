package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Unit tests for pure goal logic (spec F12, AGENTS rule 7). */
class GoalEngineTest {

    private val monday = LocalDate.of(2026, 9, 21) // a Monday

    @Test
    fun qualifies_byMinutes_defaultThreshold() {
        assertTrue(GoalEngine.qualifies(GoalEngine.DEFAULT_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE, 0))
        assertFalse(GoalEngine.qualifies(GoalEngine.DEFAULT_QUALIFYING_MINUTES * GoalEngine.MS_PER_MINUTE - 1, 0))
    }

    /** RP-031 counterexample: 7 minutes against a 10-minute goal must qualify. */
    @Test
    fun qualifies_sevenMinutesAgainstTenMinuteGoal_qualifies() {
        assertTrue(
            "7 min vs a 10-goal qualifies — threshold is min(goal, default) (RP-031)",
            GoalEngine.qualifies(7 * GoalEngine.MS_PER_MINUTE, 0, goalMinutes = 10),
        )
    }

    @Test
    fun qualifies_goalMinutesBelowDefault_lowersTheBar_onlyUpToDefault() {
        // A 3-minute goal qualifies at its own bar…
        assertTrue(GoalEngine.qualifies(3 * GoalEngine.MS_PER_MINUTE, 0, goalMinutes = 3))
        assertFalse(GoalEngine.qualifies(3 * GoalEngine.MS_PER_MINUTE - 1, 0, goalMinutes = 3))
        // …but goals at or above the default keep the default bar (4 min vs 10-goal: no).
        assertFalse(GoalEngine.qualifies(4 * GoalEngine.MS_PER_MINUTE, 0, goalMinutes = 10))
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

    /**
     * RP-032 / F10: "unselected days neither extend nor break the streak".
     * Two clean weeks Mon–Fri with weekends unselected: the old mask-blind walk
     * stopped at the first unread Sunday (0 from the following Monday); the
     * masked walk skips the weekend entirely and reports all 10 days.
     */
    @Test
    fun streak_unselectedDaysAreSkipped_notCountedAsMissed() {
        val week1 = (0L..4L).map { monday.plusDays(it) } // Mon 21 → Fri 25 Sep
        val week2 = (0L..4L).map { monday.plusDays(7 + it) } // Mon 28 → Fri 2 Oct
        val daysRead = (week1 + week2).toSet()
        val followingMonday = monday.plusDays(14)
        val secondFriday = monday.plusDays(11)

        assertEquals(
            "10 weekdays with weekends unselected = 10, not 0 (RP-032)",
            10,
            GoalEngine.currentStreak(followingMonday, daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI),
        )
        // The every-day mask still breaks at the first missed weekend (5 = week 2 only).
        assertEquals(5, GoalEngine.currentStreak(secondFriday, daysRead))
    }

    /** A selected day the reader missed really does break the streak. */
    @Test
    fun streak_selectedMissedDayBreaks() {
        val daysRead = setOf(monday, monday.plusDays(1), monday.plusDays(3))
        // Wednesday selected and unread → the walk stops there (Thursday = 1).
        assertEquals(
            1,
            GoalEngine.currentStreak(monday.plusDays(3), daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI),
        )
    }

    /** An unselected "today" is neither a read day nor a missed day. */
    @Test
    fun streak_unselectedToday_doesNotBreak() {
        val daysRead = (0L..4L).map { monday.plusDays(it) }.toSet()
        val saturday = monday.plusDays(5)
        assertEquals(
            5,
            GoalEngine.currentStreak(saturday, daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI),
        )
    }

    /** The one-day grace for an unfinished *selected* today survives the mask walk. */
    @Test
    fun streak_unfinishedSelectedToday_keepsPreviousStreak() {
        // Fri 18 Sep read, weekend unselected, Mon 21 read → today (Tue) unfinished.
        val daysRead = setOf(monday.minusDays(3), monday)
        assertEquals(
            2,
            GoalEngine.currentStreak(monday.plusDays(1), daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI),
        )
        // Same data under the every-day mask: Sunday is selected and missed → break.
        assertEquals(1, GoalEngine.currentStreak(monday.plusDays(1), daysRead))
    }

    // ---- RP-033: longest streak ---------------------------------------------

    @Test
    fun longestStreak_emptyHistory_isZero() {
        assertEquals(0, GoalEngine.longestStreak(emptySet()))
        assertEquals(0, GoalEngine.longestStreak(emptySet(), GoalEngine.MASK_WEEKDAYS_MON_FRI))
        // Nothing can ever be selected → no qualifying run exists.
        assertEquals(0, GoalEngine.longestStreak(setOf(monday), daysMask = 0))
    }

    @Test
    fun longestStreak_picksTheLongestRun_notTheLastOne() {
        val shortRun = (0L..2L).map { monday.plusDays(it) } // Mon..Wed = 3
        val longRun = (7L..11L).map { monday.plusDays(it) } // next Mon..Fri = 5
        val daysRead = (shortRun + longRun).toSet()

        assertEquals(5, GoalEngine.longestStreak(daysRead))
        assertEquals(3, GoalEngine.longestStreak(shortRun.toSet()))
        assertEquals(1, GoalEngine.longestStreak(setOf(monday)))
    }

    /** RP-032 semantics carry over: an unselected stretch never breaks a run. */
    @Test
    fun longestStreak_unselectedDaysBridgeAcrossRuns() {
        val friday = monday.plusDays(4)
        val nextMonday = monday.plusDays(7)
        val daysRead = setOf(friday, nextMonday)
        // Two selected days bridged by an unselected weekend = one run of 2.
        assertEquals(2, GoalEngine.longestStreak(daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI))
        // Under the every-day mask the weekend is selected and missed → two runs of 1.
        assertEquals(1, GoalEngine.longestStreak(daysRead))
    }

    /** A selected day that was missed ends the run (month boundary included). */
    @Test
    fun longestStreak_selectedMissedDaySplitsRuns_acrossMonthBoundary() {
        val febLast = LocalDate.of(2027, 2, 26) // Friday
        val run = listOf(febLast, febLast.plusDays(1), febLast.plusDays(2)) // Fri..Sun
        val after = listOf(LocalDate.of(2027, 3, 2), LocalDate.of(2027, 3, 3)) // Tue, Wed
        val daysRead = (run + after).toSet()

        // Every-day mask: Mon 1 Mar 2027 is selected and missed → runs of 3 and 2.
        assertEquals(3, GoalEngine.longestStreak(daysRead))
        // Weekday mask: Sat/Sun are skipped, but Mon 1 Mar is selected+missed → 2.
        assertEquals(2, GoalEngine.longestStreak(daysRead, GoalEngine.MASK_WEEKDAYS_MON_FRI))
        // Add the Monday → one continuous 5-day weekday run (Fri, Mon..Wed = 4? no:
        // Fri 26, Sat/Sun unselected, Mon 1, Tue 2, Wed 3 → 4 selected days).
        assertEquals(
            4,
            GoalEngine.longestStreak(daysRead + LocalDate.of(2027, 3, 1), GoalEngine.MASK_WEEKDAYS_MON_FRI),
        )
    }

    /** LocalDate arithmetic is zone-independent: a DST day is still one day. */
    @Test
    fun longestStreak_dstTransitionDayCountsAsOneDay() {
        // Sunday 29 Mar 2026 (EU spring-forward) and its neighbours.
        val dstSunday = LocalDate.of(2026, 3, 29)
        val days = listOf(dstSunday.minusDays(2), dstSunday.minusDays(1), dstSunday, dstSunday.plusDays(1))
        assertEquals(4, GoalEngine.longestStreak(days.toSet()))
        // And the day the clocks fall back (Sun 25 Oct 2026) behaves identically.
        val fallBack = LocalDate.of(2026, 10, 25)
        assertEquals(3, GoalEngine.longestStreak(setOf(fallBack.minusDays(2), fallBack.minusDays(1), fallBack)))
    }

    /**
     * RP-033 gap probe: only *selected* days inside a gap break a run, and the
     * probe is bounded at one week (7 consecutive dates span every weekday).
     */
    @Test
    fun longestStreak_gapProbe_onlyCountsSelectedDaysAndIsBounded() {
        val mondayOnly = 0b0000_0001
        // Gap Tue..Sun contains no Monday → the two Mondays are one run of 2.
        assertEquals(
            2,
            GoalEngine.longestStreak(
                setOf(monday, monday.plusDays(7)),
                daysMask = mondayOnly,
            ),
        )
        // A longer gap necessarily contains a Monday → the run splits.
        assertEquals(
            1,
            GoalEngine.longestStreak(
                setOf(monday, monday.plusDays(14)),
                daysMask = mondayOnly,
            ),
        )
    }

    /** RP-032: the global streak mask unions every live goal's selection. */
    @Test
    fun streakMaskOf_unionsLiveGoals_andDefaultsToEveryDay() {
        val weekdays = testGoal(mask = GoalEngine.MASK_WEEKDAYS_MON_FRI, status = GoalStatus.ACTIVE)
        val weekends = testGoal(mask = GoalEngine.MASK_WEEKENDS, status = GoalStatus.ACTIVE)
        assertEquals(
            GoalEngine.MASK_EVERY_DAY,
            GoalEngine.streakMaskOf(listOf(weekdays, weekends)),
        )
        assertEquals(GoalEngine.MASK_WEEKDAYS_MON_FRI, GoalEngine.streakMaskOf(listOf(weekdays)))
        assertEquals(GoalEngine.defaultDaysMask(), GoalEngine.streakMaskOf(emptyList()))
        // Completed / cancelled goals no longer constrain the streak…
        assertEquals(
            GoalEngine.defaultDaysMask(),
            GoalEngine.streakMaskOf(listOf(weekdays.copy(status = GoalStatus.DONE))),
        )
        assertEquals(
            GoalEngine.defaultDaysMask(),
            GoalEngine.streakMaskOf(listOf(weekdays.copy(status = GoalStatus.CANCELLED))),
        )
        // …but a paused one still describes the reader's days (ADR-003).
        assertEquals(
            GoalEngine.MASK_WEEKDAYS_MON_FRI,
            GoalEngine.streakMaskOf(listOf(weekdays.copy(status = GoalStatus.PAUSED))),
        )
    }

    private fun testGoal(mask: Int, status: GoalStatus): Goal = Goal(
        id = "g",
        bookId = "b",
        startDate = monday.toString(),
        targetDate = null,
        targetDays = 7,
        readingDaysMask = mask,
        startPage = 1,
        minutesPerDay = null,
        status = status,
        createdAt = 0L,
    )

    @Test
    fun dayMask_mondayBit0() {
        assertTrue(GoalEngine.dayMatches(GoalEngine.defaultDaysMask(), monday))
        assertFalse(GoalEngine.dayMatches(0b0000001, monday.plusDays(1))) // Tuesday not set
        assertTrue(GoalEngine.dayMatches(0b0000010, monday.plusDays(1)))
    }

    /**
     * RP-032: the weekend preset must actually select **Saturday and Sunday**.
     * The old `0b1100_0000` set bit 7 (which does not exist) and left Saturday
     * (bit 5) unselected, so "weekends" meant "Sundays only".
     */
    @Test
    fun presetMasks_selectTheDaysTheyPromise() {
        val week = (0L..6L).map { monday.plusDays(it) } // Mon → Sun
        fun selected(mask: Int) = week.filter { GoalEngine.dayMatches(mask, it) }.size

        assertEquals(7, selected(GoalEngine.MASK_EVERY_DAY))
        assertEquals(5, selected(GoalEngine.MASK_WEEKDAYS_MON_FRI))
        assertEquals(2, selected(GoalEngine.MASK_WEEKENDS))
        assertTrue(GoalEngine.dayMatches(GoalEngine.MASK_WEEKENDS, monday.plusDays(5))) // Sat
        assertTrue(GoalEngine.dayMatches(GoalEngine.MASK_WEEKENDS, monday.plusDays(6))) // Sun
        assertFalse(GoalEngine.dayMatches(GoalEngine.MASK_WEEKENDS, monday)) // Mon
        // Bit i = dayOfWeek − 1 for every day of the week.
        week.forEachIndexed { index, date ->
            assertEquals(1 shl index, 1 shl (date.dayOfWeek.value - 1))
            assertTrue(GoalEngine.dayMatches(1 shl (date.dayOfWeek.value - 1), date))
        }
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

    /**
     * RP-195 (F12.2): the calculation card shows *start date, target date and
     * days left (calendar + reading days)*. `readingDaysLeft` alone cannot tell
     * the reader how long the window really is — a weekends-only goal has 8
     * calendar days left while only 2 of them are reading days — so both the
     * calendar budget and the date it ends on have to come out of the engine.
     */
    @Test
    fun calculation_reportsCalendarDaysLeftAndTargetDate() {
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
        // "Finish in 7 days" is start-inclusive: Mon → Sun is 7 calendar days.
        assertEquals(7, calc.calendarDaysLeft)
        assertEquals("2026-09-27", calc.targetDate)
    }

    @Test
    fun calculation_calendarDaysLeft_countsFromTodayOnceTheGoalHasStarted() {
        val calc = GoalEngine.calculation(
            today = mondayBase.plusDays(2),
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
        // Wed → Sun, both the calendar and the reading-day budgets.
        assertEquals(5, calc.calendarDaysLeft)
        assertEquals(5, calc.readingDaysLeft)
    }

    @Test
    fun calculation_calendarDaysLeft_dropsATodayThatIsAlreadyMet() {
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
            todayTargetMet = true,
        )
        // RP-036: a banked day stops consuming budget — calendar follows the
        // same rule the reading-day count already follows.
        assertEquals(6, calc.calendarDaysLeft)
        assertEquals(6, calc.readingDaysLeft)
    }

    /** RP-195: the card must show the date the goal actually finishes on. */
    @Test
    fun calculation_targetDate_isThePauseShiftedFinishLine() {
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
            pausedDays = 3,
        )
        // RP-042 (ADR-003): a settled pause moves the finish line out day-for-day.
        assertEquals("2026-09-30", calc.targetDate)
        assertEquals(10, calc.calendarDaysLeft)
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

    // ---- RP-055: dailyMinutes rounds up, and admits when it does not know ----

    /** 21 pages / 7 days = 3 pages × 1.4 min = 4.2 min → 5, never the truncated 4. */
    @Test
    fun calculation_dailyMinutes_ceilsFractionalMinutes() {
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 21,
            pagesReadSinceStart = 0,
            minutesPerPage = 1.4,
        )
        assertEquals(3, calc.dailyTargetPages)
        assertEquals(5, calc.dailyMinutes)
    }

    /** A whole page is never a 0-minute target: 0.4 min rounds up to 1. */
    @Test
    fun calculation_dailyMinutes_neverRoundsASinglePageDownToZero() {
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 7,
            pagesReadSinceStart = 0,
            minutesPerPage = 0.4,
        )
        assertEquals(1, calc.dailyTargetPages)
        assertEquals(1, calc.dailyMinutes)
    }

    /**
     * RP-055: `minutesPerPage = 0.0` means the pace is not known yet (book
     * size still unknown). The honest answer is `null`, never a fabricated
     * "1 minute".
     */
    @Test
    fun calculation_dailyMinutes_isNullWhenThePaceIsUnknown() {
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 7,
            pagesReadSinceStart = 0,
            minutesPerPage = 0.0,
        )
        assertEquals(1, calc.dailyTargetPages)
        assertNull(calc.dailyMinutes)
    }

    /** Done is done: 0 minutes, even when there is no pace to compute from. */
    @Test
    fun calculation_dailyMinutes_isZeroWhenDone_evenWithAnUnknownPace() {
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
            minutesPerPage = 0.0,
        )
        assertEquals(GoalProgress.DONE, calc.progressState)
        assertEquals(0, calc.dailyMinutes)
    }

    /** NaN / infinity cannot become an Int — they are "unknown", not 0/1/MAX. */
    @Test
    fun calculation_dailyMinutes_isNullForNonFinitePace() {
        for (pace in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            val calc = GoalEngine.calculation(
                today = mondayBase,
                startDay = mondayBase,
                targetDays = 7,
                targetDate = null,
                readingDaysMask = GoalEngine.MASK_EVERY_DAY,
                currentPage = 0,
                startPage = 0,
                totalPages = 7,
                pagesReadSinceStart = 0,
                minutesPerPage = pace,
            )
            assertNull("pace=$pace must be unknown", calc.dailyMinutes)
        }
    }

    // ---- RP-034: ahead / on-track / behind vs the linear plan ---------------

    /** One 10-day goal started today: plan = 10 pages/day, 1 planned day so far. */
    private fun planVsActual(pagesReadSinceStart: Int, currentPage: Int = 0): GoalCalculation =
        GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 10,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = currentPage,
            startPage = 0,
            totalPages = 100,
            pagesReadSinceStart = pagesReadSinceStart,
            minutesPerPage = 2.0,
        )

    @Test
    fun calculation_exactPlanIsOnTrack_notAhead() {
        val calc = planVsActual(pagesReadSinceStart = 10)
        assertEquals(10, calc.dailyTargetPages)
        assertEquals(0, calc.deltaPages)
        assertEquals(
            "delta == 0 is ON_TRACK — the old threshold-0 code called it AHEAD (RP-034)",
            GoalProgress.ON_TRACK,
            calc.progressState,
        )
    }

    @Test
    fun calculation_aheadOnlyAfterOneFullDayOfSlack() {
        // One day short of the plan (9 of 10) stays ON_TRACK…
        val withinSlack = planVsActual(pagesReadSinceStart = 19)
        assertEquals(9, withinSlack.deltaPages)
        assertEquals(GoalProgress.ON_TRACK, withinSlack.progressState)

        // …a full day ahead (10 of 10 extra) is AHEAD.
        val ahead = planVsActual(pagesReadSinceStart = 20)
        assertEquals(10, ahead.deltaPages)
        assertEquals(GoalProgress.AHEAD, ahead.progressState)
    }

    @Test
    fun calculation_behindOnlyAfterOneFullDayOfSlack() {
        val withinSlack = planVsActual(pagesReadSinceStart = 1)
        assertEquals(-9, withinSlack.deltaPages)
        assertEquals(GoalProgress.ON_TRACK, withinSlack.progressState)

        val behind = planVsActual(pagesReadSinceStart = 0)
        assertEquals(-10, behind.deltaPages)
        assertEquals(GoalProgress.BEHIND, behind.progressState)
    }

    @Test
    fun calculation_doneBeatsAnyDelta() {
        val calc = planVsActual(pagesReadSinceStart = 100, currentPage = 100)
        assertEquals(GoalProgress.DONE, calc.progressState)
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

    // ---- RP-036: today counts only while its own target is unmet -----------

    /** Wed of a 7-day goal started Monday: 9 pages left, 6 already read. */
    private fun midGoal(todayTargetMet: Boolean): GoalCalculation =
        GoalEngine.calculation(
            today = mondayBase.plusDays(2),
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 6,
            startPage = 0,
            totalPages = 15,
            pagesReadSinceStart = 6,
            minutesPerPage = 2.0,
            todayTargetMet = todayTargetMet,
        )

    @Test
    fun calculation_alreadyMetDayNoLongerConsumesBudget() {
        val unmet = midGoal(todayTargetMet = false)
        val met = midGoal(todayTargetMet = true)
        assertEquals("unmet today still counts", 5, unmet.readingDaysLeft) // Wed..Sun
        assertEquals("a finished day leaves the budget", 4, met.readingDaysLeft) // Thu..Sun
        assertEquals("9 pages over 5 days", 2, unmet.dailyTargetPages)
        assertEquals("9 pages over the 4 days that are actually left", 3, met.dailyTargetPages)
    }

    @Test
    fun calculation_meetingTodayDoesNotReclassifyThePlanLine() {
        // The reader did their share for Mon–Wed; re-basing the target must not
        // make the elapsed days look like a shortfall (RP-034 stays ON_TRACK).
        val unmet = midGoal(todayTargetMet = false)
        val met = midGoal(todayTargetMet = true)
        assertEquals(0, unmet.deltaPages)
        assertEquals(GoalProgress.ON_TRACK, unmet.progressState)
        assertEquals(unmet.deltaPages, met.deltaPages)
        assertEquals(unmet.progressState, met.progressState)
        assertEquals(unmet.daysSinceStart, met.daysSinceStart)
        assertEquals(unmet.pagesSinceStart, met.pagesSinceStart)
    }

    @Test
    fun calculation_metOnTheFinalDayLeavesNoReadingDays() {
        val calc = GoalEngine.calculation(
            today = mondayBase.plusDays(6), // Sunday: the goal's last day
            startDay = mondayBase,
            targetDays = 7,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 6,
            startPage = 0,
            totalPages = 15,
            pagesReadSinceStart = 6,
            minutesPerPage = 2.0,
            todayTargetMet = true,
        )
        assertEquals(0, calc.readingDaysLeft)
        assertEquals("no days left: show what remains", 9, calc.dailyTargetPages)
    }

    @Test
    fun calculation_metBeforeTheStartDayStillCountsFromTheStart() {
        val calc = GoalEngine.calculation(
            today = mondayBase.minusDays(2),
            startDay = mondayBase,
            targetDays = 3,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 30,
            pagesReadSinceStart = 0,
            minutesPerPage = 2.0,
            todayTargetMet = true,
        )
        assertEquals("the goal has not started; nothing is met yet", 3, calc.readingDaysLeft)
    }

    // ---- F12.2 finish-by-date ↔ days conversion ----------------------------

    @Test
    fun finishByDate_includesStartDay() {
        assertEquals(mondayBase.plusDays(6), GoalEngine.finishByDate(mondayBase, 7))
        assertEquals(mondayBase, GoalEngine.finishByDate(mondayBase, 1))
    }

    @Test
    fun targetDaysBetween_includesStartDay_andNeverZero() {
        assertEquals(7, GoalEngine.targetDaysBetween(mondayBase, mondayBase.plusDays(6)))
        // Same-day finish is 1 day; a past date clamps to 1 (never 0 or negative).
        assertEquals(1, GoalEngine.targetDaysBetween(mondayBase, mondayBase))
        assertEquals(1, GoalEngine.targetDaysBetween(mondayBase, mondayBase.minusDays(3)))
    }

    @Test
    fun finishByDate_and_targetDaysBetween_roundTrip() {
        val by = GoalEngine.finishByDate(mondayBase, 13)
        assertEquals(13, GoalEngine.targetDaysBetween(mondayBase, by))
    }

    // ---- F12.2 pause (ADR-003) ----------------------------------------------

    @Test
    fun pausedFinishDay_extendsByEveryPausedDay() {
        // 7-day goal started Monday: finish Sunday. A 3-day pause pushes it to Wednesday.
        assertEquals(
            mondayBase.plusDays(9),
            GoalEngine.pausedFinishDay(mondayBase, targetDays = 7, totalPausedDays = 3),
        )
        assertEquals(mondayBase.plusDays(6), GoalEngine.pausedFinishDay(mondayBase, 7, 0))
        // Negative history can never shorten the window.
        assertEquals(mondayBase.plusDays(6), GoalEngine.pausedFinishDay(mondayBase, 7, -3))
    }

    @Test
    fun pace_frozenHorizon_duringActivePause() {
        // 5 calendar days from start, then pause for 3 days: the plan horizon
        // freezes at pausedOn−1, so exactly those 5 days are expected.
        val start = mondayBase
        val pausedOn = start.plusDays(5)
        val today = pausedOn.plusDays(3)
        val p = GoalEngine.pace(start, today, emptySet(), goalDays = 7, pausedOn = pausedOn)
        assertEquals(5, p.expectedDays)
        assertEquals(0, p.achievedDays)
        assertFalse(p.onPace)
    }

    @Test
    fun pace_settledPauses_removedFromExpectedDays() {
        // Start Monday, resume next Monday, 7 paused days total: on that day the
        // reader is measured over 8 calendar days minus 7 paused = 1 expected day.
        val today = mondayBase.plusDays(7)
        val p = GoalEngine.pace(mondayBase, today, emptySet(), 7, pausedDays = 7)
        assertEquals(1, p.expectedDays)
    }

    @Test
    fun pace_pause_dayOne_neverNegative() {
        val p = GoalEngine.pace(mondayBase, mondayBase.plusDays(2), emptySet(), 7, pausedDays = 5)
        assertEquals(1, p.expectedDays)
    }

    @Test
    fun pace_readingDuringPause_stillCountsAsAchieved() {
        val pausedOn = mondayBase.plusDays(2)
        val today = pausedOn.plusDays(2)
        val days = setOf(mondayBase, mondayBase.plusDays(1), pausedOn.plusDays(1))
        val p = GoalEngine.pace(mondayBase, today, days, 10, pausedOn = pausedOn)
        assertEquals(3, p.achievedDays)
    }

    @Test
    fun pace_noPause_matchesOriginalSemantics() {
        val days = setOf(mondayBase, mondayBase.plusDays(1))
        val p = GoalEngine.pace(mondayBase, mondayBase.plusDays(1), days, 5)
        assertEquals(2, p.expectedDays)
        assertEquals(2, p.achievedDays)
        assertTrue(p.onPace)
    }

    @Test
    fun pace_pausedOnFutureDate_ignored() {
        // A pausedOn after today (clock skew guard) must not freeze the horizon.
        val days = setOf(mondayBase, mondayBase.plusDays(1))
        val p = GoalEngine.pace(mondayBase, mondayBase.plusDays(1), days, 5, pausedOn = mondayBase.plusDays(9))
        assertEquals(2, p.expectedDays)
    }

    // ---- RP-056: the finished window is a named, documented span multiplier --

    /** Day 2×goalDays after the start is still inside; one day later it is not. */
    @Test
    fun pace_finishedWindow_opensAfterTwiceThePlannedSpan() {
        val goalDays = 7
        // Strict `isAfter`: createdAt + 7*2 days is still open.
        assertFalse(
            "day ${2 * goalDays} must still be in the window",
            GoalEngine.pace(mondayBase, mondayBase.plusDays(14), emptySet(), goalDays).finished,
        )
        assertTrue(
            "day ${2 * goalDays + 1} must be past the window",
            GoalEngine.pace(mondayBase, mondayBase.plusDays(15), emptySet(), goalDays).finished,
        )
    }

    /** Settled pauses widen the window: (goalDays + pausedDays) × the span. */
    @Test
    fun pace_finishedWindow_countsSettledPauses() {
        val goalDays = 7
        val pausedDays = 3 // window closes at (7 + 3) * 2 = 20 days after the start
        assertFalse(
            GoalEngine.pace(mondayBase, mondayBase.plusDays(20), emptySet(), goalDays, pausedDays).finished,
        )
        assertTrue(
            GoalEngine.pace(mondayBase, mondayBase.plusDays(21), emptySet(), goalDays, pausedDays).finished,
        )
    }

    /** A met goal is DONE — it is never "finished" (the flag means unmet & stale). */
    @Test
    fun pace_metGoal_neverReportsFinished() {
        val days = (0L until 7L).map(mondayBase::plusDays).toSet()
        val p = GoalEngine.pace(mondayBase, mondayBase.plusDays(30), days, 7)
        assertTrue(p.goalMet)
        assertFalse(p.finished)
    }

    // ---- RP-042: calculation is pause-aware (ADR-003 intent) ---------------

    /**
     * Pages the linear plan expected by now: [GoalCalculation.deltaPages] is
     * `pagesReadSinceStart − plannedPages`, so the plan line is recoverable
     * from the public result without a new field.
     */
    private fun plannedPages(calc: GoalCalculation): Int =
        calc.pagesSinceStart - calc.deltaPages

    /** 100-page, 10-day goal, every day selected, 0 pages read so far. */
    private fun pausedCalc(
        today: LocalDate,
        pausedDays: Int = 0,
        pausedOn: LocalDate? = null,
        pagesReadSinceStart: Int = 0,
    ): GoalCalculation = GoalEngine.calculation(
        today = today,
        startDay = mondayBase,
        targetDays = 10,
        targetDate = null,
        readingDaysMask = GoalEngine.MASK_EVERY_DAY,
        currentPage = 0,
        startPage = 0,
        totalPages = 100,
        pagesReadSinceStart = pagesReadSinceStart,
        minutesPerPage = 2.0,
        pausedDays = pausedDays,
        pausedOn = pausedOn,
    )

    @Test
    fun calculation_pausedDays_shiftTheFinishLineDayForDay() {
        // Day 5 of a 10-day goal: 5 reading days are left unpaused.
        val plain = pausedCalc(today = mondayBase.plusDays(4))
        // ADR-003 freeze-and-shift: five paused days move the finish line out
        // day-for-day, so five more reading days appear and the daily target
        // falls with them (100/6 → 100/11, both ceiled).
        val paused = pausedCalc(today = mondayBase.plusDays(4), pausedDays = 5)
        assertEquals(6, plain.readingDaysLeft)
        assertEquals(plain.readingDaysLeft + 5, paused.readingDaysLeft)
        assertEquals(17, plain.dailyTargetPages)
        assertEquals(10, paused.dailyTargetPages)
        // The calendar clock is untouched: pause does not rewind "days since start".
        assertEquals(4, paused.daysSinceStart)
    }

    @Test
    fun calculation_settledPauseDays_areNotExpectedOfTheReader() {
        // Same day, same zero pages: unpaused the reader is 5 planned days into
        // a plan that expected 5 × 17 = 85 pages → BEHIND. With those days
        // recorded as paused the plan expects 0 pages yet → ON_TRACK, which is
        // the whole point of ADR-003 option 1 (a pause must not punish).
        val plain = pausedCalc(today = mondayBase.plusDays(4))
        val paused = pausedCalc(today = mondayBase.plusDays(4), pausedDays = 5)
        assertEquals(85, plannedPages(plain))
        assertEquals(GoalProgress.BEHIND, plain.progressState)
        assertEquals(0, plannedPages(paused))
        assertEquals(0, paused.deltaPages)
        assertEquals(
            "5 settled paused days are never expected of the reader (ADR-003)",
            GoalProgress.ON_TRACK,
            paused.progressState,
        )
    }

    @Test
    fun calculation_activePause_freezesThePlanHorizon() {
        // Paused since day 5, today is day 9 and the span is not folded yet:
        // the plan only counts reading days before the pause, exactly like
        // GoalEngine.pace freezes its horizon at pausedOn − 1.
        val plain = pausedCalc(today = mondayBase.plusDays(9))
        val frozen = pausedCalc(today = mondayBase.plusDays(9), pausedOn = mondayBase.plusDays(5))
        assertEquals(1000, plannedPages(plain)) // 10 planned days × 100/day
        assertEquals(500, plannedPages(frozen)) // 5 planned days — day 5 onward uncounted
        assertEquals(
            "the finish line only moves once the pause is settled (pausedDays)",
            plain.readingDaysLeft,
            frozen.readingDaysLeft,
        )
    }

    @Test
    fun calculation_pausedOnInFuture_isIgnored() {
        // Clock-skew guard, mirroring pace_pausedOnFutureDate_ignored.
        val plain = pausedCalc(today = mondayBase.plusDays(4))
        val skewed = pausedCalc(today = mondayBase.plusDays(4), pausedOn = mondayBase.plusDays(40))
        assertEquals(plain.deltaPages, skewed.deltaPages)
    }

    // ---- RP-043: guards bound iterations, never the results ----------------

    @Test
    fun calculation_horizonBeyond366Days_isNotTruncated() {
        // The old walk stopped after it had *found* 366 reading days, so a
        // 500-day goal was told it had only 366 days left to do the work in
        // and its daily target came out ~37 % too high.
        val calc = GoalEngine.calculation(
            today = mondayBase,
            startDay = mondayBase,
            targetDays = 500,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 100,
            pagesReadSinceStart = 0,
            minutesPerPage = 2.0,
        )
        assertEquals(500, calc.readingDaysLeft)
        assertEquals(1, calc.dailyTargetPages) // ceil(100 / 500)
    }

    @Test
    fun calculation_planSpanBeyond366Days_countsEveryDay() {
        // The elapsed-plan count had the same guard: after 366 calendar days
        // it stopped, so a 501-day-old plan was judged against only 366 days.
        val calc = GoalEngine.calculation(
            today = mondayBase.plusDays(500),
            startDay = mondayBase,
            targetDays = 700,
            targetDate = null,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            currentPage = 0,
            startPage = 0,
            totalPages = 1000,
            pagesReadSinceStart = 0,
            minutesPerPage = 2.0,
        )
        assertEquals(5, calc.dailyTargetPages) // 1000 over the 200 days left
        assertEquals(
            "501 elapsed days × 5 pages/day",
            2505,
            plannedPages(calc),
        )
    }

    @Test
    fun currentStreak_beyondOneYear_isCountedInFull() {
        // A 501-day streak used to be reported as 366 because the walk ran out
        // of iterations, not because the streak ended.
        val today = mondayBase
        val days = (0L..500L).map { today.minusDays(it) }.toSet()
        assertEquals(501, GoalEngine.currentStreak(today, days))
    }

    @Test
    fun completionSummary_countsInclusiveDaysAndPagesAtTheDoneTransition() {
        val summary = GoalEngine.completionSummary(
            startDay = monday,
            doneOn = monday.plusDays(3),
            startPage = 10,
            currentPage = 71,
            pausedDays = 0,
        )
        // Start day included: Mon..Thu is 4 days (B.4 daysTaken).
        assertEquals(4, summary.daysTaken)
        assertEquals(61, summary.pagesRead)
        assertEquals(0, summary.pausedDays)
    }

    @Test
    fun completionSummary_neverReportsNegativePages() {
        // A position that went backwards under the goal's start page must not
        // show the reader a negative page count on the completion sheet.
        val summary = GoalEngine.completionSummary(
            startDay = monday,
            doneOn = monday,
            startPage = 50,
            currentPage = 20,
            pausedDays = 0,
        )
        assertEquals(0, summary.pagesRead)
    }

    @Test
    fun completionSummary_carriesThePauseSpanThrough() {
        val summary = GoalEngine.completionSummary(
            startDay = monday,
            doneOn = monday.plusDays(9),
            startPage = 0,
            currentPage = 100,
            pausedDays = 5,
        )
        assertEquals(10, summary.daysTaken)
        assertEquals(100, summary.pagesRead)
        assertEquals(5, summary.pausedDays)
    }

    // ---- RP-196 / RP-207: what the goal wizard may submit ----

    private val wizardToday = LocalDate.of(2026, 9, 25)

    private fun draft(
        mask: Int = GoalEngine.MASK_EVERY_DAY,
        startDate: LocalDate? = null,
        targetDays: Int? = 7,
        finishDate: LocalDate? = null,
        reminderEnabled: Boolean = false,
        reminderMinutesOfDay: Int? = null,
    ) = GoalEngine.GoalDraft(
        readingDaysMask = mask,
        startDate = startDate,
        targetDays = targetDays,
        finishDate = finishDate,
        reminderEnabled = reminderEnabled,
        reminderMinutesOfDay = reminderMinutesOfDay,
    )

    @Test
    fun draftError_acceptsAWellFormedDraft() {
        assertNull(GoalEngine.draftError(draft(), wizardToday))
        // Finish-by-date mode, a back-dated start (RP-196) and a reminder with
        // a real time are all legal.
        assertNull(
            GoalEngine.draftError(
                draft(finishDate = wizardToday.plusDays(10), targetDays = null),
                wizardToday,
            ),
        )
        assertNull(GoalEngine.draftError(draft(startDate = wizardToday.minusDays(3)), wizardToday))
        assertNull(
            GoalEngine.draftError(
                draft(reminderEnabled = true, reminderMinutesOfDay = 20 * 60),
                wizardToday,
            ),
        )
    }

    @Test
    fun draftError_rejectsAnEmptyReadingDayMask() {
        assertEquals(GoalEngine.DraftError.NO_READING_DAYS, GoalEngine.draftError(draft(mask = 0), wizardToday))
    }

    @Test
    fun draftError_rejectsAFinishInThePast() {
        // A picked date …
        assertEquals(
            GoalEngine.DraftError.FINISH_IN_PAST,
            GoalEngine.draftError(draft(finishDate = wizardToday.minusDays(1), targetDays = null), wizardToday),
        )
        // … and one derived from a start that is already behind.
        assertEquals(
            GoalEngine.DraftError.FINISH_IN_PAST,
            GoalEngine.draftError(draft(startDate = wizardToday.minusDays(5), targetDays = 2), wizardToday),
        )
    }

    @Test
    fun draftError_rejectsAStartDateInTheFuture() {
        assertEquals(
            GoalEngine.DraftError.START_IN_FUTURE,
            GoalEngine.draftError(draft(startDate = wizardToday.plusDays(1)), wizardToday),
        )
    }

    @Test
    fun draftError_rejectsANonPositiveTarget() {
        assertEquals(GoalEngine.DraftError.TARGET_NOT_POSITIVE, GoalEngine.draftError(draft(targetDays = 0), wizardToday))
        assertEquals(
            GoalEngine.DraftError.TARGET_NOT_POSITIVE,
            GoalEngine.draftError(draft(targetDays = null, finishDate = null), wizardToday),
        )
    }

    @Test
    fun draftError_rejectsAReminderThatCannotBeScheduled() {
        // On, but the time fields were emptied — the wizard used to drop the
        // reminder silently and create the goal anyway.
        assertEquals(
            GoalEngine.DraftError.REMINDER_TIME_INVALID,
            GoalEngine.draftError(draft(reminderEnabled = true, reminderMinutesOfDay = null), wizardToday),
        )
        // On at an impossible minute of the day.
        assertEquals(
            GoalEngine.DraftError.REMINDER_TIME_INVALID,
            GoalEngine.draftError(draft(reminderEnabled = true, reminderMinutesOfDay = 24 * 60), wizardToday),
        )
        // Off — a leftover time must not block creation.
        assertNull(GoalEngine.draftError(draft(reminderEnabled = false, reminderMinutesOfDay = 999), wizardToday))
    }

    /**
     * RP-207: "no duration typed yet" is the field still being filled in, so
     * it may never mask a real problem — an empty reading-day mask or an
     * unschedulable reminder has to be the verdict the dialog shows.
     */
    @Test
    fun draftError_reportsTheRealProblemBeforeTheUntypedTarget() {
        assertEquals(
            GoalEngine.DraftError.REMINDER_TIME_INVALID,
            GoalEngine.draftError(
                draft(targetDays = null, reminderEnabled = true, reminderMinutesOfDay = null),
                wizardToday,
            ),
        )
        assertEquals(
            GoalEngine.DraftError.NO_READING_DAYS,
            GoalEngine.draftError(draft(mask = 0, targetDays = null), wizardToday),
        )
    }
}

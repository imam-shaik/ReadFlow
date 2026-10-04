package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for pure stats accumulation (spec F10). */
class StatsEngineTest {

    private val day = "2026-09-24"

    @Test
    fun merge_startsFromZeroWhenNoPreviousDay() {
        val merged = StatsEngine.merge(null, day, addActiveMs = 5 * GoalEngine.MS_PER_MINUTE, addAdvancedPages = 2, addWords = 0, addSessions = 1)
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
            addAdvancedPages = 0,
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
            addAdvancedPages = 0,
            addWords = 0,
            addSessions = 1,
            goalMinutes = null,
        )
        assertFalse("4 min with no goal is under the 5-minute default", noGoal.goalMet)
    }

    /**
     * RP-064 contract (unique vs advanced): the day bucket counts **page
     * advances** — every navigation, forwards or backwards (F6) — and
     * `goalMet`'s page leg judges that same number. Unique pages are a
     * session-level measure (`SessionEntity.uniquePagesRead`, WS-13.7) and are
     * deliberately not part of this verdict; the consequence is pinned here so
     * the ambiguity cannot creep back. See ADR-009.
     */
    @Test
    fun merge_pagesAreAdvances_andGoalMetJudgesThatCount() {
        // One page navigated to five times = five advances.
        var dayStat: DailyStat? = null
        repeat(5) {
            dayStat = StatsEngine.merge(
                dayStat,
                day,
                addActiveMs = 0,
                addAdvancedPages = 1,
                addWords = 0,
                addSessions = 0,
            )
        }

        assertEquals("five navigations are five advances", 5, dayStat!!.pages)
        assertTrue("the page leg reads the advance count", dayStat!!.goalMet)
    }

    /** The verdict is derived from the stored day totals — nothing else. */
    @Test
    fun merge_goalMetIsQualifiesOfTheStoredDay() {
        val four = StatsEngine.merge(null, day, addActiveMs = 0, addAdvancedPages = 4, addWords = 0, addSessions = 0)
        val five = StatsEngine.merge(null, day, addActiveMs = 0, addAdvancedPages = 5, addWords = 0, addSessions = 0)

        assertFalse("4 advances are under the 5-page bar", four.goalMet)
        assertTrue("5 advances reach the bar", five.goalMet)
        assertEquals(GoalEngine.qualifies(five.activeMs, five.pages, null), five.goalMet)
    }

    @Test
    fun merge_neverGoesNegative() {
        val merged = StatsEngine.merge(null, day, addActiveMs = -50, addAdvancedPages = -3, addWords = -1, addSessions = -2)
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

    // ---- RP-193 (F10 dashboard): windows + heat-map, written first (red) ----

    private fun stat(date: String, minutes: Int, pages: Int = 0, words: Int = 0) = DailyStat(
        localDate = date,
        activeMs = minutes * GoalEngine.MS_PER_MINUTE,
        pages = pages,
        words = words,
        sessions = 1,
        goalMet = false,
    )

    /** 2026-10-07 is a Wednesday; its Monday is 2026-10-05. */
    private val wednesday = GoalEngine.parseDay("2026-10-07")

    @Test
    fun windows_splitTodayWeekMonthAllTime_byCalendarBoundaries() {
        val days = listOf(
            stat("2026-10-07", minutes = 10, pages = 2, words = 100), // today (Wed)
            stat("2026-10-05", minutes = 5, pages = 1, words = 50), // this week's Monday
            stat("2026-10-04", minutes = 60, pages = 9, words = 900), // last Sunday: NOT this week
            stat("2026-09-15", minutes = 30, pages = 4, words = 400), // last month
            stat("2025-12-31", minutes = 120, pages = 12, words = 1200), // all-time only
        )
        val w = StatsEngine.windows(days, wednesday)

        assertEquals(StatWindow(minutes = 10, pages = 2, words = 100), w.today)
        assertEquals(
            "week = Monday..today only (calendar week, Monday start)",
            StatWindow(minutes = 15, pages = 3, words = 150),
            w.week,
        )
        assertEquals(
            "month = current calendar month",
            StatWindow(minutes = 75, pages = 12, words = 1050),
            w.month,
        )
        assertEquals(
            "allTime = every row",
            StatWindow(minutes = 225, pages = 28, words = 2650),
            w.allTime,
        )
    }

    @Test
    fun windows_emptyHistory_isAllZero() {
        val w = StatsEngine.windows(emptyList(), wednesday)
        assertEquals(StatWindow(0, 0, 0), w.today)
        assertEquals(StatWindow(0, 0, 0), w.week)
        assertEquals(StatWindow(0, 0, 0), w.month)
        assertEquals(StatWindow(0, 0, 0), w.allTime)
    }

    @Test
    fun heatCells_spanMondayToToday_alignedAndStopsAtToday() {
        val cells = StatsEngine.heatCells(emptyList(), wednesday, weeks = 2)
        // Two calendar weeks back to Monday, ending at today (Wednesday) — no
        // future cells: 7 days of last week + Mon/Tue/Wed of this week.
        assertEquals(10, cells.size)
        assertEquals("2026-09-28", cells.first().localDate) // a Monday
        assertEquals("2026-10-07", cells.last().localDate) // today
    }

    @Test
    fun heatCells_intensityScalesAgainstTheWindowMax() {
        val days = listOf(
            stat("2026-10-06", minutes = 10),
            stat("2026-10-05", minutes = 5),
        )
        val cells = StatsEngine.heatCells(days, wednesday, weeks = 2).associateBy { it.localDate }
        assertEquals(1f, cells.getValue("2026-10-06").intensity, 0.0001f)
        assertEquals(0.5f, cells.getValue("2026-10-05").intensity, 0.0001f)
        assertEquals(0f, cells.getValue("2026-10-01").intensity, 0.0001f)
        assertEquals(0f, cells.getValue("2026-09-28").intensity, 0.0001f)
    }

    @Test
    fun heatCells_emptyHistory_returnsHollowCells_neverEmpty() {
        // A HeatMap draw with zero cells would divide by zero upstream (RP-175).
        val cells = StatsEngine.heatCells(emptyList(), wednesday, weeks = 4)
        assertEquals(3 * 7 + 3, cells.size)
        assertTrue(cells.all { it.intensity == 0f })
    }
}

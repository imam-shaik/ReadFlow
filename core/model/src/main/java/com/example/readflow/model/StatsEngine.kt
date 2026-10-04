package com.example.readflow.model

import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Pure stats accumulation (spec F10) — test-first (AGENTS rule 7).
 * Merges session deltas into a day bucket; days are device-local yyyy-MM-dd (D10).
 */
object StatsEngine {

    /**
     * Merges one flush's deltas into the day bucket.
     *
     * RP-064 contract — **unique vs advanced**, the ambiguity this parameter
     * used to hide behind the name `addPages`:
     *
     * - [addAdvancedPages] and [DailyStat.pages] are **page advances** (F6):
     *   every navigation the reader reports, forwards *and* backwards, so a
     *   page revisited counts again. Words in the bucket derive from the same
     *   advances (`pages × words-per-page`).
     * - **Unique pages are not in this bucket at all.** They are a
     *   session-level measure (`SessionEntity.uniquePagesRead`, WS-13.7 /
     *   `UniquePages`) and surface only in per-book totals
     *   (`SessionDao.observeBookTotals` sums them).
     * - `goalMet` therefore judges the advance count against
     *   [GoalEngine.qualifies]. F10 words its reading-day rule "≥ 5 **unique**
     *   pages"; the day verdict is the advance-based approximation, which is
     *   *at least as permissive* (flipping across five pages reaches it).
     *   Decided in ADR-009 — a spec-faithful verdict needs a day-level unique
     *   measure the schema does not store.
     */
    fun merge(
        previous: DailyStat?,
        localDate: String,
        addActiveMs: Long,
        addAdvancedPages: Int,
        addWords: Int,
        addSessions: Int,
        /** RP-031: the active goal's `minutesPerDay` feeding the qualify bar
         *  (RP-062: `null` = no goal **or** a goal with no minutes target —
         *  both fall back to [GoalEngine.DEFAULT_QUALIFYING_MINUTES]). */
        goalMinutes: Int? = null,
    ): DailyStat {
        val base = previous ?: DailyStat(
            localDate = localDate,
            activeMs = 0,
            pages = 0,
            words = 0,
            sessions = 0,
            goalMet = false,
        )
        val activeMs = (base.activeMs + addActiveMs).coerceAtLeast(0)
        val pages = (base.pages + addAdvancedPages).coerceAtLeast(0)
        val words = (base.words + addWords).coerceAtLeast(0)
        val sessions = (base.sessions + addSessions).coerceAtLeast(0)
        return DailyStat(
            localDate = localDate,
            activeMs = activeMs,
            pages = pages,
            words = words,
            sessions = sessions,
            goalMet = GoalEngine.qualifies(activeMs, pages, goalMinutes),
        )
    }

    fun minutesOf(activeMs: Long): Int = (activeMs / GoalEngine.MS_PER_MINUTE).toInt()

    /**
     * RP-193 (F10): aggregate [days] into the four dashboard windows for the
     * calendar day [today] — today / this week (ISO, Monday start) / this
     * month (calendar) / all time. Minutes are floored from the window's
     * total milliseconds once (never summed from pre-rounded day values).
     */
    fun windows(days: List<DailyStat>, today: LocalDate): DashboardWindows {
        val weekStart = today.with(DayOfWeek.MONDAY)
        val monthStart = today.withDayOfMonth(1)
        fun window(from: LocalDate?): StatWindow {
            var ms = 0L
            var pages = 0
            var words = 0
            for (day in days) {
                val date = GoalEngine.parseDay(day.localDate)
                if (from != null && date.isBefore(from)) continue
                if (date.isAfter(today)) continue
                ms += day.activeMs
                pages += day.pages
                words += day.words
            }
            return StatWindow(minutes = minutesOf(ms), pages = pages, words = words)
        }
        return DashboardWindows(
            today = window(today),
            week = window(weekStart),
            month = window(monthStart),
            allTime = window(from = null),
        )
    }

    /**
     * RP-193 (F10 calendar heat-map): cells from the Monday of the week
     * [weeks - 1] weeks before [today]'s week through [today] inclusive —
     * columns line up with weekdays (the list starts on a Monday) and future
     * days are never emitted. Intensity is the day's minutes relative to the
     * window's own maximum (0 when nothing was read), so an empty history
     * still yields a full run of hollow cells — the UI can never receive an
     * empty list (guards the HeatMap draw, cf. RP-175).
     */
    fun heatCells(days: List<DailyStat>, today: LocalDate, weeks: Int): List<HeatCell> {
        val start = today.with(DayOfWeek.MONDAY).minusWeeks((weeks.coerceAtLeast(1) - 1).toLong())
        val byDate = days.associateBy { it.localDate }
        val dates = generateSequence(start) { it.plusDays(1) }
            .takeWhile { !it.isAfter(today) }
            .toList()
        val maxMinutes = dates.maxOfOrNull { date ->
            minutesOf(byDate[GoalEngine.dayKey(date)]?.activeMs ?: 0L)
        } ?: 0
        return dates.map { date ->
            val minutes = minutesOf(byDate[GoalEngine.dayKey(date)]?.activeMs ?: 0L)
            HeatCell(
                localDate = GoalEngine.dayKey(date),
                intensity = if (maxMinutes <= 0) 0f else (minutes.toFloat() / maxMinutes).coerceIn(0f, 1f),
            )
        }
    }
}

/** RP-193 (F10): one dashboard window's totals (minutes floored, whole pages/words). */
data class StatWindow(
    val minutes: Int,
    val pages: Int,
    val words: Int,
) {
    companion object {
        val ZERO = StatWindow(0, 0, 0)
    }
}

/** RP-193 (F10): today / this week / this month / all time, calendar-based. */
data class DashboardWindows(
    val today: StatWindow,
    val week: StatWindow,
    val month: StatWindow,
    val allTime: StatWindow,
) {
    companion object {
        val ZERO = DashboardWindows(StatWindow.ZERO, StatWindow.ZERO, StatWindow.ZERO, StatWindow.ZERO)
    }
}

/** RP-193: one heat-map cell — yyyy-MM-dd plus intensity 0f..1f. */
data class HeatCell(
    val localDate: String,
    val intensity: Float,
)

package com.example.readflow.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Pure goal logic (spec F11) — no Android imports, test-first (AGENTS rule 7).
 * Streak semantics: consecutive qualifying days ending at [today]; the streak
 * survives while today has not been missed (today may simply be unfinished).
 */
object GoalEngine {

    const val MS_PER_MINUTE = 60_000L
    const val MS_PER_HOUR = 60 * MS_PER_MINUTE

    /** Named thresholds (rule 13): a day qualifies at >=10 active minutes OR >=5 pages. */
    const val MIN_QUALIFYING_MINUTES = 10
    const val MIN_QUALIFYING_PAGES = 5

    fun dayKey(date: LocalDate): String = date.toString()

    fun parseDay(key: String): LocalDate = LocalDate.parse(key)

    /** Today in device-local time — single source for all day bucketing (D10). */
    fun today(): LocalDate = LocalDate.now()

    fun qualifies(activeMs: Long, pages: Int): Boolean =
        activeMs >= MIN_QUALIFYING_MINUTES * MS_PER_MINUTE || pages >= MIN_QUALIFYING_PAGES

    fun goalStatus(achievedDays: Int, goalDays: Int): GoalStatus =
        if (goalDays > 0 && achievedDays >= goalDays) GoalStatus.DONE else GoalStatus.ACTIVE

    /** Pace report for the goal list/detail UI. */
    data class Pace(
        val achievedDays: Int,
        val expectedDays: Int,
        val goalDays: Int,
        val goalMet: Boolean,
        val onPace: Boolean,
        val finished: Boolean,
    )

    fun pace(
        createdAt: LocalDate,
        today: LocalDate,
        daysRead: Set<LocalDate>,
        goalDays: Int,
    ): Pace {
        val elapsed = ChronoUnit.DAYS.between(createdAt, today).toInt().coerceAtLeast(0)
        val expected = elapsed + 1
        val achieved = daysRead.count { !it.isBefore(createdAt) }
        val goalMet = goalDays > 0 && achieved >= goalDays
        val behind = achieved < expected
        val finished = today.isAfter(createdAt.plusDays(goalDays.toLong() * 2L)) && !goalMet
        return Pace(
            achievedDays = achieved,
            expectedDays = expected,
            goalDays = goalDays,
            goalMet = goalMet,
            onPace = goalMet || !behind,
            finished = finished,
        )
    }

    fun currentStreak(today: LocalDate, daysRead: Set<LocalDate>): Int {
        var streak = 0
        var cursor = if (daysRead.contains(today)) today else today.minusDays(1)
        while (daysRead.contains(cursor)) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    /** Bitmask: bit 0 = Monday … bit 6 = Sunday (spec F11). */
    fun dayMatches(daysMask: Int, date: LocalDate): Boolean {
        val bit = date.dayOfWeek.value - 1
        return (daysMask shr bit) and 1 == 1
    }

    fun defaultDaysMask(): Int = 0b0111_1111 // every day

    /** Page delta the reader has made since goal start, for progress bars. */
    fun deltaPages(currentPage: Int, startPage: Int): Int = (currentPage - startPage).coerceAtLeast(0)
}

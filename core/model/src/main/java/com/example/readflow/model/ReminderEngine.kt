package com.example.readflow.model

import java.time.LocalDate

/**
 * Pure reminder scheduling math (spec F11) — no Android imports, test-first (rule 7).
 * Reminders fire at [timeMinutesOfDay] on the weekdays set in [daysMask]
 * (bit 0 = Monday … bit 6 = Sunday, same as GoalEngine).
 */
object ReminderEngine {

    const val MINUTES_PER_DAY = 24 * 60

    /** Default reminder time 20:00 local (named constant, rule 13). */
    const val DEFAULT_TIME_MINUTES = 20 * 60

    /** Fallback when no matching day exists within the scan window (e.g. empty mask). */
    const val FALLBACK_DELAY_MINUTES = MINUTES_PER_DAY.toLong()

    /**
     * Minutes from now until the next firing time, scanning 8 days ahead.
     * Always positive — a passed time today rolls to the next matching weekday.
     */
    fun minutesUntilNext(
        today: LocalDate,
        nowMinutesOfDay: Int,
        timeMinutesOfDay: Int,
        daysMask: Int,
    ): Long {
        if (daysMask == 0) return FALLBACK_DELAY_MINUTES
        val clampedTime = timeMinutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val clampedNow = nowMinutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        for (offset in 0..7) {
            val day = today.plusDays(offset.toLong())
            if (!GoalEngine.dayMatches(daysMask, day)) continue
            val diff = offset * MINUTES_PER_DAY + clampedTime - clampedNow
            if (diff > 0) return diff.toLong()
        }
        return FALLBACK_DELAY_MINUTES
    }

    /** True when the reminder should actually notify on [today]. */
    fun shouldNotifyToday(today: LocalDate, daysMask: Int): Boolean =
        daysMask != 0 && GoalEngine.dayMatches(daysMask, today)
}

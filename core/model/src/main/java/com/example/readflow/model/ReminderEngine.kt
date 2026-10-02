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
     * Health-report horizon (E.3): if a reminder's next WorkManager occurrence is
     * further out than this, it is reported as not scheduled (the worker only
     * ever books the next single occurrence, which is always ≤ 8 days away).
     */
    const val LAST_REMINDER_FALLBACK_DAYS = 14L

    /**
     * RP-021: an "every N days" reminder must have N ≥ 1 day between fires.
     * Smaller stored values are invalid and fall back to the weekday mask path.
     */
    const val EVERY_N_DAYS_MIN = 1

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

    /**
     * RP-021: notify gate that consumes `everyNDays` — when the row carries one,
     * it takes precedence over the weekday mask (spec F12.3: "day chips **or**
     * every N days"). The occurrence rule: today's epoch-day is a multiple of N
     * (anchor 1970-01-01 — deterministic across repair/reboot, no stored state).
     * Null falls back to the mask rule unchanged.
     */
    fun shouldNotifyToday(today: LocalDate, daysMask: Int, everyNDays: Int?): Boolean =
        if (everyNDays != null) isEveryNDaysOccurrence(today, everyNDays)
        else shouldNotifyToday(today, daysMask)

    /**
     * RP-021: minutes until the next "every N days" occurrence — mirrors
     * [minutesUntilNext] for aligned days: scan forward until a day whose
     * epoch-day % N == 0 whose slot is still ahead of now (bounded by N+1
     * iterations; any N consecutive days contain exactly one aligned day).
     * Null or N < [EVERY_N_DAYS_MIN] returns [FALLBACK_DELAY_MINUTES].
     */
    fun minutesUntilNextEveryNDays(
        today: LocalDate,
        nowMinutesOfDay: Int,
        timeMinutesOfDay: Int,
        everyNDays: Int?,
    ): Long {
        if (everyNDays == null || everyNDays < EVERY_N_DAYS_MIN) return FALLBACK_DELAY_MINUTES
        val clampedTime = timeMinutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val clampedNow = nowMinutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        for (offset in 0..everyNDays.toLong()) {
            val day = today.plusDays(offset)
            if (!isEveryNDaysOccurrence(day, everyNDays)) continue
            val diff = offset * MINUTES_PER_DAY + clampedTime - clampedNow
            if (diff > 0) return diff
        }
        return FALLBACK_DELAY_MINUTES
    }

    /** Epoch-day modulo rule; invalid N never matches (mask path owns it). */
    private fun isEveryNDaysOccurrence(today: LocalDate, everyNDays: Int): Boolean =
        everyNDays >= EVERY_N_DAYS_MIN && today.toEpochDay() % everyNDays == 0L

    /**
     * E.3 reminder health: the exact instant of the next occurrence AFTER
     * [lastFiredAt] (a fired worker has already booked the following slot), or
     * from `now` when the reminder never fired. Pure — the provider layers the
     * WorkManager query on top. Returns null when [lastFiredAt] is null.
     */
    fun nextOccurrenceAfter(
        lastFiredAt: Long,
        timeMinutesOfDay: Int,
        daysMask: Int,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): java.time.Instant? {
        val fired = java.time.Instant.ofEpochMilli(lastFiredAt).atZone(zone)
        for (offset in 0..8) {
            val day = fired.toLocalDate().plusDays(offset.toLong())
            if (!GoalEngine.dayMatches(daysMask, day)) continue
            val occurrence = day.atTime(0, 0)
                .plusMinutes(timeMinutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1).toLong())
                .atZone(zone)
            if (occurrence.toInstant().toEpochMilli() > lastFiredAt) {
                return occurrence.toInstant()
            }
        }
        return null
    }
}

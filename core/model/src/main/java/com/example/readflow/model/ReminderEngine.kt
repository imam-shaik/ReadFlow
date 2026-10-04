package com.example.readflow.model

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Pure reminder scheduling math (spec F12) — no Android imports, test-first (rule 7).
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
     * RP-037: how far ahead the slot search looks. Any weekday mask selects a
     * day inside eight consecutive dates even across a skipped holiday, and the
     * old literal `0..7` was an unnamed magic number (rule 13).
     */
    const val SCAN_DAYS = 8

    /**
     * Minutes from now until the next firing time, scanning [SCAN_DAYS] days ahead.
     * Always positive — a passed time today rolls to the next matching weekday,
     * and a slot that is **exactly now** is due now: RP-057 — a `diff == 0`
     * must not be skipped, or a reminder scheduled in its own slot minute would
     * be pushed to the next matching day (a week late). The answer is at least
     * one minute, so WorkManager re-checks immediately and `shouldFire`'s
     * `lastFiredAt` guard decides whether anything is posted.
     *
     * The clock is injected as [nowMs] so callers read it exactly once (a
     * separate `LocalDate.now()` and `LocalTime.now()` can straddle midnight),
     * and the delay is measured as **real elapsed time** between two instants in
     * [zone] — a 23-hour or 25-hour DST day is therefore counted honestly,
     * where the old `offset × 1440` arithmetic was always off by an hour.
     */
    fun minutesUntilNext(
        nowMs: Long,
        timeMinutesOfDay: Int,
        daysMask: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        if (daysMask == 0) return FALLBACK_DELAY_MINUTES
        val now = Instant.ofEpochMilli(nowMs)
        val slot = slotAt(timeMinutesOfDay)
        var cursor = now.atZone(zone).toLocalDate()
        repeat(SCAN_DAYS) {
            if (GoalEngine.dayMatches(daysMask, cursor)) {
                val occurrence = cursor.atTime(slot).atZone(zone).toInstant()
                if (!occurrence.isBefore(now)) {
                    return maxOf(Duration.between(now, occurrence).toMinutes(), 1L)
                }
            }
            cursor = cursor.plusDays(1)
        }
        return FALLBACK_DELAY_MINUTES
    }

    /** Convenience overload: build [nowMs] from a wall-clock date and minute. */
    fun minutesUntilNext(
        today: LocalDate,
        nowMinutesOfDay: Int,
        timeMinutesOfDay: Int,
        daysMask: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long = minutesUntilNext(
        nowMs = today.atTime(slotAt(nowMinutesOfDay))
            .atZone(zone).toInstant().toEpochMilli(),
        timeMinutesOfDay = timeMinutesOfDay,
        daysMask = daysMask,
        zone = zone,
    )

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
     * RP-049: the complete "notify right now" decision. Every guard that used
     * to sit inline in `ReminderWorker` is now one pure function so the
     * once-per-day rule is testable without WorkManager.
     *
     * A reminder notifies on [today] only when **all** of these pass:
     * 1. it is enabled;
     * 2. it is scheduled for [today] — weekday mask or every-N-days (F12.3);
     * 3. [today] is not its skip day (N8);
     * 4. today's goal target is not already met (F12.3 — the slot stays
     *    quiet, which is what keeps an achieved goal from nagging);
     * 5. the slot has not already been consumed today: `lastFiredAt` falling
     *    on [today] (read in [ZoneId.systemDefault], the same zone
     *    [GoalEngine.today] uses) blocks a second post, so a redelivered or
     *    rescheduled worker can never notify twice in one day.
     *
     * [allowRefire] is the F12.4 snooze path — the user asked for a second
     * notice of the *same* slot, so it lifts guard 5 only. Every other guard
     * still applies, so a snooze can never break a skip, a quiet goal day or
     * the weekly pattern.
     */
    fun shouldFire(
        reminder: Reminder,
        today: LocalDate,
        goalTargetMet: Boolean,
        allowRefire: Boolean = false,
    ): Boolean = when {
        !reminder.enabled -> false
        !shouldNotifyToday(today, reminder.daysMask, reminder.everyNDays) -> false
        reminder.skipDate == today.toString() -> false
        goalTargetMet -> false
        firedOn(reminder.lastFiredAt) == today && !allowRefire -> false
        else -> true
    }

    /** The calendar day an epoch-millisecond stamp lands on, engine-local. */
    private fun firedOn(epochMs: Long?): LocalDate? =
        epochMs?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }

    /**
     * RP-021: minutes until the next "every N days" occurrence — mirrors
     * [minutesUntilNext] for aligned days: scan forward until a day whose
     * epoch-day % N == 0 whose slot is still ahead of now (bounded by N+1
     * iterations; any N consecutive days contain exactly one aligned day).
     * Null or N < [EVERY_N_DAYS_MIN] returns [FALLBACK_DELAY_MINUTES].
     *
     * RP-037: the delay is real elapsed time in [zone], like the mask path.
     * RP-057: an aligned slot that is exactly now is due now (delay of one
     * minute) instead of being skipped to the next aligned day.
     */
    fun minutesUntilNextEveryNDays(
        nowMs: Long,
        timeMinutesOfDay: Int,
        everyNDays: Int?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        if (everyNDays == null || everyNDays < EVERY_N_DAYS_MIN) return FALLBACK_DELAY_MINUTES
        val now = Instant.ofEpochMilli(nowMs)
        val slot = slotAt(timeMinutesOfDay)
        var cursor = now.atZone(zone).toLocalDate()
        repeat(everyNDays + 1) {
            if (isEveryNDaysOccurrence(cursor, everyNDays)) {
                val occurrence = cursor.atTime(slot).atZone(zone).toInstant()
                if (!occurrence.isBefore(now)) {
                    return maxOf(Duration.between(now, occurrence).toMinutes(), 1L)
                }
            }
            cursor = cursor.plusDays(1)
        }
        return FALLBACK_DELAY_MINUTES
    }

    /** Convenience overload: build [nowMs] from a wall-clock date and minute. */
    fun minutesUntilNextEveryNDays(
        today: LocalDate,
        nowMinutesOfDay: Int,
        timeMinutesOfDay: Int,
        everyNDays: Int?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long = minutesUntilNextEveryNDays(
        nowMs = today.atTime(slotAt(nowMinutesOfDay))
            .atZone(zone).toInstant().toEpochMilli(),
        timeMinutesOfDay = timeMinutesOfDay,
        everyNDays = everyNDays,
        zone = zone,
    )

    /**
     * RP-048: the pure "every N days" occurrence rule, exposed so the contract
     * is testable on its own instead of only through the two schedulers that
     * consume it. Today's epoch day must be a multiple of [everyNDays]
     * (anchor 1970-01-01 — deterministic across repair/reboot, no stored
     * state); a period below [EVERY_N_DAYS_MIN] never matches, which is also
     * what keeps `everyNDays = 0` from reaching a division by zero.
     */
    fun isEveryNDaysOccurrence(today: LocalDate, everyNDays: Int): Boolean =
        everyNDays >= EVERY_N_DAYS_MIN && today.toEpochDay() % everyNDays == 0L

    /** The firing slot as a local time, clamped inside the day (rule 13). */
    private fun slotAt(minutesOfDay: Int): LocalTime =
        LocalTime.ofSecondOfDay(minutesOfDay.coerceIn(0, MINUTES_PER_DAY - 1) * 60L)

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

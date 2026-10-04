package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Unit tests for pure reminder scheduling math (spec F12). */
class ReminderEngineTest {

    private val monday = LocalDate.of(2026, 9, 21) // a Monday
    private val everyDay = GoalEngine.defaultDaysMask()

    @Test
    fun todayLater_returnsMinutesUntilTime() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 9 * 60, // 09:00
            timeMinutesOfDay = 20 * 60, // 20:00
            daysMask = everyDay,
        )
        assertEquals(11 * 60L, minutes)
    }

    @Test
    fun timePassedToday_rollsToTomorrow() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 21 * 60, // 21:00
            timeMinutesOfDay = 20 * 60, // 20:00 passed
            daysMask = everyDay,
        )
        assertEquals(23 * 60L, minutes) // 3h today + 20h = tomorrow 20:00
    }

    @Test
    fun weekdayMask_skipsNonMatchingDays() {
        // Only Wednesday (bit 2); today Monday 10:00 → Wednesday 20:00 = 2 days + 10h
        val wednesdayOnly = 0b0000100
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 10 * 60,
            timeMinutesOfDay = 20 * 60,
            daysMask = wednesdayOnly,
        )
        assertEquals(2 * ReminderEngine.MINUTES_PER_DAY + 10 * 60L, minutes)
    }

    @Test
    fun emptyMask_returnsFallback() {
        assertEquals(
            ReminderEngine.FALLBACK_DELAY_MINUTES,
            ReminderEngine.minutesUntilNext(monday, 10 * 60, 20 * 60, daysMask = 0),
        )
    }

    /**
     * RP-057: a slot that is *exactly now* is due now, not a week late.
     * `ReminderScheduler` runs this on boot-repair/restore/after a fire, and the
     * convenience overload truncates to whole minutes — so `diff == 0` used to
     * be skipped by `isAfter`, pushing an unfired slot to the next matching day.
     * `shouldFire`'s `lastFiredAt` guard still stops a second post that day.
     */
    @Test
    fun sameDayButExactlyNow_isDueNow() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            daysMask = everyDay,
        )
        assertEquals(1L, minutes)
    }

    /** RP-057: a slot strictly in the past still rolls to the next matching day. */
    @Test
    fun sameDayPassedByAMinute_stillRollsToTomorrow() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 20 * 60 + 1, // 20:01 — the slot is gone
            timeMinutesOfDay = 20 * 60,
            daysMask = everyDay,
        )
        assertEquals(ReminderEngine.MINUTES_PER_DAY - 1L, minutes) // 23h59m
    }

    // ---- RP-037: real elapsed time across a DST transition -----------------

    private val newYork = java.time.ZoneId.of("America/New_York")

    /** 2026-03-08 is the US spring-forward day (2nd Sunday in March): 23 hours. */
    @Test
    fun minutesUntilNext_springForwardDayIs23HoursNot24() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = LocalDate.of(2026, 3, 7), // Saturday
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            // Sunday only (bit 6), so today's slot is not a match and the scan
            // lands on the DST day itself — RP-057 made "exactly now" due, so
            // the old every-day mask would answer "1" instead of measuring the day.
            daysMask = 0b0100_0000,
            zone = newYork,
        )
        assertEquals(
            "the old offset×1440 arithmetic promised a day that does not exist",
            23 * 60L,
            minutes,
        )
    }

    /** 2026-11-01 is the US fall-back day (1st Sunday in November): 25 hours. */
    @Test
    fun minutesUntilNext_fallBackDayIs25HoursNot24() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = LocalDate.of(2026, 10, 31), // Saturday
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            daysMask = 0b0100_0000, // Sunday only — see the spring-forward test
            zone = newYork,
        )
        assertEquals(25 * 60L, minutes)
    }

    @Test
    fun minutesUntilNext_takesAnInjectedClock() {
        val utc = java.time.ZoneId.of("UTC")
        val nowMs = java.time.ZonedDateTime.of(2026, 9, 21, 9, 0, 0, 0, utc)
            .toInstant().toEpochMilli()
        assertEquals(
            11 * 60L,
            ReminderEngine.minutesUntilNext(
                nowMs = nowMs,
                timeMinutesOfDay = 20 * 60,
                daysMask = everyDay,
                zone = utc,
            ),
        )
        assertEquals(
            ReminderEngine.FALLBACK_DELAY_MINUTES,
            ReminderEngine.minutesUntilNext(
                nowMs = nowMs,
                timeMinutesOfDay = 20 * 60,
                daysMask = 0,
                zone = utc,
            ),
        )
    }

    @Test
    fun minutesUntilNextEveryNDays_springForwardCountsRealElapsedMinutes() {
        // N = 2: today (epoch day 20519) is unaligned, so the scan lands on the
        // spring-forward day (20520, aligned) and measures Sat 20:00 → Sun 20:00.
        // N = 1 aligns today too, which since RP-057 answers "due now" (1).
        val minutes = ReminderEngine.minutesUntilNextEveryNDays(
            today = LocalDate.of(2026, 3, 7),
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            everyNDays = 2,
            zone = newYork,
        )
        assertEquals(23 * 60L, minutes)
    }

    @Test
    fun shouldNotifyToday_checksMask() {
        assertTrue(ReminderEngine.shouldNotifyToday(monday, everyDay))
        assertFalse(ReminderEngine.shouldNotifyToday(monday, 0))
        assertFalse(ReminderEngine.shouldNotifyToday(monday, 0b0000100)) // Wednesday only
        assertTrue(ReminderEngine.shouldNotifyToday(monday, 0b0000001)) // Monday only
    }

    // -- E.3: next occurrence after a fire (provider's fallback math) -----------

    @Test
    fun nextOccurrenceAfter_firedBeforeToday_returnsTodaySlot() {
        val zone = java.time.ZoneId.of("UTC")
        // Fired Monday 08:00 UTC; reminder is 20:00 daily → same day 20:00.
        val firedAt = monday.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()

        val next = ReminderEngine.nextOccurrenceAfter(
            lastFiredAt = firedAt,
            timeMinutesOfDay = 20 * 60,
            daysMask = everyDay,
            zone = zone,
        )

        val expected = monday.atTime(20, 0).atZone(zone).toInstant()
        assertEquals(expected, next)
    }

    @Test
    fun nextOccurrenceAfter_firedAfterTodaySlot_rollsToNextMatchingDay() {
        val zone = java.time.ZoneId.of("UTC")
        // Fired Monday 21:00 UTC (after the 20:00 slot) → Tuesday 20:00.
        val firedAt = monday.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()

        val next = ReminderEngine.nextOccurrenceAfter(
            lastFiredAt = firedAt,
            timeMinutesOfDay = 20 * 60,
            daysMask = everyDay,
            zone = zone,
        )

        val expected = monday.plusDays(1).atTime(20, 0).atZone(zone).toInstant()
        assertEquals(expected, next)
    }

    @Test
    fun nextOccurrenceAfter_weekdayMask_skipsNonMatchingDays() {
        val zone = java.time.ZoneId.of("UTC")
        // Wednesday-only reminders: fired Monday 21:00 → next is Wednesday 20:00.
        val firedAt = monday.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()

        val next = ReminderEngine.nextOccurrenceAfter(
            lastFiredAt = firedAt,
            timeMinutesOfDay = 20 * 60,
            daysMask = 0b0000100,
            zone = zone,
        )

        val expected = monday.plusDays(2).atTime(20, 0).atZone(zone).toInstant()
        assertEquals(expected, next)
    }

    @Test
    fun nextOccurrenceAfter_exactSlotMoment_returnsNextWeek() {
        val zone = java.time.ZoneId.of("UTC")
        // Strictly-after semantics: a fire at exactly the slot time rolls a week.
        val firedAt = monday.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()

        val next = ReminderEngine.nextOccurrenceAfter(
            lastFiredAt = firedAt,
            timeMinutesOfDay = 20 * 60,
            daysMask = 0b0000001, // Mondays only
            zone = zone,
        )

        val expected = monday.plusWeeks(1).atTime(20, 0).atZone(zone).toInstant()
        assertEquals(expected, next)
    }

    // -- RP-021: everyNDays consumption ----------------------------------------

    /** A date whose epoch-day is a multiple of [n] (deterministic alignment). */
    private fun alignedFor(n: Int): LocalDate {
        val base = LocalDate.ofEpochDay(2_000_000L)
        return LocalDate.ofEpochDay(2_000_000L - (base.toEpochDay() % n))
    }

    @Test
    fun shouldNotifyToday_everyNDaysTakesPrecedence_overMask() {
        val everySecond = 2
        // Unaligned today: even the every-day mask must stay quiet.
        val today = alignedFor(everySecond).plusDays(1)
        assertFalse(
            "everyNDays must override an every-day mask",
            ReminderEngine.shouldNotifyToday(today, GoalEngine.MASK_EVERY_DAY, everySecond),
        )
        // Aligned today: fires even when the weekday mask excludes it entirely.
        assertFalse(
            ReminderEngine.shouldNotifyToday(today, daysMask = 0, everyNDays = null),
        )
        assertTrue(
            "aligned epoch-day must notify despite an empty mask",
            ReminderEngine.shouldNotifyToday(alignedFor(everySecond), daysMask = 0, everyNDays = everySecond),
        )
        // N = 1 is aligned every day.
        assertTrue(ReminderEngine.shouldNotifyToday(today, daysMask = 0, everyNDays = 1))
    }

    @Test
    fun shouldNotifyToday_nullEveryNDays_fallsBackToMask() {
        assertTrue(ReminderEngine.shouldNotifyToday(monday, everyDay, everyNDays = null))
        assertFalse(ReminderEngine.shouldNotifyToday(monday, 0, everyNDays = null))
    }

    @Test
    fun minutesUntilNextEveryNDays_alignedTodayBeforeSlot_returnsTodaySlot() {
        val today = alignedFor(3)
        val minutes = ReminderEngine.minutesUntilNextEveryNDays(
            today = today,
            nowMinutesOfDay = 9 * 60,
            timeMinutesOfDay = 20 * 60,
            everyNDays = 3,
        )
        assertEquals(11 * 60L, minutes)
    }

    @Test
    fun minutesUntilNextEveryNDays_alignedTodaySlotPassed_rollsToNextAlignedDay() {
        val today = alignedFor(3)
        val minutes = ReminderEngine.minutesUntilNextEveryNDays(
            today = today,
            nowMinutesOfDay = 21 * 60, // 20:00 passed
            timeMinutesOfDay = 20 * 60,
            everyNDays = 3,
        )
        assertEquals(3 * ReminderEngine.MINUTES_PER_DAY - 60L, minutes)
    }

    /** RP-057: same contract on the every-N-days path — diff 0 is due now. */
    @Test
    fun minutesUntilNextEveryNDays_alignedTodayExactlyNow_isDueNow() {
        val today = alignedFor(3)
        val minutes = ReminderEngine.minutesUntilNextEveryNDays(
            today = today,
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            everyNDays = 3,
        )
        assertEquals(1L, minutes)
    }

    @Test
    fun minutesUntilNextEveryNDays_unalignedToday_scansToNextAlignedDay() {
        val today = alignedFor(3).plusDays(1) // next aligned is +2 days
        val minutes = ReminderEngine.minutesUntilNextEveryNDays(
            today = today,
            nowMinutesOfDay = 10 * 60,
            timeMinutesOfDay = 20 * 60,
            everyNDays = 3,
        )
        assertEquals(2 * ReminderEngine.MINUTES_PER_DAY + 10 * 60L, minutes)
    }

    @Test
    fun minutesUntilNextEveryNDays_invalidN_returnsFallback() {
        assertEquals(
            ReminderEngine.FALLBACK_DELAY_MINUTES,
            ReminderEngine.minutesUntilNextEveryNDays(monday, 10 * 60, 20 * 60, everyNDays = 0),
        )
        assertEquals(
            ReminderEngine.FALLBACK_DELAY_MINUTES,
            ReminderEngine.minutesUntilNextEveryNDays(monday, 10 * 60, 20 * 60, everyNDays = null),
        )
    }

    // -- RP-048: the occurrence rule itself, as a pure helper -----------------

    /** Epoch day 7000 is a multiple of 7, so it is aligned for a 7-day period. */
    private val alignedForSeven = LocalDate.ofEpochDay(7000)

    @Test
    fun everyNDays_occurrence_matchesOnlyAlignedDays() {
        assertTrue(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven, 7))
        assertFalse(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven.plusDays(1), 7))
        assertFalse(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven.plusDays(3), 7))
        // Whole periods later the day is aligned again — the rule is epoch-day
        // modulo, so it survives month/year boundaries and clock changes.
        assertTrue(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven.plusDays(14), 7))
        assertTrue(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven.minusDays(7), 7))
    }

    @Test
    fun everyNDays_periodOfOneMatchesEveryDay() {
        assertTrue(ReminderEngine.isEveryNDaysOccurrence(monday, ReminderEngine.EVERY_N_DAYS_MIN))
        assertTrue(ReminderEngine.isEveryNDaysOccurrence(monday.plusDays(1), 1))
    }

    @Test
    fun everyNDays_invalidPeriodNeverMatches_andNeverDividesByZero() {
        // 0 would be an ArithmeticException without the EVERY_N_DAYS_MIN guard.
        assertFalse(ReminderEngine.isEveryNDaysOccurrence(monday, 0))
        assertFalse(ReminderEngine.isEveryNDaysOccurrence(monday, -7))
        assertFalse(ReminderEngine.isEveryNDaysOccurrence(alignedForSeven, 0))
    }

    // -- RP-049: the complete "notify right now" decision ---------------------

    private fun reminderFixture(
        daysMask: Int = everyDay,
        everyNDays: Int? = null,
        enabled: Boolean = true,
        skipDate: String? = null,
        lastFiredAt: Long? = null,
    ) = Reminder(
        id = "r1",
        goalId = null,
        bookId = null,
        timeMinutesOfDay = 20 * 60,
        daysMask = daysMask,
        everyNDays = everyNDays,
        enabled = enabled,
        preciseTime = false,
        snoozedUntil = null,
        skipDate = skipDate,
        lastFiredAt = lastFiredAt,
    )

    /** A timestamp that lands on [day] in whatever zone the engine reads. */
    private fun firedOn(day: LocalDate): Long =
        day.atTime(8, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun shouldFire_scheduledDayWithNothingBlocking_notifies() {
        assertTrue(ReminderEngine.shouldFire(reminderFixture(), monday, goalTargetMet = false))
    }

    @Test
    fun shouldFire_goalTargetAlreadyMet_staysQuiet() {
        assertFalse(ReminderEngine.shouldFire(reminderFixture(), monday, goalTargetMet = true))
    }

    @Test
    fun shouldFire_firedEarlierToday_blocksTheSecondPost_butOnlyToday() {
        val firedThisMorning = reminderFixture(lastFiredAt = firedOn(monday))
        assertFalse(
            "max one notification per day",
            ReminderEngine.shouldFire(firedThisMorning, monday, goalTargetMet = false),
        )
        // The guard is scoped to the calendar day: yesterday's fire never
        // silences today, and today's fire never silences tomorrow.
        assertTrue(
            ReminderEngine.shouldFire(
                reminderFixture(lastFiredAt = firedOn(monday.minusDays(1))),
                monday,
                goalTargetMet = false,
            ),
        )
        assertTrue(
            "today's fire never silences tomorrow",
            ReminderEngine.shouldFire(firedThisMorning, monday.plusDays(1), goalTargetMet = false),
        )
    }

    @Test
    fun shouldFire_snoozeRefire_landsPost_evenThoughTodayAlreadyFired() {
        val firedThisMorning = reminderFixture(lastFiredAt = firedOn(monday))
        assertTrue(
            ReminderEngine.shouldFire(
                firedThisMorning,
                monday,
                goalTargetMet = false,
                allowRefire = true,
            ),
        )
        // A refire only lifts the once-per-day guard — never the others.
        assertFalse(
            ReminderEngine.shouldFire(
                firedThisMorning,
                monday,
                goalTargetMet = true,
                allowRefire = true,
            ),
        )
        assertFalse(
            ReminderEngine.shouldFire(
                firedThisMorning.copy(skipDate = monday.toString()),
                monday,
                goalTargetMet = false,
                allowRefire = true,
            ),
        )
        assertFalse(
            ReminderEngine.shouldFire(
                firedThisMorning.copy(daysMask = 0b0000100),
                monday,
                goalTargetMet = false,
                allowRefire = true,
            ),
        )
    }

    @Test
    fun shouldFire_disabled_skipped_andUnscheduledDays_stayQuiet() {
        assertFalse(
            "a disabled reminder never notifies",
            ReminderEngine.shouldFire(reminderFixture(enabled = false), monday, goalTargetMet = false),
        )
        assertFalse(
            "N8: an explicitly skipped day never notifies",
            ReminderEngine.shouldFire(
                reminderFixture(skipDate = monday.toString()),
                monday,
                goalTargetMet = false,
            ),
        )
        assertFalse(
            "Wednesday-only mask, today is Monday",
            ReminderEngine.shouldFire(
                reminderFixture(daysMask = 0b0000100),
                monday,
                goalTargetMet = false,
            ),
        )
        assertFalse(
            "everyNDays overrides the mask when unaligned",
            ReminderEngine.shouldFire(
                reminderFixture(everyNDays = 7),
                monday,
                goalTargetMet = false,
            ),
        )
    }
}

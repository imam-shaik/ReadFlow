package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Unit tests for pure reminder scheduling math (spec F11). */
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

    @Test
    fun sameDayButExactlyNow_staysPositive() {
        val minutes = ReminderEngine.minutesUntilNext(
            today = monday,
            nowMinutesOfDay = 20 * 60,
            timeMinutesOfDay = 20 * 60,
            daysMask = everyDay,
        )
        assertTrue(minutes > 0)
        assertEquals(ReminderEngine.MINUTES_PER_DAY.toLong(), minutes)
    }

    @Test
    fun shouldNotifyToday_checksMask() {
        assertTrue(ReminderEngine.shouldNotifyToday(monday, everyDay))
        assertFalse(ReminderEngine.shouldNotifyToday(monday, 0))
        assertFalse(ReminderEngine.shouldNotifyToday(monday, 0b0000100)) // Wednesday only
        assertTrue(ReminderEngine.shouldNotifyToday(monday, 0b0000001)) // Monday only
    }
}

package com.example.readflow.model

enum class GoalStatus { ACTIVE, PAUSED, DONE, CANCELLED }

enum class GoalProgress { ON_TRACK, AHEAD, BEHIND, DONE }

/**
 * Per-book reading goal (spec F12.1).
 * [readingDaysMask]: Mon=1<<0 … Sun=1<<6.
 * Finish target is either [targetDays] (finish in N days) or [targetDate] (yyyy-MM-dd).
 * [pausedAt]/[pausedDays] carry F12.2 pause state (ADR-003): null/0 when never paused.
 */
data class Goal(
    val id: String,
    val bookId: String,
    val startDate: String,
    val targetDate: String?,
    val targetDays: Int?,
    val readingDaysMask: Int,
    val startPage: Int,
    val minutesPerDay: Int?,
    val status: GoalStatus,
    val createdAt: Long,
    val pausedAt: Long? = null,
    val pausedDays: Int = 0,
)

data class GoalCalculation(
    val readingDaysLeft: Int,
    val daysSinceStart: Int,
    val pagesSinceStart: Int,
    val remainingPages: Int,
    val dailyTargetPages: Int,
    /**
     * RP-055: minutes today = ceil([dailyTargetPages] × the known pace).
     * `0` once nothing is left to read; `null` when the pace is **unknown**
     * (book size not known yet) — callers show an honest "unknown" or fall
     * back rather than inventing a number.
     */
    val dailyMinutes: Int?,
    val progressState: GoalProgress,
    val deltaPages: Int,
)

data class Reminder(
    val id: String,
    val goalId: String?,
    val bookId: String?,
    val timeMinutesOfDay: Int,
    val daysMask: Int,
    val everyNDays: Int?,
    val enabled: Boolean,
    /** ADR-005: reserved — never read on the WorkManager platform (no exact alarms). */
    val preciseTime: Boolean,
    val snoozedUntil: Long?,
    val skipDate: String?,
    val lastFiredAt: Long?,
)

data class ReadingSession(
    val id: String,
    val bookId: String,
    val startedAt: Long,
    val activeMs: Long,
    val pagesAdvanced: Int,
    val uniquePagesRead: Int,
    val wordsRead: Int,
    val mode: String,
    val localDate: String,
    val zoneId: String,
    val avgWpm: Int?,
)

data class DailyStat(
    val localDate: String,
    val activeMs: Long,
    val pages: Int,
    val words: Int,
    val sessions: Int,
    val goalMet: Boolean,
)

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
    /**
     * RP-062 (F12.1): the wizard's **optional** minutes/day target — the
     * nullability contract in one place:
     *
     * - `null` — no target set; the qualify bar falls back to
     *   [GoalEngine.DEFAULT_QUALIFYING_MINUTES] minutes (or
     *   [GoalEngine.MIN_QUALIFYING_PAGES] pages).
     * - `> 0` — the target tightens the bar, never past that default (the bar
     *   is `min(target, DEFAULT_QUALIFYING_MINUTES)`, see [GoalEngine.qualifies]).
     * - `0` — an explicit zero-minute target: bar zero, so any session
     *   qualifies. Legal in the domain, and *not* the same as `null`.
     *
     * The edit path cannot express `null` on its own — repository `edit`
     * reads a `null` as "unchanged" (RP-189) — so clearing goes through its
     * own `clearMinutesPerDay` flag.
     */
    val minutesPerDay: Int?,
    val status: GoalStatus,
    val createdAt: Long,
    val pausedAt: Long? = null,
    val pausedDays: Int = 0,
    /**
     * RP-197 (F12.2 / B.4): the completion sheet's numbers, captured by
     * [GoalEngine.completionSummary] in the transaction that closed the goal.
     * `null` while the goal is open, for goals closed before the snapshot
     * existed, and again once the sheet has been dismissed (B.4: shown once).
     */
    val completedSummary: GoalEngine.CompletedGoalSummary? = null,
)

data class GoalCalculation(
    val readingDaysLeft: Int,
    /**
     * RP-195 (F12.2): calendar days still inside the window — the counterpart
     * to [readingDaysLeft], which only counts dates whose weekday is selected.
     * A weekends-only goal can be at "2 reading days left" while 8 calendar
     * days remain, and the card has to be able to say both. Counted from
     * today once the goal has started, and a today whose share is already met
     * stops consuming it (RP-036), exactly like the reading-day count.
     */
    val calendarDaysLeft: Int,
    /**
     * RP-195 (F12.2): the date this goal now finishes on, `yyyy-MM-dd` —
     * the stored [Goal.targetDate] when there is one, otherwise the day
     * `startDate + targetDays` lands on, shifted out by settled pauses
     * (RP-042 / ADR-003). Non-null because a date-target goal and a
     * days-target goal both end on a concrete day; the card shows it next to
     * [daysSinceStart] so the window reads as dates, not only as counts.
     */
    val targetDate: String,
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

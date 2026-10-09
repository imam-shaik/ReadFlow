package com.example.readflow.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

/**
 * Pure goal logic (spec F12) — no Android imports, test-first (AGENTS rule 7).
 * Streak semantics: consecutive qualifying days ending at [today]; the streak
 * survives while today has not been missed (today may simply be unfinished).
 */
object GoalEngine {

    const val MS_PER_MINUTE = 60_000L
    const val MS_PER_HOUR = 60 * MS_PER_MINUTE

    /** Named thresholds (rule 13): a day qualifies at >=5 active minutes (or the
     *  goal's own minutes when smaller) OR >=5 pages (RP-031). */
    const val DEFAULT_QUALIFYING_MINUTES = 5
    const val MIN_QUALIFYING_PAGES = 5

    /** Reading-day horizon the calendar bound below is derived from (rule 13):
     *  goals are planned over months of days, never unbounded. */
    const val MAX_SCAN_DAYS = 366

    /** Seven consecutive dates span every weekday at least once (rule 13). */
    const val WEEK_SPAN_DAYS = 7

    /**
     * RP-056: how long a goal may run past its plan before [pace] calls it
     * finished-but-unmet instead of "behind" forever. A goal that has had
     * [FINISHED_WINDOW_SPAN]× its planned span (start → target, plus settled
     * pauses) without meeting its target is stale: the window is closed and
     * the reader is no longer measured against it. No spec clause defines
     * this — it is a product heuristic, named here so the choice is visible
     * and testable rather than a literal buried in an expression (rule 13).
     */
    const val FINISHED_WINDOW_SPAN = 2L

    /**
     * RP-043: the bound belongs on the *iteration*, never on the result. A
     * calendar walk may therefore inspect at most
     * [WEEK_SPAN_DAYS] × [MAX_SCAN_DAYS] days — the longest horizon a
     * [MAX_SCAN_DAYS]-day goal can have, which is one selected day a week
     * (366 weeks). Reading days left, planned days and streak length are
     * counted without truncation; only the loop that produces them stops.
     */
    const val MAX_CALENDAR_SCAN_DAYS = WEEK_SPAN_DAYS * MAX_SCAN_DAYS

    /** RP-207: total minutes in a day for reminder validation (rule 13). */
    const val MINUTES_PER_DAY = 24 * 60

    /**
     * RP-207 + RP-196: the single source of truth for what a goal wizard
     * may submit. All validation lives here so the VM and UI stay in sync.
     */
    enum class DraftError {
        /** Not a single reading day is selected — the goal could never progress. */
        NO_READING_DAYS,
        /** The target duration is not a positive number of days. */
        TARGET_NOT_POSITIVE,
        /** The start date is after today (a goal cannot begin in the future). */
        START_IN_FUTURE,
        /** The finish line is before today (a goal that is already over at creation). */
        FINISH_IN_PAST,
        /** The reminder is on but the time cannot be scheduled. */
        REMINDER_TIME_INVALID,
    }

    /** RP-196 + RP-207: a draft goal as the wizard sees it. */
    data class GoalDraft(
        val readingDaysMask: Int,
        val startDate: LocalDate? = null,
        val targetDays: Int? = null,
        val finishDate: LocalDate? = null,
        val reminderEnabled: Boolean = false,
        val reminderMinutesOfDay: Int? = null,
    )

    /**
     * RP-196 + RP-207: the single source of truth for whether a wizard draft
     * may become a goal. Returns the first failing rule, or null when the
     * draft is legal.
     *
     * The rules run from the structural (nothing readable at all) to the
     * field the reader is still filling in, so an untyped target never hides a
     * real problem behind an empty box.
     */
    fun draftError(draft: GoalDraft, today: LocalDate = today()): DraftError? {
        // 1. At least one reading day must be selected.
        if (draft.readingDaysMask and MASK_EVERY_DAY == 0) {
            return DraftError.NO_READING_DAYS
        }
        // 2. Start date must not be in the future.
        val start = draft.startDate ?: today
        if (start.isAfter(today)) {
            return DraftError.START_IN_FUTURE
        }
        // 3. The finish line must not already be behind us. It is either the
        //    picked date or the day the typed duration ends — with neither
        //    given yet there is nothing to compare and the target rule below
        //    reports the missing value instead.
        val finish = when {
            draft.finishDate != null -> draft.finishDate
            draft.targetDays != null && draft.targetDays > 0 -> finishByDate(start, draft.targetDays)
            else -> null
        }
        if (finish != null && finish.isBefore(today)) {
            return DraftError.FINISH_IN_PAST
        }
        // 4. Reminder must be schedulable when enabled.
        draft.reminderMinutesOfDay?.let { minutes ->
            if (minutes !in 0 until MINUTES_PER_DAY) {
                return DraftError.REMINDER_TIME_INVALID
            }
        }
        if (draft.reminderEnabled && draft.reminderMinutesOfDay == null) {
            return DraftError.REMINDER_TIME_INVALID
        }
        // 5. Finally the target itself: no duration (or a non-positive one)
        //    and no picked date.
        if (finish == null || (draft.targetDays != null && draft.targetDays <= 0)) {
            return DraftError.TARGET_NOT_POSITIVE
        }
        return null
    }

    fun dayKey(date: LocalDate): String = date.toString()

    fun parseDay(key: String): LocalDate = LocalDate.parse(key)

    /** Today in device-local time — single source for all day bucketing (D10). */
    fun today(): LocalDate = LocalDate.now()

    /**
     * RP-031: minutes bar = `min(goalMinutes ?: DEFAULT, DEFAULT)` — a session
     * that reaches the goal's own daily minutes (never requiring more than the
     * default) counts. Counterexample: 7 minutes against a 10-minute goal
     * qualifies (the old fixed 10-minute bar said no). [goalMinutes] is the
     * active goal's `minutesPerDay`: `null` means there is **no goal or a goal
     * with no minutes target** (RP-062 — both read the same default bar), `0`
     * is an explicit zero-minute target whose bar is zero.
     *
     * [pages] is whatever page count the caller's bucket holds: `StatsEngine`
     * feeds it the day's page **advances** (RP-064 / ADR-009), not unique
     * pages — so this verdict can be reached by navigating across five pages,
     * while unique-page counting lives per session (WS-13.7).
     */
    fun qualifies(activeMs: Long, pages: Int, goalMinutes: Int? = null): Boolean {
        val thresholdMinutes = minOf(goalMinutes ?: DEFAULT_QUALIFYING_MINUTES, DEFAULT_QUALIFYING_MINUTES)
        return activeMs >= thresholdMinutes * MS_PER_MINUTE || pages >= MIN_QUALIFYING_PAGES
    }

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

    /**
     * B.4 / RP-197 (F12.2): the numbers on the completion sheet, snapshotted at
     * the done transition. They are stored rather than recomputed so a reader
     * who keeps reading a finished book cannot move the sheet's figures, and so
     * the sheet can still be shown the next time the goal is opened (the finish
     * happens in the reader, where no goals UI is on screen).
     */
    data class CompletedGoalSummary(
        /** Inclusive day count from the start day to the day the goal closed. */
        val daysTaken: Int,
        /** [deltaPages] between the closing position and [Goal.startPage]. */
        val pagesRead: Int,
        /** Settled pause span carried by the goal (ADR-003). */
        val pausedDays: Int,
    )

    /**
     * Pace over the plan window. [pausedDays] removes settled pause spans from
     * the elapsed budget (F12.2/ADR-003 — days the goal was paused are never
     * expected of the reader); [pausedOn] freezes the horizon for an *active*
     * pause at the day before it began. Reading done during a pause still
     * counts as achieved.
     */
    fun pace(
        createdAt: LocalDate,
        today: LocalDate,
        daysRead: Set<LocalDate>,
        goalDays: Int,
        pausedDays: Int = 0,
        pausedOn: LocalDate? = null,
    ): Pace {
        val horizon = if (pausedOn != null && !pausedOn.isAfter(today)) {
            pausedOn.minusDays(1)
        } else {
            today
        }
        val elapsed = (ChronoUnit.DAYS.between(createdAt, horizon).toInt() - pausedDays).coerceAtLeast(0)
        val expected = elapsed + 1
        val achieved = daysRead.count { !it.isBefore(createdAt) }
        val goalMet = goalDays > 0 && achieved >= goalDays
        val behind = achieved < expected
        val windowEnd = createdAt.plusDays((goalDays.toLong() + pausedDays) * FINISHED_WINDOW_SPAN)
        val finished = horizon.isAfter(windowEnd) && !goalMet
        return Pace(
            achievedDays = achieved,
            expectedDays = expected,
            goalDays = goalDays,
            goalMet = goalMet,
            onPace = goalMet || !behind,
            finished = finished,
        )
    }

    /**
     * RP-032 (F10): consecutive **selected** qualifying days ending at [today].
     * Days the mask does not select neither extend nor break the streak — a
     * weekday-only goal must not be reset by an unselected Sunday. An unfinished
     * but *selected* today gets the usual one-day grace (it may simply not have
     * happened yet); once the walk passes today, a selected day that was not
     * read ends the streak. The walk is bounded by [MAX_CALENDAR_SCAN_DAYS]
     * iterations (RP-043) — the streak itself is counted in full.
     */
    fun currentStreak(
        today: LocalDate,
        daysRead: Set<LocalDate>,
        daysMask: Int = defaultDaysMask(),
    ): Int {
        var cursor = today
        // Grace: today is selected but not (yet) read — look at yesterday instead.
        if (dayMatches(daysMask, cursor) && !daysRead.contains(cursor)) {
            cursor = cursor.minusDays(1)
        }
        var streak = 0
        var scanned = 0
        while (scanned < MAX_CALENDAR_SCAN_DAYS) {
            if (dayMatches(daysMask, cursor)) {
                if (!daysRead.contains(cursor)) break
                streak++
            }
            cursor = cursor.minusDays(1)
            scanned++
        }
        return streak
    }

    /** Bitmask: bit 0 = Monday … bit 6 = Sunday (spec F12). */
    fun dayMatches(daysMask: Int, date: LocalDate): Boolean {
        val bit = date.dayOfWeek.value - 1
        return (daysMask shr bit) and 1 == 1
    }

    fun defaultDaysMask(): Int = 0b0111_1111 // every day

    /**
     * RP-033 (F10 "streak: current/longest"): the longest run of consecutive
     * **selected** qualifying days anywhere in [daysRead]. Same rules as
     * [currentStreak] minus the "today may be unfinished" grace: an unselected
     * day neither extends nor breaks a run, a selected day that was not read
     * ends it, and a mask that selects nothing yields 0.
     *
     * The walk iterates the (sorted) read days, never the calendar range
     * between them, so the cost is O(n) in history size and independent of how
     * old the first entry is; the only calendar probe — "did a selected day
     * fall inside this gap?" — is capped at one week, because any non-empty
     * 7-bit mask selects at least one day in any 7 consecutive days.
     */
    fun longestStreak(daysRead: Set<LocalDate>, daysMask: Int = defaultDaysMask()): Int {
        if (daysRead.isEmpty() || daysMask == 0) return 0
        var best = 0
        var run = 0
        var previous: LocalDate? = null
        for (day in daysRead.sorted()) {
            if (!dayMatches(daysMask, day)) continue
            val prev = previous
            if (prev != null && selectedDayBetween(prev, day, daysMask)) {
                run = 0
            }
            run++
            if (run > best) best = run
            previous = day
        }
        return best
    }

    /**
     * True when some day in `(from, to)` is selected by [daysMask]. Scans at
     * most [WEEK_SPAN_DAYS] days: seven consecutive dates cover every weekday
     * at least once, so a longer gap is guaranteed to contain a selected day
     * (the caller guarantees `daysMask != 0`).
     */
    private fun selectedDayBetween(from: LocalDate, to: LocalDate, daysMask: Int): Boolean {
        val daysBetween = ChronoUnit.DAYS.between(from, to) - 1
        if (daysBetween < 0) return false
        if (daysBetween >= WEEK_SPAN_DAYS) return true
        var cursor = from.plusDays(1)
        while (cursor.isBefore(to)) {
            if (dayMatches(daysMask, cursor)) return true
            cursor = cursor.plusDays(1)
        }
        return false
    }

    /**
     * RP-032 (F10): reading-day mask for the *global* streak. A day is a reading
     * day when **any** live goal (ACTIVE or PAUSED) selects it — two goals with
     * complementary masks must not erase each other. With no live goal every day
     * is a reading day, so the streak degrades to plain consecutive days.
     */
    fun streakMaskOf(goals: List<Goal>): Int {
        val live = goals.filter { it.status == GoalStatus.ACTIVE || it.status == GoalStatus.PAUSED }
        if (live.isEmpty()) return defaultDaysMask()
        return live.fold(0) { acc, goal -> acc or goal.readingDaysMask }
    }

    /** Preset masks (F12.1): every day / weekdays (Mon–Fri) / weekends. */
    const val MASK_EVERY_DAY = 0b0111_1111
    const val MASK_WEEKDAYS_MON_FRI = 0b0001_1111 // Mon..Fri
    const val MASK_WEEKENDS = 0b0110_0000 // Sat (bit 5) + Sun (bit 6)

    /** Page delta the reader has made since goal start, for progress bars. */
    fun deltaPages(currentPage: Int, startPage: Int): Int = (currentPage - startPage).coerceAtLeast(0)

    /**
     * F12.2 goal math (pure, test-first): remaining pages ÷ remaining reading days,
     * ahead/behind against the linear plan over selected days.
     *
     * [targetDate] wins when both targets are set (finish-by-date constrains [targetDays]).
     * [pagesSinceStart] feeds pages-read-since-start; [wordsPerPage] converts the daily
     * page target into a minutes estimate with [wpm].
     *
     * RP-036: [todayTargetMet] is the caller's verdict that today's share is done —
     * today then drops out of [GoalCalculation.readingDaysLeft], because a finished
     * day no longer consumes reading-day budget (its pages are already out of
     * `remainingPages`). The plan line keeps the target that covered today, so
     * finishing today never makes the elapsed days look like a shortfall.
     *
     * RP-042 (ADR-003): [pausedDays] / [pausedOn] are the same pause inputs as
     * [pace] — settled pauses shift the finish line out day-for-day and leave
     * the elapsed plan, an active pause freezes the plan horizon at
     * `pausedOn − 1`.
     *
     * RP-195: also reports the two things the calculation card shows but the
     * reading-day count cannot carry — [GoalCalculation.calendarDaysLeft] and
     * [GoalCalculation.targetDate] (the pause-shifted finish line).
     */
    fun calculation(
        today: LocalDate,
        startDay: LocalDate,
        targetDays: Int?,
        targetDate: LocalDate?,
        readingDaysMask: Int,
        currentPage: Int,
        startPage: Int,
        totalPages: Int,
        pagesReadSinceStart: Int,
        minutesPerPage: Double,
        todayTargetMet: Boolean = false,
        pausedDays: Int = 0,
        pausedOn: LocalDate? = null,
    ): GoalCalculation {
        val paused = pausedDays.coerceAtLeast(0)
        // "Finish in N days" includes the start day: N-1 days after it.
        val baseTargetDate = targetDate
            ?: startDay.plusDays((targetDays ?: 1).toLong().coerceAtLeast(1) - 1)
        // RP-042 (ADR-003): pause shifts the finish line out day-for-day, so the
        // daily target a paused goal started with survives the break.
        val effectiveTargetDate = baseTargetDate.plusDays(paused.toLong())

        // The window always starts at today (or the start day, before it begins).
        val fromDay = if (today.isAfter(startDay)) today else startDay
        // RP-036: a met today has no budget left to hand out.
        val budgetFromDay =
            if (todayTargetMet && !today.isBefore(startDay)) fromDay.plusDays(1) else fromDay
        var readingDaysLeft = 0
        var readingDaysIncludingToday = 0
        var cursor = fromDay
        val hardStop = effectiveTargetDate
        // RP-043: bound the calendar walk, not the reading days it finds — a
        // 500-day goal must be told it has 500 days left, not 366.
        var scanned = 0
        while (!cursor.isAfter(hardStop) && scanned < MAX_CALENDAR_SCAN_DAYS) {
            scanned++
            if (dayMatches(readingDaysMask, cursor)) {
                readingDaysIncludingToday++
                if (!cursor.isBefore(budgetFromDay)) readingDaysLeft++
            }
            cursor = cursor.plusDays(1)
        }

        val remainingPages = (totalPages - currentPage).coerceAtLeast(0)
        val dailyTargetPages =
            if (readingDaysLeft <= 0) remainingPages // no days left: show what remains
            else (remainingPages + readingDaysLeft - 1) / readingDaysLeft // ceil div
        // The target that covered today: it sets the plan line for days already
        // read, whether or not today turned out to be finished (RP-036).
        val plannedDailyTarget =
            if (readingDaysIncludingToday <= 0) remainingPages
            else (remainingPages + readingDaysIncludingToday - 1) / readingDaysIncludingToday

        // RP-055: a target is CEIL — truncating 4.2 min to 4 asks for less than
        // the day needs. A pace of 0 (book size not known yet) or a non-finite
        // one is honestly `null`, never a fabricated "1 minute"; done is 0.
        // The clamp only guards Double -> Int overflow on pathological input.
        val minutesNeeded = dailyTargetPages * minutesPerPage
        val dailyMinutes =
            when {
                remainingPages == 0 -> 0
                !minutesNeeded.isFinite() || minutesNeeded <= 0.0 -> null
                else ->
                    ceil(minutesNeeded).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
            }

        val daysSinceStart = ChronoUnit.DAYS.between(startDay, today).toInt().coerceAtLeast(0)

        // RP-195 (F12.2): the calendar half of "days left (calendar + reading
        // days)". Direct arithmetic, not the walk below — the walk is bounded
        // by MAX_CALENDAR_SCAN_DAYS only because it inspects each date, and a
        // date span is O(1). It shares [budgetFromDay] with the reading-day
        // count so a banked today leaves both budgets at once.
        val calendarDaysLeft =
            (ChronoUnit.DAYS.between(budgetFromDay, effectiveTargetDate).toInt() + 1)
                .coerceAtLeast(0)

        // Linear plan over selected days since start vs pages actually read.
        // RP-042 (ADR-003): an active pause freezes the horizon at `pausedOn − 1`
        // (the same rule as pace), and settled paused days leave the budget
        // entirely — a break must not show up as "behind".
        val planHorizon =
            if (pausedOn != null && !pausedOn.isAfter(today)) pausedOn.minusDays(1) else today
        val plannedDays = (countMaskedDays(startDay, planHorizon, readingDaysMask) - paused)
            .coerceAtLeast(0)
        val plannedPages = if (readingDaysLeft <= 0) remainingPages else plannedDays * plannedDailyTarget
        val deltaPages = pagesReadSinceStart - plannedPages
        // RP-034 (F12.2): drift is judged against ONE day's target — being on the
        // exact plan (delta == 0) is ON_TRACK, and a partial day of drift stays
        // ON_TRACK so the label only changes when a whole day's worth of pages
        // has been gained or lost. `deltaPages` carries the ±n for the UI.
        val progressState = when {
            remainingPages == 0 -> GoalProgress.DONE
            deltaPages >= dailyTargetPages -> GoalProgress.AHEAD
            deltaPages <= -dailyTargetPages -> GoalProgress.BEHIND
            else -> GoalProgress.ON_TRACK
        }

        return GoalCalculation(
            readingDaysLeft = readingDaysLeft,
            calendarDaysLeft = calendarDaysLeft,
            targetDate = dayKey(effectiveTargetDate),
            daysSinceStart = daysSinceStart,
            pagesSinceStart = pagesReadSinceStart,
            remainingPages = remainingPages,
            dailyTargetPages = dailyTargetPages,
            dailyMinutes = dailyMinutes,
            progressState = progressState,
            deltaPages = deltaPages,
        )
    }

    /**
     * F12.2: finish-by-date helper — the [LocalDate] that "finish in [days] days"
     * means, start day included. Inverse of [targetDaysBetween]. Pure so the wizard
     * can show the concrete date before creating the goal.
     */
    fun finishByDate(startDay: LocalDate, days: Int): LocalDate =
        startDay.plusDays(days.toLong().coerceAtLeast(1) - 1)

    /**
     * F12.2: days needed to finish by [by] starting [startDay] (start included),
     * always ≥ 1 — inverse of [finishByDate]. Used by the edit flow when the user
     * changes the finish-by date so [targetDays] stays consistent.
     */
    fun targetDaysBetween(startDay: LocalDate, by: LocalDate): Int =
        ChronoUnit.DAYS.between(startDay, by).toInt().coerceAtLeast(0) + 1

    /**
     * F12.2 (ADR-003): the goal's finish line after pauses — start day + target
     * days + every paused calendar day. Pure counterpart of the pause-aware
     * [pace]: the plan window extends by the pause span, so the original daily
     * target is preserved. Used by the UI to show the effective finish date.
     */
    fun pausedFinishDay(
        startDay: LocalDate,
        targetDays: Int,
        totalPausedDays: Int,
    ): LocalDate = startDay.plusDays(targetDays.toLong().coerceAtLeast(1) - 1 + totalPausedDays.toLong().coerceAtLeast(0))

    /**
     * B.4 / RP-197 (F12.2): build the [CompletedGoalSummary] recorded when a goal
     * closes — whether the reader tapped "mark done" or the book finished under
     * them (F12.2: "finishing the book completes the goal").
     *
     * [doneOn] is the day the transition happened; the caller supplies the
     * transition's clock so the count is reproducible. [daysTaken] uses the
     * same inclusive window as [targetDaysBetween] (start day counts), and
     * [pagesRead] the same clamp as [deltaPages].
     */
    fun completionSummary(
        startDay: LocalDate,
        doneOn: LocalDate,
        startPage: Int,
        currentPage: Int,
        pausedDays: Int,
    ): CompletedGoalSummary = CompletedGoalSummary(
        daysTaken = targetDaysBetween(startDay, doneOn),
        pagesRead = deltaPages(currentPage, startPage),
        pausedDays = pausedDays,
    )

    /** Inclusive masked-day count in [from, to]; iterations are bounded by
     *  [MAX_CALENDAR_SCAN_DAYS], the count itself is not (RP-043). */
    private fun countMaskedDays(from: LocalDate, to: LocalDate, mask: Int): Int {
        if (to.isBefore(from)) return 0
        var count = 0
        var cursor = from
        val limit = MAX_CALENDAR_SCAN_DAYS
        var seen = 0
        while (!cursor.isAfter(to) && seen < limit) {
            if (dayMatches(mask, cursor)) count++
            cursor = cursor.plusDays(1)
            seen++
        }
        return count
    }
}

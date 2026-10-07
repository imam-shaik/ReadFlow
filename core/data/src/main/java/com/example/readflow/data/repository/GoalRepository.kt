package com.example.readflow.data.repository

import androidx.room.withTransaction
import com.example.readflow.data.local.GoalDao
import com.example.readflow.data.local.GoalEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionDao
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Scheduling seam for goal↔reminder coupling (F12.2/ADR-003). [ReminderScheduler]
 * satisfies this in production (WorkManager); tests substitute a fake without an
 * Android context.
 */
interface GoalReminderScheduler {
    /**
     * RP-021: [everyNDays] participates in scheduling — non-null takes
     * precedence over [daysMask] (F12.3: day chips **or** every N days).
     */
    fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int? = null)
    fun cancel(reminderId: String)
}

/** Production binding of the seam onto the WorkManager-backed scheduler. */
@Singleton
class WorkManagerGoalReminderScheduler @Inject constructor(
    private val scheduler: ReminderScheduler,
) : GoalReminderScheduler {
    override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
        scheduler.schedule(timeMinutesOfDay, daysMask, reminderId, everyNDays)
    }

    override fun cancel(reminderId: String) {
        scheduler.cancel(reminderId)
    }
}

/** Goals repository (spec F12 / F12.2). */
@Singleton
class GoalRepository @Inject constructor(
    private val goalDao: GoalDao,
    private val reminderDao: ReminderDao,
    private val scheduler: GoalReminderScheduler,
    private val database: ReadFlowDatabase,
    /** RP-197: closing a goal snapshots the reading position it closed on. */
    private val positionDao: ReadingPositionDao,
) {
    fun observeAll(): Flow<List<Goal>> = goalDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeActiveForBook(bookId: String): Flow<Goal?> =
        goalDao.observeActiveForBook(bookId).map { it?.toDomain() }

    suspend fun get(id: String): Goal? = goalDao.getById(id)?.toDomain()

    suspend fun create(
        bookId: String,
        startDate: String,
        targetDays: Int,
        readingDaysMask: Int,
        startPage: Int,
        minutesPerDay: Int?,
        targetDate: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Goal {
        val goal = GoalEntity(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            startDate = startDate,
            targetDate = targetDate,
            targetDays = targetDays,
            readingDaysMask = readingDaysMask,
            startPage = startPage,
            minutesPerDay = minutesPerDay,
            status = GoalStatus.ACTIVE.name,
            createdAt = now,
        )
        goalDao.upsert(goal)
        return goal.toDomain()
    }

    /**
     * F12.2: a done goal is closed forever — status flips first, then the goal's
     * reminders are unscheduled and disabled so nothing fires for it again.
     * RP-020: both writes commit together; scheduler side effects run only
     * after the commit (a failed reminder write rolls the close back entirely).
     *
     * RP-197 / B.4: the close also snapshots the completion sheet
     * ([GoalEngine.completionSummary]) from repository state — the stored
     * position and the transition's clock — inside the same transaction, so the
     * figures can never drift from the done transition. Re-closing an already
     * done goal is a no-op: the first snapshot is the one that is shown.
     */
    suspend fun markDone(id: String, now: Long = System.currentTimeMillis()) {
        val goal = goalDao.getById(id) ?: return
        if (goal.status == GoalStatus.DONE.name) return
        val reminders = remindersFor(id)
        val summary = GoalEngine.completionSummary(
            startDay = GoalEngine.parseDay(goal.startDate),
            doneOn = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate(),
            startPage = goal.startPage,
            currentPage = positionDao.get(goal.bookId)?.currentPage ?: 0,
            pausedDays = goal.pausedDays,
        )
        database.withTransaction {
            goalDao.upsert(
                goal.copy(
                    status = GoalStatus.DONE.name,
                    pausedAt = null,
                    completedDaysTaken = summary.daysTaken,
                    completedPagesRead = summary.pagesRead,
                    completedPausedDays = summary.pausedDays,
                ),
            )
            reminders.forEach { reminder -> reminderDao.upsert(reminder.copy(enabled = false)) }
        }
        reminders.forEach { scheduler.cancel(it.id) }
    }

    /**
     * RP-197 (F12.2): "finishing the book completes the goal" — every goal on
     * [bookId] that is still open is closed with exactly the snapshot a manual
     * mark-done would have taken. ACTIVE and PAUSED both close (a paused goal
     * whose book is finished has nothing left to pace); DONE and CANCELLED are
     * already closed forever and are left untouched.
     *
     * [now] is the book's completion clock so the day count reflects when the
     * book finished, not when this coroutine happens to run.
     */
    suspend fun completeGoalsForBook(bookId: String, now: Long = System.currentTimeMillis()) {
        goalDao.forBookOnce(bookId)
            .filter { it.isLive() }
            .forEach { entity -> markDone(entity.id, now) }
    }

    /**
     * RP-197 (B.4): dismissing the completion sheet clears the snapshot, so the
     * goal reopens as a plain DONE goal instead of replaying the celebration.
     */
    suspend fun clearCompletedSummary(id: String) {
        goalDao.clearCompletedSummary(id)
    }

    /** RP-208: typed status read instead of comparing the stored name — an
     *  unparsable row reads as still live, matching [toDomain]'s default. */
    private fun statusOf(entity: GoalEntity): GoalStatus = runCatching {
        GoalStatus.valueOf(entity.status)
    }.getOrDefault(GoalStatus.ACTIVE)

    /** Only ACTIVE and PAUSED goals are open; DONE and CANCELLED are closed
     *  forever (F12.2) and are never re-closed. */
    private fun GoalEntity.isLive(): Boolean = when (statusOf(this)) {
        GoalStatus.ACTIVE,
        GoalStatus.PAUSED,
        -> true

        GoalStatus.DONE,
        GoalStatus.CANCELLED,
        -> false
    }

    /**
     * F12.2 (ADR-003): pause freezes the pace horizon and silences the goal's
     * reminders (WorkManager work cancelled + row disabled). The pause day itself
     * is never a reading day. Idempotent: pausing a paused goal is a no-op.
     */
    suspend fun pause(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val goal = goalDao.getById(id) ?: return false
        if (goal.status != GoalStatus.ACTIVE.name || goal.pausedAt != null) return false
        val reminders = remindersFor(id)
        database.withTransaction {
            goalDao.upsert(goal.copy(status = GoalStatus.PAUSED.name, pausedAt = now))
            reminders.forEach { reminder -> reminderDao.upsert(reminder.copy(enabled = false)) }
        }
        reminders.forEach { scheduler.cancel(it.id) }
        return true
    }

    /**
     * F12.2 (ADR-003): resume from pause. The plan window extends by the whole
     * pause span ([GoalEngine.pausedFinishDay] shows the effective finish line;
     * pace recomputes from the folded [pausedDays]), so the daily target is
     * preserved. Re-enables and reschedules reminders. Idempotent guards:
     * resuming a goal that is not paused returns null.
     */
    suspend fun resume(
        id: String,
        today: LocalDate = LocalDate.now(),
        now: Long = System.currentTimeMillis(),
    ): Goal? {
        val goal = goalDao.getById(id) ?: return null
        val pausedAtMs = goal.pausedAt ?: return null
        val pausedOn = Instant.ofEpochMilli(pausedAtMs).atZone(ZoneId.systemDefault()).toLocalDate()
        // The pause day itself is never a reading day, so the span to credit is
        // [pausedOn … yesterday]; if the user reopens the goal later than the
        // pause start, the same span already covers it.
        val span = ChronoUnit.DAYS.between(pausedOn, today).toInt().coerceAtLeast(0)
        val updated = goal.copy(
            status = GoalStatus.ACTIVE.name,
            pausedAt = null,
            pausedDays = goal.pausedDays + span,
        )
        val reminders = remindersFor(id)
        database.withTransaction {
            goalDao.upsert(updated)
            reminders.forEach { reminder -> reminderDao.upsert(reminder.copy(enabled = true)) }
        }
        reminders.forEach { scheduler.schedule(it.timeMinutesOfDay, it.daysMask, it.id, it.everyNDays) }
        return updated.toDomain()
    }

    /**
     * F12.2: user-abandoned goal — closed like [markDone] but flagged CANCELLED;
     * reminders are silenced so a cancelled goal never notifies again.
     */
    suspend fun cancel(id: String) {
        val goal = goalDao.getById(id) ?: return
        val reminders = remindersFor(id)
        database.withTransaction {
            goalDao.upsert(goal.copy(status = GoalStatus.CANCELLED.name, pausedAt = null))
            reminders.forEach { reminder -> reminderDao.upsert(reminder.copy(enabled = false)) }
        }
        reminders.forEach { scheduler.cancel(it.id) }
    }

    /**
     * F12.2: extend a goal that outlived its horizon without resetting history —
     * [extraDays] shift the finish line by growing [targetDays] (and [targetDate]
     * by the same amount when the goal is dated).
     *
     * RP-189: a goal whose [targetDate] was edited stores no [targetDays] (the
     * date is the single source of truth), so the current span is derived from
     * that date before the extension is applied — both targets then move
     * together and stay consistent.
     */
    suspend fun extend(id: String, extraDays: Int): Goal? {
        require(extraDays > 0) { "extraDays must be positive, was $extraDays" }
        val goal = goalDao.getById(id) ?: return null
        val currentDays = goal.targetDays ?: goal.targetDate?.let { date ->
            GoalEngine.targetDaysBetween(
                GoalEngine.parseDay(goal.startDate),
                GoalEngine.parseDay(date),
            )
        } ?: 1
        val updated = goal.copy(
            targetDays = currentDays + extraDays,
            targetDate = goal.targetDate?.let { date ->
                GoalEngine.dayKey(GoalEngine.parseDay(date).plusDays(extraDays.toLong()))
            },
        )
        goalDao.upsert(updated)
        return updated.toDomain()
    }

    /**
     * F12.2: edit targets/days/mask. Mask changes reschedule reminders so
     * notifications follow the goal days (F12.3). [startDate]/[startPage] are
     * immutable — they anchor every already-measured delta.
     *
     * RP-189 edit contract: a parameter that is `null` means "unchanged" and
     * the stored value is preserved — so a mask-only or minutes-only edit can
     * never wipe a date target, and a days edit no longer clears it either.
     * The one exception is an explicit [targetDate]: a finish-by date is the
     * single source of truth, so the derived [targetDays] is dropped and
     * recomputed from the date by readers (`GoalEngine.targetDaysBetween`).
     *
     * RP-062: the second exception is [clearMinutesPerDay]. Because `null`
     * already means "keep", plain null can never say "drop the minutes
     * target" — which is what the edit dialog sends when the user empties the
     * field. The flag is explicit, opt-in and wins over [minutesPerDay], so
     * F12.1's optional target can be set, changed *and* cleared.
     */
    suspend fun edit(
        id: String,
        targetDays: Int? = null,
        targetDate: String? = null,
        readingDaysMask: Int? = null,
        minutesPerDay: Int? = null,
        clearMinutesPerDay: Boolean = false,
    ): Goal? {
        val goal = goalDao.getById(id) ?: return null
        val updated = goal.copy(
            // RP-189: explicit date → date wins, derived days is dropped;
            // otherwise only touch [targetDays] when it was supplied.
            targetDays = if (targetDate !== null) null else (targetDays ?: goal.targetDays),
            // RP-189: only touch [targetDate] if it was supplied; otherwise keep
            // the existing value (a days-only edit no longer clears a stored date).
            targetDate = targetDate ?: goal.targetDate,
            readingDaysMask = readingDaysMask ?: goal.readingDaysMask,
            // RP-062: an explicit clear drops the target; otherwise null keeps
            // it (RP-189) and a supplied value replaces it.
            minutesPerDay = if (clearMinutesPerDay) null else (minutesPerDay ?: goal.minutesPerDay),
        )
        val reminders = remindersFor(id)
        database.withTransaction {
            goalDao.upsert(updated)
            if (readingDaysMask != null && readingDaysMask != goal.readingDaysMask) {
                reminders.forEach { reminder -> reminderDao.upsert(reminder.copy(daysMask = readingDaysMask)) }
            }
        }
        if (readingDaysMask != null && readingDaysMask != goal.readingDaysMask) {
            reminders.forEach {
                scheduler.schedule(it.timeMinutesOfDay, readingDaysMask, it.id, it.everyNDays)
            }
        }
        return updated.toDomain()
    }

    private suspend fun remindersFor(goalId: String): List<ReminderEntity> = reminderDao.forGoal(goalId)

    private fun GoalEntity.toDomain() = Goal(
        id = id,
        bookId = bookId,
        startDate = startDate,
        targetDate = targetDate,
        targetDays = targetDays,
        readingDaysMask = readingDaysMask,
        startPage = startPage,
        minutesPerDay = minutesPerDay,
        status = runCatching { GoalStatus.valueOf(status) }.getOrDefault(GoalStatus.ACTIVE),
        createdAt = createdAt,
        pausedAt = pausedAt,
        pausedDays = pausedDays,
        // RP-197 / B.4: all three columns are written together, so anything
        // less than the full set reads as "no sheet" rather than inventing 0s.
        completedSummary = if (
            completedDaysTaken != null && completedPagesRead != null && completedPausedDays != null
        ) {
            GoalEngine.CompletedGoalSummary(
                daysTaken = completedDaysTaken,
                pagesRead = completedPagesRead,
                pausedDays = completedPausedDays,
            )
        } else {
            null
        },
    )
}

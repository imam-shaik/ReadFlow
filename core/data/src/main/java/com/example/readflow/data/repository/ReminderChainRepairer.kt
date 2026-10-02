package com.example.readflow.data.repository

import javax.inject.Inject
import javax.inject.Singleton

/**
 * E.3 self-healing: when the health provider reports a broken worker chain
 * (fired before, nothing enqueued now), the user-facing "Repair" action books
 * the next occurrence for every enabled reminder. Depends on the same seam the
 * goal-creation flow uses ([GoalReminderScheduler] — production binds the
 * WorkManager scheduler), so the repaired state is identical to a fresh
 * schedule and tests substitute a fake without an Android context.
 */
@Singleton
class ReminderChainRepairer @Inject constructor(
    private val reminderRepository: ReminderRepository,
    private val scheduler: GoalReminderScheduler,
) {
    /** Re-schedules every enabled reminder; returns how many were re-booked. */
    suspend fun rescheduleAll(): Int {
        val enabled = reminderRepository.enabledOnce()
        enabled.forEach { scheduler.schedule(it.timeMinutesOfDay, it.daysMask, it.id, it.everyNDays) }
        return enabled.size
    }
}

package com.example.readflow.data.repository

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.readflow.data.worker.ReminderWorker
import com.example.readflow.model.ReminderEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules the next occurrence of a reminder as unique one-time WorkManager work;
 * the worker re-schedules itself after each fire (chain across days, survives reboot —
 * WorkManager persists queued work).
 */
@Singleton
class ReminderScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /**
     * RP-021: [everyNDays] (non-null) selects the aligned-day math; null keeps
     * the weekday-mask path unchanged.
     */
    fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int? = null) {
        // RP-037: one clock read for both the date and the delay — two reads can
        // straddle midnight, and the engine measures real elapsed time (DST-safe).
        val nowMs = System.currentTimeMillis()
        val delayMinutes = if (everyNDays != null) {
            ReminderEngine.minutesUntilNextEveryNDays(
                nowMs = nowMs,
                timeMinutesOfDay = timeMinutesOfDay,
                everyNDays = everyNDays,
            )
        } else {
            ReminderEngine.minutesUntilNext(
                nowMs = nowMs,
                timeMinutesOfDay = timeMinutesOfDay,
                daysMask = daysMask,
            )
        }
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setInputData(workDataOf(ReminderWorker.KEY_REMINDER_ID to reminderId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(reminderId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun cancel(reminderId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(reminderId))
    }

    companion object {
        fun uniqueName(reminderId: String) = "reminder_$reminderId"
    }
}

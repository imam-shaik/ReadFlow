package com.example.readflow.data.repository

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.readflow.data.worker.ReminderWorker
import com.example.readflow.model.ReminderEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalTime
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
    fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String) {
        val nowMinutes = LocalTime.now().toSecondOfDay() / 60
        val delayMinutes = ReminderEngine.minutesUntilNext(
            today = LocalDate.now(),
            nowMinutesOfDay = nowMinutes,
            timeMinutesOfDay = timeMinutesOfDay,
            daysMask = daysMask,
        )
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

package com.example.readflow.data.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.repository.ReminderScheduler
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * F12.5 reliability: re-arms every enabled reminder's next occurrence after
 * BOOT_COMPLETED, MY_PACKAGE_REPLACED, TIMEZONE_CHANGED or TIME_SET.
 *
 * WorkManager work is persisted, but its computed delays drift when the clock
 * or timezone changes, and reboot timing is not guaranteed — this receiver
 * recomputes each reminder from its weekly pattern per D10 (java.time, DST-safe).
 */
@AndroidEntryPoint
class ReminderRescheduleReceiver : BroadcastReceiver() {

    @Inject lateinit var reminderDao: ReminderDao

    @Inject lateinit var scheduler: ReminderScheduler

    /**
     * RP-026: launches go through the supervised application scope (with its
     * catch handler) — a bare `CoroutineScope(Dispatchers.IO)` would deliver
     * any failure straight to the default uncaught handler and crash the app
     * during the broadcast.
     */
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESCHEDULE_ACTIONS) return
        // goAsync() is null unless the framework dispatched this broadcast
        // (direct invocation, e.g. tests); null means nothing to finish.
        val pending: BroadcastReceiver.PendingResult? = goAsync()
        appScope.launch {
            try {
                reminderDao.enabledOnce().forEach { reminder ->
                    scheduler.schedule(
                        timeMinutesOfDay = reminder.timeMinutesOfDay,
                        daysMask = reminder.daysMask,
                        reminderId = reminder.id,
                    )
                }
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        /** Triggering actions per F12.5 (named, manifest-registered). */
        val RESCHEDULE_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
        )
    }
}

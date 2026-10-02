package com.example.readflow.data.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.model.GoalEngine
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Notification actions (F12.4, N8): Snooze 30 min / 1 h re-schedules a one-off fire
 * without touching the weekly pattern; Skip today sets skipDate so today's slot
 * stays quiet while the weekly schedule continues (worker self-reschedules).
 */
@AndroidEntryPoint
class ReminderActionReceiver : BroadcastReceiver() {

    @Inject lateinit var reminderDao: ReminderDao

    @Inject lateinit var scheduler: ReminderScheduler

    /** RP-026: supervised application scope — failures are caught, never crash. */
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: return
        val pending = goAsync()
        appScope.launch {
            try {
                when (intent.action) {
                    ACTION_SNOOZE -> {
                        val delayMs = intent.getLongExtra(EXTRA_SNOOZE_MS, DEFAULT_SNOOZE_MS)
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            ReminderScheduler.uniqueName(reminderId) + SNOOZE_WORK_SUFFIX,
                            ExistingWorkPolicy.REPLACE,
                            OneTimeWorkRequestBuilder<ReminderWorker>()
                                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                                .setInputData(
                                    workDataOf(
                                        ReminderWorker.KEY_REMINDER_ID to reminderId,
                                        // RP-049: a snooze is an explicit second
                                        // notice of today's slot, so it alone
                                        // bypasses the once-per-day guard.
                                        ReminderWorker.KEY_ALLOW_REFIRE to true,
                                    ),
                                )
                                .build(),
                        )
                    }
                    ACTION_SKIP -> {
                        val reminder = reminderDao.getById(reminderId)
                        if (reminder != null) {
                            reminderDao.upsert(reminder.copy(skipDate = GoalEngine.today().toString()))
                        }
                    }
                }
            } finally {
                // null when invoked directly (tests); never null in production.
                pending?.finish()
            }
        }
    }

    companion object {
        const val ACTION_SNOOZE = "com.example.readflow.action.SNOOZE"
        const val ACTION_SKIP = "com.example.readflow.action.SKIP"
        const val EXTRA_REMINDER_ID = "reminder_id"
        const val EXTRA_SNOOZE_MS = "snooze_ms"
        const val SNOOZE_WORK_SUFFIX = "_snooze"

        /** Fallback used only if the extra is missing (never in practice). */
        const val DEFAULT_SNOOZE_MS = 30L * 60 * 1000
    }
}

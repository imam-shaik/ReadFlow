package com.example.readflow

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.readflow.data.worker.AnnotationPurgeWorker
import com.example.readflow.data.worker.BookPurgeWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ReadFlowApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    @Inject
    lateinit var indexScheduler: com.example.readflow.data.worker.IndexScheduler

    @Inject
    lateinit var storageSweeper: com.example.readflow.data.files.StorageSweeper

    override fun onCreate() {
        super.onCreate()
        createReminderChannel()
        scheduleAnnotationPurge()
        scheduleBookPurge()
        // WS-6.3: anything left PENDING (import interrupted, first run) indexes now.
        indexScheduler.requestIndexing()
        // RP-002: crash leftovers (*.tmp, unreferenced stored copies) — cold start.
        storageSweeper.sweepOnStartup()
    }

    /**
     * F9.6: physical purge + media cleanup happens on the next cold start after the
     * 24-hour Undo window. Unique work with KEEP policy — cold starts never stack jobs.
     */
    private fun scheduleAnnotationPurge() {
        val request = OneTimeWorkRequestBuilder<AnnotationPurgeWorker>().build()
        WorkManager.getInstance(this)
            .enqueueUniqueWork(AnnotationPurgeWorker.UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** F1.6 (Wave C): same pattern for soft-deleted books (Undo window then purge). */
    private fun scheduleBookPurge() {
        val request = OneTimeWorkRequestBuilder<BookPurgeWorker>().build()
        WorkManager.getInstance(this)
            .enqueueUniqueWork(BookPurgeWorker.UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
    }

    private fun createReminderChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(REMINDER_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    REMINDER_CHANNEL_ID,
                    getString(com.example.readflow.data.R.string.reminder_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description =
                        getString(com.example.readflow.data.R.string.reminder_channel_desc)
                },
            )
        }
        // RP-006/F12.3: the spec-mandated "Goal updates" channel, low importance —
        // created up front so goal notifications land in a user-visible home.
        if (manager.getNotificationChannel(GOAL_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    GOAL_CHANNEL_ID,
                    getString(com.example.readflow.data.R.string.reminder_channel_goal_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description =
                        getString(com.example.readflow.data.R.string.reminder_channel_goal_desc)
                },
            )
        }
    }

    companion object {
        const val REMINDER_CHANNEL_ID = "reading_reminders"
        const val GOAL_CHANNEL_ID = "goal_updates"
    }
}

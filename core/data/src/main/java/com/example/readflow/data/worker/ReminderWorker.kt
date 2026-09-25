package com.example.readflow.data.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.readflow.data.local.BookDao
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.ReminderEngine
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fires one reminder occurrence (spec F11, N10): checks the weekday mask, shows an
 * honest notification when permitted, marks fired, then schedules the next occurrence.
 */
@HiltWorker
class ReminderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val reminderDao: ReminderDao,
    private val bookDao: BookDao,
    private val scheduler: ReminderScheduler,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val reminderId = inputData.getString(KEY_REMINDER_ID) ?: return@withContext Result.success()
        val reminder = reminderDao.getById(reminderId) ?: return@withContext Result.success()
        if (!reminder.enabled) return@withContext Result.success()

        val today = GoalEngine.today()
        if (ReminderEngine.shouldNotifyToday(today, reminder.daysMask)) {
            showNotification(reminderId, reminder.bookId)
        }
        reminderDao.markFired(reminderId, System.currentTimeMillis())
        scheduler.schedule(reminder.timeMinutesOfDay, reminder.daysMask, reminderId)
        Result.success()
    }

    private suspend fun showNotification(reminderId: String, bookId: String?) {
        val context = applicationContext
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val canPost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (!canPost || !notificationManager.areNotificationsEnabled()) return

        ensureChannel(notificationManager)

        val bookTitle = bookId?.let { bookDao.getById(it)?.title }
        val body = if (bookTitle != null) {
            context.getString(com.example.readflow.data.R.string.reminder_body_book, bookTitle)
        } else {
            context.getString(com.example.readflow.data.R.string.reminder_body)
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent().setClassName(context.packageName, "com.example.readflow.MainActivity")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            reminderId.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(context.getString(com.example.readflow.data.R.string.reminder_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(reminderId.hashCode(), notification)
    }

    private fun ensureChannel(notificationManager: NotificationManager) {
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            applicationContext.getString(com.example.readflow.data.R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = applicationContext.getString(com.example.readflow.data.R.string.reminder_channel_desc)
        }
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        const val KEY_REMINDER_ID = "reminder_id"
        const val CHANNEL_ID = "reading_reminders"
    }
}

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
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.GoalDao
import com.example.readflow.data.local.ReadingPositionDao
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.toDomain
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.ReadingPace
import com.example.readflow.model.ReminderEngine
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fires one reminder occurrence (spec F12, N10): checks the weekday mask, shows an
 * honest notification when permitted, marks fired, then schedules the next occurrence.
 */
@HiltWorker
class ReminderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val reminderDao: ReminderDao,
    private val bookDao: BookDao,
    private val scheduler: ReminderScheduler,
    private val readingPositionDao: ReadingPositionDao,
    private val goalDao: GoalDao,
    private val dailyStatDao: DailyStatDao,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val reminderId = inputData.getString(KEY_REMINDER_ID) ?: return@withContext Result.success()
        val reminder = reminderDao.getById(reminderId) ?: return@withContext Result.success()
        if (!reminder.enabled) return@withContext Result.success()

        val today = GoalEngine.today()
        // RP-049: every guard — scheduled today, not skipped, target not met,
        // slot not already consumed today — lives in the pure engine so the
        // max-one-post-per-day rule has tests of its own.
        val goalTargetMet = dailyStatDao.getOnce(GoalEngine.dayKey(today))?.goalMet == true
        val shouldNotify = ReminderEngine.shouldFire(
            reminder = reminder.toDomain(),
            today = today,
            goalTargetMet = goalTargetMet,
            // F12.4 snooze: a deliberate second notice of the same slot; it is
            // the only input that lifts the once-per-day guard.
            allowRefire = inputData.getBoolean(KEY_ALLOW_REFIRE, false),
        )
        val posted = if (shouldNotify) showNotification(reminderId, reminder.bookId) else false
        // RP-027: `lastFiredAt` means "slot consumed" — a real post, or a
        // deliberately quiet day (goal met / skipped / not a scheduled day,
        // RP-006). An attempted post that the platform blocks (permission
        // denied, notifications off) never counts as fired.
        if (posted || !shouldNotify) {
            reminderDao.markFired(reminderId, System.currentTimeMillis())
        }
        // The chain always rebooks — a blocked post must not kill future reminders.
        scheduler.schedule(reminder.timeMinutesOfDay, reminder.daysMask, reminderId, reminder.everyNDays)
        Result.success()
    }

    /**
     * Returns true only when a notification was actually handed to the system
     * (RP-027); false when posting is blocked or [bookId] handling failed.
     */
    private suspend fun showNotification(reminderId: String, bookId: String?): Boolean {
        val context = applicationContext
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val canPost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (!canPost || !notificationManager.areNotificationsEnabled()) return false

        ensureChannel(notificationManager)

        val bookTitle = bookId?.let { bookDao.getById(it)?.title }
        // F12.4 body: the goal's page range + estimated minutes; fall back to
        // plain honest copy whenever a single input is missing (never invent).
        val body = composeGoalBody(bookId, bookTitle) ?: if (bookTitle != null) {
            context.getString(com.example.readflow.data.R.string.reminder_body_book, bookTitle)
        } else {
            context.getString(com.example.readflow.data.R.string.reminder_body)
        }

        // E.1/F12.4: the tap deep-links into the exact book (readflow://book/{id});
        // only a reminder without a book falls back to the plain launcher intent.
        val launchIntent = if (bookId != null) {
            Intent(Intent.ACTION_VIEW, com.example.readflow.data.DeepLinks.bookUri(bookId))
        } else {
            context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent().setClassName(context.packageName, "com.example.readflow.MainActivity")
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            reminderId.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // F12.4: Snooze 30 min / 1 h + Skip today — honest, quiet, always available.
        val snooze30 = PendingIntent.getBroadcast(
            context,
            (reminderId + ACTION_SNOOZE_SUFFIX).hashCode(),
            snoozeIntent(context, reminderId, SNOOZE_30_MIN_MS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snooze60 = PendingIntent.getBroadcast(
            context,
            (reminderId + ACTION_SNOOZE_60_SUFFIX).hashCode(),
            snoozeIntent(context, reminderId, SNOOZE_60_MIN_MS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val skip = PendingIntent.getBroadcast(
            context,
            (reminderId + ACTION_SKIP_SUFFIX).hashCode(),
            skipIntent(context, reminderId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // F12.4: the lock screen must not expose the book title — the public
        // version is the generic copy, the full text stays behind the cipher.
        val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(context.getString(com.example.readflow.data.R.string.reminder_title))
            .setContentText(context.getString(com.example.readflow.data.R.string.reminder_body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(context.getString(com.example.readflow.data.R.string.reminder_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setContentIntent(pendingIntent)
            .addAction(
                0,
                context.getString(com.example.readflow.data.R.string.reminder_read_now),
                pendingIntent,
            )
            .addAction(0, context.getString(com.example.readflow.data.R.string.reminder_snooze_30), snooze30)
            .addAction(0, context.getString(com.example.readflow.data.R.string.reminder_snooze_60), snooze60)
            .addAction(0, context.getString(com.example.readflow.data.R.string.reminder_skip_today), skip)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(reminderId.hashCode(), notification)
        return true
    }

    /**
     * F12.4 body: `Book · pages A → B today (≈min)` where A→B is today's goal
     * range (current page + daily target, capped at the last page) and ≈min is
     * GoalEngine's own estimate — the same call the goal screen makes. Null when
     * any input is missing or the target is empty; the caller falls back.
     */
    private suspend fun composeGoalBody(bookId: String?, bookTitle: String?): String? {
        if (bookId == null || bookTitle == null) return null
        val book = bookDao.getById(bookId) ?: return null
        val totalPages = book.totalPages ?: return null
        if (totalPages <= 0) return null
        val goal = goalDao.activeForBookOnce(bookId) ?: return null
        val currentPage = (readingPositionDao.get(bookId)?.currentPage ?: 0).coerceIn(0, totalPages)
        val wordsPerPage = book.totalWords?.takeIf { it > 0 }?.toDouble()?.div(totalPages)
            ?: SessionRecorder.WORDS_PER_PAGE_FALLBACK
        // RP-036: the body quotes what is left to read — a day already met has
        // spent its budget, so it is not offered as one of the reading days.
        val todayTargetMet =
            dailyStatDao.getOnce(GoalEngine.dayKey(GoalEngine.today()))?.goalMet == true
        val calculation = GoalEngine.calculation(
            today = GoalEngine.today(),
            startDay = GoalEngine.parseDay(goal.startDate),
            targetDays = goal.targetDays
                ?: goal.targetDate?.let {
                    GoalEngine.targetDaysBetween(GoalEngine.parseDay(goal.startDate), GoalEngine.parseDay(it))
                }
                ?: 1,
            targetDate = goal.targetDate?.let(GoalEngine::parseDay),
            readingDaysMask = goal.readingDaysMask,
            currentPage = currentPage,
            startPage = goal.startPage,
            totalPages = totalPages,
            pagesReadSinceStart = GoalEngine.deltaPages(currentPage, goal.startPage),
            minutesPerPage = wordsPerPage / ReadingPace.WPM_DEFAULT,
            todayTargetMet = todayTargetMet,
            // RP-042 (ADR-003): settled pauses moved the finish line, so the
            // pages quoted in the body are the target a paused goal still has.
            pausedDays = goal.pausedDays,
        )
        val dailyTarget = calculation.dailyTargetPages
        val minutes = calculation.dailyMinutes
        if (dailyTarget <= 0 || minutes == null || minutes <= 0) return null
        val firstPage = if (currentPage <= 0) 1 else currentPage
        val lastPage = minOf(totalPages, firstPage + dailyTarget)
        return applicationContext.getString(
            com.example.readflow.data.R.string.reminder_body_goal,
            bookTitle,
            firstPage,
            lastPage,
            minutes,
        )
    }

    private fun snoozeIntent(context: Context, reminderId: String, delayMs: Long) =
        Intent(context, ReminderActionReceiver::class.java).apply {
            action = ReminderActionReceiver.ACTION_SNOOZE
            putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, reminderId)
            putExtra(ReminderActionReceiver.EXTRA_SNOOZE_MS, delayMs)
        }

    private fun skipIntent(context: Context, reminderId: String) =
        Intent(context, ReminderActionReceiver::class.java).apply {
            action = ReminderActionReceiver.ACTION_SKIP
            putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, reminderId)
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

        /**
         * Set only by the F12.4 snooze action: this run is a deliberate
         * second notice of today's slot (RP-049 guard 5 bypass).
         */
        const val KEY_ALLOW_REFIRE = "allow_refire"
        const val CHANNEL_ID = "reading_reminders"

        /** PendingIntent request-key suffixes (keep IDs distinct per action). */
        const val ACTION_SNOOZE_SUFFIX = "_snooze30"
        const val ACTION_SNOOZE_60_SUFFIX = "_snooze60"
        const val ACTION_SKIP_SUFFIX = "_skip"

        /** F12.4 snooze options. */
        const val SNOOZE_30_MIN_MS = 30L * 60 * 1000
        const val SNOOZE_60_MIN_MS = 60L * 60 * 1000
    }
}

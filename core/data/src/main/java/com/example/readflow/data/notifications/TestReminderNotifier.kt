package com.example.readflow.data.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.readflow.data.R
import com.example.readflow.data.worker.ReminderWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam for the E.2 test-fire (N6): the settings UI/tests see this, not the
 * NotificationManager. Production binds [TestReminderNotifier].
 */
interface TestReminderSender {
    /** `true` when the notification was posted; `false` when the OS would suppress it. */
    fun sendTestReminder(): Boolean
}

/**
 * E.2 "Send test reminder": one immediate, plainly-labelled notification on the
 * SAME channel the real reminders use — it answers exactly the question "will
 * the reminder banner appear on this device?", so it must pass the same OS
 * gating: permission denied or notifications disabled → honest `false`, which
 * the UI reports instead of pretending the test fired.
 */
@Singleton
class TestReminderNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: Clock,
) : TestReminderSender {
    /** `true` when the notification was posted; `false` when the OS would suppress it. */
    override fun sendTestReminder(): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted || !manager.areNotificationsEnabled()) return false
        ensureChannel(manager)
        val body = context.getString(R.string.reminder_test_body)
        val notification = NotificationCompat.Builder(context, ReminderWorker.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle(context.getString(R.string.reminder_test_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        // Unique per send so repeated tests are visible instead of silently replacing.
        manager.notify(
            TEST_NOTIFICATION_BASE_ID + (clock.millis() % TEST_ID_SPAN).toInt(),
            notification,
        )
        return true
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(ReminderWorker.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            ReminderWorker.CHANNEL_ID,
            context.getString(R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.reminder_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        /** Base id for test notifications; millis-modulo keeps repeats distinct. */
        const val TEST_NOTIFICATION_BASE_ID = 424_200

        /** Span for the millis-derived id offset (keeps ids well below overflow). */
        const val TEST_ID_SPAN = 100_000
    }
}

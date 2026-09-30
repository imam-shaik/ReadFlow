package com.example.readflow.data.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.readflow.model.Reminder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * What the settings reminder-health UI shows (E.3, F12.5): the next scheduled
 * occurrence, how many reminders are enabled, whether the last fire looks
 * missed (worker chain broken), and the notification permission state.
 */
data class ReminderHealth(
    val enabledCount: Int,
    val nextOccurrence: Instant?,
    val missedLastFire: Boolean,
    val notificationsGranted: Boolean,
)

/**
 * The only WorkManager surface the settings UI reaches (N6): tests bind a fake
 * (WorkInfo has no public constructor, so the seam carries domain data —
 * epoch millis — not WorkManager types).
 */
interface ReminderHealthSource {
    /**
     * Epoch millis of the reminder's next ENQUEUED occurrence, or null when
     * nothing is scheduled; emits again whenever the schedule changes.
     */
    fun observeNextScheduledMillis(reminderId: String): Flow<Long?>
}

/**
 * Real source: WorkManager's reactive flow for the reminder's unique work.
 * `getNextScheduleTimeMillis` (verified against WorkManager 2.12.0) carries the
 * enqueued occurrence's epoch schedule time; the worker re-books itself after
 * every fire, so exactly one ENQUEUED info per healthy reminder is expected.
 */
@Singleton
class WorkManagerReminderHealthSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : ReminderHealthSource {

    override fun observeNextScheduledMillis(reminderId: String): Flow<Long?> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(ReminderScheduler.uniqueName(reminderId))
            .map { infos ->
                infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                    ?.nextScheduleTimeMillis
                    ?.takeIf { it > 0 }
            }
}

/** Combines reminder rows with schedule and permission state (E.3). */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class ReminderHealthProvider @Inject constructor(
    private val reminderRepository: ReminderRepository,
    private val healthSource: ReminderHealthSource,
    @ApplicationContext private val context: Context,
) {
    fun observe(): Flow<ReminderHealth> =
        reminderRepository.observeAll().flatMapLatest { reminders ->
            val enabled = reminders.filter { it.enabled }
            if (enabled.isEmpty()) {
                flowOf(snapshot(reminders, enabled, nextMillis = null))
            } else {
                combine(enabled.map { healthSource.observeNextScheduledMillis(it.id) }) { nextList ->
                    snapshot(reminders, enabled, nextList.filterNotNull().minOrNull())
                }
            }
        }

    /**
     * "Missed" = a fire happened before but no occurrence is enqueued anymore —
     * the worker's self-rescheduling chain was broken (work removed, wipe, or a
     * boot gap). Permission is sampled per emission; the UI re-checks on resume.
     */
    private fun snapshot(
        reminders: List<Reminder>,
        enabled: List<Reminder>,
        nextMillis: Long?,
    ): ReminderHealth {
        val lastFired = reminders.mapNotNull { it.lastFiredAt }.maxOrNull()
        return ReminderHealth(
            enabledCount = enabled.size,
            nextOccurrence = nextMillis?.let { Instant.ofEpochMilli(it) },
            missedLastFire = lastFired != null && enabled.isNotEmpty() && nextMillis == null,
            notificationsGranted = notificationsGranted(),
        )
    }

    private fun notificationsGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
}

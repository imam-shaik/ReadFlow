package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * E.3 (F12.5): reminder-health aggregation against a fake schedule source and
 * the real ReminderRepository (Room), plus the chain-repair action which must
 * re-book every enabled reminder through the same scheduling seam the creation
 * flow uses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderHealthProviderTest {

    /** Controllable fake of the WorkManager seam (epoch millis per reminder). */
    private class FakeSource : ReminderHealthSource {
        val schedules = mutableMapOf<String, MutableStateFlow<Long?>>()
        var emitted = mutableSetOf<String>()

        override fun observeNextScheduledMillis(reminderId: String): Flow<Long?> {
            emitted += reminderId
            return schedules.getOrPut(reminderId) { MutableStateFlow(null) }
        }

        fun emit(reminderId: String, millis: Long?) {
            schedules.getOrPut(reminderId) { MutableStateFlow(null) }.value = millis
        }
    }

    /** Recording scheduler fake (mirrors GoalDetailViewModelTest's FakeScheduler). */
    private class RecordingScheduler : GoalReminderScheduler {
        val scheduled = mutableListOf<Triple<Int, Int, String>>()
        val cancelled = mutableListOf<String>()

        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
            scheduled += Triple(timeMinutesOfDay, daysMask, reminderId)
        }

        override fun cancel(reminderId: String) {
            cancelled += reminderId
        }
    }

    private lateinit var db: ReadFlowDatabase
    private lateinit var reminderRepository: ReminderRepository
    private val source = FakeSource()
    private val scheduler = RecordingScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        reminderRepository = ReminderRepository(db.reminderDao())
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun provider() = ReminderHealthProvider(
        reminderRepository,
        source,
        ApplicationProvider.getApplicationContext<Context>(),
    )

    @Test
    fun noReminders_reportsZeroEnabledAndNoNext() = runTest {
        val health = provider().observe().first()

        assertEquals(0, health.enabledCount)
        assertNull(health.nextOccurrence)
        assertFalse(health.missedLastFire)
    }

    @Test
    fun enabledReminder_reportsNextOccurrenceFromSource() = runTest {
        val reminder = reminderRepository.create(
            goalId = null, bookId = "b1", timeMinutesOfDay = 20 * 60, daysMask = 0b1111111,
        )
        source.emit(reminder.id, 1_800_000_000_000L)

        val health = provider().observe().first()

        assertEquals(1, health.enabledCount)
        assertEquals(1_800_000_000_000L, health.nextOccurrence!!.toEpochMilli())
        assertFalse(health.missedLastFire)
    }

    @Test
    fun disabledReminders_doNotCountTowardHealth() = runTest {
        val reminder = reminderRepository.create(
            goalId = null, bookId = "b1", timeMinutesOfDay = 20 * 60, daysMask = 0b1111111,
        )
        reminderRepository.setEnabled(reminder.id, false)

        val health = provider().observe().first()

        assertEquals(0, health.enabledCount)
        assertNull(health.nextOccurrence)
        // Never fired + disabled → not "missed" (nothing the user expects).
        assertFalse(health.missedLastFire)
    }

    @Test
    fun firedButNothingEnqueued_reportsMissedChain() = runTest {
        val reminder = reminderRepository.create(
            goalId = null, bookId = "b1", timeMinutesOfDay = 20 * 60, daysMask = 0b1111111,
        )
        reminderRepository.markFired(reminder.id, at = 1_700_000_000_000L)
        // Source emits null: the worker chain is broken.
        source.emit(reminder.id, null)

        val health = provider().observe().first()

        assertTrue(health.missedLastFire)
        assertNull(health.nextOccurrence)
    }

    @Test
    fun nextOccurrence_takesEarliestAcrossReminders() = runTest {
        val first = reminderRepository.create(
            goalId = null, bookId = "b1", timeMinutesOfDay = 20 * 60, daysMask = 0b1111111,
        )
        val second = reminderRepository.create(
            goalId = null, bookId = "b2", timeMinutesOfDay = 8 * 60, daysMask = 0b1111111,
        )
        source.emit(first.id, 3_000_000_000_000L)
        source.emit(second.id, 2_000_000_000_000L)

        val health = provider().observe().first()

        assertEquals(2_000_000_000_000L, health.nextOccurrence!!.toEpochMilli())
        assertEquals(2, health.enabledCount)
    }

    // -- E.3 repair action -------------------------------------------------------

    @Test
    fun repairer_rebooksEveryEnabledReminder_throughSchedulerSeam() = runTest {
        val first = reminderRepository.create(
            goalId = null, bookId = "b1", timeMinutesOfDay = 20 * 60, daysMask = 0b1111111,
        )
        val second = reminderRepository.create(
            goalId = null, bookId = "b2", timeMinutesOfDay = 7 * 60, daysMask = 0b0011000,
        )
        reminderRepository.setEnabled(second.id, false)

        val repaired = ReminderChainRepairer(reminderRepository, scheduler).rescheduleAll()

        assertEquals(1, repaired)
        assertEquals(listOf(Triple(20 * 60, 0b1111111, first.id)), scheduler.scheduled)
    }
}

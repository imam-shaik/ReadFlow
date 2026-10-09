package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.GoalStatus
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F12.2 (ADR-003): repository-level goal lifecycle ops — pause/resume/extend/
 * markDone/edit — against an in-memory Room database, with a fake reminder
 * scheduler capturing goal↔reminder coupling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalRepositoryTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var repository: GoalRepository
    private lateinit var scheduler: FakeScheduler

    private val monday = LocalDate.of(2026, 9, 21)

    private class FakeScheduler : GoalReminderScheduler {
        val scheduled = mutableListOf<Pair<String, Int>>() // reminderId to mask
        val cancelled = mutableListOf<String>()

        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
            scheduled += reminderId to daysMask
        }

        override fun cancel(reminderId: String) {
            cancelled += reminderId
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scheduler = FakeScheduler()
        repository = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = db.reminderDao(),
            scheduler = scheduler,
            database = db,
            positionDao = db.readingPositionDao(),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun createGoal(targetDays: Int = 10, mask: Int = 0b0111_1111): com.example.readflow.model.Goal =
        repository.create(
            bookId = "b1",
            startDate = monday.toString(),
            targetDays = targetDays,
            readingDaysMask = mask,
            startPage = 0,
            minutesPerDay = 30,
        )

    private suspend fun createReminder(goalId: String, daysMask: Int = 0b0111_1111): String {
        val entity = com.example.readflow.data.local.ReminderEntity(
            id = "r-$goalId",
            goalId = goalId,
            bookId = "b1",
            timeMinutesOfDay = 20 * 60,
            daysMask = daysMask,
            everyNDays = null,
            enabled = true,
            preciseTime = false,
            snoozedUntil = null,
            skipDate = null,
            lastFiredAt = null,
        )
        db.reminderDao().upsert(entity)
        return entity.id
    }

    @Test
    fun pause_setsStatusAndSilencesReminders() = runTest {
        val goal = createGoal()
        createReminder(goal.id)

        val paused = repository.pause(goal.id, now = 1_000L)

        assertTrue(paused)
        val after = repository.get(goal.id)!!
        assertEquals(GoalStatus.PAUSED, after.status)
        assertNotNull(after.pausedAt)
        assertFalse(db.reminderDao().getById("r-${goal.id}")!!.enabled)
        assertEquals(listOf("r-${goal.id}"), scheduler.cancelled)
    }

    @Test
    fun pause_isIdempotent() = runTest {
        val goal = createGoal()
        assertTrue(repository.pause(goal.id, now = 1_000L))
        // Second pause on a PAUSED goal must be rejected, preserving the original pausedAt.
        assertFalse(repository.pause(goal.id, now = 2_000L))
        assertEquals(1_000L, repository.get(goal.id)!!.pausedAt)
    }

    @Test
    fun pause_statusRowNotRecognised_readsAsActiveAndPauses() = runTest {
        val goal = createGoal()
        // RP-208: the stored status is corrupt — every typed read (statusOf,
        // toDomain) defaults it to ACTIVE, so the goal the UI shows as open
        // must pause from the repository too, not refuse.
        db.goalDao().upsert(
            db.goalDao().getById(goal.id)!!.copy(status = "not-a-status"),
        )

        assertTrue(repository.pause(goal.id, now = 1_000L))

        val after = repository.get(goal.id)!!
        assertEquals(GoalStatus.PAUSED, after.status)
        assertEquals(1_000L, after.pausedAt)
    }

    @Test
    fun markDone_statusRowNotRecognised_readsAsActiveAndCloses() = runTest {
        val goal = createGoal()
        db.goalDao().upsert(
            db.goalDao().getById(goal.id)!!.copy(status = "not-a-status"),
        )

        repository.markDone(goal.id, now = 1_000L)

        assertEquals(GoalStatus.DONE, repository.get(goal.id)!!.status)
    }

    @Test
    fun resume_reactivates_andCreditsPausedSpan() = runTest {
        val goal = createGoal()
        createReminder(goal.id)
        val pausedOn = monday
        // Pause Monday; resume next Monday → 7 calendar days of pause to credit.
        val pausedAtMs = pausedOn.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        db.goalDao().upsert(
            db.goalDao().getById(goal.id)!!.copy(
                status = GoalStatus.PAUSED.name,
                pausedAt = pausedAtMs,
            ),
        )

        val resumed = repository.resume(goal.id, today = monday.plusDays(7))!!

        assertEquals(GoalStatus.ACTIVE, resumed.status)
        assertNull(resumed.pausedAt)
        assertEquals(7, resumed.pausedDays)
        assertTrue(db.reminderDao().getById("r-${goal.id}")!!.enabled)
        assertEquals(listOf("r-${goal.id}"), scheduler.scheduled.map { it.first })
    }

    @Test
    fun resume_withoutPause_returnsNull() = runTest {
        val goal = createGoal()
        assertNull(repository.resume(goal.id, today = monday))
    }

    @Test
    fun extend_growsTargetDays_andShiftsDatedTarget() = runTest {
        val goal = createGoal(targetDays = 10)
        repository.edit(goal.id, targetDate = monday.plusDays(9).toString())

        val extended = repository.extend(goal.id, extraDays = 5)!!

        assertEquals(15, extended.targetDays)
        assertEquals(monday.plusDays(14).toString(), extended.targetDate)
    }

    @Test
    fun extend_rejectsNonPositiveExtra() = runTest {
        val goal = createGoal()
        try {
            repository.extend(goal.id, extraDays = 0)
            org.junit.Assert.fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // named contract (rule 13): extension must be a positive number of days
        }
    }

    @Test
    fun markDone_closesGoal_andDisablesReminders() = runTest {
        val goal = createGoal()
        createReminder(goal.id)

        repository.markDone(goal.id, now = 5_000L)

        val done = repository.get(goal.id)!!
        assertEquals(GoalStatus.DONE, done.status)
        assertNull(done.pausedAt)
        assertFalse(db.reminderDao().getById("r-${goal.id}")!!.enabled)
        assertEquals(listOf("r-${goal.id}"), scheduler.cancelled)
    }

    @Test
    fun edit_updatesTargets_andReschedulesRemindersOnMaskChange() = runTest {
        val goal = createGoal(targetDays = 10, mask = 0b0111_1111)
        createReminder(goal.id, daysMask = 0b0111_1111)

        val edited = repository.edit(
            id = goal.id,
            targetDays = 20,
            readingDaysMask = com.example.readflow.model.GoalEngine.MASK_WEEKDAYS_MON_FRI,
            minutesPerDay = 45,
        )!!

        assertEquals(20, edited.targetDays)
        assertEquals(45, edited.minutesPerDay)
        assertEquals(com.example.readflow.model.GoalEngine.MASK_WEEKDAYS_MON_FRI, edited.readingDaysMask)
        // F12.3 coupling: reminder mask follows the goal mask, scheduler re-armed.
        assertEquals(
            com.example.readflow.model.GoalEngine.MASK_WEEKDAYS_MON_FRI,
            db.reminderDao().getById("r-${goal.id}")!!.daysMask,
        )
        assertEquals(listOf("r-${goal.id}"), scheduler.scheduled.map { it.first })
    }

    @Test
    fun edit_keepsDateTarget_whenOnlyMaskChanges() = runTest {
        val goal = createGoal()
        val date = monday.plusDays(20).toString()
        repository.edit(goal.id, targetDate = date)

        val edited = repository.edit(goal.id, readingDaysMask = 0b0000_0001)!!

        assertEquals(date, edited.targetDate)
    }

    /**
     * RP-062 (F12.1): `null` means "keep" for every optional edit parameter, * so a plain null can never drop a stored minutes target — which is exactly
     * what the edit dialog produced when the user emptied the field. The
     * explicit clear flag is the documented exception and really stores
     * "no target".
     */
    @Test
    fun edit_clearsMinutesTarget_whenExplicitlyAsked() = runTest {
        val goal = createGoal()
        assertEquals(30, repository.get(goal.id)!!.minutesPerDay)

        val cleared = repository.edit(goal.id, clearMinutesPerDay = true)!!

        assertNull(cleared.minutesPerDay)
        assertNull(repository.get(goal.id)!!.minutesPerDay)
    }

    /** RP-062: the clear flag is opt-in — every other edit still keeps the target (RP-189). */
    @Test
    fun edit_keepsMinutesTarget_withoutTheClearFlag() = runTest {
        val goal = createGoal()

        val edited = repository.edit(goal.id, targetDays = 20)!!

        assertEquals(30, edited.minutesPerDay)
    }

    @Test
    fun edit_replacesDateTarget_withDaysTarget_whenDateExplicitlySupplied() = runTest {
        val goal = createGoal()
        repository.edit(goal.id, targetDate = monday.plusDays(20).toString())
        assertEquals(monday.plusDays(20).toString(), repository.get(goal.id)!!.targetDate)

        // RP-189: when the caller explicitly supplies a targetDate, it takes
        // precedence and replaces whatever was stored (days target is derived).
        val edited = repository.edit(goal.id, targetDate = monday.plusDays(30).toString())!!

        assertEquals(monday.plusDays(30).toString(), edited.targetDate)
        assertEquals(null, edited.targetDays)
    }



    @Test
    fun edit_preservesDateTarget_whenMaskAndDaysBothEdited() = runTest {
        val goal = createGoal(targetDays = 10)
        repository.edit(goal.id, targetDate = monday.plusDays(20).toString())
        repository.edit(goal.id, targetDays = 14, readingDaysMask = 0b0001_1111)

        val edited = repository.get(goal.id)!!
        assertEquals(14, edited.targetDays)
        assertEquals(0b0001_1111, edited.readingDaysMask)
        assertEquals(monday.plusDays(20).toString(), edited.targetDate)
    }

    /** RP-020: delegates everything but the failing write. */
    private class ThrowingReminderDao(
        private val real: com.example.readflow.data.local.ReminderDao,
    ) : com.example.readflow.data.local.ReminderDao by real {
        override suspend fun upsert(reminder: com.example.readflow.data.local.ReminderEntity): Unit =
            throw IllegalStateException("reminder write failed")
    }

    @Test
    fun markDone_reminderWriteFailure_rollsBackGoalStatus() = runTest {
        val goal = createGoal()
        createReminder(goal.id)
        val throwingRepo = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = ThrowingReminderDao(db.reminderDao()),
            scheduler = scheduler,
            database = db,
            positionDao = db.readingPositionDao(),
        )

        val failure = runCatching { throwingRepo.markDone(goal.id, now = 2_000L) }.exceptionOrNull()

        assertNotNull("the reminder failure must propagate to the caller", failure)
        assertEquals(
            "goal write must roll back with the reminder write (RP-020)",
            GoalStatus.ACTIVE,
            repository.get(goal.id)!!.status,
        )
        assertTrue(
            "reminder stays enabled — its write failed and nothing may half-apply",
            db.reminderDao().getById("r-${goal.id}")!!.enabled,
        )
        assertTrue(
            "no scheduler side effect may fire for a rolled-back close",
            scheduler.cancelled.isEmpty(),
        )
    }

    @Test
    fun pause_reminderWriteFailure_rollsBackGoalStatus() = runTest {
        val goal = createGoal()
        createReminder(goal.id)
        val throwingRepo = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = ThrowingReminderDao(db.reminderDao()),
            scheduler = scheduler,
            database = db,
            positionDao = db.readingPositionDao(),
        )

        val failure = runCatching { throwingRepo.pause(goal.id, now = 2_000L) }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(
            "paused status must roll back with the failed reminder write (RP-020)",
            GoalStatus.ACTIVE,
            repository.get(goal.id)!!.status,
        )
        assertNull(repository.get(goal.id)!!.pausedAt)
        assertTrue(db.reminderDao().getById("r-${goal.id}")!!.enabled)
        assertTrue(scheduler.cancelled.isEmpty())
    }
}

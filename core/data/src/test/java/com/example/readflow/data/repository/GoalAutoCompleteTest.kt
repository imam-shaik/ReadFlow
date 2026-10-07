package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.BookStatus
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalStatus
import com.example.readflow.model.IndexState
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-197 (F12.2): "finishing the book completes the goal with a summary
 * sheet." Drives both writers that can finish a book — the `savePosition`
 * choke point the reader and speed reader persist through, and the library's
 * manual "mark as finished" — and checks the snapshot the sheet renders is the
 * one taken at that transition.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalAutoCompleteTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var goalRepository: GoalRepository
    private lateinit var bookRepository: BookRepository
    private lateinit var scheduler: FakeScheduler

    private val zone: ZoneId = ZoneId.systemDefault()
    private val startDay: LocalDate = LocalDate.of(2026, 9, 21)

    /** The goal closed three days after it started — start day counts (B.4). */
    private val doneAt: Long = startDay.plusDays(3)
        .atStartOfDay(zone).toInstant().toEpochMilli()

    private class FakeScheduler : GoalReminderScheduler {
        val scheduled = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
            scheduled += reminderId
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
        goalRepository = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = db.reminderDao(),
            scheduler = scheduler,
            database = db,
            positionDao = db.readingPositionDao(),
        )
        bookRepository = BookRepository(
            bookDao = db.bookDao(),
            positionDao = db.readingPositionDao(),
            annotationDao = db.annotationDao(),
            sessionDao = db.sessionDao(),
            collectionDao = db.collectionDao(),
            database = db,
            fileStore = com.example.readflow.data.files.FileStore(context),
            goalRepository = goalRepository,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun book(id: String, totalPages: Int = 10) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = "Book $id",
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = totalPages,
        totalWords = 100,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private suspend fun createGoal(bookId: String = "b1"): com.example.readflow.model.Goal =
        goalRepository.create(
            bookId = bookId,
            startDate = startDay.toString(),
            targetDays = 10,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            startPage = 0,
            minutesPerDay = 30,
        )

    private suspend fun createReminder(goalId: String): String {
        val entity = com.example.readflow.data.local.ReminderEntity(
            id = "r-$goalId",
            goalId = goalId,
            bookId = "b1",
            timeMinutesOfDay = 20 * 60,
            daysMask = GoalEngine.MASK_EVERY_DAY,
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

    /** Persist a position at [currentPage] of a 10-page book. */
    private suspend fun saveAt(currentPage: Int, now: Long = 1L) {
        bookRepository.savePosition(
            bookId = "b1",
            location = LocationJson("""{"page":$currentPage}"""),
            currentPage = currentPage,
            fraction = currentPage / 10f,
            furthestPage = currentPage,
            now = now,
        )
    }

    @Test
    fun reachingTheLastPage_completesTheGoal_atTheClosingPosition() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        val reminderId = createReminder(goal.id)

        saveAt(currentPage = 10, now = doneAt)

        assertEquals(BookStatus.COMPLETED, bookRepository.get("b1")?.status)
        val done = goalRepository.get(goal.id)!!
        assertEquals(GoalStatus.DONE, done.status)
        val summary = done.completedSummary
        assertNotNull("the sheet's snapshot is written with the close", summary)
        // 4 inclusive days from the start day, 10 pages over 0, no pause.
        assertEquals(4, summary!!.daysTaken)
        assertEquals(10, summary.pagesRead)
        assertEquals(0, summary.pausedDays)
        assertFalse("a finished goal's reminders are silenced", db.reminderDao().getById(reminderId)!!.enabled)
        assertTrue("and its scheduled work is cancelled", scheduler.cancelled.contains(reminderId))
    }

    @Test
    fun anIntermediatePosition_leavesTheGoalOpen() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()

        saveAt(currentPage = 3, now = doneAt)

        assertNotEquals(
            "an unfinished position never completes the book",
            BookStatus.COMPLETED,
            bookRepository.get("b1")?.status,
        )
        val active = goalRepository.get(goal.id)!!
        assertEquals(GoalStatus.ACTIVE, active.status)
        assertNull("no sheet before the goal closes", active.completedSummary)
    }

    @Test
    fun markingTheBookFinishedManually_completesTheGoal() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()

        bookRepository.setStatus("b1", BookStatus.COMPLETED)

        val done = goalRepository.get(goal.id)!!
        assertEquals(GoalStatus.DONE, done.status)
        // The manual writer carries no clock, so the snapshot uses its own.
        assertNotNull(done.completedSummary)
    }

    @Test
    fun markingTheBookUnread_afterAFinish_neverReopensTheGoal() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        bookRepository.setStatus("b1", BookStatus.COMPLETED)

        bookRepository.setStatus("b1", BookStatus.NOT_STARTED)

        assertEquals("closed goals stay closed (F12.2)", GoalStatus.DONE, goalRepository.get(goal.id)!!.status)
        assertEquals(BookStatus.NOT_STARTED, bookRepository.get("b1")?.status)
    }

    @Test
    fun aPausedGoal_completesWhenTheBookFinishes() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        goalRepository.pause(goal.id, now = 1_000L)

        saveAt(currentPage = 10, now = doneAt)

        val done = goalRepository.get(goal.id)!!
        assertEquals(GoalStatus.DONE, done.status)
        assertNull("closing clears the pause marker", done.pausedAt)
    }

    @Test
    fun aCancelledGoal_isNeverResurrectedByAFinish() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        goalRepository.cancel(goal.id)

        saveAt(currentPage = 10, now = doneAt)

        assertEquals(GoalStatus.CANCELLED, goalRepository.get(goal.id)!!.status)
    }

    @Test
    fun theSnapshotIsTakenOnce_aDismissedSheetIsNotReplayedByALaterFinish() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        saveAt(currentPage = 10, now = doneAt)
        assertNotNull(goalRepository.get(goal.id)!!.completedSummary)

        // The reader dismisses the sheet, then keeps reading the finished book.
        goalRepository.clearCompletedSummary(goal.id)
        assertNull(goalRepository.get(goal.id)!!.completedSummary)
        saveAt(currentPage = 10, now = doneAt + 1_000L)

        val after = goalRepository.get(goal.id)!!
        assertEquals(GoalStatus.DONE, after.status)
        assertNull("B.4: the sheet is shown once", after.completedSummary)
    }

    @Test
    fun anAlreadyCompletedGoal_keepsItsFirstSnapshot() = runTest {
        bookRepository.insert(book("b1"))
        val goal = createGoal()
        saveAt(currentPage = 10, now = doneAt)
        val first = goalRepository.get(goal.id)!!.completedSummary

        goalRepository.markDone(goal.id, now = doneAt + 86_400_000L)

        assertEquals(first, goalRepository.get(goal.id)!!.completedSummary)
    }
}

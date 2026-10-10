package com.example.readflow.feature.goals

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.data.repository.ReminderRepository
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.IndexState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-196 / RP-207: the wizard's ViewModel half — the start date the reader
 * picked is the goal's start, and an illegal draft (no reading days, finish
 * before start) is dropped before any write.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalsViewModelTest {

    private class FakeScheduler : GoalReminderScheduler {
        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) = Unit
        override fun cancel(reminderId: String) = Unit
    }

    private lateinit var db: ReadFlowDatabase
    private lateinit var goalRepository: GoalRepository
    private lateinit var viewModel: GoalsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        goalRepository = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = db.reminderDao(),
            scheduler = FakeScheduler(),
            database = db,
            positionDao = db.readingPositionDao(),
        )
        val bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
            goalRepository = goalRepository,
        )
        viewModel = GoalsViewModel(
            goalRepository = goalRepository,
            bookRepository = bookRepository,
            dailyStatDao = db.dailyStatDao(),
            reminderRepository = ReminderRepository(db.reminderDao()),
            reminderScheduler = ReminderScheduler(context),
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    /** Long enough for a wrongly-committed goal's Room write to be observed. */
    private val writeWindowMs = 500L

    /**
     * The first goal that reaches storage, or null when the write never
     * happened. Waiting for the flow (instead of reading once) keeps a removed
     * guard a failure rather than a race the assertion happens to win.
     */
    private suspend fun awaitGoal(): Goal? = withTimeoutOrNull(writeWindowMs) {
        goalRepository.observeAll().first { it.isNotEmpty() }.first()
    }

    private suspend fun seedBook() {
        db.bookDao().insert(
            BookEntity(
                id = "b1",
                title = "Wizard Book",
                author = null,
                format = "PDF",
                sha256 = "hash-b1",
                sizeBytes = 1L,
                storedPath = "/b1.pdf",
                readablePath = null,
                coverPath = null,
                totalPages = 352,
                totalWords = 88_000,
                status = "READING",
                favorite = false,
                importedAt = 1L,
                lastOpenedAt = null,
                languageTag = null,
                indexState = IndexState.READY.name,
                indexProgress = null,
                indexProgressTotal = null,
            ),
        )
    }

    @Test
    fun createGoal_rejectsAFinishInThePast() = runBlocking {
        seedBook()
        val past = GoalEngine.dayKey(GoalEngine.today().minusDays(2))

        viewModel.createGoal(
            bookId = "b1",
            targetDays = 10,
            minutesPerDay = 30,
            targetDateIso = past,
        )

        assertNull("a finish date before today is never written", awaitGoal())
    }

    @Test
    fun createGoal_rejectsAnEmptyReadingDayMask() = runBlocking {
        seedBook()

        viewModel.createGoal(
            bookId = "b1",
            targetDays = 10,
            minutesPerDay = 30,
            readingDaysMask = 0,
        )

        assertNull("a goal nobody could ever read towards is never written", awaitGoal())
    }

    @Test
    fun createGoal_honorsTheChosenStartDate() = runBlocking {
        seedBook()
        val start = GoalEngine.today().minusDays(3)

        viewModel.createGoal(
            bookId = "b1",
            targetDays = 10,
            minutesPerDay = 30,
            startDateIso = GoalEngine.dayKey(start),
        )

        val goal = awaitGoal()
        assertNotNull("the legal draft must be committed", goal)
        assertEquals(GoalEngine.dayKey(start), goal!!.startDate)
        assertEquals(10, goal.targetDays)
    }

    /** RP-198 / F12.3: the wizard's "first reminder ever" fact comes from the VM. */
    @Test
    fun uiState_remindersExist_reportsTheFirstReminderFact() = runBlocking {
        val noneYet = withTimeoutOrNull(writeWindowMs) { viewModel.uiState.first { !it.remindersExist } }
        assertNotNull("an empty reminder table reads as no reminders yet", noneYet)

        val goal = goalRepository.create(
            bookId = "b1",
            startDate = GoalEngine.dayKey(GoalEngine.today()),
            targetDays = 10,
            readingDaysMask = 0b0111_1111,
            startPage = 0,
            minutesPerDay = 30,
        )
        ReminderRepository(db.reminderDao()).create(
            goalId = goal.id,
            bookId = "b1",
            timeMinutesOfDay = 1200,
            daysMask = 0b0111_1111,
        )

        val withOne = withTimeoutOrNull(writeWindowMs) { viewModel.uiState.first { it.remindersExist } }
        assertNotNull("one reminder row must flip the first-reminder fact", withOne)
    }
}

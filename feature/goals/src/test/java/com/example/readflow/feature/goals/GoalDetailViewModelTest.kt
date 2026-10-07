package com.example.readflow.feature.goals

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.model.BookStatus
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalStatus
import com.example.readflow.model.IndexState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F12.2: GoalDetailViewModel against the real repository stack over in-memory
 * Room — calculation exposure, pause/resume, and the completion summary capture.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalDetailViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var goalRepository: GoalRepository
    private lateinit var bookRepository: BookRepository
    private lateinit var viewModel: GoalDetailViewModel
    private var goalId: String = ""

    private class FakeScheduler : GoalReminderScheduler {
        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) = Unit
        override fun cancel(reminderId: String) = Unit
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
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
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private suspend fun seedGoal() {
        val today = GoalEngine.today()
        val startDay = today.minusDays(3)
        db.bookDao().insert(
            com.example.readflow.data.local.BookEntity(
                id = "b1",
                title = "Detail Book",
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
        db.readingPositionDao().upsert(
            com.example.readflow.data.local.ReadingPositionEntity(
                bookId = "b1",
                locationJson = "{}",
                currentPage = 61,
                fraction = 0.17f,
                furthestPage = 61,
                updatedAt = 1L,
            ),
        )
        val goal = goalRepository.create(
            bookId = "b1",
            startDate = startDay.toString(),
            targetDays = 10,
            readingDaysMask = GoalEngine.MASK_EVERY_DAY,
            startPage = 0,
            minutesPerDay = 30,
        )
        goalId = goal.id
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            com.example.readflow.data.files.FileStore(ApplicationProvider.getApplicationContext<Context>()),
            // RP-197: the finish hook has to reach the goal stack for the book
            // to be able to complete the goal.
            goalRepository = goalRepository,
        )
        viewModel = detailViewModel(goalId)
    }

    /** RP-204: the route's state machine is exercised for any id, hit or miss. */
    private fun detailViewModel(id: String): GoalDetailViewModel = GoalDetailViewModel(
        savedStateHandle = androidx.lifecycle.SavedStateHandle(
            mapOf(GoalDetailViewModel.ARG_GOAL_ID to id),
        ),
        goalRepository = goalRepository,
        bookRepository = bookRepository,
        dailyStatDao = db.dailyStatDao(),
    )

    @Test
    fun calculation_isExposedForGoalAndBook() = runTest {
        seedGoal()

        val state = viewModel.uiState.first { it.calculation != null }

        assertEquals("Detail Book", state.bookTitle)
        assertEquals(352, state.totalPages)
        assertEquals(61, state.currentPage)
        val calc = state.calculation!!
        assertEquals(3, calc.daysSinceStart)
        assertEquals(61, calc.pagesSinceStart)
        // 10-day window, 3 days elapsed → 7 reading days left.
        assertEquals(7, calc.readingDaysLeft)
        // RP-195: the card also needs the calendar half of that window and the
        // date it now ends on — start is today−3, so the inclusive 10-day
        // window closes 6 days out from today.
        assertEquals(7, calc.calendarDaysLeft)
        assertEquals(GoalEngine.dayKey(GoalEngine.today().plusDays(6)), calc.targetDate)
        // 291 pages over 7 reading days → ceil = 42/day.
        assertEquals(42, calc.dailyTargetPages)
        // Reader at 61 of the planned 4×42 → behind pace (threshold 0).
        assertEquals("BEHIND", calc.progressState.name)
    }

    /** VM actions are async launches; await the observable Room state instead of racing. */
    private suspend fun awaitStatus(expected: GoalStatus): com.example.readflow.model.Goal =
        goalRepository.observeAll()
            .first { goals -> goals.any { it.id == goalId && it.status == expected } }
            .first { it.id == goalId }

    @Test
    fun markDone_capturesSummary_andClosesGoal() = runTest {
        seedGoal()

        viewModel.markDone()

        val done = awaitStatus(GoalStatus.DONE)
        val summary = viewModel.uiState.first { it.completedSummary != null }.completedSummary!!
        // Start day inclusive: today − 3 + 1.
        assertEquals(4, summary.daysTaken)
        assertEquals(61, summary.pagesRead)
        assertEquals(0, summary.pausedDays)
        assertEquals(GoalStatus.DONE, done.status)
    }

    @Test
    fun bookFinish_closesTheGoalAndOffersTheSheet() = runTest {
        seedGoal()

        // RP-197 (F12.2): finishing the book closes its goal — the same hook
        // the savePosition choke point takes when the reader reaches the end.
        bookRepository.setStatus("b1", BookStatus.COMPLETED)

        val state = viewModel.uiState.first { it.completedSummary != null }
        assertEquals(GoalStatus.DONE, state.goal!!.status)
        assertEquals(4, state.completedSummary!!.daysTaken)
        assertEquals(61, state.completedSummary!!.pagesRead)
    }

    @Test
    fun dismissedSheet_isClearedOnTheGoalAndNotOfferedAgain() = runTest {
        seedGoal()

        viewModel.markDone()
        awaitStatus(GoalStatus.DONE)
        assertNotNull(viewModel.uiState.first { it.completedSummary != null }.completedSummary)

        viewModel.dismissSummary()

        val cleared = viewModel.uiState.first { it.goal != null && it.completedSummary == null }
        assertEquals(GoalStatus.DONE, cleared.goal!!.status)
        assertNull("B.4: dismissal clears the stored snapshot", goalRepository.get(goalId)!!.completedSummary)
    }

    @Test
    fun pause_resume_roundTrip_throughViewModel() = runTest {
        seedGoal()

        viewModel.pause()
        awaitStatus(GoalStatus.PAUSED)

        viewModel.resume()
        val resumed = awaitStatus(GoalStatus.ACTIVE)
        assertTrue(resumed.pausedAt == null)
    }

    @Test
    fun extendBy_growsTarget() = runTest {
        seedGoal()

        viewModel.extendBy(7)

        val extended = viewModel.uiState.first { it.goal?.targetDays == 17 }
        assertEquals(17, extended.goal!!.targetDays)
    }

    /**
     * RP-189 regression: editing days through the ViewModel used to clear the
     * stored finish-by date (the repository treated any days write as superseding
     * the date). The date must survive, and the dialog must show the edited days.
     */
    @Test
    fun edit_daysEdited_preservesTargetDate() = runTest {
        seedGoal()
        val finishBy = GoalEngine.dayKey(GoalEngine.today().plusDays(7))
        goalRepository.edit(goalId, targetDate = finishBy)

        viewModel.edit(targetDays = 15, readingDaysMask = null, minutesPerDay = null)

        val edited = goalRepository.observeAll()
            .first { goals -> goals.any { it.id == goalId && it.targetDays == 15 } }
            .first { it.id == goalId }
        assertEquals(finishBy, edited.targetDate)
        val state = viewModel.uiState.first { it.targetDays == 15 }
        assertEquals(finishBy, state.goal!!.targetDate)
    }

    /**
     * RP-062: the dialog can clear the optional minutes target, so the
     * ViewModel must be able to say "drop it". `null` alone means *unchanged*
     * (RP-189) and used to leave the stored 30 minutes in place after the
     * user emptied the field.
     */
    @Test
    fun edit_clearMinutes_dropsTheStoredTarget() = runTest {
        seedGoal()

        viewModel.edit(
            targetDays = null,
            readingDaysMask = null,
            minutesPerDay = null,
            clearMinutesPerDay = true,
        )

        val cleared = goalRepository.observeAll()
            .first { goals -> goals.any { it.id == goalId && it.minutesPerDay == null } }
            .first { it.id == goalId }
        assertNull(cleared.minutesPerDay)
    }

    /**
     * RP-204 (imp eng §80): the route's lifecycle is one sealed verdict —
     * spinner, not-found or ready — instead of a `missing` flag plus a nullable
     * goal the screen had to reconcile into a state itself.
     */
    @Test
    fun status_coversSpinnerNotFoundAndReady() = runTest {
        seedGoal()

        // Nothing has collected yet, so the state is still stateIn's initial
        // value: the spinner.
        assertEquals(GoalDetailStatus.Loading, viewModel.uiState.value.status)

        // The first emission is stateIn's initial spinner; the second is the
        // first verdict the route actually computes. Taking the next emission
        // (rather than filtering for one) keeps a wrong verdict a fast failure
        // instead of a test that waits forever for a state that never comes.
        val ready = viewModel.uiState.take(2).toList()
        assertEquals(GoalDetailStatus.Loading, ready.first().status)
        assertEquals(GoalDetailStatus.Ready, ready.last().status)
        assertEquals(goalId, ready.last().goal?.id)

        val missing = detailViewModel("no-such-goal").uiState.take(2).toList()
        assertEquals(GoalDetailStatus.NotFound, missing.last().status)
    }
}

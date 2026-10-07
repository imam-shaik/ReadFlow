package com.example.readflow.feature.goals

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.DailyStatEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.IndexState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-204: the dashboard panel has its own ViewModel, so its state is produced
 * and asserted without a goals list anywhere in scope — the old arrangement
 * made `StatsScreen` collect [GoalsViewModel] and read a `stats` field the goals
 * screen never used.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatsViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var viewModel: StatsViewModel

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
        val goalRepository = GoalRepository(
            goalDao = db.goalDao(),
            reminderDao = db.reminderDao(),
            scheduler = FakeScheduler(),
            database = db,
            positionDao = db.readingPositionDao(),
        )
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            com.example.readflow.data.files.FileStore(context),
            goalRepository = goalRepository,
        )
        viewModel = StatsViewModel(
            dailyStatDao = db.dailyStatDao(),
            sessionDao = db.sessionDao(),
            goalRepository = goalRepository,
            bookRepository = bookRepository,
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private suspend fun seedBook(id: String, title: String) {
        db.bookDao().insert(
            BookEntity(
                id = id,
                title = title,
                author = null,
                format = "PDF",
                sha256 = "hash-$id",
                sizeBytes = 1L,
                storedPath = "/$id.pdf",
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

    private suspend fun seedSession(
        id: String,
        bookId: String,
        localDate: String,
        activeMs: Long = 10 * 60_000L,
        pages: Int = 12,
        words: Int = 500,
        avgWpm: Int? = 250,
    ) {
        db.sessionDao().insert(
            SessionEntity(
                id = id,
                bookId = bookId,
                startedAt = 1L,
                activeMs = activeMs,
                pagesAdvanced = pages,
                uniquePagesRead = pages,
                wordsRead = words,
                mode = "NORMAL",
                localDate = localDate,
                zoneId = "UTC",
                avgWpm = avgWpm,
            ),
        )
    }

    private suspend fun seedStat(localDate: String, activeMs: Long, pages: Int) {
        db.dailyStatDao().upsert(
            DailyStatEntity(
                localDate = localDate,
                activeMs = activeMs,
                pages = pages,
                words = 500,
                sessions = 1,
                goalMet = true,
            ),
        )
    }

    /** RP-204: the VM's own initial value — an empty dashboard, not a goal list. */
    @Test
    fun uiState_startsAsAnEmptyDashboard() {
        assertEquals(StatsUiState(), viewModel.uiState.value)
    }

    /**
     * One history feed drives streak, windows, heat-map and per-book rows —
     * the same numbers the panel used to pull out of [GoalsViewModel].
     */
    @Test
    fun dashboard_derivesStreakWindowsHeatAndPerBookFromOneHistory() = runTest {
        val today = GoalEngine.dayKey(GoalEngine.today())
        seedBook("b1", "Stats Book")
        seedSession("s1", "b1", today)
        seedStat(today, activeMs = 10 * 60_000L, pages = 12)

        val state = viewModel.uiState.first { it.perBook.isNotEmpty() }

        assertEquals(1, state.streakDays)
        assertTrue(state.streakLongest >= 1)
        assertEquals(10, state.windows.today.minutes)
        assertEquals(listOf(today), state.recent.map { it.localDate })

        val row = state.perBook.single()
        assertEquals("b1", row.bookId)
        assertEquals("Stats Book", row.title)
        assertEquals(10, row.minutes)
        assertEquals(12, row.pages)
        assertEquals(250, row.avgWpm)

        val cell = state.heatCells.first { it.localDate == today }
        assertTrue(cell.intensity > 0f)
    }

    /** A session row for a book that left the library has nothing to render against. */
    @Test
    fun perBook_dropsBooksThatLeftTheLibrary() = runTest {
        val today = GoalEngine.dayKey(GoalEngine.today())
        seedSession("s1", "ghost", today)
        seedStat(today, activeMs = 10 * 60_000L, pages = 12)

        val state = viewModel.uiState.first { it.windows.today.minutes == 10 }

        assertTrue(state.perBook.isEmpty())
    }
}

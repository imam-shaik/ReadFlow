package com.example.readflow.feature.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.SessionDao
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.model.Book
import com.example.readflow.model.DailyStat
import com.example.readflow.model.DashboardWindows
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.HeatCell
import com.example.readflow.model.ResultState
import com.example.readflow.model.StatsEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class GoalListItem(
    val goal: Goal,
    val bookTitle: String,
    val pace: GoalEngine.Pace,
)

/** RP-193 (F10): one book's row on the dashboard. */
data class BookStatsUi(
    val bookId: String,
    val title: String,
    val progressFraction: Float,
    val currentPage: Int,
    val totalPages: Int,
    val minutes: Int,
    val pages: Int,
    val words: Int,
    val avgWpm: Int?,
    val sessions: Int,
)

data class StatsUiState(
    val streakDays: Int = 0,
    val streakLongest: Int = 0,
    val windows: DashboardWindows = DashboardWindows.ZERO,
    val heatCells: List<HeatCell> = emptyList(),
    val recent: List<DailyStat> = emptyList(),
    val perBook: List<BookStatsUi> = emptyList(),
)

data class GoalsUiState(
    val goals: ResultState<List<GoalListItem>> = ResultState.Loading,
    val books: List<Book> = emptyList(),
    val stats: StatsUiState = StatsUiState(),
)

@HiltViewModel
class GoalsViewModel @Inject constructor(
    private val goalRepository: GoalRepository,
    private val bookRepository: BookRepository,
    private val dailyStatDao: DailyStatDao,
    private val sessionDao: SessionDao,
    private val reminderRepository: com.example.readflow.data.repository.ReminderRepository,
    private val reminderScheduler: com.example.readflow.data.repository.ReminderScheduler,
) : ViewModel() {

    private val historyFlow = dailyStatDao.observeRecent(GOAL_HISTORY_DAYS)

    private val goalsWithBooks: StateFlow<ResultState<List<GoalListItem>>> = run {
        val source: kotlinx.coroutines.flow.Flow<ResultState<List<GoalListItem>>> =
            combine(
                goalRepository.observeAll(),
                bookRepository.observeLibrary(),
                historyFlow,
            ) { goals, books, history ->
                val titleById = books.associate { it.id to it.title }
                val today = GoalEngine.today()
                val items = goals.map { goal ->
                    // RP-031: the qualifying bar is per goal — min(minutesPerDay, 5).
                    val qualifyingDays = history
                        .filter { GoalEngine.qualifies(it.activeMs, it.pages, goal.minutesPerDay) }
                        .map { GoalEngine.parseDay(it.localDate) }
                        .toSet()
                    // RP-189: a date-authoritative goal stores no targetDays —
                    // derive it from the date so pace never sees 0 days.
                    val goalDays = goal.targetDays ?: goal.targetDate?.let { iso ->
                        GoalEngine.targetDaysBetween(
                            GoalEngine.parseDay(goal.startDate),
                            GoalEngine.parseDay(iso),
                        )
                    } ?: 0
                    GoalListItem(
                        goal = goal,
                        bookTitle = titleById[goal.bookId] ?: "",
                        pace = GoalEngine.pace(
                            createdAt = GoalEngine.parseDay(goal.startDate),
                            today = today,
                            daysRead = qualifyingDays,
                            goalDays = goalDays,
                            pausedDays = goal.pausedDays,
                            pausedOn = goal.pausedAt?.let { pausedAt ->
                                java.time.Instant.ofEpochMilli(pausedAt)
                                    .atZone(java.time.ZoneId.systemDefault())
                                    .toLocalDate()
                            },
                        ),
                    )
                }
                if (items.isEmpty()) ResultState.Empty(EmptyReason.NO_GOALS)
                else ResultState.Success(items)
            }
        source.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            ResultState.Loading,
        )
    }

    private val booksFlow = bookRepository.observeLibrary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * RP-193 (F10): one flow for the whole dashboard. History comes from
     * [ALL_HISTORY_FROM] (not a 7-day window) so streaks — current **and**
     * longest — are computed over the full record; windows/heat/bars are
     * derived from the same rows (daily_stats holds ≤ 1 row per calendar day,
     * so the full read stays small).
     */
    private val statsFlow = combine(
        dailyStatDao.observeFrom(ALL_HISTORY_FROM),
        sessionDao.observeBookTotals(),
        goalRepository.observeAll(),
        bookRepository.observeLibrary(),
    ) { history, bookTotals, goals, books ->
        val today = GoalEngine.today()
        val stats = history.map {
            DailyStat(
                localDate = it.localDate,
                activeMs = it.activeMs,
                pages = it.pages,
                words = it.words,
                sessions = it.sessions,
                goalMet = it.goalMet,
            )
        }
        val daysRead = stats
            .filter { GoalEngine.qualifies(it.activeMs, it.pages) }
            .map { GoalEngine.parseDay(it.localDate) }
            .toSet()
        // RP-032: a day counts only if some live goal selects it — unselected
        // days neither extend nor break the streak (F10). No live goal →
        // every day is a reading day.
        val mask = GoalEngine.streakMaskOf(goals)
        val bookById = books.associateBy { it.id }
        StatsUiState(
            streakDays = GoalEngine.currentStreak(today, daysRead, mask),
            streakLongest = GoalEngine.longestStreak(daysRead, mask),
            windows = StatsEngine.windows(stats, today),
            heatCells = StatsEngine.heatCells(stats, today, HEAT_WEEKS),
            recent = stats.sortedBy { it.localDate }.takeLast(STATS_WINDOW_DAYS),
            perBook = bookTotals.mapNotNull { totals ->
                // A book that left the library has no dashboard row.
                val book = bookById[totals.bookId] ?: return@mapNotNull null
                BookStatsUi(
                    bookId = book.id,
                    title = book.title,
                    progressFraction = book.progress.fraction,
                    currentPage = book.progress.currentPage,
                    totalPages = book.progress.totalPages,
                    minutes = StatsEngine.minutesOf(totals.activeMs),
                    pages = totals.pages,
                    words = totals.words,
                    avgWpm = totals.avgWpm,
                    sessions = totals.sessions,
                )
            }.sortedByDescending { it.minutes },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUiState())

    val uiState: StateFlow<GoalsUiState> =
        combine(goalsWithBooks, booksFlow, statsFlow) { goals, books, stats ->
            GoalsUiState(goals = goals, books = books, stats = stats)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GoalsUiState())

    /**
     * F12.1: create a goal with a user-chosen reading-day mask (chips in the wizard).
     * F12.2: finish-by-date mode — [targetDateIso] (yyyy-MM-dd) wins over
     * [targetDays], which is then derived so both stay consistent.
     * Reminders default to the same days as the goal (F12.3) unless overridden.
     */
    fun createGoal(
        bookId: String,
        targetDays: Int,
        minutesPerDay: Int?,
        reminderTimeMinutes: Int? = null,
        readingDaysMask: Int = GoalEngine.defaultDaysMask(),
        targetDateIso: String? = null,
    ) {
        viewModelScope.launch {
            val start = GoalEngine.today()
            val days = targetDateIso?.let { iso ->
                GoalEngine.targetDaysBetween(start, GoalEngine.parseDay(iso))
            } ?: targetDays
            val goal = goalRepository.create(
                bookId = bookId,
                startDate = GoalEngine.dayKey(start),
                targetDays = days,
                readingDaysMask = readingDaysMask,
                startPage = 0,
                minutesPerDay = minutesPerDay,
                targetDate = targetDateIso,
            )
            if (reminderTimeMinutes != null) {
                val reminder = reminderRepository.create(
                    goalId = goal.id,
                    bookId = bookId,
                    timeMinutesOfDay = reminderTimeMinutes,
                    daysMask = readingDaysMask,
                )
                reminderScheduler.schedule(reminder.timeMinutesOfDay, reminder.daysMask, reminder.id)
            }
        }
    }

    fun cancelGoal(goalId: String) {
        viewModelScope.launch { goalRepository.cancel(goalId) }
    }

    companion object {
        /** Bars card window ("Last 7 days"). */
        const val STATS_WINDOW_DAYS = 7
        const val GOAL_HISTORY_DAYS = 90
        /** RP-193: heat-map span (whole calendar weeks back from today). */
        const val HEAT_WEEKS = 12
        /** RP-193: sentinel yyyy-MM-dd older than any row → full history. */
        const val ALL_HISTORY_FROM = "0000-01-01"
    }
}

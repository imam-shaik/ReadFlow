package com.example.readflow.feature.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.SessionDao
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.model.DailyStat
import com.example.readflow.model.DashboardWindows
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.HeatCell
import com.example.readflow.model.StatsEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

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

/** RP-193 (F10): the whole dashboard panel in one immutable value. */
data class StatsUiState(
    val streakDays: Int = 0,
    val streakLongest: Int = 0,
    val windows: DashboardWindows = DashboardWindows.ZERO,
    val heatCells: List<HeatCell> = emptyList(),
    val recent: List<DailyStat> = emptyList(),
    val perBook: List<BookStatsUi> = emptyList(),
)

/**
 * RP-204: the dashboard's own ViewModel. It used to ride inside [GoalsViewModel]
 * (so `StatsScreen` collected a goals list it never rendered, and the two
 * screens shared one scope's worth of state), and [StatsUiState] travelled
 * inside [GoalsUiState] where the goals screen never read it. One VM per
 * screen, one state per VM.
 */
@HiltViewModel
class StatsViewModel @Inject constructor(
    private val dailyStatDao: DailyStatDao,
    private val sessionDao: SessionDao,
    private val goalRepository: GoalRepository,
    private val bookRepository: BookRepository,
) : ViewModel() {

    /**
     * RP-193 (F10): one flow for the whole dashboard. History comes from
     * [ALL_HISTORY_FROM] (not a 7-day window) so streaks — current **and**
     * longest — are computed over the full record; windows/heat/bars are
     * derived from the same rows (daily_stats holds ≤ 1 row per calendar day,
     * so the full read stays small).
     */
    val uiState: StateFlow<StatsUiState> = combine(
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

    companion object {
        /** Bars card window ("Last 7 days"). */
        const val STATS_WINDOW_DAYS = 7
        /** RP-193: heat-map span (whole calendar weeks back from today). */
        const val HEAT_WEEKS = 12
        /** RP-193: sentinel yyyy-MM-dd older than any row → full history. */
        const val ALL_HISTORY_FROM = "0000-01-01"
    }
}

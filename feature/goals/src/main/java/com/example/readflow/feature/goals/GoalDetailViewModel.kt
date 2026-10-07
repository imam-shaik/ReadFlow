package com.example.readflow.feature.goals

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.GoalRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalCalculation
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalEngine.CompletedGoalSummary
import com.example.readflow.model.ReadingPace
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * RP-204 (imp eng §80): load lifecycle of the goal detail route, one sealed
 * verdict the screen matches exhaustively. Before, the UI only had a `missing`
 * flag plus `goal == null` (spinner), which every screen had to reconcile into
 * a state of its own — the same shape RP-161 removed from `BookDetailUiState`.
 */
sealed interface GoalDetailStatus {
    /** No goal emission yet — spinner. */
    data object Loading : GoalDetailStatus

    /** The goals loaded and this id is not in them (stale link or delete). */
    data object NotFound : GoalDetailStatus

    /** The goal is on screen. */
    data object Ready : GoalDetailStatus
}

/**
 * F12.2: one detail value per goal — days since start, pages read since start,
 * reading days left, pages/day target, minutes/day estimate, ahead/behind —
 * plus the action surface (pause/resume/extend/edit/mark done).
 */
data class GoalDetailUiState(
    val goal: Goal? = null,
    /** RP-204: the route's verdict; [goal] and everything below are its payload. */
    val status: GoalDetailStatus = GoalDetailStatus.Loading,
    val bookTitle: String = "",
    val totalPages: Int = 0,
    val currentPage: Int = 0,
    val calculation: GoalCalculation? = null,
    /**
     * RP-189: effective days target the edit dialog opens with — stored
     * [Goal.targetDays] when present, otherwise derived from the date target,
     * so a date-authoritative goal never shows a fabricated "1".
     */
    val targetDays: Int = 0,
    val minutesPerPage: Double = 0.0,
    /**
     * RP-197 / B.4: the completion sheet's snapshot, read straight off the goal
     * row. The repository captures it in the transaction that closes the goal —
     * so a goal the *book* finished while the reader was open shows the same
     * sheet when the goal is next opened, and it survives process death.
     */
    val completedSummary: CompletedGoalSummary? = null,
)

@HiltViewModel
class GoalDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val goalRepository: GoalRepository,
    private val bookRepository: BookRepository,
    private val dailyStatDao: DailyStatDao,
) : ViewModel() {

    private val goalId: String = checkNotNull(savedStateHandle[ARG_GOAL_ID])

    val uiState: StateFlow<GoalDetailUiState> = combine(
        goalRepository.observeAll(),
        bookRepository.observeLibrary(),
        dailyStatDao.observeRecent(HISTORY_DAYS),
    ) { goals, books, history ->
        val goal = goals.firstOrNull { it.id == goalId }
        if (goal == null) {
            // RP-197 / B.4: a goal that is gone has no snapshot to replay —
            // there would be no row left to clear it against.
            return@combine GoalDetailUiState(status = GoalDetailStatus.NotFound)
        }
        val book = books.firstOrNull { it.id == goal.bookId }
        // RP-031: this goal's own minutes set the qualifying bar (min(goal, 5)).
        val daysRead = history
            .filter { GoalEngine.qualifies(it.activeMs, it.pages, goal.minutesPerDay) }
            .map { GoalEngine.parseDay(it.localDate) }
            .toSet()
        val totalPages = book?.totalPages ?: 0
        val currentPage = book?.progress?.currentPage ?: 0
        val pagesReadSinceStart = GoalEngine.deltaPages(currentPage, goal.startPage)
        val minutesPerPage = if (totalPages > 0) {
            val wordsPerPage = book?.totalWords?.takeIf { it > 0 }
                ?.toDouble()?.div(totalPages) ?: SessionRecorder.WORDS_PER_PAGE_FALLBACK
            wordsPerPage / ReadingPace.WPM_DEFAULT
        } else {
            0.0
        }
        val effectiveDays = (goal.targetDays ?: goal.targetDate?.let { iso ->
            GoalEngine.targetDaysBetween(GoalEngine.parseDay(goal.startDate), GoalEngine.parseDay(iso))
        } ?: 1).coerceAtLeast(1)
        // RP-036: a day whose share is already banked leaves the remaining-days
        // budget — the same `goalMet` verdict the stats row and the reminder use.
        val todayKey = GoalEngine.dayKey(GoalEngine.today())
        val todayTargetMet = history.any { it.localDate == todayKey && it.goalMet }
        val calculation = GoalEngine.calculation(
            today = GoalEngine.today(),
            startDay = GoalEngine.parseDay(goal.startDate),
            targetDays = effectiveDays,
            targetDate = goal.targetDate?.let(GoalEngine::parseDay),
            readingDaysMask = goal.readingDaysMask,
            currentPage = currentPage,
            startPage = goal.startPage,
            totalPages = totalPages,
            pagesReadSinceStart = pagesReadSinceStart,
            minutesPerPage = minutesPerPage,
            todayTargetMet = todayTargetMet,
            // RP-042 (ADR-003): the plan must move with the pause, the same
            // inputs GoalEngine.pace already receives on the list screen.
            pausedDays = goal.pausedDays,
            pausedOn = goal.pausedAt?.let { pausedAt ->
                java.time.Instant.ofEpochMilli(pausedAt)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDate()
            },
        )
        GoalDetailUiState(
            goal = goal,
            bookTitle = book?.title.orEmpty(),
            totalPages = totalPages,
            currentPage = currentPage,
            calculation = calculation,
            targetDays = effectiveDays,
            minutesPerPage = minutesPerPage,
            completedSummary = goal.completedSummary,
            status = GoalDetailStatus.Ready,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBED_TIMEOUT_MS), GoalDetailUiState())

    /** F12.2 (ADR-003). */
    fun pause() = viewModelScope.launch { goalRepository.pause(goalId) }

    /** F12.2 (ADR-003). */
    fun resume() = viewModelScope.launch { goalRepository.resume(goalId) }

    /** F12.2: positive day shifts only — [GoalRepository.extend] enforces this. */
    fun extendBy(days: Int) = viewModelScope.launch {
        runCatching { goalRepository.extend(goalId, days) }
    }

    /**
     * F12.2: close the goal. The completion sheet's numbers are snapshotted by
     * the repository in the same transaction (RP-197 / B.4) and read back off
     * the goal row, so this only has to ask for the close — a book that
     * finished under the reader takes the identical repository path.
     */
    fun markDone() = viewModelScope.launch {
        goalRepository.markDone(goalId)
    }

    /** B.4: the sheet is shown once — dismissing clears the stored snapshot. */
    fun dismissSummary() {
        viewModelScope.launch { goalRepository.clearCompletedSummary(goalId) }
    }

    /**
     * RP-189: only the fields the dialog reports as *edited* are non-null, and
     * [targetDate] is never touched here — the repository preserves every
     * `null` parameter, so an edit of days/mask/minutes can no longer wipe a
     * stored finish-by date (the original bug: `targetDays` was always passed
     * and the repository cleared `targetDate` whenever days were supplied).
     *
     * RP-062: [clearMinutesPerDay] is how "the user emptied the minutes
     * field" survives the trip — `null` alone would mean *unchanged* and the
     * stored target would silently stay (F12.1 makes the target optional, so
     * clearing it has to work).
     */
    fun edit(
        targetDays: Int?,
        readingDaysMask: Int?,
        minutesPerDay: Int?,
        clearMinutesPerDay: Boolean = false,
    ) = viewModelScope.launch {
        goalRepository.edit(goalId, targetDays, null, readingDaysMask, minutesPerDay, clearMinutesPerDay)
    }

    companion object {
        const val ARG_GOAL_ID = "goalId"

        /** History window for achieved-day counting (same as the goals list). */
        const val HISTORY_DAYS = 90

        const val SUBSCRIBED_TIMEOUT_MS = 5_000L
    }
}

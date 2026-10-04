package com.example.readflow.data.repository

import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.GoalDao
import com.example.readflow.data.local.SessionDao
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.model.ActiveTimeLedger
import com.example.readflow.model.DailyStat
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.ReadingPace
import com.example.readflow.model.StatsEngine
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Records active reading time, pages advanced and sessions into Room (spec F10, D10).
 * One active session at a time (the reader is single-instance); deltas are flushed
 * periodically so process death loses at most one flush interval.
 *
 * F10 idle auto-pause: active time is the union of `[interaction,
 * interaction + IDLE_TIMEOUT_MS)` windows ([ActiveTimeLedger]). The reader reports
 * interactions via [onActivity]; periodic flushes settle the ledger — flush cadence
 * and wall-clock absence never inflate active time.
 */
@Singleton
class SessionRecorder @Inject constructor(
    private val sessionDao: SessionDao,
    private val dailyStatDao: DailyStatDao,
    private val goalDao: GoalDao,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private class ActiveSession(
        val id: String,
        val bookId: String,
        val startedAt: Long,
        val localDate: String,
        val zoneId: String,
        val mode: String,
        var accumulatedMs: Long,
        var pagesSinceFlush: Int,
        var pagesTotal: Int,
        var wordsSinceFlush: Int,
        var wordsTotal: Int,
    )

    private val mutex = Mutex()
    private var active: ActiveSession? = null

    /**
     * WS-13.7: latest unique-page count reported by the reader (forward nav +
     * ≥ 3 s display rule, see [com.example.readflow.model.UniquePages]). Written
     * from the reader thread via [reportUniquePages]; consumed when the session
     * row is inserted. Replaces the old `uniquePagesRead = pagesTotal` placeholder.
     */
    private val uniquePagesRead = java.util.concurrent.atomic.AtomicInteger(0)

    /** F10: last known words-per-page for the current book (from the indexer). */
    @Volatile
    private var wordsPerPage: Double = WORDS_PER_PAGE_FALLBACK

    /** F10: idle-paused active-time ledger; guarded by [mutex] like [active]. */
    private var ledger: ActiveTimeLedger = ActiveTimeLedger.startedAt(0L)

    /**
     * Starts the one active session, ending any previous one first.
     *
     * RP-121 (F11 persistence): [mode] is stamped on the row when it is
     * finally written, so a speed run can be logged as [MODE_SPEED] while the
     * page reader keeps the [MODE_PAGE] rows it has always produced.
     */
    suspend fun start(bookId: String, mode: String = MODE_PAGE) = mutex.withLock {
        endLocked()
        ledger = ActiveTimeLedger.startedAt(System.currentTimeMillis())
        val today = GoalEngine.today()
        val now = System.currentTimeMillis()
        val session = ActiveSession(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            startedAt = now,
            localDate = GoalEngine.dayKey(today),
            zoneId = ZoneId.systemDefault().id,
            mode = mode,
            accumulatedMs = 0,
            pagesSinceFlush = 0,
            pagesTotal = 0,
            wordsSinceFlush = 0,
            wordsTotal = 0,
        )
        // One session counted for today as soon as reading starts.
        upsertDayLocked(
            session.bookId,
            session.localDate,
            addActiveMs = 0,
            addAdvancedPages = 0,
            addWords = 0,
            addSessions = 1,
        )
        uniquePagesRead.set(0)
        active = session
    }

    suspend fun pageAdvanced(pages: Int = 1) = mutex.withLock {
        active?.let {
            it.pagesSinceFlush += pages
            it.pagesTotal += pages
            it.wordsSinceFlush += (pages * wordsPerPage).toInt()
            it.wordsTotal += (pages * wordsPerPage).toInt()
        }
    }

    /** Reader reports the current unique-page count (WS-13.7); read at session end. */
    fun reportUniquePages(count: Int) {
        uniquePagesRead.set(count.coerceAtLeast(0))
    }

    /** F10: reader reports the book's words-per-page density (from index metadata). */
    fun reportWordsPerPage(words: Int?, pages: Int?) {
        if (words == null || pages == null || words <= 0 || pages <= 0) return
        wordsPerPage = words.toDouble() / pages
    }

    /** F6 rolling pace: median of recent session speeds (pure logic in [ReadingPace]). */
    suspend fun rollingWpm(): Int =
        ReadingPace.rollingWpm(sessionDao.recentWpms(ReadingPace.WINDOW_SESSIONS))

    /**
     * F10 idle auto-pause: the reader reports every user interaction here. The
     * ledger extends the active window and the flush settles it — cheap, O(1),
     * and safe to call at interaction frequency (debounced upstream).
     */
    fun onActivity() {
        appScope.launch {
            mutex.withLock {
                ledger = ledger.onActivity(System.currentTimeMillis())
                flushLocked()
            }
        }
    }

    /** Writes accumulated deltas into daily stats (idempotent when idle). */
    suspend fun flush() {
        mutex.withLock { flushLocked() }
    }

    /** Flushes and persists the final session row; safe to call from a ViewModel teardown. */
    suspend fun stop() = mutex.withLock { endLocked() }

    private suspend fun endLocked() {
        val session = active ?: return
        val written = flushLocked()
        sessionDao.insert(
            SessionEntity(
                id = session.id,
                bookId = session.bookId,
                startedAt = session.startedAt,
                activeMs = written.activeMs,
                pagesAdvanced = session.pagesTotal,
                uniquePagesRead = uniquePagesRead.get(),
                wordsRead = written.words,
                mode = session.mode,
                localDate = session.localDate,
                zoneId = session.zoneId,
                avgWpm = averageWpm(written.activeMs, written.words),
            ),
        )
        active = null
    }

    /** F6 rolling-pace source: words per active minute → wpm (null when not credible). */
    private fun averageWpm(activeMs: Long, words: Int): Int? {
        if (activeMs < MIN_SESSION_FOR_WPM_MS || words < MIN_WORDS_FOR_WPM) return null
        val wpm = (words * 60_000.0 / activeMs).toInt()
        return wpm.coerceIn(1, MAX_CREDIBLE_WPM)
    }

    /** Teardown path: must run even while the caller's scope is being cancelled. */
    fun stopAsync() {
        appScope.launch(NonCancellable) { stop() }
    }

    private data class Written(val activeMs: Long, val words: Int)

    private suspend fun flushLocked(): Written {
        val session = active ?: return Written(0, 0)
        // Clock domain: the ledger stores epoch milliseconds (start/onActivity
        // both use System.currentTimeMillis), so the flush horizon MUST be the
        // same domain — nanoTime (uptime, same epoch-free origin) would land
        // far before the frontier and credit nothing (RP-001).
        val now = System.currentTimeMillis()
        // F10: settle the idle-paused active-time ledger — active time is the
        // union of [interaction, interaction + IDLE_TIMEOUT_MS) windows, so
        // wall-clock absence and flush cadence never inflate the count.
        val (updatedLedger, activeDeltaMs) = ledger.creditUntil(now)
        ledger = updatedLedger
        val deltaMs = activeDeltaMs
        session.accumulatedMs += deltaMs
        val pages = session.pagesSinceFlush
        session.pagesSinceFlush = 0
        val words = session.wordsSinceFlush
        session.wordsSinceFlush = 0
        if (deltaMs == 0L && pages == 0 && words == 0) return Written(session.accumulatedMs, 0)
        upsertDayLocked(
            session.bookId,
            session.localDate,
            addActiveMs = deltaMs,
            addAdvancedPages = pages,
            addWords = words,
            addSessions = 0,
        )
        return Written(session.accumulatedMs, words)
    }

    private suspend fun upsertDayLocked(
        bookId: String,
        localDate: String,
        addActiveMs: Long,
        addAdvancedPages: Int,
        addWords: Int,
        addSessions: Int,
    ) {
        val previous = dailyStatDao.getOnce(localDate)?.toDomain()
        // RP-031: the active goal's own minutes feed the qualify bar — a 7-minute
        // session against a 10-minute goal counts (goalMet = genuine reading done).
        val goalMinutes = goalDao.activeForBookOnce(bookId)?.minutesPerDay
        // RP-064/ADR-009: the day bucket counts page ADVANCES (this parameter,
        // fed from pagesSinceFlush); unique pages stay per-session and only
        // reach the dashboard through SessionDao.observeBookTotals.
        val merged = StatsEngine.merge(
            previous,
            localDate,
            addActiveMs,
            addAdvancedPages,
            addWords = addWords,
            addSessions = addSessions,
            goalMinutes = goalMinutes,
        )
        dailyStatDao.upsert(merged.toEntity())
    }

    private fun com.example.readflow.data.local.DailyStatEntity.toDomain() = DailyStat(
        localDate = localDate,
        activeMs = activeMs,
        pages = pages,
        words = words,
        sessions = sessions,
        goalMet = goalMet,
    )

    private fun DailyStat.toEntity() = com.example.readflow.data.local.DailyStatEntity(
        localDate = localDate,
        activeMs = activeMs,
        pages = pages,
        words = words,
        sessions = sessions,
        goalMet = goalMet,
    )

    companion object {
        const val MODE_PAGE = "PAGE"

        /**
         * RP-121 (F11 persistence): a speed run is its own kind of session.
         * Spec 5 calls the column `NORMAL | SPEED`; the page reader has always
         * written `PAGE` and is not being renamed here - only the mode speed
         * reading adds is this one, and no query filters on it yet, so
         * existing stats keep working unchanged.
         */
        const val MODE_SPEED = "SPEED"
        const val AUTO_FLUSH_INTERVAL_MS = 30_000L

        /** WPM needs a real session: at least this long and this many words. */
        const val MIN_SESSION_FOR_WPM_MS = 60_000L
        const val MIN_WORDS_FOR_WPM = 100
        const val MAX_CREDIBLE_WPM = 3000

        /** F10 words estimate before the indexer reports the book's real density. */
        const val WORDS_PER_PAGE_FALLBACK = 250.0
    }
}

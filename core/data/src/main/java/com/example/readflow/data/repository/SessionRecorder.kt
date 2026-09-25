package com.example.readflow.data.repository

import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.SessionDao
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.model.DailyStat
import com.example.readflow.model.GoalEngine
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
 * Records active reading time, pages advanced and sessions into Room (spec F12, D10).
 * One active session at a time (the reader is single-instance); deltas are flushed
 * periodically so process death loses at most one flush interval.
 */
@Singleton
class SessionRecorder @Inject constructor(
    private val sessionDao: SessionDao,
    private val dailyStatDao: DailyStatDao,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private class ActiveSession(
        val id: String,
        val bookId: String,
        val startedAt: Long,
        val localDate: String,
        val zoneId: String,
        var lastNanos: Long,
        var accumulatedMs: Long,
        var pagesSinceFlush: Int,
        var pagesTotal: Int,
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

    suspend fun start(bookId: String) = mutex.withLock {
        endLocked()
        val today = GoalEngine.today()
        val now = System.currentTimeMillis()
        val session = ActiveSession(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            startedAt = now,
            localDate = GoalEngine.dayKey(today),
            zoneId = ZoneId.systemDefault().id,
            lastNanos = System.nanoTime(),
            accumulatedMs = 0,
            pagesSinceFlush = 0,
            pagesTotal = 0,
        )
        // One session counted for today as soon as reading starts.
        upsertDayLocked(session.localDate, addActiveMs = 0, addPages = 0, addSessions = 1)
        uniquePagesRead.set(0)
        active = session
    }

    suspend fun pageAdvanced(pages: Int = 1) = mutex.withLock {
        active?.let {
            it.pagesSinceFlush += pages
            it.pagesTotal += pages
        }
    }

    /** Reader reports the current unique-page count (WS-13.7); read at session end. */
    fun reportUniquePages(count: Int) {
        uniquePagesRead.set(count.coerceAtLeast(0))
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
                mode = MODE_PAGE,
                localDate = session.localDate,
                zoneId = session.zoneId,
                avgWpm = null,
            ),
        )
        active = null
    }

    /** Teardown path: must run even while the caller's scope is being cancelled. */
    fun stopAsync() {
        appScope.launch(NonCancellable) { stop() }
    }

    private data class Written(val activeMs: Long, val words: Int)

    private suspend fun flushLocked(): Written {
        val session = active ?: return Written(0, 0)
        val now = System.nanoTime()
        val deltaMs = ((now - session.lastNanos) / 1_000_000L).coerceAtLeast(0)
        session.lastNanos = now
        session.accumulatedMs += deltaMs
        val pages = session.pagesSinceFlush
        session.pagesSinceFlush = 0
        if (deltaMs == 0L && pages == 0) return Written(session.accumulatedMs, 0)
        upsertDayLocked(session.localDate, addActiveMs = deltaMs, addPages = pages, addSessions = 0)
        return Written(session.accumulatedMs, 0)
    }

    private suspend fun upsertDayLocked(localDate: String, addActiveMs: Long, addPages: Int, addSessions: Int) {
        val previous = dailyStatDao.getOnce(localDate)?.toDomain()
        val merged = StatsEngine.merge(previous, localDate, addActiveMs, addPages, addWords = 0, addSessions = addSessions)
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
        const val AUTO_FLUSH_INTERVAL_MS = 30_000L
    }
}

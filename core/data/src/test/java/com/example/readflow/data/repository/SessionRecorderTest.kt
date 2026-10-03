package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.GoalEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-001: active time must credit wall-clock elapsed reading time.
 *
 * Regression guard for the clock-domain mix-up where the flush used
 * System.nanoTime() (uptime) against a ledger storing epoch milliseconds —
 * the horizon then landed before the frontier and credited 0ms forever.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionRecorderTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var recorder: SessionRecorder

    /** Sleep long enough that clock-domain bugs cannot hide behind rounding. */
    private val readForMs = 120L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        recorder = SessionRecorder(
            sessionDao = db.sessionDao(),
            dailyStatDao = db.dailyStatDao(),
            goalDao = db.goalDao(),
            appScope = CoroutineScope(Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun todayKey(): String = GoalEngine.dayKey(GoalEngine.today())

    @Test
    fun flush_creditsElapsedWallClockActiveTime() = runTest {
        recorder.start("b1")

        Thread.sleep(readForMs)
        recorder.flush()

        val stat = db.dailyStatDao().getOnce(todayKey())
        assertNotNull(stat)
        assertTrue("expected activeMs to include elapsed reading time", stat!!.activeMs >= 60L)
    }

    @Test
    fun flush_withoutElapsedTime_doesNotInflateActiveTime() = runTest {
        // The property is "credited <= time really spent reading". Real
        // elapsed time is measured rather than assumed to be tiny: on a
        // loaded machine the two calls can be 60 ms apart, and a correct
        // ledger would then be failed for crediting exactly that (RP-121
        // triage). Inventing time - a wrong clock domain, a horizon beyond
        // now - still trips it.
        val startedAtMs = System.currentTimeMillis()
        recorder.start("b1")
        recorder.flush()
        val elapsedMs = System.currentTimeMillis() - startedAtMs

        val stat = db.dailyStatDao().getOnce(todayKey())
        assertNotNull(stat)
        assertTrue(
            "a flush must not invent active time (credited ${stat!!.activeMs} ms of the $elapsedMs ms spent)",
            stat.activeMs <= elapsedMs,
        )
    }

    @Test
    fun stop_persistsSessionRow_withCreditedActiveTime() = runTest {
        recorder.start("b1")
        recorder.pageAdvanced(2)

        Thread.sleep(readForMs)
        recorder.stop()

        val rows = db.sessionDao().observeForBook("b1").first()
        assertEquals(1, rows.size)
        assertTrue("session row must carry credited active time", rows[0].activeMs >= 60L)
        assertEquals(2, rows[0].pagesAdvanced)
    }

    @Test
    fun start_endsPreviousSession_andCountsOneSessionPerDay() = runTest {
        recorder.start("b1")
        Thread.sleep(readForMs)
        recorder.start("b2")

        val rows = db.sessionDao().observeForBook("b1").first()
        assertEquals(1, rows.size)
        assertTrue(rows[0].activeMs >= 60L)
        val stat = db.dailyStatDao().getOnce(todayKey())
        assertEquals(2, stat!!.sessions)
    }

    /**
     * RP-031 plumbing witness: the flush must forward the ACTIVE GOAL's
     * `minutesPerDay` into `StatsEngine.merge`. A 0-minute goal has a zero
     * bar, so any real session flips `goalMet` — without the wiring (null →
     * default 5-minute bar) this stays false at 120 ms of reading.
     */
    @Test
    fun flush_passesActiveGoalMinutes_intoGoalMet() = runTest {
        db.goalDao().upsert(
            com.example.readflow.data.local.GoalEntity(
                id = "g1",
                bookId = "b1",
                startDate = GoalEngine.today().minusDays(1).toString(),
                targetDate = null,
                targetDays = 10,
                readingDaysMask = GoalEngine.MASK_EVERY_DAY,
                startPage = 1,
                minutesPerDay = 0,
                status = "ACTIVE",
                createdAt = 1L,
            ),
        )
        recorder.start("b1")
        Thread.sleep(readForMs)
        recorder.flush()

        val stat = db.dailyStatDao().getOnce(todayKey())
        assertTrue(
            "the active goal's minutes must reach the qualify bar (RP-031)",
            stat!!.goalMet,
        )
    }

    /**
     * RP-121 (F11 persistence): the mode is chosen when the session starts and
     * survives to the row - a speed run writes `mode=SPEED` (spec 5: the column
     * is `NORMAL | SPEED`), while a session started the ordinary way keeps the
     * `PAGE` mode the reader has always written.
     */
    @Test
    fun start_recordsTheModeTheSessionWasStartedWith() = runTest {
        recorder.start("b1", SessionRecorder.MODE_SPEED)
        Thread.sleep(readForMs)
        recorder.stop()
        recorder.start("b1")
        Thread.sleep(readForMs)
        recorder.stop()

        val rows = db.sessionDao().observeForBook("b1").first().sortedBy { it.startedAt }
        assertEquals(2, rows.size)
        assertEquals(
            listOf(SessionRecorder.MODE_SPEED, SessionRecorder.MODE_PAGE),
            rows.map { it.mode },
        )
    }
}

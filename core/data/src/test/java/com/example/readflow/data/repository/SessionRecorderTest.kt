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
        recorder.start("b1")

        recorder.flush()

        val stat = db.dailyStatDao().getOnce(todayKey())
        assertNotNull(stat)
        assertTrue("a flush must not invent active time", stat!!.activeMs < 60L)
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
}

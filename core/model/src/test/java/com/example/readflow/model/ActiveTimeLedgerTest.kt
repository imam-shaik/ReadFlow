package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Active-time accounting tests (F10 idle auto-pause). Reference semantics: active
 * time is the union of `[interaction, interaction + IDLE_TIMEOUT_MS)` windows.
 */
class ActiveTimeLedgerTest {

    private companion object {
        const val IDLE = ActiveTimeLedger.IDLE_TIMEOUT_MS
    }

    @Test
    fun `single interaction credits exactly the idle window`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        val (after, delta) = ledger.creditUntil(nowMs = 10 * IDLE)
        assertEquals(IDLE, delta)
        assertEquals(IDLE, after.frontierMs)
    }

    @Test
    fun `interactions inside an open window extend the horizon without double counting`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        ledger = ledger.onActivity(nowMs = IDLE / 2)
        val (_, delta) = ledger.creditUntil(nowMs = 10 * IDLE)
        // Union = last interaction + IDLE, not sum of windows.
        assertEquals(IDLE + IDLE / 2, delta)
    }

    @Test
    fun `gap longer than idle timeout is not credited`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        ledger = ledger.onActivity(nowMs = 5 * IDLE) // user returns after absence
        val (_, delta) = ledger.creditUntil(nowMs = 10 * IDLE)
        assertEquals(IDLE, delta)
    }

    @Test
    fun `flush between interactions does not restart the idle clock`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        val (afterFlush, delta1) = ledger.creditUntil(nowMs = 30_000)
        assertEquals(30_000, delta1)
        // A flush at 30s, then interaction at 60s: the union is [0, 60s+90s).
        // The flush itself must not have extended or restarted anything.
        ledger = afterFlush.onActivity(nowMs = 60_000)
        val (_, delta2) = ledger.creditUntil(nowMs = 10 * IDLE)
        assertEquals(IDLE + 60_000, delta1 + delta2)
    }

    @Test
    fun `rapid interactions credit contiguously`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        ledger = ledger.onActivity(nowMs = 20_000)
        ledger = ledger.onActivity(nowMs = 40_000)
        ledger = ledger.onActivity(nowMs = 60_000)
        val (_, delta) = ledger.creditUntil(nowMs = 10 * IDLE)
        assertEquals(60_000 + IDLE, delta)
    }

    @Test
    fun `return inside the open window keeps continuity`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        ledger = ledger.onActivity(nowMs = 80_000) // inside the first window
        val (_, delta) = ledger.creditUntil(nowMs = 10 * IDLE)
        // Window extends to 80s + 90s; time from 0 is contiguous.
        assertEquals(80_000 + IDLE, delta)
    }

    @Test
    fun `return after window expiry excludes the gap`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        val (mid, first) = ledger.creditUntil(nowMs = IDLE + 10_000)
        // Capped at the window end — the trailing 10s is absence, not reading.
        assertEquals(IDLE, first)
        ledger = mid.onActivity(nowMs = IDLE + 20_000) // fresh presence
        val (_, second) = ledger.creditUntil(nowMs = 10 * IDLE)
        // No double count: union = [0, 90s) ∪ [110s, 200s) = 2 windows of 90s.
        assertEquals(IDLE, second)
        assertEquals(2 * IDLE, first + second)
    }

    @Test
    fun `creditUntil is monotonic and idempotent`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0)
        val (l1, d1) = ledger.creditUntil(nowMs = 50_000)
        assertEquals(50_000, d1)
        val (l2, d2) = l1.creditUntil(nowMs = 60_000)
        assertEquals(10_000, d2)
        val (_, d3) = l2.creditUntil(nowMs = 40_000) // stale flush: no negative
        assertEquals(0, d3)
        assertTrue(l2.frontierMs >= l1.frontierMs)
    }

    /**
     * RP-063 (F10): "auto-pause after 90 s without interaction (configurable)"
     * — the spec default must be overridable by the caller, and every credit
     * rule has to be evaluated against the configured window.
     */
    @Test
    fun `a caller can configure the idle timeout`() {
        val short = ActiveTimeLedger.startedAt(startMs = 0, idleTimeoutMs = 10_000)

        val (after, delta) = short.creditUntil(nowMs = 60_000)

        assertEquals(10_000, delta)
        assertEquals(10_000, after.frontierMs)
        assertEquals(10_000, after.idleTimeoutMs)
    }

    /** The window a ledger was built with must survive the copies `onActivity` makes. */
    @Test
    fun `the configured timeout survives activity copies`() {
        var ledger = ActiveTimeLedger.startedAt(startMs = 0, idleTimeoutMs = 10_000)
        ledger = ledger.onActivity(nowMs = 6_000) // inside the configured window

        val (after, delta) = ledger.creditUntil(nowMs = 60_000)

        // Union = [0, 6 s + 10 s) — the configured window, not the 90 s default.
        assertEquals(16_000, delta)
        assertEquals(10_000, after.idleTimeoutMs)
    }

    /** Named contract (rule 13): a zero timeout would silently erase every session. */
    @Test
    fun `a non-positive timeout is rejected at construction`() {
        try {
            ActiveTimeLedger.startedAt(startMs = 0, idleTimeoutMs = 0)
            org.junit.Assert.fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // fail-fast beats a ledger that credits nothing
        }
    }
}

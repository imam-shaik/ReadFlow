package com.example.readflow.model

/**
 * F10 idle auto-pause — incremental active-time accounting, pure Kotlin (rule 7).
 *
 * Definition (spec F10): a moment t is ACTIVE reading time when it falls within
 * [IDLE_TIMEOUT_MS] after some user interaction; time beyond that is absence and
 * must never inflate active time. Active time is therefore the measure of the
 * union of `[interaction, interaction + IDLE_TIMEOUT_MS)` windows.
 *
 * The ledger computes that measure incrementally with two timestamps:
 * - [lastActivityMs] — the most recent interaction.
 * - [frontierMs] — the credit horizon: how much time has already been credited.
 *
 * `onActivity` extends the union: a fresh presence after a long absence starts a
 * new window at the interaction time; an interaction inside the still-open
 * previous window merely moves the horizon (`lastActivityMs + IDLE`) forward —
 * the un-credited stretch between the old frontier and the new interaction stays
 * creditable, exactly as the union definition demands.
 *
 * `creditUntil` settles everything up to `nowMs` (a periodic flush) without
 * conflating flushes with activity — a flush must never restart the idle clock.
 * O(1) per event and no I/O, so callers can report every interaction cheaply.
 */
data class ActiveTimeLedger(
    val frontierMs: Long,
    val lastActivityMs: Long,
) {

    /**
     * Records a user interaction at [nowMs]. Inside an open window the horizon
     * simply extends; after a longer-than-idle absence the next creditable
     * moment jumps to this interaction (the gap was absence, not reading).
     */
    fun onActivity(nowMs: Long): ActiveTimeLedger {
        val newFrontier = if (nowMs > lastActivityMs + IDLE_TIMEOUT_MS) nowMs else frontierMs
        return copy(frontierMs = newFrontier, lastActivityMs = nowMs)
    }

    /**
     * Credits all active time up to [nowMs]: returns the updated ledger plus the
     * newly credited delta (never negative). [nowMs] before the frontier — e.g.
     * a stray late flush — credits nothing and leaves the ledger unchanged.
     */
    fun creditUntil(nowMs: Long): Pair<ActiveTimeLedger, Long> {
        val horizon = minOf(nowMs, lastActivityMs + IDLE_TIMEOUT_MS)
        val delta = (horizon - frontierMs).coerceAtLeast(0L)
        val updated = if (horizon > frontierMs) copy(frontierMs = horizon) else this
        return updated to delta
    }

    companion object {
        /**
         * F10 idle auto-pause: the longest interaction gap that still counts as
         * active reading (spec: pause after 90 s without interaction).
         */
        const val IDLE_TIMEOUT_MS = 90_000L

        /** Ledger for a session whose first interaction is at [startMs]. */
        fun startedAt(startMs: Long): ActiveTimeLedger =
            ActiveTimeLedger(frontierMs = startMs, lastActivityMs = startMs)
    }
}

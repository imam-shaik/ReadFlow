package com.example.readflow.model

/**
 * F10 idle auto-pause — incremental active-time accounting, pure Kotlin (rule 7).
 *
 * Definition (spec F10): a moment t is ACTIVE reading time when it falls within
 * [idleTimeoutMs] after some user interaction; time beyond that is absence and
 * must never inflate active time. Active time is therefore the measure of the
 * union of `[interaction, interaction + idleTimeoutMs)` windows.
 *
 * The ledger computes that measure incrementally with two timestamps:
 * - [lastActivityMs] — the most recent interaction.
 * - [frontierMs] — the credit horizon: how much time has already been credited.
 *
 * `onActivity` extends the union: a fresh presence after a long absence starts a
 * new window at the interaction time; an interaction inside the still-open
 * previous window merely moves the horizon (`lastActivityMs + idleTimeoutMs`)
 * forward — the un-credited stretch between the old frontier and the new
 * interaction stays creditable, exactly as the union definition demands.
 *
 * `creditUntil` settles everything up to [nowMs] (a periodic flush) without
 * conflating flushes with activity — a flush must never restart the idle clock.
 * O(1) per event and no I/O, so callers can report every interaction cheaply.
 *
 * RP-063 (F10 "auto-pause after 90 s without interaction (configurable)"): the
 * window is a per-ledger value, not a hard-coded 90 s — [idleTimeoutMs]
 * defaults to the spec's [IDLE_TIMEOUT_MS] and every rule above runs against
 * whatever the ledger was built with.
 */
data class ActiveTimeLedger(
    val frontierMs: Long,
    val lastActivityMs: Long,
    /**
     * The auto-pause window this ledger accounts with: the longest interaction
     * gap that still counts as active reading. Defaults to the spec's 90 s
     * ([IDLE_TIMEOUT_MS]); callers pass their own to configure it.
     */
    val idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
) {

    init {
        // Named contract (rule 13): a zero/negative window would credit
        // nothing and quietly erase every session's active time.
        require(idleTimeoutMs > 0) { "idleTimeoutMs must be positive, was $idleTimeoutMs" }
    }

    /**
     * Records a user interaction at [nowMs]. Inside an open window the horizon
     * simply extends; after a longer-than-idle absence the next creditable
     * moment jumps to this interaction (the gap was absence, not reading).
     */
    fun onActivity(nowMs: Long): ActiveTimeLedger {
        val newFrontier = if (nowMs > lastActivityMs + idleTimeoutMs) nowMs else frontierMs
        return copy(frontierMs = newFrontier, lastActivityMs = nowMs)
    }

    /**
     * Credits all active time up to [nowMs]: returns the updated ledger plus the
     * newly credited delta (never negative). [nowMs] before the frontier — e.g.
     * a stray late flush — credits nothing and leaves the ledger unchanged.
     */
    fun creditUntil(nowMs: Long): Pair<ActiveTimeLedger, Long> {
        val horizon = minOf(nowMs, lastActivityMs + idleTimeoutMs)
        val delta = (horizon - frontierMs).coerceAtLeast(0L)
        val updated = if (horizon > frontierMs) copy(frontierMs = horizon) else this
        return updated to delta
    }

    companion object {
        /**
         * F10 idle auto-pause: the spec default for the longest interaction gap
         * that still counts as active reading ("pause after 90 s without
         * interaction"). Configurable per ledger — see [idleTimeoutMs].
         */
        const val IDLE_TIMEOUT_MS = 90_000L

        /**
         * Ledger for a session whose first interaction is at [startMs], timing
         * out after [idleTimeoutMs] (RP-063: defaults to the spec's 90 s).
         */
        fun startedAt(
            startMs: Long,
            idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
        ): ActiveTimeLedger =
            ActiveTimeLedger(
                frontierMs = startMs,
                lastActivityMs = startMs,
                idleTimeoutMs = idleTimeoutMs,
            )
    }
}

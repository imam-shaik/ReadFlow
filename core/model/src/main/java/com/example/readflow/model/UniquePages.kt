package com.example.readflow.model

/**
 * Unique-page counting (spec F12.7 / WS-13.7) — pure Kotlin, test-first.
 *
 * A page counts as "read" when the reader moved **forward** off it after it was
 * displayed for at least [MIN_DISPLAY_MS]. Backwards navigation never counts
 * (re-reading is not progress) and neither does flicking past a page faster
 * than the display threshold. The tracker is immutable so the VM can hold it in
 * state and tests can assert every transition.
 */
object UniquePages {

    /** A page must stay on screen this long before it can count as read. */
    const val MIN_DISPLAY_MS = 3_000L

    /** Immutable tracker — feed page-turn events, get the unique count. */
    data class Tracker(
        val uniquePages: Set<Int> = emptySet(),
        private val pendingPage: Int? = null,
        private val pendingSinceMs: Long = 0L,
    ) {
        val count: Int get() = uniquePages.size

        /**
         * Records a navigation onto [page] at [nowMs]. The previously pending
         * page is credited only when the move was forward and it stayed
         * displayed for [MIN_DISPLAY_MS]; going backwards never credits.
         */
        fun onPageShown(page: Int, nowMs: Long, forward: Boolean): Tracker {
            val credited = if (forward) creditPending(nowMs) else emptySet()
            return copy(
                uniquePages = uniquePages + credited,
                pendingPage = page,
                pendingSinceMs = nowMs,
            )
        }

        /**
         * Flushes the trailing pending page (reader closed / book finished) so
         * the last page read is not lost. Uses the same display threshold.
         */
        fun flush(nowMs: Long): Tracker =
            copy(uniquePages = uniquePages + creditPending(nowMs), pendingPage = null)

        private fun creditPending(nowMs: Long): Set<Int> {
            val previous = pendingPage ?: return emptySet()
            return if (nowMs - pendingSinceMs >= MIN_DISPLAY_MS) setOf(previous) else emptySet()
        }
    }
}

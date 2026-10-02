package com.example.readflow.model

/**
 * Unique-page counting (spec F12.7 / WS-13.7) — pure Kotlin, test-first.
 *
 * A page counts as "read" only when **all three** of the spec's conditions
 * hold: it was **reached by forward navigation**, it stayed displayed for at
 * least [MIN_DISPLAY_MS], and it was left again by moving forward.
 * Backwards navigation never counts (re-reading is not progress), a page
 * entered by going back never counts either (flip-back is not progress), and
 * neither does flicking past a page faster than the display threshold. The
 * tracker is immutable so the VM can hold it in state and tests can assert
 * every transition.
 */
object UniquePages {

    /** A page must stay on screen this long before it can count as read. */
    const val MIN_DISPLAY_MS = 3_000L

    /** Immutable tracker — feed page-turn events, get the unique count. */
    data class Tracker(
        val uniquePages: Set<Int> = emptySet(),
        private val pendingPage: Int? = null,
        private val pendingSinceMs: Long = 0L,
        private val enteredForward: Boolean = false,
    ) {
        val count: Int get() = uniquePages.size

        /**
         * Records a navigation onto [page] at [nowMs] whose direction was
         * [forward]. The previously pending page is credited only when **it**
         * was entered forward, it stayed displayed for [MIN_DISPLAY_MS] and
         * this move leaves it going forward — RP-052: reaching a page by
         * going back is re-reading, not progress, however long it is dwelt on.
         */
        fun onPageShown(page: Int, nowMs: Long, forward: Boolean): Tracker {
            val credited = if (forward) creditPending(nowMs) else emptySet()
            return copy(
                uniquePages = uniquePages + credited,
                pendingPage = page,
                pendingSinceMs = nowMs,
                enteredForward = forward,
            )
        }

        /**
         * Flushes the trailing pending page (reader closed / book finished) so
         * the last page read is not lost. Uses the same two rules — forward
         * entry plus the display threshold; there is no exit event, so the
         * exit direction cannot be checked here.
         */
        fun flush(nowMs: Long): Tracker =
            copy(
                uniquePages = uniquePages + creditPending(nowMs),
                pendingPage = null,
                enteredForward = false,
            )

        private fun creditPending(nowMs: Long): Set<Int> {
            val previous = pendingPage ?: return emptySet()
            if (!enteredForward) return emptySet()
            return if (nowMs - pendingSinceMs >= MIN_DISPLAY_MS) setOf(previous) else emptySet()
        }
    }
}

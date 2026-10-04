package com.example.readflow.model

import kotlin.math.ceil

/**
 * Progress formulas (spec F6) — pure Kotlin, test-first (AGENTS rule 7).
 * Single source of truth for `Page x of N · P % · L left · ~T left` so every
 * screen (cards, reader chrome, stats) shows identical numbers.
 */
object ProgressMath {

    /** Spec F6 default rolling reading speed when no session data exists yet. */
    const val DEFAULT_READING_WPM = 230

    /** Pages left, clamped at 0 (never negative when totals are missing/stale). */
    fun pagesLeft(currentPage: Int, totalPages: Int): Int =
        (totalPages - currentPage).coerceAtLeast(0)

    /** Percent 0..100 from a 0..1 fraction; safe for missing totals (fraction 0). */
    fun percent(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 100).toInt()

    /**
     * Minutes of reading left = words left ÷ rolling WPM, rounded up
     * (a part-minute still needs its minute). Zero words → zero minutes.
     * Non-positive [wpm] yields 0 rather than dividing by zero — callers pass
     * [DEFAULT_READING_WPM] or their session median; the label stays "estimate" (F6).
     * RP-065: [ReadingPace.minutesLeft] delegates here, so the reader chrome and
     * the library card share this one answer for every input, zero WPM included.
     */
    fun timeLeftMinutes(wordsLeft: Int, wpm: Int): Int {
        if (wordsLeft <= 0) return 0
        if (wpm <= 0) return 0
        return ceil(wordsLeft.toDouble() / wpm).toInt()
    }

    /** Words left for reflow books: total words × remaining fraction. */
    fun wordsLeft(totalWords: Int?, fraction: Float): Int {
        val total = totalWords ?: return 0
        if (total <= 0) return 0
        return (total * (1f - fraction.coerceIn(0f, 1f))).toInt().coerceAtLeast(0)
    }

    /**
     * Completion rule (F6): COMPLETED at ≥ 98 % or last page reached.
     * Books with unknown totals are never auto-completed.
     */
    fun isCompleted(currentPage: Int, totalPages: Int, fraction: Float): Boolean {
        if (totalPages <= 0) return false
        if (currentPage >= totalPages) return true
        return percent(fraction) >= COMPLETION_PERCENT
    }

    /**
     * Reflow progress (F6/D7): `totalProgression` — the navigator's 0..1 position
     * through the whole book — is the source of truth for the percent, and the page
     * label is derived from it (`totalProgression × positions`). The locator's
     * `position` field only backfills when a locator carries no progression (a TOC
     * entry resolved before positions load), and a book whose positions cannot be
     * resolved reports an honest unknown page (0) instead of a fabricated one (N7).
     *
     * @param position 0-based `locations.position` of the current locator, if any.
     * @param totalProgression 0..1 progression through the whole publication.
     * @param totalPositions number of positions in the book (0 when unresolvable).
     */
    fun reflowSnapshot(
        position: Int?,
        totalProgression: Double?,
        totalPositions: Int,
    ): ProgressSnapshot {
        val total = totalPositions.coerceAtLeast(0)
        val progression = totalProgression?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        val fromPosition = if (position != null && total > 0) {
            (position.toDouble() / total).coerceIn(0.0, 1.0)
        } else {
            null
        }
        val fraction = (progression ?: fromPosition ?: 0.0).toFloat()
        val page = when {
            total <= 0 -> 0
            progression != null -> (progression * total).toInt().coerceIn(0, total - 1) + 1
            position != null -> (position + 1).coerceIn(1, total)
            else -> 0
        }
        return ProgressSnapshot(currentPage = page, totalPages = total, fraction = fraction)
    }

    /**
     * PDF progress (F6/WS-7): `pages before this one + how far down this page we
     * are`, over the page count — so the top of page 107/254 reads 41 % (106/254)
     * instead of the off-by-one 42 %, and the value keeps advancing while the page
     * scrolls (no y-scroll → the top of the page is 0).
     *
     * Reaching the last page reads as 100 % (user contract, issue #7): there is no
     * page after it, so arrival — not scrolling to its bottom — is completion. A
     * 2-page book on page 2 reports 1.0, and `isCompleted` follows.
     *
     * @param pageIndex 0-based page index.
     * @param yFraction 0..1 scroll offset within the page (0 = top).
     * @param totalPages page count (0 → unknown → 0).
     */
    fun pdfFraction(pageIndex: Int, yFraction: Float, totalPages: Int): Float {
        if (totalPages <= 0) return 0f
        val page = pageIndex.coerceIn(0, totalPages - 1)
        val y = yFraction.coerceIn(0f, 1f)
        if (page == totalPages - 1) return 1f
        return ((page + y) / totalPages).coerceIn(0f, 1f)
    }

    /**
     * Named completion threshold (rule 13; spec F6 "≥ 98 %").
     */
    const val COMPLETION_PERCENT = 98
}

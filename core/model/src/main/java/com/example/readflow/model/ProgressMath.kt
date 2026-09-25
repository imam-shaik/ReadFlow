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

    /** Named completion threshold (rule 13; spec F6 "≥ 98 %"). */
    const val COMPLETION_PERCENT = 98
}

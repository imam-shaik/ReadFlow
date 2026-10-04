package com.example.readflow.model

/**
 * Reading-pace helpers for the F6 time-remaining labels — pure Kotlin, test-first.
 *
 * WPM source (F6): the median of the user's last sessions with a recorded speed;
 * [WPM_DEFAULT] applies before enough data exists. Sessions without a usable
 * speed (null or below [WPM_MINcredible]) are ignored so a single idle-heavy
 * session cannot skew the estimate.
 */
object ReadingPace {

    /** Default estimate (F6): 230 wpm until session data says otherwise. */
    const val WPM_DEFAULT = 230

    /** Sessions below this average are not trusted for pace estimation. */
    const val WPM_MIN_CREDIBLE = 60

    /** Maximum of the rolling window (F6: median of the last 10 sessions). */
    const val WINDOW_SESSIONS = 10

    /**
     * Median of the most recent [WINDOW_SESSIONS] credible speeds, or
     * [WPM_DEFAULT].
     *
     * RP-038: [sessionWpms] arrives **most-recent-first** (the DAO's
     * `ORDER BY startedAt DESC`), and the window is sliced off the head
     * *before* anything is filtered or sorted. Sorting first and then taking
     * `[WINDOW_SESSIONS]` kept the ten **lowest** speeds, so one fast year
     * could never move the estimate and an old slow session stayed forever.
     * Non-credible values are ignored inside the window but still occupy a
     * slot, so a session older than the window can never slide in behind them.
     */
    fun rollingWpm(sessionWpms: List<Int?>): Int {
        val credible = sessionWpms
            .take(WINDOW_SESSIONS)
            .filterNotNull()
            .filter { it >= WPM_MIN_CREDIBLE }
            .sorted()
        if (credible.isEmpty()) return WPM_DEFAULT
        return credible[credible.size / 2]
    }

    /**
     * Minutes left for [wordsLeft] at [wpm] (rounds up; 0 when nothing is left).
     *
     * RP-065: this is a delegation to [ProgressMath.timeLeftMinutes] — one
     * implementation so the reader chrome and the library card cannot show two
     * different estimates. Non-positive [wpm] yields **0** (it used to be read
     * as "1 wpm", i.e. `wordsLeft` minutes). Production never passes one:
     * [rollingWpm] returns a credible speed or [WPM_DEFAULT].
     */
    fun minutesLeft(wordsLeft: Int, wpm: Int): Int =
        ProgressMath.timeLeftMinutes(wordsLeft, wpm)

    /** Words left in a book with [totalWords] words at [fraction] read (0..1). */
    fun wordsLeft(totalWords: Int?, fraction: Float): Int {
        val total = totalWords ?: return 0
        if (total <= 0) return 0
        val clamped = fraction.coerceIn(0f, 1f)
        return (total * (1f - clamped)).toInt().coerceAtLeast(0)
    }
}

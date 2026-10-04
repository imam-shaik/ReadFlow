package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F6 time-left math (docs/PRODUCTION_PLAN.md I-15): rolling WPM median,
 * minutes-left rounding and words-left projection.
 */
class ReadingPaceTest {

    @Test
    fun rollingWpm_defaults_when_no_sessions() {
        assertEquals(ReadingPace.WPM_DEFAULT, ReadingPace.rollingWpm(emptyList()))
        assertEquals(ReadingPace.WPM_DEFAULT, ReadingPace.rollingWpm(listOf(null, null)))
    }

    @Test
    fun rollingWpm_ignores_noncredible_speeds() {
        // 30 wpm is below WPM_MIN_CREDIBLE — must be ignored entirely.
        assertEquals(ReadingPace.WPM_DEFAULT, ReadingPace.rollingWpm(listOf(30, 30, 40)))
    }

    @Test
    fun rollingWpm_takes_median_of_recent_window() {
        val wpms = listOf<Int?>(200, 250, 300, null, 400)
        // Sorted credible: [200, 250, 300, 400] → median (upper-middle) = 300.
        assertEquals(300, ReadingPace.rollingWpm(wpms))
    }

    @Test
    fun rollingWpm_window_is_bounded() {
        val many = (1..50).map { it as Int? } // 1..50 wpm, most below credible
        val credible = (100..200).map { it as Int? }
        // Only the fastest recent window values matter; result must stay in range.
        val result = ReadingPace.rollingWpm(credible + many)
        org.junit.Assert.assertTrue(result in 100..200)
    }

    @Test
    fun rollingWpm_windowIsTheMostRecent10_notThe10Lowest() {
        // RP-038: 12 sessions, most recent first. The two oldest speeds (90,
        // 100) are outside the window and must not drag the median down.
        val twelve = listOf<Int?>(500, 480, 460, 440, 420, 400, 380, 360, 340, 320, 100, 90)
        assertEquals(
            "median of the 10 most recent is 420 — sorted-then-take gave 380",
            420,
            ReadingPace.rollingWpm(twelve),
        )
    }

    @Test
    fun rollingWpm_windowIsSlicedBeforeAnythingIsFiltered() {
        // A non-credible session inside the window is ignored but still uses a
        // window slot: the 11th session must not slide in behind it.
        val withOneJunk = listOf<Int?>(300, 300, 300, 40, 200, 1000, 1000, 1000, 1000, 1000, 900, 900)
        // Window = the first 10 → credible [300,300,300,200,1000×5] sorted →
        // [200,300,300,300,1000,1000,1000,1000,1000] → median (index 4) = 1000.
        assertEquals(1000, ReadingPace.rollingWpm(withOneJunk))
    }

    @Test
    fun minutesLeft_zero_when_no_words_left() {
        assertEquals(0, ReadingPace.minutesLeft(0, 250))
        assertEquals(0, ReadingPace.minutesLeft(-5, 250))
    }

    @Test
    fun minutesLeft_rounds_up() {
        assertEquals(1, ReadingPace.minutesLeft(1, 250))
        assertEquals(2, ReadingPace.minutesLeft(251, 250))
    }

    /**
     * RP-065: `ReadingPace.minutesLeft` and `ProgressMath.timeLeftMinutes` are
     * the same estimate shown by two screens — a non-positive WPM must not make
     * them disagree (the reader used to answer `wordsLeft` minutes at 1 wpm
     * where the library card answered 0).
     */
    @Test
    fun minutesLeft_agreesWithProgressMath_onNonPositiveWpm() {
        assertEquals(0, ReadingPace.minutesLeft(100, 0))
        assertEquals(0, ReadingPace.minutesLeft(100, -40))
        assertEquals(
            ProgressMath.timeLeftMinutes(500, 230),
            ReadingPace.minutesLeft(500, 230),
        )
        assertEquals(
            ProgressMath.timeLeftMinutes(1, 250),
            ReadingPace.minutesLeft(1, 250),
        )
    }

    @Test
    fun wordsLeft_projects_from_fraction() {
        assertEquals(0, ReadingPace.wordsLeft(1000, 1f))
        assertEquals(1000, ReadingPace.wordsLeft(1000, 0f))
        assertEquals(500, ReadingPace.wordsLeft(1000, 0.5f))
        assertEquals(0, ReadingPace.wordsLeft(null, 0.2f))
    }
}

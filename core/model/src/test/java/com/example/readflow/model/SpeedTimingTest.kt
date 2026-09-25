package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for speed-reading timing (spec F10, D12). */
class SpeedTimingTest {

    @Test
    fun clampWpm_bounds() {
        assertEquals(SpeedTiming.MIN_WPM, SpeedTiming.clampWpm(1))
        assertEquals(SpeedTiming.MAX_WPM, SpeedTiming.clampWpm(5000))
        assertEquals(300, SpeedTiming.clampWpm(300))
    }

    @Test
    fun baseDelay_inverseOfWpm() {
        assertEquals(200L, SpeedTiming.baseDelayMs(300))
        assertEquals(1000L, SpeedTiming.baseDelayMs(60))
    }

    @Test
    fun punctuation_slowerThanPlainWord() {
        val plain = SpeedTiming.delayMsFor("world", 300, SpeedTiming.PauseLevel.NORMAL)
        val sentence = SpeedTiming.delayMsFor("world.", 300, SpeedTiming.PauseLevel.NORMAL)
        val comma = SpeedTiming.delayMsFor("world,", 300, SpeedTiming.PauseLevel.NORMAL)
        assertTrue(sentence > plain)
        assertTrue(comma > plain)
        assertEquals(plain, SpeedTiming.delayMsFor("world,", 300, SpeedTiming.PauseLevel.NONE))
    }

    @Test
    fun longPause_winsForSentenceEnders() {
        assertEquals(
            SpeedTiming.PauseLevel.LONG,
            SpeedTiming.pauseLevelFor("end.", SpeedTiming.PauseLevel.NORMAL),
        )
        assertEquals(
            SpeedTiming.PauseLevel.SHORT,
            SpeedTiming.pauseLevelFor("mid,", SpeedTiming.PauseLevel.NORMAL),
        )
        assertEquals(
            SpeedTiming.PauseLevel.NONE,
            SpeedTiming.pauseLevelFor("mid,", SpeedTiming.PauseLevel.NONE),
        )
    }

    @Test
    fun tokenize_splitsWordsAndSkipsBlanks() {
        assertEquals(listOf("Hello", "brave", "world"), SpeedTiming.tokenize("Hello\n  brave  world "))
        assertTrue(SpeedTiming.tokenize("   \n ").isEmpty())
    }

    @Test
    fun expectedDuration_sumsDelays() {
        val words = listOf("one", "two.", "three")
        val expected = SpeedTiming.delayMsFor("one", 300, SpeedTiming.PauseLevel.NORMAL) +
            SpeedTiming.delayMsFor("two.", 300, SpeedTiming.PauseLevel.NORMAL) +
            SpeedTiming.delayMsFor("three", 300, SpeedTiming.PauseLevel.NORMAL)
        assertEquals(expected, SpeedTiming.expectedDurationMs(words, 300, SpeedTiming.PauseLevel.NORMAL))
    }
}

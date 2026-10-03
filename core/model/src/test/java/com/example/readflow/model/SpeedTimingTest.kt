package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for speed-reading timing (spec F11, D12). */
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

    // ---- RP-040: F11 timeline controls (APIs; wiring is RP-111/112/113) ---

    /** Two paragraphs: three sentences, then one. */
    private val window = SpeedTiming.tokenizeStructured(
        "One two three. Four five six! Seven eight.\n\nPara two here.",
    )

    @Test
    fun countdown_counts321ThenGo() {
        val tick = SpeedTiming.COUNTDOWN_TICK_MS
        assertEquals(3, SpeedTiming.countdownTick(0, tick))
        assertEquals(3, SpeedTiming.countdownTick(tick - 1, tick))
        assertEquals(2, SpeedTiming.countdownTick(tick, tick))
        assertEquals(1, SpeedTiming.countdownTick(2 * tick, tick))
        assertEquals(0, SpeedTiming.countdownTick(3 * tick, tick))
        assertEquals(0, SpeedTiming.countdownTick(10 * tick, tick))
        assertEquals(SpeedTiming.COUNTDOWN_TICKS, 3)
        assertEquals(3 * tick, SpeedTiming.COUNTDOWN_TOTAL_MS)
    }

    @Test
    fun countdown_neverDividesByZeroOrGoesNegative() {
        assertEquals(0, SpeedTiming.countdownTick(500, 0))
        assertEquals(3, SpeedTiming.countdownTick(-100, SpeedTiming.COUNTDOWN_TICK_MS))
    }

    @Test
    fun sentenceStep_walksBackwardsAndForwards() {
        assertEquals(3, SpeedTiming.sentenceStartIndex(window, 4)) // "Four five six!"
        assertEquals(0, SpeedTiming.sentenceStartIndex(window, 1))
        assertEquals("⏮ from a sentence start goes to the previous one", 0, SpeedTiming.previousSentenceStartIndex(window, 3))
        assertEquals("⏮ at the very start stays put", 0, SpeedTiming.previousSentenceStartIndex(window, 0))
        assertEquals(3, SpeedTiming.nextSentenceStartIndex(window, 0))
        assertEquals(6, SpeedTiming.nextSentenceStartIndex(window, 5))
        assertEquals("⏭ past the last sentence reports the end", window.size, SpeedTiming.nextSentenceStartIndex(window, 11))
    }

    @Test
    fun paragraphStep_findsParagraphBounds() {
        assertEquals(0, SpeedTiming.paragraphStartIndex(window, 4))
        assertEquals("the blank line starts paragraph two", 8, SpeedTiming.paragraphStartIndex(window, 10))
        assertEquals(8, SpeedTiming.paragraphStartIndex(window, 9))
        assertEquals(8, SpeedTiming.nextParagraphStartIndex(window, 0))
        assertEquals("no paragraph after the last one", window.size, SpeedTiming.nextParagraphStartIndex(window, 9))
    }

    @Test
    fun contextWindow_spansTheSurroundingSentences() {
        assertEquals(
            "One two three. Four five six! Seven eight.",
            SpeedTiming.contextWindow(window, 4).joinToString(" ") { it.text },
        )
        assertEquals(
            "One two three. Four five six!",
            SpeedTiming.contextWindow(window, 0).joinToString(" ") { it.text },
        )
        assertEquals(
            "Seven eight. Para two here.",
            SpeedTiming.contextWindow(window, 10).joinToString(" ") { it.text },
        )
        assertEquals(
            "One two three.",
            SpeedTiming.contextWindow(window, 1, sentencesEachSide = 0).joinToString(" ") { it.text },
        )
        assertTrue(SpeedTiming.contextWindow(emptyList(), 0).isEmpty())
    }
}

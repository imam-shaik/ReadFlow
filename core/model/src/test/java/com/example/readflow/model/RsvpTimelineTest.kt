package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WS-12.1/12.2: RSVP timing, WPM range, ORP, warm-up, grouping, drift rules. */
class RsvpTimelineTest {

    @Test
    fun `wpm clamps to spec range 50 to 3000`() {
        assertEquals(RsvpTimeline.MIN_WPM, RsvpTimeline.clampWpm(1))
        assertEquals(RsvpTimeline.MAX_WPM, RsvpTimeline.clampWpm(9999))
        assertEquals(750, RsvpTimeline.clampWpm(750))
        assertEquals(50, RsvpTimeline.MIN_WPM)
        assertEquals(3000, RsvpTimeline.MAX_WPM)
    }

    @Test
    fun `base delay is inverse of wpm`() {
        // 300 wpm → 200 ms, 600 wpm → 100 ms
        assertEquals(200L, RsvpTimeline.delayMsFor("word", 300))
        assertEquals(100L, RsvpTimeline.delayMsFor("word", 600))
    }

    @Test
    fun `sentence enders add a fixed long pause`() {
        val plain = RsvpTimeline.delayMsFor("word", 300)
        val sentence = RsvpTimeline.delayMsFor("word.", 300)
        assertEquals(plain + 350L, sentence)
    }

    @Test
    fun `clause enders add a fixed short pause`() {
        val plain = RsvpTimeline.delayMsFor("word", 300)
        assertEquals(plain + 120L, RsvpTimeline.delayMsFor("word,", 300))
    }

    @Test
    fun `long words are slowed by factor`() {
        val short = RsvpTimeline.delayMsFor("hi", 300)
        val long = RsvpTimeline.delayMsFor("extraordinary", 300)
        assertTrue(long > short)
    }

    @Test
    fun `numbers are slowed more than letters`() {
        val letters = RsvpTimeline.delayMsFor("abcdefgh", 300)
        val digits = RsvpTimeline.delayMsFor("12345678", 300)
        assertTrue(digits > letters)
    }

    @Test
    fun `delays are clamped to the spec window`() {
        assertEquals(RsvpTimeline.MIN_DELAY_MS, RsvpTimeline.delayMsFor("a", RsvpTimeline.MAX_WPM))
        // 8+ letters × 1.3 × digits × 1.6 + sentence pause exceeds 2500 ms at 50 WPM.
        assertEquals(
            RsvpTimeline.MAX_DELAY_MS,
            RsvpTimeline.delayMsFor("abcdefgh12345678.", RsvpTimeline.MIN_WPM),
        )
    }

    @Test
    fun `higher wpm never shortens the punctuation pause`() {
        // Old multiplicative pause collapsed at high WPM; the fixed pause must
        // survive the MIN clamp almost intact at 3000 WPM (350 → ≥ 300).
        val slowSentence = RsvpTimeline.delayMsFor("end.", 100)
        val fastSentence = RsvpTimeline.delayMsFor("end.", 3000)
        val pauseAtMaxWpm = fastSentence - RsvpTimeline.delayMsFor("end", 3000)
        assertTrue(pauseAtMaxWpm >= 300)
        assertTrue(fastSentence > RsvpTimeline.MIN_DELAY_MS)
        assertTrue(slowSentence > RsvpTimeline.delayMsFor("end", 100))
    }

    @Test
    fun `orp index points near the middle letter`() {
        assertEquals(1, RsvpTimeline.orpIndex("cat"))
        assertEquals(2, RsvpTimeline.orpIndex("horse"))
        assertEquals(0, RsvpTimeline.orpIndex(""))
        // punctuation-only tokens still return a safe index
        assertEquals(0, RsvpTimeline.orpIndex("..."))
    }

    @Test
    fun `orp index on long words stays inside the token`() {
        val token = "extraordinary"
        val index = RsvpTimeline.orpIndex(token)
        assertTrue(index in token.indices)
    }

    @Test
    fun `warmup ramps from 70 to 100 percent over 30 seconds`() {
        val target = 1000
        assertEquals(700, RsvpTimeline.warmupWpm(target, 0))
        assertEquals(
            target,
            RsvpTimeline.warmupWpm(target, RsvpTimeline.WARMUP_DURATION_MS),
        )
        assertEquals(
            target,
            RsvpTimeline.warmupWpm(target, RsvpTimeline.WARMUP_DURATION_MS + 1),
        )
        val mid = RsvpTimeline.warmupWpm(target, 15_000)
        assertTrue(mid in 700..1000)
    }

    @Test
    fun `warmup never exceeds the clamp range`() {
        assertEquals(RsvpTimeline.MAX_WPM, RsvpTimeline.warmupWpm(RsvpTimeline.MAX_WPM, 60_000))
        assertTrue(RsvpTimeline.warmupWpm(RsvpTimeline.MAX_WPM, 0) <= RsvpTimeline.MAX_WPM)
    }

    @Test
    fun `schedule sums delays per token`() {
        val tokens = listOf("one", "two.", "three")
        val schedule = RsvpTimeline.schedule(tokens, 300)
        assertEquals(3, schedule.size)
        assertEquals(RsvpTimeline.delayMsFor("two.", 300), schedule[1])
    }

    @Test
    fun `deadlines are absolute sums from session start - drift cannot accumulate`() {
        val delays = listOf(100L, 200L, 300L)
        val start = 1_000L
        assertEquals(1_000L, RsvpTimeline.deadlineMs(delays, 0, start))
        assertEquals(1_100L, RsvpTimeline.deadlineMs(delays, 1, start))
        assertEquals(1_300L, RsvpTimeline.deadlineMs(delays, 2, start))
        assertEquals(1_600L, RsvpTimeline.deadlineMs(delays, 3, start))
    }

    @Test
    fun `effective wpm applies comprehension honestly`() {
        assertEquals(600, RsvpTimeline.effectiveWpm(rawWpm = 1000, comprehensionPercent = 60))
        assertEquals(0, RsvpTimeline.effectiveWpm(rawWpm = 1000, comprehensionPercent = 0))
        // clamped comprehension
        assertEquals(1000, RsvpTimeline.effectiveWpm(rawWpm = 1000, comprehensionPercent = 150))
    }

    @Test
    fun `comprehension notice threshold is around 900`() {
        assertEquals(900, RsvpTimeline.COMPREHENSION_NOTICE_WPM)
    }

    @Test
    fun `chunk size is clamped to 1 to 5`() {
        assertEquals(1, RsvpTimeline.chunkSize(0))
        assertEquals(3, RsvpTimeline.chunkSize(3))
        assertEquals(5, RsvpTimeline.chunkSize(9))
    }

    @Test
    fun `tiered presets cover beginner to expert`() {
        assertEquals(listOf(300, 450, 650, 900), RsvpTimeline.Preset.entries.map { it.wpm })
    }
}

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
        assertEquals(200L, RsvpTimeline.baseDelayMs(300))
        assertEquals(100L, RsvpTimeline.baseDelayMs(600))
        assertEquals(200L, RsvpTimeline.delayMsFor("word", 300))
        assertEquals(100L, RsvpTimeline.delayMsFor("word", 600))
    }

    // ---- RP-035: the single §6.1 multiplicative delay engine -----------------

    /** §6.1 worked example: 250 wpm, 12-letter word, sentence end → 576 ms. */
    @Test
    fun `spec 576ms case - 12-letter word with a sentence end at 250 wpm`() {
        assertEquals(576L, RsvpTimeline.delayMsFor("incomparable.", 250))
        // The same word without the sentence mark is only base × long-word.
        assertEquals(288L, RsvpTimeline.delayMsFor("incomparable", 250))
    }

    @Test
    fun `spec factor table is applied multiplicatively`() {
        val base = 200L // 300 wpm
        // , ; : → ×1.4
        assertEquals(280L, RsvpTimeline.delayMsFor("word,", 300))
        assertEquals(280L, RsvpTimeline.delayMsFor("word;", 300))
        assertEquals(280L, RsvpTimeline.delayMsFor("word:", 300))
        // . ! ? … → ×2.0
        assertEquals(400L, RsvpTimeline.delayMsFor("word.", 300))
        assertEquals(400L, RsvpTimeline.delayMsFor("word!", 300))
        assertEquals(400L, RsvpTimeline.delayMsFor("word?", 300))
        assertEquals(400L, RsvpTimeline.delayMsFor("word…", 300))
        // quote / paren → ×1.15
        assertEquals(230L, RsvpTimeline.delayMsFor("word)", 300))
        assertEquals(230L, RsvpTimeline.delayMsFor("word\"", 300))
        // paragraph end → ×2.8 and it outranks the trailing mark
        assertEquals(560L, RsvpTimeline.delayMsFor("word", 300, paragraphEnd = true))
        assertEquals(560L, RsvpTimeline.delayMsFor("word.", 300, paragraphEnd = true))
        // no mark → ×1.0
        assertEquals(base, RsvpTimeline.delayMsFor("word", 300))
    }

    @Test
    fun `long-word compensation grows per char past 7 and caps at 1_6`() {
        assertEquals(1.0f, RsvpTimeline.longWordFactor(7), EPSILON)
        assertEquals(1.08f, RsvpTimeline.longWordFactor(9), EPSILON)
        assertEquals(1.2f, RsvpTimeline.longWordFactor(12), EPSILON)
        assertEquals(1.6f, RsvpTimeline.longWordFactor(22), EPSILON)
        assertEquals(1.6f, RsvpTimeline.longWordFactor(40), EPSILON)
        assertEquals(1.0f, RsvpTimeline.longWordFactor(3), EPSILON)
        // 300 wpm, 12-letter word, no mark: 200 × 1.2
        assertEquals(240L, RsvpTimeline.delayMsFor("incomparable", 300))
        // Above 22 chars the factor stops growing.
        assertEquals(
            RsvpTimeline.delayMsFor("a".repeat(22), 300),
            RsvpTimeline.delayMsFor("a".repeat(40), 300),
        )
    }

    @Test
    fun `number factor is 1_5 for digits and urls`() {
        assertEquals(1.5f, RsvpTimeline.numberFactor("3.14"), EPSILON)
        assertEquals(1.5f, RsvpTimeline.numberFactor("https://example.com/x"), EPSILON)
        assertEquals(1.0f, RsvpTimeline.numberFactor("plain"), EPSILON)
        // 300 wpm, five digits (short → no long-word growth): 200 × 1.5
        assertEquals(300L, RsvpTimeline.delayMsFor("12345", 300))
    }

    @Test
    fun `pause setting compresses the punctuation factor off light normal strong`() {
        val sentence = "word."
        assertEquals(200L, RsvpTimeline.delayMsFor(sentence, 300, RsvpTimeline.PauseSetting.OFF))
        // Light = 1 + (2.0 − 1) × 0.5 = 1.5
        assertEquals(300L, RsvpTimeline.delayMsFor(sentence, 300, RsvpTimeline.PauseSetting.LIGHT))
        assertEquals(400L, RsvpTimeline.delayMsFor(sentence, 300, RsvpTimeline.PauseSetting.NORMAL))
        // Strong = 1 + (2.0 − 1) × 1.5 = 2.5
        assertEquals(500L, RsvpTimeline.delayMsFor(sentence, 300, RsvpTimeline.PauseSetting.STRONG))
        // The off switch also silences paragraph pauses.
        assertEquals(
            200L,
            RsvpTimeline.delayMsFor(sentence, 300, RsvpTimeline.PauseSetting.OFF, paragraphEnd = true),
        )
    }

    @Test
    fun `stored pause setting parses to the typed enum with NORMAL as the fallback`() {
        // RP-050: the DataStore holds the spec's "Off/Light/Normal/Strong" as a
        // string; playback must receive the typed value, never a guess.
        assertEquals(RsvpTimeline.PauseSetting.OFF, RsvpTimeline.PauseSetting.from("OFF"))
        assertEquals(RsvpTimeline.PauseSetting.LIGHT, RsvpTimeline.PauseSetting.from("light"))
        assertEquals(RsvpTimeline.PauseSetting.NORMAL, RsvpTimeline.PauseSetting.from("NORMAL"))
        assertEquals(RsvpTimeline.PauseSetting.STRONG, RsvpTimeline.PauseSetting.from("STRONG"))
        // "NONE" is the legacy PauseLevel spelling of "no pauses" (SpeedTiming).
        assertEquals(RsvpTimeline.PauseSetting.OFF, RsvpTimeline.PauseSetting.from("NONE"))
        // Anything else — legacy SHORT/LONG, a null key, garbage — keeps the
        // spec default instead of silently muting or amplifying the pauses.
        assertEquals(RsvpTimeline.PauseSetting.NORMAL, RsvpTimeline.PauseSetting.from("SHORT"))
        assertEquals(RsvpTimeline.PauseSetting.NORMAL, RsvpTimeline.PauseSetting.from("LONG"))
        assertEquals(RsvpTimeline.PauseSetting.NORMAL, RsvpTimeline.PauseSetting.from(null))
        assertEquals(RsvpTimeline.PauseSetting.NORMAL, RsvpTimeline.PauseSetting.from("garbage"))
    }

    @Test
    fun `chunk delay scales the base with the word count`() {
        val chunk = listOf("incomparable", "matters")
        // base = 60000/250 × 2 = 480, longest word 12 → ×1.2, last token has no mark.
        assertEquals(576L, RsvpTimeline.chunkDelayMs(chunk, 250))
        // Punctuation comes from the chunk's LAST token (250 wpm base×2 = 480 ×2.0).
        assertEquals(
            960L,
            RsvpTimeline.chunkDelayMs(listOf("word", "word."), 250),
        )
        assertEquals(0L, RsvpTimeline.chunkDelayMs(emptyList(), 250))
        // A one-token chunk is exactly the single-token delay.
        assertEquals(
            RsvpTimeline.delayMsFor("word.", 300),
            RsvpTimeline.chunkDelayMs(listOf("word."), 300),
        )
    }

    @Test
    fun `sentence enders pause in proportion to the base`() {
        val plain = RsvpTimeline.delayMsFor("word", 300)
        assertEquals(plain * 2, RsvpTimeline.delayMsFor("word.", 300))
        // §6.1 clamps the whole product: the pause shrinks with the base at high
        // WPM and the floor of 30 ms keeps a token visible.
        val fast = RsvpTimeline.delayMsFor("word.", RsvpTimeline.MAX_WPM)
        assertTrue(fast > RsvpTimeline.MIN_DELAY_MS)
        assertTrue(fast > RsvpTimeline.delayMsFor("word", RsvpTimeline.MAX_WPM))
    }

    @Test
    fun `clause enders pause by 1_4 of the base`() {
        assertEquals(280L, RsvpTimeline.delayMsFor("word,", 300))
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
        // 16 word chars ×1.36 · digits ×1.5 · sentence ×2.0 at 50 wpm → ≫ 2500.
        assertEquals(
            RsvpTimeline.MAX_DELAY_MS,
            RsvpTimeline.delayMsFor("abcdefgh12345678.", RsvpTimeline.MIN_WPM),
        )
    }

    @Test
    fun `punctuation scales with the base and the whole product is clamped`() {
        // §6.1 is explicit: every factor multiplies `base`, then the PRODUCT is
        // clamped to [30, 2500] — so a punctuation pause naturally shrinks as the
        // base shrinks, and the 30 ms floor keeps a token on screen.
        val slowSentence = RsvpTimeline.delayMsFor("end.", 100)
        val fastSentence = RsvpTimeline.delayMsFor("end.", 3000)
        assertTrue(slowSentence > fastSentence)
        assertTrue(slowSentence > RsvpTimeline.delayMsFor("end", 100))
        assertTrue(fastSentence >= RsvpTimeline.MIN_DELAY_MS)
        // At 3000 wpm the base is 20 ms and the ×2.0 sentence factor yields 40 ms.
        assertEquals(40L, fastSentence)
    }

    @Test
    fun `orp index follows the spec bucket table`() {
        // len ≤1 → 0; 2–5 → 1; 6–9 → 2; 10–13 → 3; else 4 (BUILD_PLAN §6.1).
        val table = mapOf(
            1 to 0,
            2 to 1,
            5 to 1,
            6 to 2,
            9 to 2,
            10 to 3,
            13 to 3,
            14 to 4,
            40 to 4,
        )
        for ((length, expected) in table) {
            assertEquals("bucket for len=$length", expected, RsvpTimeline.orpIndex("a".repeat(length)))
        }
    }

    @Test
    fun `orp index counts letters only so punctuation never shifts the guide`() {
        assertEquals("brackets add no length", 2, RsvpTimeline.orpIndex("(word)"))
        assertEquals("quotes add no length", 2, RsvpTimeline.orpIndex("\"cat\""))
        assertEquals("a trailing full stop is not a letter", 2, RsvpTimeline.orpIndex("reading."))
    }

    @Test
    fun `orp index points near the middle letter`() {
        assertEquals(1, RsvpTimeline.orpIndex("cat")) // len 3 → bucket 1
        assertEquals(1, RsvpTimeline.orpIndex("horse")) // len 5 → bucket 1 (the old test asserted 2)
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
        assertEquals(
            listOf(1_000L, 1_100L, 1_300L, 1_600L),
            RsvpTimeline.deadlineSchedule(delays, start),
        )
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
    fun `readability presets pair a speed with its words-per-chunk (F11_1)`() {
        // F11.1: Beginner 1 word 200-350 WPM, Intermediate 2 words 350-500,
        // Advanced 3 words 500-1000, Expert 5 words 1000+.
        assertEquals(listOf(1, 2, 3, 5), RsvpTimeline.Preset.entries.map { it.grouping })
        assertTrue(
            "Beginner stays in 200-350 WPM",
            RsvpTimeline.Preset.BEGINNER.wpm in 200..350,
        )
        assertTrue(
            "Intermediate stays in 350-500 WPM",
            RsvpTimeline.Preset.INTERMEDIATE.wpm in 350..500,
        )
        assertTrue(
            "Advanced stays in 500-1000 WPM",
            RsvpTimeline.Preset.ADVANCED.wpm in 500..1000,
        )
        assertTrue(
            "Expert is 1000 WPM or more",
            RsvpTimeline.Preset.EXPERT.wpm >= 1000,
        )
    }

    @Test
    fun `every preset is a usable control value`() {
        RsvpTimeline.Preset.entries.forEach { preset ->
            assertTrue(
                "${preset.name} must clamp inside the 50-3000 WPM range",
                preset.wpm in RsvpTimeline.MIN_WPM..RsvpTimeline.MAX_WPM,
            )
            assertEquals(
                "${preset.name} grouping must survive the 1-5 chunk clamp",
                preset.grouping,
                RsvpTimeline.chunkSize(preset.grouping),
            )
        }
        RsvpTimeline.WpmPreset.entries.forEach { preset ->
            assertTrue(
                "${preset.name} must clamp inside the 50-3000 WPM range",
                preset.wpm in RsvpTimeline.MIN_WPM..RsvpTimeline.MAX_WPM,
            )
        }
    }

    @Test
    fun `wpm control presets are the spec list (F11_Controls)`() {
        assertEquals(
            listOf(150, 250, 350, 500, 750, 1000, 1500),
            RsvpTimeline.WpmPreset.entries.map { it.wpm },
        )
    }

    private companion object {
        const val EPSILON = 0.0001f
    }
}

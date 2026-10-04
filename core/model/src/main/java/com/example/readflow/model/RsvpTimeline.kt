package com.example.readflow.model

import kotlin.math.max
import kotlin.math.roundToLong

/**
 * RSVP timing engine (spec F11, §6.1) — pure Kotlin, test-first.
 *
 * §6.1 mandates an elapsed-realtime deadline scheduler: the display loop asks
 * this engine "how long does the token at the cursor stay up?" and compares a
 * monotonic clock against an absolute deadline. No `delay()` accumulation is
 * possible, so per-token drift cannot compound (acceptance: < 5 %/5 min).
 */
object RsvpTimeline {

    /** Spec F11 Controls: 50–3000 WPM (the old 1000 cap was a spec violation). */
    const val MIN_WPM = 50
    const val MAX_WPM = 3000
    const val DEFAULT_WPM = 250

    /** §6.1 delay clamp: no token is shorter / longer than this on screen. */
    const val MIN_DELAY_MS = 30L
    const val MAX_DELAY_MS = 2500L

    /**
     * A§6.1 punctuation-pause strength — the exposed setting
     * "Punctuation pauses: Off / Light / Normal / Strong".
     */
    enum class PauseSetting {
        OFF, LIGHT, NORMAL, STRONG;

        companion object {
            /**
             * RP-050: the strength is *stored* as a string (DataStore key
             * `speed_punctuation_pauses`, and backups may carry any spelling),
             * so this is where it becomes typed before playback uses it.
             * Case-insensitive and locale-invariant; `NONE` is the legacy
             * [SpeedTiming.PauseLevel] word for "no pauses" and maps to [OFF].
             * Everything else — null, blank, legacy SHORT/LONG, garbage —
             * returns [NORMAL], the spec default, so a bad value can never
             * silently mute or amplify the pauses.
             */
            fun from(raw: String?): PauseSetting = when (raw?.trim()?.uppercase()) {
                "OFF", "NONE" -> OFF
                "LIGHT" -> LIGHT
                "NORMAL" -> NORMAL
                "STRONG" -> STRONG
                else -> NORMAL
            }
        }
    }

    /** §6.1 factors (named, rule 13): `, ; :` · `. ! ? …` · paragraph · quote/paren. */
    const val PUNCT_CLAUSE_FACTOR = 1.4f
    const val PUNCT_SENTENCE_FACTOR = 2.0f
    const val PUNCT_PARAGRAPH_FACTOR = 2.8f
    const val PUNCT_QUOTE_PAREN_FACTOR = 1.15f

    /** §6.1 Light = half the deviation from 1.0; Strong = 1.5× it (ADR-006). */
    const val LIGHT_PAUSE_SHARE = 0.5f
    const val STRONG_PAUSE_GAIN = 1.5f

    /** §6.1 long-word compensation: `1 + 0.04 × max(0, len − 7)`, capped ×1.6. */
    const val LONG_WORD_BASE_CHARS = 7
    const val LONG_WORD_SLOPE = 0.04f
    const val LONG_WORD_FACTOR_CAP = 1.6f

    /** §6.1 number/URL factor. */
    const val NUMBER_FACTOR = 1.5f

    /**
     * F11.1 readability presets — a preset is **(speed, words per display
     * chunk)**, never a speed alone:
     * Beginner 1 word 200–350 WPM · Intermediate 2 words 350–500 ·
     * Advanced 3 words 500–1000 · Expert 5 words 1000+.
     *
     * [grouping] is F11.1's "grouping 1/2/3/5 words" (1–5), the same value the
     * grouping selector writes, so applying a preset sets both halves of the
     * pair in one call.
     */
    enum class Preset(val wpm: Int, val grouping: Int) {
        BEGINNER(300, 1),
        INTERMEDIATE(450, 2),
        ADVANCED(650, 3),

        /** 1000+ band — open-ended, so the preset sits at 1100 WPM. */
        EXPERT(1100, 5),
    }

    /**
     * F11 Controls: the plain speed steps listed by the spec for the WPM
     * control — 150 / 250 / 350 / 500 / 750 / 1000 / 1500, all inside the
     * 50–3000 range. They set speed only; grouping stays whatever the user
     * chose (F11.1 owns it).
     */
    enum class WpmPreset(val wpm: Int) {
        WPM_150(150),
        WPM_250(250),
        WPM_350(350),
        WPM_500(500),
        WPM_750(750),
        WPM_1000(1000),
        WPM_1500(1500),
    }

    /** Warm-up ramp (F11 Controls): start at [START_FRACTION] and reach full WPM over the window. */
    const val WARMUP_START_FRACTION = 0.7f
    const val WARMUP_DURATION_MS = 30_000L

    private const val BASE_WORD_MS_PER_MINUTE = 60_000.0
    private const val URL_MARK = "://"

    fun clampWpm(wpm: Int): Int = wpm.coerceIn(MIN_WPM, MAX_WPM)

    /** §6.1 `base = 60000 / wpm` for one word — before any factor is applied. */
    fun baseDelayMs(wpm: Int): Long = baseMs(wpm).toLong()

    private fun baseMs(wpm: Int): Double = BASE_WORD_MS_PER_MINUTE / clampWpm(wpm)

    /**
     * §6.1 delay for **one** token at [wpm] — the single delay engine for the
     * whole app (RP-035); [SpeedTiming] delegates here.
     *
     * ```
     * base = 60000 / wpm
     * delay = base × longWord × punctuation × number
     * delay = clamp(delay, 30 ms, 2500 ms)
     * ```
     * The warm-up ramp is applied by passing [warmupWpm] as [wpm] — starting at
     * 70 % of target is exactly `base × (1/0.7 → 1)` over 30 s.
     *
     * @param pauseSetting §6.1 "Off/Light/Normal/Strong" compression of the
     * punctuation factor (normal = the spec values verbatim).
     * @param paragraphEnd when the token closes a paragraph, its pause wins
     * over the trailing-mark factor (§6.1: paragraph end ×2.8).
     */
    fun delayMsFor(
        token: String,
        wpm: Int,
        pauseSetting: PauseSetting = PauseSetting.NORMAL,
        paragraphEnd: Boolean = false,
    ): Long {
        val trimmed = token.trim()
        val delay = baseMs(wpm) *
            longWordFactor(countWordChars(trimmed)) *
            punctuationFactor(trimmed, paragraphEnd, pauseSetting) *
            numberFactor(trimmed)
        return delay.roundToLong().coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
    }

    /**
     * §6.1 delay for a **display chunk** of [tokens] shown as one step: the base
     * scales with the word count, the long-word and number factors look at the
     * whole chunk, and the punctuation factor comes from its last token (the one
     * that carries the boundary mark). Empty chunks have no display step.
     */
    fun chunkDelayMs(
        tokens: List<String>,
        wpm: Int,
        pauseSetting: PauseSetting = PauseSetting.NORMAL,
        paragraphEnd: Boolean = false,
    ): Long {
        if (tokens.isEmpty()) return 0L
        val trimmed = tokens.map { it.trim() }
        val longest = trimmed.maxOf { countWordChars(it) }
        val delay = baseMs(wpm) * tokens.size *
            longWordFactor(longest) *
            punctuationFactor(trimmed.last(), paragraphEnd, pauseSetting) *
            numberFactor(trimmed.joinToString(" "))
        return delay.roundToLong().coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
    }

    /** §6.1 `1 + 0.04 × max(0, longestWordLen − 7)`, capped at ×1.6. */
    fun longWordFactor(longestWordLen: Int): Float {
        val growth = LONG_WORD_SLOPE.toDouble() * (longestWordLen - LONG_WORD_BASE_CHARS).coerceAtLeast(0)
        return (1.0 + growth).coerceAtMost(LONG_WORD_FACTOR_CAP.toDouble()).toFloat()
    }

    /** §6.1 `numberFactor` — digits anywhere, or a URL (`://`), scale by ×1.5. */
    fun numberFactor(text: String): Float =
        if (text.any { it.isDigit() } || text.contains(URL_MARK)) NUMBER_FACTOR else 1f

    /**
     * §6.1 `punctuationFactor`, compressed by [pauseSetting]. `…` counts as a
     * sentence end; an em/en dash is grouped with the clause marks.
     */
    fun punctuationFactor(
        token: String,
        paragraphEnd: Boolean,
        pauseSetting: PauseSetting,
    ): Float {
        if (pauseSetting == PauseSetting.OFF) return 1f
        val raw = when {
            paragraphEnd -> PUNCT_PARAGRAPH_FACTOR
            else -> when (token.lastOrNull()) {
                ',', ';', ':', '—', '–' -> PUNCT_CLAUSE_FACTOR
                '.', '!', '?', '…' -> PUNCT_SENTENCE_FACTOR
                '"', '\'', '(', ')', '“', '”', '‘', '’' -> PUNCT_QUOTE_PAREN_FACTOR
                else -> 1f
            }
        }
        return when (pauseSetting) {
            PauseSetting.OFF -> 1f // unreachable — guarded above, kept exhaustive
            PauseSetting.LIGHT -> 1f + (raw - 1f) * LIGHT_PAUSE_SHARE
            PauseSetting.NORMAL -> raw
            PauseSetting.STRONG -> 1f + (raw - 1f) * STRONG_PAUSE_GAIN
        }
    }

    /** Letters and digits only — punctuation around a word never lengthens it. */
    private fun countWordChars(token: String): Int = token.count { it.isLetterOrDigit() }

    /**
     * Optimal recognition point (F11.1 / §6.1): the letter on the fixed centre
     * guide. The bucket is picked from the **letter count** — leading/trailing
     * punctuation never lengthens a word — and the result is the position of
     * that letter inside the token as displayed, which is what the guide
     * emphasises (`len ≤1 → 0; 2–5 → 1; 6–9 → 2; 10–13 → 3; else 4`).
     */
    fun orpIndex(token: String): Int {
        val letters = token.mapIndexedNotNull { i, c -> if (c.isLetterOrDigit()) i else null }
        if (letters.isEmpty()) return 0
        val bucket = when (letters.size) {
            in 0..ORP_BUCKET_ONE_MAX -> 0
            in (ORP_BUCKET_ONE_MAX + 1)..ORP_BUCKET_TWO_MAX -> 1
            in (ORP_BUCKET_TWO_MAX + 1)..ORP_BUCKET_THREE_MAX -> 2
            in (ORP_BUCKET_THREE_MAX + 1)..ORP_BUCKET_FOUR_MAX -> 3
            else -> 4
        }
        return letters[bucket]
    }

    /** §6.1 ORP bucket upper bounds, in letters (rule 13: named, not literal). */
    const val ORP_BUCKET_ONE_MAX = 1
    const val ORP_BUCKET_TWO_MAX = 5
    const val ORP_BUCKET_THREE_MAX = 9
    const val ORP_BUCKET_FOUR_MAX = 13

    /** Warm-up WPM at [elapsedMs] into a session: ramps 70 % → 100 % over 30 s. */
    fun warmupWpm(targetWpm: Int, elapsedMs: Long): Int {
        if (elapsedMs >= WARMUP_DURATION_MS) return clampWpm(targetWpm)
        val fraction = WARMUP_START_FRACTION +
            (1f - WARMUP_START_FRACTION) * (elapsedMs.toFloat() / WARMUP_DURATION_MS)
        return clampWpm((targetWpm * fraction).toInt().coerceAtLeast(MIN_WPM))
    }

    /** Deadline schedule for a whole window — feeds unit tests and the UI scrubber. */
    fun schedule(tokens: List<String>, wpm: Int): List<Long> =
        tokens.map { delayMsFor(it, wpm) }

    /** Chunk size for dynamic grouping (F11.2): 1–5 tokens per display step. */
    fun chunkSize(grouping: Int): Int = grouping.coerceIn(1, 5)

    /**
     * §6.1 absolute display deadlines for a whole window, in **one pass**
     * (RP-060). `deadline[i] = sessionStartMs + Σ delays[0 until i]`: token 0
     * is due at the session start, every later token at a pure sum of the
     * delays before it — measured latency never enters the schedule, so drift
     * cannot accumulate (acceptance: < 5 % / 5 min).
     *
     * Returns `delays.size + 1` values — one per token plus the moment the
     * window ends — the same answers the old per-index helper gave, computed
     * once instead of re-summing the prefix on every query (O(n²) over a
     * window).
     *
     * The playback loop does not call this: it keeps its own running total
     * (`anchorMs + scheduledMs` in `SpeedViewModel.startPlayback`). This is
     * the pure form of that same rule — tests prove the arithmetic without
     * driving the real monotonic clock.
     */
    fun deadlineSchedule(tokenDelaysMs: List<Long>, sessionStartMs: Long): List<Long> {
        val deadlines = ArrayList<Long>(tokenDelaysMs.size + 1)
        var elapsedMs = 0L
        deadlines += sessionStartMs + elapsedMs
        for (delayMs in tokenDelaysMs) {
            elapsedMs += delayMs
            deadlines += sessionStartMs + elapsedMs
        }
        return deadlines
    }

    /** Effective reading speed honesty check (F11 Training). */
    fun effectiveWpm(rawWpm: Int, comprehensionPercent: Int): Int =
        (rawWpm * comprehensionPercent.coerceIn(0, 100) / 100f).toInt().coerceAtLeast(0)

    /** Notice threshold above which honesty prompts appear (F11 Training ~900). */
    const val COMPREHENSION_NOTICE_WPM = 900
}

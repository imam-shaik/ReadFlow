package com.example.readflow.model

import kotlin.math.max

/**
 * RSVP timing engine (spec F11, §6.1) — pure Kotlin, test-first.
 *
 * §6.1 mandates an elapsed-realtime deadline scheduler: the display loop asks
 * this engine "how long does the token at the cursor stay up?" and compares a
 * monotonic clock against an absolute deadline. No `delay()` accumulation is
 * possible, so per-token drift cannot compound (acceptance: < 5 %/5 min).
 */
object RsvpTimeline {

    /** Spec F11.2 range is 50–3000 WPM (the old 1000 cap was a spec violation). */
    const val MIN_WPM = 50
    const val MAX_WPM = 3000
    const val DEFAULT_WPM = 250

    /** §6.1 delay clamp: no token is shorter / longer than this on screen. */
    const val MIN_DELAY_MS = 30L
    const val MAX_DELAY_MS = 2500L

    /** Tiered presets (F11.2) shown as chips in the speed screen. */
    enum class Preset(val wpm: Int) { BEGINNER(300), INTERMEDIATE(450), ADVANCED(650), EXPERT(900) }

    /** Warm-up ramp (F11.5): start at [START_FRACTION] and reach full WPM over the window. */
    const val WARMUP_START_FRACTION = 0.7f
    const val WARMUP_DURATION_MS = 30_000L

    private const val BASE_WORD_MS_PER_MINUTE = 60_000.0
    private const val LONG_WORD_THRESHOLD_CHARS = 8
    private const val LONG_WORD_FACTOR = 1.3f
    private const val NUMBER_FACTOR = 1.6f
    private const val LONG_PAUSE_MS = 350L
    private const val SHORT_PAUSE_MS = 120L
    private const val SENTENCE_ENDERS = ".!?;:"
    private const val CLAUSE_ENDERS = ",)—”'"

    fun clampWpm(wpm: Int): Int = wpm.coerceIn(MIN_WPM, MAX_WPM)

    /**
     * Display delay for one token at [wpm] (§6.1 formula):
     * base × long-word × number, plus a punctuation pause, clamped to
     * [MIN_DELAY_MS]–[MAX_DELAY_MS]. Higher WPM can no longer *shorten* the
     * punctuation pause below its fixed value (the old multiplicative pause
     * collapsed at high WPM).
     */
    fun delayMsFor(token: String, wpm: Int): Long {
        val safeWpm = clampWpm(wpm)
        val base = BASE_WORD_MS_PER_MINUTE / safeWpm
        var factor = 1f
        val trimmed = token.trim()
        val letters = trimmed.count { it.isLetterOrDigit() }
        if (letters >= LONG_WORD_THRESHOLD_CHARS) factor *= LONG_WORD_FACTOR
        if (letters > 0 && trimmed.any { it.isDigit() }) factor *= NUMBER_FACTOR
        val scaled = base * factor + pauseMsFor(trimmed)
        return scaled.toLong().coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
    }

    private fun pauseMsFor(token: String): Long = when (val last = token.lastOrNull()) {
        null -> 0L
        in SENTENCE_ENDERS -> LONG_PAUSE_MS
        in CLAUSE_ENDERS -> SHORT_PAUSE_MS
        '…' -> LONG_PAUSE_MS
        '—' -> SHORT_PAUSE_MS
        else -> 0L
    }

    /**
     * Optimal recognition point (F11.3): index into the token whose letter is
     * rendered emphasised on the fixed centre guide.
     */
    fun orpIndex(token: String): Int {
        val letters = token.mapIndexedNotNull { i, c -> if (c.isLetterOrDigit()) i else null }
        if (letters.isEmpty()) return 0
        val middle = letters[letters.size / 2]
        return middle
    }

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

    /** Chunk size for dynamic grouping (F11.4): 1–5 tokens per display step. */
    fun chunkSize(grouping: Int): Int = grouping.coerceIn(1, 5)

    /**
     * Drift-free next deadline: the loop calls this with the schedule position
     * and the session start time, and shows each token until
     * `startNanos + elapsedBefore(token) + delay(token)`. Sum only — never
     * accumulate measured latencies.
     */
    fun deadlineMs(tokenDelaysMs: List<Long>, upToIndex: Int, sessionStartMs: Long): Long {
        val elapsed = tokenDelaysMs.take(max(0, upToIndex)).sum()
        return sessionStartMs + elapsed
    }

    /** Effective reading speed honesty check (F11.8). */
    fun effectiveWpm(rawWpm: Int, comprehensionPercent: Int): Int =
        (rawWpm * comprehensionPercent.coerceIn(0, 100) / 100f).toInt().coerceAtLeast(0)

    /** Notice threshold above which honesty prompts appear (F11.8 ~900). */
    const val COMPREHENSION_NOTICE_WPM = 900
}

package com.example.readflow.model

/**
 * Pure speed-reading timing (spec F10) — test-first (AGENTS rule 7).
 * Words are played at [wpm] with configurable punctuation pauses (D12).
 */
object SpeedTiming {

    enum class PauseLevel { NONE, SHORT, NORMAL, LONG }

    const val MIN_WPM = 50
    const val MAX_WPM = 1000
    const val DEFAULT_WPM = 250

    /** Multiplier applied to the base per-word delay for trailing punctuation. */
    const val PAUSE_SHORT_FACTOR = 1.5f
    const val PAUSE_NORMAL_FACTOR = 2.0f
    const val PAUSE_LONG_FACTOR = 3.0f

    fun clampWpm(wpm: Int): Int = wpm.coerceIn(MIN_WPM, MAX_WPM)

    /** Base milliseconds one word stays on screen at [wpm]. */
    fun baseDelayMs(wpm: Int): Long = (60_000.0 / clampWpm(wpm)).toLong()

    fun pauseLevelFor(word: String, level: PauseLevel = PauseLevel.NORMAL): PauseLevel {
        if (level == PauseLevel.NONE) return PauseLevel.NONE
        val trimmed = word.trimEnd()
        return when {
            trimmed.endsWith("…") || trimmed.endsWith("—") -> PauseLevel.LONG
            trimmed.endsWith('.') || trimmed.endsWith('!') || trimmed.endsWith('?') ||
                trimmed.endsWith(':') || trimmed.endsWith(';') -> PauseLevel.LONG
            trimmed.endsWith(',') || trimmed.endsWith(')') || trimmed.endsWith('”') ->
                PauseLevel.SHORT
            else -> PauseLevel.NONE
        }
    }

    fun delayMsFor(word: String, wpm: Int, pauses: PauseLevel): Long {
        val base = baseDelayMs(wpm)
        return when (pauseLevelFor(word, pauses)) {
            PauseLevel.SHORT -> (base * PAUSE_SHORT_FACTOR).toLong()
            PauseLevel.NORMAL -> (base * PAUSE_NORMAL_FACTOR).toLong()
            PauseLevel.LONG -> (base * PAUSE_LONG_FACTOR).toLong()
            PauseLevel.NONE -> base
        }
    }

    /** Split text into display tokens (whitespace tokens), preserving order. */
    fun tokenize(text: String): List<String> = text.split(Regex("\\s+"))
        .filter { it.isNotBlank() }

    fun expectedDurationMs(words: List<String>, wpm: Int, pauses: PauseLevel): Long =
        words.sumOf { delayMsFor(it, wpm, pauses) }
}

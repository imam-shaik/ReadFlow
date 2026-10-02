package com.example.readflow.model

/**
 * Speed-reading tokenisation (spec F11, §6.1) — test-first (AGENTS rule 7).
 * Sentence / paragraph / clause detection feeds RSVP windows; delays live in
 * [RsvpTimeline] (deadline scheduling — no `delay()` accumulation, §6.1).
 */
object SpeedTiming {

    /**
     * Per-token punctuation classification (§6.1) — how strongly a token's
     * trailing mark wants to pause. Playback strength is a separate, global
     * concern: [RsvpTimeline.PauseSetting].
     */
    enum class PauseLevel { NONE, SHORT, NORMAL, LONG }

    /** Spec F11.2: 50–3000 WPM (was capped at 1000 — spec violation, fixed WS-12.2). */
    const val MIN_WPM = 50
    const val MAX_WPM = 3000
    const val DEFAULT_WPM = 250

    fun clampWpm(wpm: Int): Int = wpm.coerceIn(MIN_WPM, MAX_WPM)

    /** Base milliseconds one word stays on screen at [wpm] (§6.1). */
    fun baseDelayMs(wpm: Int): Long = RsvpTimeline.baseDelayMs(wpm)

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

    /**
     * RP-035: delegates to the single §6.1 engine. [pauses] is the *off switch*
     * for punctuation pauses — [PauseLevel.NONE] maps to
     * [RsvpTimeline.PauseSetting.OFF], anything else to the spec's NORMAL
     * factors. There is exactly one delay formula in the app.
     */
    fun delayMsFor(word: String, wpm: Int, pauses: PauseLevel): Long =
        RsvpTimeline.delayMsFor(
            token = word,
            wpm = wpm,
            pauseSetting = if (pauses == PauseLevel.NONE) {
                RsvpTimeline.PauseSetting.OFF
            } else {
                RsvpTimeline.PauseSetting.NORMAL
            },
        )

    /** Split text into display tokens (whitespace tokens), preserving order. */
    fun tokenize(text: String): List<String> = text.split(Regex("\\s+"))
        .filter { it.isNotBlank() }

    fun expectedDurationMs(words: List<String>, wpm: Int, pauses: PauseLevel): Long =
        words.sumOf { delayMsFor(it, wpm, pauses) }

    // ---------------------------------------------------------------------
    // F11/§6.1 token structure: sentences and paragraphs
    // ---------------------------------------------------------------------

    /** A tagged token so playback can stop at sentence / paragraph boundaries. */
    enum class Boundary { NONE, CLAUSE, SENTENCE, PARAGRAPH }

    data class Token(
        val text: String,
        /** Raw whitespace index in the source window — lets the UI map back to positions. */
        val index: Int,
        val endsSentence: Boolean,
        val endsParagraph: Boolean,
    ) {
        val boundary: Boundary
            get() = when {
                endsParagraph -> Boundary.PARAGRAPH
                endsSentence -> Boundary.SENTENCE
                else -> Boundary.NONE
            }
    }

    private val CLAUSE_CHARS = charArrayOf(',', ';', ':', ')', '—', '”')
    private val SENTENCE_CHARS = charArrayOf('.', '!', '?', '…')

    /**
     * Tokenises with structure: each token knows whether it ends a sentence or
     * a paragraph. A blank line (two or more newlines) ends a paragraph.
     */
    fun tokenizeStructured(text: String): List<Token> {
        if (text.isBlank()) return emptyList()
        val tokens = mutableListOf<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isWhitespace()) i++
            val word = text.substring(start, i)
            // Peek the whitespace that follows: a blank line (>= 2 newlines)
            // means THIS token ends its paragraph.
            var j = i
            var newlines = 0
            while (j < n && text[j].isWhitespace()) {
                if (text[j] == '\n') newlines++
                j++
            }
            tokens += Token(
                text = word,
                index = tokens.size,
                endsSentence = SENTENCE_CHARS.any { word.endsWith(it) },
                endsParagraph = newlines >= PARAGRAPH_NEWLINES,
            )
        }
        return tokens
    }

    /**
     * Groups structured tokens into display chunks of [grouping] tokens that
     * never straddle a sentence boundary (F11.4 dynamic chunking).
     */
    fun groupTokens(tokens: List<Token>, grouping: Int): List<List<Token>> {
        val size = grouping.coerceIn(MIN_GROUPING, MAX_GROUPING)
        if (tokens.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Token>>()
        var current = mutableListOf<Token>()
        for (token in tokens) {
            current += token
            if (current.size >= size || token.endsSentence || token.endsParagraph) {
                groups += current
                current = mutableListOf()
            }
        }
        if (current.isNotEmpty()) groups += current
        return groups
    }

    /** Look backwards over structured tokens for the sentence containing [fromTokenIndex]. */
    fun sentenceStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        var i = fromTokenIndex.coerceIn(0, tokens.lastIndex.coerceAtLeast(0))
        while (i > 0 && !tokens[i - 1].endsSentence && !tokens[i - 1].endsParagraph) i--
        return i
    }

    const val MIN_GROUPING = 1
    const val MAX_GROUPING = 5
    const val PARAGRAPH_NEWLINES = 2
}

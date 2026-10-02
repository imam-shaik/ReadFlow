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

    // ---------------------------------------------------------------------
    // RP-040: F11 timeline controls — countdown, sentence/paragraph step and
    // the context-reveal window. Pure so RP-111/112/113 only wire them up.
    // ---------------------------------------------------------------------

    /** 3-2-1 countdown ticks before playback starts (F11 controls). */
    const val COUNTDOWN_TICKS = 3

    /** One countdown tick (rule 13: named, never a literal in call sites). */
    const val COUNTDOWN_TICK_MS = 1_000L

    /** Total countdown time — the UI budget for the 3-2-1 overlay. */
    const val COUNTDOWN_TOTAL_MS = COUNTDOWN_TICKS * COUNTDOWN_TICK_MS

    /**
     * Number still to count at [elapsedMs] into the countdown: 3 → 2 → 1 → 0,
     * where 0 means "go". [tickMs] ≤ 0 cannot divide, and time before the
     * countdown starts is clamped back to the first tick.
     */
    fun countdownTick(elapsedMs: Long, tickMs: Long = COUNTDOWN_TICK_MS): Int {
        if (tickMs <= 0) return 0
        val step = (elapsedMs.coerceAtLeast(0L) / tickMs).coerceAtMost(COUNTDOWN_TICKS.toLong())
        return (COUNTDOWN_TICKS - step).toInt()
    }

    /** True when [i] is the first token of a sentence (start of window counts). */
    private fun startsSentence(tokens: List<Token>, i: Int): Boolean =
        i == 0 || tokens[i - 1].endsSentence || tokens[i - 1].endsParagraph

    /** Exclusive end of the sentence holding [fromTokenIndex] (`tokens.size` when unterminated). */
    private fun sentenceEndExclusive(tokens: List<Token>, fromTokenIndex: Int): Int {
        var i = fromTokenIndex.coerceIn(0, tokens.size)
        while (i < tokens.size && !tokens[i].endsSentence && !tokens[i].endsParagraph) i++
        return if (i < tokens.size) i + 1 else tokens.size
    }

    /**
     * ⏮ First token of the sentence before the one holding [fromTokenIndex];
     * 0 at the start of the window (stepping back never leaves the text).
     */
    fun previousSentenceStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        val current = sentenceStartIndex(tokens, fromTokenIndex)
        if (current <= 0) return 0
        return sentenceStartIndex(tokens, current - 1)
    }

    /**
     * ⏭ First token of the next sentence after the one holding [fromTokenIndex];
     * [tokens.size] when there is none (callers clamp before displaying).
     */
    fun nextSentenceStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        if (tokens.isEmpty()) return 0
        var i = sentenceStartIndex(tokens, fromTokenIndex) + 1
        while (i < tokens.size && !startsSentence(tokens, i)) i++
        return i.coerceAtMost(tokens.size)
    }

    /** First token of the paragraph holding [fromTokenIndex] (blank-line bounded). */
    fun paragraphStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        if (tokens.isEmpty()) return 0
        var i = fromTokenIndex.coerceIn(0, tokens.lastIndex)
        while (i > 0 && !tokens[i - 1].endsParagraph) i--
        return i
    }

    /** First token of the next paragraph; [tokens.size] when there is none. */
    fun nextParagraphStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        if (tokens.isEmpty()) return 0
        var i = paragraphStartIndex(tokens, fromTokenIndex)
        while (i < tokens.size && !tokens[i].endsParagraph) i++
        return if (i >= tokens.size) tokens.size else i + 1
    }

    /**
     * Context reveal (F11): the sentence holding [fromTokenIndex] expanded by
     * [sentencesEachSide] sentences on both sides — enough to re-enter the text
     * after a pause without dumping the whole window. Never leaves the window.
     */
    fun contextWindow(
        tokens: List<Token>,
        fromTokenIndex: Int,
        sentencesEachSide: Int = CONTEXT_SENTENCES_EACH_SIDE,
    ): List<Token> {
        if (tokens.isEmpty()) return emptyList()
        val expand = sentencesEachSide.coerceAtLeast(0)
        var start = sentenceStartIndex(tokens, fromTokenIndex)
        repeat(expand) {
            if (start > 0) start = previousSentenceStartIndex(tokens, start)
        }
        var end = sentenceEndExclusive(tokens, fromTokenIndex)
        repeat(expand) {
            if (end < tokens.size) end = sentenceEndExclusive(tokens, end)
        }
        if (start >= end) return emptyList()
        return tokens.subList(start, end)
    }

    /** Sentences shown on each side of the current one in a context reveal. */
    const val CONTEXT_SENTENCES_EACH_SIDE = 1

    const val MIN_GROUPING = 1
    const val MAX_GROUPING = 5
    const val PARAGRAPH_NEWLINES = 2
}

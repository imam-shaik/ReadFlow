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

    /** Spec F11 Controls: 50–3000 WPM (was capped at 1000 — spec violation, fixed WS-12.2). */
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

    /** Split text into display tokens, preserving order. */
    fun tokenize(text: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isTokenSeparator()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isTokenSeparator()) i++
            out += text.substring(start, i)
        }
        return out
    }

    /**
     * RP-041: every Unicode space — Java's `isWhitespace` deliberately says no
     * to NBSP (U+00A0), figure space (U+2007) and friends, so a document
     * containing them glued two "words" into one token.
     */
    private fun Char.isTokenSeparator(): Boolean =
        isWhitespace() || Character.isSpaceChar(this)

    fun expectedDurationMs(words: List<String>, wpm: Int, pauses: PauseLevel): Long =
        words.sumOf { delayMsFor(it, wpm, pauses) }

    // ---------------------------------------------------------------------
    // F11/§6.1 token structure: sentences and paragraphs
    // ---------------------------------------------------------------------

    /** A tagged token so playback can stop at sentence / paragraph boundaries. */
    enum class Boundary { NONE, CLAUSE, SENTENCE, PARAGRAPH }

    data class Token(
        val text: String,
        /** Ordinal of this token inside the window (0-based). */
        val index: Int,
        val endsSentence: Boolean,
        val endsParagraph: Boolean,
        /** 0-based index of the sentence this token belongs to (RP-041). */
        val sentenceIndex: Int = 0,
        /** Character offset of [text] in the source window — maps back to a locator. */
        val locatorOrOffset: Int = 0,
        /** RP-041: clause punctuation makes the weaker, phrase-level boundary. */
        val endsClause: Boolean = false,
    ) {
        val boundary: Boundary
            get() = when {
                endsParagraph -> Boundary.PARAGRAPH
                endsSentence -> Boundary.SENTENCE
                endsClause -> Boundary.CLAUSE
                else -> Boundary.NONE
            }
    }

    private val CLAUSE_CHARS = charArrayOf(',', ';', ':', ')', '—', '”')
    private val SENTENCE_CHARS = charArrayOf('.', '!', '?', '…')

    /**
     * RP-041: a full stop that belongs to an abbreviation, an initial or a
     * decimal is not a sentence end. Keys are lowercase with the dots removed
     * (`"e.g."` → `eg`), so the comparison is one set lookup.
     */
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "st", "jr", "sr", "vs", "etc",
        "inc", "ltd", "co", "corp", "no", "vol", "fig", "cf", "al", "dept",
        "eg", "ie", "viz", "am", "pm", "est", "approx", "us", "uk", "eu", "un",
    )

    /** Closing marks that can follow the full stop of an abbreviation. */
    private val CLOSERS = charArrayOf('"', '\'', '”', '’', ')', ']', '>')

    /**
     * RP-041: sentence-end test for one token. `!` and `…` always end a
     * sentence; a `.` does not when it closes an abbreviation (`Mr.`), a
     * single-letter initial (`J.`) or — by the same rule — a decimal such as
     * `3.14`, which never reaches this branch because it does not end in a dot.
     * A token of dots alone keeps the old behaviour and counts as an end.
     */
    private fun isSentenceEnd(word: String): Boolean {
        if (!SENTENCE_CHARS.any { word.endsWith(it) }) return false
        if (!word.endsWith('.')) return true
        val core = word
            .trimEnd(*CLOSERS)
            .trimEnd('.')
            .replace(".", "")
            .lowercase()
        if (core.isEmpty()) return true
        if (core.length == 1) return false // single-letter initial
        return core !in ABBREVIATIONS
    }

    private fun isClauseEnd(word: String): Boolean =
        !isSentenceEnd(word) && CLAUSE_CHARS.any { word.endsWith(it) }

    /**
     * Tokenises with structure: each token knows whether it ends a sentence,
     * a clause or a paragraph, which sentence it belongs to and where it sits
     * in the source text. A blank line (two or more newlines) ends a paragraph.
     */
    fun tokenizeStructured(text: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        val n = text.length
        var sentenceIndex = 0
        while (i < n) {
            while (i < n && text[i].isTokenSeparator()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isTokenSeparator()) i++
            val word = text.substring(start, i)
            // Peek the separator that follows: a blank line (>= 2 newlines)
            // means THIS token ends its paragraph.
            var j = i
            var newlines = 0
            while (j < n && text[j].isTokenSeparator()) {
                if (text[j] == '\n') newlines++
                j++
            }
            val endsSentence = isSentenceEnd(word)
            val endsParagraph = newlines >= PARAGRAPH_NEWLINES
            tokens += Token(
                text = word,
                index = tokens.size,
                endsSentence = endsSentence,
                endsParagraph = endsParagraph,
                sentenceIndex = sentenceIndex,
                locatorOrOffset = start,
                endsClause = isClauseEnd(word),
            )
            if (endsSentence || endsParagraph) sentenceIndex++
        }
        return tokens
    }

    /**
     * Groups structured tokens into display chunks of [grouping] tokens that
     * never straddle a sentence **or a clause** (F11.2 dynamic chunking — a
     * chunk is a phrase, so the ideas inside it stay together).
     */
    fun groupTokens(tokens: List<Token>, grouping: Int): List<List<Token>> {
        val size = grouping.coerceIn(MIN_GROUPING, MAX_GROUPING)
        if (tokens.isEmpty()) return emptyList()
        val groups = mutableListOf<List<Token>>()
        var current = mutableListOf<Token>()
        for (token in tokens) {
            current += token
            if (current.size >= size ||
                token.endsSentence ||
                token.endsParagraph ||
                token.endsClause
            ) {
                groups += current
                current = mutableListOf()
            }
        }
        if (current.isNotEmpty()) groups += current
        return groups
    }

    /**
     * [groupTokens] flattened for a playback loop: for every token index, the
     * exclusive end index of the chunk that contains it. Indexing rather than
     * iterating lets a loop resume from any token - the cursor may sit inside
     * a chunk after a manual step - while every chunk it then produces still
     * stops at the same sentence, clause or paragraph (RP-118, F11.2).
     *
     * The table is initialised to [tokens.size] - the safe "runs to the end"
     * answer - and then filled chunk by chunk.
     */
    fun chunkEnds(tokens: List<Token>, grouping: Int): IntArray {
        val ends = IntArray(tokens.size) { tokens.size }
        var start = 0
        for (chunk in groupTokens(tokens, grouping)) {
            val end = minOf(start + chunk.size, tokens.size)
            while (start < end) {
                ends[start] = end
                start++
            }
        }
        return ends
    }

    /** Look backwards over structured tokens for the sentence containing [fromTokenIndex]. */
    fun sentenceStartIndex(tokens: List<Token>, fromTokenIndex: Int): Int {
        if (tokens.isEmpty()) return 0
        val i = fromTokenIndex.coerceIn(0, tokens.lastIndex)
        val target = tokens[i].sentenceIndex
        var j = i
        while (j > 0 && tokens[j - 1].sentenceIndex == target) j--
        return j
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
        i == 0 || tokens[i].sentenceIndex != tokens[i - 1].sentenceIndex

    /** Exclusive end of the sentence holding [fromTokenIndex] (`tokens.size` when unterminated). */
    private fun sentenceEndExclusive(tokens: List<Token>, fromTokenIndex: Int): Int {
        if (tokens.isEmpty()) return 0
        val start = fromTokenIndex.coerceIn(0, tokens.lastIndex)
        val target = tokens[start].sentenceIndex
        var i = start
        while (i < tokens.size && tokens[i].sentenceIndex == target) i++
        return i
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

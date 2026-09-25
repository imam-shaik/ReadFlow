package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WS-12.1: structured tokenisation — sentence / paragraph boundaries + grouping. */
class SpeedTimingStructuredTest {

    @Test
    fun `sentence boundaries detected`() {
        val tokens = SpeedTiming.tokenizeStructured("One two. Three four!")
        assertEquals(listOf(false, true, false, true), tokens.map { it.endsSentence })
    }

    @Test
    fun `clause punctuation is not a sentence boundary`() {
        val tokens = SpeedTiming.tokenizeStructured("One, two; three:")
        assertTrue(tokens.none { it.endsSentence })
    }

    @Test
    fun `blank line marks paragraph end on the previous token`() {
        val tokens = SpeedTiming.tokenizeStructured("First para.\n\nSecond para.")
        assertTrue(tokens[1].endsParagraph) // "para." of first paragraph
        assertTrue(tokens.last().endsSentence)
    }

    @Test
    fun `single newline does not end paragraph`() {
        val tokens = SpeedTiming.tokenizeStructured("Line one\nline two")
        assertTrue(tokens.none { it.endsParagraph })
    }

    @Test
    fun `token indices are sequential`() {
        val tokens = SpeedTiming.tokenizeStructured("a b c")
        assertEquals(listOf(0, 1, 2), tokens.map { it.index })
    }

    @Test
    fun `blank input yields no tokens`() {
        assertTrue(SpeedTiming.tokenizeStructured("   \n  ").isEmpty())
    }

    @Test
    fun `grouping never straddles a sentence`() {
        val tokens = SpeedTiming.tokenizeStructured("One two. Three.")
        val groups = SpeedTiming.groupTokens(tokens, grouping = 3)
        // "One two." must be its own group; "Three." follows
        assertEquals(listOf("One two.", "Three."), groups.map { g -> g.joinToString(" ") { it.text } })
    }

    @Test
    fun `grouping respects chunk size inside a sentence`() {
        val tokens = SpeedTiming.tokenizeStructured("a b c d e f")
        val groups = SpeedTiming.groupTokens(tokens, grouping = 2)
        assertEquals(3, groups.size)
        assertTrue(groups.all { it.size == 2 })
    }

    @Test
    fun `grouping clamps out of range values`() {
        val tokens = SpeedTiming.tokenizeStructured("a b c d e f g")
        // 99 clamps to 5 → 5 + 2
        assertEquals(2, SpeedTiming.groupTokens(tokens, grouping = 99).size)
        // 0 clamps to 1 → one group per token
        assertEquals(7, SpeedTiming.groupTokens(tokens, grouping = 0).size)
    }

    @Test
    fun `sentence start walks back to sentence beginning`() {
        val tokens = SpeedTiming.tokenizeStructured("One two. Three four five.")
        // Sentence 1 = tokens 0..1, sentence 2 = tokens 2..4
        assertEquals(0, SpeedTiming.sentenceStartIndex(tokens, 0))
        assertEquals(0, SpeedTiming.sentenceStartIndex(tokens, 1))
        assertEquals(2, SpeedTiming.sentenceStartIndex(tokens, 3))
        assertEquals(2, SpeedTiming.sentenceStartIndex(tokens, 4))
    }

    @Test
    fun `legacy whitespace tokenizer still matches structured output`() {
        val text = "Hello brave new world. Fees, taxes."
        assertEquals(
            SpeedTiming.tokenize(text),
            SpeedTiming.tokenizeStructured(text).map { it.text },
        )
    }
}

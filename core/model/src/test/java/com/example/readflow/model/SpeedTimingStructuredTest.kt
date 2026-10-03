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

    // ---- RP-041: Unicode whitespace, abbreviations, decimals, live clause ---

    @Test
    fun `unicode spaces split tokens including NBSP`() {
        val nbsp = "one two"
        val ideographic = "one\u3000two"
        val figure = "one two"
        assertEquals(listOf("one", "two"), SpeedTiming.tokenize(nbsp))
        assertEquals(listOf("one", "two"), SpeedTiming.tokenize(ideographic))
        assertEquals(listOf("one", "two"), SpeedTiming.tokenize(figure))
        assertEquals(
            listOf("one", "two"),
            SpeedTiming.tokenizeStructured(nbsp).map { it.text },
        )
        assertEquals(
            SpeedTiming.tokenize(nbsp),
            SpeedTiming.tokenizeStructured(nbsp).map { it.text },
        )
    }


    @Test
    fun `abbreviations do not end a sentence`() {
        val tokens = SpeedTiming.tokenizeStructured("Dr. Smith met Mr. Jones. Then left.")
        assertEquals(
            listOf(false, false, false, false, true, false, true),
            tokens.map { it.endsSentence },
        )
    }

    @Test
    fun `decimals are not sentence ends and stay one token`() {
        val tokens = SpeedTiming.tokenizeStructured("Pi is 3.14 exactly.")
        assertEquals(listOf("Pi", "is", "3.14", "exactly."), tokens.map { it.text })
        assertEquals(listOf(false, false, false, true), tokens.map { it.endsSentence })
    }

    @Test
    fun `clause boundaries are live on the token and in the grouping`() {
        val tokens = SpeedTiming.tokenizeStructured("Apples, bananas; pears.")
        assertEquals(listOf(true, true, false), tokens.map { it.endsClause })
        assertEquals(
            listOf(SpeedTiming.Boundary.CLAUSE, SpeedTiming.Boundary.CLAUSE, SpeedTiming.Boundary.SENTENCE),
            tokens.map { it.boundary },
        )
        assertEquals(
            listOf("Apples,", "bananas;", "pears."),
            SpeedTiming.groupTokens(tokens, grouping = 5).map { g -> g.joinToString(" ") { it.text } },
        )
    }

    @Test
    fun `tokens carry their sentence index and source offset`() {
        val text = "One two. Three four!"
        val tokens = SpeedTiming.tokenizeStructured(text)
        assertEquals(listOf(0, 0, 1, 1), tokens.map { it.sentenceIndex })
        tokens.forEach { token ->
            assertEquals(
                "offset of ${token.text}",
                token.text,
                text.substring(token.locatorOrOffset, token.locatorOrOffset + token.text.length),
            )
        }
    }

    // ---- RP-118: the grouping as an indexable table of chunk ends ----------

    @Test
    fun `chunk ends answer where the chunk holding each token stops`() {
        val tokens = SpeedTiming.tokenizeStructured("One two. Three four. Five six seven.")
        // grouping 3 -> "One two." | "Three four." | "Five six seven."
        val ends = SpeedTiming.chunkEnds(tokens, grouping = 3)
        assertEquals(listOf(2, 2, 4, 4, 7, 7, 7), ends.toList())
        assertEquals("the last chunk always reaches the end", tokens.size, ends.last())
    }

    @Test
    fun `chunk ends never stop short of a sentence, clause or paragraph`() {
        val tokens = SpeedTiming.tokenizeStructured("Apples, bananas; pears. Next one here.")
        val ends = SpeedTiming.chunkEnds(tokens, grouping = 5)

        tokens.forEachIndexed { i, _ ->
            val end = ends[i]
            assertTrue("a chunk from token $i must move on", end > i)
            (i until end - 1).forEach { inside ->
                val boundary = tokens[inside].endsSentence ||
                    tokens[inside].endsParagraph ||
                    tokens[inside].endsClause
                assertFalse(
                    "token $inside ends a boundary but the chunk runs to $end",
                    boundary,
                )
            }
        }
    }

    @Test
    fun `chunk ends of an empty window are empty`() {
        assertEquals(0, SpeedTiming.chunkEnds(emptyList(), grouping = 3).size)
    }
}

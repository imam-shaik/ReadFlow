package com.example.readflow.document.pdf

import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.SpeedTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-079 (MED): `tokenPageLocations` split the window with `Regex("\\s+")`
 * while the speed screen tokenizes with `SpeedTiming.tokenize`, whose rule is
 * `isWhitespace() || Character.isSpaceChar()`. Java's `\s` says no to NBSP
 * (U+00A0), the narrow no-break space and friends, so one document token became
 * two — or two became one — and `locationAfterTokens` then mapped the stop
 * position to the wrong place. The last token of a window is also the one most
 * at risk of being dropped, because it is emitted by the trailing branch rather
 * than by a whitespace match.
 *
 * The contract: the count and order of locations must equal
 * `SpeedTiming.tokenize(window)` exactly, for every shape of window text.
 */
class PdfTokenLocationsTest {

    private val onePage = listOf(0 to 0)

    private fun counts(text: String, offsets: List<Pair<Int, Int>> = onePage): Int =
        tokenPageLocations(text, offsets).size

    private fun pages(text: String, offsets: List<Pair<Int, Int>>): List<Int> =
        tokenPageLocations(text, offsets).map { (it as ReadingLocation.Pdf).page }

    @Test
    fun `the location count equals the speed tokenizer's token count`() {
        val samples = listOf(
            "alpha beta\ngamma delta",
            "alpha beta\ngamma delta\n",
            "alpha beta\ngamma delta\n\n",
            "  leading and trailing  ",
            "\n",
            "",
            "single",
            "tab\tseparated\r\nlines",
            "paragraph one.\n\nparagraph two.",
        )
        samples.forEach { text ->
            assertEquals(
                "token count must match for ${text.inspect()}",
                SpeedTiming.tokenize(text).size,
                counts(text),
            )
        }
    }

    @Test
    fun `a non-breaking space splits exactly like the speed tokenizer`() {
        val text = "na\u00AFve co\u00A0operation\n"
        assertTrue("fixture must exercise a non-\\s separator", SpeedTiming.tokenize(text).size > 1)
        assertEquals(SpeedTiming.tokenize(text).size, counts(text))
    }

    @Test
    fun `the final token always has a location`() {
        val locations = tokenPageLocations("alpha beta gamma", onePage)
        assertEquals(3, locations.size)
        locations.forEach { assertTrue(it is ReadingLocation.Pdf) }
    }

    @Test
    fun `a final token behind a trailing newline still has a location`() {
        assertEquals(3, counts("alpha beta gamma\n"))
    }

    @Test
    fun `tokens are mapped to the page their offset falls in`() {
        // page 0's text starts at offset 0, page 1's text starts at offset 11
        // ("alpha beta\n" is 11 characters).
        val text = "alpha beta\nsecond page tail"
        val offsets = listOf(0 to 0, 1 to 11)
        assertEquals(SpeedTiming.tokenize(text).size, counts(text, offsets))
        assertEquals(listOf(0, 0, 1, 1, 1), pages(text, offsets))
    }

    @Test
    fun `an empty window or one with no pages yields no locations`() {
        assertEquals(emptyList<Any>(), tokenPageLocations("", onePage))
        assertEquals(emptyList<Any>(), tokenPageLocations("text here", emptyList()))
    }

    private fun String.inspect(): String =
        "\"" + replace("\n", "\\n").replace("\t", "\\t") + "\""
}

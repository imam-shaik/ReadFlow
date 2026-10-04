package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-094: the search excerpt was measured against a different string than the
 * one the platform indexed.
 *
 * `pageText` cached the **trimmed** page text while search kept using
 * `textStartIndex` — an offset the platform counted over the untrimmed join of
 * the text blocks. Every page starting with whitespace therefore produced an
 * excerpt shifted right by that whitespace, and a page whose text was first
 * reached by search poisoned the cache for every later reader of that page.
 *
 * Contract: one canonical (untrimmed) text for indexing, and a window measured
 * from it.
 */
class PdfSearchExcerptTest {

    @Test
    fun `the canonical text is the untrimmed join of the blocks`() {
        val contents = listOf(
            PdfCapabilities.PdfTextContent("  Lead", emptyList()),
            PdfCapabilities.PdfTextContent("Second ", emptyList()),
        )
        assertEquals(
            "the platform indexes this exact string, spaces included",
            "  Lead\nSecond ",
            canonicalPageText(contents),
        )
    }

    @Test
    fun `the window opens where the platform counted, not where trimming would`() {
        val canonical = "  Hello world"
        // Index 2 is where the platform says "Hello" starts; trimming first
        // would move the window two characters right and cut into the word.
        assertEquals("Hello world", excerptAround(canonical, 2, 5, 40))
    }

    @Test
    fun `the window keeps the query and context on both sides`() {
        assertEquals(
            "AAAA quick BBBB",
            excerptAround("AAAAA quick BBBBB", 6, "quick".length, 5),
        )
    }

    @Test
    fun `a window near the page edges is clamped to the text`() {
        assertEquals("Start of", excerptAround("Start of page", 0, 5, 3))
        assertEquals("page", excerptAround("Start of page", 12, 1, 3))
        assertTrue(
            "an out-of-range index must not throw",
            excerptAround("short", 999, 4, 10) == "short",
        )
    }

    /**
     * The contract the two pure tests above cannot reach: every string that
     * goes **into** `pageTextCache`, and every string handed to
     * [canonicalPageText], must be produced without trimming.
     *
     * [PdfPageTextCacheTest] proves the cache stores what it is given, and the
     * tests above prove [canonicalPageText] and [excerptAround] measure the
     * same string. What is left is the wiring — `searchPage`'s cache fill and
     * `extractPageText`'s return — which needs a live text layer to exercise
     * and is therefore asserted against the source, like the RP-100 release
     * wiring. Trimming at either site is what misaligned every excerpt on a
     * whitespace-led page.
     */
    @Test
    fun `no producer of cached or indexed page text trims it`() {
        val offenders = EngineSource.text().lines().filter { line ->
            (line.contains("pageTextCache.put(") || line.contains("pageTextCache.getOrPut(") ||
                line.contains("canonicalPageText(page.textContents)")) &&
                line.contains(".trim()")
        }
        assertEquals(
            "page-text producers must hand over the platform's exact string: $offenders",
            emptyList<String>(),
            offenders,
        )
    }
}

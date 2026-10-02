package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-078 (MED): `textWindow` cut the builder at `maxChars` and then set `next`
 * to the page *after* the last one it had appended — so everything between
 * `maxChars` and the end of that page was silently dropped (tail-skip), and a
 * reader that walked `next → next → …` never saw it.
 *
 * The contract under test: windows are cut on **page** boundaries, `next` is the
 * first page not delivered, `null`-equivalent (`nextPage == pageCount`) exactly
 * when the document is exhausted, and concatenating every window reproduces the
 * whole text byte for byte.
 */
class PdfTextWindowTest {

    private val pages = listOf(
        "alpha beta gamma",
        "delta epsilon",
        "zeta eta theta",
        "iota kappa",
    )

    private fun whole(): TextWindowPlan =
        buildTextWindow(0, pages.size, Int.MAX_VALUE) { pages[it] }

    private fun walk(maxChars: Int): String {
        val joined = StringBuilder()
        var start = 0
        var guard = 0
        while (start < pages.size && guard < 50) {
            guard++
            val window = buildTextWindow(start, pages.size, maxChars) { pages[it] }
            if (window.text.isEmpty()) break
            joined.append(window.text)
            if (window.nextPage >= pages.size) break
            assertTrue("a window must advance", window.nextPage > start)
            start = window.nextPage
        }
        return joined.toString()
    }

    @Test
    fun `successive windows reproduce the whole text exactly`() {
        assertEquals(whole().text, walk(maxChars = 8))
    }

    @Test
    fun `a whole book fits in one window when the budget allows it`() {
        val window = buildTextWindow(0, pages.size, Int.MAX_VALUE) { pages[it] }
        assertEquals(pages.size, window.nextPage)
        assertEquals(
            pages.joinToString(separator = PdfSession.TEXT_BLOCK_SEPARATOR) + PdfSession.TEXT_BLOCK_SEPARATOR,
            window.text,
        )
    }

    @Test
    fun `the next page is the first one the window did not deliver`() {
        val window = buildTextWindow(0, pages.size, 8) { pages[it] }
        assertEquals(1, window.nextPage)
        assertTrue(window.text.startsWith(pages[0]))
    }

    @Test
    fun `the last window reports the end of the document`() {
        val window = buildTextWindow(3, pages.size, Int.MAX_VALUE) { pages[it] }
        assertEquals(pages.size, window.nextPage)
        assertEquals(pages[3] + PdfSession.TEXT_BLOCK_SEPARATOR, window.text)
    }

    @Test
    fun `a page longer than the budget is still delivered whole`() {
        val long = "x".repeat(500)
        val window = buildTextWindow(0, 2, 10) { if (it == 0) long else "tail" }
        assertEquals(long + PdfSession.TEXT_BLOCK_SEPARATOR, window.text)
        assertEquals(1, window.nextPage)
    }

    @Test
    fun `an unreadable page is passed over rather than looped on`() {
        val window = buildTextWindow(0, 4, Int.MAX_VALUE) { page -> if (page == 2) null else "page$page" }
        assertEquals(4, window.nextPage)
        assertEquals(
            "page0" + PdfSession.TEXT_BLOCK_SEPARATOR +
                "page1" + PdfSession.TEXT_BLOCK_SEPARATOR +
                "page3" + PdfSession.TEXT_BLOCK_SEPARATOR,
            window.text,
        )
    }

    @Test
    fun `token offsets land inside the delivered text`() {
        val window = buildTextWindow(0, pages.size, Int.MAX_VALUE) { pages[it] }
        window.pageStartOffsets.forEach { (page, offset) ->
            assertTrue("offset for page $page must be inside the window", offset < window.text.length)
        }
        assertEquals(listOf(0, 1, 2, 3), window.pageStartOffsets.map { it.first })
    }
}

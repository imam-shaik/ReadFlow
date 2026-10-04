package com.example.readflow.document

import com.example.readflow.model.ReadingLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * RP-130 (F6): chapter progress - `Chapter 4 of 12 · chapter 63 %` - the pure
 * boundary math behind ProgressSnapshot's (previously never-written) chapter
 * fields. Cases cover both formats' rules: PDF outline pages (0-based), and
 * reflow chapter starts resolved from the first position of each resource.
 */
class ChapterProgressTest {

    private fun pdfToc(vararg entries: Pair<String, Int>, children: Map<String, List<TocItem>> = emptyMap()) =
        entries.map { (title, page) ->
            TocItem(title = title, location = ReadingLocation.Pdf(page = page), children = children[title].orEmpty())
        }

    private fun reflowEntry(title: String, href: String) = TocItem(
        title = title,
        location = ReadingLocation.Reflow(locatorJson = """{"href":"$href"}""", position = 0, totalProgression = 0f),
    )

    private fun reflowHere(href: String, position: Int) = ReadingLocation.Reflow(
        locatorJson = """{"href":"$href"}""",
        position = position,
        totalProgression = 0f,
    )

    // ---- PDF (outline pages, 0-based) ----

    @Test
    fun `pdf first chapter at its page starts at zero`() {
        val toc = pdfToc("One" to 0, "Two" to 5)
        val result = chapterProgressOf(toc, ReadingLocation.Pdf(page = 0), totalUnits = 10)
        assertNotNull(result)
        assertEquals("One", result!!.title)
        assertEquals(0, result.index)
        assertEquals(2, result.count)
        assertEquals(0f, result.fraction!!, 0.001f)
    }

    @Test
    fun `pdf last chapter runs to the last page`() {
        val toc = pdfToc("One" to 0, "Two" to 5)
        val result = chapterProgressOf(toc, ReadingLocation.Pdf(page = 7), totalUnits = 10)
        assertEquals(1, result!!.index)
        assertEquals(0.4f, result.fraction!!, 0.001f)
    }

    @Test
    fun `pdf y fraction advances inside the chapter`() {
        val toc = pdfToc("One" to 0, "Two" to 5)
        val result = chapterProgressOf(toc, ReadingLocation.Pdf(page = 5, yFraction = 0.5f), totalUnits = 10)
        assertEquals(1, result!!.index)
        assertEquals(0.1f, result.fraction!!, 0.001f)
    }

    @Test
    fun `pdf nested toc picks the deepest entry at or before the page`() {
        val part = TocItem(
            title = "Part",
            location = ReadingLocation.Pdf(page = 0),
            children = pdfToc("One" to 0, "Two" to 3),
        )
        val result = chapterProgressOf(listOf(part), ReadingLocation.Pdf(page = 3), totalUnits = 10)
        assertEquals("Two", result!!.title)
        assertEquals(2, result.index)
        assertEquals(3, result.count)
    }

    @Test
    fun `pdf before the first titled entry is null`() {
        val toc = pdfToc("One" to 5, "Two" to 8)
        assertNull(chapterProgressOf(toc, ReadingLocation.Pdf(page = 0), totalUnits = 10))
    }

    @Test
    fun `pdf blank titles are excluded from index and count`() {
        val toc = pdfToc("" to 0, "Two" to 2)
        assertNull(chapterProgressOf(toc, ReadingLocation.Pdf(page = 0), totalUnits = 10))
        val atTwo = chapterProgressOf(toc, ReadingLocation.Pdf(page = 2), totalUnits = 10)
        assertEquals("Two", atTwo!!.title)
        assertEquals(0, atTwo.index)
        assertEquals(1, atTwo.count)
    }

    @Test
    fun `pdf without a page total keeps index and count but has no fraction`() {
        val toc = pdfToc("One" to 0, "Two" to 5)
        val result = chapterProgressOf(toc, ReadingLocation.Pdf(page = 7), totalUnits = 0)
        assertEquals(1, result!!.index)
        assertEquals(2, result.count)
        assertNull(result.fraction)
    }

    @Test
    fun `pdf single chapter spans the whole book`() {
        val toc = pdfToc("Only" to 0)
        val result = chapterProgressOf(toc, ReadingLocation.Pdf(page = 3), totalUnits = 10)
        assertEquals(0, result!!.index)
        assertEquals(1, result.count)
        assertEquals(0.3f, result.fraction!!, 0.001f)
    }

    @Test
    fun `pdf empty toc is null`() {
        assertNull(chapterProgressOf(emptyList(), ReadingLocation.Pdf(page = 0), totalUnits = 10))
    }

    // ---- Reflow (chapter start = first position of the entry's resource) ----

    @Test
    fun `reflow chapter bounds come from the first positions of each resource`() {
        val toc = listOf(reflowEntry("Alpha", "a.xhtml"), reflowEntry("Beta", "b.xhtml"))
        val bounds = mapOf("a.xhtml" to 0, "b.xhtml" to 50)
        val result = chapterProgressOf(toc, reflowHere("a.xhtml", position = 25), totalUnits = 100, firstPositionByHref = bounds)
        assertEquals("Alpha", result!!.title)
        assertEquals(0, result.index)
        assertEquals(2, result.count)
        assertEquals(0.5f, result.fraction!!, 0.001f)
    }

    @Test
    fun `reflow last chapter ends at the total position count`() {
        val toc = listOf(reflowEntry("Alpha", "a.xhtml"), reflowEntry("Beta", "b.xhtml"))
        val bounds = mapOf("a.xhtml" to 0, "b.xhtml" to 50)
        val result = chapterProgressOf(toc, reflowHere("b.xhtml", position = 75), totalUnits = 100, firstPositionByHref = bounds)
        assertEquals(1, result!!.index)
        assertEquals(0.5f, result.fraction!!, 0.001f)
    }

    @Test
    fun `reflow fragments and queries are ignored when matching the resource`() {
        val toc = listOf(reflowEntry("Beta", "b.xhtml#top"))
        val bounds = mapOf("b.xhtml" to 10)
        val result = chapterProgressOf(toc, reflowHere("b.xhtml?x=1", position = 20), totalUnits = 100, firstPositionByHref = bounds)
        assertEquals("Beta", result!!.title)
        assertEquals(0, result.index)
        assertEquals(10f / 90f, result.fraction!!, 0.001f)
    }

    @Test
    fun `reflow unresolved current entry keeps index and count but has no fraction`() {
        val toc = listOf(reflowEntry("Alpha", "a.xhtml"), reflowEntry("Beta", "b.xhtml"))
        val result = chapterProgressOf(toc, reflowHere("a.xhtml", position = 25), totalUnits = 100, firstPositionByHref = emptyMap())
        assertEquals("Alpha", result!!.title)
        assertEquals(0, result.index)
        assertEquals(2, result.count)
        assertNull(result.fraction)
    }

    @Test
    fun `reflow resource without a titled toc entry is null`() {
        val toc = listOf(reflowEntry("Alpha", "a.xhtml"))
        assertNull(chapterProgressOf(toc, reflowHere("zzz.xhtml", position = 3), totalUnits = 100, firstPositionByHref = mapOf("a.xhtml" to 0)))
    }

    @Test
    fun `reflow before the first chapter resource is null`() {
        val toc = listOf(reflowEntry("Beta", "b.xhtml"))
        assertNull(chapterProgressOf(toc, reflowHere("a.xhtml", position = 3), totalUnits = 100, firstPositionByHref = mapOf("b.xhtml" to 10)))
    }

    // ---- bound scanning helper ----

    @Test
    fun `firstPositionsByHref records the first scan index per resource and skips non reflow`() {
        val positions = listOf(
            reflowHere("a.xhtml", position = 0),
            ReadingLocation.Pdf(page = 0),
            reflowHere("a.xhtml", position = 2),
            reflowHere("b.xhtml", position = 3),
        )
        val bounds = firstPositionsByHref(totalPositions = positions.size) { i -> positions[i] }
        assertEquals(mapOf("a.xhtml" to 0, "b.xhtml" to 3), bounds)
    }

    @Test
    fun `firstPositionsByHref stops at a short position list`() {
        val positions = listOf(reflowHere("a.xhtml", position = 0))
        val bounds = firstPositionsByHref(totalPositions = 5) { i -> positions.getOrNull(i) }
        assertEquals(mapOf("a.xhtml" to 0), bounds)
    }
}

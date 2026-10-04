package com.example.readflow.document

import com.example.readflow.model.ReadingLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * RP-126 / F9.8 - the chapter auto-label: a bookmark's display label is the
 * TOC chapter the position sits in, never an engine anchor key (`p12`,
 * `r0_43`). The anchor stays the stored identity; this label is only what the
 * reader shows and the exporter prints.
 */
class ChapterLabelTest {

    // ---- PDF: outline pages ------------------------------------------------

    @Test
    fun pdf_picksTheDeepestChapterAtOrBeforeThePage() {
        val toc = listOf(
            TocItem("Intro", ReadingLocation.Pdf(page = 0)),
            TocItem(
                "Chapter One",
                ReadingLocation.Pdf(page = 4),
                children = listOf(TocItem("1.1 Detail", ReadingLocation.Pdf(page = 6))),
            ),
        )

        assertEquals("Intro", chapterLabelFor(toc, ReadingLocation.Pdf(page = 0)))
        assertEquals("Intro", chapterLabelFor(toc, ReadingLocation.Pdf(page = 3)))
        assertEquals("Chapter One", chapterLabelFor(toc, ReadingLocation.Pdf(page = 5)))
        assertEquals("1.1 Detail", chapterLabelFor(toc, ReadingLocation.Pdf(page = 7)))
    }

    @Test
    fun pdf_beforeTheFirstChapterHasNoLabel() {
        val toc = listOf(TocItem("Chapter One", ReadingLocation.Pdf(page = 4)))

        assertNull(chapterLabelFor(toc, ReadingLocation.Pdf(page = 2)))
    }

    @Test
    fun pdf_withoutATocHasNoLabel() {
        assertNull(chapterLabelFor(emptyList(), ReadingLocation.Pdf(page = 12)))
    }

    @Test
    fun pdf_blankChapterTitlesAreNotFabricatedLabels() {
        val toc = listOf(TocItem("  ", ReadingLocation.Pdf(page = 0)))

        assertNull(chapterLabelFor(toc, ReadingLocation.Pdf(page = 1)))
    }

    // ---- Reflow: spine-file hrefs -----------------------------------------

    @Test
    fun reflow_matchesTheChapterFileAndStripsTheFragment() {
        val toc = listOf(
            TocItem(
                "One",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"text/one.xhtml","type":"application/xhtml+xml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
            TocItem(
                "Two",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"text/two.xhtml","type":"application/xhtml+xml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
        )
        val here = ReadingLocation.Reflow(
            locatorJson = """{"href":"text/one.xhtml#section-3"}""",
            position = 7,
            totalProgression = 0.35f,
        )

        assertEquals("One", chapterLabelFor(toc, here))
    }

    @Test
    fun reflow_absoluteTocHrefsStillMatchARelativePosition() {
        val toc = listOf(
            TocItem(
                "Chapter",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"file:///data/app/books/b.epub!/OEBPS/ch.xhtml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
        )
        val here = ReadingLocation.Reflow(
            locatorJson = """{"href":"OEBPS/ch.xhtml"}""",
            position = 2,
            totalProgression = 0.2f,
        )

        assertEquals("Chapter", chapterLabelFor(toc, here))
    }

    @Test
    fun reflow_aFileBeforeEveryChapterHasNoLabel() {
        val toc = listOf(
            TocItem(
                "One",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"text/one.xhtml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
        )
        val cover = ReadingLocation.Reflow(
            locatorJson = """{"href":"cover.xhtml"}""",
            position = 0,
            totalProgression = 0f,
        )

        assertNull(chapterLabelFor(toc, cover))
        assertNull(chapterLabelFor(emptyList(), cover))
    }

    @Test
    fun reflow_blankTitlesFallThroughToTheNextTitledEntryForTheFile() {
        val toc = listOf(
            TocItem(
                "",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"ch.xhtml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
            TocItem(
                "Named",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"ch.xhtml#named"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
        )
        val here = ReadingLocation.Reflow(
            locatorJson = """{"href":"ch.xhtml#somewhere"}""",
            position = 1,
            totalProgression = 0.1f,
        )

        assertEquals("Named", chapterLabelFor(toc, here))
    }

    // ---- mixed shapes never cross-match -----------------------------------

    @Test
    fun aReflowPositionNeverMatchesPdfOutlineEntries() {
        val toc = listOf(TocItem("Intro", ReadingLocation.Pdf(page = 0)))
        val here = ReadingLocation.Reflow(locatorJson = """{"href":"intro.xhtml"}""", position = 0, totalProgression = 0f)

        assertNull(chapterLabelFor(toc, here))
    }

    @Test
    fun aPdfPageNeverMatchesReflowTocEntries() {
        val toc = listOf(
            TocItem(
                "Intro",
                ReadingLocation.Reflow(
                    locatorJson = """{"href":"intro.xhtml"}""",
                    position = 0,
                    totalProgression = 0f,
                ),
            ),
        )

        assertNull(chapterLabelFor(toc, ReadingLocation.Pdf(page = 0)))
    }
}

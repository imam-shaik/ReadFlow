package com.example.readflow.feature.reader

import com.example.readflow.document.TocItem
import com.example.readflow.model.ReadingLocation
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-140 (F7): the TOC list model - nested entries flatten to rows that keep
 * their depth, and the active chapter (the engine's titled-entry index) maps
 * back to exactly one row. Parent before children, so document order holds.
 */
class TocListTest {

    private val partOne = TocItem("Part One", ReadingLocation.Pdf(page = 0))
    private val chapterOneA = TocItem("Chapter 1.1", ReadingLocation.Pdf(page = 3))
    private val sectionA = TocItem("Section 1.1.1", ReadingLocation.Pdf(page = 5))
    private val chapterOneB = TocItem("Chapter 1.2", ReadingLocation.Pdf(page = 9))
    private val partTwo = TocItem("Part Two", ReadingLocation.Pdf(page = 20))
    private val nested = listOf(
        partOne.copy(
            children = listOf(
                chapterOneA.copy(children = listOf(sectionA)),
                chapterOneB,
            ),
        ),
        partTwo,
    )

    @Test
    fun tocRows_flattensParentBeforeChildren_withDepth() {
        val rows = tocRows(nested)

        assertEquals(
            listOf("Part One", "Chapter 1.1", "Section 1.1.1", "Chapter 1.2", "Part Two"),
            rows.map { it.item.title },
        )
        assertEquals(
            "depth follows the tree",
            listOf(0, 1, 2, 1, 0),
            rows.map { it.depth },
        )
    }

    @Test
    fun tocRows_emptyTreeIsEmpty() {
        assertEquals(0, tocRows(emptyList()).size)
    }

    @Test
    fun activeTocRowIndex_mapsTitledChapterIndexToItsRow() {
        val rows = tocRows(nested)

        // chapterProgressOf counts TITLED entries in flatten order:
        // 0=Part One, 1=Chapter 1.1, 2=Section 1.1.1, 3=Chapter 1.2, 4=Part Two.
        assertEquals("first chapter", 0, activeTocRowIndex(rows, 0))
        assertEquals("nested chapter", 2, activeTocRowIndex(rows, 2))
        assertEquals("last chapter", 4, activeTocRowIndex(rows, 4))
    }

    @Test
    fun activeTocRowIndex_skipsBlankTitlesLikeTheEngineIndexDoes() {
        val rows = tocRows(
            listOf(
                partOne,
                TocItem("", ReadingLocation.Pdf(page = 4)),
                partTwo,
            ),
        )

        // The engine's index never counts the blank entry: 0=Part One,
        // 1=Part Two - so index 1 must land on Part Two's row (index 2),
        // not the blank row (index 1).
        assertEquals(2, activeTocRowIndex(rows, 1))
    }

    @Test
    fun activeTocRowIndex_unknownChapterIsMinusOne() {
        val rows = tocRows(nested)

        assertEquals("past the end", -1, activeTocRowIndex(rows, 99))
        assertEquals("no rows", -1, activeTocRowIndex(emptyList(), 0))
    }
}

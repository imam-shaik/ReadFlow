package com.example.readflow.data.files

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-187: a cut line keeps the punctuation it already ended with — "Mr."
 * must ellipsise to "Mr. …", never lose the abbreviation's period.
 */
class GeneratedCoverEllipsisTest {

    @Test
    fun aCutLineKeepsItsTrailingPeriod() {
        val cut = GeneratedCover.ellipsised(
            lines = listOf("Mr."),
            text = "Mr. Bean and the Very Long Adventure",
            maxLines = 1,
        )
        assertEquals(
            "the abbreviation's period must survive the cut",
            listOf("Mr." + GeneratedCover.ELLIPSIS),
            cut,
        )
    }

    @Test
    fun aFullyFittingTitleIsNotEllipsised() {
        assertEquals(
            "a title that fits is never touched",
            listOf("Mr. Bean"),
            GeneratedCover.ellipsised(listOf("Mr. Bean"), "Mr. Bean", 1),
        )
    }

    @Test
    fun aCutLineInAMultiLineTitleKeepsItsPeriodToo() {
        val cut = GeneratedCover.ellipsised(
            lines = listOf("A Long Chapter", "One is here."),
            text = "A Long Chapter One is here and keeps going",
            maxLines = 2,
        )
        assertEquals(
            "the last line's period survives on any line count",
            listOf("A Long Chapter", "One is here." + GeneratedCover.ELLIPSIS),
            cut,
        )
    }
}

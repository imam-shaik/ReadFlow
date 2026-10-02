package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-075: the goto-link TOC fallback used to open **every** page of the book
 * before the reader appeared — one `openPage` per page, unbounded. The scan is
 * now a bounded prefix window over a de-duplicating cache of destinations.
 */
class PdfGotoTocTest {

    @Test
    fun `the scan stops at the bounded window`() {
        val opened = mutableListOf<Int>()
        val targets = scanGotoTargets(pageCount = 100_000, maxScanPages = 128) { page ->
            opened += page
            listOf(page + 1)
        }

        assertEquals(128, opened.size)
        assertEquals((1..128).toList(), targets)
    }

    @Test
    fun `a book smaller than the window is scanned completely`() {
        val opened = mutableListOf<Int>()
        val targets = scanGotoTargets(pageCount = 20, maxScanPages = 128) { page ->
            opened += page
            listOf(19 - page)
        }

        assertEquals(20, opened.size)
        assertEquals((0 until 20).toList(), targets.reversed())
    }

    @Test
    fun `each destination is published once no matter how many pages link to it`() {
        val targets = scanGotoTargets(pageCount = 40, maxScanPages = 128) { page ->
            listOf(7, page)
        }

        assertEquals(40, targets.size)
        assertEquals(7, targets.first())
        assertEquals((0 until 40).toList(), targets.distinct().sorted())
    }

    @Test
    fun `destinations outside the document are dropped`() {
        val targets = scanGotoTargets(pageCount = 10, maxScanPages = 10) { page ->
            listOf(-3, 10, 999, page)
        }

        assertEquals((0 until 10).toList(), targets)
    }

    @Test
    fun `a document with no links yields an empty toc`() {
        val opened = mutableListOf<Int>()
        val targets = scanGotoTargets(pageCount = 64, maxScanPages = 128) { page ->
            opened += page
            emptyList()
        }

        assertTrue(targets.isEmpty())
        assertEquals(64, opened.size)
    }
}

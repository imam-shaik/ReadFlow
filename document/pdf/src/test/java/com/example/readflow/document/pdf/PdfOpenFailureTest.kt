package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-100/RP-101: releasing the handles of a PDF open that failed.
 *
 * `PdfEngineFactory.open` acquires a descriptor and then a renderer, and only
 * hands either over once `PdfSession` exists. Anything that throws in between
 * (a password, a zero-page document, an outline parse, the session
 * constructor) used to close only the descriptor — the renderer, and with it
 * the native document, leaked on every failed open.
 *
 * Contract: every registered release runs, in order, and a release that throws
 * never prevents the next one — the original failure is always what
 * propagates.
 */
class PdfOpenFailureTest {

    @Test
    fun `every registered handle is released`() {
        val released = mutableListOf<String>()
        releaseAll(
            { released += "renderer" },
            { released += "descriptor" },
        )
        assertEquals(listOf("renderer", "descriptor"), released)
    }

    @Test
    fun `a release that throws never skips the next one`() {
        val released = mutableListOf<String>()
        releaseAll(
            { throw IllegalStateException("renderer close failed") },
            { released += "descriptor" },
            { released += "marker" },
        )
        assertEquals(listOf("descriptor", "marker"), released)
    }

    @Test
    fun `a release never throws out, so the original failure is what propagates`() {
        releaseAll(
            { throw IllegalStateException("renderer close failed") },
            { throw IllegalStateException("descriptor close failed") },
        )
    }
}

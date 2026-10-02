package com.example.readflow.document.pdf

import com.example.readflow.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * RP-073 (HIGH): a renderer that reports zero pages made every
 * `page.coerceIn(0, pageCount - 1)` inside `PdfSession` throw
 * "Cannot coerce value to an empty range (maximum value 0 and minimum value
 * -1)" — a hard crash on a malformed or empty PDF. `PdfEngineFactory.open()`
 * now runs the renderer through [requirePages] first, so the user gets the
 * typed "damaged document" error instead of a crash loop.
 */
class PdfPageCountTest {

    @Test
    fun `a zero-page renderer is rejected as corrupt`() {
        assertThrows(AppError.Corrupt::class.java) { requirePages(0) }
    }

    @Test
    fun `a negative page count is corrupt too`() {
        assertThrows(AppError.Corrupt::class.java) { requirePages(-7) }
    }

    @Test
    fun `a usable page count passes straight through`() {
        assertEquals(1, requirePages(1))
        assertEquals(12, requirePages(12))
    }

    @Test
    fun `an unknown renderer handle reports zero pages`() {
        assertEquals(0, pageCountOf(Any()))
    }
}

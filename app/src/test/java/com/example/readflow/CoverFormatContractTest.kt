package com.example.readflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-143 (exhaustive `when`): source-cover dispatch lists every
 * [BookFormat] explicitly - the reflow conversions fall back to the
 * generated cover - so a future format forces this decision at compile
 * time instead of landing in a silent `else`.
 */
class CoverFormatContractTest {

    private val source: String =
        File("src/main/java/com/example/readflow/CoverGenerator.kt").readText()

    @Test
    fun renderSourceCover_listsTheReflowFormatsExplicitly() {
        assertTrue(source.contains("BookFormat.DOCX, BookFormat.DOC -> null"))
        assertEquals(
            "no silent else is left in the file",
            0,
            source.split("else -> null").size - 1,
        )
        assertTrue(source.contains("BookFormat.PDF ->"))
        assertTrue(source.contains("BookFormat.EPUB ->"))
    }
}

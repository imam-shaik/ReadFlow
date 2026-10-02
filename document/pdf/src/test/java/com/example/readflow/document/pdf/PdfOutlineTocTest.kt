package com.example.readflow.document.pdf

import com.example.readflow.model.ReadingLocation
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-066 (BLOCKER): the outline parse must not reach into the renderer for a
 * descriptor, and a failure of the raw scan must still leave the goto-link
 * fallback reachable. These are the two halves of the fix, both pure.
 */
class PdfOutlineTocTest {

    private fun pdf(vararg objects: String): ByteArray {
        val body = objects
            .mapIndexed { index, obj -> "${index + 1} 0 obj$obj\r\nendobj" }
            .joinToString("\r\n")
        return "%PDF-1.4\r\n$body\r\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    }

    private val outlineFixture: ByteArray = pdf(
        "<< /Type /Catalog /Outlines 2 0 R >>",
        "<< /Type /Outlines /First 3 0 R >>",
        "<< /Title (Intro) /Dest [4 0 R /Fit] /Next 5 0 R >>",
        "<< /Type /Page >>",
        "<< /Title (Details) /Dest 4 0 R >>",
        "<< /Type /Page >>",
    )

    // ---- resolveOutlineToc: independent guards -----------------------------

    @Test
    fun `raw scan failure still consults the goto-link fallback`() {
        var fallbackAsked = false
        val toc = resolveOutlineToc(
            rawScan = { throw IllegalStateException("reflection gone") },
            gotoLink = {
                fallbackAsked = true
                listOf(com.example.readflow.document.TocItem("Page 1", ReadingLocation.Pdf(page = 0)))
            },
        )
        assertTrue("goto-link fallback must be reachable after a raw-scan throw", fallbackAsked)
        assertEquals(1, toc.size)
    }

    @Test
    fun `raw scan hit short-circuits the fallback`() {
        var fallbackAsked = false
        val hit = listOf(com.example.readflow.document.TocItem("Intro", ReadingLocation.Pdf(page = 0)))
        val toc = resolveOutlineToc(
            rawScan = { hit },
            gotoLink = {
                fallbackAsked = true
                emptyList()
            },
        )
        assertFalse("fallback must not run once the raw scan produced entries", fallbackAsked)
        assertEquals(hit, toc)
    }

    @Test
    fun `both sources failing degrade to an honest empty toc`() {
        val toc = resolveOutlineToc(
            rawScan = { throw RuntimeException("boom") },
            gotoLink = { throw RuntimeException("also boom") },
        )
        assertTrue(toc.isEmpty())
    }

    // ---- readOutlineBytes: owned, bounded read -----------------------------

    @Test
    fun `outline bytes are read from the file the parse owns`() {
        val file = File.createTempFile("readflow-outline", ".pdf")
        try {
            file.writeBytes(outlineFixture)
            val bytes = readOutlineBytes(file)
            assertNotNull(bytes)
            assertEquals(outlineFixture.toList(), bytes!!.toList())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `empty file yields no bytes`() {
        val file = File.createTempFile("readflow-outline-empty", ".pdf")
        try {
            assertEquals(0, file.length())
            assertNull(readOutlineBytes(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `file above the read cap is refused before any allocation`() {
        val file = File.createTempFile("readflow-outline-big", ".pdf")
        try {
            RandomAccessFile(file, "rw").use { it.setLength(OUTLINE_READ_MAX_BYTES + 1L) }
            assertNull(readOutlineBytes(file))
        } finally {
            file.delete()
        }
    }

    // ---- outlineTocFromBytes: parser → public TocItem ----------------------

    @Test
    fun `parser entries map onto toc items with pdf locations`() {
        val toc = outlineTocFromBytes(outlineFixture, pageCount = 2)
        assertEquals(listOf("Intro", "Details"), toc.map { it.title })
        assertEquals(listOf(0, 0), toc.map { (it.location as ReadingLocation.Pdf).page })
        assertTrue(toc.all { it.children.isEmpty() })
    }

    // ---- RP-077: nested outlines become nested toc items -------------------

    @Test
    fun `nested outline entries become toc children`() {
        val nested = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Part I) /Dest 6 0 R /First 4 0 R /Next 5 0 R >>", // 3
            "<< /Title (Intro) /Dest 6 0 R >>", // 4 — child of Part I
            "<< /Title (Part II) /Dest 6 0 R >>", // 5 — sibling of Part I
            "<< /Type /Page >>", // 6
        )
        val toc = outlineTocFromBytes(nested, pageCount = 1)
        assertEquals(listOf("Part I", "Part II"), toc.map { it.title })
        assertEquals(listOf("Intro"), toc[0].children.map { it.title })
        assertTrue(toc[1].children.isEmpty())
    }

    @Test
    fun `a three level outline keeps every level`() {
        val deep = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Part I) /Dest 7 0 R /First 4 0 R >>", // 3
            "<< /Title (Chapter) /Dest 7 0 R /First 5 0 R >>", // 4
            "<< /Title (Section) /Dest 7 0 R /Next 6 0 R >>", // 5
            "<< /Title (Sibling) /Dest 7 0 R >>", // 6
            "<< /Type /Page >>", // 7
        )
        val toc = outlineTocFromBytes(deep, pageCount = 1)
        assertEquals(listOf("Part I"), toc.map { it.title })
        assertEquals(listOf("Chapter"), toc[0].children.map { it.title })
        assertEquals(listOf("Section", "Sibling"), toc[0].children[0].children.map { it.title })
    }
}

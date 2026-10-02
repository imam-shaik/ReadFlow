package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PdfOutlineParser tests: synthetic minimal PDF structures exercising the
 * plain-outline path, page-order mapping, guards, and fallbacks (issue #6).
 */
class PdfOutlineParserTest {

    /** Builds a tiny well-formed PDF body with the given objects, in order. */
    private fun pdf(vararg objects: String): ByteArray {
        val body = objects
            .mapIndexed { index, obj -> "${index + 1} 0 obj$obj\r\nendobj" }
            .joinToString("\r\n")
        return "%PDF-1.4\r\n$body\r\n%%EOF".toByteArray(Charsets.ISO_8859_1)
    }

    @Test
    fun `plain outline with destinations resolves titles and page indices`() {
        // Object 1: catalog → outlines (2); 2: outlines → first (3);
        // 3: entry "Intro" → page object 4; 4: page; 5: entry "Details" → 4;
        // 6: page. Document order of /Page objects: obj4 → page 0, obj6 → page 1.
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Intro) /Dest [4 0 R /Fit] /Next 5 0 R >>", // 3
            "<< /Type /Page >>", // 4
            "<< /Title (Details) /Dest 4 0 R >>", // 5
            "<< /Type /Page >>", // 6
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 2)
        assertEquals(listOf("Intro", "Details"), result.entries.map { it.title })
        assertEquals(listOf(0, 0), result.entries.map { it.pageIndex })
    }

    @Test
    fun `entries map to the correct 0-based page order`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Chapter One) /Dest [5 0 R /XYZ] >>", // 3
            "<< /Type /Page >>", // 4  → page 0
            "<< /Type /Page >>", // 5  → page 1
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 2)
        assertEquals(1, result.entries.size)
        assertEquals("Chapter One", result.entries[0].title)
        assertEquals(1, result.entries[0].pageIndex)
    }

    @Test
    fun `chained entries follow the Next references`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (A) /Dest 4 0 R /Next 5 0 R >>", // 3
            "<< /Type /Page >>", // 4
            "<< /Title (B) /Dest 4 0 R /Next 6 0 R >>", // 5
            "<< /Type /Page >>", // 6 (extra page so pageCount fits)
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 2)
        assertEquals(listOf("A", "B"), result.entries.map { it.title })
    }

    @Test
    fun `action-style GoTo destinations resolve - issue 9 real-world form`() {
        // Most writers emit /A << /S /GoTo /D [page /XYZ] >> instead of bare /Dest.
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Chapter) /A << /S /GoTo /D [5 0 R /XYZ null null null] >> /Next 6 0 R >>", // 3
            "<< /Type /Page >>", // 4 → page 0
            "<< /Type /Page >>", // 5 → page 1
            "<< /Title (Escaped \\\\ (title\\)) /A << /S /GoTo /D 4 0 R >> >>", // 6
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 2)
        assertEquals(listOf("Chapter", "Escaped \\ (title)"), result.entries.map { it.title })
        assertEquals(listOf(1, 0), result.entries.map { it.pageIndex })
    }

    @Test
    fun `no outlines key yields empty entries`() {
        val bytes = pdf(
            "<< /Type /Catalog >>", // 1
            "<< /Type /Page >>", // 2
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 1)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `xref-stream trailers report modern and still parse plain outlines`() {
        val base = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Plain) /Dest 4 0 R >>", // 3
            "<< /Type /Page >>", // 4
        )
        val text = base.toString(Charsets.ISO_8859_1)
        val withXrefStream = text.replace(
            "%%EOF",
            "7 0 obj<< /Type /XRef /W [1 2 2] >>stream\r\nx\r\nendstream\r\nendobj\r\n%%EOF",
        ).toByteArray(Charsets.ISO_8859_1)
        val result = PdfOutlineParser.parse(withXrefStream, pageCount = 1)
        // The modern trailer is reported, but the plainly-stored outline (which
        // xref-stream files may still contain) still parses.
        assertTrue(result.trailerWasModern)
        assertEquals(listOf("Plain"), result.entries.map { it.title })
    }

    @Test
    fun `entries pointing outside the page range are dropped`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Beyond) /Dest 4 0 R >>", // 3
            "<< /Type /Page >>", // 4 → page 0, but pageCount says 0 pages exist
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 0)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `utf16 titles are skipped rather than garbled`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (\u00FE\u00FF Chapter) /Dest 4 0 R >>", // 3 (BOM-prefixed)
            "<< /Type /Page >>", // 4
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 1)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `dest to a non-page object yields no entry`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (Ghost) /Dest 4 0 R >>", // 3
            "<< /Type /Font >>", // 4 — not a page
            "<< /Type /Page >>", // 5
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 1)
        assertTrue(result.entries.isEmpty())
    }

    // ---- RP-076: catalog-scoped /Outlines + parse caps ----------------------

    @Test
    fun `an outlines string outside the catalog is ignored`() {
        val bytes = pdf(
            "<< /Type /Catalog >>", // 1 — declares no /Outlines
            "<< /Type /Outlines /First 3 0 R >>", // 2 — orphan
            "<< /Title (Real) /Dest 4 0 R >>", // 3
            "<< /Type /Page >>", // 4
            "<< /Type /Metadata /Outlines 2 0 R >>", // 5 — decoy elsewhere
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 1)
        assertTrue("a stray /Outlines must not be walked", result.entries.isEmpty())
    }

    @Test
    fun `the catalogs own outlines wins over an earlier decoy`() {
        val bytes = pdf(
            "<< /Type /Metadata >>", // 1
            "<< /Outlines 3 0 R >>", // 2 — decoy, appears first in the byte stream
            "<< /Type /Catalog /Outlines 4 0 R >>", // 3 — the real catalog
            "<< /Type /Outlines /First 5 0 R >>", // 4 — the real outline root
            "<< /Title (Real) /Dest 6 0 R >>", // 5
            "<< /Type /Page >>", // 6
        )
        val result = PdfOutlineParser.parse(bytes, pageCount = 1)
        assertEquals(listOf("Real"), result.entries.map { it.title })
    }

    @Test
    fun `input above the byte cap is refused before decoding`() {
        val result = PdfOutlineParser.parse(ByteArray(64), pageCount = 1, maxBytes = 16)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `the object pass stops at the cap`() {
        val bytes = pdf(
            "<< /Type /Catalog /Outlines 2 0 R >>", // 1
            "<< /Type /Outlines /First 3 0 R >>", // 2
            "<< /Title (One) /Dest 4 0 R >>", // 3
            "<< /Type /Page >>", // 4
        )
        assertEquals(
            listOf("One"),
            PdfOutlineParser.parse(bytes, pageCount = 1).entries.map { it.title },
        )
        // Cap hit after object 1: the catalog is seen, the outline root is not.
        assertTrue(
            PdfOutlineParser.parse(bytes, pageCount = 1, maxObjects = 1).entries.isEmpty(),
        )
    }
}

package com.example.readflow.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F9.7 AC: exported Markdown round-trips numbers; ids stable; JSON round-trips. */
class AnnotationExportTest {

    private fun item(
        id: String,
        type: AnnotationType,
        sortKey: Double,
        createdAt: Long,
        quote: String? = null,
        note: String? = null,
        anchorJson: String = "{}",
        objectPayloadJson: String? = null,
    ) = Annotation(
        id = id,
        bookId = "book",
        type = type,
        anchorJson = anchorJson,
        sortKey = sortKey,
        quote = quote,
        noteText = note,
        createdAt = createdAt,
        updatedAt = createdAt,
        objectPayloadJson = objectPayloadJson,
    )

    private fun pdfAnchor(page: Int): String =
        Json.encodeToString(PdfAnchor(page = page, rects = emptyList(), quote = null))

    private val sample = listOf(
        item("id-2", AnnotationType.HIGHLIGHT, sortKey = 4.0, createdAt = 20, quote = "second"),
        item("id-1", AnnotationType.NOTE, sortKey = 1.0, createdAt = 10, note = "first note"),
    )

    @Test
    fun markdown_numbers_are_contiguous_in_reading_order() {
        val numbered = sample
            .zip(AnnotationNumbering.numbers(sample, { it.sortKey }, { it.createdAt }))
            .map { (item, number) -> item.copy(displayNumber = number) }
        val md = AnnotationExport.toMarkdown(numbered, "Test Book")
        assertTrue(md.contains("# Test Book"))
        // Issue #5: ONE global sequence — the first annotation is #1, the second #2,
        // regardless of their differing types.
        assertTrue(md.contains("## 1. Note"))
        assertTrue(md.contains("## 2. Highlight"))
        assertTrue(md.contains("> second"))
        assertTrue(md.contains("first note"))
        // Stable ids appear for machine re-linking.
        assertTrue(md.contains("id-1"))
        assertTrue(md.contains("id-2"))
    }

    @Test
    fun json_round_trips_ids_and_order() {
        val json = AnnotationExport.toJson(sample, "Test Book")
        val rows = AnnotationExport.fromJson(json)
        assertEquals(2, rows.size)
        assertEquals("id-2", rows[0].id)
        assertEquals("id-1", rows[1].id)
        assertEquals("HIGHLIGHT", rows[0].type)
        assertEquals(4.0, rows[0].sortKey, 0.0)
    }

    @Test
    fun json_export_preserves_raw_object_payload_verbatim() {
        val raw = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val objectAnnotation = item(
            id = "object-1",
            type = AnnotationType.OBJECT,
            sortKey = 1.0,
            createdAt = 1,
            objectPayloadJson = raw,
        )

        val rows = AnnotationExport.fromJson(
            AnnotationExport.toJson(listOf(objectAnnotation), "Book"),
        )

        assertEquals(raw, rows.single().objectPayloadJson)
    }

    @Test
    fun row_keeps_existing_positional_constructor_source_compatibility() {
        val row = AnnotationExport.Row(
            "id",
            1,
            "NOTE",
            0.5,
            null,
            null,
            null,
            null,
            42L,
        )

        assertEquals(42L, row.createdAt)
        assertNull(row.objectPayloadJson)
    }

    @Test
    fun empty_list_renders_valid_outputs() {
        assertTrue(AnnotationExport.toMarkdown(emptyList(), "B").contains("0 items"))
        assertTrue(AnnotationExport.fromJson(AnnotationExport.toJson(emptyList(), "B")).isEmpty())
        assertTrue(AnnotationExport.toHtml(emptyList(), "B").contains("0 items"))
    }

    // ---- RP-046: HTML exporter, populated page labels, 4-format round-trip --

    /** Same two annotations, now anchored on PDF pages 4 and 1 (labels 5 and 2). */
    private val pdfSample = listOf(
        item(
            "id-2", AnnotationType.HIGHLIGHT, sortKey = 4.0, createdAt = 20,
            quote = "second", anchorJson = pdfAnchor(page = 4),
        ),
        item(
            "id-1", AnnotationType.NOTE, sortKey = 1.0, createdAt = 10,
            note = "first note", anchorJson = pdfAnchor(page = 1),
        ),
    )

    @Test
    fun page_labels_come_from_pdf_anchors_and_never_throw() {
        assertEquals("5", AnnotationExport.pageLabelFor(pdfSample[0]))
        assertEquals("2", AnnotationExport.pageLabelFor(pdfSample[1]))
        // Reflow/legacy anchors carry no page — null, not a fabricated number.
        assertNull(AnnotationExport.pageLabelFor(item("r", AnnotationType.NOTE, 0.2, 1)))
        // Foreign or corrupt anchor JSON is data, never an exception.
        assertNull(AnnotationExport.pageLabelFor(item("b", AnnotationType.NOTE, 1.0, 1, anchorJson = "not json")))
    }

    @Test
    fun json_round_trip_preserves_display_numbers_and_page_labels() {
        val rows = AnnotationExport.fromJson(AnnotationExport.toJson(pdfSample, "Test Book"))
        assertEquals(listOf("id-2", "id-1"), rows.map { it.id })
        // Input order is preserved; the numbers are the reading-order sequence.
        assertEquals(listOf(2, 1), rows.map { it.displayNumber })
        assertEquals(listOf("5", "2"), rows.map { it.pageLabel })
        assertEquals(listOf("HIGHLIGHT", "NOTE"), rows.map { it.type })
    }

    @Test
    fun exporters_number_themselves_so_a_number_is_never_zero() {
        // The input is deliberately unnumbered (displayNumber defaults to 0).
        val rows = AnnotationExport.rowsOf(pdfSample)
        assertEquals(listOf(2, 1), rows.map { it.displayNumber })
        assertTrue(AnnotationExport.toMarkdown(pdfSample, "B").contains("## 1. Note"))
        assertTrue(AnnotationExport.toHtml(pdfSample, "B").contains(">1. Note"))
    }

    @Test
    fun html_carries_ids_numbers_and_page_labels_and_escapes_user_text() {
        val hostile = item(
            "id-x", AnnotationType.NOTE, sortKey = 0.0, createdAt = 1,
            note = "<script>alert(1)</script>",
            quote = "a & b <c>",
            anchorJson = pdfAnchor(page = 0),
        )
        val html = AnnotationExport.toHtml(listOf(hostile), "A <b>book</b> & \"co\"")

        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("data-id=\"id-x\""))
        assertTrue(html.contains(">1. Note"))
        assertTrue(html.contains("p. 1"))
        assertTrue(html.contains("a &amp; b &lt;c&gt;"))
        assertTrue(html.contains("A &lt;b&gt;book&lt;/b&gt; &amp; &quot;co&quot;"))
        // The injection never reaches the document as markup (spec §7.3).
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("<b>book</b>"))
    }

    @Test
    fun every_text_format_carries_the_same_ids_numbers_and_page_labels() {
        val md = AnnotationExport.toMarkdown(pdfSample, "Test Book")
        val html = AnnotationExport.toHtml(pdfSample, "Test Book")
        val rows = AnnotationExport.fromJson(AnnotationExport.toJson(pdfSample, "Test Book"))

        // The same annotations, the same book-wide sequence, everywhere.
        listOf("id-1", "id-2").forEach { id ->
            assertTrue("markdown is missing $id", md.contains(id))
            assertTrue("html is missing $id", html.contains("data-id=\"$id\""))
            assertTrue("json is missing $id", rows.any { it.id == id })
        }
        assertTrue(md.contains("## 1. Note"))
        assertTrue(md.contains("## 2. Highlight"))
        assertTrue(html.contains(">1. Note"))
        assertTrue(html.contains(">2. Highlight"))
        assertEquals(listOf(2, 1), rows.map { it.displayNumber })

        // Page labels travel in all three, from the same anchor (RP-046).
        assertTrue(md.contains("p. 2"))
        assertTrue(html.contains("p. 2"))
        assertEquals(listOf("5", "2"), rows.map { it.pageLabel })
        // Format 4, the PDF summary, renders displayNumber at
        // AnnotationPdfExporter.kt:94 — covered by core:data's exporter tests
        // (PdfDocument itself is not instantiable under Robolectric, see there).
    }
}

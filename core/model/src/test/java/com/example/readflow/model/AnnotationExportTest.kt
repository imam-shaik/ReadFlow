package com.example.readflow.model

import org.junit.Assert.assertEquals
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
    ) = Annotation(
        id = id,
        bookId = "book",
        type = type,
        anchorJson = "{}",
        sortKey = sortKey,
        quote = quote,
        noteText = note,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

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
    fun empty_list_renders_valid_outputs() {
        assertTrue(AnnotationExport.toMarkdown(emptyList(), "B").contains("0 items"))
        assertTrue(AnnotationExport.fromJson(AnnotationExport.toJson(emptyList(), "B")).isEmpty())
    }
}

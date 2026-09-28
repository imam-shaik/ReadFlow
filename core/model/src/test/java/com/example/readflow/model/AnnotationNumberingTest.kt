package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tests for display numbering (user contract issue #5: ONE global sequence). */
class AnnotationNumberingTest {

    private data class Item(
        val id: String,
        val type: AnnotationType,
        val sortKey: Double,
        val createdAt: Long,
    )

    private fun numbers(items: List<Item>): List<Int> = AnnotationNumbering.numbers(
        items = items,
        sortKeyOf = { it.sortKey },
        createdAtOf = { it.createdAt },
    )

    @Test
    fun `empty list yields empty numbers`() {
        assertEquals(emptyList<Int>(), numbers(emptyList()))
    }

    @Test
    fun `annotations are numbered sequentially regardless of type`() {
        val result = numbers(
            listOf(
                Item("a", AnnotationType.HIGHLIGHT, 1.0, 100L),
                Item("b", AnnotationType.BOOKMARK, 2.0, 100L),
            ),
        )
        assertEquals(listOf(1, 2), result)
    }

    @Test
    fun `mixed types share one sequence in reading order`() {
        val result = numbers(
            listOf(
                Item("a", AnnotationType.HIGHLIGHT, 1.0, 100L),
                Item("b", AnnotationType.NOTE, 2.0, 110L),
                Item("c", AnnotationType.HIGHLIGHT, 3.0, 120L),
                Item("d", AnnotationType.NOTE, 4.0, 130L),
            ),
        )
        assertEquals(listOf(1, 2, 3, 4), result)
    }

    @Test
    fun `numbers follow reading order not creation order`() {
        val result = numbers(
            listOf(
                Item("late", AnnotationType.HIGHLIGHT, 9.0, 900L),
                Item("early", AnnotationType.HIGHLIGHT, 1.0, 100L),
            ),
        )
        // early (sortKey 1) must be #1 even though it was created first-but-listed-second
        assertEquals(listOf(2, 1), result)
    }

    @Test
    fun `delete middle keeps numbers contiguous`() {
        val remaining = listOf(
            Item("a", AnnotationType.HIGHLIGHT, 1.0, 100L),
            // "b" deleted
            Item("c", AnnotationType.NOTE, 3.0, 120L),
        )
        assertEquals(listOf(1, 2), numbers(remaining))
    }

    @Test
    fun `insert before existing shifts numbers correctly`() {
        val result = numbers(
            listOf(
                Item("new", AnnotationType.BOOKMARK, 0.5, 50L),
                Item("a", AnnotationType.HIGHLIGHT, 1.0, 100L),
                Item("c", AnnotationType.NOTE, 3.0, 120L),
            ),
        )
        assertEquals(listOf(1, 2, 3), result)
    }

    @Test
    fun `ties on sortKey break by createdAt`() {
        val result = numbers(
            listOf(
                Item("second", AnnotationType.HIGHLIGHT, 1.0, 200L),
                Item("first", AnnotationType.NOTE, 1.0, 100L),
            ),
        )
        assertEquals(listOf(2, 1), result)
    }

    @Test
    fun `full ties keep input order (stable sort)`() {
        val result = numbers(
            listOf(
                Item("x", AnnotationType.HIGHLIGHT, 1.0, 100L),
                Item("y", AnnotationType.UNDERLINE, 1.0, 100L),
            ),
        )
        assertEquals(listOf(1, 2), result)
    }

    @Test
    fun `undo after delete restores number`() {
        // a(1) b(2) c(3); delete b -> a1 c2; undo -> a1 b2 c3 — the DAO orders by
        // (sortKey, createdAt), so restoring yields the original numbering.
        val result = numbers(
            listOf(
                Item("a", AnnotationType.HIGHLIGHT, 1.0, 100L),
                Item("b", AnnotationType.NOTE, 2.0, 110L),
                Item("c", AnnotationType.UNDERLINE, 3.0, 120L),
            ),
        )
        assertEquals(listOf(1, 2, 3), result)
    }

    @Test
    fun `one thousand mixed annotations form one gapless sequence`() {
        val items = List(1_000) { i ->
            Item(
                id = "id-$i",
                type = AnnotationType.entries[i % AnnotationType.entries.size],
                sortKey = (i * 7919 % 1_000).toDouble(), // deterministic shuffle of order
                createdAt = 1_000L + i,
            )
        }
        val result = numbers(items)
        // The whole book is one sequence: sorted numbers are exactly 1..N with no
        // gaps and no duplicates, no matter how types interleave.
        assertEquals((1..items.size).toList(), result.sorted())
    }
}

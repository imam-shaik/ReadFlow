package com.example.readflow.model

/**
 * Display-number computation (user contract, issue #5): ALL annotations of a book
 * share ONE contiguous sequence 1..N in reading order — (sortKey, then createdAt) —
 * regardless of type. A highlight, a note and a bookmark made in that order are
 * #1, #2 and #3 everywhere (list UI, exports, screenshots), so a number spoken or
 * printed always refers to the same annotation.
 *
 * Pure Kotlin by design: SQLite window functions need ≥ 3.25 which API 28 devices
 * lack, so numbers are computed in Kotlin. Keeping the logic here makes the result
 * provably identical on every API level and unit-testable (AGENTS rule 7).
 *
 * Kotlin's `sortedWith` is stable, so items tied on (sortKey, createdAt) keep their
 * input order — the same tie-break the SQL `ORDER BY sortKey, createdAt` provides.
 */
object AnnotationNumbering {

    /**
     * Returns display numbers aligned by index with [items]: element i of the result
     * is the display number of items[i]. The sequence is global across types and
     * contiguous with no gaps after deletes.
     */
    fun <T> numbers(
        items: List<T>,
        sortKeyOf: (T) -> Double,
        createdAtOf: (T) -> Long,
    ): List<Int> {
        val result = IntArray(items.size)
        items
            .withIndex()
            .sortedWith(
                compareBy(
                    { indexed -> sortKeyOf(indexed.value) },
                    { indexed -> createdAtOf(indexed.value) },
                ),
            )
            .forEachIndexed { position, indexed ->
                result[indexed.index] = position + NUMBER_BASE
            }
        return result.toList()
    }

    /** First display number (rule 13: no magic numbers). */
    const val NUMBER_BASE = 1
}

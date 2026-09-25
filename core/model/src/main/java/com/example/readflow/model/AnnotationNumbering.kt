package com.example.readflow.model

/**
 * Display-number computation (spec D9, §5): each annotation type is numbered
 * contiguously 1..N in reading order — (sortKey, then createdAt).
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
     * is the display number of items[i]. Different types are numbered independently;
     * the numbering is contiguous with no gaps after deletes (D9).
     */
    fun <T> numbers(
        items: List<T>,
        typeOf: (T) -> AnnotationType,
        sortKeyOf: (T) -> Double,
        createdAtOf: (T) -> Long,
    ): List<Int> {
        val result = IntArray(items.size)
        val counters = HashMap<AnnotationType, Int>()
        items
            .withIndex()
            .sortedWith(
                compareBy(
                    { indexed -> sortKeyOf(indexed.value) },
                    { indexed -> createdAtOf(indexed.value) },
                ),
            )
            .forEach { (index, item) ->
                val type = typeOf(item)
                val next = (counters[type] ?: 0) + 1
                counters[type] = next
                result[index] = next
            }
        return result.toList()
    }
}

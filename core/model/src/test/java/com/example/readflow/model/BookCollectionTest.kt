package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-061 (F1.4): the domain's grouping type must not be spelled exactly like
 * `kotlin.collections.Collection`. While it is, no file in this package can
 * name the stdlib type — the package member wins the resolution and a
 * `Collection<String>` argument count fails to compile — and every reader has
 * to work out which `Collection` a bare mention means. The test keeps both in
 * scope on purpose: it only compiles once the domain type is [BookCollection].
 */
class BookCollectionTest {

    /** Stdlib collection with a type argument — unspellable while the domain type is named `Collection`. */
    @Test
    fun `the domain type does not shadow kotlin collections Collection`() {
        val stdlib: Collection<String> = listOf("alpha", "beta")
        val mine = BookCollection(
            id = "c1",
            name = "Summer",
            createdAt = 1_700_000_000_000L,
            sortKey = 0,
        )
        assertEquals(2, stdlib.size)
        assertEquals("Summer", mine.name)
        assertEquals("c1", mine.id)
        assertEquals(1_700_000_000_000L, mine.createdAt)
    }
}

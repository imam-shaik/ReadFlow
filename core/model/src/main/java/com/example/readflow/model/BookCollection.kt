package com.example.readflow.model

/**
 * F1.4 collection (Wave C): a user-named grouping of books.
 *
 * RP-061: named `BookCollection`, not `Collection` — the domain spelling was
 * identical to `kotlin.collections.Collection`, so any file that imported it
 * could no longer write the stdlib type (`Collection<String>` failed to
 * compile) and callers had to fall back to fully qualified names. The Room
 * entities keep their own names (`CollectionEntity`, `CollectionBookCrossRef`);
 * this is the domain side of the same concept.
 */
data class BookCollection(
    val id: String,
    val name: String,
    val createdAt: Long,
    val sortKey: Int,
)

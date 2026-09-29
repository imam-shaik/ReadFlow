package com.example.readflow.model

/** F1.4 collection (Wave C): a user-named grouping of books. */
data class Collection(
    val id: String,
    val name: String,
    val createdAt: Long,
    val sortKey: Int,
)

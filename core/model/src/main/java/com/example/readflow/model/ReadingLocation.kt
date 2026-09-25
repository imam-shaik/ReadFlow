package com.example.readflow.model

import kotlinx.serialization.Serializable

/** Where the reader is. Persisted as JSON in Room (spec §4.3, D8). */
@Serializable
sealed interface ReadingLocation {
    @Serializable
    data class Pdf(val page: Int, val yFraction: Float = 0f) : ReadingLocation

    @Serializable
    data class Reflow(val locatorJson: String, val position: Int, val totalProgression: Float) : ReadingLocation
}

/**
 * One immutable snapshot of reading progress (spec §4.3).
 * PDF: real pages. Reflow: Readium positions (D7).
 */
data class ProgressSnapshot(
    val currentPage: Int,
    val totalPages: Int,
    val fraction: Float,
    val chapterTitle: String? = null,
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val chapterFraction: Float = 0f,
) {
    val pagesLeft: Int get() = (totalPages - currentPage).coerceAtLeast(0)
    val percent: Int get() = (fraction.coerceIn(0f, 1f) * 100).toInt()

    companion object {
        fun empty() = ProgressSnapshot(currentPage = 0, totalPages = 0, fraction = 0f)
    }
}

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
 *
 * @param fraction 0..1 through the whole document (PDF: [yFraction] inside the
 *   current page is already folded in — see `ProgressMath.pdfFraction`).
 * @param yFraction PDF in-page scroll 0..1 (0 = top of the page); always 0 for
 *   reflowable formats, which have no fixed page box.
 */
data class ProgressSnapshot(
    val currentPage: Int,
    val totalPages: Int,
    val fraction: Float,
    val yFraction: Float = 0f,
    val chapterTitle: String? = null,
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    /** RP-130 (F6): 0..1 through the current chapter; null = unknown (hide the label). */
    val chapterFraction: Float? = null,
) {
    val pagesLeft: Int get() = (totalPages - currentPage).coerceAtLeast(0)
    val percent: Int get() = (fraction.coerceIn(0f, 1f) * 100).toInt()

    /** True when the page label can be shown without inventing a page number (N7). */
    val pageKnown: Boolean get() = totalPages > 0 && currentPage in 1..totalPages

    companion object {
        fun empty() = ProgressSnapshot(currentPage = 0, totalPages = 0, fraction = 0f)
    }
}

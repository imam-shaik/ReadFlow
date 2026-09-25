package com.example.readflow.model

import kotlinx.serialization.Serializable

enum class AnnotationType { HIGHLIGHT, UNDERLINE, STRIKE, NOTE, IMAGE, CROP, BOOKMARK }

@Serializable
data class NormRect(val l: Float, val t: Float, val r: Float, val b: Float)

/** PDF anchor: page + normalized rects (0..1 page space) + quote for re-anchor (D8). */
@Serializable
data class PdfAnchor(val page: Int, val rects: List<NormRect>, val quote: String?)

/** Reflow anchor: Readium Locator JSON + quote context for re-anchor (D8). */
@Serializable
data class ReflowAnchor(
    val locatorJson: String,
    val quotePrefix: String? = null,
    val quote: String? = null,
    val quoteSuffix: String? = null,
)

/** Annotation domain model (spec §5, F9). Display number is computed by the repository (D9). */
data class Annotation(
    val id: String,
    val bookId: String,
    val type: AnnotationType,
    val anchorJson: String,
    val sortKey: Double,
    val quote: String? = null,
    val noteText: String? = null,
    val color: Int? = null,
    val mediaPath: String? = null,
    val label: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    /** Per-type contiguous display number 1..N within the book (D9). Not persisted. */
    val displayNumber: Int = 0,
    val detached: Boolean = false,
)

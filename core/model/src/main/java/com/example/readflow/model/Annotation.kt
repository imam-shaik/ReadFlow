package com.example.readflow.model

import kotlinx.serialization.Serializable

enum class AnnotationType {
    HIGHLIGHT,
    UNDERLINE,
    STRIKE,
    NOTE,
    IMAGE,
    CROP,
    BOOKMARK,

    /**
     * F14.1 / ADR-013: one displayable authoring group containing typed
     * vector/shape/text/media objects. Individual objects do not receive
     * separate Annotation Center numbers.
     */
    OBJECT,
}

@Serializable
data class NormRect(val l: Float, val t: Float, val r: Float, val b: Float)

/**
 * PDF anchor: page + normalized rects (0..1 page space) + quote for re-anchor
 * (D8). For drawings, [ink] carries the persisted strokes so the reader can
 * re-render the ink layer on every visit (issue #5 — ink used to vanish).
 */
@Serializable
data class PdfAnchor(
    val page: Int,
    val rects: List<NormRect>,
    val quote: String?,
    val ink: List<InkStroke> = emptyList(),
)

/**
 * One freehand ink stroke on a PDF page: points in 0..1 page space plus the
 * display stroke width the user picked (dips) and the pen colour. Persisted
 * inside a drawing annotation's IMAGE anchor so ink re-renders on the page
 * after process death — a cropped PNG alone cannot restore the ink layer.
 */
@Serializable
data class InkStroke(
    val points: List<NormPoint>,
    val widthDp: Float,
    val colorArgb: Int,
)

/** A point in 0..1 page space (both axes normalized to the page box). */
@Serializable
data class NormPoint(val x: Float, val y: Float)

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
    /** Book-wide display number 1..N in reading order, across all types (D9 as amended by ADR-004). Not persisted. */
    val displayNumber: Int = 0,
    val detached: Boolean = false,
    /**
     * F14.1 / ADR-013: raw, versioned authoring-object payload. It is kept as
     * text so an unsupported future schema can be preserved and exported
     * without pretending that this build understands it.
     */
    val objectPayloadJson: String? = null,
)

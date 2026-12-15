package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import kotlinx.serialization.Serializable

/**
 * Lasso selection for freeform and rectangular selection of objects.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
@Serializable
sealed interface LassoMode {
    @Serializable
    data class Freeform(val points: List<NormPoint>) : LassoMode {
        init {
            require(points.size >= 3) { "freeform lasso needs at least 3 points" }
        }

        /** Returns the bounding box of the lasso path. */
        val bounds: NormRect
            get() {
                val minX = points.minOf { it.x }
                val maxX = points.maxOf { it.x }
                val minY = points.minOf { it.y }
                val maxY = points.maxOf { it.y }
                return NormRect(minX, minY, maxX, maxY)
            }
    }

    @Serializable
    data class Rectangular(val start: NormPoint, val end: NormPoint) : LassoMode {
        /** Normalized rectangle from start to end (independent of drag direction). */
        val bounds: NormRect
            get() {
                val l = start.x.coerceAtMost(end.x)
                val r = start.x.coerceAtLeast(end.x)
                val t = start.y.coerceAtMost(end.y)
                val b = start.y.coerceAtLeast(end.y)
                return NormRect(l, t, r, b)
            }
    }
}

/**
 * Hit-testing result for lasso selection.
 */
data class LassoHit(
    /** Objects whose geometry intersects the lasso. */
    val selectedIds: Set<String>,
    /** The lasso mode used. */
    val mode: LassoMode,
)

/**
 * Pure hit-testing for lasso selection against a list of objects.
 *
 * An object is selected if its transformed bounds intersect the lasso bounds.
 * For freeform lasso, a more precise polygon-point test can be added later.
 */
object LassoSelection {
    /**
     * Selects objects intersecting the lasso.
     *
     * @param objects All objects on the page (with their transforms applied).
     * @param mode The lasso mode (freeform or rectangular).
     * @return Set of selected object ids.
     */
    fun select(objects: List<AnnotationObject>, mode: LassoMode): Set<String> {
        val lassoBounds = when (mode) {
            is LassoMode.Freeform -> mode.bounds
            is LassoMode.Rectangular -> mode.bounds
        }
        return objects
            .filter { obj ->
                val objBounds = AnnotationObjectGeometry.transformedBounds(obj)
                objBounds != null && rectsIntersect(objBounds, lassoBounds)
            }
            .map { it.id }
            .toSet()
    }

    /**
     * Selects objects whose bounds are fully contained within the rectangular lasso.
     * Used for "select all inside" semantics.
     */
    fun selectContained(objects: List<AnnotationObject>, rect: LassoMode.Rectangular): Set<String> {
        val lassoBounds = rect.bounds
        return objects
            .filter { obj ->
                val objBounds = AnnotationObjectGeometry.transformedBounds(obj)
                objBounds != null && rectContains(lassoBounds, objBounds)
            }
            .map { it.id }
            .toSet()
    }

    /**
     * True when two normalized rectangles intersect (including edge touch).
     */
    private fun rectsIntersect(a: NormRect, b: NormRect): Boolean =
        a.l <= b.r && a.r >= b.l && a.t <= b.b && a.b >= b.t

    /**
     * True when [outer] fully contains [inner] (edges inclusive).
     */
    private fun rectContains(outer: NormRect, inner: NormRect): Boolean =
        outer.l <= inner.l && outer.r >= inner.r && outer.t <= inner.t && outer.b >= inner.b
}
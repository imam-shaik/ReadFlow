package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect

/**
 * Partial erase operations for vector strokes.
 *
 * F14.2: Erase modes — partial segment, whole stroke, tool-family-only.
 * A partial erase marks individual segments as erased while preserving
 * the rest of the stroke. The erased state is undoable.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
object PartialErase {

    /**
     * Erase modes for the eraser tool.
     */
    enum class EraseMode {
        /** Erase individual segments under the eraser radius. */
        PARTIAL,
        /** Erase the entire stroke when any part is hit. */
        WHOLE_STROKE,
        /** Erase only strokes of the same tool family (pen/highlighter). */
        TOOL_FAMILY_ONLY,
    }

    /**
     * Result of a partial erase hit test.
     */
    data class EraseHit(
        /** The stroke that was hit. */
        val stroke: StrokeObject,
        /** Segments that should be marked as erased. */
        val segmentsToErase: Set<String>,
        /** Whether the entire stroke should be erased (whole-stroke mode). */
        val eraseWholeStroke: Boolean = false,
    )

    /**
     * Finds stroke segments to erase at a given hit point.
     *
     * @param strokes All strokes on the page (with transforms applied).
     * @param hitPoint The eraser center in normalized page coordinates.
     * @param radiusPx Eraser radius in pixels (converted to normalized units by caller).
     * @param canvasWidth Canvas width in pixels.
     * @param canvasHeight Canvas height in pixels.
     * @param mode The erase mode.
     * @param toolFamily Filter for tool-family-only mode (optional).
     * @return List of erase hits (one per stroke hit).
     */
    fun findSegmentsToErase(
        strokes: List<StrokeObject>,
        hitPoint: NormPoint,
        radiusPx: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        mode: EraseMode = EraseMode.PARTIAL,
        toolFamily: StrokeFamily? = null,
    ): List<EraseHit> {
        require(radiusPx >= 0f && radiusPx.isFinite()) { "eraser radius must be finite and non-negative" }
        // The eraser is a circle in PIXELS. Page space is normalized per axis,
        // so the radius has to be normalized per axis as well — otherwise the
        // eraser would be an ellipse on every page that is not square.
        val radiusX = radiusPx / canvasWidth.coerceAtLeast(1f)
        val radiusY = radiusPx / canvasHeight.coerceAtLeast(1f)

        return strokes
            .filter { stroke ->
                // Tool family filter for TOOL_FAMILY_ONLY mode
                (mode != EraseMode.TOOL_FAMILY_ONLY) || (toolFamily != null && stroke.style.family == toolFamily)
            }
            .mapNotNull { stroke ->
                val transformedBounds = AnnotationObjectGeometry.transformedBounds(stroke)
                if (transformedBounds == null) return@mapNotNull null

                // Quick bounds check before point-level test
                val expandedBounds = transformedBounds.expand(radiusX, radiusY)
                if (!pointInRect(hitPoint, expandedBounds)) return@mapNotNull null

                // Get the source bounds for this stroke (in local 0..1 space)
                val sourceBounds = AnnotationObjectGeometry.strokeSourceBounds(stroke)
                if (sourceBounds == null) return@mapNotNull null

                // Test each segment's points
                val segmentsToErase = mutableSetOf<String>()
                var anyPointHit = false

                stroke.segments.forEach { segment ->
                    if (segment.points.any { point ->
                        val transformed = AnnotationObjectGeometry.transformPoint(
                            point = NormPoint(point.x, point.y),
                            sourceBounds = sourceBounds,
                            transform = stroke.transform,
                        )
                        val dx = (transformed.x - hitPoint.x) / radiusX.coerceAtLeast(MIN_NORMALIZED_RADIUS)
                        val dy = (transformed.y - hitPoint.y) / radiusY.coerceAtLeast(MIN_NORMALIZED_RADIUS)
                        dx * dx + dy * dy <= 1f
                    }) {
                        segmentsToErase.add(segment.id)
                        anyPointHit = true
                    }
                }

                if (!anyPointHit) return@mapNotNull null

                val eraseWhole = mode == EraseMode.WHOLE_STROKE ||
                    (mode == EraseMode.PARTIAL && segmentsToErase.size == stroke.segments.size)

                EraseHit(
                    stroke = stroke,
                    segmentsToErase = if (eraseWhole) stroke.segments.map { it.id }.toSet() else segmentsToErase,
                    eraseWholeStroke = eraseWhole,
                )
            }
    }

    /**
     * Applies partial erase to a stroke, returning a new stroke with erased segments marked.
     * The original stroke is not mutated (immutability for undo/redo).
     */
    fun applyErase(stroke: StrokeObject, segmentsToErase: Set<String>): StrokeObject {
        if (segmentsToErase.isEmpty()) return stroke
        return stroke.copy(
            erasedSegmentIds = stroke.erasedSegmentIds + segmentsToErase,
        )
    }

    /**
     * Returns the visible (non-erased) segments of a stroke.
     */
    fun getVisibleSegments(stroke: StrokeObject): List<StrokeSegment> {
        return stroke.segments.filter { it.id !in stroke.erasedSegmentIds }
    }

    /**
     * Returns true if the stroke has any visible content remaining.
     */
    fun hasVisibleContent(stroke: StrokeObject): Boolean =
        stroke.segments.any { it.id !in stroke.erasedSegmentIds }

    /** True when point is inside rectangle (inclusive). */
    private fun pointInRect(point: NormPoint, rect: NormRect): Boolean =
        point.x >= rect.l && point.x <= rect.r && point.y >= rect.t && point.y <= rect.b

    /** Expands a rect by a per-axis delta on all sides. */
    private fun NormRect.expand(deltaX: Float, deltaY: Float): NormRect =
        NormRect(l - deltaX, t - deltaY, r + deltaX, b + deltaY)
}

/**
 * Smallest normalized radius used for the hit test.
 *
 * A zero radius would make every point infinitely far away in that axis; the
 * floor keeps a hairline eraser usable.
 */
private const val MIN_NORMALIZED_RADIUS: Float = 1e-6f
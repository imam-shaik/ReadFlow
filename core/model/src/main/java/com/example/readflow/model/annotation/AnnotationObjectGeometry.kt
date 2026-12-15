package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Normalized rectangle helpers used by the pure object geometry layer. */
fun NormRect.width(): Float = r - l

fun NormRect.height(): Float = b - t

fun NormRect.centerX(): Float = l + width() / 2f

fun NormRect.centerY(): Float = t + height() / 2f

fun NormRect.isFinite(): Boolean =
    l.isFinite() && t.isFinite() && r.isFinite() && b.isFinite()

/**
 * Pure geometry for annotation objects (F14.1 / ADR-013).
 *
 * Source coordinates are never mutated. A transform is applied around the
 * source bounds center, which keeps move/scale/rotate operations reversible
 * and prevents floating-point drift from accumulating across edits.
 */
object AnnotationObjectGeometry {
    private const val DEGREES_TO_RADIANS: Float = 0.017453292519943295f
    private const val MIN_SCALE: Float = 0.000001f

    /** Untransformed geometry bounds. Fully erased strokes have no bounds. */
    fun sourceBounds(annotationObject: AnnotationObject): NormRect? = when (annotationObject) {
        is StrokeObject -> strokeSourceBounds(annotationObject)
        is ShapeObject -> annotationObject.bounds
        is TextObject -> annotationObject.bounds
        is ImageObject -> annotationObject.bounds
        is StickerObject -> annotationObject.bounds
    }

    /**
     * Stable reference bounds used as a transform pivot.
     *
     * Stroke bounds include erased segments here on purpose: partially erasing
     * an edge must not move the remaining geometry when a scale/rotation is
     * applied later. [sourceBounds] remains the visible-content contract.
     */
    fun transformReferenceBounds(annotationObject: AnnotationObject): NormRect? = when (annotationObject) {
        is StrokeObject -> boundsOfPoints(
            annotationObject.segments
                .asSequence()
                .flatMap { it.points.asSequence() }
                .map { NormPoint(it.x, it.y) }
                .toList(),
        )
        is ShapeObject -> annotationObject.bounds
        is TextObject -> annotationObject.bounds
        is ImageObject -> annotationObject.bounds
        is StickerObject -> annotationObject.bounds
    }

    /** Axis-aligned bounds after the object's explicit transform. */
    fun transformedBounds(annotationObject: AnnotationObject): NormRect? {
        val visibleBounds = sourceBounds(annotationObject) ?: return null
        val referenceBounds = transformReferenceBounds(annotationObject) ?: visibleBounds
        return when (annotationObject) {
            is StrokeObject -> {
                val points = annotationObject.segments
                    .asSequence()
                    .filterNot { it.id in annotationObject.erasedSegmentIds }
                    .flatMap { it.points.asSequence() }
                    .map { transformPoint(NormPoint(it.x, it.y), referenceBounds, annotationObject.transform) }
                    .toList()
                boundsOfPoints(points)
            }

            is ShapeObject,
            is TextObject,
            is ImageObject,
            is StickerObject,
            -> boundsOfPoints(
                listOf(
                    transformPoint(NormPoint(visibleBounds.l, visibleBounds.t), referenceBounds, annotationObject.transform),
                    transformPoint(NormPoint(visibleBounds.r, visibleBounds.t), referenceBounds, annotationObject.transform),
                    transformPoint(NormPoint(visibleBounds.r, visibleBounds.b), referenceBounds, annotationObject.transform),
                    transformPoint(NormPoint(visibleBounds.l, visibleBounds.b), referenceBounds, annotationObject.transform),
                ),
            )
        }
    }

    /** Union of every visible object's transformed bounds. */
    fun bounds(objects: List<AnnotationObject>): NormRect? =
        objects.mapNotNull(::transformedBounds)
            .takeIf { it.isNotEmpty() }
            ?.reduce(::union)

    /**
     * Hit-tests an object in normalized page space. [tolerance] is a
     * normalized radius supplied by the caller so the pure model does not
     * depend on device density or page dimensions.
     */
    fun hitTest(
        annotationObject: AnnotationObject,
        point: NormPoint,
        tolerance: Float,
    ): Boolean {
        require(tolerance >= 0f && tolerance.isFinite()) { "hit tolerance must be finite and non-negative" }
        val source = sourceBounds(annotationObject) ?: return false
        return when (annotationObject) {
            is StrokeObject -> hitTestStroke(annotationObject, point, tolerance)
            is ShapeObject -> hitTestShape(annotationObject, point, tolerance, source)
            is TextObject -> contains(source, inverseTransformPoint(point, source, annotationObject.transform))
            is ImageObject -> contains(source, inverseTransformPoint(point, source, annotationObject.transform))
            is StickerObject -> contains(source, inverseTransformPoint(point, source, annotationObject.transform))
        }
    }

    /** Returns the visually topmost object under [point], if any. */
    fun hitTestTopmost(
        objects: List<AnnotationObject>,
        point: NormPoint,
        tolerance: Float,
    ): AnnotationObject? = orderedForRendering(objects).firstOrNull { annotationObject ->
        hitTest(annotationObject, point, tolerance)
    }

    /** Stable persistence order: bottom to top, then object id. */
    fun orderedForPersistence(objects: List<AnnotationObject>): List<AnnotationObject> =
        objects.sortedWith(compareBy<AnnotationObject> { it.zIndex }.thenBy { it.id })

    /** Stable rendering order: top to bottom, then object id descending. */
    fun orderedForRendering(objects: List<AnnotationObject>): List<AnnotationObject> =
        objects.sortedWith(compareByDescending<AnnotationObject> { it.zIndex }.thenByDescending { it.id })

    /**
     * Stable painting order: bottom to top, then object id ascending.
     *
     * The order is the reverse of [orderedForRendering]: among objects with
     * the same z-index the higher id is the topmost one, so it has to be
     * painted last.
     */
    fun orderedForPainting(objects: List<AnnotationObject>): List<AnnotationObject> =
        objects.sortedWith(compareBy<AnnotationObject> { it.zIndex }.thenBy { it.id })

    /**
     * Moves selected objects to the visual front and renumbers every z-index
     * contiguously. Unknown ids are ignored. Relative order is retained.
     */
    fun bringToFront(
        objects: List<AnnotationObject>,
        selectedIds: Set<String>,
    ): List<AnnotationObject> {
        val ordered = orderedForPersistence(objects)
        val selected = ordered.filter { it.id in selectedIds }
        val remaining = ordered.filterNot { it.id in selectedIds }
        return renumber(remaining + selected)
    }

    /** Moves selected objects to the visual back and renumbers z-indices. */
    fun sendToBack(
        objects: List<AnnotationObject>,
        selectedIds: Set<String>,
    ): List<AnnotationObject> {
        val ordered = orderedForPersistence(objects)
        val selected = ordered.filter { it.id in selectedIds }
        val remaining = ordered.filterNot { it.id in selectedIds }
        return renumber(selected + remaining)
    }

    /** Applies an object's transform to one normalized source point. */
    fun transformPoint(
        point: NormPoint,
        sourceBounds: NormRect,
        transform: ObjectTransform,
    ): NormPoint {
        val centerX = sourceBounds.centerX()
        val centerY = sourceBounds.centerY()
        val scaledX = (point.x - centerX) * transform.scaleX
        val scaledY = (point.y - centerY) * transform.scaleY
        val radians = transform.rotationDegrees * DEGREES_TO_RADIANS
        val cosine = cos(radians)
        val sine = sin(radians)
        val rotatedX = scaledX * cosine - scaledY * sine
        val rotatedY = scaledX * sine + scaledY * cosine
        return NormPoint(
            x = centerX + rotatedX + transform.offsetX,
            y = centerY + rotatedY + transform.offsetY,
        )
    }

    /** Maps a transformed point back into an object's source coordinate space. */
    fun inverseTransformPoint(
        point: NormPoint,
        sourceBounds: NormRect,
        transform: ObjectTransform,
    ): NormPoint {
        val centerX = sourceBounds.centerX()
        val centerY = sourceBounds.centerY()
        val translatedX = point.x - centerX - transform.offsetX
        val translatedY = point.y - centerY - transform.offsetY
        val radians = transform.rotationDegrees * DEGREES_TO_RADIANS
        val cosine = cos(radians)
        val sine = sin(radians)
        val unrotatedX = translatedX * cosine + translatedY * sine
        val unrotatedY = -translatedX * sine + translatedY * cosine
        val scaleX = if (abs(transform.scaleX) < MIN_SCALE) MIN_SCALE else transform.scaleX
        val scaleY = if (abs(transform.scaleY) < MIN_SCALE) MIN_SCALE else transform.scaleY
        return NormPoint(
            x = centerX + unrotatedX / scaleX,
            y = centerY + unrotatedY / scaleY,
        )
    }

    internal fun strokeSourceBounds(annotationObject: StrokeObject): NormRect? = boundsOfPoints(
        annotationObject.segments
            .asSequence()
            .filterNot { it.id in annotationObject.erasedSegmentIds }
            .flatMap { it.points.asSequence() }
            .map { NormPoint(it.x, it.y) }
            .toList(),
    )

    private fun hitTestStroke(
        annotationObject: StrokeObject,
        point: NormPoint,
        tolerance: Float,
    ): Boolean {
        val referenceBounds = transformReferenceBounds(annotationObject) ?: return false
        return annotationObject.segments
            .asSequence()
            .filterNot { it.id in annotationObject.erasedSegmentIds }
            .any { segment ->
                val transformed = segment.points.map {
                    transformPoint(NormPoint(it.x, it.y), referenceBounds, annotationObject.transform)
                }
                if (transformed.size == 1) {
                    distanceToSegment(point, transformed.first(), transformed.first()) <= tolerance
                } else {
                    transformed.zipWithNext().any { (start, end) ->
                        distanceToSegment(point, start, end) <= tolerance
                    }
                }
            }
    }

    private fun hitTestShape(
        annotationObject: ShapeObject,
        point: NormPoint,
        tolerance: Float,
        source: NormRect,
    ): Boolean {
        val local = inverseTransformPoint(point, source, annotationObject.transform)
        val filled = annotationObject.style.fillColorArgb != null
        return when (annotationObject.kind) {
            ShapeKind.LINE,
            ShapeKind.ARROW,
            -> distanceToSegment(
                point = local,
                start = NormPoint(source.l, source.t),
                end = NormPoint(source.r, source.b),
            ) <= tolerance

            ShapeKind.RECTANGLE,
            ShapeKind.ROUNDED_RECTANGLE,
            -> if (filled) {
                contains(source, local)
            } else {
                distanceToRectangleBoundary(local, source) <= tolerance
            }

            ShapeKind.ELLIPSE -> {
                val radiusX = source.width() / 2f
                val radiusY = source.height() / 2f
                if (radiusX <= 0f || radiusY <= 0f) {
                    false
                } else {
                    val normalizedX = (local.x - source.centerX()) / radiusX
                    val normalizedY = (local.y - source.centerY()) / radiusY
                    val distance = sqrt(normalizedX * normalizedX + normalizedY * normalizedY)
                    if (filled) {
                        distance <= 1f
                    } else {
                        abs(distance - 1f) * min(radiusX, radiusY) <= tolerance
                    }
                }
            }

            ShapeKind.TRIANGLE -> {
                val topLeft = NormPoint(source.l, source.t)
                val topRight = NormPoint(source.r, source.t)
                val bottom = NormPoint(source.centerX(), source.b)
                if (filled) {
                    pointInTriangle(local, topLeft, topRight, bottom)
                } else {
                    distanceToSegment(local, topLeft, topRight) <= tolerance ||
                        distanceToSegment(local, topRight, bottom) <= tolerance ||
                        distanceToSegment(local, bottom, topLeft) <= tolerance
                }
            }
        }
    }

    private fun contains(rect: NormRect, point: NormPoint): Boolean =
        point.x >= rect.l && point.x <= rect.r && point.y >= rect.t && point.y <= rect.b

    private fun distanceToRectangleBoundary(point: NormPoint, rect: NormRect): Float {
        if (contains(rect, point)) {
            // An unfilled rectangle is selected on its outline, not its whole
            // interior. Return the distance to the nearest edge.
            return minOf(
                point.x - rect.l,
                rect.r - point.x,
                point.y - rect.t,
                rect.b - point.y,
            )
        }
        val clampedX = point.x.coerceIn(rect.l, rect.r)
        val clampedY = point.y.coerceIn(rect.t, rect.b)
        return hypot(point.x - clampedX, point.y - clampedY)
    }

    private fun distanceToSegment(point: NormPoint, start: NormPoint, end: NormPoint): Float {
        val deltaX = end.x - start.x
        val deltaY = end.y - start.y
        val lengthSquared = deltaX * deltaX + deltaY * deltaY
        if (lengthSquared <= 0f) {
            return hypot(point.x - start.x, point.y - start.y)
        }
        val projection = (
            (point.x - start.x) * deltaX + (point.y - start.y) * deltaY
            ) / lengthSquared
        val clamped = projection.coerceIn(0f, 1f)
        val nearestX = start.x + clamped * deltaX
        val nearestY = start.y + clamped * deltaY
        return hypot(point.x - nearestX, point.y - nearestY)
    }

    private fun pointInTriangle(
        point: NormPoint,
        first: NormPoint,
        second: NormPoint,
        third: NormPoint,
    ): Boolean {
        val firstCross = cross(point, first, second)
        val secondCross = cross(point, second, third)
        val thirdCross = cross(point, third, first)
        val hasNegative = firstCross < 0f || secondCross < 0f || thirdCross < 0f
        val hasPositive = firstCross > 0f || secondCross > 0f || thirdCross > 0f
        return !(hasNegative && hasPositive)
    }

    private fun cross(first: NormPoint, second: NormPoint, third: NormPoint): Float =
        (second.x - first.x) * (third.y - first.y) -
            (second.y - first.y) * (third.x - first.x)

    private fun boundsOfPoints(points: List<NormPoint>): NormRect? {
        if (points.isEmpty()) return null
        var left = points.first().x
        var top = points.first().y
        var right = points.first().x
        var bottom = points.first().y
        points.forEach { point ->
            left = min(left, point.x)
            top = min(top, point.y)
            right = maxOf(right, point.x)
            bottom = maxOf(bottom, point.y)
        }
        return NormRect(left, top, right, bottom)
    }

    private fun union(first: NormRect, second: NormRect): NormRect = NormRect(
        l = min(first.l, second.l),
        t = min(first.t, second.t),
        r = maxOf(first.r, second.r),
        b = maxOf(first.b, second.b),
    )

    private fun renumber(objects: List<AnnotationObject>): List<AnnotationObject> =
        objects.mapIndexed { index, annotationObject ->
            when (annotationObject) {
                is StrokeObject -> annotationObject.copy(zIndex = index)
                is ShapeObject -> annotationObject.copy(zIndex = index)
                is TextObject -> annotationObject.copy(zIndex = index)
                is ImageObject -> annotationObject.copy(zIndex = index)
                is StickerObject -> annotationObject.copy(zIndex = index)
            }
        }
}

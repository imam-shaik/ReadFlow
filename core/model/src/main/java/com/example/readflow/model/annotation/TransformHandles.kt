package com.example.readflow.model.annotation

import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import kotlinx.serialization.Serializable

/**
 * Transform handles and operations for selected objects.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
@Serializable
enum class TransformHandle {
    TOP_LEFT, TOP_CENTER, TOP_RIGHT,
    MIDDLE_LEFT, MIDDLE_RIGHT,
    BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT,
    ROTATE,
    /** Bring to front / send to back are not spatial handles but z-order ops. */
    BRING_TO_FRONT,
    SEND_TO_BACK,
    DUPLICATE,
    DELETE,
}

/**
 * Result of a transform operation.
 */
data class TransformResult(
    val newTransform: ObjectTransform,
    val newBounds: NormRect?,
)

/**
 * Pure transform math for move, resize, rotate, and z-order.
 *
 * All operations are reversible and use the object's center as the pivot
 * for scale/rotate to prevent coordinate drift across undo/redo.
 */
object TransformHandles {

    /** Minimum scale factor to prevent inversion/vanishing. */
    const val MIN_SCALE: Float = 0.05f

    /**
     * Applies a handle drag to an object's transform.
     *
     * @param handle The handle being dragged.
     * @param startBounds The object's bounds in normalized page space BEFORE the drag.
     * @param currentTransform The object's current transform.
     * @param delta The drag delta in normalized page units (0..1).
     * @param pageAspectRatio Page width / height for non-uniform scaling correction.
     * @return New transform and bounds.
     */
    fun applyHandleDrag(
        handle: TransformHandle,
        startBounds: NormRect,
        currentTransform: ObjectTransform,
        delta: NormPoint,
        pageAspectRatio: Float = 1f,
    ): TransformResult {
        return when (handle) {
            TransformHandle.ROTATE -> applyRotation(startBounds, currentTransform, delta)
            TransformHandle.BRING_TO_FRONT,
            TransformHandle.SEND_TO_BACK,
            TransformHandle.DUPLICATE,
            TransformHandle.DELETE -> TransformResult(currentTransform, startBounds)
            else -> applyResize(handle, startBounds, currentTransform, delta, pageAspectRatio)
        }
    }

    /**
     * Applies a pure translation (move) to an object.
     */
    fun applyMove(
        currentTransform: ObjectTransform,
        delta: NormPoint,
    ): ObjectTransform {
        return currentTransform.copy(
            offsetX = currentTransform.offsetX + delta.x,
            offsetY = currentTransform.offsetY + delta.y,
        )
    }

    /**
     * Applies rotation around the object's center.
     * Positive delta.x rotates clockwise (in normalized space).
     */
    private fun applyRotation(
        startBounds: NormRect,
        currentTransform: ObjectTransform,
        delta: NormPoint,
    ): TransformResult {
        // Convert normalized drag delta to rotation angle.
        // A full circle drag across the diagonal ≈ 360 degrees.
        val radius = (startBounds.width() + startBounds.height()) / 4f
        val angleDegrees = if (radius > 0f) {
            (delta.x / radius) * 180f // approx
        } else 0f

        val newRotation = (currentTransform.rotationDegrees + angleDegrees) % 360f
        val newTransform = currentTransform.copy(rotationDegrees = newRotation)
        val newBounds = AnnotationObjectGeometry.transformedBounds(
            startBounds.toObjectAtOrigin().copy(transform = newTransform)
        )
        return TransformResult(newTransform, newBounds)
    }

    /**
     * Applies resize from a specific handle.
     * Scales around the object's center to prevent drift.
     */
    private fun applyResize(
        handle: TransformHandle,
        startBounds: NormRect,
        currentTransform: ObjectTransform,
        delta: NormPoint,
        pageAspectRatio: Float,
    ): TransformResult {
        // The pivot is the center of the original bounds (in normalized space).
        val centerX = (startBounds.l + startBounds.r) / 2f
        val centerY = (startBounds.t + startBounds.b) / 2f

        // Current scale factors.
        val scaleX = currentTransform.scaleX
        val scaleY = currentTransform.scaleY

        // Delta in object-local space (accounting for rotation).
        // For simplicity, we apply delta in page space and convert.
        val cos = kotlin.math.cos(Math.toRadians(currentTransform.rotationDegrees.toDouble())).toFloat()
        val sin = kotlin.math.sin(Math.toRadians(currentTransform.rotationDegrees.toDouble())).toFloat()
        val localDeltaX = delta.x * cos + delta.y * sin
        val localDeltaY = -delta.x * sin + delta.y * cos

        // Compute new scale based on which handle is dragged.
        // Each handle moves the corresponding edge; the opposite edge stays fixed relative to center.
        val halfWidth = startBounds.width() / 2f * scaleX
        val halfHeight = startBounds.height() / 2f * scaleY

        var newScaleX = scaleX
        var newScaleY = scaleY

        when (handle) {
            TransformHandle.TOP_LEFT,
            TransformHandle.BOTTOM_LEFT,
            TransformHandle.MIDDLE_LEFT -> {
                // Left edge moves: scaleX changes based on delta toward/away from center
                val deltaScale = -localDeltaX / halfWidth
                newScaleX = (scaleX + deltaScale).coerceAtLeast(MIN_SCALE)
            }
            TransformHandle.TOP_RIGHT,
            TransformHandle.BOTTOM_RIGHT,
            TransformHandle.MIDDLE_RIGHT -> {
                val deltaScale = localDeltaX / halfWidth
                newScaleX = (scaleX + deltaScale).coerceAtLeast(MIN_SCALE)
            }
            TransformHandle.TOP_CENTER,
            TransformHandle.BOTTOM_CENTER -> {
                // Horizontal center handles don't change scaleX
            }
            TransformHandle.ROTATE,
            TransformHandle.BRING_TO_FRONT,
            TransformHandle.SEND_TO_BACK,
            TransformHandle.DUPLICATE,
            TransformHandle.DELETE -> {
                // Non-resize handles return unchanged
                return TransformResult(currentTransform, startBounds)
            }
        }

        when (handle) {
            TransformHandle.TOP_LEFT,
            TransformHandle.TOP_RIGHT,
            TransformHandle.TOP_CENTER -> {
                val deltaScale = -localDeltaY / halfHeight
                newScaleY = (scaleY + deltaScale).coerceAtLeast(MIN_SCALE)
            }
            TransformHandle.BOTTOM_LEFT,
            TransformHandle.BOTTOM_RIGHT,
            TransformHandle.BOTTOM_CENTER -> {
                val deltaScale = localDeltaY / halfHeight
                newScaleY = (scaleY + deltaScale).coerceAtLeast(MIN_SCALE)
            }
            TransformHandle.MIDDLE_LEFT,
            TransformHandle.MIDDLE_RIGHT -> {
                // Vertical middle handles don't change scaleY
            }
            TransformHandle.ROTATE,
            TransformHandle.BRING_TO_FRONT,
            TransformHandle.SEND_TO_BACK,
            TransformHandle.DUPLICATE,
            TransformHandle.DELETE -> {
                // Non-resize handles return unchanged
                return TransformResult(currentTransform, startBounds)
            }
        }

        // Uniform scale for corner handles to preserve aspect ratio.
        if (handle in uniformScaleHandles) {
            val avgScale = (newScaleX + newScaleY) / 2f
            newScaleX = avgScale
            newScaleY = avgScale
        }

        val newTransform = currentTransform.copy(
            scaleX = newScaleX,
            scaleY = newScaleY,
        )

        // Recompute bounds after transform (at origin, then transform).
        val objectAtOrigin = startBounds.toObjectAtOrigin().copy(transform = newTransform)
        val newBounds = AnnotationObjectGeometry.transformedBounds(objectAtOrigin)

        return TransformResult(newTransform, newBounds)
    }

    private val uniformScaleHandles = setOf(
        TransformHandle.TOP_LEFT, TransformHandle.TOP_RIGHT,
        TransformHandle.BOTTOM_LEFT, TransformHandle.BOTTOM_RIGHT,
    )

    /**
     * Creates an object at origin (0,0) with given bounds for transform testing.
     */
    private fun NormRect.toObjectAtOrigin(): StrokeObject = StrokeObject(
        id = "temp",
        transform = ObjectTransform.IDENTITY,
        zIndex = 0,
        style = StrokeStyle(
            family = StrokeFamily.BALL,
            widthDp = 1f,
            colorArgb = 0,
            opacity = 1f,
            pressureSensitive = false,
        ),
        segments = listOf(StrokeSegment(id = "seg", points = listOf(
            StrokePoint(l, t), StrokePoint(r, b),
        ))),
    )
}
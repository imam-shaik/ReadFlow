package com.example.readflow.feature.reader

import com.example.readflow.model.InkStroke

/**
 * RP-129 (Issue #9): the eraser hit-test used to fire a delete per ink point
 * under the radius, on every motion event of the gesture - and each delete is
 * a full repository read plus a soft-delete write in the ViewModel. This
 * policy reports each stroke at most once per gesture: the caller creates
 * [erased] when the gesture starts, the hit-test asks "which strokes does
 * this event erase", and a stroke already recorded stays recorded until the
 * gesture ends.
 */
internal object InkErasePolicy {

    /**
     * The strokes whose nearest ink point lies within [radiusPx] of the hit
     * at ([hitX], [hitY]) in canvas pixels, excluding strokes [erased] has
     * already recorded in this gesture. Matching strokes are added to
     * [erased], so a stroke hit by ten points across ten motion events
     * produces exactly one delete.
     */
    fun strokesToErase(
        strokes: List<InkStroke>,
        hitX: Float,
        hitY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        radiusPx: Float,
        erased: MutableSet<InkStroke>,
    ): List<InkStroke> = strokes.filter { stroke ->
        stroke.points.any { p ->
            val dx = p.x * canvasWidth - hitX
            val dy = p.y * canvasHeight - hitY
            dx * dx + dy * dy <= radiusPx * radiusPx
        } && erased.add(stroke)
    }
}

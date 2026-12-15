package com.example.readflow.model.annotation

/**
 * Splits a drawn stroke into eraseable segments (F14.2).
 *
 * A partial erase removes whole segments, so a stroke authored as one long
 * polyline could only be erased completely. Chunking the pointer path into
 * short, overlapping segments keeps the un-erased remainder of the stroke
 * intact — the contract the specification calls "a partial erase preserves the
 * un-erased stroke".
 *
 * Consecutive chunks share their boundary point so erasing one chunk never
 * opens a visible gap in the stroke.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
object StrokeChunking {

    /** Default number of pointer samples in one eraseable segment. */
    const val MAX_POINTS_PER_SEGMENT: Int = 8

    /**
     * Splits [points] into segments of at most [maxPoints] samples.
     *
     * Segment ids are derived from [strokeId] and the chunk index, so the same
     * input always produces the same ids (undo/redo and compare-and-set
     * updates rely on stable ids).
     */
    fun chunk(
        strokeId: String,
        points: List<StrokePoint>,
        maxPoints: Int = MAX_POINTS_PER_SEGMENT,
    ): List<StrokeSegment> {
        require(strokeId.isNotBlank()) { "stroke id must not be blank" }
        require(maxPoints >= 2) { "a segment needs at least two samples" }
        if (points.isEmpty()) return emptyList()
        if (points.size <= maxPoints) {
            return listOf(StrokeSegment(id = segmentId(strokeId, 0), points = points))
        }
        val segments = mutableListOf<StrokeSegment>()
        var start = 0
        var index = 0
        while (start < points.size) {
            val end = minOf(start + maxPoints - 1, points.size - 1)
            segments += StrokeSegment(
                id = segmentId(strokeId, index),
                points = points.subList(start, end + 1).toList(),
            )
            if (end == points.lastIndex) break
            // The next chunk starts on the shared boundary point.
            start = end
            index += 1
        }
        return segments
    }

    /** Stable segment id for one chunk of [strokeId]. */
    fun segmentId(strokeId: String, index: Int): String = "$strokeId-seg$index"
}

package com.example.readflow.model.annotation

import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import com.example.readflow.model.PdfAnchor

/**
 * Non-destructive bridge from the legacy `PdfAnchor.ink` representation to the
 * versioned object model (F14.1 / ADR-013).
 *
 * Reading legacy ink never mutates the anchor. New objects use the typed
 * envelope directly; this adapter exists so old drawings remain visible and
 * renderable during the migration.
 */
object LegacyInkAdapter {
    private const val LEGACY_OBJECT_ID_PREFIX: String = "legacy-stroke-"
    private const val LEGACY_SEGMENT_ID_PREFIX: String = "legacy-segment-"

    fun toEnvelope(anchor: PdfAnchor): AnnotationObjectEnvelope =
        toEnvelope(anchor.ink)

    fun toEnvelope(ink: List<InkStroke>): AnnotationObjectEnvelope =
        AnnotationObjectEnvelope(
            objects = ink.mapIndexed { index, stroke ->
                StrokeObject(
                    id = "$LEGACY_OBJECT_ID_PREFIX$index",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = index,
                    style = StrokeStyle(
                        family = StrokeFamily.BALL,
                        widthDp = stroke.widthDp,
                        colorArgb = stroke.colorArgb,
                        opacity = LEGACY_OPACITY,
                        pressureSensitive = false,
                    ),
                    segments = listOf(
                        StrokeSegment(
                            id = "$LEGACY_SEGMENT_ID_PREFIX$index",
                            points = stroke.points.map { point ->
                                StrokePoint(
                                    x = point.x,
                                    y = point.y,
                                    pressure = StrokePoint.DEFAULT_PRESSURE,
                                )
                            },
                        ),
                    ),
                )
            },
        )

    /**
     * Converts active stroke segments back to the legacy representation.
     * This is intentionally lossy for the new pen family/pressure metadata and
     * is used only as a compatibility bridge, never as the primary save path.
     */
    fun toLegacyInk(envelope: AnnotationObjectEnvelope): List<InkStroke> =
        envelope.objects.filterIsInstance<StrokeObject>().flatMap { stroke ->
            stroke.segments
                .filterNot { it.id in stroke.erasedSegmentIds }
                .map { segment ->
                    InkStroke(
                        points = segment.points.map { point -> NormPoint(point.x, point.y) },
                        widthDp = stroke.style.widthDp,
                        colorArgb = stroke.style.colorArgb,
                    )
                }
        }

    private const val LEGACY_OPACITY: Float = 1f
}

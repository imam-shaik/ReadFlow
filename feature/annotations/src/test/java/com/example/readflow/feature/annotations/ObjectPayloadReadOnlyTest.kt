package com.example.readflow.feature.annotations

import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.annotation.AnnotationObjectCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure F14.1 payload classification and row-presentation decisions. */
class ObjectPayloadReadOnlyTest {

    @Test
    fun legacyImageWithPayloadIsClassifiedButOrdinaryImageIsNot() {
        val legacy = annotation(
            type = AnnotationType.IMAGE,
            mediaPath = "/app-private/capture.png",
            payload = "not-json",
        )
        val ordinary = annotation(
            type = AnnotationType.IMAGE,
            mediaPath = "/app-private/capture.png",
            payload = null,
        )

        assertEquals(
            ObjectPayloadReadOnlyReason.MALFORMED,
            legacy.objectPayloadReadOnlyReason(),
        )
        assertNull(ordinary.objectPayloadReadOnlyReason())
    }

    @Test
    fun legacyCaptureAndReadOnlyPayloadAreIndependentAndBothRender() {
        val legacy = annotation(
            type = AnnotationType.IMAGE,
            mediaPath = "/app-private/capture.png",
            payload = "not-json",
        )

        assertEquals(
            AnnotationMediaContentMode.CAPTURE_AND_READ_ONLY,
            legacy.objectMediaContentMode(legacy.objectPayloadReadOnlyReason()),
        )
    }

    @Test
    fun oversizedPayloadIsClassifiedWithoutParsingItsRawText() {
        val payload = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)
        val row = annotation(
            type = AnnotationType.OBJECT,
            mediaPath = null,
            payload = payload,
        )

        assertEquals(
            ObjectPayloadReadOnlyReason.TOO_LARGE,
            row.objectPayloadReadOnlyReason(),
        )
        assertEquals(
            AnnotationMediaContentMode.READ_ONLY,
            row.objectMediaContentMode(row.objectPayloadReadOnlyReason()),
        )
    }

    @Test
    fun ordinaryCaptureAndReadOnlyObjectUseDistinctPresentationModes() {
        val capture = annotation(
            type = AnnotationType.CROP,
            mediaPath = "/app-private/capture.png",
            payload = null,
        )
        val objectRow = annotation(
            type = AnnotationType.OBJECT,
            mediaPath = null,
            payload = """{"schemaVersion":99,"objects":[]}""",
        )

        assertEquals(
            AnnotationMediaContentMode.CAPTURE,
            capture.objectMediaContentMode(capture.objectPayloadReadOnlyReason()),
        )
        assertEquals(
            AnnotationMediaContentMode.READ_ONLY,
            objectRow.objectMediaContentMode(objectRow.objectPayloadReadOnlyReason()),
        )
    }

    private fun annotation(
        type: AnnotationType,
        mediaPath: String?,
        payload: String?,
    ) = Annotation(
        id = "annotation-1",
        bookId = "book-1",
        type = type,
        anchorJson = "{}",
        sortKey = 1.0,
        mediaPath = mediaPath,
        createdAt = 1L,
        updatedAt = 1L,
        objectPayloadJson = payload,
    )
}

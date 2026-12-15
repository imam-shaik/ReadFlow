package com.example.readflow.feature.annotations

import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectPayloadResult

/** Why an annotation's object payload must be presented as read-only. */
enum class ObjectPayloadReadOnlyReason {
    MISSING,
    MALFORMED,
    UNSUPPORTED_VERSION,
    TOO_LARGE,
}

/** Which media/read-only pieces the Annotation Center row must render. */
internal enum class AnnotationMediaContentMode {
    NONE,
    CAPTURE,
    READ_ONLY,
    CAPTURE_AND_READ_ONLY,
}

/**
 * Pure row-presentation decision. A legacy capture and an unusable object
 * payload are independent facts, so a row may need to show both.
 */
internal fun Annotation.objectMediaContentMode(
    readOnlyReason: ObjectPayloadReadOnlyReason?,
): AnnotationMediaContentMode {
    val hasCapture = mediaPath != null &&
        (type == AnnotationType.IMAGE || type == AnnotationType.CROP)
    return when {
        hasCapture && readOnlyReason != null -> AnnotationMediaContentMode.CAPTURE_AND_READ_ONLY
        hasCapture -> AnnotationMediaContentMode.CAPTURE
        readOnlyReason != null -> AnnotationMediaContentMode.READ_ONLY
        else -> AnnotationMediaContentMode.NONE
    }
}

/**
 * Classifies an annotation through the core object codec.
 *
 * A null result means the row has a supported payload and should remain
 * ordinary. The codec's result types are the only source of truth: this
 * feature does not inspect or reinterpret the payload JSON itself.
 */
internal fun Annotation.objectPayloadReadOnlyReason(): ObjectPayloadReadOnlyReason? {
    val payload = objectPayloadJson ?: return when (type) {
        // An OBJECT row without its envelope cannot be interpreted or edited.
        AnnotationType.OBJECT -> ObjectPayloadReadOnlyReason.MISSING
        // Ordinary legacy images/captures have no object payload and remain
        // ordinary rows. If a legacy IMAGE row does carry one, it is judged
        // below exactly like an OBJECT row.
        else -> null
    }
    return when (AnnotationObjectCodec.decode(payload)) {
        is AnnotationObjectPayloadResult.Supported -> null
        is AnnotationObjectPayloadResult.Invalid -> ObjectPayloadReadOnlyReason.MALFORMED
        is AnnotationObjectPayloadResult.UnsupportedVersion ->
            ObjectPayloadReadOnlyReason.UNSUPPORTED_VERSION
        is AnnotationObjectPayloadResult.TooLarge ->
            ObjectPayloadReadOnlyReason.TOO_LARGE
    }
}

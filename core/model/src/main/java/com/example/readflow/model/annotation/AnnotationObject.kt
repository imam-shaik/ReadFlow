package com.example.readflow.model.annotation

import com.example.readflow.model.NormRect
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * F14.1 / ADR-013: versioned authoring-object model.
 *
 * The model is pure Kotlin so geometry and persistence rules can be tested
 * without Android. Object coordinates are normalized to the page (0..1) for
 * PDF. Reflow engines attach the same logical groups to a locator and do not
 * persist a free-floating viewport rectangle (ADR-014).
 */
@Serializable
data class AnnotationObjectEnvelope(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val objects: List<AnnotationObject> = emptyList(),
) {
    init {
        require(schemaVersion > 0) { "schemaVersion must be positive" }
    }

    /**
     * Validates the invariants owned by schema version one. Unknown payload
     * versions are handled by [AnnotationObjectCodec] before this method is
     * called, so a future app can preserve them without interpreting them.
     */
    fun validate() {
        require(schemaVersion == CURRENT_SCHEMA_VERSION) {
            "annotation object schemaVersion $schemaVersion is not supported"
        }

        val duplicateId = objects.groupingBy { it.id }.eachCount().entries
            .firstOrNull { it.value > 1 }
        require(duplicateId == null) {
            "duplicate annotation object id: ${duplicateId?.key}"
        }

        objects.forEach { annotationObject ->
            require(annotationObject.id.isNotBlank()) { "annotation object id must not be blank" }
            require(annotationObject.zIndex >= 0) { "annotation object zIndex must not be negative" }
            annotationObject.transform.validate()
            when (annotationObject) {
                is StrokeObject -> annotationObject.validate()
                is ShapeObject -> annotationObject.validate()
                is TextObject -> annotationObject.validate()
                is ImageObject -> annotationObject.validate()
                is StickerObject -> annotationObject.validate()
            }
        }
    }

    companion object {
        /** The only payload schema written by the Phase 15 implementation. */
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/** Common identity, transform, and ordering contract for every object kind. */
@Serializable
sealed interface AnnotationObject {
    val id: String
    val transform: ObjectTransform
    val zIndex: Int
}

/**
 * Explicit object transform. Offsets are normalized page units. Scale and
 * rotation are applied around the source geometry's center, so source points
 * remain immutable and undo/redo cannot accumulate coordinate drift.
 */
@Serializable
data class ObjectTransform(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDegrees: Float = 0f,
) {
    fun validate() {
        require(offsetX.isFinite() && offsetY.isFinite()) { "transform offset must be finite" }
        require(scaleX.isFinite() && scaleY.isFinite()) { "transform scale must be finite" }
        require(scaleX > 0f && scaleY > 0f) { "transform scale must be positive" }
        require(rotationDegrees.isFinite()) { "transform rotation must be finite" }
    }

    companion object {
        val IDENTITY: ObjectTransform = ObjectTransform()
    }
}

@Serializable
enum class StrokeFamily {
    BALL,
    PENCIL,
    CALLIGRAPHY,
    FELT,
    FLAT_HIGHLIGHTER,
    ROUND_HIGHLIGHTER,
}

@Serializable
data class StrokeStyle(
    val family: StrokeFamily,
    val widthDp: Float,
    val colorArgb: Int,
    val opacity: Float,
    val pressureSensitive: Boolean,
)

@Serializable
data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = DEFAULT_PRESSURE,
) {
    companion object {
        const val DEFAULT_PRESSURE: Float = 1f
    }
}

@Serializable
data class StrokeSegment(
    val id: String,
    val points: List<StrokePoint>,
)

@Serializable
@SerialName("stroke")
data class StrokeObject(
    override val id: String,
    override val transform: ObjectTransform = ObjectTransform.IDENTITY,
    override val zIndex: Int = 0,
    val style: StrokeStyle,
    val segments: List<StrokeSegment>,
    val erasedSegmentIds: Set<String> = emptySet(),
) : AnnotationObject {
    internal fun validate() {
        require(style.widthDp > 0f && style.widthDp.isFinite()) { "stroke width must be positive" }
        require(style.opacity in 0f..1f) { "stroke opacity must be in 0..1" }
        require(segments.isNotEmpty()) { "stroke must contain at least one segment" }
        val duplicateSegmentId = segments.groupingBy { it.id }.eachCount().entries
            .firstOrNull { it.value > 1 }
        require(duplicateSegmentId == null) {
            "duplicate stroke segment id: ${duplicateSegmentId?.key}"
        }
        require(erasedSegmentIds.all { erased -> segments.any { it.id == erased } }) {
            "erased stroke segment does not exist"
        }
        segments.forEach { segment ->
            require(segment.id.isNotBlank()) { "stroke segment id must not be blank" }
            require(segment.points.isNotEmpty()) { "stroke segment must contain a point" }
            segment.points.forEach { point ->
                require(point.x.isFinite() && point.y.isFinite()) { "stroke point must be finite" }
                require(point.pressure in 0f..1f) { "stroke pressure must be in 0..1" }
            }
        }
    }
}

@Serializable
enum class ShapeKind {
    LINE,
    ARROW,
    RECTANGLE,
    ROUNDED_RECTANGLE,
    ELLIPSE,
    TRIANGLE,
}

@Serializable
data class ShapeStyle(
    val strokeColorArgb: Int,
    val fillColorArgb: Int?,
    val strokeWidthDp: Float,
    val opacity: Float,
)

@Serializable
@SerialName("shape")
data class ShapeObject(
    override val id: String,
    override val transform: ObjectTransform = ObjectTransform.IDENTITY,
    override val zIndex: Int = 0,
    val kind: ShapeKind,
    val bounds: NormRect,
    val style: ShapeStyle,
) : AnnotationObject {
    internal fun validate() {
        require(bounds.isFinite() && bounds.width() >= 0f && bounds.height() >= 0f) {
            "shape bounds are invalid"
        }
        require(style.strokeWidthDp > 0f && style.strokeWidthDp.isFinite()) {
            "shape stroke width must be positive"
        }
        require(style.opacity in 0f..1f) { "shape opacity must be in 0..1" }
    }
}

@Serializable
enum class TextAlignment {
    START,
    CENTER,
    END,
}

@Serializable
data class TextStyle(
    val colorArgb: Int,
    val fontSizeSp: Float,
    val fontFamily: String?,
    val bold: Boolean,
    val italic: Boolean,
    val backgroundColorArgb: Int?,
    val alignment: TextAlignment,
)

@Serializable
@SerialName("text")
data class TextObject(
    override val id: String,
    override val transform: ObjectTransform = ObjectTransform.IDENTITY,
    override val zIndex: Int = 0,
    val bounds: NormRect,
    val text: String,
    val style: TextStyle,
) : AnnotationObject {
    internal fun validate() {
        require(bounds.isFinite() && bounds.width() >= 0f && bounds.height() >= 0f) {
            "text bounds are invalid"
        }
        require(style.fontSizeSp > 0f && style.fontSizeSp.isFinite()) {
            "text font size must be positive"
        }
    }
}

@Serializable
@SerialName("image")
data class ImageObject(
    override val id: String,
    override val transform: ObjectTransform = ObjectTransform.IDENTITY,
    override val zIndex: Int = 0,
    val bounds: NormRect,
    val mediaRef: String,
    val opacity: Float,
) : AnnotationObject {
    internal fun validate() {
        require(bounds.isFinite() && bounds.width() >= 0f && bounds.height() >= 0f) {
            "image bounds are invalid"
        }
        require(AnnotationMediaReference.isCanonical(mediaRef)) {
            "image media reference must be a canonical portable relative reference"
        }
        require(opacity in 0f..1f) { "image opacity must be in 0..1" }
    }
}

@Serializable
@SerialName("sticker")
data class StickerObject(
    override val id: String,
    override val transform: ObjectTransform = ObjectTransform.IDENTITY,
    override val zIndex: Int = 0,
    val bounds: NormRect,
    val mediaRef: String,
    val opacity: Float,
) : AnnotationObject {
    internal fun validate() {
        require(bounds.isFinite() && bounds.width() >= 0f && bounds.height() >= 0f) {
            "sticker bounds are invalid"
        }
        require(AnnotationMediaReference.isCanonical(mediaRef)) {
            "sticker media reference must be a canonical portable relative reference"
        }
        require(opacity in 0f..1f) { "sticker opacity must be in 0..1" }
    }
}

/** Result of decoding a persisted object payload without losing its raw text. */
sealed interface AnnotationObjectPayloadResult {
    data class Supported(val envelope: AnnotationObjectEnvelope) : AnnotationObjectPayloadResult

    data class UnsupportedVersion(
        val schemaVersion: Int?,
        val rawJson: String,
    ) : AnnotationObjectPayloadResult

    data class Invalid(
        val rawJson: String,
        val reason: String,
    ) : AnnotationObjectPayloadResult

    /** The payload exceeds the bounded size that this build may parse. */
    data class TooLarge(
        val rawJson: String,
        val maximumBytes: Int,
    ) : AnnotationObjectPayloadResult
}

/**
 * Version-aware JSON codec. Unknown versions and malformed text are returned
 * as data so the data layer can preserve them verbatim and show a recoverable
 * unsupported state (ADR-013).
 */
object AnnotationObjectCodec {
    /**
     * Maximum UTF-8 payload size that this build may parse or write.
     *
     * Android's default CursorWindow is 2 MiB. A half-MiB supported payload
     * leaves ample room for the rest of an annotation row and the cursor's own
     * metadata, so a valid vector group remains readable through Room. The byte bound also
     * prevents a restored hostile payload from causing an unbounded JSON-tree
     * allocation. Oversized data remains raw, exportable, and read-only.
     */
    const val MAX_RAW_JSON_BYTES: Int = 512 * 1024

    /**
     * Maximum raw payload that may enter Room or a restored backup.
     *
     * This is larger than the supported-payload limit so a recoverable
     * `TooLarge` row can still be read and exported, but remains below Android's
     * default 2 MiB CursorWindow. Larger raw text is rejected before a database
     * mutation instead of creating a row that Room cannot read back.
     */
    const val MAX_STORABLE_RAW_JSON_BYTES: Int = 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(envelope: AnnotationObjectEnvelope): String {
        envelope.validate()
        val encoded = json.encodeToString(AnnotationObjectEnvelope.serializer(), envelope)
        val encodedBytes = encoded.utf8ByteCount()
        require(encodedBytes <= MAX_RAW_JSON_BYTES) {
            "annotation object payload exceeds $MAX_RAW_JSON_BYTES UTF-8 bytes"
        }
        return encoded
    }

    fun decode(rawJson: String): AnnotationObjectPayloadResult {
        // The character check is an allocation-free upper bound. Only a string
        // already below that bound is measured in UTF-8 bytes.
        if (rawJson.length > MAX_RAW_JSON_BYTES || rawJson.utf8ByteCount() > MAX_RAW_JSON_BYTES) {
            return AnnotationObjectPayloadResult.TooLarge(
                rawJson = rawJson,
                maximumBytes = MAX_RAW_JSON_BYTES,
            )
        }
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrElse { error ->
            return AnnotationObjectPayloadResult.Invalid(
                rawJson = rawJson,
                reason = error.message ?: "invalid JSON",
            )
        }
        val rootObject = root as? JsonObject ?: return AnnotationObjectPayloadResult.Invalid(
            rawJson = rawJson,
            reason = "payload root must be an object",
        )
        val version = (rootObject["schemaVersion"] as? JsonPrimitive)?.intOrNull
        if (version == null || version <= 0) {
            return AnnotationObjectPayloadResult.Invalid(
                rawJson = rawJson,
                reason = "payload schemaVersion must be a positive integer",
            )
        }
        if (version != AnnotationObjectEnvelope.CURRENT_SCHEMA_VERSION) {
            return AnnotationObjectPayloadResult.UnsupportedVersion(
                schemaVersion = version,
                rawJson = rawJson,
            )
        }

        return runCatching {
            val envelope = json.decodeFromJsonElement(
                AnnotationObjectEnvelope.serializer(),
                rootObject,
            )
            envelope.validate()
            AnnotationObjectPayloadResult.Supported(envelope)
        }.getOrElse { error ->
            AnnotationObjectPayloadResult.Invalid(
                rawJson = rawJson,
                reason = error.message ?: "invalid annotation object payload",
            )
        }
    }

    /**
     * True when raw payload text is small enough to persist in an annotation
     * row and read back through Android's CursorWindow.
     */
    fun isStorable(rawJson: String): Boolean {
        if (rawJson.length > MAX_STORABLE_RAW_JSON_BYTES) return false
        return rawJson.utf8ByteCount() <= MAX_STORABLE_RAW_JSON_BYTES
    }
}

/** UTF-8 size used for the persistence-safe payload boundary. */
private fun String.utf8ByteCount(): Int = toByteArray(Charsets.UTF_8).size

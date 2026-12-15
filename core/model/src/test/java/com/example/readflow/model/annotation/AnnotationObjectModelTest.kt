package com.example.readflow.model.annotation

import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import com.example.readflow.model.PdfAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.1 / ADR-013: versioned object model, geometry, ordering, legacy adapter. */
class AnnotationObjectModelTest {

    private val strokeStyle = StrokeStyle(
        family = StrokeFamily.BALL,
        widthDp = 4f,
        colorArgb = 0xFF123456.toInt(),
        opacity = 1f,
        pressureSensitive = false,
    )

    private fun stroke(
        id: String,
        zIndex: Int,
        points: List<StrokePoint>,
        segments: List<StrokeSegment> = listOf(StrokeSegment(id = "$id-segment", points = points)),
        erasedSegmentIds: Set<String> = emptySet(),
        transform: ObjectTransform = ObjectTransform.IDENTITY,
    ) = StrokeObject(
        id = id,
        transform = transform,
        zIndex = zIndex,
        style = strokeStyle,
        segments = segments,
        erasedSegmentIds = erasedSegmentIds,
    )

    private fun rectangle(
        id: String,
        zIndex: Int,
        bounds: NormRect,
        transform: ObjectTransform = ObjectTransform.IDENTITY,
        fillColorArgb: Int? = 0x33000000,
    ) = ShapeObject(
        id = id,
        transform = transform,
        zIndex = zIndex,
        kind = ShapeKind.RECTANGLE,
        bounds = bounds,
        style = ShapeStyle(
            strokeColorArgb = 0xFF000000.toInt(),
            fillColorArgb = fillColorArgb,
            strokeWidthDp = 2f,
            opacity = 1f,
        ),
    )

    @Test
    fun `supported envelope round trips every object variant`() {
        val envelope = AnnotationObjectEnvelope(
            schemaVersion = AnnotationObjectEnvelope.CURRENT_SCHEMA_VERSION,
            objects = listOf(
                stroke(
                    id = "stroke",
                    zIndex = 4,
                    points = listOf(StrokePoint(0.1f, 0.2f), StrokePoint(0.2f, 0.3f)),
                ),
                rectangle(
                    id = "shape",
                    zIndex = 3,
                    bounds = NormRect(0.2f, 0.2f, 0.4f, 0.3f),
                ),
                TextObject(
                    id = "text",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 2,
                    bounds = NormRect(0.1f, 0.1f, 0.5f, 0.2f),
                    text = "Hello **world**",
                    style = TextStyle(
                        colorArgb = 0xFF000000.toInt(),
                        fontSizeSp = 16f,
                        fontFamily = null,
                        bold = false,
                        italic = false,
                        backgroundColorArgb = null,
                        alignment = TextAlignment.START,
                    ),
                ),
                ImageObject(
                    id = "image",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 1,
                    bounds = NormRect(0.1f, 0.3f, 0.3f, 0.5f),
                    mediaRef = "annotations/book/image.webp",
                    opacity = 1f,
                ),
                StickerObject(
                    id = "sticker",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 0,
                    bounds = NormRect(0.6f, 0.6f, 0.7f, 0.7f),
                    mediaRef = "stickers/check.svg",
                    opacity = 1f,
                ),
            ),
        )

        val encoded = AnnotationObjectCodec.encode(envelope)
        val decoded = AnnotationObjectCodec.decode(encoded)

        assertTrue(decoded is AnnotationObjectPayloadResult.Supported)
        decoded as AnnotationObjectPayloadResult.Supported
        assertEquals(envelope, decoded.envelope)
        assertTrue(encoded.contains("\"schemaVersion\":1"))
    }

    @Test
    fun `encoding rejects every schema version other than version one`() {
        listOf(2, 3, 99, Int.MAX_VALUE).forEach { unsupportedVersion ->
            val envelope = AnnotationObjectEnvelope(
                schemaVersion = unsupportedVersion,
                objects = emptyList(),
            )

            val error = runCatching { AnnotationObjectCodec.encode(envelope) }.exceptionOrNull()

            assertNotNull("version $unsupportedVersion must be rejected", error)
            assertTrue("version $unsupportedVersion must be rejected", error is IllegalArgumentException)
        }
    }

    @Test
    fun `zero and negative schema versions are rejected at construction`() {
        listOf(0, -1, Int.MIN_VALUE).forEach { invalidVersion ->
            val error = runCatching {
                AnnotationObjectEnvelope(
                    schemaVersion = invalidVersion,
                    objects = emptyList(),
                )
            }.exceptionOrNull()

            assertNotNull("version $invalidVersion must be rejected", error)
            assertTrue("version $invalidVersion must be rejected", error is IllegalArgumentException)
        }
    }

    @Test
    fun `oversized raw payload is bounded and preserved without parsing`() {
        val raw = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)

        val result = AnnotationObjectCodec.decode(raw)

        assertTrue(result is AnnotationObjectPayloadResult.TooLarge)
        result as AnnotationObjectPayloadResult.TooLarge
        assertEquals(raw, result.rawJson)
        assertEquals(AnnotationObjectCodec.MAX_RAW_JSON_BYTES, result.maximumBytes)
    }

    @Test
    fun `storage limit keeps recoverable oversized data below Android cursor size`() {
        val recoverable = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)
        val unstorable = "x".repeat(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES + 1)

        assertTrue(AnnotationObjectCodec.isStorable(recoverable))
        assertFalse(AnnotationObjectCodec.isStorable(unstorable))
    }

    @Test
    fun `payload limit counts UTF-8 bytes and not characters`() {
        // Three UTF-8 bytes per character: the character count stays far
        // below the limit while the byte count crosses it.
        val multibyte = MULTIBYTE_CHARACTER.repeat(
            AnnotationObjectCodec.MAX_RAW_JSON_BYTES / MULTIBYTE_CHARACTER_BYTES + 1,
        )
        assertTrue(
            "the character count alone would stay below the limit",
            multibyte.length <= AnnotationObjectCodec.MAX_RAW_JSON_BYTES,
        )

        val result = AnnotationObjectCodec.decode(multibyte)

        assertTrue("multibyte payload must be rejected by byte count", result is AnnotationObjectPayloadResult.TooLarge)
    }

    @Test
    fun `payload exactly at the UTF-8 byte limit is still parsed`() {
        val raw = jsonAtExactByteLength(AnnotationObjectCodec.MAX_RAW_JSON_BYTES)

        assertEquals(AnnotationObjectCodec.MAX_RAW_JSON_BYTES, raw.toByteArray(Charsets.UTF_8).size)
        assertTrue(
            "a payload exactly at the limit must not be treated as oversized",
            AnnotationObjectCodec.decode(raw) is AnnotationObjectPayloadResult.Supported,
        )
    }

    @Test
    fun `storage limit counts UTF-8 bytes and not characters`() {
        val exactly = textAtExactByteLength(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES)
        val oneByteTooMuch = textAtExactByteLength(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES + 1)
        val multibyteOnly = MULTIBYTE_CHARACTER.repeat(
            AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES / MULTIBYTE_CHARACTER_BYTES + 1,
        )

        assertTrue("exactly the storage ceiling is storable", AnnotationObjectCodec.isStorable(exactly))
        assertFalse("one byte over the ceiling is not storable", AnnotationObjectCodec.isStorable(oneByteTooMuch))
        assertTrue(
            "the character count alone would stay below the ceiling",
            multibyteOnly.length <= AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES,
        )
        assertFalse("multibyte text over the ceiling is not storable", AnnotationObjectCodec.isStorable(multibyteOnly))
    }

    @Test
    fun `encoding rejects a payload larger than the bounded payload contract`() {
        val envelope = AnnotationObjectEnvelope(
            objects = listOf(
                TextObject(
                    id = "oversized",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 0,
                    bounds = NormRect(0f, 0f, 1f, 1f),
                    text = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES),
                    style = TextStyle(
                        colorArgb = 0xFF000000.toInt(),
                        fontSizeSp = 16f,
                        fontFamily = null,
                        bold = false,
                        italic = false,
                        backgroundColorArgb = null,
                        alignment = TextAlignment.START,
                    ),
                ),
            ),
        )

        val error = runCatching { AnnotationObjectCodec.encode(envelope) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `newer schema is preserved as unsupported instead of being decoded as version one`() {
        val raw = """{"schemaVersion":99,"objects":[]}"""

        val result = AnnotationObjectCodec.decode(raw)

        assertTrue(result is AnnotationObjectPayloadResult.UnsupportedVersion)
        result as AnnotationObjectPayloadResult.UnsupportedVersion
        assertEquals(99, result.schemaVersion)
        assertEquals(raw, result.rawJson)
    }

    @Test
    fun `version two raw payload remains unsupported and is preserved verbatim`() {
        val raw = """{"schemaVersion":2,"objects":[]}"""

        val result = AnnotationObjectCodec.decode(raw)

        assertTrue(result is AnnotationObjectPayloadResult.UnsupportedVersion)
        result as AnnotationObjectPayloadResult.UnsupportedVersion
        assertEquals(2, result.schemaVersion)
        assertEquals(raw, result.rawJson)
    }

    @Test
    fun `malformed payload is reported without throwing`() {
        val result = AnnotationObjectCodec.decode("not-json")

        assertTrue(result is AnnotationObjectPayloadResult.Invalid)
        result as AnnotationObjectPayloadResult.Invalid
        assertEquals("not-json", result.rawJson)
        assertTrue(result.reason.isNotBlank())
    }

    @Test
    fun `translation and scale are applied around source bounds center`() {
        val shape = rectangle(
            id = "shape",
            zIndex = 0,
            bounds = NormRect(0.2f, 0.2f, 0.4f, 0.4f),
            transform = ObjectTransform(
                offsetX = 0.1f,
                offsetY = 0.05f,
                scaleX = 2f,
                scaleY = 2f,
                rotationDegrees = 0f,
            ),
        )

        val bounds = AnnotationObjectGeometry.transformedBounds(shape)

        assertNotNull(bounds)
        bounds!!
        assertEquals(0.2f, bounds.l, FLOAT_TOLERANCE)
        assertEquals(0.15f, bounds.t, FLOAT_TOLERANCE)
        assertEquals(0.6f, bounds.r, FLOAT_TOLERANCE)
        assertEquals(0.55f, bounds.b, FLOAT_TOLERANCE)
    }

    @Test
    fun `ninety degree rotation preserves size in transformed bounds`() {
        val shape = rectangle(
            id = "shape",
            zIndex = 0,
            bounds = NormRect(0.4f, 0.4f, 0.6f, 0.5f),
            transform = ObjectTransform(rotationDegrees = 90f),
        )

        val bounds = AnnotationObjectGeometry.transformedBounds(shape)

        assertNotNull(bounds)
        bounds!!
        assertEquals(0.1f, bounds.width(), FLOAT_TOLERANCE)
        assertEquals(0.2f, bounds.height(), FLOAT_TOLERANCE)
        assertEquals(0.5f, bounds.centerX(), FLOAT_TOLERANCE)
        assertEquals(0.45f, bounds.centerY(), FLOAT_TOLERANCE)
    }

    @Test
    fun `erased stroke segments are excluded from bounds and hit testing`() {
        val kept = StrokeSegment(
            id = "kept",
            points = listOf(StrokePoint(0.1f, 0.1f), StrokePoint(0.2f, 0.1f)),
        )
        val erased = StrokeSegment(
            id = "erased",
            points = listOf(StrokePoint(0.8f, 0.8f), StrokePoint(0.9f, 0.8f)),
        )
        val annotationObject = stroke(
            id = "stroke",
            zIndex = 0,
            points = emptyList(),
            segments = listOf(kept, erased),
            erasedSegmentIds = setOf(erased.id),
        )

        val bounds = AnnotationObjectGeometry.sourceBounds(annotationObject)

        assertNotNull(bounds)
        assertEquals(0.1f, bounds!!.l, FLOAT_TOLERANCE)
        assertEquals(0.2f, bounds!!.r, FLOAT_TOLERANCE)
        assertFalse(AnnotationObjectGeometry.hitTest(annotationObject, NormPoint(0.85f, 0.8f), 0.02f))
        assertTrue(AnnotationObjectGeometry.hitTest(annotationObject, NormPoint(0.15f, 0.1f), 0.02f))
    }

    @Test
    fun `topmost hit uses z order then stable object id`() {
        val lower = rectangle("a", zIndex = 3, bounds = NormRect(0.1f, 0.1f, 0.5f, 0.5f))
        val upper = rectangle("b", zIndex = 4, bounds = NormRect(0.1f, 0.1f, 0.5f, 0.5f))
        val tie = rectangle("c", zIndex = 4, bounds = NormRect(0.1f, 0.1f, 0.5f, 0.5f))

        val selected = AnnotationObjectGeometry.hitTestTopmost(
            objects = listOf(lower, upper, tie),
            point = NormPoint(0.2f, 0.2f),
            tolerance = 0.01f,
        )

        assertEquals("c", selected?.id)
    }

    @Test
    fun `bring to front and send to back are deterministic and reversible`() {
        val objects = listOf(
            rectangle("a", zIndex = 0, bounds = NormRect(0.1f, 0.1f, 0.2f, 0.2f)),
            rectangle("b", zIndex = 1, bounds = NormRect(0.2f, 0.2f, 0.3f, 0.3f)),
            rectangle("c", zIndex = 2, bounds = NormRect(0.3f, 0.3f, 0.4f, 0.4f)),
        )

        val front = AnnotationObjectGeometry.bringToFront(objects, setOf("a"))
        assertEquals(listOf("b", "c", "a"), front.map { it.id })

        val back = AnnotationObjectGeometry.sendToBack(front, setOf("a"))
        assertEquals(listOf("a", "b", "c"), back.map { it.id })
        assertEquals(listOf(0, 1, 2), back.map { it.zIndex })
    }

    @Test
    fun `duplicate object ids are rejected by validation`() {
        val envelope = AnnotationObjectEnvelope(
            objects = listOf(
                rectangle("same", zIndex = 0, bounds = NormRect(0.1f, 0.1f, 0.2f, 0.2f)),
                rectangle("same", zIndex = 1, bounds = NormRect(0.2f, 0.2f, 0.3f, 0.3f)),
            ),
        )

        val error = runCatching { envelope.validate() }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `legacy ink adapter preserves geometry and remains non destructive`() {
        val legacy = listOf(
            InkStroke(
                points = listOf(NormPoint(0.1f, 0.2f), NormPoint(0.3f, 0.4f)),
                widthDp = 5f,
                colorArgb = 0xFFAABBCC.toInt(),
            ),
        )
        val anchor = PdfAnchor(page = 2, rects = emptyList(), quote = null, ink = legacy)

        val envelope = LegacyInkAdapter.toEnvelope(anchor)

        assertEquals(AnnotationObjectEnvelope.CURRENT_SCHEMA_VERSION, envelope.schemaVersion)
        assertEquals(1, envelope.objects.size)
        val annotationObject = envelope.objects.single() as StrokeObject
        assertEquals(legacy.first().widthDp, annotationObject.style.widthDp)
        assertEquals(legacy.first().colorArgb, annotationObject.style.colorArgb)
        assertEquals(
            legacy.first().points.map { NormPoint(it.x, it.y) },
            annotationObject.segments.single().points.map { NormPoint(it.x, it.y) },
        )
        assertEquals(legacy, anchor.ink)
        assertTrue(LegacyInkAdapter.toEnvelope(anchor).objects.isNotEmpty())
    }

    @Test
    fun `unfilled rectangle is hit on its outline rather than its interior`() {
        val outline = rectangle(
            id = "outline",
            zIndex = 0,
            bounds = NormRect(0.2f, 0.2f, 0.6f, 0.6f),
            fillColorArgb = null,
        )

        assertFalse(AnnotationObjectGeometry.hitTest(outline, NormPoint(0.4f, 0.4f), 0.01f))
        assertTrue(AnnotationObjectGeometry.hitTest(outline, NormPoint(0.2f, 0.4f), 0.01f))
    }

    @Test
    fun `partial erase does not change the stable transform pivot`() {
        val erased = StrokeSegment(
            id = "erased",
            points = listOf(StrokePoint(0.1f, 0.1f), StrokePoint(0.2f, 0.1f)),
        )
        val kept = StrokeSegment(
            id = "kept",
            points = listOf(StrokePoint(0.5f, 0.1f), StrokePoint(0.9f, 0.1f)),
        )
        val annotationObject = stroke(
            id = "stroke",
            zIndex = 0,
            points = emptyList(),
            segments = listOf(erased, kept),
            erasedSegmentIds = setOf(erased.id),
            transform = ObjectTransform(offsetX = 0.1f, scaleX = 2f),
        )

        val bounds = AnnotationObjectGeometry.transformedBounds(annotationObject)

        assertNotNull(bounds)
        // The original reference bounds are x=0.1..0.9 (centre 0.5). Scaling
        // the remaining x=0.5..0.9 segment around that centre gives x=0.5..1.3
        // before the +0.1 translation.
        assertEquals(0.6f, bounds!!.l, FLOAT_TOLERANCE)
        assertEquals(1.4f, bounds!!.r, FLOAT_TOLERANCE)
    }

    @Test
    fun `missing schema version is malformed rather than unsupported`() {
        val result = AnnotationObjectCodec.decode("""{"objects":[]}""")

        assertTrue(result is AnnotationObjectPayloadResult.Invalid)
        result as AnnotationObjectPayloadResult.Invalid
        assertTrue(result.reason.contains("schemaVersion"))
    }

    @Test
    fun `empty group has null bounds and cannot be hit`() {
        val envelope = AnnotationObjectEnvelope(objects = emptyList())

        assertNull(AnnotationObjectGeometry.bounds(envelope.objects))
        assertNull(AnnotationObjectGeometry.hitTestTopmost(envelope.objects, NormPoint(0.5f, 0.5f), 0.01f))
    }

    /** Builds text whose UTF-8 encoding is exactly [byteLength] bytes long. */
    private fun textAtExactByteLength(byteLength: Int): String {
        require(byteLength >= 0) { "byteLength must not be negative" }
        val fullCharacters = byteLength / MULTIBYTE_CHARACTER_BYTES
        val remainder = byteLength % MULTIBYTE_CHARACTER_BYTES
        return MULTIBYTE_CHARACTER.repeat(fullCharacters) + "a".repeat(remainder)
    }

    /**
     * Builds a supported payload whose UTF-8 encoding is exactly
     * [byteLength] bytes long. The padding lives in an unknown field, which
     * the codec ignores, so the payload still decodes as version one.
     */
    private fun jsonAtExactByteLength(byteLength: Int): String {
        val prefix = """{"schemaVersion":1,"objects":[],"padding":"""
        val suffix = """}"""
        val paddingLength = byteLength - prefix.toByteArray(Charsets.UTF_8).size -
            suffix.toByteArray(Charsets.UTF_8).size
        require(paddingLength >= 0) { "byteLength is too small for the payload envelope" }
        return prefix + "a".repeat(paddingLength) + suffix
    }

    private companion object {
        const val FLOAT_TOLERANCE = 0.0001f

        /**
         * A character that needs three bytes in UTF-8. The escape keeps the
         * source file pure ASCII, so the test never depends on the compiler's
         * platform source encoding.
         */
        const val MULTIBYTE_CHARACTER = "\u20AC"
        const val MULTIBYTE_CHARACTER_BYTES = 3
    }
}

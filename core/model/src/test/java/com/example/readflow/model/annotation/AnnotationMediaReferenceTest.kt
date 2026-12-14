package com.example.readflow.model.annotation

import com.example.readflow.model.NormRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Portable media-reference contract shared by image and sticker objects. */
class AnnotationMediaReferenceTest {

    @Test
    fun `safe nested reference is canonical and both media variants encode`() {
        val reference = "book-1/group-1/image.webp"

        assertEquals(reference, AnnotationMediaReference.normalize(reference))
        assertTrue(AnnotationMediaReference.isCanonical(reference))
        assertTrue(AnnotationMediaReference.isCanonical("a/b/c/d/e/f/g/h"))
        assertTrue(AnnotationMediaReference.isCanonical("x".repeat(AnnotationMediaReference.MAX_LENGTH)))

        val envelope = AnnotationObjectEnvelope(
            objects = listOf(
                image(reference),
                sticker("stickers/check.svg"),
            ),
        )

        val encoded = AnnotationObjectCodec.encode(envelope)
        val decoded = AnnotationObjectCodec.decode(encoded)

        assertTrue(decoded is AnnotationObjectPayloadResult.Supported)
        assertEquals(envelope, (decoded as AnnotationObjectPayloadResult.Supported).envelope)
    }

    @Test
    fun `content uri reference is rejected`() {
        assertRejected("content://media/external/images/1")
    }

    @Test
    fun `absolute reference is rejected`() {
        assertRejected("/absolute/image.webp")
        assertRejected("C:/absolute/image.webp")
    }

    @Test
    fun `parent traversal reference is rejected`() {
        assertRejected("../outside.webp")
        assertRejected("book/../outside.webp")
    }

    @Test
    fun `reference deeper than eight segments is rejected`() {
        assertRejected("a/b/c/d/e/f/g/h/i.webp")
    }

    @Test
    fun `malformed and dotfile segments are rejected`() {
        assertRejected("book//image.webp")
        assertRejected("book/./image.webp")
        assertRejected("book/.hidden/image.webp")
        assertRejected("book/image name.webp")
        assertRejected("book\\image.webp")
    }

    @Test
    fun `blank and overlong references are rejected`() {
        assertRejected("   ")
        assertRejected("x".repeat(AnnotationMediaReference.MAX_LENGTH + 1))
    }

    private fun assertRejected(reference: String) {
        assertNull(AnnotationMediaReference.normalize(reference))
        assertFalse(AnnotationMediaReference.isCanonical(reference))

        val imageError = runCatching {
            AnnotationObjectCodec.encode(AnnotationObjectEnvelope(objects = listOf(image(reference))))
        }.exceptionOrNull()
        val stickerError = runCatching {
            AnnotationObjectCodec.encode(AnnotationObjectEnvelope(objects = listOf(sticker(reference))))
        }.exceptionOrNull()

        assertTrue(imageError is IllegalArgumentException)
        assertTrue(stickerError is IllegalArgumentException)
    }

    private fun image(reference: String) = ImageObject(
        id = "image",
        transform = ObjectTransform.IDENTITY,
        zIndex = 0,
        bounds = NormRect(0f, 0f, 0.2f, 0.2f),
        mediaRef = reference,
        opacity = 1f,
    )

    private fun sticker(reference: String) = StickerObject(
        id = "sticker",
        transform = ObjectTransform.IDENTITY,
        zIndex = 1,
        bounds = NormRect(0.2f, 0f, 0.4f, 0.2f),
        mediaRef = reference,
        opacity = 1f,
    )
}

package com.example.readflow.data.files

import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import com.example.readflow.model.annotation.StickerObject
import com.example.readflow.model.NormRect
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.1 / ADR-013: portable, traversal-safe object media references. */
class AnnotationMediaFilesTest {

    @Test
    fun `normalizes a safe nested reference`() {
        assertEquals(
            "book-1/group-1/image.webp",
            AnnotationMediaPath.normalize("book-1/group-1/image.webp"),
        )
    }

    @Test
    fun `rejects absolute traversal and malformed references`() {
        assertNull(AnnotationMediaPath.normalize("/outside.png"))
        assertNull(AnnotationMediaPath.normalize("content://media/external/1"))
        assertNull(AnnotationMediaPath.normalize("C:/outside.png"))
        assertNull(AnnotationMediaPath.normalize("../outside.png"))
        assertNull(AnnotationMediaPath.normalize("book/../outside.png"))
        assertNull(AnnotationMediaPath.normalize("book\\outside.png"))
        assertNull(AnnotationMediaPath.normalize("book//outside.png"))
        assertNull(AnnotationMediaPath.normalize(".hidden.png"))
        assertNull(AnnotationMediaPath.normalize("book/.hidden/image.png"))
        assertNull(AnnotationMediaPath.normalize("a/b/c/d/e/f/g/h/i.png"))
        assertNull(AnnotationMediaPath.normalize("x".repeat(AnnotationMediaPath.MAX_RELATIVE_PATH_LENGTH + 1)))
    }

    @Test
    fun `resolve stays beneath the owned root`() {
        val root = createTempDirectory("annotation-media-root").toFile()

        val resolved = AnnotationMediaPath.resolve(root, "book/group/image.webp")

        assertTrue(resolved!!.canonicalPath.startsWith(root.canonicalPath + File.separatorChar))
        assertEquals("image.webp", resolved.name)
        assertNull(AnnotationMediaPath.resolve(root, "../outside.png"))
    }

    @Test
    fun `relativeRef round trips an owned absolute path`() {
        val root = createTempDirectory("annotation-media-root").toFile()
        val owned = File(root, "book/group/image.webp").apply {
            parentFile?.mkdirs()
            writeText("image")
        }

        val ref = AnnotationMediaPath.relativeRef(root, owned.absolutePath)

        assertEquals("book/group/image.webp", ref)
        assertEquals(owned.canonicalFile, AnnotationMediaPath.resolve(root, ref!!))
        assertNull(AnnotationMediaPath.relativeRef(root, File(root.parentFile, "outside.png").absolutePath))
    }

    @Test
    fun `supported payload exposes image and sticker references only`() {
        val payload = AnnotationObjectCodec.encode(
            AnnotationObjectEnvelope(
                objects = listOf(
                    ImageObject(
                        id = "image",
                        transform = ObjectTransform.IDENTITY,
                        zIndex = 0,
                        bounds = NormRect(0f, 0f, 0.2f, 0.2f),
                        mediaRef = "book/image.webp",
                        opacity = 1f,
                    ),
                    StickerObject(
                        id = "sticker",
                        transform = ObjectTransform.IDENTITY,
                        zIndex = 1,
                        bounds = NormRect(0.2f, 0f, 0.4f, 0.2f),
                        mediaRef = "stickers/check.svg",
                        opacity = 1f,
                    ),
                ),
            ),
        )

        val refs = AnnotationMediaReferences.fromPayload(payload)

        assertEquals(setOf("book/image.webp", "stickers/check.svg"), refs)
    }

    @Test
    fun `unsupported payload does not guess media references`() {
        val refs = AnnotationMediaReferences.fromPayload(
            """{"schemaVersion":99,"objects":[{"mediaRef":"book/future.webp"}]}""",
        )

        assertTrue(refs.isEmpty())
    }

    @Test
    fun `unreadable object payload has unknown media ownership`() {
        val unsupported = annotation(
            type = AnnotationType.OBJECT,
            payload = """{"schemaVersion":99,"objects":[{"mediaRef":"book/future.webp"}]}""",
        )
        val malformed = annotation(
            type = AnnotationType.OBJECT,
            payload = "not-json",
        )
        val oversized = annotation(
            type = AnnotationType.OBJECT,
            payload = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1),
        )
        val missing = annotation(type = AnnotationType.OBJECT, payload = null)

        assertTrue(AnnotationMediaOwnership.hasUnknownOwnership(unsupported))
        assertTrue(AnnotationMediaOwnership.hasUnknownOwnership(malformed))
        assertTrue(AnnotationMediaOwnership.hasUnknownOwnership(oversized))
        assertTrue(AnnotationMediaOwnership.hasUnknownOwnership(missing))
    }

    @Test
    fun `supported payload and ordinary legacy image have known media ownership`() {
        val supported = annotation(
            type = AnnotationType.OBJECT,
            payload = """{"schemaVersion":1,"objects":[]}""",
        )
        val legacyCapture = annotation(type = AnnotationType.IMAGE, payload = null)

        assertFalse(AnnotationMediaOwnership.hasUnknownOwnership(supported))
        assertFalse(AnnotationMediaOwnership.hasUnknownOwnership(legacyCapture))
    }

    private fun annotation(
        type: AnnotationType,
        payload: String?,
    ) = AnnotationEntity(
        id = "annotation",
        bookId = "book",
        type = type.name,
        anchorJson = "{}",
        sortKey = 1.0,
        quote = null,
        noteText = null,
        color = null,
        mediaPath = null,
        label = null,
        createdAt = 1L,
        updatedAt = 1L,
        deletedAt = null,
        objectPayloadJson = payload,
    )
}

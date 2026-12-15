package com.example.readflow.document

import android.graphics.Bitmap
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.1 / ADR-014: unsupported authoring capabilities are false by default. */
class AnnotationCapabilitiesTest {

    @Test
    fun `default capability set denies every behaviour`() {
        val capabilities = AnnotationCapabilities()

        assertFalse(capabilities.textSelection)
        assertFalse(capabilities.selectedTextAvailable)
        assertFalse(capabilities.nativeHighlight)
        assertFalse(capabilities.nativeUnderline)
        assertFalse(capabilities.pageSpaceVectorAuthoring)
        assertFalse(capabilities.partialErase)
        assertFalse(capabilities.undoRedo)
        assertFalse(capabilities.objectSelection)
        assertFalse(capabilities.objectTransforms)
        assertFalse(capabilities.lassoSelection)
        assertFalse(capabilities.shapes)
        assertFalse(capabilities.typedText)
        assertFalse(capabilities.images)
        assertFalse(capabilities.stickers)
        assertFalse(capabilities.locatorAttachedText)
        assertFalse(capabilities.locatorAttachedMedia)
        assertFalse(capabilities.objectExport)
        assertEquals(AnnotationCapabilities.NONE, capabilities)
    }

    @Test
    fun `engine can opt in to one implemented capability without enabling others`() {
        val capabilities = AnnotationCapabilities(pageSpaceVectorAuthoring = true)

        assertTrue(capabilities.pageSpaceVectorAuthoring)
        assertFalse(capabilities.partialErase)
        assertFalse(capabilities.objectTransforms)
    }

    @Test
    fun `authoring capabilities cannot advertise an unimplemented coordinate surface`() {
        val impossibleSets = listOf(
            { AnnotationCapabilities(partialErase = true) },
            { AnnotationCapabilities(undoRedo = true) },
            { AnnotationCapabilities(objectSelection = true) },
            { AnnotationCapabilities(objectTransforms = true) },
            { AnnotationCapabilities(lassoSelection = true) },
            { AnnotationCapabilities(shapes = true) },
            { AnnotationCapabilities(typedText = true) },
            { AnnotationCapabilities(images = true) },
            { AnnotationCapabilities(stickers = true) },
            { AnnotationCapabilities(objectExport = true) },
            {
                AnnotationCapabilities(
                    pageSpaceVectorAuthoring = true,
                    objectTransforms = true,
                )
            },
            {
                AnnotationCapabilities(
                    pageSpaceVectorAuthoring = true,
                    lassoSelection = true,
                )
            },
        )

        impossibleSets.forEach { createCapabilities ->
            val error = runCatching { createCapabilities() }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
    }

    @Test
    fun `page space and locator attached capabilities may enable dependent tools`() {
        val pageSpace = AnnotationCapabilities(
            pageSpaceVectorAuthoring = true,
            partialErase = true,
            undoRedo = true,
            objectSelection = true,
            objectTransforms = true,
            lassoSelection = true,
            shapes = true,
            typedText = true,
            images = true,
            stickers = true,
            objectExport = true,
        )
        val locatorAttached = AnnotationCapabilities(
            locatorAttachedText = true,
            locatorAttachedMedia = true,
            typedText = true,
            images = true,
            stickers = true,
            undoRedo = true,
            objectExport = true,
        )

        assertTrue(pageSpace.partialErase)
        assertTrue(locatorAttached.typedText)
        assertTrue(locatorAttached.images)
    }

    @Test
    fun `session default is the deny all capability set`() {
        assertEquals(AnnotationCapabilities.NONE, MinimalSession().annotationCapabilities)
    }

    private class MinimalSession : DocumentSession {
        override val bookId: String = "book-1"
        override val toc: List<TocItem> = emptyList()
        override val progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 1, fraction = 0f),
        )

        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)

        override suspend fun goTo(location: ReadingLocation) = Unit

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "", from = from, next = null)

        override suspend fun renderRegion(page: Int, region: com.example.readflow.model.NormRect, scale: Float): Bitmap? =
            null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: HighlightStyle,
        ): Boolean = false

        override suspend fun removeHighlight(id: String) = Unit

        override fun close() = Unit
    }
}

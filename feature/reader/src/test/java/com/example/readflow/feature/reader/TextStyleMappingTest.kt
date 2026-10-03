package com.example.readflow.feature.reader

import com.example.readflow.document.HighlightStyle
import com.example.readflow.model.AnnotationType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-109 (F9.2): the persisted mark type decides both what the page overlay
 * draws and what the engine is asked to decorate, so the mapping is pinned
 * here: HIGHLIGHT/UNDERLINE/STRIKE are the only types that render, and every
 * non-text mark (note, bookmark, image, crop) falls back to a fill that the
 * renderer ignores because those types never reach `applyHighlight`.
 */
class TextStyleMappingTest {

    @Test
    fun `text marks map to the style their overlay draws`() {
        assertEquals(HighlightStyle.FILL, AnnotationType.HIGHLIGHT.toHighlightStyle())
        assertEquals(HighlightStyle.UNDERLINE, AnnotationType.UNDERLINE.toHighlightStyle())
        assertEquals(HighlightStyle.STRIKE, AnnotationType.STRIKE.toHighlightStyle())
    }

    @Test
    fun `non-text marks never map to a decoration style`() {
        AnnotationType.entries
            .filterNot { it in ReaderViewModel.TEXT_MARK_TYPES }
            .forEach { type ->
                assertEquals(
                    "non-text mark $type must not render a decoration",
                    HighlightStyle.FILL,
                    type.toHighlightStyle(),
                )
            }
    }

    @Test
    fun `only the three text marks render as page overlays`() {
        assertEquals(
            setOf(
                AnnotationType.HIGHLIGHT,
                AnnotationType.UNDERLINE,
                AnnotationType.STRIKE,
            ),
            ReaderViewModel.TEXT_MARK_TYPES,
        )
    }
}

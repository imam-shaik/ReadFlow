package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-068 (HIGH): the word under a tap lost its final glyph
 * (`substring(first, last)` on a half-open range) and the highlight rect stopped
 * one character short of the word's right edge.
 */
class PdfWordBoxTest {

    @Test
    fun `word text includes its final character`() {
        // 11 chars across 110px → 10px per char.
        val box = wordBoxAt("hello world", x = 0f, rectLeft = 0f, rectWidth = 110f)
        assertEquals("hello", box?.word)
    }

    @Test
    fun `right edge sits one char width past the last glyph`() {
        val box = wordBoxAt("hello world", x = 45f, rectLeft = 0f, rectWidth = 110f)!!
        assertEquals("hello", box.word)
        assertEquals(0f, box.left)
        assertEquals(50f, box.right)
    }

    @Test
    fun `second word maps to its own span`() {
        val box = wordBoxAt("hello world", x = 105f, rectLeft = 0f, rectWidth = 110f)!!
        assertEquals("world", box.word)
        assertEquals(60f, box.left)
        assertEquals(110f, box.right)
    }

    @Test
    fun `tap on a space yields no word`() {
        assertNull(wordBoxAt("hello world", x = 55f, rectLeft = 0f, rectWidth = 110f))
    }

    @Test
    fun `rect offset shifts the computed edges`() {
        // 5 chars across 100px starting at x=100 → 20px per char; index 3 = 'c'.
        val box = wordBoxAt("ab cd", x = 165f, rectLeft = 100f, rectWidth = 100f)!!
        assertEquals("cd", box.word)
        assertEquals(160f, box.left)
        assertEquals(200f, box.right)
    }

    @Test
    fun `single character word is not truncated`() {
        val box = wordBoxAt("a b", x = 0f, rectLeft = 0f, rectWidth = 30f)!!
        assertEquals("a", box.word)
        assertEquals(10f, box.right)
    }

    @Test
    fun `unicode text is sliced by code point index`() {
        val text = "café latte"
        val box = wordBoxAt(text, x = 0f, rectLeft = 0f, rectWidth = text.length * 10f)!!
        assertEquals("café", box.word)
        assertEquals(40f, box.right)
    }

    @Test
    fun `word range is half-open so callers add one`() {
        val range = wordRangeAt("hello", 1)!!
        assertEquals(0, range.first)
        assertEquals(4, range.last)
        assertEquals(5, range.last + 1)
        assertEquals("hello", "hello".substring(range.first, range.last + 1))
        assertTrue(wordRangeAt(" ", 0) == null)
    }
}

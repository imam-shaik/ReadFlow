package com.example.readflow.document.pdf

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-095: the block-bounds fallback in [wordAt].
 *
 * Platform bounds are line boxes only when their count matches the `'\n'`
 * splits of the block's text. When it did not, the old code returned a single
 * candidate carrying the *whole* block's text against `bounds.first()` — so a
 * tap below the first line missed `rect.contains` and `wordAt` reported no
 * word for most of the block, and a tap that did land estimated the word from
 * a string still full of newlines.
 *
 * Contract: one candidate per line, each with that line's own text, over a
 * rectangle that spans the whole block.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PdfBlockBoundsTest {

    @Test
    fun `matching counts pair every line with its own box`() {
        val first = RectF(10f, 20f, 200f, 40f)
        val second = RectF(10f, 45f, 180f, 65f)
        val boxes = lineBoxes("first\nsecond", listOf(first, second))
        assertEquals(2, boxes.size)
        assertEquals("first", boxes[0].first)
        assertEquals(first, boxes[0].second)
        assertEquals("second", boxes[1].first)
        assertEquals(second, boxes[1].second)
    }

    @Test
    fun `a block-level fallback keeps every line, not just the block text`() {
        val boxes = lineBoxes("one\ntwo\nthree", listOf(RectF(0f, 0f, 100f, 60f)))
        assertEquals(listOf("one", "two", "three"), boxes.map { it.first })
    }

    @Test
    fun `the fallback rectangle spans the whole block so lower lines can be hit`() {
        // Bounds disagree with the line count and only the first one is given:
        // the union must still cover the third line's vertical range.
        val boxes = lineBoxes(
            "one\ntwo\nthree",
            listOf(RectF(0f, 0f, 100f, 20f), RectF(0f, 40f, 100f, 60f)),
        )
        val block = boxes[2].second
        assertTrue("a tap on the last line must land inside its box", block.contains(50f, 50f))
        assertTrue("a tap on the middle line must land inside its box", block.contains(50f, 30f))
    }

    @Test
    fun `no bounds means no candidates`() {
        assertEquals(emptyList<Pair<String, RectF>>(), lineBoxes("text", emptyList()))
    }
}

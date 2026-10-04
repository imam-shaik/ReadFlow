package com.example.readflow.document.reflow

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-078 (MED): the reflow window's `next` was the locator of the **last
 * element already delivered**, and `publication.content(start)` is inclusive —
 * so every resume re-emitted that element (boundary duplicate), and the window
 * itself was then cut at `maxChars` (tail-skip). `next` was also never null, so
 * a caller could not tell the end of the book from the middle of it.
 *
 * Contract under test: concatenating every window reproduces the text of one
 * window with an unlimited budget, and the chain ends with `next == null`.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowTextWindowTest {

    private lateinit var file: File
    private lateinit var session: EpubSession

    @Before
    fun setUp() = runBlocking {
        file = File.createTempFile("reflow-window", ".epub")
        EpubPackager.convertTo(
            file,
            "Window continuity",
            "window-continuity",
            ByteArrayInputStream(documentXml.toByteArray()),
            null,
        )
        session = EpubSession(ApplicationProvider.getApplicationContext(), "book-1", file, null)
        session.prepare()
    }

    @After
    fun tearDown() {
        runCatching { session.close() }
        file.delete()
    }

    @Test
    fun `successive windows reproduce the whole text exactly`() = runBlocking {
        val start = session.currentLocation()
        val whole = session.textWindow(start, Int.MAX_VALUE).text
        assertTrue("fixture must have text", whole.isNotEmpty())

        val joined = StringBuilder()
        var from = start
        var windows = 0
        var reachedEnd = false
        while (windows < 200) {
            windows++
            val window = session.textWindow(from, WINDOW_CHARS)
            if (window.text.isEmpty()) break
            joined.append(window.text)
            val next = window.next
            if (next == null) {
                reachedEnd = true
                break
            }
            from = next
        }

        assertTrue(
            "the window chain must report the end of the book (walked $windows windows)",
            reachedEnd,
        )
        assertTrue("expected the budget to force several windows, got $windows", windows > 1)
        assertEquals("no duplicated and no skipped text", whole, joined.toString())
    }

    @Test
    fun `a window never reports a next once the book is exhausted`() = runBlocking {
        val whole = session.textWindow(session.currentLocation(), Int.MAX_VALUE)
        assertTrue(whole.text.isNotEmpty())
        assertEquals(null, whole.next)
    }

    private companion object {
        /** Small enough that a paragraph cannot fit — forces the walk to continue. */
        private const val WINDOW_CHARS = 64

        private val paragraph =
            "<w:p><w:r><w:t>" +
                "The quick brown fox jumps over the lazy dog while the clock ticks. "
                    .repeat(3) +
                "</w:t></w:r></w:p>"

        private val documentXml =
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |$paragraph
            |$paragraph
            |$paragraph
            |$paragraph
            |$paragraph
            |$paragraph
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}

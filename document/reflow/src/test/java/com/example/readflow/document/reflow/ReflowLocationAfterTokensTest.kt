package com.example.readflow.document.reflow

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.model.SpeedTiming
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-079 (MED): `EpubSession.locationAfterTokens` counted the budget with
 * `text.trim().split(Regex("\\s+"))`, but the speed screen counts with
 * `SpeedTiming.tokenize` — `isWhitespace() || Character.isSpaceChar()`. Java's
 * `\s` does not know the non-breaking space, so a book containing one was
 * counted short and the tail of the budget mapped to nothing (null) even
 * though those tokens exist.
 *
 * The contract: every token index the speed screen can stop on — including the
 * **last** one — maps to a location, and one past the end is honestly null.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowLocationAfterTokensTest {

    private lateinit var file: File
    private lateinit var session: EpubSession

    @Before
    fun setUp() = runBlocking {
        file = File.createTempFile("reflow-token-map", ".epub")
        EpubPackager.convertTo(
            file,
            "Token mapping",
            "token-mapping",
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
    fun `every token index maps to a location, including the last one`() = runBlocking {
        val start = session.currentLocation()
        val whole = session.textWindow(start, Int.MAX_VALUE).text
        val total = SpeedTiming.tokenize(whole).size
        assertTrue("fixture needs several tokens, got $total", total > 3)

        val unmapped = (0 until total).filter { index ->
            session.locationAfterTokens(start, index) == null
        }
        assertEquals(
            "token indices with no location (fixture has $total tokens)",
            emptyList<Int>(),
            unmapped,
        )
        assertNotNull(session.locationAfterTokens(start, total - 1))
    }

    @Test
    fun `a budget one past the last token is honestly null`() = runBlocking {
        val start = session.currentLocation()
        val total = SpeedTiming.tokenize(session.textWindow(start, Int.MAX_VALUE).text).size
        assertEquals(null, session.locationAfterTokens(start, total))
    }

    @Test
    fun `a negative budget is refused`() = runBlocking {
        assertEquals(null, session.locationAfterTokens(session.currentLocation(), -1))
    }

    private companion object {
        /** Java's `\s` ignores this; `SpeedTiming.tokenize` does not. */
        private const val NBSP = "\u00A0"

        private val documentXml =
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |<w:p><w:r><w:t>The first paragraph has plenty of ordinary words to count.</w:t></w:r></w:p>
            |<w:p><w:r><w:t>Co${NBSP}operation and na${NBSP}ve choices change the token count.</w:t></w:r></w:p>
            |<w:p><w:r><w:t>A third paragraph closes the fixture with more plain text.</w:t></w:r></w:p>
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}

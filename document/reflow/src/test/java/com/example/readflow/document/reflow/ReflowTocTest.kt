package com.example.readflow.document.reflow

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.model.ReadingLocation
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.robolectric.annotation.Config

/**
 * RP-077 (MED): the reflow TOC was flattened — `EpubSession.toc` mapped
 * `publication.tableOfContents` one level at a time and dropped `children` —
 * and a jump published a snapshot built from a position-less locator, which
 * zeroed the progress bar until the navigator's own report arrived.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowTocTest {

    private lateinit var file: File
    private lateinit var session: EpubSession

    @Before
    fun setUp() = runBlocking {
        file = File.createTempFile("reflow-toc", ".epub")
        EpubPackager.convertTo(
            file,
            "Nested toc",
            "nested-toc",
            ByteArrayInputStream(nestedDocumentXml.toByteArray()),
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
    fun `nested headings become nested toc entries`() {
        val toc = session.toc
        assertEquals(listOf("Part I", "Part II"), toc.map { it.title })
        assertEquals(listOf("Intro"), toc[0].children.map { it.title })
        assertTrue(toc[1].children.isEmpty())
    }

    @Test
    fun `a toc jump never zeroes the progress bar`() = runBlocking {
        // A located target: the bar must move to it (else we would have simply
        // disabled publishing, which is not the fix).
        val positioned = requireNotNull(
            Locator.fromJSON(
                JSONObject(
                    """{"href":"chapter.xhtml","type":"application/xhtml+xml",""" +
                        """"locations":{"position":5,"totalProgression":0.5}}""",
                ),
            ),
        ) { "fixture locator must parse" }
        session.goTo(
            ReadingLocation.Reflow(
                locatorJson = positioned.toJSON().toString(),
                position = 5,
                totalProgression = 0.5f,
            ),
        )
        val before = session.progress.value
        assertEquals("a located target must publish", 0.5f, before.fraction, 0f)

        // A table-of-contents entry has no position — it must leave the bar alone.
        session.goTo(session.toc[0].location)
        val after = session.progress.value

        assertEquals(
            "a positionless toc target must not reset the bar",
            before,
            after,
        )
    }

    @Test
    fun `the toc entries still carry jumpable locations`() {
        val first = session.toc[0].location as ReadingLocation.Reflow
        assertTrue(first.locatorJson.isNotEmpty())
        assertTrue(first.locatorJson.contains(".xhtml"))
    }

    private companion object {
        private val bodyParagraph =
            "<w:p><w:r><w:t>" +
                "Readable body copy that keeps the position service busy. ".repeat(40) +
                "</w:t></w:r></w:p>"

        private val nestedDocumentXml =
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Part I</w:t></w:r></w:p>
            |<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Intro</w:t></w:r></w:p>
            |$bodyParagraph
            |$bodyParagraph
            |$bodyParagraph
            |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Part II</w:t></w:r></w:p>
            |$bodyParagraph
            |$bodyParagraph
            |$bodyParagraph
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}

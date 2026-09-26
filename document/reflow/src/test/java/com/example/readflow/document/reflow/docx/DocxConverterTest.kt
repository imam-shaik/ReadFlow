package com.example.readflow.document.reflow.docx

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Fixture-level tests for the DOCX→EPUB pipeline (spec F5 AC: fixture corpus
 * converts without exceptions; headings become TOC; sanitisation strips
 * external refs; malformed input fails gracefully — N10).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxConverterTest {

    // ---- DOCX fixtures ----------------------------------------------------

    /** A minimal DOCX main part with a heading, body text and a bold run. */
    private val documentXml = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
        |<w:body>
        |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter One</w:t></w:r></w:p>
        |<w:p><w:r><w:t>Plain </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>bold</w:t></w:r><w:r><w:t> text.</w:t></w:r></w:p>
        |<w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>First item</w:t></w:r></w:p>
        |<w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>Second item</w:t></w:r></w:p>
        |<w:tbl>
        |  <w:tr><w:tc><w:p><w:r><w:t>Name</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Value</w:t></w:r></w:p></w:tc></w:tr>
        |  <w:tr><w:tc><w:p><w:r><w:t>alpha</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>1</w:t></w:r></w:p></w:tc></w:tr>
        |</w:tbl>
        |<w:p><w:r><w:t></w:t></w:r></w:p>
        |</w:body>
        |</w:document>
    """.trimMargin()

    private val numberingXml = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
        |<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl></w:abstractNum>
        |<w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>
        |</w:numbering>
    """.trimMargin()

    private fun convert(document: String = documentXml, numbering: String? = numberingXml) =
        DocxConverter(
            ByteArrayInputStream(document.toByteArray()),
            numbering?.let { ByteArrayInputStream(it.toByteArray()) },
        ).convert()

    // ---- converter ---------------------------------------------------------

    @Test
    fun `heading paragraph becomes h1 and is collected for nav`() {
        val out = convert()
        assertTrue(out.xhtmlBody.contains("<h1>Chapter One</h1>"))
        assertEquals(listOf("Chapter One"), out.headings)
    }

    @Test
    fun `body paragraph is escaped and preserved`() {
        val out = convert()
        assertTrue(out.xhtmlBody.contains("<p>Plain <b>bold</b> text.</p>"))
    }

    @Test
    fun `numbered list maps to ol with items`() {
        val out = convert()
        assertTrue(out.xhtmlBody.contains("<ol>"))
        assertTrue(out.xhtmlBody.contains("<li>First item</li>"))
        assertTrue(out.xhtmlBody.contains("<li>Second item</li>"))
    }

    @Test
    fun `table maps to table with header row`() {
        val out = convert()
        assertTrue(out.xhtmlBody.contains("<table>"))
        assertTrue(out.xhtmlBody.contains("<th>Name</th>"))
        assertTrue(out.xhtmlBody.contains("<td>alpha</td>"))
    }

    @Test
    fun `empty paragraphs are dropped`() {
        val out = convert()
        assertTrue(!out.xhtmlBody.contains("<p></p>"))
    }

    @Test
    fun `xml special characters are escaped`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:r><w:t>a &lt;b&gt; &amp; c</w:t></w:r></w:p>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertTrue(out.xhtmlBody.contains("<p>a &lt;b&gt; &amp; c</p>"))
    }

    @Test
    fun `external hyperlink renders as plain text - sanitisation`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:hyperlink r:id="rId5" xmlns:r="http://y"><w:r><w:t>evil link</w:t></w:r></w:hyperlink></w:p>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertTrue(out.xhtmlBody.contains("evil link"))
        assertTrue(!out.xhtmlBody.contains("<a href"))
    }

    @Test
    fun `internal anchor renders as link`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:hyperlink w:anchor="sect1"><w:r><w:t>jump</w:t></w:r></w:hyperlink></w:p>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertTrue(out.xhtmlBody.contains("<a href=\"#sect1\">jump</a>"))
    }

    @Test
    fun `bullet list maps to ul when numbering says bullet`() {
        val numbering = """
            |<w:numbering xmlns:w="http://x">
            |<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/></w:lvl></w:abstractNum>
            |<w:num w:numId="2"><w:abstractNumId w:val="0"/></w:num>
            |</w:numbering>
        """.trimMargin()
        val out = convert(numbering = numbering)
        assertTrue(out.xhtmlBody.contains("<ul>"))
        assertTrue(!out.xhtmlBody.contains("<ol>"))
    }

    // ---- safe zip -----------------------------------------------------------

    @Test
    fun `zip slip entry is rejected`() {
        val bomb = createZip(mapOf("../evil.txt" to "x"))
        val reader = SafeZipReader(bomb)
        val zip = reader.open()
        try {
            reader.extract(zip, listOf("../evil.txt"), createTempDir())
            throw AssertionError("expected zip-slip rejection")
        } catch (expected: SafeZipReader.AppException) {
            assertEquals(SafeZipReader.ZIP_SLIP, expected.message)
        } finally {
            zip.close()
        }
    }

    @Test
    fun `entry exceeding size cap is rejected`() {
        val big = createZip(
            mapOf("word/document.xml" to ByteArray((SafeZipReader.MAX_ENTRY_BYTES + 1).toInt())),
        )
        val reader = SafeZipReader(big)
        val zip = reader.open()
        try {
            reader.extract(zip, listOf("word/document.xml"), createTempDir())
            throw AssertionError("expected size-cap rejection")
        } catch (expected: SafeZipReader.AppException) {
            assertEquals(SafeZipReader.ENTRY_TOO_LARGE, expected.message)
        } finally {
            zip.close()
        }
    }

    // ---- packager -----------------------------------------------------------

    @Test
    fun `packaged epub contains required parts`() {
        val out = convert()
        val target = java.io.File.createTempFile("converted", ".epub")
        try {
            EpubPackager.convertTo(target, "Test book", ByteArrayInputStream(documentXml.toByteArray()), ByteArrayInputStream(numberingXml.toByteArray()))
            val names = readZipNames(target)
            assertTrue(names.contains("mimetype"))
            assertTrue(names.contains("META-INF/container.xml"))
            assertTrue(names.contains("OEBPS/content.opf"))
            assertTrue(names.contains("OEBPS/nav.xhtml"))
            assertTrue(names.contains("OEBPS/chapter.xhtml"))
            assertTrue(names.contains(EpubPackager.CONVERTER_MARKER_PATH))
        } finally {
            target.delete()
        }
    }

    private fun readZipNames(file: java.io.File): List<String> {
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(file.readBytes())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                names += entry.name
            }
        }
        return names
    }

    private fun createZip(entries: Map<String, Any>): java.io.File {
        val out = java.io.File.createTempFile("fixture", ".docx")
        ZipOutputStream(out.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                when (content) {
                    is String -> zip.write(content.toByteArray())
                    is ByteArray -> zip.write(content)
                }
                zip.closeEntry()
            }
        }
        return out
    }

    private fun createTempDir(): java.io.File =
        java.nio.file.Files.createTempDirectory("readflow-test").toFile()
}

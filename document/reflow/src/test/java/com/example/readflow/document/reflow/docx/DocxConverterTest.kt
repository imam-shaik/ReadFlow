package com.example.readflow.document.reflow.docx

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.DocxEngineFactory
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    // ---- safe zip: the production bounded-read path (RP-069 / RP-090) ------
    //
    // These target the stream the conversion actually reads. The previous pair
    // drove `SafeZipReader.extract()`, which no production code ever called, so
    // a zip bomb reached `EpubPackager` completely unguarded (fail-before).

    @Test
    fun `oversized document part is refused while opening the conversion stream`() {
        val big = createZip(
            mapOf("word/document.xml" to ByteArray((SafeZipReader.MAX_ENTRY_BYTES + 1).toInt())),
        )
        val reader = SafeZipReader(big)
        val zip = reader.open()
        try {
            reader.openEntryBounded(zip, "word/document.xml", LongArray(1))
            throw AssertionError("expected entry-size rejection")
        } catch (expected: SafeZipReader.AppException) {
            assertEquals(SafeZipReader.ENTRY_TOO_LARGE, expected.message)
        } finally {
            zip.close()
            big.delete()
        }
    }

    @Test
    fun `shared byte counter trips the archive cap across parts`() {
        // The real MAX_TOTAL_BYTES, reached without materialising 200 MB: the
        // conversion's running total is pre-filled just below the cap and a
        // small document part pushes it over.
        val small = createZip(mapOf("word/document.xml" to "x".repeat(64)))
        val reader = SafeZipReader(small)
        val zip = reader.open()
        try {
            val running = longArrayOf(SafeZipReader.MAX_TOTAL_BYTES - 8)
            reader.openEntryBounded(zip, "word/document.xml", running)!!.use { stream ->
                stream.read(ByteArray(64))
            }
            throw AssertionError("expected total-size rejection")
        } catch (expected: SafeZipReader.AppException) {
            assertEquals(SafeZipReader.ARCHIVE_TOO_LARGE, expected.message)
        } finally {
            zip.close()
            small.delete()
        }
    }

    @Test
    fun `absent document part still reports the missing-part error`() {
        val other = createZip(mapOf("word/styles.xml" to "<x/>"))
        val reader = SafeZipReader(other)
        val zip = reader.open()
        try {
            assertNull(reader.openEntryBounded(zip, DocxEngineFactory.DOCX_DOCUMENT_ENTRY, LongArray(1)))
        } finally {
            zip.close()
            other.delete()
        }
    }

    @Test
    fun `content over the char budget fails typed instead of growing the body`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:r><w:t>${"a".repeat(DocxConverter.MAX_BODY_CHARS + 1)}</w:t></w:r></w:p>
            |</w:body></w:document>
        """.trimMargin()
        try {
            DocxConverter(ByteArrayInputStream(doc.toByteArray()), null).convert()
            throw AssertionError("expected the conversion budget to stop the pass")
        } catch (expected: DocxConverterException) {
            assertEquals(DocxConverter.CONTENT_LIMIT_MESSAGE, expected.message)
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
}

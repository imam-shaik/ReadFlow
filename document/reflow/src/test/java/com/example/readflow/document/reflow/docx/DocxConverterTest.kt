package com.example.readflow.document.reflow.docx

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.DocxEngineFactory
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.FileExtension
import org.readium.r2.shared.util.format.FormatHints
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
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

    /** A document with an outline worth navigating: two parts, one subsection. */
    private val nestedDocumentXml = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
        |<w:body>
        |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Part I</w:t></w:r></w:p>
        |<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Intro</w:t></w:r></w:p>
        |<w:p><w:r><w:t>Body text.</w:t></w:r></w:p>
        |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Part II</w:t></w:r></w:p>
        |</w:body>
        |</w:document>
    """.trimMargin()

    private fun convert(document: String = documentXml, numbering: String? = numberingXml) =
        DocxConverter(
            ByteArrayInputStream(document.toByteArray()),
            numbering?.let { ByteArrayInputStream(it.toByteArray()) },
        ).convert()

    // ---- converter ---------------------------------------------------------

    @Test
    fun `heading paragraph becomes an anchored h1 and is collected for nav`() {
        val out = convert()
        assertTrue(out.xhtmlBody.contains("<h1 id=\"sec-1\">Chapter One</h1>"))
        assertEquals(listOf(DocxConverter.Heading("sec-1", 1, "Chapter One")), out.headings)
    }

    // ---- RP-070: anchors and a linkable EPUB nav ---------------------------

    @Test
    fun `every heading carries a unique anchor in document order`() {
        val out = convert(document = nestedDocumentXml, numbering = null)
        assertEquals(listOf("sec-1", "sec-2", "sec-3"), out.headings.map { it.id })
        assertEquals(listOf(1, 2, 1), out.headings.map { it.level })
        out.headings.forEach { heading ->
            assertTrue(out.xhtmlBody.contains("id=\"${heading.id}\""))
        }
    }

    @Test
    fun `heading titles keep raw text rather than escaped markup`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
            |<w:r><w:t>Tom &amp; Jerry </w:t></w:r>
            |<w:r><w:rPr><w:b/></w:rPr><w:t>bold</w:t></w:r></w:p>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertEquals(listOf(DocxConverter.Heading("sec-1", 1, "Tom & Jerry bold")), out.headings)
        assertTrue(out.xhtmlBody.contains("<h1 id=\"sec-1\">Tom &amp; Jerry <b>bold</b></h1>"))
    }

    @Test
    fun `nav entries link to the anchors in the chapter`() {
        val entries = packageEpub()
        val nav = entries.getValue("OEBPS/nav.xhtml")
        val chapter = entries.getValue("OEBPS/chapter.xhtml")
        assertTrue(chapter.contains("<h1 id=\"sec-1\">Chapter One</h1>"))
        assertTrue(nav.contains("<li><a href=\"chapter.xhtml#sec-1\">Chapter One</a></li>"))
    }

    @Test
    fun `nav nests deeper headings under their parent`() {
        val entries = packageEpub(document = nestedDocumentXml, numbering = null)
        val nav = entries.getValue("OEBPS/nav.xhtml")
        assertTrue(nav.contains("<li><a href=\"chapter.xhtml#sec-1\">Part I</a><ol>"))
        assertTrue(nav.contains("<li><a href=\"chapter.xhtml#sec-2\">Intro</a></li>"))
        assertTrue(nav.contains("<li><a href=\"chapter.xhtml#sec-3\">Part II</a></li>"))
        assertFalse(nav.contains("<a href=\"chapter.xhtml\">"))
    }

    @Test
    fun `readium resolves the packaged nav into a linked nested toc`(): Unit = runBlocking {
        val target = packageEpubFile(document = nestedDocumentXml, numbering = null)
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val httpClient = DefaultHttpClient()
            val assetRetriever = AssetRetriever(context.contentResolver, httpClient)
            val opener = PublicationOpener(
                publicationParser = DefaultPublicationParser(
                    context = context,
                    httpClient = httpClient,
                    assetRetriever = assetRetriever,
                    pdfFactory = null,
                ),
            )
            val hints = FormatHints(listOf(MediaType.EPUB), listOf(FileExtension("epub")))
            val asset = assetRetriever.retrieve(target, hints)
                .fold(onSuccess = { it }, onFailure = { error -> throw AssertionError("asset: $error") })
            val publication = opener.open(
                asset = asset,
                credentials = null,
                allowUserInteraction = false,
            ).fold(onSuccess = { it }, onFailure = { error -> throw AssertionError("open: $error") })

            val toc = publication.tableOfContents
            assertEquals(2, toc.size)
            assertEquals("Part I", toc[0].title)
            assertTrue(toc[0].href.toString().contains("#sec-1"))
            assertEquals(1, toc[0].children.size)
            assertEquals("Intro", toc[0].children[0].title)
            assertTrue(toc[0].children[0].href.toString().contains("#sec-2"))
            assertEquals("Part II", toc[1].title)
            assertTrue(toc[1].href.toString().contains("#sec-3"))
            assertTrue(toc[1].children.isEmpty())
        } finally {
            target.delete()
        }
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

    // ---- RP-072: exactly one escaping pass over cell text -------------------

    @Test
    fun `table cells are escaped exactly once`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:tbl>
            |<w:tr><w:tc><w:p><w:r><w:t>café &amp; te&lt;st "q" 'a'</w:t></w:r></w:p></w:tc></w:tr>
            |<w:tr><w:tc><w:p><w:r><w:t>plain</w:t></w:r></w:p></w:tc></w:tr>
            |</w:tbl>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertTrue(out.xhtmlBody.contains("<th>café &amp; te&lt;st &quot;q&quot; &#39;a&#39;</th>"))
        assertTrue(out.xhtmlBody.contains("<td>plain</td>"))
        assertFalse(out.xhtmlBody.contains("&amp;amp;"))
        assertFalse(out.xhtmlBody.contains("&amp;lt;"))
    }

    @Test
    fun `unicode survives tables and headings unchanged`() {
        val doc = """
            |<w:document xmlns:w="http://x"><w:body>
            |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
            |<w:r><w:t>デスクラ — こんにちは</w:t></w:r></w:p>
            |<w:tbl>
            |<w:tr><w:tc><w:p><w:r><w:t>ゲント &amp; ナミー</w:t></w:r></w:p></w:tc>
            |     <w:tc><w:p><w:r><w:t>ヘッダー</w:t></w:r></w:p></w:tc></w:tr>
            |<w:tr><w:tc><w:p><w:r><w:t>ミパック 🌿</w:t></w:r></w:p></w:tc>
            |     <w:tc><w:p><w:r><w:t>本体</w:t></w:r></w:p></w:tc></w:tr>
            |</w:tbl>
            |</w:body></w:document>
        """.trimMargin()
        val out = convert(document = doc, numbering = null)
        assertTrue(out.xhtmlBody.contains("<h1 id=\"sec-1\">デスクラ — こんにちは</h1>"))
        assertTrue(out.xhtmlBody.contains("<th>ゲント &amp; ナミー</th>"))
        assertTrue(out.xhtmlBody.contains("<td>ミパック 🌿</td>"))
        assertEquals("デスクラ — こんにちは", out.headings.single().title)

        val nav = packageEpub(document = doc, numbering = null).getValue("OEBPS/nav.xhtml")
        assertTrue(nav.contains("<a href=\"chapter.xhtml#sec-1\">デスクラ — こんにちは</a>"))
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
            assertEquals(SafeZipReader.Reason.ENTRY_TOO_LARGE, expected.reason)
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
            assertEquals(SafeZipReader.Reason.ARCHIVE_TOO_LARGE, expected.reason)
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
            assertEquals(DocxConverter.CONTENT_LIMIT_REASON, expected.message)
        }
    }

    // ---- packager -----------------------------------------------------------

    @Test
    fun `packaged epub contains required parts`() {
        val names = packageEpub().keys
        assertTrue(names.contains("mimetype"))
        assertTrue(names.contains("META-INF/container.xml"))
        assertTrue(names.contains("OEBPS/content.opf"))
        assertTrue(names.contains("OEBPS/nav.xhtml"))
        assertTrue(names.contains("OEBPS/chapter.xhtml"))
        assertTrue(names.contains(EpubPackager.CONVERTER_MARKER_PATH))
    }

    // ---- RP-098: package identity + dcterms:modified -------------------------

    @Test
    fun `the package identifier is the book id, not a title hash`() {
        val opf = packageEpub(bookId = "book-42").getValue(EpubPackager.OPF_PATH)
        assertTrue(
            "identifier must carry the book id",
            opf.contains("<dc:identifier id=\"bookid\">book-42</dc:identifier>"),
        )
        // Two books that share a title still get distinct identities: the old
        // `title.hashCode()` derived the same one for both.
        val other = packageEpub(bookId = "book-43").getValue(EpubPackager.OPF_PATH)
        assertTrue(
            "equal titles must not collide on identity",
            other.contains("<dc:identifier id=\"bookid\">book-43</dc:identifier>"),
        )
    }

    @Test
    fun `dcterms modified is a real UTC stamp, not the frozen build date`() {
        val opf = packageEpub().getValue(EpubPackager.OPF_PATH)
        val found = DCTERMS_MODIFIED.find(opf) ?: throw AssertionError("opf must declare dcterms:modified")
        val stamp = found.groupValues[1]
        assertFalse(
            "the hardcoded 2026-01-01 must be gone",
            stamp.startsWith("2026-01-01"),
        )
        assertTrue(
            "EPUB 3 requires YYYY-MM-DDTHH:mm:ssZ in UTC, was $stamp",
            UTC_STAMP.matches(stamp),
        )
    }

    @Test
    fun `the modified stamp formats epoch millis in the EPUB shape`() {
        assertEquals("1970-01-01T00:00:00Z", EpubPackager.modifiedStamp(0L))
        assertEquals(
            "2026-10-03T10:20:30Z",
            EpubPackager.modifiedStamp(java.time.Instant.parse("2026-10-03T10:20:30Z").toEpochMilli()),
        )
    }

    /** Converts + packages to a temp EPUB the caller owns (deletes). */
    private fun packageEpubFile(
        document: String = documentXml,
        numbering: String? = numberingXml,
        title: String = "Test book",
        bookId: String = "test-book",
    ): java.io.File {
        val target = java.io.File.createTempFile("converted", ".epub")
        EpubPackager.convertTo(
            target,
            title,
            bookId,
            ByteArrayInputStream(document.toByteArray()),
            numbering?.let { ByteArrayInputStream(it.toByteArray()) },
        )
        return target
    }

    /** Converts + packages in memory so a test can read the produced EPUB. */
    private fun packageEpub(
        document: String = documentXml,
        numbering: String? = numberingXml,
        title: String = "Test book",
        bookId: String = "test-book",
    ): Map<String, String> {
        val target = packageEpubFile(document, numbering, title, bookId)
        try {
            return readZipText(target)
        } finally {
            target.delete()
        }
    }

    private fun readZipText(file: java.io.File): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(file.readBytes())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return entries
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

    private companion object {
        /** RP-098: the `dcterms:modified` declaration and EPUB's UTC shape. */
        val DCTERMS_MODIFIED =
            Regex("<meta property=\"dcterms:modified\">([^<]+)</meta>")
        val UTC_STAMP = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""")
    }
}

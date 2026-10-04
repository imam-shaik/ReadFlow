package com.example.readflow.document.reflow.docx

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.Config

/**
 * RP-084: embedded pictures must survive DOCX → EPUB.
 *
 * A `w:drawing`/`w:pict`/`w:object` points at an image part through
 * `word/_rels/document.xml.rels`; before RP-084 the converter dropped every
 * picture silently, so a document that explained itself visually arrived as a
 * chapter full of holes (spec F5, N10).
 *
 * The converter decides what becomes `<img>` (pure logic, injectable
 * presence predicate); the packager copies the parts it declared and lists
 * them in the OPF manifest so the two can never disagree.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxImageTest {

    // ---- fixtures ----------------------------------------------------------

    private val imageRelationshipType =
        "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"

    /** DrawingML picture in a run — the shape Word writes for a pasted image. */
    private fun drawingParagraph(relationshipId: String): String = """
        |<w:p><w:r><w:drawing><wp:inline><a:graphic><a:graphicData>
        |<pic:pic><pic:blipFill><a:blip r:embed="$relationshipId"/></pic:blipFill></pic:pic>
        |</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
    """.trimMargin()

    /** Legacy VML picture — what Word still writes for some pasted shapes. */
    private fun pictParagraph(relationshipId: String): String = """
        |<w:p><w:r><w:pict>
        |<v:shape style="width:120px;height:60px"><v:imagedata r:id="$relationshipId" o:title="pic"/></v:shape>
        |</w:pict></w:r></w:p>
    """.trimMargin()

    /** A heading whose whole content is one picture (no visible label). */
    private fun imageOnlyHeading(relationshipId: String): String = """
        |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
        |<w:r><w:drawing><wp:inline><a:graphic><a:graphicData>
        |<pic:pic><pic:blipFill><a:blip r:embed="$relationshipId"/></pic:blipFill></pic:pic>
        |</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
    """.trimMargin()

    private fun documentOf(paragraphs: String): String = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        |  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        |  xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        |  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
        |  xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"
        |  xmlns:v="urn:schemas-microsoft-com:vml"
        |  xmlns:o="urn:schemas-microsoft-com:office:office">
        |<w:body>
        |$paragraphs
        |</w:body>
        |</w:document>
    """.trimMargin()

    private fun imageRelationship(
        id: String,
        target: String,
        external: Boolean = false,
    ): String {
        val mode = if (external) " TargetMode=\"External\"" else ""
        return "<Relationship Id=\"$id\" Type=\"$imageRelationshipType\" Target=\"$target\"$mode/>"
    }

    private fun relationships(entries: List<String>): String = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
        |${entries.joinToString("\n")}
        |</Relationships>
    """.trimMargin()

    /** One real PNG signature plus payload — the packager copies bytes, not pixels. */
    private val pictureBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x11, 0x22, 0x33,
    )

    private fun convert(
        document: String,
        rels: String? = null,
        imageExists: (String) -> Boolean = { true },
    ): DocxConverter.Output = DocxConverter(
        ByteArrayInputStream(document.toByteArray()),
        null,
        rels?.let { ByteArrayInputStream(it.toByteArray()) },
        imageExists = imageExists,
    ).convert()

    // ---- converter: which pictures become <img> ----------------------------

    @Test
    fun `embedded drawing becomes an img and is reported for packaging`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId4")),
            rels = relationships(listOf(imageRelationship("rId4", "media/image1.png"))),
        )
        assertTrue(
            "body should carry the picture: ${out.xhtmlBody}",
            out.xhtmlBody.contains("<p><img src=\"media/image1.png\"/></p>"),
        )
        assertEquals(
            listOf(DocxConverter.ImageRef("word/media/image1.png", "media/image1.png")),
            out.images,
        )
    }

    @Test
    fun `legacy vml pict resolves its imagedata relationship`() {
        val out = convert(
            document = documentOf(pictParagraph("rId7")),
            rels = relationships(listOf(imageRelationship("rId7", "media/image7.jpg"))),
        )
        assertTrue(out.xhtmlBody.contains("<img src=\"media/image7.jpg\"/>"))
        assertEquals(
            listOf(DocxConverter.ImageRef("word/media/image7.jpg", "media/image7.jpg")),
            out.images,
        )
    }

    @Test
    fun `external image relationships are never embedded`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId9") + drawingParagraph("rId12")),
            rels = relationships(
                listOf(
                    imageRelationship("rId9", "https://evil.example/pic.png", external = true),
                    // An external target shaped like an in-package part: only
                    // TargetMode tells it apart, so this proves that guard too.
                    imageRelationship("rId12", "media/external.png", external = true),
                ),
            ),
        )
        assertFalse(out.xhtmlBody.contains("<img"))
        assertTrue(out.images.isEmpty())
    }

    @Test
    fun `formats the reader cannot draw are dropped instead of blank pictures`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId10")),
            rels = relationships(listOf(imageRelationship("rId10", "media/logo.emf"))),
        )
        assertFalse(out.xhtmlBody.contains("<img"))
        assertTrue(out.images.isEmpty())
    }

    @Test
    fun `relationship targets that escape the archive are refused`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId11")),
            rels = relationships(listOf(imageRelationship("rId11", "../../escape.png"))),
        )
        assertFalse(out.xhtmlBody.contains("<img"))
        assertTrue(out.images.isEmpty())
    }

    @Test
    fun `a drawing without a matching relationship is ignored`() {
        val out = convert(
            document = documentOf(drawingParagraph("rIdMissing")),
            rels = relationships(listOf(imageRelationship("rId4", "media/image1.png"))),
        )
        assertFalse(out.xhtmlBody.contains("<img"))
        assertTrue(out.images.isEmpty())
    }

    @Test
    fun `one picture referenced twice is packaged once`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId4") + drawingParagraph("rId4")),
            rels = relationships(listOf(imageRelationship("rId4", "media/image1.png"))),
        )
        assertEquals(2, Regex("<img ").findAll(out.xhtmlBody).count())
        assertEquals(1, out.images.size)
    }

    @Test
    fun `the picture is refused when the declared part is absent`() {
        val out = convert(
            document = documentOf(drawingParagraph("rId4")),
            rels = relationships(listOf(imageRelationship("rId4", "media/image1.png"))),
            imageExists = { false },
        )
        assertFalse(out.xhtmlBody.contains("<img"))
        assertTrue(out.images.isEmpty())
    }

    @Test
    fun `too many image relationships fail typed instead of growing memory`() {
        val many = List(DocxConverter.MAX_IMAGE_RELATIONSHIPS + 1) { index ->
            imageRelationship("rId$index", "media/m$index.png")
        }
        try {
            convert(
                document = documentOf(drawingParagraph("rId0")),
                rels = relationships(many),
            )
            throw AssertionError("expected the relationship cap to stop the pass")
        } catch (expected: DocxConverterException) {
            assertEquals(DocxConverter.CONTENT_LIMIT_MESSAGE, expected.message)
        }
    }

    // ---- converter: the TOC must never gain a blank label ------------------

    @Test
    fun `heading made only of a picture is body text so the toc has a label`() {
        val out = convert(
            document = documentOf(imageOnlyHeading("rId4")),
            rels = relationships(listOf(imageRelationship("rId4", "media/image1.png"))),
        )
        assertFalse(out.xhtmlBody.contains("<h1"))
        assertTrue(
            "picture-only heading should fall back to a paragraph: ${out.xhtmlBody}",
            out.xhtmlBody.contains("<p><img src=\"media/image1.png\"/></p>"),
        )
        assertTrue(out.headings.isEmpty())
    }

    // ---- packager: bytes, chapter and manifest must agree ------------------

    @Test
    fun `packaged epub carries the picture bytes its manifest declares`() {
        val rels = relationships(listOf(imageRelationship("rId4", "media/image1.png")))
        val source = buildDocx(
            document = documentOf(drawingParagraph("rId4")),
            rels = rels,
            media = mapOf("word/media/image1.png" to pictureBytes),
        )
        val target = File.createTempFile("converted", ".epub")
        try {
            convertTo(target, source, rels)
            val entries = readZip(target)
            assertArrayEquals(
                pictureBytes,
                entries["OEBPS/media/image1.png"],
            )
            val opf = textOf(entries, "OEBPS/content.opf")
            assertTrue(
                "OPF must list the picture: $opf",
                opf.contains("<item id=\"image-0\" href=\"media/image1.png\" media-type=\"image/png\"/>"),
            )
            assertTrue(
                textOf(entries, "OEBPS/chapter.xhtml").contains("<img src=\"media/image1.png\"/>"),
            )
        } finally {
            target.delete()
            source.delete()
        }
    }

    @Test
    fun `relationship without a media part never reaches the chapter or manifest`() {
        val rels = relationships(listOf(imageRelationship("rId4", "media/image1.png")))
        val source = buildDocx(
            document = documentOf(drawingParagraph("rId4")),
            rels = rels,
            media = emptyMap(),
        )
        val target = File.createTempFile("converted", ".epub")
        try {
            convertTo(target, source, rels)
            val entries = readZip(target)
            assertFalse(entries.containsKey("OEBPS/media/image1.png"))
            assertFalse(textOf(entries, "OEBPS/chapter.xhtml").contains("<img"))
            assertFalse(textOf(entries, "OEBPS/content.opf").contains("media/image1.png"))
        } finally {
            target.delete()
            source.delete()
        }
    }

    @Test
    fun `a conversion without relationships stays text only`() {
        val source = buildDocx(
            document = documentOf(drawingParagraph("rId4")),
            rels = null,
            media = mapOf("word/media/image1.png" to pictureBytes),
        )
        val target = File.createTempFile("converted", ".epub")
        try {
            documentStreamOf(source).use { document ->
                EpubPackager.convertTo(target, "No relationships", "no-relationships", document)
            }
            val entries = readZip(target)
            assertFalse(entries.containsKey("OEBPS/media/image1.png"))
            assertFalse(textOf(entries, "OEBPS/chapter.xhtml").contains("<img"))
        } finally {
            target.delete()
            source.delete()
        }
    }

    // ---- helpers -----------------------------------------------------------

    private fun convertTo(target: File, source: File, rels: String) {
        documentStreamOf(source).use { document ->
            ByteArrayInputStream(rels.toByteArray()).use { relationships ->
                EpubPackager.convertTo(
                    target,
                    "Picture book",
                    "picture-book",
                    document,
                    null,
                    relationships,
                    mediaSource = source,
                )
            }
        }
    }

    /** The main part, exactly as `DocxEngineFactory` streams it out of the OPC package. */
    private fun documentStreamOf(source: File): ByteArrayInputStream =
        ByteArrayInputStream(readZip(source).getValue("word/document.xml"))

    private fun buildDocx(document: String, rels: String?, media: Map<String, ByteArray>): File {
        val out = File.createTempFile("source", ".docx")
        out.deleteOnExit()
        ZipOutputStream(out.outputStream()).use { zip ->
            fun write(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            write("word/document.xml", document.toByteArray())
            if (rels != null) write("word/_rels/document.xml.rels", rels.toByteArray())
            media.forEach { (name, bytes) -> write(name, bytes) }
        }
        return out
    }

    private fun readZip(file: File): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipFile(file).use { zip ->
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) {
                val entry = iterator.nextElement()
                entries[entry.name] = zip.getInputStream(entry).readBytes()
            }
        }
        return entries
    }

    private fun textOf(entries: Map<String, ByteArray>, name: String): String =
        entries.getValue(name).toString(Charsets.UTF_8)
}

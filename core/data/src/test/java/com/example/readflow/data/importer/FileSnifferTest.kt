package com.example.readflow.data.importer

import com.example.readflow.model.BookFormat
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Sniffer tests (F1.1): content decides, not names (edgecase §84). */
class FileSnifferTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun header(vararg bytes: Int) = bytes.map { it.toByte() }.toByteArray()

    private fun zipBytes(entries: Map<String, String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `pdf magic detected at offset zero`() {
        val bytes = "%PDF-1.7 rest".toByteArray()
        assertEquals(
            BookFormat.PDF,
            (FileSniffer.sniffHeader(ByteArrayInputStream(bytes)) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `pdf magic detected with junk prefix within scan window`() {
        val junk = ByteArray(200) { 'x'.code.toByte() }
        val bytes = junk + "%PDF-1.4".toByteArray()
        assertEquals(
            BookFormat.PDF,
            (FileSniffer.sniffHeader(ByteArrayInputStream(bytes)) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `ole2 header detected as doc`() {
        val bytes = header(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) + "rest".toByteArray()
        assertEquals(
            BookFormat.DOC,
            (FileSniffer.sniffHeader(ByteArrayInputStream(bytes)) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `epub zip container detected by mimetype member`() {
        val file = tmp.newFile("book.epub")
        file.writeBytes(zipBytes(mapOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to "x")))
        assertEquals(
            BookFormat.EPUB,
            (FileSniffer.sniffZipFile(file) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `docx zip container detected by content types member`() {
        val file = tmp.newFile("book.docx")
        file.writeBytes(zipBytes(mapOf("[Content_Types].xml" to "<Types/>", "word/document.xml" to "<w/>")))
        assertEquals(
            BookFormat.DOCX,
            (FileSniffer.sniffZipFile(file) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `zip without known members is unknown`() {
        val file = tmp.newFile("mystery.zip")
        file.writeBytes(zipBytes(mapOf("random.txt" to "hello")))
        assertEquals(FileSniffer.HeaderVerdict.Unknown, FileSniffer.sniffZipFile(file))
    }

    @Test
    fun `mislabeled epub with docx content resolves to docx`() {
        // Named .epub but is a real OPC container — content wins (F1.1).
        val file = tmp.newFile("mislabelled.epub")
        file.writeBytes(zipBytes(mapOf("[Content_Types].xml" to "<Types/>")))
        assertEquals(
            BookFormat.DOCX,
            (FileSniffer.sniffZipFile(file) as FileSniffer.HeaderVerdict.Match).format,
        )
    }

    @Test
    fun `random bytes are unknown`() {
        val bytes = ByteArray(64) { (it * 31 + 7).toByte() }
        assertEquals(FileSniffer.HeaderVerdict.Unknown, FileSniffer.sniffHeader(ByteArrayInputStream(bytes)))
    }

    @Test
    fun `empty stream is unknown`() {
        assertEquals(FileSniffer.HeaderVerdict.Unknown, FileSniffer.sniffHeader(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun `extension helper lowercases and strips`() {
        assertEquals("epub", FileSniffer.extensionOf("My Book.EPUB"))
        assertEquals("pdf", FileSniffer.extensionOf("no.name.here.PDF"))
        assertTrue(FileSniffer.extensionOf("noext") == null)
    }
}

package com.example.readflow.document.reflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-084, production path: `DocxEngineFactory` must read `document.xml`, its
 * picture relationships **and** the media parts out of the stored DOCX before it
 * stages `converted/{bookId}.epub`. The converter and packager are covered in
 * [com.example.readflow.document.reflow.docx.DocxImageTest]; this proves the
 * engine actually hands them the three parts (spec F5/D5, N10).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxEngineImageTest {

    private val pictureBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x44, 0x55, 0x50,
    )

    private val documentXml = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        |  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        |  xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        |  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
        |  xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
        |<w:body>
        |<w:p><w:r><w:drawing><wp:inline><a:graphic><a:graphicData>
        |<pic:pic><pic:blipFill><a:blip r:embed="rId4"/></pic:blipFill></pic:pic>
        |</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
        |<w:p><w:r><w:t>Text under the picture.</w:t></w:r></w:p>
        |</w:body>
        |</w:document>
    """.trimMargin()

    private val relationshipsXml = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
        |<Relationship Id="rId4"
        |  Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"
        |  Target="media/image1.png"/>
        |</Relationships>
    """.trimMargin()

    @Test
    fun `importing a docx keeps its pictures in the staged epub`() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val stored = buildDocx()
            val cached = File(context.filesDir, "converted/$BOOK_ID.epub")
            cached.delete()
            try {
                val factory = DocxEngineFactory(context, ReflowEngineFactory(context))
                // The EPUB is staged *before* Readium opens it, so the picture
                // assertions hold whether or not the fixture opens as a book.
                factory.open(book(stored), null).getOrNull()?.close()
                assertTrue("conversion must stage a cached EPUB", cached.exists())

                val entries = readZip(cached)
                assertArrayEquals(pictureBytes, entries["OEBPS/media/image1.png"])
                assertTrue(
                    "chapter must reference the picture",
                    textOf(entries, "OEBPS/chapter.xhtml").contains("<img src=\"media/image1.png\"/>"),
                )
                assertTrue(
                    "manifest must declare the picture",
                    textOf(entries, "OEBPS/content.opf").contains(
                        "<item id=\"image-0\" href=\"media/image1.png\" media-type=\"image/png\"/>",
                    ),
                )
                assertEquals(
                    "cache marker must carry the version that added pictures",
                    EpubPackager.CONVERTER_VERSION,
                    textOf(entries, EpubPackager.CONVERTER_MARKER_PATH).trim(),
                )
            } finally {
                cached.delete()
                stored.delete()
            }
        }
    }

    // ---- helpers -----------------------------------------------------------

    private fun book(stored: File) = Book(
        id = BOOK_ID,
        title = "RP-084 fixture",
        author = null,
        format = BookFormat.DOCX,
        sha256 = "",
        sizeBytes = stored.length(),
        storedPath = stored.absolutePath,
        readablePath = null,
        coverPath = null,
        totalPages = null,
        totalWords = null,
        status = BookStatus.NOT_STARTED,
        favorite = false,
        importedAt = 0L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.PENDING,
        progress = ProgressSnapshot.empty(),
    )

    private fun buildDocx(): File {
        val out = File.createTempFile("engine-fixture", ".docx")
        out.deleteOnExit()
        ZipOutputStream(out.outputStream()).use { zip ->
            fun write(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            write("word/document.xml", documentXml.toByteArray())
            write("word/_rels/document.xml.rels", relationshipsXml.toByteArray())
            write("word/media/image1.png", pictureBytes)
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

    companion object {
        const val BOOK_ID = "rp084"
    }
}

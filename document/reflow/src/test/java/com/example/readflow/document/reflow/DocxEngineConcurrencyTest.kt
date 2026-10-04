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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-088: `DocxEngineFactory` staged every conversion at the one fixed path
 * `converted/{bookId}.epub.tmp`. Two opens of the same book — a double-tap on
 * a card, the indexer and the reader racing, a cover fetch during import —
 * therefore wrote the same zip from two threads at once, and the loser's
 * `renameTo` published a half-written file. [DocxEngineFactory.stagingFileFor]
 * gives each conversion its own name next to the target; the `.tmp` suffix is
 * unchanged, which is what keeps RP-002's startup sweep reclaiming an
 * interrupted conversion.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxEngineConcurrencyTest {

    @Test
    fun `each conversion stages to its own file, never the shared fixed name`() {
        val directory = File(System.getProperty("java.io.tmpdir"), "rp088-targets")
        directory.mkdirs()
        val target = File(directory, "$BOOK_ID.epub")
        try {
            val first = DocxEngineFactory.stagingFileFor(target)
            val second = DocxEngineFactory.stagingFileFor(target)

            assertNotEquals(
                "two conversions of one book must not share a staging path",
                first.absolutePath,
                second.absolutePath,
            )
            assertNotEquals(
                "the pre-RP-088 fixed name must never come back",
                File(directory, target.name + DocxEngineFactory.TMP_SUFFIX).absolutePath,
                first.absolutePath,
            )
            listOf(first, second).forEach { staged ->
                assertEquals(directory.absolutePath, staged.parentFile?.absolutePath)
                assertTrue(
                    "the RP-002 sweep only reclaims files ending in ${DocxEngineFactory.TMP_SUFFIX}",
                    staged.name.endsWith(DocxEngineFactory.TMP_SUFFIX),
                )
            }
            first.delete()
            second.delete()
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `two concurrent opens of one book leave a valid epub and no staging temps`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stored = buildDocx()
        val convertedDir = File(context.filesDir, "converted")
        val cached = File(convertedDir, "$BOOK_ID.epub")
        convertedDir.mkdirs()
        convertedDir.listFiles()?.forEach { if (it.name.endsWith(TMP)) it.delete() }
        cached.delete()
        val factory = DocxEngineFactory(context, ReflowEngineFactory(context))
        val book = book(stored)
        try {
            // Both opens start from "no cached EPUB", so both enter convertTo().
            coroutineScope {
                repeat(2) {
                    launch(Dispatchers.IO) {
                        // The fixture may or may not open as a book in Robolectric;
                        // the staging, rename and cleanup below must hold either way.
                        runCatching { factory.open(book, null).getOrThrow().close() }
                    }
                }
            }
            assertTrue("conversion must publish the cached EPUB", cached.exists())

            // A zip two threads interleaved would throw here or miss entries.
            val entries = readZip(cached)
            assertTrue(entries.containsKey("OEBPS/chapter.xhtml"))
            assertTrue(entries.containsKey("OEBPS/nav.xhtml"))
            assertEquals(
                EpubPackager.CONVERTER_VERSION,
                textOf(entries, EpubPackager.CONVERTER_MARKER_PATH).trim(),
            )

            val leftovers = convertedDir.listFiles()
                ?.filter { it.name.endsWith(TMP) }
                .orEmpty()
            assertTrue("staging temps must be cleaned up: $leftovers", leftovers.isEmpty())
            assertFalse(cached.name.endsWith(TMP))
        } finally {
            cached.delete()
            stored.delete()
        }
    }

    // ---- helpers -----------------------------------------------------------

    private fun book(stored: File) = Book(
        id = BOOK_ID,
        title = "RP-088 fixture",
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
        val out = File.createTempFile("rp088-fixture", ".docx")
        out.deleteOnExit()
        ZipOutputStream(out.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(DOCUMENT_XML.toByteArray())
            zip.closeEntry()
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
        const val BOOK_ID = "rp088"
        const val TMP = ".tmp"

        private val DOCUMENT_XML = """
            |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter</w:t></w:r></w:p>
            |<w:p><w:r><w:t>Body text for the concurrency fixture.</w:t></w:r></w:p>
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}

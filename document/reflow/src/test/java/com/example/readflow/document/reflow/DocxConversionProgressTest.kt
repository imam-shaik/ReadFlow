package com.example.readflow.document.reflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.ConversionStage
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-086 (spec F5 AC): the DOCX conversion used to run with no progress at all
 * — a multi-megabyte book sat behind a dead card until it finished or died.
 *
 * The conversion now reports a stage as each real step starts. This pins the
 * production path (`DocxEngineFactory.open`, not the packager in isolation):
 * the whole pass is seen exactly once, in order, off the main thread, and the
 * elapsed time per step is written to the test's output as the timing record
 * the remediation plan asks for ("Verify: manual record").
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxConversionProgressTest {

    @Test
    fun `a conversion reports every stage once, in order, off the main thread`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stored = buildDocx()
        val convertedDir = File(context.filesDir, "converted")
        val cached = File(convertedDir, "$BOOK_ID.epub")
        convertedDir.mkdirs()
        convertedDir.listFiles()?.forEach { if (it.name.endsWith(TMP)) it.delete() }
        cached.delete()

        val stages = mutableListOf<ConversionStage>()
        val stamps = mutableListOf<Pair<ConversionStage, Long>>()
        val threads = mutableSetOf<String>()
        val factory = DocxEngineFactory(context, ReflowEngineFactory(context))
        try {
            runCatching {
                factory.open(book(stored), password = null) { stage ->
                    stages += stage
                    stamps += stage to System.nanoTime()
                    threads += Thread.currentThread().name
                }
            }

            assertEquals(
                "the bar must see the whole pass exactly once, in order",
                listOf(
                    ConversionStage.OPENING,
                    ConversionStage.READING,
                    ConversionStage.CONVERTING,
                    ConversionStage.WRITING,
                    ConversionStage.DONE,
                ),
                stages,
            )
            assertTrue(
                "the cached EPUB must exist before DONE is reported",
                cached.exists(),
            )
            assertFalse(
                "the conversion must not run on the main thread: $threads",
                threads.contains("main"),
            )
            recordTiming(stored, stamps)
        } finally {
            cached.delete()
            stored.delete()
        }
    }

    /**
     * RP-086's timing record: nanoseconds between consecutive stage reports for
     * this pass, printed into the test output so the evidence entry can quote
     * real numbers instead of a claim.
     */
    private fun recordTiming(stored: File, stamps: List<Pair<ConversionStage, Long>>) {
        if (stamps.size < 2) return
        val steps = stamps.zipWithNext().joinToString(", ") { (before, after) ->
            "${before.first.name}→${after.first.name}=${(after.second - before.second) / 1_000_000}ms"
        }
        println(
            "RP-086 timing: ${stored.length()} bytes, " +
                "total=${(stamps.last().second - stamps.first().second) / 1_000_000}ms [$steps]",
        )
    }

    // ---- fixtures ----------------------------------------------------------

    private fun book(stored: File) = Book(
        id = BOOK_ID,
        title = "RP-086 fixture",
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

    /** A fixture large enough that the steps are separately timed. */
    private fun buildDocx(): File {
        val out = File.createTempFile("rp086-fixture", ".docx")
        out.deleteOnExit()
        val body = buildString {
            append("""<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter</w:t></w:r></w:p>""")
            repeat(PARAGRAPH_COUNT) { index ->
                append("<w:p><w:r><w:t>Paragraph $index of the progress fixture.</w:t></w:r></w:p>")
            }
        }
        ZipOutputStream(out.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(documentXml(body).toByteArray())
            zip.closeEntry()
        }
        return out
    }

    private fun documentXml(body: String) = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
        |<w:body>$body</w:body>
        |</w:document>
    """.trimMargin()

    companion object {
        const val BOOK_ID = "rp086"
        const val TMP = ".tmp"

        /** Named so the fixture size is a documented choice, not an accident. */
        const val PARAGRAPH_COUNT = 2_000
    }
}

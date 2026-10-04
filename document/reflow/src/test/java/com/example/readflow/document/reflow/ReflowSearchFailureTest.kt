package com.example.readflow.document.reflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.model.AppError
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-097: a failed search reported itself as "no matches".
 *
 * Readium's [org.readium.r2.shared.publication.services.search.SearchIterator]
 * answers in three ways: a page of hits, `success(null)` once the reading order
 * is exhausted, or a `failure` carrying a typed `SearchError` — a chapter that
 * could not be read, or whatever the search implementation threw. The engine
 * flattened the last two into `getOrNull() ?: break`, so a reader searching a
 * book whose second chapter could not be read was told the book contained
 * nothing.
 *
 * Contract: a healthy book still yields hits, and a search that cannot finish
 * throws a typed [AppError] instead of returning an empty list.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowSearchFailureTest {

    private var file: File? = null
    private var session: EpubSession? = null

    @Before
    fun setUp() {
        file = File.createTempFile("reflow-search-failure", ".epub")
    }

    @After
    fun tearDown() {
        runCatching { session?.close() }
        file?.delete()
        session = null
        file = null
    }

    @Test
    fun `a healthy book still returns its matches`() {
        val hits = runBlocking { open(secondChapter = SECOND_CHAPTER_INTACT).search(SEARCH_TEXT) }

        assertTrue(
            "search must return the matches it finds (got ${hits.size})",
            hits.isNotEmpty(),
        )
    }

    @Test
    fun `a chapter that cannot be read fails the search instead of reporting no matches`() {
        val opened = open(secondChapter = SECOND_CHAPTER_UNREADABLE)

        val failure = runCatching { runBlocking { opened.search(SEARCH_TEXT) } }.exceptionOrNull()

        assertNotNull(
            "a search that could not finish must fail, not return an empty list",
            failure,
        )
        assertTrue(
            "the failure must be typed so the reader's failure matrix can show it " +
                "(got $failure)",
            failure is AppError,
        )
    }

    private fun open(secondChapter: Int): EpubSession {
        val epub = requireNotNull(file) { "setUp must run first" }
        writeBook(epub, secondChapter)
        return runBlocking {
            EpubSession(
                ApplicationProvider.getApplicationContext<Context>(),
                "book-search-failure",
                epub,
                null,
            ).apply { prepare() }
        }.also { session = it }
    }

    /**
     * A minimal EPUB 3 shaped exactly like what [EpubPackager] writes: two
     * chapters, the second of which can be left intact or have its compressed
     * payload replaced with bytes no inflater can read.
     *
     * Corrupting the payload — rather than dropping the file — is the whole
     * point: Readium measures a chapter from the archive's entry metadata, so
     * the spine, the positions and the book itself resolve normally. Only the
     * moment search reaches for the chapter's text fails, which is the
     * `SearchError` the engine used to swallow.
     */
    private fun writeBook(target: File, secondChapter: Int) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            writeStored(zip, EpubPackager.MIMETYPE, EpubPackager.MIMETYPE_CONTENT)
            writeText(zip, EpubPackager.CONTAINER_PATH, EpubPackager.CONTAINER_XML)
            writeText(zip, EpubPackager.OPF_PATH, packageDocument)
            writeText(zip, NAV_PATH, navDocument)
            writeText(zip, CHAPTER_ONE_PATH, chapter("Chapter one", "the harbour at dusk"))
            writeText(zip, CHAPTER_TWO_PATH, chapter("Chapter two", "the $SEARCH_TEXT"))
        }
        if (secondChapter == SECOND_CHAPTER_UNREADABLE) corruptEntry(target, CHAPTER_TWO_PATH)
    }

    private fun writeStored(zip: ZipOutputStream, name: String, content: String) {
        val bytes = content.toByteArray()
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = size
            crc = CRC32().apply { update(bytes) }.value
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeText(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray())
        zip.closeEntry()
    }

    /**
     * Replaces [entryName]'s compressed payload with bytes that cannot inflate,
     * leaving its local header and the central directory untouched.
     *
     * Everything Readium uses to *locate* a chapter lives in those headers —
     * the compressed size, the entry name, the local offset — so the book still
     * opens and still knows how long the chapter is. The bytes themselves are
     * what the search has to read, and a payload of 0xFF starts with a reserved
     * block type, so the inflater refuses it immediately.
     */
    private fun corruptEntry(target: File, entryName: String) {
        val bytes = target.readBytes()
        val name = entryName.toByteArray(Charsets.UTF_8)
        var at = 0
        var localOffset = -1
        var payloadSize = 0
        while (at + CENTRAL_DIRECTORY_HEADER_BYTES <= bytes.size) {
            if (read32(bytes, at) != CENTRAL_DIRECTORY_SIGNATURE) {
                at++
                continue
            }
            val nameLength = read16(bytes, at + CENTRAL_NAME_LENGTH_OFFSET)
            val extraLength = read16(bytes, at + CENTRAL_EXTRA_LENGTH_OFFSET)
            val commentLength = read16(bytes, at + CENTRAL_COMMENT_LENGTH_OFFSET)
            val named = at + CENTRAL_NAME_OFFSET
            if (nameLength == name.size && bytes.copyOfRange(named, named + nameLength).contentEquals(name)) {
                payloadSize = read32(bytes, at + CENTRAL_COMPRESSED_SIZE_OFFSET)
                localOffset = read32(bytes, at + CENTRAL_LOCAL_HEADER_OFFSET)
                break
            }
            at += CENTRAL_DIRECTORY_HEADER_BYTES + nameLength + extraLength + commentLength
        }
        check(localOffset >= 0 && read32(bytes, localOffset) == LOCAL_FILE_HEADER_SIGNATURE) {
            "$entryName is not where $target says it is"
        }
        val payloadStart = localOffset +
            LOCAL_FILE_HEADER_BYTES +
            read16(bytes, localOffset + LOCAL_NAME_LENGTH_OFFSET) +
            read16(bytes, localOffset + LOCAL_EXTRA_LENGTH_OFFSET)
        check(payloadStart + payloadSize <= bytes.size) {
            "$entryName claims $payloadSize payload bytes that $target does not have"
        }
        bytes.fill(UNREADABLE_BYTE, payloadStart, payloadStart + payloadSize)
        target.writeBytes(bytes)
    }

    private fun read16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun read32(bytes: ByteArray, at: Int): Int =
        read16(bytes, at) or (read16(bytes, at + 2) shl 16)

    private fun chapter(title: String, text: String): String = """
        |<?xml version="1.0" encoding="utf-8"?>
        |<!DOCTYPE html>
        |<html xmlns="http://www.w3.org/1999/xhtml">
        |<head><meta charset="utf-8"/><title>$title</title></head>
        |<body><h1>$title</h1><p>$text</p></body>
        |</html>
    """.trimMargin()

    private companion object {
        /** The term search looks for; it lives only in chapter two. */
        const val SEARCH_TEXT = "lantern"

        /** Second chapter written as-is, or with an unreadable payload. */
        const val SECOND_CHAPTER_INTACT = 0
        const val SECOND_CHAPTER_UNREADABLE = 1

        const val NAV_PATH = "OEBPS/nav.xhtml"
        const val CHAPTER_ONE_PATH = "OEBPS/chapter1.xhtml"
        const val CHAPTER_TWO_PATH = "OEBPS/chapter2.xhtml"

        /** ZIP signatures and record layout (APPNOTE 4.4). */
        const val LOCAL_FILE_HEADER_SIGNATURE = 0x04034B50
        const val CENTRAL_DIRECTORY_SIGNATURE = 0x02014B50
        const val LOCAL_FILE_HEADER_BYTES = 30
        const val LOCAL_NAME_LENGTH_OFFSET = 26
        const val LOCAL_EXTRA_LENGTH_OFFSET = 28
        const val CENTRAL_DIRECTORY_HEADER_BYTES = 46
        const val CENTRAL_COMPRESSED_SIZE_OFFSET = 20
        const val CENTRAL_NAME_LENGTH_OFFSET = 28
        const val CENTRAL_EXTRA_LENGTH_OFFSET = 30
        const val CENTRAL_COMMENT_LENGTH_OFFSET = 32
        const val CENTRAL_LOCAL_HEADER_OFFSET = 42
        const val CENTRAL_NAME_OFFSET = 46

        /** 0xFF opens a deflate block with the reserved BTYPE — never inflates. */
        val UNREADABLE_BYTE: Byte = 0xFF.toByte()

        val packageDocument = """
            |<?xml version="1.0" encoding="utf-8"?>
            |<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
            |  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            |    <dc:identifier id="bookid">rp-097-search-failure</dc:identifier>
            |    <dc:title>Search failure</dc:title>
            |    <dc:language>und</dc:language>
            |    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
            |  </metadata>
            |  <manifest>
            |    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            |    <item id="one" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
            |    <item id="two" href="chapter2.xhtml" media-type="application/xhtml+xml"/>
            |  </manifest>
            |  <spine>
            |    <itemref idref="one"/>
            |    <itemref idref="two"/>
            |  </spine>
            |</package>
        """.trimMargin()

        val navDocument = """
            |<?xml version="1.0" encoding="utf-8"?>
            |<!DOCTYPE html>
            |<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            |<head><title>Table of contents</title></head>
            |<body><nav epub:type="toc" id="toc"><h1>Table of contents</h1>
            |<ol>
            |  <li><a href="chapter1.xhtml">Chapter one</a></li>
            |  <li><a href="chapter2.xhtml">Chapter two</a></li>
            |</ol>
            |</nav></body>
            |</html>
        """.trimMargin()
    }
}

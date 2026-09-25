package com.example.readflow.data.importer

import com.example.readflow.model.BookFormat
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Content sniffer (spec F1.1): file managers often mislabel EPUB/DOCX, so import
 * decides the format from magic bytes, not names/MIME (edgecase §84 untrusted input).
 *
 * Streaming path: [sniffHeader] resolves PDF and DOC immediately; ZIP-family files
 * (EPUB/DOCX) are signalled as [HeaderVerdict.ZipContainer] and disambiguated by
 * [sniffZipFile] once the atomic copy exists — member inspection needs a file handle.
 *
 * Magic references (public file-format specs):
 * - PDF:  `%PDF-` within the first KB (the spec tolerates a header offset)
 * - ZIP:  `PK\x03\x04` (or empty-archive `PK\x05\x06`) — EPUB iff a `mimetype`
 *   member carries `application/epub+zip`; DOCX iff `[Content_Types].xml` exists
 * - DOC:  OLE2 compound document `D0 CF 11 E0 A1 B1 1A E1`
 */
object FileSniffer {

    sealed interface HeaderVerdict {
        data class Match(val format: BookFormat) : HeaderVerdict

        /** ZIP family — could be EPUB or DOCX; call [sniffZipFile] on the local copy. */
        data object ZipContainer : HeaderVerdict

        /** Readable bytes but no supported container — reject even if the name looks right. */
        data object Unknown : HeaderVerdict
    }

    private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val ZIP_MAGIC_EMPTY = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
    )

    /** EPUB requires this exact member with this exact content (OCF spec). */
    private const val EPUB_MIMETYPE_MEMBER = "mimetype"
    private const val EPUB_MIMETYPE_CONTENT = "application/epub+zip"

    /** OPC (DOCX) container marker member. */
    private const val OPC_CONTENT_TYPES_MEMBER = "[Content_Types].xml"

    /** How many leading bytes to inspect. */
    private const val HEADER_SCAN_BYTES = 1024

    /** Classifies the first bytes of a stream. */
    fun sniffHeader(header: ByteArray): HeaderVerdict = when {
        startsWith(header, OLE2_MAGIC) -> HeaderVerdict.Match(BookFormat.DOC)
        indexOf(header, PDF_MAGIC) in 0 until HEADER_SCAN_BYTES -> HeaderVerdict.Match(BookFormat.PDF)
        startsWith(header, ZIP_MAGIC) || startsWith(header, ZIP_MAGIC_EMPTY) -> HeaderVerdict.ZipContainer
        else -> HeaderVerdict.Unknown
    }

    /** Convenience: reads up to [HEADER_SCAN_BYTES] from [input] and classifies. */
    fun sniffHeader(input: InputStream): HeaderVerdict = sniffHeader(readUpTo(input, HEADER_SCAN_BYTES))

    /**
     * Reads up to [max] bytes from [input] (API-28-safe replacement for
     * `InputStream.readNBytes`, which is API 33+ — lint error otherwise).
     * Blocks until [max] bytes are read, the stream ends, or read returns 0/-1.
     */
    private fun readUpTo(input: InputStream, max: Int): ByteArray {
        val buffer = ByteArray(max)
        var offset = 0
        while (offset < max) {
            val read = input.read(buffer, offset, max - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == max) buffer else buffer.copyOf(offset)
    }

    /** Disambiguates a ZIP-family container from its local copy (EPUB vs DOCX). */
    fun sniffZipFile(file: File): HeaderVerdict = runCatching {
        ZipFile(file).use { zip ->
            val epubEntry = zip.getEntry(EPUB_MIMETYPE_MEMBER)
            if (epubEntry != null) {
                val content = zip.getInputStream(epubEntry).use {
                    readUpTo(it, EPUB_MIMETYPE_CONTENT.length)
                }
                if (content.toString(Charsets.US_ASCII).trim() == EPUB_MIMETYPE_CONTENT) {
                    return@runCatching HeaderVerdict.Match(BookFormat.EPUB)
                }
            }
            if (zip.getEntry(OPC_CONTENT_TYPES_MEMBER) != null) {
                return@runCatching HeaderVerdict.Match(BookFormat.DOCX)
            }
            HeaderVerdict.Unknown
        }
    }.getOrDefault(HeaderVerdict.Unknown)

    /** Extension fallback used only when content alone cannot disambiguate. */
    fun extensionOf(name: String): String? =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.isNotBlank() }

    private fun startsWith(header: ByteArray, magic: ByteArray): Boolean {
        if (header.size < magic.size) return false
        for (i in magic.indices) {
            if (header[i] != magic[i]) return false
        }
        return true
    }

    private fun indexOf(header: ByteArray, magic: ByteArray): Int {
        if (header.size < magic.size) return -1
        outer@ for (i in 0..header.size - magic.size) {
            for (j in magic.indices) {
                if (header[i + j] != magic[j]) continue@outer
            }
            return i
        }
        return -1
    }
}

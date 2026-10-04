package com.example.readflow.document.reflow.docx

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Hardened ZIP access for untrusted DOCX archives (spec F1.3, §7.3, N10).
 *
 * The conversion never extracts to disk — it streams the two named parts out of
 * the archive — so there is no archive-supplied path to escape with (zip-slip is
 * structurally impossible). What is left is the hostile-expansion risk, and that
 * is enforced on the **real** conversion path by [openEntryBounded]: per-entry
 * and cumulative byte caps trip before a "document.xml" can exhaust memory
 * (RP-069/RP-090; the previous caps only guarded a `extract()` nobody called).
 */
class SafeZipReader(private val source: File) {

    /**
     * Which cap an archive tripped (RP-089).
     *
     * This helper is pure and holds no `Context`, so it names the case rather
     * than the sentence: `DocxEngineFactory` maps the reason onto the
     * translatable copy in `res/values/strings.xml`. [AppException]'s own
     * `message` is the reason name — a stable token for logs and `cause`, never
     * shown to the user.
     */
    enum class Reason { ENTRY_TOO_LARGE, ARCHIVE_TOO_LARGE }

    class AppException(val reason: Reason) : Exception(reason.name)

    /** Opens the archive; caller must [ZipFile.close]. */
    fun open(): ZipFile = ZipFile(source)

    /**
     * RP-069: streams [name] out of [zip] under the entry and total caps.
     * [runningTotal] is the conversion's shared byte counter (one long box per
     * conversion) so `document.xml + numbering.xml` cannot each sit just under
     * the per-entry cap. Returns null when the entry is absent.
     *
     * The caps are enforced **as bytes are read**, not after: a 200 MB entry is
     * refused at byte `MAX_ENTRY_BYTES + 1`, never allocated.
     */
    fun openEntryBounded(zip: ZipFile, name: String, runningTotal: LongArray): InputStream? {
        val entry = zip.getEntry(name) ?: return null
        // Header size is only a pre-check — streamed archives report -1 and must
        // still be capped while reading.
        if (entry.size > MAX_ENTRY_BYTES) throw AppException(Reason.ENTRY_TOO_LARGE)
        return CappedEntryStream(zip.getInputStream(entry), runningTotal)
    }

    /**
     * One archive entry, refused the moment it exceeds [MAX_ENTRY_BYTES] or
     * pushes the shared total past [MAX_TOTAL_BYTES].
     */
    private class CappedEntryStream(
        private val delegate: InputStream,
        private val runningTotal: LongArray,
    ) : InputStream() {
        private var entryRead = 0L

        override fun read(): Int {
            val byte = delegate.read()
            if (byte >= 0) count(1L)
            return byte
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = delegate.read(b, off, len)
            if (read > 0) count(read.toLong())
            return read
        }

        private fun count(n: Long) {
            entryRead += n
            if (entryRead > MAX_ENTRY_BYTES) throw AppException(Reason.ENTRY_TOO_LARGE)
            runningTotal[0] += n
            if (runningTotal[0] > MAX_TOTAL_BYTES) throw AppException(Reason.ARCHIVE_TOO_LARGE)
        }

        override fun close() {
            delegate.close()
        }
    }

    companion object {
        /** Any single DOCX part above 64 MB is not a text document. */
        const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

        /** Total uncompressed input cap (200 MB) for the whole conversion. */
        const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
    }
}

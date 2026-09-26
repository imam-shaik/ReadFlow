package com.example.readflow.document.reflow.docx

import java.io.File
import java.util.zip.ZipFile

/**
 * Hardened ZIP reader for untrusted DOCX archives (spec F1.3, §7.3, N10):
 * - zip-slip: entries must resolve inside the destination (canonical-path check);
 * - zip bomb: entry count, per-entry size and cumulative size/ratio capped;
 * - name safety: rejects absolute paths and backslash traversal.
 */
class SafeZipReader(private val source: File) {

    class AppException(message: String) : Exception(message)

    /** Opens the archive; caller must [ZipFile.close]. */
    fun open(): ZipFile = ZipFile(source)

    /**
     * Streams the named entries of [zip] into [destDir] (which must not exist yet or
     * be empty), enforcing every cap while copying. Returns the extracted files.
     */
    fun extract(zip: ZipFile, names: Collection<String>, destDir: File): List<File> {
        destDir.mkdirs()
        val canonicalDest = destDir.canonicalPath + File.separator
        val extracted = mutableListOf<File>()
        var totalOut = 0L
        var count = 0
        for (name in names) {
            val entry = zip.getEntry(name) ?: continue
            count++
            if (count > MAX_ENTRIES) throw AppException(TOO_MANY_ENTRIES)
            if (entry.isDirectory) continue
            if (name.contains('\\') || name.startsWith('/') || name.contains("..")) {
                throw AppException(ZIP_SLIP)
            }
            val target = destDir.resolve(name)
            if (!target.canonicalPath.startsWith(canonicalDest)) throw AppException(ZIP_SLIP)
            target.parentFile?.mkdirs()
            zip.getInputStream(entry).use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        written += read
                        if (written > MAX_ENTRY_BYTES) throw AppException(ENTRY_TOO_LARGE)
                        out.write(buffer, 0, read)
                    }
                }
            }
            totalOut += target.length()
            if (totalOut > MAX_TOTAL_BYTES) throw AppException(ARCHIVE_TOO_LARGE)
            if (source.length() > 0 && totalOut > source.length() * MAX_TOTAL_RATIO) {
                throw AppException(ARCHIVE_TOO_LARGE)
            }
            extracted += target
        }
        return extracted
    }

    companion object {
        /** A word-processing document has tens of entries; hundreds means hostility. */
        const val MAX_ENTRIES = 512

        /** Any single DOCX part above 64 MB is not a text document. */
        const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

        /** Total uncompressed output cap (200 MB) for the whole archive. */
        const val MAX_TOTAL_BYTES = 200L * 1024 * 1024

        /** Uncompressed:size ratio cap — real DOCX stay far below this. */
        const val MAX_TOTAL_RATIO = 200.0

        const val BUFFER_SIZE = 64 * 1024

        const val ZIP_SLIP = "Archive contains an unsafe path."
        const val TOO_MANY_ENTRIES = "Archive contains too many entries."
        const val ENTRY_TOO_LARGE = "Archive entry is too large."
        const val ARCHIVE_TOO_LARGE = "Archive expands beyond safe limits."
    }
}

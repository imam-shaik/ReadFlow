package com.example.readflow.document.reflow

import android.content.Context
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.document.reflow.docx.DocxConverter
import com.example.readflow.document.reflow.docx.DocxConverterException
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.document.reflow.docx.SafeZipReader
import com.example.readflow.model.Book
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * DOCX engine (spec F5, D5): converts the DOCX into a normalised, cached EPUB
 * (`converted/{bookId}.epub`) and opens it through the Readium path — highlights,
 * search, positions and speed reading then work exactly as EPUB.
 *
 * Cache key is converterVersion (D5): regeneration happens only when the converter
 * changes. The stored DOCX itself is never modified (N3).
 *
 * Legacy DOC (D5/ADR-001 outcome): Android has no viable on-device `.doc` renderer
 * within the licence/size budget — the honest typed error asks the user to save
 * as DOCX instead of shipping a broken reader (N10, edgecase §111).
 */
class DocxEngineFactory(
    private val context: Context,
    private val reflowFactory: ReflowEngineFactory,
) : DocumentEngineFactory {

    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (book.format == com.example.readflow.model.BookFormat.DOC) {
                    throw AppError.Unsupported(DOC_MESSAGE)
                }
                val stored = File(book.storedPath)
                if (!stored.exists()) throw AppError.NotFound()

                val converted = convertedFile(book.id)
                if (!converted.exists() || cachedVersion(converted) != CONVERTER_VERSION) {
                    convertTo(stored, converted, book.title, book.id)
                }

                val epubBook = book.copy(storedPath = converted.absolutePath)
                reflowFactory.open(epubBook, password).getOrThrow()
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is kotlinx.coroutines.CancellationException -> throw e
                    // RP-069: hostile/oversized archives and over-budget content
                    // now fail typed with the reason, not as a generic read error.
                    is SafeZipReader.AppException ->
                        throw AppError.Corrupt(e.message ?: CONVERT_FAILED_MESSAGE, e)
                    is DocxConverterException ->
                        throw AppError.Corrupt(e.message ?: CONVERT_FAILED_MESSAGE, e)
                    else -> throw AppError.Io(cause = e)
                }
            }
        }

    /** Converted-EPUB cache location (D5: `files/converted/{bookId}.epub`). */
    private fun convertedFile(bookId: String): File =
        File(context.filesDir, "$CONVERTED_DIR/$bookId.$EPUB_EXTENSION")

    /** Marks a cached EPUB with the converter version for cache invalidation. */
    private fun cachedVersion(converted: File): String =
        runCatching { ZipFile(converted).use { zip -> zip.getEntry(MARKER_ENTRY)?.let { entry ->
            zip.getInputStream(entry).bufferedReader().use { it.readText().trim() }
        } } }.getOrNull().orEmpty()

    private fun convertTo(stored: File, target: File, title: String, bookId: String) {
        val safe = SafeZipReader(stored)
        val zip = safe.open()
        try {
            // RP-069/RP-084: one shared byte counter across every part this
            // conversion reads — text, definitions, relationships and pictures —
            // so the caps apply to what the conversion actually consumes: a
            // 200 MB `document.xml` (or media collection) is refused at byte
            // 64 MB + 1 instead of being materialised. (The old `extract()` that
            // guarded these caps was never called from production.)
            val runningTotal = LongArray(1)
            // RP-088: stage next to the target under a name nobody else holds,
            // then atomic rename (§7.7 crash recovery).
            val tmp = stagingFileFor(target)
            try {
                safe.openEntryBounded(zip, DOCX_DOCUMENT_ENTRY, runningTotal)?.use { doc ->
                    // RP-084: relationships resolve the pictures in document.xml
                    // and [stored] supplies their bytes; one shared counter keeps
                    // the whole conversion — text plus media — under the cap.
                    val numbering = safe.openEntryBounded(zip, DOCX_NUMBERING_ENTRY, runningTotal)
                    val relationships =
                        safe.openEntryBounded(zip, DOCX_RELATIONSHIPS_ENTRY, runningTotal)
                    val styles = safe.openEntryBounded(zip, DOCX_STYLES_ENTRY, runningTotal)
                    val footnotes = safe.openEntryBounded(zip, DOCX_FOOTNOTES_ENTRY, runningTotal)
                    try {
                        EpubPackager.convertTo(
                            tmp,
                            title,
                            bookId,
                            doc,
                            numbering,
                            relationships,
                            styles,
                            footnotes,
                            stored,
                            runningTotal,
                        )
                    } finally {
                        numbering?.close()
                        relationships?.close()
                        styles?.close()
                        footnotes?.close()
                    }
                } ?: throw DocxConverterException(MISSING_DOCUMENT_XML)
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) throw AppError.Io(CONVERT_CACHE_MESSAGE)
                }
            } finally {
                tmp.delete()
            }
        } finally {
            zip.close()
        }
    }


    companion object {
        const val CONVERTED_DIR = "converted"
        const val EPUB_EXTENSION = "epub"

        /** Suffix of the staged conversion, matched by the startup `*.tmp` sweeper (RP-002). */
        const val TMP_SUFFIX = ".tmp"

        /**
         * RP-088: the staging file for **one** conversion of [target].
         *
         * The pre-RP-088 name was the fixed `target.name + TMP_SUFFIX`, so two
         * opens of the same book — a double-tapped card, the indexer racing the
         * reader, a cover fetch during import — wrote the same zip from two
         * threads and the later `renameTo` could publish a half-written file.
         * `createTempFile` picks a name no other conversion holds and creates
         * it atomically, in the target's own directory so the rename stays on
         * one filesystem.
         *
         * The `.tmp` suffix is deliberately unchanged: RP-002's startup sweep
         * reclaims stale `.tmp` files in `converted/`, so a conversion
         * interrupted by process death is still deleted on the next cold start
         * (`StorageSweeper`, `core/data`).
         */
        internal fun stagingFileFor(target: File): File {
            target.parentFile?.mkdirs()
            return File.createTempFile(target.name, TMP_SUFFIX, target.parentFile)
        }

        /** DOCX main part, definitions and side parts in the OPC package. */
        const val DOCX_DOCUMENT_ENTRY = "word/document.xml"
        const val DOCX_NUMBERING_ENTRY = "word/numbering.xml"
        const val DOCX_RELATIONSHIPS_ENTRY = "word/_rels/document.xml.rels"

        /** RP-085: style definitions (heading names) and footnotes (endnotes). */
        const val DOCX_STYLES_ENTRY = "word/styles.xml"
        const val DOCX_FOOTNOTES_ENTRY = "word/footnotes.xml"

        /** Cache-invalidation marker entry read from the generated EPUB. */
        val MARKER_ENTRY = com.example.readflow.document.reflow.docx.EpubPackager.CONVERTER_MARKER_PATH

        /** Bump when the converter output changes materially (D5). */
        val CONVERTER_VERSION = com.example.readflow.document.reflow.docx.EpubPackager.CONVERTER_VERSION

        const val DOC_MESSAGE =
            "This legacy Word document can't be opened. Please save it as DOCX and import again."
        const val MISSING_DOCUMENT_XML = "This DOCX file is missing its document part."
        const val CONVERT_FAILED_MESSAGE = "This Word document couldn't be converted."
        const val CONVERT_CACHE_MESSAGE = "Couldn't save the converted copy."
    }
}

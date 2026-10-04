package com.example.readflow.document.reflow

import android.content.Context
import com.example.readflow.document.ConversionStage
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
        open(book, password, onProgress = {})

    /**
     * RP-086 (spec F5 AC): the conversion runs off the main thread **with
     * progress**. [onProgress] is called on the converting thread with each
     * [ConversionStage] as it starts — `OPENING` and `DONE` from here, the
     * three middle stages from [EpubPackager.convertTo].
     *
     * The bare [open] above delegates with a no-op listener, so nothing that
     * does not care about progress pays for it.
     */
    suspend fun open(
        book: Book,
        password: String?,
        onProgress: (ConversionStage) -> Unit,
    ): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (book.format == com.example.readflow.model.BookFormat.DOC) {
                    throw AppError.Unsupported(context.getString(R.string.docx_legacy_doc_unsupported))
                }
                val stored = File(book.storedPath)
                if (!stored.exists()) throw AppError.NotFound()

                val converted = convertedFile(book.id)
                if (!converted.exists() || cachedVersion(converted) != CONVERTER_VERSION) {
                    convertTo(stored, converted, book.title, book.id, onProgress)
                }

                val epubBook = book.copy(storedPath = converted.absolutePath)
                reflowFactory.open(epubBook, password).getOrThrow()
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is kotlinx.coroutines.CancellationException -> throw e
                    // RP-069: hostile/oversized archives and over-budget content
                    // now fail typed with the reason, not as a generic read error.
                    // RP-089: the helpers above are Context-free, so they name the
                    // case and this boundary — the one place holding a Context —
                    // turns it into the translatable sentence.
                    is SafeZipReader.AppException -> throw AppError.Corrupt(
                        context.getString(
                            when (e.reason) {
                                SafeZipReader.Reason.ENTRY_TOO_LARGE ->
                                    R.string.docx_archive_entry_too_large
                                SafeZipReader.Reason.ARCHIVE_TOO_LARGE ->
                                    R.string.docx_archive_too_large
                            },
                        ),
                        e,
                    )
                    is DocxConverterException ->
                        throw AppError.Corrupt(context.getString(R.string.docx_content_limit), e)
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

    private fun convertTo(
        stored: File,
        target: File,
        title: String,
        bookId: String,
        onProgress: (ConversionStage) -> Unit,
    ) {
        onProgress(ConversionStage.OPENING)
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
                            onProgress = onProgress,
                        )
                    } finally {
                        numbering?.close()
                        relationships?.close()
                        styles?.close()
                        footnotes?.close()
                    }
                } ?: throw AppError.Corrupt(context.getString(R.string.docx_missing_document_part))
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) {
                        throw AppError.Io(context.getString(R.string.docx_convert_cache_failed))
                    }
                }
                // RP-086: only a published cache counts as done, so a pass that
                // dies before the rename never reports 100%.
                onProgress(ConversionStage.DONE)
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
    }
}

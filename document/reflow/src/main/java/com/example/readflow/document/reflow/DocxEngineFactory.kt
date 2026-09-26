package com.example.readflow.document.reflow

import android.content.Context
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.document.reflow.docx.DocxConverter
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
                    convertTo(stored, converted, book.title)
                }

                val epubBook = book.copy(storedPath = converted.absolutePath)
                reflowFactory.open(epubBook, password).getOrThrow()
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is kotlinx.coroutines.CancellationException -> throw e
                    is DocxConverterException -> throw AppError.Corrupt(e.message ?: CONVERT_FAILED_MESSAGE, e)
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

    private fun convertTo(stored: File, target: File, title: String) {
        val safe = SafeZipReader(stored)
        val zip = safe.open()
        try {
            val documentEntry = zip.getEntry(DOCX_DOCUMENT_ENTRY)
                ?: throw DocxConverterException(MISSING_DOCUMENT_XML)
            val numberingEntry = zip.getEntry(DOCX_NUMBERING_ENTRY)

            val documentStream = zip.getInputStream(documentEntry)
            val numberingStream = numberingEntry?.let { zip.getInputStream(it) }

            // Stage next to the target, then atomic rename (§7.7 crash recovery).
            val tmp = File(target.parentFile, target.name + ".tmp")
            try {
                documentStream.use { doc ->
                    numberingStream?.use { num ->
                        EpubPackager.convertTo(tmp, title, doc, num)
                    } ?: EpubPackager.convertTo(tmp, title, doc)
                }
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



    /** Typed conversion failure (N10): carries a human message for the error UX. */
    internal class DocxConverterException(message: String) : Exception(message)

    companion object {
        const val CONVERTED_DIR = "converted"
        const val EPUB_EXTENSION = "epub"

        /** DOCX main part and list definitions inside the OPC package. */
        const val DOCX_DOCUMENT_ENTRY = "word/document.xml"
        const val DOCX_NUMBERING_ENTRY = "word/numbering.xml"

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

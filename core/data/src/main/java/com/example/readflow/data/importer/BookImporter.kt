package com.example.readflow.data.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookDao
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.model.AppError
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.IndexState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * SAF-only import (spec F1.3, N2): reads a user-picked Uri, streams an app-private
 * copy with SHA-256 (dedupe by hash), never touches the original (N3).
 */
@Singleton
class BookImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileStore: FileStore,
    private val bookDao: BookDao,
    private val settingsRepository: SettingsRepository,
) {
    sealed interface ImportOutcome {
        data class Imported(val bookId: String) : ImportOutcome
        data object Duplicate : ImportOutcome
    }

    suspend fun import(uri: Uri): Result<ImportOutcome> = withContext(Dispatchers.IO) {
        // RP-002: any failure after the app-private copy exists must delete it —
        // sniff miss, row-insert crash, anything. Cleared the moment the DB row
        // owns the file (or the file was deliberately removed as a duplicate).
        var residue: File? = null
        val outcome = runCatching {
            val name = queryDisplayName(uri) ?: "document"
            val size = querySize(uri)
            val maxBytes = settingsRepository.settings.first().importMaxBytes
            if (size != null && size > maxBytes) throw AppError.TooLarge()
            if (size != null && fileStore.freeSpaceBytes() < size + MIN_FREE_SPACE_MARGIN_BYTES) {
                throw AppError.NoSpace()
            }

            val id = UUID.randomUUID().toString()
            // Extension is only a hint for the stored filename; the format is decided
            // by content sniffing after the atomic copy (F1.1 — mislabelled files).
            val hintExt = FileSniffer.extensionOf(name) ?: UNKNOWN_EXTENSION
            val target = fileStore.bookFile(id, hintExt)
            residue = target

            val (hash, storedBytes) = try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw AppError.Io("Couldn't read this file.")
                input.use {
                    fileStore.copyWithHash(
                        it,
                        target,
                        maxBytes = maxBytes,
                        minFreeBytes = MIN_FREE_SPACE_MARGIN_BYTES,
                    )
                }
            } catch (e: FileStore.SizeLimitExceededException) {
                target.delete()
                throw AppError.TooLarge()
            } catch (e: FileStore.InsufficientSpaceException) {
                target.delete()
                throw AppError.NoSpace()
            } catch (e: AppError) {
                target.delete()
                throw e
            } catch (e: IOException) {
                target.delete()
                throw AppError.Io(cause = e)
            }

            // RP-003: unconditional — the cap holds even for providers that
            // never report SIZE (the incremental check already aborted above).
            if (storedBytes > maxBytes) {
                target.delete()
                throw AppError.TooLarge()
            }

            // Content decides (F1.1): header magic for PDF/DOC, ZIP members for EPUB/DOCX.
            val verdict = target.inputStream().use { FileSniffer.sniffHeader(it) }
            val format: BookFormat = when (verdict) {
                is FileSniffer.HeaderVerdict.Match -> verdict.format
                FileSniffer.HeaderVerdict.ZipContainer ->
                    (FileSniffer.sniffZipFile(target) as? FileSniffer.HeaderVerdict.Match)?.format
                        ?: throw AppError.Unsupported(
                            "ReadFlow can't import “$name”. Try PDF, EPUB, DOC or DOCX.",
                        )
                else -> throw AppError.Unsupported(
                    "ReadFlow can't import “$name”. Try PDF, EPUB, DOC or DOCX.",
                )
            }

            val storedPath = alignExtension(target, id, format.extension)
            residue = File(storedPath)

            bookDao.getByHash(hash)?.let { existing ->
                File(storedPath).delete()
                if (existing.deletedAt != null) {
                    // F1.6 (Wave C): re-importing a removed book restores it —
                    // with its notes, progress and history — instead of dying as
                    // a "duplicate" the user cannot see in the library.
                    bookDao.restore(existing.id)
                    return@runCatching ImportOutcome.Imported(existing.id)
                }
                return@runCatching ImportOutcome.Duplicate
            }

            val entity = BookEntity(
                id = id,
                title = humanTitle(name),
                author = null,
                format = format.name,
                sha256 = hash,
                sizeBytes = storedBytes,
                storedPath = storedPath,
                readablePath = null,
                coverPath = null,
                totalPages = null,
                totalWords = null,
                status = BookStatus.NOT_STARTED.name,
                favorite = false,
                importedAt = System.currentTimeMillis(),
                lastOpenedAt = null,
                languageTag = null,
                indexState = IndexState.PENDING.name,
                indexProgress = null,
                indexProgressTotal = null,
            )
            bookDao.insert(entity)
            residue = null
            ImportOutcome.Imported(id)
        }
        if (outcome.isFailure) residue?.let { file -> runCatching { file.delete() } }
        outcome
    }

    /**
     * Renames the stored copy to match the sniffed format when the hint was wrong.
     * Returns the final absolute path (original on rename failure — cosmetic only).
     */
    private fun alignExtension(current: File, id: String, extension: String): String {
        if (current.extension == extension) return current.absolutePath
        val renamed = fileStore.bookFile(id, extension)
        if (current.renameTo(renamed)) return renamed.absolutePath
        return current.absolutePath
    }

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) c.getString(idx) else null
            } else null
        }

    private fun querySize(uri: Uri): Long? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && !c.isNull(idx)) c.getLong(idx) else null
            } else null
        }

    private fun formatOf(name: String, mime: String?): BookFormat? {
        // Retained for picker-side pre-filtering only; import decisions use FileSniffer.
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || mime == MIME_PDF -> BookFormat.PDF
            ext == "epub" || mime == MIME_EPUB -> BookFormat.EPUB
            ext == "docx" || mime == MIME_DOCX -> BookFormat.DOCX
            ext == "doc" || mime == MIME_DOC -> BookFormat.DOC
            else -> null
        }
    }

    private fun humanTitle(displayName: String): String {
        val base = displayName.substringAfterLast('/').substringBeforeLast('.')
            .ifBlank { displayName }
        return base.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
    }

    companion object {
        /** Stored-copy extension when the picked name has none (replaced post-sniff). */
        const val UNKNOWN_EXTENSION = "bin"

        const val MIME_DOC = "application/msword"
        const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val MIME_PDF = "application/pdf"
        const val MIME_EPUB = "application/epub+zip"

        /** Keep 64 MB headroom beyond the file itself (rule: never risk a full disk). */
        const val MIN_FREE_SPACE_MARGIN_BYTES = 64L * 1024 * 1024

        val IMPORT_MIME_TYPES = arrayOf(MIME_PDF, MIME_EPUB, MIME_DOCX, MIME_DOC)
    }
}

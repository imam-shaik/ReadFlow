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
        runCatching {
            val name = queryDisplayName(uri) ?: "document"
            val size = querySize(uri)
            val format = formatOf(name, context.contentResolver.getType(uri))
                ?: throw AppError.Unsupported("ReadFlow can't import “$name”. Try PDF, EPUB, DOC or DOCX.")
            val maxBytes = settingsRepository.settings.first().importMaxBytes
            if (size != null && size > maxBytes) throw AppError.TooLarge()
            if (size != null && fileStore.freeSpaceBytes() < size + MIN_FREE_SPACE_MARGIN_BYTES) {
                throw AppError.NoSpace()
            }

            val id = UUID.randomUUID().toString()
            val ext = format.extension
            val target = fileStore.bookFile(id, ext)

            val (hash, storedBytes) = try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw AppError.Io("Couldn't read this file.")
                input.use { fileStore.copyWithHash(it, target) }
            } catch (e: AppError) {
                target.delete()
                throw e
            } catch (e: IOException) {
                target.delete()
                throw AppError.Io(cause = e)
            }

            if (size != null && storedBytes > maxBytes) {
                target.delete()
                throw AppError.TooLarge()
            }

            bookDao.getByHash(hash)?.let {
                target.delete()
                return@runCatching ImportOutcome.Duplicate
            }

            val entity = BookEntity(
                id = id,
                title = humanTitle(name),
                author = null,
                format = format.name,
                sha256 = hash,
                sizeBytes = storedBytes,
                storedPath = target.absolutePath,
                readablePath = uri.toString(),
                coverPath = null,
                totalPages = null,
                totalWords = null,
                status = BookStatus.NOT_STARTED.name,
                favorite = false,
                importedAt = System.currentTimeMillis(),
                lastOpenedAt = null,
                languageTag = null,
                indexState = IndexState.PENDING.name,
            )
            bookDao.insert(entity)
            ImportOutcome.Imported(id)
        }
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
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || mime == "application/pdf" -> BookFormat.PDF
            ext == "epub" || mime == "application/epub+zip" -> BookFormat.EPUB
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
        const val MIME_DOC = "application/msword"
        const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val MIME_PDF = "application/pdf"
        const val MIME_EPUB = "application/epub+zip"

        /** Keep 64 MB headroom beyond the file itself (rule: never risk a full disk). */
        const val MIN_FREE_SPACE_MARGIN_BYTES = 64L * 1024 * 1024

        val IMPORT_MIME_TYPES = arrayOf(MIME_PDF, MIME_EPUB, MIME_DOCX, MIME_DOC)
    }
}

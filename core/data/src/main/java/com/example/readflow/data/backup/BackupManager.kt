package com.example.readflow.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.BackupDao
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.CollectionBookCrossRef
import com.example.readflow.data.local.CollectionEntity
import com.example.readflow.data.local.DailyStatEntity
import com.example.readflow.data.local.GoalEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionEntity
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.data.repository.SettingsBackup
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.repository.backupSettings
import com.example.readflow.data.repository.restoreSettings
import com.example.readflow.model.AppError
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * F13 backup/restore orchestration (spec: "Export backup" → single
 * `.readflowbackup`; "Import backup" merges/replaces with a preview; integrity
 * hash; versioned).
 *
 * Export streams the full Room snapshot + settings + annotation media into the
 * user-picked document, then verifies the written archive reads back. Import
 * streams the picked archive through [BackupCodec] twice (verify → extract into
 * app-private staging) and returns a [BackupPreview]; only an explicit
 * [restore] applies data, REPLACE inside one Room transaction. No book files are
 * copied — the spec makes them optional and shows their size instead; the user
 * re-imports the documents themselves (they are the user's own files, N3).
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ReadFlowDatabase,
    private val backupDao: BackupDao,
    private val fileStore: FileStore,
    private val settingsRepository: SettingsRepository,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    // ---- export --------------------------------------------------------------

    /** Full snapshot of every backup-relevant table, plus settings + media names. */
    suspend fun snapshot(): BackupSnapshot = withContext(ioDispatcher) {
        BackupSnapshot(
            books = backupDao.allBooks(),
            positions = backupDao.allPositions(),
            annotations = backupDao.allAnnotations(),
            sessions = backupDao.allSessions(),
            goals = backupDao.allGoals(),
            reminders = backupDao.allReminders(),
            dailyStats = backupDao.allDailyStats(),
            collections = backupDao.allCollections(),
            collectionBooks = backupDao.allCollectionBooks(),
            settings = settingsRepository.backupSettings(),
            mediaNames = listMediaNames(),
        )
    }

    /**
     * Writes the verified `.readflowbackup` archive to [uri] (user-picked via
     * ACTION_CREATE_DOCUMENT). Throws [AppError.SaveFailed] on any I/O failure.
     */
    suspend fun exportTo(uri: Uri) = withContext(ioDispatcher) {
        val snap = snapshot()
        val databaseJson = json.encodeToString(DatabaseExport.from(snap))
        val settingsJson = json.encodeToString(snap.settings)
        // Cosmetic failures only: a media file that vanished (purged, cleared cache)
        // is skipped instead of failing the whole export.
        val media = snap.mediaNames.mapNotNull { name ->
            val file = fileStore.annotationsDir.resolve(name)
            if (file.exists()) BackupCodec.FileMedia(name, file) else null
        }
        val manifest = BackupManifest(
            createdAt = System.currentTimeMillis(),
            appVersion = appVersion(),
            books = snap.books.size,
            annotations = snap.annotations.size,
            mediaFiles = media.size,
        )
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                BackupCodec.encode(out, manifest, databaseJson, settingsJson, media)
                // fsync when the provider hands us a real file stream (the usual
                // SAF case); otherwise flushing is the best available durability.
                if (out is FileOutputStream) out.fd.sync() else out.flush()
            } ?: throw IllegalStateException("couldn't open destination")
            // The archive must read back as a valid backup before we claim success.
            context.contentResolver.openInputStream(uri)?.use { input ->
                BackupCodec.verify(input)
            } ?: throw IllegalStateException("couldn't re-read written backup")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw AppError.SaveFailed(cause = e)
        }
    }

    // ---- import --------------------------------------------------------------

    /**
     * First import stage: verifies the archive without touching the database,
     * extracts data entries into app-private staging, and returns a preview for
     * the merge/replace dialog. Throws [AppError.Corrupt] for damaged archives
     * and [AppError.Unsupported] for newer format versions.
     */
    suspend fun inspect(uri: Uri): BackupPreview = withContext(ioDispatcher) {
        clearStaging()
        val manifest = try {
            context.contentResolver.openInputStream(uri)?.use { BackupCodec.verify(it) }
                ?: throw IllegalStateException("couldn't open backup")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw when (e) {
                is BackupDamagedException -> AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
                is kotlinx.serialization.SerializationException -> AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
                else -> AppError.Io("Couldn't read the backup file.", cause = e)
            }
        }
        try {
            val dbFile = File(context.cacheDir, RESTORE_DATABASE_FILE)
            val settingsFile = File(context.cacheDir, RESTORE_SETTINGS_FILE)
            context.contentResolver.openInputStream(uri)!!.use { input ->
                BackupCodec.extract(input, manifest, dbFile, settingsFile, fileStore.annotationsDir)
            }
            val export = json.decodeFromString<DatabaseExport>(dbFile.readText())
            val settings = runCatching { json.decodeFromString<SettingsBackup>(settingsFile.readText()) }.getOrNull()
            BackupPreview(
                createdAt = manifest.createdAt,
                appVersion = manifest.appVersion,
                books = export.books.size,
                annotations = export.annotations.size,
                mediaFiles = manifest.mediaFiles,
                databaseJson = dbFile.readText(),
                settings = settings,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw if (e is BackupDamagedException) {
                AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
            } else {
                AppError.Io("Couldn't read the backup file.", cause = e)
            }
        }
    }

    /**
     * Second import stage: applies a previously inspected archive. REPLACE wipes
     * and restores the database in one transaction (backup → wipe → restore AC);
     * MERGE upserts rows over the existing data without deleting anything.
     * Settings are restored typed; media files were already extracted by
     * [inspect] and annotation paths are remapped to this device's storage.
     */
    suspend fun restore(preview: BackupPreview, mode: RestoreMode): RestoreResult =
        withContext(ioDispatcher) {
            val export = json.decodeFromString<DatabaseExport>(preview.databaseJson)
            val annotations = export.annotations.map { it.withRemappedMedia() }
            database.withTransaction {
                if (mode == RestoreMode.REPLACE) {
                    backupDao.purgeCollectionBooks()
                    backupDao.purgeCollections()
                    backupDao.purgeAnnotations()
                    backupDao.purgePositions()
                    backupDao.purgeReminders()
                    backupDao.purgeGoals()
                    backupDao.purgeSessions()
                    backupDao.purgeDailyStats()
                    backupDao.purgeBooks()
                }
                backupDao.restoreBooks(export.books)
                backupDao.restorePositions(export.positions)
                backupDao.restoreAnnotations(annotations)
                backupDao.restoreSessions(export.sessions)
                backupDao.restoreGoals(export.goals)
                backupDao.restoreReminders(export.reminders)
                backupDao.restoreDailyStats(export.dailyStats)
                backupDao.restoreCollections(export.collections)
                backupDao.restoreCollectionBooks(export.collectionBooks)
            }
            preview.settings?.let { settingsRepository.restoreSettings(it) }
            clearStaging()
            RestoreResult(booksRestored = export.books.size)
        }

    /** Annotation media extracted to this device — remap stored absolute paths. */
    private fun AnnotationEntity.withRemappedMedia(): AnnotationEntity {
        val raw = mediaPath ?: return this
        val name = raw.substringAfterLast('/')
        return copy(mediaPath = fileStore.annotationsDir.resolve(name).absolutePath)
    }

    // ---- helpers -------------------------------------------------------------

    private fun clearStaging() {
        File(context.cacheDir, RESTORE_DATABASE_FILE).delete()
        File(context.cacheDir, RESTORE_SETTINGS_FILE).delete()
    }

    private fun listMediaNames(): List<String> =
        fileStore.annotationsDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(STAGING_SUFFIX) }
            ?.map { it.name }
            .orEmpty()

    private fun appVersion(): String? =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()

    companion object {
        const val RESTORE_DATABASE_FILE = "restore-database.json"
        const val RESTORE_SETTINGS_FILE = "restore-settings.json"

        private const val STAGING_SUFFIX = ".tmp"

        /** `.readflowbackup` suffix offered by ACTION_CREATE_DOCUMENT. */
        const val FILE_EXTENSION = "readflowbackup"

        const val MIME_ANY = "*/*"

        /** Suggested archive name: `readflow-backup-20260926-141500.readflowbackup`. */
        fun suggestedFileName(now: Long = System.currentTimeMillis()): String =
            FILE_NAME_PREFIX + DateTimeFormatter.ofPattern(FILE_NAME_PATTERN)
                .withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(now)) +
                "." + FILE_EXTENSION

        private const val FILE_NAME_PREFIX = "readflow-backup-"
        private const val FILE_NAME_PATTERN = "yyyyMMdd-HHmmss"

        private const val BACKUP_DAMAGED_MESSAGE =
            "This backup file is damaged or was not created by ReadFlow."
    }
}

/** Everything a restore needs, captured from the live database. */
data class BackupSnapshot(
    val books: List<BookEntity>,
    val positions: List<ReadingPositionEntity>,
    val annotations: List<AnnotationEntity>,
    val sessions: List<SessionEntity>,
    val goals: List<GoalEntity>,
    val reminders: List<ReminderEntity>,
    val dailyStats: List<DailyStatEntity>,
    val collections: List<CollectionEntity>,
    val collectionBooks: List<CollectionBookCrossRef>,
    val settings: com.example.readflow.data.repository.SettingsBackup,
    val mediaNames: List<String>,
)

/** What the merge/replace dialog shows (spec: "merges/replaces with a preview"). */
data class BackupPreview(
    val createdAt: Long,
    val appVersion: String?,
    val books: Int,
    val annotations: Int,
    val mediaFiles: Int,
    val databaseJson: String,
    val settings: com.example.readflow.data.repository.SettingsBackup?,
)

enum class RestoreMode { MERGE, REPLACE }

data class RestoreResult(val booksRestored: Int)

/** database.json document — one array per table, stable field order. */
@Serializable
data class DatabaseExport(
    val books: List<BookEntity> = emptyList(),
    val positions: List<ReadingPositionEntity> = emptyList(),
    val annotations: List<AnnotationEntity> = emptyList(),
    val sessions: List<SessionEntity> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
    val dailyStats: List<DailyStatEntity> = emptyList(),
    val collections: List<CollectionEntity> = emptyList(),
    val collectionBooks: List<CollectionBookCrossRef> = emptyList(),
) {
    companion object {
        fun from(snap: BackupSnapshot) = DatabaseExport(
            books = snap.books,
            positions = snap.positions,
            annotations = snap.annotations,
            sessions = snap.sessions,
            goals = snap.goals,
            reminders = snap.reminders,
            dailyStats = snap.dailyStats,
            collections = snap.collections,
            collectionBooks = snap.collectionBooks,
        )
    }
}

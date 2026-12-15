package com.example.readflow.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.readflow.data.files.AnnotationMediaOwnership
import com.example.readflow.data.files.AnnotationMediaPath
import com.example.readflow.data.files.AnnotationMediaReferences
import com.example.readflow.data.files.AnnotationMediaFiles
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
import com.example.readflow.data.repository.ReminderChainRepairer
import com.example.readflow.data.repository.SettingsBackup
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.repository.backupSettings
import com.example.readflow.data.repository.restoreSettings
import com.example.readflow.model.AppError
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectPayloadResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipException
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
    private val reminderChainRepairer: ReminderChainRepairer,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val mediaStore = AnnotationMediaFiles(fileStore)

    /**
     * Created on first use (never in the constructor) so no directory is
     * touched while Hilt builds this singleton on the main thread.
     */
    private val mediaPublisher: RestoreMediaPublisher by lazy {
        RestoreMediaPublisher(fileStore.annotationsDir)
    }

    // ---- export --------------------------------------------------------------

    /** Full snapshot of every backup-relevant table, plus settings + referenced media. */
    suspend fun snapshot(): BackupSnapshot = withContext(ioDispatcher) {
        val annotations = backupDao.allAnnotations()
        BackupSnapshot(
            books = backupDao.allBooks(),
            positions = backupDao.allPositions(),
            annotations = annotations,
            sessions = backupDao.allSessions(),
            goals = backupDao.allGoals(),
            reminders = backupDao.allReminders(),
            dailyStats = backupDao.allDailyStats(),
            collections = backupDao.allCollections(),
            collectionBooks = backupDao.allCollectionBooks(),
            settings = settingsRepository.backupSettings(),
            mediaNames = referencedMediaNames(annotations, fileStore.annotationsDir),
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
            val file = mediaStore.resolve(name)
            if (file != null && file.exists()) BackupCodec.FileMedia(name, file) else null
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
     * extracts data entries AND media into app-private staging (RP-010 — the
     * live annotations dir is written only by a confirmed [restore]), and
     * returns a preview for the merge/replace dialog. Throws [AppError.Corrupt]
     * for damaged archives and [AppError.Unsupported] for newer format versions.
     */
    suspend fun inspect(uri: Uri): BackupPreview = withContext(ioDispatcher) {
        clearStaging()
        val manifest = try {
            context.contentResolver.openInputStream(uri)?.use { BackupCodec.verify(it) }
                ?: throw IllegalStateException("couldn't open backup")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw backupImportError(e)
        }
        try {
            val dbFile = File(context.cacheDir, RESTORE_DATABASE_FILE)
            val settingsFile = File(context.cacheDir, RESTORE_SETTINGS_FILE)
            val mediaDir = File(context.cacheDir, RESTORE_MEDIA_DIR)
            context.contentResolver.openInputStream(uri)!!.use { input ->
                BackupCodec.extract(input, manifest, dbFile, settingsFile, mediaDir)
            }
            val export = json.decodeFromString<DatabaseExport>(dbFile.readText())
            val settings = runCatching { json.decodeFromString<SettingsBackup>(settingsFile.readText()) }.getOrNull()
            BackupPreview(
                createdAt = manifest.createdAt,
                appVersion = manifest.appVersion,
                books = export.books.size,
                annotations = export.annotations.size,
                mediaFiles = manifest.mediaFiles,
                stagedDatabasePath = dbFile.absolutePath,
                settings = settings,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw backupImportError(e)
        }
    }

    /**
     * Second import stage: applies a previously inspected archive. REPLACE wipes
     * and restores the database in one transaction (backup → wipe → restore AC)
     * and then deletes the files its purge orphaned — except those a restored
     * row still references, and never outside app-private storage (RP-011, N3);
     * MERGE upserts rows over the existing data without deleting anything, and a
     * sha256 collision keeps this device's file bindings (storedPath/
     * readablePath/coverPath are device-local, RP-011). Settings are restored
     * typed; staged media is published into the live dir here (RP-010),
     * annotation paths are remapped to this device's storage, and enabled
     * reminder chains are re-booked from the restored rows (RP-012).
     */
    suspend fun restore(preview: BackupPreview, mode: RestoreMode): RestoreResult =
        withContext(ioDispatcher) {
            val export = json.decodeFromString<DatabaseExport>(
                File(preview.stagedDatabasePath).readText(),
            )
            val annotations = export.annotations.map { it.withRemappedMedia() }
            // Reject before the transaction: a row larger than Android's
            // CursorWindow could be written but never read back through Room.
            rejectUnstorablePayloads(annotations)

            // The publication record survives the transaction so a failed
            // commit can put the previous media bytes back.
            var mediaPublication: RestoreMediaPublication? = null
            try {
                val (result, stalePaths, hasUnknownMediaOwner) = database.withTransaction {
                    // RP-009 (F13 MERGE): reconcile sha256 collisions first — the same
                    // document adopts the LOCAL id, so the unique index never fires and
                    // every dependent table remaps with it. REPLACE purges first,
                    // so no collisions can exist there. Read the live rows once,
                    // before any purge: id reconciliation AND the RP-011 stale-file
                    // set both need them as they were.
                    val localBooks = backupDao.allBooks()
                    // Capture every local annotation before a REPLACE purge. Same-id
                    // restores use this snapshot to avoid downgrading a supported
                    // object payload (or losing an unsupported raw payload).
                    val localAnnotations = backupDao.allAnnotations()
                    val idMap = if (mode == RestoreMode.MERGE) {
                        reconcileBookIds(export.books, localBooks)
                    } else {
                        emptyMap()
                    }
                    val existingById = localBooks.associateBy { it.id }
                    fun remapBookId(id: String) = idMap[id] ?: id
                    val books = export.books.map { incoming ->
                        val local = idMap[incoming.id]?.let { existingById[it] }
                        val row = incoming.copy(id = remapBookId(incoming.id))
                        if (local == null) {
                            row
                        } else {
                            // RP-011: path fields are device-local bindings — a
                            // same-document merge keeps THIS device's files, never
                            // the exporting device's paths (which don't exist here).
                            row.copy(
                                storedPath = local.storedPath,
                                readablePath = local.readablePath,
                                coverPath = local.coverPath,
                            )
                        }
                    }
                    val positions = export.positions.map { it.copy(bookId = remapBookId(it.bookId)) }
                    val localAnnotationsById = localAnnotations.associateBy { it.id }
                    var preservedLocalObjectPayload = false
                    val remappedAnnotations = annotations.map { incoming ->
                        val local = localAnnotationsById[incoming.id]
                        val resolvedPayload = resolveObjectPayloadConflict(
                            localPayload = local?.objectPayloadJson,
                            incomingPayload = incoming.objectPayloadJson,
                        )
                        if (local?.objectPayloadJson != null &&
                            resolvedPayload == local.objectPayloadJson &&
                            resolvedPayload != incoming.objectPayloadJson
                        ) {
                            // The local payload survives while the incoming bytes
                            // are discarded. That discarded layout may own any
                            // staged media file, so publication must not replace
                            // a live file the surviving local payload can own.
                            preservedLocalObjectPayload = true
                        }
                        incoming.copy(
                            bookId = remapBookId(incoming.bookId),
                            objectPayloadJson = resolvedPayload,
                        )
                    }
                    // The conflict-resolved rows are the rows that will be
                    // written: a preserved local payload can be larger than the
                    // incoming one, so the storage ceiling is checked again on
                    // the FINAL rows before anything is purged or written.
                    rejectUnstorablePayloads(remappedAnnotations)
                    val sessions = export.sessions.map { it.copy(bookId = remapBookId(it.bookId)) }
                    val goals = export.goals.map { it.copy(bookId = remapBookId(it.bookId)) }
                    val reminders = export.reminders.map {
                        it.copy(bookId = it.bookId?.let { bookId -> remapBookId(bookId) })
                    }
                    val collectionBooks = export.collectionBooks.map { it.copy(bookId = remapBookId(it.bookId)) }

                    // RP-011 (REPLACE): files the purge will orphan — read before it —
                    // minus every file a restored row still references.
                    val stalePaths = if (mode == RestoreMode.REPLACE) {
                        val purged = localBooks.flatMap {
                            listOfNotNull(it.storedPath, it.readablePath, it.coverPath)
                        } + localAnnotations.flatMap { annotation ->
                            annotation.ownedMediaPaths(fileStore.annotationsDir)
                        }
                        val kept = books.flatMap {
                            listOfNotNull(it.storedPath, it.readablePath, it.coverPath)
                        } + remappedAnnotations.flatMap { annotation ->
                            annotation.ownedMediaPaths(fileStore.annotationsDir)
                        }
                        purged.toSet() - kept.toSet()
                    } else {
                        emptySet()
                    }

                    // The row set that will exist after this transaction decides
                    // the media policy: an unreadable payload may own any
                    // app-private media file, so existing live files are kept
                    // while such an owner survives.
                    val finalAnnotations = if (mode == RestoreMode.REPLACE) {
                        remappedAnnotations
                    } else {
                        val incomingIds = annotations.map { it.id }.toSet()
                        localAnnotations.filterNot { it.id in incomingIds } + remappedAnnotations
                    }
                    val unknownMediaOwner =
                        AnnotationMediaOwnership.hasUnknownOwnership(finalAnnotations)

                    // Publication runs INSIDE the transaction and BEFORE the
                    // row writes: a failed copy aborts the transaction, and a
                    // failed row write rolls the media back. The rows can
                    // therefore never point at unpublished or partially
                    // replaced media.
                    val publication = mediaPublisher.publish(
                        stagedRoot = File(context.cacheDir, RESTORE_MEDIA_DIR),
                        overwriteExisting = !unknownMediaOwner && !preservedLocalObjectPayload,
                    )
                    mediaPublication = publication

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
                    backupDao.restoreBooks(books)
                    backupDao.restorePositions(positions)
                    backupDao.restoreAnnotations(remappedAnnotations)
                    backupDao.restoreSessions(sessions)
                    backupDao.restoreGoals(goals)
                    backupDao.restoreReminders(reminders)
                    backupDao.restoreDailyStats(export.dailyStats)
                    backupDao.restoreCollections(export.collections)
                    backupDao.restoreCollectionBooks(collectionBooks)

                    // RP-009: report what actually changed — MERGE counts rows that
                    // differ from the live data, REPLACE counts everything it wrote.
                    val restoreResult = RestoreResult(
                        booksRestored = when (mode) {
                            RestoreMode.REPLACE -> books.size
                            RestoreMode.MERGE -> books.count { existingById[it.id] != it }
                        },
                    )

                    Triple(restoreResult, stalePaths, unknownMediaOwner)
                }
                // The transaction committed: the previous media bytes are no
                // longer needed.
                mediaPublication?.commit()
                mediaPublication = null
                preview.settings?.let { settingsRepository.restoreSettings(it) }
                deleteOwnedFiles(stalePaths, preserveAnnotationMedia = hasUnknownMediaOwner)
                clearStaging()
                // RP-012: restored reminder rows outlive their WorkManager chains —
                // re-book every enabled one from the post-restore state. Best
                // effort: the restore itself already succeeded, and the E.3 health
                // provider + Repair action are the safety net if enqueueing fails.
                runCatching { reminderChainRepairer.rescheduleAll() }
                result
            } catch (failure: Throwable) {
                // The database transaction rolled back (or never committed).
                // Put the previous media bytes back so the surviving rows keep
                // pointing at the same content.
                mediaPublication?.let { publication ->
                    runCatching { publication.rollback() }
                        .onFailure { rollbackFailure -> failure.addSuppressed(rollbackFailure) }
                }
                throw failure
            }
        }

    /**
     * RP-010: drops everything [inspect] staged (data files + extracted media)
     * when the preview is dismissed. The live database and annotation media are
     * never touched — the preview never writes outside staging.
     */
    suspend fun discardStaging() = withContext(ioDispatcher) {
        clearStaging()
    }

    /** Legacy annotation media extracted to this device — remap absolute paths. */
    private fun AnnotationEntity.withRemappedMedia(): AnnotationEntity {
        val raw = mediaPath ?: return this
        // A path already owned by this device keeps its relative hierarchy. A
        // path from another device cannot be canonicalised here; the suffix
        // below the exporter's annotations/ directory is the portable v2
        // mapping, with v1's flat basename as the safe fallback.
        val name = mediaStore.relativeRefFor(raw) ?: legacyMediaRef(raw)
        val target = AnnotationMediaPath.resolve(fileStore.annotationsDir, name)
            ?: return copy(mediaPath = null)
        return copy(mediaPath = target.absolutePath)
    }

    /** Converts a foreign absolute annotation-media path to a portable ref. */
    private fun legacyMediaRef(rawPath: String): String {
        val portablePath = rawPath.replace('\\', '/')
        val markerIndex = portablePath.lastIndexOf(ANNOTATIONS_PATH_MARKER)
        val candidate = if (markerIndex >= 0) {
            portablePath.substring(markerIndex + ANNOTATIONS_PATH_MARKER.length)
        } else {
            File(rawPath).name
        }
        return AnnotationMediaPath.normalize(candidate) ?: File(rawPath).name
    }

    // ---- helpers -------------------------------------------------------------

    /** Maps codec/archive failures to the typed errors promised by [inspect]. */
    private fun backupImportError(error: Throwable): AppError = when (error) {
        is BackupUnsupportedException -> AppError.Unsupported(BACKUP_UNSUPPORTED_MESSAGE)
        is BackupDamagedException -> AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
        is kotlinx.serialization.SerializationException ->
            AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
        is EOFException -> AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
        is ZipException -> AppError.Corrupt(BACKUP_DAMAGED_MESSAGE)
        else -> AppError.Io("Couldn't read the backup file.", cause = error)
    }

    /**
     * Rejects rows whose raw object payload is larger than the storage
     * ceiling. The check runs on the incoming rows and again on the final
     * conflict-resolved rows, because a preserved local payload can be larger
     * than the incoming one.
     */
    private fun rejectUnstorablePayloads(annotations: List<AnnotationEntity>) {
        if (annotations.any { annotation ->
                annotation.objectPayloadJson?.let { payload ->
                    !AnnotationObjectCodec.isStorable(payload)
                } == true
            }
        ) {
            throw AppError.Unsupported(BACKUP_OBJECT_PAYLOAD_TOO_LARGE_MESSAGE)
        }
    }

    private fun clearStaging() {
        File(context.cacheDir, RESTORE_DATABASE_FILE).delete()
        File(context.cacheDir, RESTORE_SETTINGS_FILE).delete()
        File(context.cacheDir, RESTORE_MEDIA_DIR).deleteRecursively()
    }

    /**
     * RP-011: deletes files whose rows a REPLACE purge orphaned. Two guards:
     * the set already excludes everything a restored row references, and
     * [FileStore.deleteOwned] only follows canonical paths inside app-private
     * filesDir (N3 — a row can point anywhere, deletion must not).
     */
    private fun deleteOwnedFiles(
        paths: Collection<String>,
        preserveAnnotationMedia: Boolean,
    ) {
        paths.forEach { path ->
            val mediaRef = mediaStore.relativeRefFor(path)
            if (mediaRef != null) {
                // Unknown future payloads may own annotation media that this
                // build cannot enumerate. Retain it rather than deleting it.
                if (!preserveAnnotationMedia) {
                    // Annotation media also prunes empty nested directories.
                    mediaStore.deleteOwned(mediaRef)
                }
            } else {
                fileStore.deleteOwned(path)
            }
        }
    }

    private fun appVersion(): String? =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()

    companion object {
        const val RESTORE_DATABASE_FILE = "restore-database.json"
        const val RESTORE_SETTINGS_FILE = "restore-settings.json"

        /** RP-010: preview media waits here — never in the live annotations dir. */
        const val RESTORE_MEDIA_DIR = "restore-media"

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

        /** Path segment used by [FileStore] for app-private annotation media. */
        private const val ANNOTATIONS_PATH_MARKER = "/annotations/"

        private const val BACKUP_DAMAGED_MESSAGE =
            "This backup file is damaged or was not created by ReadFlow."

        private const val BACKUP_UNSUPPORTED_MESSAGE =
            "This backup was created by a newer version of ReadFlow. Update ReadFlow to restore it."

        private const val BACKUP_OBJECT_PAYLOAD_TOO_LARGE_MESSAGE =
            "This backup contains annotation data too large for this version of ReadFlow."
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
    /**
     * RP-014: app-private staging file holding database.json — the full JSON
     * is NOT copied into the UiState (memory + saved-state leak of private
     * content). Valid only while staging lives (removed by restore/discard).
     */
    val stagedDatabasePath: String,
    val settings: com.example.readflow.data.repository.SettingsBackup?,
)

enum class RestoreMode { MERGE, REPLACE }

data class RestoreResult(val booksRestored: Int)

/**
 * RP-009 (F13 MERGE): maps incoming book ids onto existing local ids when the
 * sha256 matches — one document, one row. Same-id matches need no mapping.
 * Malformed exports carrying two rows with one sha both map to the local id and
 * the later upsert wins (an export like that cannot come from a healthy
 * database, where sha256 is unique).
 */
internal fun reconcileBookIds(
    incoming: List<BookEntity>,
    local: List<BookEntity>,
): Map<String, String> {
    val localIdBySha = local.associateBy({ it.sha256 }, { it.id })
    return incoming
        .mapNotNull { book ->
            val localId = localIdBySha[book.sha256] ?: return@mapNotNull null
            if (localId == book.id) null else book.id to localId
        }
        .toMap()
}

/**
 * Resolves the object-payload side of a same-id annotation conflict.
 *
 * The matrix is deliberately conservative:
 * - no local payload accepts any incoming payload verbatim;
 * - a supported local payload is replaced only by another supported payload;
 * - an unsupported or malformed local payload is always preserved verbatim.
 *
 * Consequently an absent, unsupported, or malformed incoming payload cannot
 * downgrade a local supported payload, and unsupported local bytes survive
 * exactly as stored. Other annotation fields are restored independently.
 */
internal fun resolveObjectPayloadConflict(
    localPayload: String?,
    incomingPayload: String?,
): String? {
    if (localPayload == null) return incomingPayload

    val localResult = AnnotationObjectCodec.decode(localPayload)
    if (localResult !is AnnotationObjectPayloadResult.Supported) return localPayload

    if (incomingPayload == null) return localPayload
    val incomingResult = AnnotationObjectCodec.decode(incomingPayload)
    return if (incomingResult is AnnotationObjectPayloadResult.Supported) {
        incomingPayload
    } else {
        localPayload
    }
}

/**
 * RP-010 / F14.1: export only media the annotations actually reference.
 * Legacy media contributes an owned relative path; supported object payloads
 * contribute their nested portable refs. Missing files are skipped later by
 * [BackupManager.exportTo] (cosmetic, documented there).
 */
internal fun referencedMediaNames(
    annotations: List<AnnotationEntity>,
    annotationsRoot: File,
): List<String> = annotations
    .flatMap { annotation ->
        val legacy = annotation.mediaPath?.let { path ->
            AnnotationMediaPath.relativeRef(annotationsRoot, path)
        }?.let(::listOf).orEmpty()
        val objects = AnnotationMediaReferences.fromPayload(annotation.objectPayloadJson)
        legacy + objects
    }
    .distinct()
    .sorted()

/** Absolute app-private media files owned by one annotation row. */
private fun AnnotationEntity.ownedMediaPaths(annotationsRoot: File): Set<String> = buildSet {
    mediaPath?.let { path ->
        AnnotationMediaPath.relativeRef(annotationsRoot, path)?.let { ref ->
            AnnotationMediaPath.resolve(annotationsRoot, ref)?.absolutePath?.let(::add)
        }
    }
    AnnotationMediaReferences.fromPayload(objectPayloadJson).forEach { ref ->
        AnnotationMediaPath.resolve(annotationsRoot, ref)?.absolutePath?.let(::add)
    }
}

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

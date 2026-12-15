package com.example.readflow.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadingPositionEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.data.repository.ReminderChainRepairer
import com.example.readflow.data.repository.ReminderRepository
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.model.AppError
import com.example.readflow.model.NormRect
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-009 (F13): MERGE must reconcile sha256 collisions — the same document is
 * the same book, so the incoming row adopts the LOCAL id (never dropped,
 * never orphaning its dependents) and the result counts actual changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupManagerTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var manager: BackupManager
    private lateinit var scheduler: RecordingReminderScheduler
    private val json = Json { ignoreUnknownKeys = true }

    /** Records re-bookings; no Android/WorkManager needed. */
    private class RecordingReminderScheduler : GoalReminderScheduler {
        val scheduled = mutableListOf<Triple<Int, Int, String>>()
        val cancelled = mutableListOf<String>()

        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
            scheduled += Triple(timeMinutesOfDay, daysMask, reminderId)
        }

        override fun cancel(reminderId: String) {
            cancelled += reminderId
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FileStore(context).annotationsDir.deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scheduler = RecordingReminderScheduler()
        manager = BackupManager(
            context = context,
            database = db,
            backupDao = db.backupDao(),
            fileStore = FileStore(context),
            settingsRepository = SettingsRepository(context),
            reminderChainRepairer = ReminderChainRepairer(
                reminderRepository = ReminderRepository(db.reminderDao()),
                scheduler = scheduler,
            ),
        )
    }

    @After
    fun tearDown() {
        db.close()
        FileStore(context).annotationsDir.deleteRecursively()
    }

    private fun book(
        id: String,
        sha: String,
        title: String,
        storedPath: String = "/books/$id.pdf",
        readablePath: String? = null,
        coverPath: String? = null,
    ) = BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = sha,
        sizeBytes = 1L,
        storedPath = storedPath,
        readablePath = readablePath,
        coverPath = coverPath,
        totalPages = 10,
        totalWords = null,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = "READY",
        indexProgress = null,
        indexProgressTotal = null,
    )

    private fun position(bookId: String, page: Int) = ReadingPositionEntity(
        bookId = bookId,
        locationJson = "{}",
        currentPage = page,
        fraction = 0.5f,
        furthestPage = page,
        updatedAt = 1L,
    )

    private fun session(id: String, bookId: String) = SessionEntity(
        id = id,
        bookId = bookId,
        startedAt = 1L,
        activeMs = 1_000L,
        pagesAdvanced = 1,
        uniquePagesRead = 1,
        wordsRead = 10,
        mode = "TEST",
        localDate = "2026-10-01",
        zoneId = "UTC",
        avgWpm = null,
    )

    private fun annotation(
        id: String,
        bookId: String,
        mediaPath: String? = null,
        objectPayloadJson: String? = null,
    ) = AnnotationEntity(
        id = id,
        bookId = bookId,
        type = "NOTE",
        anchorJson = "{}",
        sortKey = 1.0,
        quote = null,
        noteText = "note",
        color = null,
        mediaPath = mediaPath,
        label = null,
        createdAt = 1L,
        updatedAt = 1L,
        deletedAt = null,
        objectPayloadJson = objectPayloadJson,
    )

    private fun objectPayload(mediaRef: String): String = AnnotationObjectCodec.encode(
        AnnotationObjectEnvelope(
            objects = listOf(
                ImageObject(
                    id = "image",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 0,
                    bounds = NormRect(0f, 0f, 0.2f, 0.2f),
                    mediaRef = mediaRef,
                    opacity = 1f,
                ),
            ),
        ),
    )

    /** Builds a real `.readflowbackup` archive in cache and returns its file Uri. */
    private fun archiveUri(
        vararg media: Pair<String, ByteArray>,
        database: DatabaseExport = DatabaseExport(),
        version: Int = BackupCodec.FORMAT_VERSION,
    ): Uri {
        val bytes = ByteArrayOutputStream()
        BackupCodec.encode(
            bytes,
            BackupManifest(
                createdAt = 1L,
                mediaFiles = media.size,
                version = version,
            ),
            json.encodeToString(database),
            "{}",
            media.map { (name, content) -> BackupCodec.BytesMedia(name, content) },
        )
        val archive = File(context.cacheDir, "test.readflowbackup")
        archive.writeBytes(bytes.toByteArray())
        return Uri.fromFile(archive)
    }

    private fun liveMediaDir(): File =
        FileStore(context).annotationsDir.also { it.mkdirs() }

    private fun reminder(
        id: String,
        timeMinutesOfDay: Int = 480,
        daysMask: Int = 1,
        enabled: Boolean = true,
    ) = ReminderEntity(
        id = id,
        goalId = null,
        bookId = null,
        timeMinutesOfDay = timeMinutesOfDay,
        daysMask = daysMask,
        everyNDays = null,
        enabled = enabled,
        preciseTime = false,
        snoozedUntil = null,
        skipDate = null,
        lastFiredAt = null,
    )

    private fun previewOf(
        books: List<BookEntity> = emptyList(),
        positions: List<ReadingPositionEntity> = emptyList(),
        sessions: List<SessionEntity> = emptyList(),
        annotations: List<AnnotationEntity> = emptyList(),
        reminders: List<ReminderEntity> = emptyList(),
    ): BackupPreview {
        val export = DatabaseExport(
            books = books,
            positions = positions,
            sessions = sessions,
            annotations = annotations,
            reminders = reminders,
        )
        // RP-014: the preview carries the staged file path — the JSON lives in
        // staging once, not duplicated into the UiState.
        val staged = File(context.cacheDir, BackupManager.RESTORE_DATABASE_FILE)
        staged.writeText(json.encodeToString(export))
        return BackupPreview(
            createdAt = 1L,
            appVersion = "test",
            books = books.size,
            annotations = annotations.size,
            mediaFiles = 0,
            stagedDatabasePath = staged.absolutePath,
            settings = null,
        )
    }

    @Test
    fun merge_sha256Collision_adoptsLocalId_andRemapsReferences() = runTest {
        // The same document already lives here under a different id (RP-009).
        db.bookDao().insert(book(id = "local-1", sha = "S1", title = "Local title"))
        db.readingPositionDao().upsert(position("local-1", page = 7))

        val incoming = previewOf(
            books = listOf(book(id = "remote-1", sha = "S1", title = "Remote title")),
            positions = listOf(position("remote-1", page = 3)),
            sessions = listOf(session("s1", "remote-1")),
            annotations = listOf(annotation("a1", "remote-1")),
        )
        val result = manager.restore(incoming, RestoreMode.MERGE)

        val books = db.backupDao().allBooks()
        assertEquals("exactly one row per document", 1, books.size)
        assertEquals("local id survives", "local-1", books[0].id)
        assertEquals("incoming content applied", "Remote title", books[0].title)

        // Dependent rows must follow the adopted id — no orphans.
        assertNull("stale remote position", db.readingPositionDao().get("remote-1"))
        assertEquals(
            "position remapped",
            "local-1",
            db.backupDao().allPositions().single().bookId,
        )
        assertEquals(
            "session remapped",
            "local-1",
            db.backupDao().allSessions().single().bookId,
        )
        assertEquals(
            "annotation remapped",
            "local-1",
            db.backupDao().allAnnotations().single().bookId,
        )

        assertEquals("one actual change", 1, result.booksRestored)
    }

    @Test
    fun merge_countsOnlyActualChanges() = runTest {
        db.bookDao().insert(book(id = "b1", sha = "S1", title = "Same"))
        val incoming = previewOf(books = listOf(book(id = "b1", sha = "S1", title = "Same")))

        val first = manager.restore(incoming, RestoreMode.MERGE)
        assertEquals("nothing changed", 0, first.booksRestored)

        // RP-014: restore() consumes staging (clearStaging), so the preview's
        // staged file must be rebuilt for a second pass — same content.
        val again = previewOf(books = listOf(book(id = "b1", sha = "S1", title = "Same")))
        val second = manager.restore(again, RestoreMode.MERGE)
        assertEquals("still nothing changed", 0, second.booksRestored)

        val updated = previewOf(books = listOf(book(id = "b1", sha = "S1", title = "New title")))
        val third = manager.restore(updated, RestoreMode.MERGE)
        assertEquals("one row actually changed", 1, third.booksRestored)
    }

    @Test
    fun replace_keepsIncomingIds_andCountsAll() = runTest {
        db.bookDao().insert(book(id = "local-1", sha = "S1", title = "Local"))

        val incoming = previewOf(books = listOf(book(id = "remote-1", sha = "S1", title = "Remote")))
        val result = manager.restore(incoming, RestoreMode.REPLACE)

        val books = db.backupDao().allBooks()
        assertEquals(1, books.size)
        assertEquals("remote-1", books[0].id)
        assertEquals("Remote", books[0].title)
        assertEquals(1, result.booksRestored)
    }

    @Test
    fun reconcileBookIds_mapsCollisions_only() {
        val local = listOf(book("local-1", "S1", "a"), book("local-2", "S2", "b"))
        val incoming = listOf(
            book("remote-1", "S1", "c"), // collision → remap
            book("remote-2", "S3", "d"), // new document → untouched
            book("local-2", "S2", "e"), // same id already → untouched
        )

        assertEquals(mapOf("remote-1" to "local-1"), reconcileBookIds(incoming, local))
        assertEquals(emptyMap<String, String>(), reconcileBookIds(emptyList(), local))
        assertEquals(emptyMap<String, String>(), reconcileBookIds(incoming, emptyList()))
    }

    @Test
    fun objectPayloadConflictPolicy_appliesConservativeMatrix() {
        val supported = objectPayload("book-1/group-1/image.webp")
        val incomingSupported = objectPayload("book-2/group-2/image.webp")
        val unsupported = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val malformed = """{"schemaVersion":1,"objects":"""
        val oversized = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)

        assertEquals(
            "supported incoming replaces supported local",
            incomingSupported,
            resolveObjectPayloadConflict(supported, incomingSupported),
        )
        assertEquals(
            "absent incoming cannot downgrade supported local",
            supported,
            resolveObjectPayloadConflict(supported, null),
        )
        assertEquals(
            "unsupported incoming cannot downgrade supported local",
            supported,
            resolveObjectPayloadConflict(supported, unsupported),
        )
        assertEquals(
            "malformed incoming cannot downgrade supported local",
            supported,
            resolveObjectPayloadConflict(supported, malformed),
        )
        assertEquals(
            "unsupported local is always preserved",
            unsupported,
            resolveObjectPayloadConflict(unsupported, incomingSupported),
        )
        assertEquals(
            "unsupported local survives malformed incoming",
            unsupported,
            resolveObjectPayloadConflict(unsupported, malformed),
        )
        assertEquals(
            "malformed local is always preserved",
            malformed,
            resolveObjectPayloadConflict(malformed, incomingSupported),
        )
        assertEquals(
            "malformed local survives unsupported incoming",
            malformed,
            resolveObjectPayloadConflict(malformed, unsupported),
        )
        assertEquals(
            "oversized local is always preserved",
            oversized,
            resolveObjectPayloadConflict(oversized, incomingSupported),
        )
        assertEquals(
            "oversized incoming cannot downgrade supported local",
            supported,
            resolveObjectPayloadConflict(supported, oversized),
        )
        assertEquals(
            "null local accepts supported incoming",
            incomingSupported,
            resolveObjectPayloadConflict(null, incomingSupported),
        )
        assertEquals(
            "null local accepts unsupported incoming",
            unsupported,
            resolveObjectPayloadConflict(null, unsupported),
        )
        assertEquals(
            "null local accepts malformed incoming",
            malformed,
            resolveObjectPayloadConflict(null, malformed),
        )
        assertNull(
            "null local accepts null incoming",
            resolveObjectPayloadConflict(null, null),
        )
    }

    @Test
    fun inspect_stagesMedia_withoutTouchingLiveFiles() = runTest {
        val liveFile = File(liveMediaDir(), "m.png").apply { writeText("LIVE") }

        val preview = manager.inspect(archiveUri("m.png" to "BACKUP".toByteArray()))

        assertEquals("live file untouched by preview", "LIVE", liveFile.readText())
        val staged = File(context.cacheDir, BackupManager.RESTORE_MEDIA_DIR).resolve("m.png")
        assertEquals("preview media extracted to staging", "BACKUP", staged.readText())
        assertEquals("preview counts extracted media", 1, preview.mediaFiles)
    }

    @Test
    fun inspect_newerBackupFormat_mapsToUnsupported() = runTest {
        val archive = archiveUri(version = BackupCodec.FORMAT_VERSION + 1)

        val error = runCatching { manager.inspect(archive) }.exceptionOrNull()

        assertTrue("newer format is unsupported, not corrupt", error is AppError.Unsupported)
    }

    @Test
    fun inspect_damagedArchive_mapsToCorrupt() = runTest {
        val damaged = File(context.cacheDir, "damaged.readflowbackup").apply {
            writeBytes("definitely not a backup".toByteArray())
        }

        val error = runCatching { manager.inspect(Uri.fromFile(damaged)) }.exceptionOrNull()

        assertTrue("damaged archive is corrupt", error is AppError.Corrupt)
    }

    @Test
    fun inspect_truncatedArchive_mapsToCorrupt() = runTest {
        val archive = archiveUri()
        val archiveFile = File(context.cacheDir, "test.readflowbackup")
        val bytes = archiveFile.readBytes()
        archiveFile.writeBytes(bytes.copyOf(bytes.size / 2))

        val error = runCatching { manager.inspect(archive) }.exceptionOrNull()

        assertTrue("truncated archive is corrupt", error is AppError.Corrupt)
    }

    @Test
    fun inspect_keepsStagedDatabasePath_restoreReadsItBack() = runTest {
        val archive = archiveUri(
            database = DatabaseExport(books = listOf(book(id = "b1", sha = "S1", title = "From archive"))),
        )

        val preview = manager.inspect(archive)

        val staged = File(preview.stagedDatabasePath)
        assertEquals(
            "staged database path is the app-private staging file",
            File(context.cacheDir, BackupManager.RESTORE_DATABASE_FILE).absolutePath,
            preview.stagedDatabasePath,
        )
        assertTrue("staged file exists for restore", staged.exists())

        val result = manager.restore(preview, RestoreMode.MERGE)
        assertEquals(1, result.booksRestored)
        assertEquals("From archive", db.backupDao().allBooks().single().title)
    }

    @Test
    fun restore_movesStagedMediaIntoLiveDir_overwritingSameName() = runTest {
        val liveFile = File(liveMediaDir(), "m.png").apply { writeText("LIVE") }

        val preview = manager.inspect(archiveUri("m.png" to "BACKUP".toByteArray()))
        manager.restore(preview, RestoreMode.MERGE)

        assertEquals("restore wins", "BACKUP", liveFile.readText())
        assertFalse(
            "staging media cleaned after restore",
            File(context.cacheDir, BackupManager.RESTORE_MEDIA_DIR).exists(),
        )
    }

    @Test
    fun discardStaging_afterInspect_leavesLiveFiles_untouched() = runTest {
        val liveFile = File(liveMediaDir(), "m.png").apply { writeText("LIVE") }

        val preview = manager.inspect(archiveUri("m.png" to "BACKUP".toByteArray()))
        manager.discardStaging()

        assertEquals("live file untouched on cancel", "LIVE", liveFile.readText())
        assertFalse(
            "data staging dropped",
            File(context.cacheDir, BackupManager.RESTORE_DATABASE_FILE).exists(),
        )
        assertFalse(
            "media staging dropped",
            File(context.cacheDir, BackupManager.RESTORE_MEDIA_DIR).exists(),
        )
        assertEquals("preview was produced before cancel", 1, preview.mediaFiles)
    }

    @Test
    fun snapshot_listsOnlyReferencedMedia() = runTest {
        val dir = liveMediaDir()
        val used = File(dir, "used.png").apply { writeText("x") }
        File(dir, "stale.png").writeText("x")
        db.backupDao().restoreAnnotations(
            listOf(annotation("a1", "b1", mediaPath = used.absolutePath)),
        )

        val snap = manager.snapshot()

        assertEquals(listOf("used.png"), snap.mediaNames)
    }

    @Test
    fun restore_readsVersionOneArchiveWithoutObjectPayloadColumn() = runTest {
        val archive = archiveUri(
            database = DatabaseExport(
                annotations = listOf(annotation("legacy", "b1")),
            ),
            version = BackupCodec.LEGACY_FORMAT_VERSION,
        )

        val preview = manager.inspect(archive)
        manager.restore(preview, RestoreMode.MERGE)

        val restored = db.backupDao().allAnnotations().single()
        assertEquals("legacy", restored.id)
        assertNull("legacy row has no invented object payload", restored.objectPayloadJson)
    }

    @Test
    fun snapshot_includesNestedObjectMediaReference() = runTest {
        db.backupDao().restoreAnnotations(
            listOf(
                annotation(
                    id = "object",
                    bookId = "b1",
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        val snap = manager.snapshot()

        assertEquals(listOf("book-1/group-1/image.webp"), snap.mediaNames)
    }

    @Test
    fun restore_preservesNestedObjectMediaAndPayload() = runTest {
        val payload = objectPayload("book-1/group-1/image.webp")
        val archive = archiveUri(
            "book-1/group-1/image.webp" to "IMAGE".toByteArray(),
            database = DatabaseExport(
                annotations = listOf(
                    annotation("object", "b1", objectPayloadJson = payload),
                ),
            ),
        )

        val preview = manager.inspect(archive)
        manager.restore(preview, RestoreMode.MERGE)

        val nested = liveMediaDir().resolve("book-1/group-1/image.webp")
        assertTrue("nested media restored", nested.exists())
        assertEquals("IMAGE", nested.readText())
        assertEquals(payload, db.backupDao().allAnnotations().single().objectPayloadJson)
    }

    @Test
    fun restore_remapsForeignNestedLegacyMediaToItsPortablePath() = runTest {
        val ref = "book-1/group-1/legacy.png"
        val archive = archiveUri(
            ref to "IMAGE".toByteArray(),
            database = DatabaseExport(
                annotations = listOf(
                    annotation(
                        id = "legacy",
                        bookId = "b1",
                        mediaPath = "/data/user/0/other.device/files/annotations/$ref",
                    ),
                ),
            ),
        )

        val preview = manager.inspect(archive)
        manager.restore(preview, RestoreMode.MERGE)

        val expected = liveMediaDir().resolve(ref)
        val restored = db.backupDao().allAnnotations().single()
        assertEquals(expected.canonicalFile, File(restored.mediaPath!!).canonicalFile)
        assertTrue("nested legacy media restored", expected.exists())
        assertEquals("IMAGE", expected.readText())
    }

    @Test
    fun replace_removesStaleNestedMedia_andKeepsIncomingNestedMedia() = runTest {
        val store = FileStore(context)
        val keptRef = "kept/group-1/image.webp"
        val staleRef = "stale/group-1/image.webp"
        val keptMedia = File(store.annotationsDir, keptRef).apply {
            parentFile?.mkdirs()
            writeText("LOCAL")
        }
        val staleMedia = File(store.annotationsDir, staleRef).apply {
            parentFile?.mkdirs()
            writeText("STALE")
        }
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("local-kept", "b1", objectPayloadJson = objectPayload(keptRef)),
                annotation("local-stale", "b1", objectPayloadJson = objectPayload(staleRef)),
            ),
        )
        val incomingPayload = objectPayload(keptRef)
        val archive = archiveUri(
            keptRef to "BACKUP".toByteArray(),
            database = DatabaseExport(
                annotations = listOf(
                    annotation("incoming-kept", "b2", objectPayloadJson = incomingPayload),
                ),
            ),
        )

        val preview = manager.inspect(archive)
        manager.restore(preview, RestoreMode.REPLACE)

        assertFalse("stale nested media removed", staleMedia.exists())
        assertFalse("empty stale media directories pruned", File(store.annotationsDir, "stale").exists())
        assertTrue("incoming nested media kept", keptMedia.exists())
        assertEquals("BACKUP", keptMedia.readText())
        assertEquals(
            incomingPayload,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun restore_preservesUnsupportedObjectPayloadRaw() = runTest {
        val raw = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val archive = archiveUri(
            database = DatabaseExport(
                annotations = listOf(
                    annotation("future", "b1", objectPayloadJson = raw),
                ),
            ),
        )

        val preview = manager.inspect(archive)
        manager.restore(preview, RestoreMode.MERGE)

        assertEquals(raw, db.backupDao().allAnnotations().single().objectPayloadJson)
    }

    @Test
    fun restore_preservesOversizedButStorablePayloadRaw() = runTest {
        val raw = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)
        val incoming = previewOf(
            annotations = listOf(
                annotation("oversized", "b1").copy(
                    type = "OBJECT",
                    objectPayloadJson = raw,
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.MERGE)

        assertEquals(
            raw,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun restore_rejectsPayloadBeyondCursorSafeStorageLimit_beforeChangingRows() = runTest {
        val raw = "x".repeat(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES + 1)
        db.backupDao().restoreAnnotations(
            listOf(annotation("local", "b1").copy(noteText = "unchanged")),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("oversized", "b1").copy(
                    type = "OBJECT",
                    objectPayloadJson = raw,
                ),
            ),
        )

        val error = runCatching {
            manager.restore(incoming, RestoreMode.MERGE)
        }.exceptionOrNull()

        assertTrue(error is AppError.Unsupported)
        assertEquals(
            "unchanged",
            db.backupDao().allAnnotations().single().noteText,
        )
    }

    @Test
    fun merge_sameId_newerLocalSupportedPayload_olderIncomingWithoutPayload_preservesLocalRaw() = runTest {
        val localPayload = """{"schemaVersion":1, "objects":[]}"""
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    noteText = "local note",
                    updatedAt = 200L,
                    objectPayloadJson = localPayload,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    noteText = "incoming note",
                    updatedAt = 100L,
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.MERGE)

        val restored = db.backupDao().allAnnotations().single()
        assertEquals("local supported payload survives absent incoming payload", localPayload, restored.objectPayloadJson)
        assertEquals("other incoming fields are restored", "incoming note", restored.noteText)
        assertEquals("incoming row timestamp is restored", 100L, restored.updatedAt)
    }

    @Test
    fun merge_sameId_unsupportedLocal_supportedIncoming_doesNotOverwriteLocalMedia() = runTest {
        val ref = "book-1/group-1/image.webp"
        val localRaw = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val localMedia = liveMediaDir().resolve(ref).apply {
            parentFile?.mkdirs()
            writeText("LOCAL")
        }
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    objectPayloadJson = localRaw,
                ),
            ),
        )
        val incomingPayload = objectPayload(ref)
        val archive = archiveUri(
            ref to "BACKUP".toByteArray(),
            database = DatabaseExport(
                annotations = listOf(
                    annotation("same", "b1").copy(
                        type = "OBJECT",
                        objectPayloadJson = incomingPayload,
                    ),
                ),
            ),
        )

        manager.restore(manager.inspect(archive), RestoreMode.MERGE)

        assertEquals(
            "unsupported local payload remains verbatim",
            localRaw,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
        assertEquals(
            "unknown local media ownership prevents staged overwrite",
            "LOCAL",
            localMedia.readText(),
        )
    }

    @Test
    fun merge_sameId_supportedLocal_malformedIncoming_preservesLocalRaw() = runTest {
        val localPayload = objectPayload("book-1/group-1/image.webp")
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    noteText = "local note",
                    objectPayloadJson = localPayload,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    noteText = "incoming note",
                    objectPayloadJson = """{"schemaVersion":1,"objects":""",
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.MERGE)

        val restored = db.backupDao().allAnnotations().single()
        assertEquals("malformed incoming payload cannot replace supported local", localPayload, restored.objectPayloadJson)
        assertEquals("other incoming fields are restored", "incoming note", restored.noteText)
    }

    @Test
    fun merge_sameId_supportedLocal_malformedIncoming_doesNotOverwriteLocalMedia() = runTest {
        val ref = "book-1/group-1/image.webp"
        val localPayload = objectPayload(ref)
        val localMedia = liveMediaDir().resolve(ref).apply {
            parentFile?.mkdirs()
            writeText("LOCAL")
        }
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    noteText = "local note",
                    objectPayloadJson = localPayload,
                ),
            ),
        )
        // The incoming row carries an unreadable layout and staged media for
        // the same portable reference. The local payload survives, so the
        // incoming bytes must not replace the local media.
        val archive = archiveUri(
            ref to "BACKUP".toByteArray(),
            database = DatabaseExport(
                annotations = listOf(
                    annotation("same", "b1").copy(
                        type = "OBJECT",
                        noteText = "incoming note",
                        objectPayloadJson = """{"schemaVersion":1,"objects":""",
                    ),
                ),
            ),
        )

        manager.restore(manager.inspect(archive), RestoreMode.MERGE)

        assertEquals(
            "the surviving local payload keeps its own media bytes",
            "LOCAL",
            localMedia.readText(),
        )
        assertEquals(
            "the surviving local payload is still stored",
            localPayload,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun restore_databaseFailure_rollsBackPublishedMedia() = runTest {
        val liveFile = File(liveMediaDir(), "m.png").apply { writeText("LIVE") }
        db.backupDao().restoreAnnotations(
            listOf(annotation("local", "b1").copy(noteText = "unchanged")),
        )
        val preview = manager.inspect(archiveUri("m.png" to "BACKUP".toByteArray()))
        val failingDao = object : com.example.readflow.data.local.BackupDao by db.backupDao() {
            override suspend fun restoreAnnotations(items: List<AnnotationEntity>) {
                throw IllegalStateException("simulated database failure")
            }
        }
        val failingManager = BackupManager(
            context = context,
            database = db,
            backupDao = failingDao,
            fileStore = FileStore(context),
            settingsRepository = SettingsRepository(context),
            reminderChainRepairer = ReminderChainRepairer(
                reminderRepository = ReminderRepository(db.reminderDao()),
                scheduler = scheduler,
            ),
        )

        val error = runCatching {
            failingManager.restore(preview, RestoreMode.MERGE)
        }.exceptionOrNull()

        assertNotNull("the simulated database failure must surface", error)
        assertEquals(
            "a failed database write restores the previous media bytes",
            "LIVE",
            liveFile.readText(),
        )
        assertEquals(
            "a failed database write leaves the rows untouched",
            "unchanged",
            db.backupDao().allAnnotations().single().noteText,
        )
    }

    @Test
    fun merge_sameId_oversizedLocalPayload_isRejectedBeforeChangingRows() = runTest {
        val oversized = "x".repeat(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES + 1)
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    noteText = "local note",
                    objectPayloadJson = oversized,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    noteText = "incoming note",
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        val error = runCatching {
            manager.restore(incoming, RestoreMode.MERGE)
        }.exceptionOrNull()

        assertTrue("the preserved local payload must be size-checked", error is AppError.Unsupported)
        val restored = db.backupDao().allAnnotations().single()
        assertEquals("the local row is untouched", "local note", restored.noteText)
        assertEquals("the local raw payload is untouched", oversized, restored.objectPayloadJson)
    }

    @Test
    fun replace_sameId_oversizedLocalPayload_isRejectedBeforePurgingRows() = runTest {
        val oversized = "x".repeat(AnnotationObjectCodec.MAX_STORABLE_RAW_JSON_BYTES + 1)
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    noteText = "local note",
                    objectPayloadJson = oversized,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    type = "OBJECT",
                    noteText = "incoming note",
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        val error = runCatching {
            manager.restore(incoming, RestoreMode.REPLACE)
        }.exceptionOrNull()

        assertTrue("the preserved local payload must be size-checked", error is AppError.Unsupported)
        val restored = db.backupDao().allAnnotations().single()
        assertEquals("the local row survives the rejected restore", "local note", restored.noteText)
        assertEquals("the local raw payload survives the rejected restore", oversized, restored.objectPayloadJson)
    }

    @Test
    fun merge_sameId_unsupportedLocal_supportedIncoming_preservesLocalRaw() = runTest {
        val localRaw = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    noteText = "local note",
                    objectPayloadJson = localRaw,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    noteText = "incoming note",
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.MERGE)

        val restored = db.backupDao().allAnnotations().single()
        assertEquals("unsupported local payload remains verbatim", localRaw, restored.objectPayloadJson)
        assertEquals("other incoming fields are restored", "incoming note", restored.noteText)
    }

    @Test
    fun replace_sameId_supportedLocal_malformedIncoming_preservesLocalRaw() = runTest {
        val localPayload = objectPayload("book-1/group-1/image.webp")
        db.backupDao().restoreAnnotations(
            listOf(
                annotation("same", "b1").copy(
                    noteText = "local note",
                    objectPayloadJson = localPayload,
                ),
            ),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    noteText = "incoming note",
                    objectPayloadJson = """{"schemaVersion":1,"objects":""",
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.REPLACE)

        val restored = db.backupDao().allAnnotations().single()
        assertEquals("replace cannot downgrade the local supported payload", localPayload, restored.objectPayloadJson)
        assertEquals("other incoming fields are restored", "incoming note", restored.noteText)
    }

    @Test
    fun merge_sameId_malformedLocal_supportedIncoming_preservesLocalRaw() = runTest {
        val localRaw = """{"schemaVersion":1,"objects":"""
        db.backupDao().restoreAnnotations(
            listOf(annotation("same", "b1").copy(objectPayloadJson = localRaw)),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.MERGE)

        assertEquals(
            "malformed local payload remains verbatim",
            localRaw,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun replace_sameId_unsupportedLocal_supportedIncoming_preservesLocalRaw() = runTest {
        val localRaw = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        db.backupDao().restoreAnnotations(
            listOf(annotation("same", "b1").copy(objectPayloadJson = localRaw)),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.REPLACE)

        assertEquals(
            "unsupported local payload remains verbatim",
            localRaw,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun replace_sameId_malformedLocal_supportedIncoming_preservesLocalRaw() = runTest {
        val localRaw = """{"schemaVersion":1,"objects":"""
        db.backupDao().restoreAnnotations(
            listOf(annotation("same", "b1").copy(objectPayloadJson = localRaw)),
        )
        val incoming = previewOf(
            annotations = listOf(
                annotation("same", "b1").copy(
                    objectPayloadJson = objectPayload("book-1/group-1/image.webp"),
                ),
            ),
        )

        manager.restore(incoming, RestoreMode.REPLACE)

        assertEquals(
            "malformed local payload remains verbatim",
            localRaw,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun replace_sameId_supportedLocal_absentIncoming_preservesLocalRaw() = runTest {
        val localPayload = objectPayload("book-1/group-1/image.webp")
        db.backupDao().restoreAnnotations(
            listOf(annotation("same", "b1").copy(objectPayloadJson = localPayload)),
        )
        val incoming = previewOf(
            annotations = listOf(annotation("same", "b1")),
        )

        manager.restore(incoming, RestoreMode.REPLACE)

        assertEquals(
            "supported local payload survives absent incoming payload",
            localPayload,
            db.backupDao().allAnnotations().single().objectPayloadJson,
        )
    }

    @Test
    fun replace_deletesPurgedFiles_keepsIncomingReferenced() = runTest {
        val store = FileStore(context)
        val localBook = File(store.booksDir, "b1.pdf").apply { writeText("OLD") }
        val localCover = File(store.thumbnailsDir, "b1.png").apply { writeText("COVER") }
        val localMedia = File(store.annotationsDir, "m1.png").apply { writeText("MEDIA") }
        db.bookDao().insert(
            book(id = "b1", sha = "S1", title = "Old", storedPath = localBook.absolutePath, coverPath = localCover.absolutePath),
        )
        db.backupDao().restoreAnnotations(
            listOf(annotation("a1", "b1", mediaPath = localMedia.absolutePath)),
        )
        val incomingBook = File(store.booksDir, "b2.pdf").apply { writeText("KEEP") }

        val incoming = previewOf(
            books = listOf(book(id = "b2", sha = "S2", title = "New", storedPath = incomingBook.absolutePath)),
        )
        manager.restore(incoming, RestoreMode.REPLACE)

        assertFalse("purged book file deleted", localBook.exists())
        assertFalse("purged cover deleted", localCover.exists())
        assertFalse("purged annotation media deleted", localMedia.exists())
        assertTrue("incoming-referenced file kept", incomingBook.exists())
        assertEquals("b2", db.backupDao().allBooks().single().id)
    }

    @Test
    fun merge_collision_keepsDeviceLocalFileBindings() = runTest {
        val store = FileStore(context)
        val localBook = File(store.booksDir, "local-1.pdf").apply { writeText("LOCAL") }
        val localCover = File(store.thumbnailsDir, "local-1.png").apply { writeText("COVER") }
        db.bookDao().insert(
            book(
                id = "local-1",
                sha = "S1",
                title = "Local",
                storedPath = localBook.absolutePath,
                coverPath = localCover.absolutePath,
            ),
        )

        val incoming = previewOf(
            books = listOf(
                book(
                    id = "remote-1",
                    sha = "S1",
                    title = "Remote",
                    storedPath = "/data/user/0/other.device/files/books/remote-1.pdf",
                    coverPath = "/data/user/0/other.device/files/thumbnails/remote-1.png",
                ),
            ),
        )
        manager.restore(incoming, RestoreMode.MERGE)

        val row = db.backupDao().allBooks().single()
        assertEquals("title applied", "Remote", row.title)
        assertEquals("stored path stays local", localBook.absolutePath, row.storedPath)
        assertEquals("cover path stays local", localCover.absolutePath, row.coverPath)
        assertTrue("local file survives", localBook.exists())
    }

    @Test
    fun replace_neverDeletesFilesOutsideAppPrivateStorage() = runTest {
        // N3 guard: a row may point anywhere (foreign restore, corruption);
        // REPLACE must not follow it out of filesDir.
        val outside = File(context.cacheDir, "outside.bin").apply { writeText("USER") }
        db.bookDao().insert(book(id = "b1", sha = "S1", title = "Old", storedPath = outside.absolutePath))

        val incoming = previewOf(books = listOf(book(id = "b2", sha = "S2", title = "New")))
        manager.restore(incoming, RestoreMode.REPLACE)

        assertTrue("file outside filesDir untouched", outside.exists())
    }

    @Test
    fun restore_rebooksEnabledReminderChains() = runTest {
        val incoming = previewOf(
            reminders = listOf(reminder("r1", timeMinutesOfDay = 510, daysMask = 3)),
        )
        manager.restore(incoming, RestoreMode.REPLACE)

        assertEquals(
            "enabled reminder re-booked after restore",
            listOf(Triple(510, 3, "r1")),
            scheduler.scheduled,
        )
    }
}

package com.example.readflow.data.repository

import androidx.room.withTransaction
import com.example.readflow.data.files.AnnotationMediaOwnership
import com.example.readflow.data.files.AnnotationMediaReferences
import com.example.readflow.data.files.AnnotationMediaFiles
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationDao
import com.example.readflow.data.local.BookDao
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.local.PositionProgress
import com.example.readflow.data.local.ReadingPositionDao
import com.example.readflow.data.local.ReadingPositionEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.SessionDao
import com.example.readflow.data.local.CollectionBookCrossRef
import com.example.readflow.data.local.CollectionDao
import com.example.readflow.data.local.CollectionEntity
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.Book
import com.example.readflow.model.BookStatus
import com.example.readflow.model.BookCollection
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ProgressSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Named keys for the indexing pass surfaced to the UI (WS-6.3, rule 13). */
object IndexProgress {
    const val KEY_POSITION = "position"
    const val KEY_TOTAL = "total"
    const val KEY_BOOK_ID = "bookId"
    const val KEY_INDEXED = "indexed"
    const val KEY_FAILED = "failed"
}

/** Library repository (spec F1): books + merged per-book progress + collections. */
@Singleton
class BookRepository @Inject constructor(
    private val bookDao: BookDao,
    private val positionDao: ReadingPositionDao,
    private val annotationDao: AnnotationDao,
    private val sessionDao: SessionDao,
    private val collectionDao: CollectionDao,
    private val database: ReadFlowDatabase,
    private val fileStore: FileStore,
    /**
     * RP-197 (F12.2): finishing a book completes its goals. Nullable so a
     * hand-built repository in a test that has no goals in scope need not
     * build a goal stack it never touches — Dagger always supplies the real
     * one, and the finish-flow tests pass theirs explicitly.
     */
    private val goalRepository: GoalRepository? = null,
) {
    /** Shared-reference-aware media lifecycle used by book and annotation purge. */
    private val annotationMediaFiles = AnnotationMediaFiles(fileStore)

    fun observeLibrary(): Flow<List<Book>> =
        combine(bookDao.observeAll(), positionDao.observeProgress()) { books, positions ->
            val byBook = positions.associateBy { it.bookId }
            books.map { it.toDomain(byBook[it.id]) }
        }

    fun observeSearch(query: String): Flow<List<Book>> =
        combine(bookDao.search(query), positionDao.observeProgress()) { books, positions ->
            val byBook = positions.associateBy { it.bookId }
            books.map { it.toDomain(byBook[it.id]) }
        }

    suspend fun get(id: String): Book? = bookDao.getById(id)?.toDomain(positionDao.get(id)?.toProgress())

    /** Last persisted reading location for [bookId], if any (spec F3 exact resume). */
    suspend fun savedLocation(bookId: String): com.example.readflow.model.ReadingLocation? {
        val json = positionDao.get(bookId)?.locationJson ?: return null
        return runCatching { Mappers.locationFromJson(json) }.getOrNull()
    }

    /**
     * RP-105: the saved location together with the wall-clock time it was
     * written. A reader returning from another surface (speed reading) adopts
     * the saved position only when it is newer than its own last write, so a
     * stale in-memory position can neither win the race nor be written back
     * over a fresher one.
     */
    suspend fun savedPosition(bookId: String): SavedPosition? {
        val entity = positionDao.get(bookId) ?: return null
        val location = runCatching { Mappers.locationFromJson(entity.locationJson) }.getOrNull()
            ?: return null
        return SavedPosition(location = location, updatedAt = entity.updatedAt)
    }

    /**
     * RP-106: stored furthest page (1-based) for [bookId] — 0 when the book has
     * no position row yet. The session seeds its own monotonic max from this so
     * an early page can never write a value below what was already reached.
     */
    suspend fun savedFurthestPage(bookId: String): Int = positionDao.get(bookId)?.furthestPage ?: 0

    suspend fun getByHash(sha256: String): BookEntity? = bookDao.getByHash(sha256)

    suspend fun insert(entity: BookEntity) = bookDao.insert(entity)

    suspend fun markOpened(id: String, now: Long) = bookDao.markOpened(id, now)

    suspend fun setFavorite(id: String, favorite: Boolean) = bookDao.setFavorite(id, favorite)

    /**
     * F6 (RP-130): the card menu's manual "mark as finished / unread" — the
     * one status writer outside the savePosition choke point. savePosition
     * only ever upgrades to COMPLETED, so a manual COMPLETED sticks; a manual
     * reset to NOT_STARTED yields to real progress the next time a completed
     * position is persisted.
     *
     * RP-197 (F12.2): marking the book finished is finishing the book, so it
     * closes the book's goals exactly like reaching the last page does — but
     * only on the way in. Marking it unread never re-opens a goal: closed
     * goals are closed forever (F12.2).
     */
    suspend fun setStatus(id: String, status: BookStatus) {
        val wasCompleted = bookDao.getById(id)?.let { Mappers.statusOf(it.status) } == BookStatus.COMPLETED
        bookDao.updateStatus(id, status.name)
        if (status == BookStatus.COMPLETED && !wasCompleted) {
            goalRepository?.completeGoalsForBook(id)
        }
    }

    suspend fun updateIndex(id: String, totalPages: Int?, totalWords: Int?, state: String) =
        bookDao.updateIndex(id, totalPages, totalWords, state)

    /** WS-6.3: books still awaiting metadata indexing. */
    suspend fun pendingIndexBooks(): List<Book> =
        bookDao.pendingIndex().map { it.toDomain(positionDao.get(it.id)?.toProgress()) }

    /** WS-6.3: inline indexing position for the library UI. */
    suspend fun setIndexProgress(id: String, position: Int, total: Int) =
        bookDao.setIndexProgress(id, position, total)

    /** WS-6.3: drops inline progress left behind by an interrupted pass. */
    suspend fun clearStaleIndexProgress() = bookDao.clearStaleIndexProgress()

    /** F2: books with no thumbnail yet — the indexing pass renders their covers. */
    suspend fun coverlessBooks(): List<Book> =
        bookDao.coverless().map { it.toDomain(positionDao.get(it.id)?.toProgress()) }

    /**
     * F1.6 (Wave C): soft removal — the row (and everything attached to it)
     * survives for the Undo window; the UI's snackbar undo calls [restoreBook].
     * The notes choice is captured on the row so the purge worker honours it.
     */
    suspend fun removeBook(id: String, deleteNotes: Boolean = true, now: Long = System.currentTimeMillis()) {
        bookDao.softDelete(id, now, deleteNotes)
    }

    /** F1.6 undo: brings a soft-deleted book (with its notes and progress) back. */
    suspend fun restoreBook(id: String) {
        bookDao.restore(id)
    }

    /** BookPurgeWorker: hard-deletes expired soft-deleted books per their notes choice. */
    suspend fun purgeExpiredBooks(olderThan: Long) {
        bookDao.expiredSoftDeleted(olderThan).forEach { entity ->
            removeBookCompletely(
                id = entity.id,
                deleteNotes = entity.purgeNotes,
                storedPath = entity.storedPath,
                coverPath = entity.coverPath,
                readablePath = entity.readablePath,
            )
        }
    }

    /** True when [id] currently sits in the soft-deleted window (import restore check). */
    suspend fun isSoftDeleted(id: String): Boolean =
        bookDao.getById(id)?.deletedAt != null

    /**
     * F1.6 full removal: book row, reading position, sessions, and the app-private
     * files (stored copy, cover, converted cache). [deleteNotes] decides whether
     * annotations (and their media files) go too — "keep notes archive" leaves the
     * rows in place (they are scoped by bookId and never resurface in the UI).
     * Never touches the user's original picked file (N3).
     *
     * RP-015: all row deletions run in ONE Room transaction (a crash can no
     * longer leave orphan sessions/positions behind a deleted book), and every
     * file delete goes through [FileStore.deleteOwned] — canonical path must
     * stay inside app-private filesDir, rows pointing elsewhere are ignored.
     * Files are deleted only AFTER the transaction commits: a rollback must
     * never leave surviving rows referencing files we already removed.
     */
    suspend fun removeBookCompletely(id: String, deleteNotes: Boolean, storedPath: String?, coverPath: String?, readablePath: String?) {
        // Collect before the rows go (rows are the source of truth for what existed).
        // Object media is portable and may be nested; legacy media contributes an
        // absolute path only when it is owned by the annotations directory.
        val ownedMediaRefs = if (deleteNotes) {
            annotationDao.forBook(id)
                .flatMap { annotationMediaFiles.refsFor(it) }
                .toSet()
        } else {
            emptySet()
        }
        database.withTransaction {
            if (deleteNotes) annotationDao.purgeForBook(id)
            positionDao.delete(id)
            sessionDao.deleteForBook(id)
            bookDao.deleteById(id)
        }
        // Files last, guarded (N3) — the transaction already committed. A media
        // file can be shared by another annotation row, so delete it only when
        // no surviving row still owns the same portable reference.
        val ownershipRows = annotationDao.allObjectOwnershipRows(AnnotationType.OBJECT.name)
        val refsInUse = buildSet {
            annotationDao.allMediaPaths().forEach { path ->
                annotationMediaFiles.relativeRefFor(path)?.let(::add)
            }
            ownershipRows.forEach { row ->
                addAll(AnnotationMediaReferences.fromPayload(row.objectPayloadJson))
            }
        }
        // Unknown future payloads may own media that this build cannot decode.
        // Retain potentially owned files rather than treating unknown ownership
        // as permission to delete them.
        if (!AnnotationMediaOwnership.hasUnknownOwnership(ownershipRows)) {
            ownedMediaRefs
                .filterNot { ref -> ref in refsInUse }
                .forEach { ref -> annotationMediaFiles.deleteOwned(ref) }
        }
        listOfNotNull(storedPath, coverPath, readablePath).forEach { path ->
            fileStore.deleteOwned(path)
        }
    }

    suspend fun setCover(id: String, coverPath: String?) = bookDao.setCover(id, coverPath)

    /** F2 (Wave C): clears the cover so the next pass renders a fresh one. */
    suspend fun clearCover(id: String) = bookDao.setCover(id, null)

    // -- F1.4 collections (Wave C) -------------------------------------------

    fun observeCollections(): Flow<List<BookCollection>> =
        collectionDao.observeAll().map { list ->
            list.map { BookCollection(id = it.id, name = it.name, createdAt = it.createdAt, sortKey = it.sortKey) }
        }

    fun observeBookIdsOfCollection(collectionId: String): Flow<List<String>> =
        collectionDao.observeBookIds(collectionId)

    /** Library of a collection, progress-merged like the main library. */
    fun observeBooksOfCollection(collectionId: String): Flow<List<Book>> =
        combine(bookDao.observeAll(), positionDao.observeProgress(), collectionDao.observeBookIds(collectionId)) { books, positions, ids ->
            val byBook = positions.associateBy { it.bookId }
            val memberIds = ids.toSet()
            books.filter { it.id in memberIds }.map { it.toDomain(byBook[it.id]) }
        }

    suspend fun createCollection(name: String, now: Long = System.currentTimeMillis()): BookCollection? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        val existing = collectionDao.observeAll().first().map { it.name }
        if (existing.any { it.equals(trimmed, ignoreCase = true) }) return null
        val entity = CollectionEntity(
            id = java.util.UUID.randomUUID().toString(),
            name = trimmed,
            createdAt = now,
            sortKey = existing.size,
        )
        collectionDao.insert(entity)
        return BookCollection(entity.id, entity.name, entity.createdAt, entity.sortKey)
    }

    suspend fun deleteCollection(collectionId: String) = collectionDao.delete(collectionId)

    /**
     * F1.4 (RP-172): rename with the same guards as [createCollection] — blank
     * rejected, case-insensitive names unique among OTHER collections (the repo
     * is the single writer; there is no DB unique index). Returns false when
     * the rename was refused.
     */
    suspend fun renameCollection(collectionId: String, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val others = collectionDao.observeAll().first().filter { it.id != collectionId }
        if (others.any { it.name.equals(trimmed, ignoreCase = true) }) return false
        collectionDao.rename(collectionId, trimmed)
        return true
    }

    suspend fun addBookToCollection(collectionId: String, bookId: String) {
        collectionDao.addBook(
            CollectionBookCrossRef(collectionId = collectionId, bookId = bookId, addedAt = System.currentTimeMillis()),
        )
    }

    suspend fun removeBookFromCollection(collectionId: String, bookId: String) =
        collectionDao.removeBook(collectionId, bookId)

    suspend fun savePosition(
        bookId: String,
        location: LocationJson,
        currentPage: Int,
        fraction: Float,
        furthestPage: Int,
        now: Long,
    ) {
        // RP-106: the furthest page is monotonic against the STORED value — a
        // caller holding a session-local max (0 until seeded) could otherwise
        // write a smaller number than the book already reached.
        val storedFurthest = positionDao.get(bookId)?.furthestPage ?: 0
        positionDao.upsert(
            ReadingPositionEntity(
                bookId = bookId,
                locationJson = location.json,
                currentPage = currentPage,
                fraction = fraction,
                furthestPage = maxOf(furthestPage, currentPage, storedFurthest),
                updatedAt = now,
            ),
        )
        // Issue #11: the COMPLETED status was never written, so the Finished
        // filter stayed empty. The completion rule (F6: last page reached or
        // ≥ 98 %) is evaluated at the one choke point both the reader and the
        // speed reader persist through; re-completing is a no-op.
        val entity = bookDao.getById(bookId) ?: return
        val total = entity.totalPages ?: return
        if (
            Mappers.statusOf(entity.status) != BookStatus.COMPLETED &&
            ProgressMath.isCompleted(currentPage = currentPage, totalPages = total, fraction = fraction)
        ) {
            bookDao.updateStatus(bookId, BookStatus.COMPLETED.name)
            // RP-197 (F12.2): "finishing the book completes the goal" — the
            // snapshot is taken from the position written just above, so it
            // records the page the book actually finished on.
            goalRepository?.completeGoalsForBook(bookId, now)
        }
    }

    private fun ReadingPositionEntity.toProgress() = PositionProgress(bookId, currentPage, fraction)

    private fun BookEntity.toDomain(position: PositionProgress?): Book {
        return Book(
            id = id,
            title = title,
            author = author,
            format = Mappers.formatOf(format),
            sha256 = sha256,
            sizeBytes = sizeBytes,
            storedPath = storedPath,
            readablePath = readablePath,
            coverPath = coverPath,
            totalPages = totalPages,
            totalWords = totalWords,
            status = Mappers.statusOf(status),
            favorite = favorite,
            importedAt = importedAt,
            lastOpenedAt = lastOpenedAt,
            languageTag = languageTag,
            indexState = Mappers.indexStateOf(indexState),
            indexProgress = indexProgress,
            indexProgressTotal = indexProgressTotal,
            progress = ProgressSnapshot(
                currentPage = position?.currentPage ?: 0,
                totalPages = totalPages ?: 0,
                fraction = position?.fraction ?: 0f,
            ),
        )
    }
}

/** Thin wrapper so callers don't depend on serialization here. */
data class LocationJson(val json: String)

/**
 * RP-105: a persisted position plus the epoch millis of the write that produced
 * it — enough for a reader to decide whether the stored value is its own or a
 * fresher one written by another surface (speed reading).
 */
data class SavedPosition(
    val location: com.example.readflow.model.ReadingLocation,
    val updatedAt: Long,
)

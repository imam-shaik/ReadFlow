package com.example.readflow.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Column projection for [BookDao.allStoredPaths] (RP-002 storage sweep). */
data class StoredPathRow(
    val storedPath: String,
    val readablePath: String?,
)

@Dao
interface BookDao {
    /**
     * F1.4 library flow — live books only; soft-deleted rows never surface
     * (issue #2 analog: a removed book must not reappear anywhere).
     */
    @Query("SELECT * FROM books WHERE deletedAt IS NULL ORDER BY lastOpenedAt DESC, importedAt DESC")
    fun observeAll(): Flow<List<BookEntity>>

    /**
     * Search covers live books only. RP-169: `LOCALIZED` is Android's
     * locale-aware collation (accents sort with their base letter), matching
     * the Kotlin-side `Collator` in `LibraryFilter` — ASCII `NOCASE` put
     * "Á…" after "Z…".
     */
    @Query(
        "SELECT * FROM books WHERE deletedAt IS NULL AND (title LIKE '%' || :query || '%' " +
            "OR IFNULL(author, '') LIKE '%' || :query || '%') ORDER BY title COLLATE LOCALIZED",
    )
    fun search(query: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getById(id: String): BookEntity?

    @Query("SELECT * FROM books WHERE sha256 = :sha256")
    suspend fun getByHash(sha256: String): BookEntity?

    /**
     * RP-002 storage sweep: every stored path any row (live or soft-deleted)
     * still owns — a file no row references is a crash leftover.
     */
    @Query("SELECT storedPath, readablePath FROM books")
    suspend fun allStoredPaths(): List<StoredPathRow>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(book: BookEntity)

    @Update
    suspend fun update(book: BookEntity)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteById(id: String)

    /** F1.6 (Wave C): soft-delete — row survives for the Undo window and purge. */
    @Query("UPDATE books SET deletedAt = :deletedAt, purgeNotes = :purgeNotes WHERE id = :id AND deletedAt IS NULL")
    suspend fun softDelete(id: String, deletedAt: Long, purgeNotes: Boolean)

    /** F1.6 undo: brings a soft-deleted book back to the library. */
    @Query("UPDATE books SET deletedAt = NULL WHERE id = :id")
    suspend fun restore(id: String)

    /** BookPurgeWorker: rows whose Undo window has passed. */
    @Query("SELECT * FROM books WHERE deletedAt IS NOT NULL AND deletedAt < :cutoff")
    suspend fun expiredSoftDeleted(cutoff: Long): List<BookEntity>

    @Query(
        "UPDATE books SET lastOpenedAt = :openedAt, status = " +
            "CASE WHEN status = 'NOT_STARTED' THEN 'READING' ELSE status END WHERE id = :id",
    )
    suspend fun markOpened(id: String, openedAt: Long)

    @Query("UPDATE books SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    /** Issue #11: explicit status transition (auto-complete when a book is finished). */
    @Query("UPDATE books SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    /**
     * WS-6.3: records a completed indexing pass. The inline progress columns are
     * cleared here so "Indexing… n of M" can never outlive the pass it describes.
     */
    @Query(
        "UPDATE books SET totalPages = :totalPages, totalWords = :totalWords, indexState = :state, " +
            "indexProgress = NULL, indexProgressTotal = NULL WHERE id = :id",
    )
    suspend fun updateIndex(id: String, totalPages: Int?, totalWords: Int?, state: String)

    /** WS-6.3: books still awaiting metadata indexing (removed books never index). */
    @Query("SELECT * FROM books WHERE indexState = 'PENDING' AND deletedAt IS NULL ORDER BY importedAt ASC")
    suspend fun pendingIndex(): List<BookEntity>

    /** WS-6.3: inline "Indexing… n of M" for the library. */
    @Query(
        "UPDATE books SET indexProgress = :position, indexProgressTotal = :total WHERE id = :id",
    )
    suspend fun setIndexProgress(id: String, position: Int, total: Int)

    /**
     * WS-6.3: sweeps progress left behind by a pass that died mid-flight (process
     * kill, failed book) so no card keeps claiming it is indexing forever.
     */
    @Query(
        "UPDATE books SET indexProgress = NULL, indexProgressTotal = NULL " +
            "WHERE indexProgress IS NOT NULL OR indexProgressTotal IS NOT NULL",
    )
    suspend fun clearStaleIndexProgress()

    /** F2: books still waiting for a thumbnail (removed books stay removed). */
    @Query("SELECT * FROM books WHERE coverPath IS NULL AND deletedAt IS NULL ORDER BY importedAt ASC")
    suspend fun coverless(): List<BookEntity>

    @Query("UPDATE books SET coverPath = :coverPath WHERE id = :id")
    suspend fun setCover(id: String, coverPath: String?)
}

@Dao
interface ReadingPositionDao {
    @Query("SELECT * FROM reading_position WHERE bookId = :bookId")
    suspend fun get(bookId: String): ReadingPositionEntity?

    @Query("SELECT * FROM reading_position WHERE bookId = :bookId")
    fun observe(bookId: String): Flow<ReadingPositionEntity?>

    /**
     * RP-024: library/search/collection merges need progress only — projecting
     * three columns instead of `SELECT *` stops every list emission from
     * loading each book's whole `locationJson` anchor blob.
     */
    @Query("SELECT bookId, currentPage, fraction FROM reading_position")
    fun observeProgress(): Flow<List<PositionProgress>>

    @Upsert
    suspend fun upsert(position: ReadingPositionEntity)

    /** F1.6 remove-flow cascade: drop the book's saved position. */
    @Query("DELETE FROM reading_position WHERE bookId = :bookId")
    suspend fun delete(bookId: String)
}

/** RP-024: slim projection of [ReadingPositionEntity] — never carries `locationJson`. */
data class PositionProgress(
    val bookId: String,
    val currentPage: Int,
    val fraction: Float,
)

@Dao
interface AnnotationDao {
    @Query(
        "SELECT * FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL " +
            "AND (:type IS NULL OR type = :type) ORDER BY sortKey, createdAt",
    )
    fun observeForBook(bookId: String, type: String?): Flow<List<AnnotationEntity>>

    @Query("SELECT type, COUNT(*) AS n FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL GROUP BY type")
    fun observeCounts(bookId: String): Flow<List<TypeCount>>

    @Query("SELECT * FROM annotations WHERE id = :id")
    suspend fun getById(id: String): AnnotationEntity?

    /** F1.6 remove-flow cascade: every annotation row of a book (incl. soft-deleted). */
    @Query("SELECT * FROM annotations WHERE bookId = :bookId")
    suspend fun forBook(bookId: String): List<AnnotationEntity>

    /** F14.1: every remaining legacy media binding, used by safe purge cleanup. */
    @Query("SELECT mediaPath FROM annotations WHERE mediaPath IS NOT NULL")
    suspend fun allMediaPaths(): List<String>

    /**
     * F14.1: rows that may own object media. Missing OBJECT payloads are
     * included because their ownership cannot be inferred safely.
     */
    @Query(
        "SELECT * FROM annotations WHERE type = :objectType OR objectPayloadJson IS NOT NULL",
    )
    suspend fun allObjectOwnershipRows(objectType: String): List<AnnotationEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(annotation: AnnotationEntity)

    /**
     * Updates ordinary annotation fields without ever touching the object
     * payload. This keeps a concurrent restore from being overwritten by a
     * stale full-row copy.
     */
    @Query(
        "UPDATE annotations SET noteText = :noteText, color = :color, label = :label, " +
            "mediaPath = COALESCE(:mediaPath, mediaPath), " +
            "quote = COALESCE(:quote, quote), updatedAt = :now WHERE id = :id",
    )
    suspend fun updateFields(
        id: String,
        noteText: String?,
        color: Int?,
        label: String?,
        mediaPath: String?,
        quote: String?,
        now: Long,
    ): Int

    /**
     * Compare-and-set replacement for a versioned object payload. The update
     * succeeds only while the stored payload and row type still match the
     * values that were validated by the repository.
     */
    @Query(
        "UPDATE annotations SET objectPayloadJson = :newPayload, updatedAt = :now " +
            "WHERE id = :id AND type = :expectedType AND " +
            "((:expectedPayload IS NULL AND objectPayloadJson IS NULL) OR " +
            "(:expectedPayload IS NOT NULL AND objectPayloadJson = :expectedPayload))",
    )
    suspend fun updateObjectPayloadIfUnchanged(
        id: String,
        expectedType: String,
        expectedPayload: String?,
        newPayload: String,
        now: Long,
    ): Int

    @Query("UPDATE annotations SET deletedAt = :deletedAt, updatedAt = :deletedAt WHERE id = :id")
    suspend fun softDelete(id: String, deletedAt: Long)

    @Query("UPDATE annotations SET deletedAt = NULL, updatedAt = :now WHERE id = :id")
    suspend fun undoDelete(id: String, now: Long)

    @Query("DELETE FROM annotations WHERE id = :id")
    suspend fun purge(id: String)

    @Query("DELETE FROM annotations WHERE bookId = :bookId")
    suspend fun purgeForBook(bookId: String)

    @Query("SELECT * FROM annotations WHERE deletedAt IS NOT NULL AND deletedAt < :cutoff")
    suspend fun expiredSoftDeleted(cutoff: Long): List<AnnotationEntity>

    /**
     * Issue #5: display numbers are ONE global sequence across all types, so a new
     * annotation's number = count of ALL non-deleted annotations reading-order
     * before it, regardless of type.
     */
    @Query(
        "SELECT COUNT(*) FROM annotations WHERE bookId = :bookId " +
            "AND deletedAt IS NULL AND (sortKey < :sortKey OR (sortKey = :sortKey AND createdAt < :createdAt))",
    )
    suspend fun countBeforeAll(bookId: String, sortKey: Double, createdAt: Long): Int
}

data class TypeCount(val type: String, val n: Int)

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals WHERE bookId = :bookId AND status = 'ACTIVE' LIMIT 1")
    fun observeActiveForBook(bookId: String): Flow<GoalEntity?>

    @Query("SELECT * FROM goals WHERE id = :id")
    suspend fun getById(id: String): GoalEntity?

    /** Worker-side one-shot: the active goal driving a reminder's book (RP-005). */
    @Query("SELECT * FROM goals WHERE bookId = :bookId AND status = 'ACTIVE' LIMIT 1")
    suspend fun activeForBookOnce(bookId: String): GoalEntity?

    @Upsert
    suspend fun upsert(goal: GoalEntity)

    @Query("UPDATE goals SET status = :status WHERE id = :id")
    suspend fun setStatus(id: String, status: String)

    /** RP-197: every goal attached to a book, so finishing it can close them. */
    @Query("SELECT * FROM goals WHERE bookId = :bookId")
    suspend fun forBookOnce(bookId: String): List<GoalEntity>

    /** RP-197 (B.4): dismissing the sheet clears the snapshot — shown once. */
    @Query(
        "UPDATE goals SET completedDaysTaken = NULL, completedPagesRead = NULL, " +
            "completedPausedDays = NULL WHERE id = :id",
    )
    suspend fun clearCompletedSummary(id: String)

    /** F12.2 (ADR-003): goals currently paused (any state they were in when paused). */
    @Query("SELECT * FROM goals WHERE pausedAt IS NOT NULL")
    suspend fun pausedOnce(): List<GoalEntity>
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY timeMinutesOfDay")
    fun observeAll(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE enabled = 1")
    suspend fun enabledOnce(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun getById(id: String): ReminderEntity?

    @Upsert
    suspend fun upsert(reminder: ReminderEntity)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE reminders SET lastFiredAt = :firedAt WHERE id = :id")
    suspend fun markFired(id: String, firedAt: Long)

    @Query("UPDATE reminders SET snoozedUntil = :until WHERE id = :id")
    suspend fun snooze(id: String, until: Long?)

    /** F12.2 (ADR-003): reminders belonging to a goal — pause/resume coupling. */
    @Query("SELECT * FROM reminders WHERE goalId = :goalId")
    suspend fun forGoal(goalId: String): List<ReminderEntity>
}

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity)

    @Query("SELECT * FROM reading_sessions WHERE bookId = :bookId ORDER BY startedAt DESC")
    fun observeForBook(bookId: String): Flow<List<SessionEntity>>

    @Query("SELECT * FROM reading_sessions WHERE localDate = :date")
    fun observeForDate(date: String): Flow<List<SessionEntity>>

    /** F1.6 remove-flow cascade: hard-delete a book's session rows. */
    @Query("DELETE FROM reading_sessions WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)

    @Query("SELECT * FROM reading_sessions ORDER BY startedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<SessionEntity>>

    /** F6 rolling pace: most recent recorded session speeds (nulls excluded). */
    @Query(
        "SELECT avgWpm FROM reading_sessions WHERE avgWpm IS NOT NULL " +
            "ORDER BY startedAt DESC LIMIT :limit",
    )
    suspend fun recentWpms(limit: Int): List<Int>

    /**
     * RP-193 (F10 per-book stats): one aggregate row per book over its whole
     * session history. `avgWpm` is `AVG` (nulls ignored → null when the book
     * never recorded a speed) cast to an integer WPM.
     */
    @Query(
        "SELECT bookId, COUNT(*) AS sessions, SUM(activeMs) AS activeMs, " +
            "SUM(uniquePagesRead) AS pages, SUM(wordsRead) AS words, " +
            "CAST(AVG(avgWpm) AS INTEGER) AS avgWpm " +
            "FROM reading_sessions GROUP BY bookId",
    )
    fun observeBookTotals(): Flow<List<BookSessionTotals>>
}

/** RP-193: projection of [SessionDao.observeBookTotals] — one row per book. */
data class BookSessionTotals(
    val bookId: String,
    val sessions: Int,
    val activeMs: Long,
    val pages: Int,
    val words: Int,
    val avgWpm: Int?,
)

@Dao
interface DailyStatDao {
    @Query("SELECT * FROM daily_stats WHERE localDate = :date")
    fun observe(date: String): Flow<DailyStatEntity?>

    @Query("SELECT * FROM daily_stats WHERE localDate >= :from ORDER BY localDate")
    fun observeFrom(from: String): Flow<List<DailyStatEntity>>

    @Query("SELECT * FROM daily_stats ORDER BY localDate DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DailyStatEntity>>

    @Upsert
    suspend fun upsert(stat: DailyStatEntity)

    @Query("SELECT * FROM daily_stats WHERE localDate = :date")
    suspend fun getOnce(date: String): DailyStatEntity?
}

/**
 * F1.4 collections.
 *
 * RP-016: [delete] must not leave `collection_books` orphans — the schema has
 * no FK cascade, so the junction rows are removed in the SAME transaction as
 * the collection row. Abstract class (not interface) so [@Transaction] can
 * wrap the two statements — the pattern the androidx.room.Transaction KDoc
 * documents ("non-abstract method of an abstract Dao class").
 */
@Dao
abstract class CollectionDao {
    // RP-169: the name tie-break uses the locale-aware collation too.
    @Query("SELECT * FROM collections ORDER BY sortKey, name COLLATE LOCALIZED")
    abstract fun observeAll(): Flow<List<CollectionEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(collection: CollectionEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addBook(ref: CollectionBookCrossRef)

    @Query("DELETE FROM collection_books WHERE collectionId = :collectionId AND bookId = :bookId")
    abstract suspend fun removeBook(collectionId: String, bookId: String)

    @Query("DELETE FROM collection_books WHERE collectionId = :collectionId")
    abstract suspend fun deleteRefs(collectionId: String)

    @Query("DELETE FROM collections WHERE id = :id")
    abstract suspend fun deleteCollectionRow(id: String)

    /** F1.4 (RP-172): rename; uniqueness is guarded in the repository. */
    @Query("UPDATE collections SET name = :name WHERE id = :id")
    abstract suspend fun rename(id: String, name: String)

    @Query("SELECT bookId FROM collection_books WHERE collectionId = :collectionId")
    abstract fun observeBookIds(collectionId: String): Flow<List<String>>

    /** RP-016: junction cleanup + collection delete commit together. */
    @Transaction
    open suspend fun delete(id: String) {
        deleteRefs(id)
        deleteCollectionRow(id)
    }
}

/**
 * F13 backup/restore: whole-table snapshots for the `.readflowbackup` export and
 * its verified restore. Restore uses UPSERT (Replace) so rows from the backup
 * overwrite same-id local rows; production DAOs keep their strict ABORT rules.
 * Delete order is children-before-parents so the cleanup stays FK-safe if foreign
 * keys are ever added to the schema.
 */
@Dao
interface BackupDao {
    // ---- export snapshots -------------------------------------------------

    @Query("SELECT * FROM books")
    suspend fun allBooks(): List<BookEntity>

    @Query("SELECT * FROM reading_position")
    suspend fun allPositions(): List<ReadingPositionEntity>

    @Query("SELECT * FROM annotations")
    suspend fun allAnnotations(): List<AnnotationEntity>

    @Query("SELECT * FROM reading_sessions")
    suspend fun allSessions(): List<SessionEntity>

    @Query("SELECT * FROM goals")
    suspend fun allGoals(): List<GoalEntity>

    @Query("SELECT * FROM reminders")
    suspend fun allReminders(): List<ReminderEntity>

    @Query("SELECT * FROM daily_stats")
    suspend fun allDailyStats(): List<DailyStatEntity>

    @Query("SELECT * FROM collections")
    suspend fun allCollections(): List<CollectionEntity>

    @Query("SELECT * FROM collection_books")
    suspend fun allCollectionBooks(): List<CollectionBookCrossRef>

    // ---- restore (upsert semantics, Replace on id conflicts) ---------------

    @Upsert
    suspend fun restoreBooks(items: List<BookEntity>)

    @Upsert
    suspend fun restorePositions(items: List<ReadingPositionEntity>)

    @Upsert
    suspend fun restoreAnnotations(items: List<AnnotationEntity>)

    @Upsert
    suspend fun restoreSessions(items: List<SessionEntity>)

    @Upsert
    suspend fun restoreGoals(items: List<GoalEntity>)

    @Upsert
    suspend fun restoreReminders(items: List<ReminderEntity>)

    @Upsert
    suspend fun restoreDailyStats(items: List<DailyStatEntity>)

    @Upsert
    suspend fun restoreCollections(items: List<CollectionEntity>)

    @Upsert
    suspend fun restoreCollectionBooks(items: List<CollectionBookCrossRef>)

    // Wipe before a REPLACE restore — call sites run these inside a
    // RoomDatabase.withTransaction block (F13 replaceEverything).

    @Query("DELETE FROM collection_books")
    suspend fun purgeCollectionBooks()

    @Query("DELETE FROM collections")
    suspend fun purgeCollections()

    @Query("DELETE FROM annotations")
    suspend fun purgeAnnotations()

    @Query("DELETE FROM reading_position")
    suspend fun purgePositions()

    @Query("DELETE FROM reminders")
    suspend fun purgeReminders()

    @Query("DELETE FROM goals")
    suspend fun purgeGoals()

    @Query("DELETE FROM reading_sessions")
    suspend fun purgeSessions()

    @Query("DELETE FROM daily_stats")
    suspend fun purgeDailyStats()

    @Query("DELETE FROM books")
    suspend fun purgeBooks()
}

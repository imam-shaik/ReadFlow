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

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY lastOpenedAt DESC, importedAt DESC")
    fun observeAll(): Flow<List<BookEntity>>

    @Query(
        "SELECT * FROM books WHERE title LIKE '%' || :query || '%' " +
            "OR IFNULL(author, '') LIKE '%' || :query || '%' ORDER BY title COLLATE NOCASE",
    )
    fun search(query: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getById(id: String): BookEntity?

    @Query("SELECT * FROM books WHERE sha256 = :sha256")
    suspend fun getByHash(sha256: String): BookEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(book: BookEntity)

    @Update
    suspend fun update(book: BookEntity)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query(
        "UPDATE books SET lastOpenedAt = :openedAt, status = " +
            "CASE WHEN status = 'NOT_STARTED' THEN 'READING' ELSE status END WHERE id = :id",
    )
    suspend fun markOpened(id: String, openedAt: Long)

    @Query("UPDATE books SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("UPDATE books SET totalPages = :totalPages, totalWords = :totalWords, indexState = :state WHERE id = :id")
    suspend fun updateIndex(id: String, totalPages: Int?, totalWords: Int?, state: String)

    @Query("SELECT COUNT(*) FROM books")
    suspend fun count(): Int

    /** WS-6.3: books still awaiting metadata indexing (import marks them PENDING). */
    @Query("SELECT * FROM books WHERE indexState = 'PENDING' ORDER BY importedAt ASC")
    suspend fun pendingIndex(): List<BookEntity>

    /** WS-6.3: inline "Indexing… n of M" for the library. */
    @Query(
        "UPDATE books SET indexProgress = :position, indexProgressTotal = :total WHERE id = :id",
    )
    suspend fun setIndexProgress(id: String, position: Int, total: Int)

    @Query("UPDATE books SET coverPath = :coverPath WHERE id = :id")
    suspend fun setCover(id: String, coverPath: String?)
}

@Dao
interface ReadingPositionDao {
    @Query("SELECT * FROM reading_position WHERE bookId = :bookId")
    suspend fun get(bookId: String): ReadingPositionEntity?

    @Query("SELECT * FROM reading_position WHERE bookId = :bookId")
    fun observe(bookId: String): Flow<ReadingPositionEntity?>

    @Query("SELECT * FROM reading_position")
    fun observeAll(): Flow<List<ReadingPositionEntity>>

    @Upsert
    suspend fun upsert(position: ReadingPositionEntity)

    /** F1.6 remove-flow cascade: drop the book's saved position. */
    @Query("DELETE FROM reading_position WHERE bookId = :bookId")
    suspend fun delete(bookId: String)
}

@Dao
interface AnnotationDao {
    @Query(
        "SELECT * FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL " +
            "AND (:type IS NULL OR type = :type) ORDER BY sortKey, createdAt",
    )
    fun observeForBook(bookId: String, type: String?): Flow<List<AnnotationEntity>>

    @Query(
        "SELECT * FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL AND " +
            "(IFNULL(noteText,'') LIKE '%' || :query || '%' OR IFNULL(quote,'') LIKE '%' || :query || '%') " +
            "ORDER BY sortKey, createdAt",
    )
    fun searchForBook(bookId: String, query: String): Flow<List<AnnotationEntity>>

    @Query("SELECT type, COUNT(*) AS n FROM annotations WHERE bookId = :bookId AND deletedAt IS NULL GROUP BY type")
    fun observeCounts(bookId: String): Flow<List<TypeCount>>

    @Query("SELECT * FROM annotations WHERE id = :id")
    suspend fun getById(id: String): AnnotationEntity?

    /** F1.6 remove-flow cascade: every annotation row of a book (incl. soft-deleted). */
    @Query("SELECT * FROM annotations WHERE bookId = :bookId")
    suspend fun forBook(bookId: String): List<AnnotationEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(annotation: AnnotationEntity)

    @Update
    suspend fun update(annotation: AnnotationEntity)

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

    @Query(
        "SELECT COUNT(*) FROM annotations WHERE bookId = :bookId AND type = :type " +
            "AND deletedAt IS NULL AND (sortKey < :sortKey OR (sortKey = :sortKey AND createdAt < :createdAt))",
    )
    suspend fun countBefore(bookId: String, type: String, sortKey: Double, createdAt: Long): Int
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

    @Upsert
    suspend fun upsert(goal: GoalEntity)

    @Query("UPDATE goals SET status = :status WHERE id = :id")
    suspend fun setStatus(id: String, status: String)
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
}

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

@Dao
interface CollectionDao {
    @Query("SELECT * FROM collections ORDER BY sortKey, name")
    fun observeAll(): Flow<List<CollectionEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(collection: CollectionEntity)

    @Query("DELETE FROM collections WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addBook(ref: CollectionBookCrossRef)

    @Query("DELETE FROM collection_books WHERE collectionId = :collectionId AND bookId = :bookId")
    suspend fun removeBook(collectionId: String, bookId: String)

    @Query("SELECT bookId FROM collection_books WHERE collectionId = :collectionId")
    fun observeBookIds(collectionId: String): Flow<List<String>>
}

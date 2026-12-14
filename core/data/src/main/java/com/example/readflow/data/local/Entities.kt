package com.example.readflow.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.IndexState
import com.example.readflow.model.PdfAnchor
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.ReflowAnchor
import com.example.readflow.model.Reminder
import kotlinx.serialization.Serializable

/** All timestamps epoch millis UTC; day semantics also store localDate yyyy-MM-dd + zone (spec §5). */

/** F13: every entity is [Serializable] so the backup export is the exact DB schema as JSON. */
@Serializable
@Entity(
    tableName = "books",
    indices = [Index(value = ["sha256"], unique = true), Index(value = ["deletedAt"])],
)
data class BookEntity(
    @PrimaryKey val id: String,
    val title: String,
    val author: String?,
    val format: String,
    val sha256: String,
    val sizeBytes: Long,
    val storedPath: String,
    val readablePath: String?,
    val coverPath: String?,
    val totalPages: Int?,
    val totalWords: Int?,
    val status: String,
    val favorite: Boolean,
    val importedAt: Long,
    val lastOpenedAt: Long?,
    val languageTag: String?,
    val indexState: String,
    /** WS-6.3: 1-based position within the current indexing pass; null when idle. */
    val indexProgress: Int?,
    /** WS-6.3: total books in the current indexing pass. */
    val indexProgressTotal: Int?,
    /**
     * F1.6 (Wave C): soft-delete marker — non-null from the removal moment until
     * the purge worker hard-deletes the row after the Undo window. Kept out of
     * every user-facing query; nullable + SQL default so old backups restore.
     */
    @ColumnInfo(defaultValue = "NULL")
    val deletedAt: Long? = null,
    /**
     * F1.6: the user's notes choice captured at removal time — true = purge the
     * book's annotations and media with it; false = keep the notes archive.
     * Read by the purge worker when the window expires.
     */
    @ColumnInfo(defaultValue = "1")
    val purgeNotes: Boolean = true,
)

@Serializable
@Entity(tableName = "reading_position")
data class ReadingPositionEntity(
    @PrimaryKey val bookId: String,
    val locationJson: String,
    val currentPage: Int,
    val fraction: Float,
    val furthestPage: Int,
    val updatedAt: Long,
)

@Serializable
@Entity(
    tableName = "annotations",
    indices = [Index(value = ["bookId", "type", "sortKey"]), Index(value = ["deletedAt"])],
)
data class AnnotationEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val type: String,
    val anchorJson: String,
    val sortKey: Double,
    val quote: String?,
    val noteText: String?,
    val color: Int?,
    val mediaPath: String?,
    val label: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /**
     * F14.1 / ADR-013: versioned authoring-object group. Kept separate from
     * [anchorJson], which remains the document-location contract. Legacy rows
     * receive NULL during the additive v6 -> v7 migration.
     */
    @ColumnInfo(defaultValue = "NULL")
    val objectPayloadJson: String? = null,
)

@Serializable
@Entity(tableName = "reading_sessions", indices = [Index("bookId"), Index("localDate")])
data class SessionEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val startedAt: Long,
    val activeMs: Long,
    val pagesAdvanced: Int,
    val uniquePagesRead: Int,
    val wordsRead: Int,
    val mode: String,
    val localDate: String,
    val zoneId: String,
    val avgWpm: Int?,
)

@Serializable
@Entity(tableName = "goals")
data class GoalEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val startDate: String,
    val targetDate: String?,
    val targetDays: Int?,
    val readingDaysMask: Int,
    val startPage: Int,
    val minutesPerDay: Int?,
    val status: String,
    val createdAt: Long,
    /** F12.2 (ADR-003): epoch ms the goal was paused at; null while not paused. */
    val pausedAt: Long? = null,
    /** F12.2 (ADR-003): calendar days already removed from the pace plan by past pauses. */
    @ColumnInfo(defaultValue = "0")
    val pausedDays: Int = 0,
    /**
     * RP-197 (F12.2 / B.4): completion-sheet snapshot, written in the same
     * transaction that flips [status] to DONE — a manual mark-done or the book
     * finishing under the reader both capture it, and it is never recomputed
     * afterwards. NULL while the goal is open, and NULL for goals that closed
     * before this column existed (nothing is back-filled, so old rows never
     * invent a celebration).
     *
     * Cleared again when the sheet is dismissed, which is what makes B.4's
     * "shown only once" a property of the row rather than of one screen.
     */
    val completedDaysTaken: Int? = null,
    /** See [completedDaysTaken]. */
    val completedPagesRead: Int? = null,
    /** See [completedDaysTaken]. */
    val completedPausedDays: Int? = null,
)

@Serializable
@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey val id: String,
    val goalId: String?,
    val bookId: String?,
    val timeMinutesOfDay: Int,
    val daysMask: Int,
    val everyNDays: Int?,
    val enabled: Boolean,
    /** ADR-005: reserved — never read on the WorkManager platform (no exact alarms). */
    val preciseTime: Boolean,
    val snoozedUntil: Long?,
    val skipDate: String?,
    val lastFiredAt: Long?,
)

@Serializable
@Entity(tableName = "daily_stats", primaryKeys = ["localDate"])
data class DailyStatEntity(
    val localDate: String,
    val activeMs: Long,
    val pages: Int,
    val words: Int,
    val sessions: Int,
    val goalMet: Boolean,
)

@Serializable
@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val sortKey: Int,
)

@Serializable
@Entity(tableName = "collection_books", primaryKeys = ["collectionId", "bookId"])
data class CollectionBookCrossRef(
    val collectionId: String,
    val bookId: String,
    val addedAt: Long,
)

/** Mappers between entities and domain models. */
object Mappers {
    private val json = Json { ignoreUnknownKeys = true }

    fun locationToJson(location: ReadingLocation): String = json.encodeToString(location)

    fun locationFromJson(value: String): ReadingLocation = json.decodeFromString(value)

    fun pdfAnchorToJson(anchor: PdfAnchor): String = json.encodeToString(anchor)

    fun pdfAnchorFromJson(value: String): PdfAnchor = json.decodeFromString(value)

    fun reflowAnchorToJson(anchor: ReflowAnchor): String = json.encodeToString(anchor)

    fun reflowAnchorFromJson(value: String): ReflowAnchor = json.decodeFromString(value)

    fun formatOf(raw: String): BookFormat = runCatching { BookFormat.valueOf(raw) }.getOrDefault(BookFormat.PDF)
    fun statusOf(raw: String): BookStatus = runCatching { BookStatus.valueOf(raw) }.getOrDefault(BookStatus.NOT_STARTED)
    fun indexStateOf(raw: String): IndexState = runCatching { IndexState.valueOf(raw) }.getOrDefault(IndexState.PENDING)
    fun typeOf(raw: String): AnnotationType = runCatching { AnnotationType.valueOf(raw) }.getOrDefault(AnnotationType.HIGHLIGHT)
}

/**
 * The domain shape of a reminder row. Shared by [com.example.readflow.data.repository.ReminderRepository]
 * and the reminder worker so `ReminderEngine` decisions (RP-049) read one
 * canonical mapping instead of a field-by-field copy per layer.
 */
fun ReminderEntity.toDomain() = Reminder(
    id = id,
    goalId = goalId,
    bookId = bookId,
    timeMinutesOfDay = timeMinutesOfDay,
    daysMask = daysMask,
    everyNDays = everyNDays,
    enabled = enabled,
    preciseTime = preciseTime,
    snoozedUntil = snoozedUntil,
    skipDate = skipDate,
    lastFiredAt = lastFiredAt,
)

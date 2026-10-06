package com.example.readflow.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.model.IndexState
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WS-5.1: in-memory Room CRUD + flow coverage for books, positions,
 * annotations, sessions, goals, reminders, daily stats and collections.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DaoTest {

    private lateinit var db: ReadFlowDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun book(id: String, title: String = "T") = BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 10,
        totalWords = 100,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    @Test
    fun book_crud_and_flows() = runTest {
        db.bookDao().insert(book("b1", "Alpha"))
        db.bookDao().insert(book("b2", "Beta"))

        val all = db.bookDao().observeAll().first()
        assertEquals(2, all.size)

        db.bookDao().markOpened("b1", openedAt = 99L)
        val opened = db.bookDao().getById("b1")!!
        assertEquals(99L, opened.lastOpenedAt)
        assertEquals("READING", opened.status)

        db.bookDao().setFavorite("b2", true)
        assertTrue(db.bookDao().getById("b2")!!.favorite)

        db.bookDao().updateIndex("b1", totalPages = 20, totalWords = 200, state = IndexState.READY.name)
        assertEquals(20, db.bookDao().getById("b1")!!.totalPages)

        db.bookDao().setCover("b1", "/cover.png")
        assertEquals("/cover.png", db.bookDao().getById("b1")!!.coverPath)

        db.bookDao().deleteById("b1")
        assertNull(db.bookDao().getById("b1"))
        assertEquals(1, db.backupDao().allBooks().size)
    }

    @Test
    fun book_hash_dedupe_query() = runTest {
        db.bookDao().insert(book("b1"))
        assertEquals("b1", db.bookDao().getByHash("hash-b1")?.id)
        assertNull(db.bookDao().getByHash("nope"))
    }

    @Test
    fun position_upsert_and_observe() = runTest {
        db.bookDao().insert(book("b1"))
        db.readingPositionDao().upsert(
            ReadingPositionEntity("b1", locationJson = "{}", currentPage = 3, fraction = 0.3f, furthestPage = 3, updatedAt = 1L),
        )
        // Upsert again — primary key replaces, furthest stays max via repo logic.
        db.readingPositionDao().upsert(
            ReadingPositionEntity("b1", locationJson = "{}", currentPage = 2, fraction = 0.2f, furthestPage = 2, updatedAt = 2L),
        )
        assertEquals(2, db.readingPositionDao().get("b1")!!.currentPage)
        assertEquals(1, db.readingPositionDao().observeProgress().first().size)
    }

    @Test
    fun annotation_soft_delete_undo_and_purge() = runTest {
        db.bookDao().insert(book("b1"))
        val annotation = AnnotationEntity(
            id = "a1",
            bookId = "b1",
            type = "HIGHLIGHT",
            anchorJson = "{}",
            sortKey = 1.0,
            quote = "quote",
            noteText = null,
            color = 0,
            mediaPath = null,
            label = null,
            createdAt = 1L,
            updatedAt = 1L,
            deletedAt = null,
        )
        db.annotationDao().insert(annotation)
        assertEquals(1, db.annotationDao().observeForBook("b1", null).first().size)

        db.annotationDao().softDelete("a1", deletedAt = 10L)
        assertTrue(db.annotationDao().observeForBook("b1", null).first().isEmpty())
        assertEquals(1, db.annotationDao().expiredSoftDeleted(cutoff = 20L).size)

        db.annotationDao().undoDelete("a1", now = 11L)
        assertEquals(1, db.annotationDao().observeForBook("b1", null).first().size)

        db.annotationDao().purge("a1")
        assertNull(db.annotationDao().getById("a1"))
    }

    @Test
    fun annotation_search_and_counts() = runTest {
        db.bookDao().insert(book("b1"))
        db.annotationDao().insert(
            AnnotationEntity(
                id = "a1",
                bookId = "b1",
                type = "HIGHLIGHT",
                anchorJson = "{}",
                sortKey = 1.0,
                quote = "the quick brown fox",
                noteText = null,
                color = 0,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
            ),
        )
        db.annotationDao().insert(
            AnnotationEntity(
                id = "a2",
                bookId = "b1",
                type = "NOTE",
                anchorJson = "{}",
                sortKey = 2.0,
                quote = null,
                noteText = "remember this",
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 2L,
                updatedAt = 2L,
                deletedAt = null,
            ),
        )
        val counts = db.annotationDao().observeCounts("b1").first()
        assertEquals(2, counts.size)
    }

    @Test
    fun session_insert_and_observe() = runTest {
        db.sessionDao().insert(
            SessionEntity(
                id = UUID.randomUUID().toString(),
                bookId = "b1",
                startedAt = 1L,
                activeMs = 60_000L,
                pagesAdvanced = 10,
                uniquePagesRead = 8,
                wordsRead = 0,
                mode = "PAGE",
                localDate = "2026-09-25",
                zoneId = "Europe/London",
                avgWpm = null,
            ),
        )
        assertEquals(1, db.sessionDao().observeForBook("b1").first().size)
        assertEquals(1, db.sessionDao().observeForDate("2026-09-25").first().size)
        assertEquals(1, db.sessionDao().observeRecent(5).first().size)
    }

    /** RP-193: per-book aggregation feeding the F10 dashboard. */
    @Test
    fun observeBookTotals_aggregatesPerBook_timePagesWordsSessionsAndAvgWpm() = runTest {
        fun session(id: String, bookId: String, activeMs: Long, pages: Int, words: Int, wpm: Int?) =
            SessionEntity(
                id = id,
                bookId = bookId,
                startedAt = 1L,
                activeMs = activeMs,
                pagesAdvanced = pages + 2,
                uniquePagesRead = pages,
                wordsRead = words,
                mode = "PAGE",
                localDate = "2026-09-25",
                zoneId = "Europe/London",
                avgWpm = wpm,
            )
        db.sessionDao().insert(session("s1", "b1", 10 * 60_000L, pages = 5, words = 500, wpm = 200))
        db.sessionDao().insert(session("s2", "b1", 5 * 60_000L, pages = 3, words = 300, wpm = 300))
        db.sessionDao().insert(session("s3", "b2", 2 * 60_000L, pages = 1, words = 100, wpm = null))

        val totals = db.sessionDao().observeBookTotals().first().associateBy { it.bookId }
        assertEquals(2, totals.size)
        assertEquals(2, totals.getValue("b1").sessions)
        assertEquals(15 * 60_000L, totals.getValue("b1").activeMs)
        assertEquals(8, totals.getValue("b1").pages)
        assertEquals(800, totals.getValue("b1").words)
        assertEquals(250, totals.getValue("b1").avgWpm)
        assertEquals(1, totals.getValue("b2").sessions)
        assertNull("no recorded speed → null, not 0", totals.getValue("b2").avgWpm)
    }

    @Test
    fun goal_upsert_and_status() = runTest {
        val goal = GoalEntity(
            id = "g1",
            bookId = "b1",
            startDate = "2026-09-25",
            targetDate = null,
            targetDays = 10,
            readingDaysMask = 127,
            startPage = 1,
            minutesPerDay = 30,
            status = "ACTIVE",
            createdAt = 1L,
        )
        db.goalDao().upsert(goal)
        assertEquals("g1", db.goalDao().observeActiveForBook("b1").first()!!.id)
        db.goalDao().setStatus("g1", "DONE")
        assertNull(db.goalDao().observeActiveForBook("b1").first())
        assertEquals("DONE", db.goalDao().getById("g1")!!.status)
    }

    @Test
    fun reminder_crud_and_snooze() = runTest {
        val reminder = ReminderEntity(
            id = "r1",
            goalId = null,
            bookId = "b1",
            timeMinutesOfDay = 9 * 60,
            daysMask = 127,
            everyNDays = null,
            enabled = true,
            preciseTime = false,
            snoozedUntil = null,
            skipDate = null,
            lastFiredAt = null,
        )
        db.reminderDao().upsert(reminder)
        assertEquals(1, db.reminderDao().enabledOnce().size)
        db.reminderDao().snooze("r1", until = 123L)
        assertEquals(123L, db.reminderDao().getById("r1")!!.snoozedUntil)
        db.reminderDao().markFired("r1", firedAt = 456L)
        assertEquals(456L, db.reminderDao().getById("r1")!!.lastFiredAt)
        db.reminderDao().delete("r1")
        assertNull(db.reminderDao().getById("r1"))
    }

    @Test
    fun daily_stat_upsert() = runTest {
        db.dailyStatDao().upsert(
            DailyStatEntity("2026-09-25", activeMs = 1_000L, pages = 5, words = 0, sessions = 1, goalMet = true),
        )
        val stat = db.dailyStatDao().getOnce("2026-09-25")!!
        assertEquals(1_000L, stat.activeMs)
        assertTrue(stat.goalMet)
        db.dailyStatDao().upsert(stat.copy(pages = 9))
        assertEquals(9, db.dailyStatDao().getOnce("2026-09-25")!!.pages)
        assertEquals(1, db.dailyStatDao().observeFrom("2026-09-01").first().size)
    }

    @Test
    fun collection_add_remove_books() = runTest {
        db.bookDao().insert(book("b1"))
        db.collectionDao().insert(CollectionEntity(id = "c1", name = "Summer", createdAt = 1L, sortKey = 0))
        db.collectionDao().addBook(CollectionBookCrossRef(collectionId = "c1", bookId = "b1", addedAt = 1L))
        // IGNORE conflict: adding the same ref twice must not duplicate.
        db.collectionDao().addBook(CollectionBookCrossRef(collectionId = "c1", bookId = "b1", addedAt = 2L))
        assertEquals(listOf("b1"), db.collectionDao().observeBookIds("c1").first())
        db.collectionDao().removeBook("c1", "b1")
        assertTrue(db.collectionDao().observeBookIds("c1").first().isEmpty())
        db.collectionDao().delete("c1")
    }

    @Test
    fun collection_delete_removesJunctionRows() = runTest {
        db.bookDao().insert(book("b1"))
        db.collectionDao().insert(CollectionEntity(id = "c1", name = "Summer", createdAt = 1L, sortKey = 0))
        db.collectionDao().addBook(CollectionBookCrossRef(collectionId = "c1", bookId = "b1", addedAt = 1L))

        db.collectionDao().delete("c1")

        assertTrue("collection row gone", db.collectionDao().observeAll().first().isEmpty())
        assertTrue(
            "junction rows must not be orphaned (RP-016)",
            db.backupDao().allCollectionBooks().isEmpty(),
        )
    }

    @Test
    fun book_index_progress_columns() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().setIndexProgress("b1", position = 2, total = 5)
        val updated = db.bookDao().getById("b1")!!
        assertEquals(2, updated.indexProgress)
        assertEquals(5, updated.indexProgressTotal)
        assertFalse(updated.indexState == IndexState.PENDING.name)
    }

    @Test
    fun update_index_clears_inline_progress() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().setIndexProgress("b1", position = 1, total = 4)
        db.bookDao().updateIndex("b1", totalPages = 20, totalWords = 200, state = IndexState.READY.name)
        val after = db.bookDao().getById("b1")!!
        assertNull(after.indexProgress)
        assertNull(after.indexProgressTotal)
        assertEquals(20, after.totalPages)
        assertEquals(200, after.totalWords)
    }

    @Test
    fun clear_stale_index_progress_sweeps_every_book() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().insert(book("b2"))
        db.bookDao().setIndexProgress("b1", position = 1, total = 2)
        db.bookDao().setIndexProgress("b2", position = 2, total = 2)
        db.bookDao().clearStaleIndexProgress()
        val swept = listOf(db.bookDao().getById("b1")!!, db.bookDao().getById("b2")!!)
        assertTrue(swept.all { it.indexProgress == null && it.indexProgressTotal == null })
    }

    @Test
    fun coverless_lists_only_books_without_a_thumbnail() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().insert(book("b2").copy(coverPath = "/thumbs/b2.png"))
        assertEquals(listOf("b1"), db.bookDao().coverless().map { it.id })
        db.bookDao().setCover("b1", "/thumbs/b1.png")
        assertTrue(db.bookDao().coverless().isEmpty())
    }

    @Test
    fun update_status_overwrites_any_previous_state() = runTest {
        // Issue #11 regression: the COMPLETED transition writes through here.
        db.bookDao().insert(book("b1"))
        db.bookDao().updateStatus("b1", "READING")
        assertEquals("READING", db.bookDao().getById("b1")!!.status)
        db.bookDao().updateStatus("b1", "COMPLETED")
        assertEquals("COMPLETED", db.bookDao().getById("b1")!!.status)
    }

    @Test
    fun markOpened_does_not_downgrade_completed() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().updateStatus("b1", "COMPLETED")
        db.bookDao().markOpened("b1", openedAt = 99L)
        // Re-opening a finished book must not flip it back to READING.
        assertEquals("COMPLETED", db.bookDao().getById("b1")!!.status)
    }

    // ---- F1.6 (Wave C): soft delete / undo / purge ---------------------------

    @Test
    fun book_soft_delete_restore_and_expiry() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().softDelete("b1", deletedAt = 100L, purgeNotes = true)

        // Removed books never surface in the library flow.
        assertTrue(db.bookDao().observeAll().first().isEmpty())
        assertEquals(100L, db.bookDao().getById("b1")!!.deletedAt)
        assertTrue(db.bookDao().expiredSoftDeleted(cutoff = 200L).map { it.id } == listOf("b1"))

        // Undo restores the exact row.
        db.bookDao().restore("b1")
        assertEquals(1, db.bookDao().observeAll().first().size)
        assertNull(db.bookDao().getById("b1")!!.deletedAt)
    }

    @Test
    fun book_soft_delete_hides_from_search_indexing_and_covers() = runTest {
        db.bookDao().insert(book("b1", "Alpha"))
        db.bookDao().softDelete("b1", deletedAt = 1L, purgeNotes = false)

        assertTrue(db.bookDao().search("Alpha").first().isEmpty())
        // A removed PENDING book must never be re-indexed or re-covered.
        db.bookDao().updateIndex("b1", totalPages = null, totalWords = null, state = IndexState.PENDING.name)
        assertTrue(db.bookDao().pendingIndex().isEmpty())
        assertTrue(db.bookDao().coverless().isEmpty())
    }

    @Test
    fun book_soft_delete_is_one_way_until_restore() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().softDelete("b1", deletedAt = 10L, purgeNotes = true)
        // Double-delete must not overwrite the original marker.
        db.bookDao().softDelete("b1", deletedAt = 99L, purgeNotes = false)
        assertEquals(10L, db.bookDao().getById("b1")!!.deletedAt)
    }

    // ---- RP-024: deletedAt indices + projected progress ----------------------

    @Test
    fun deletedAt_softDeleteColumns_areIndexed() {
        val names = mutableListOf<String>()
        db.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE '%deletedAt'")
            .use { c -> while (c.moveToNext()) names += c.getString(0) }
        assertTrue("books.deletedAt index missing (RP-024): $names", names.contains("index_books_deletedAt"))
        assertTrue("annotations.deletedAt index missing (RP-024): $names", names.contains("index_annotations_deletedAt"))
    }

    @Test
    fun observeProgress_carriesOnlyProgressColumns_neverLocationJson() = runTest {
        db.readingPositionDao().upsert(
            ReadingPositionEntity(
                bookId = "b1",
                locationJson = "{\"anchor\":\"a-long-blob\"}",
                currentPage = 7,
                fraction = 0.25f,
                furthestPage = 7,
                updatedAt = 1L,
            ),
        )

        val rows = db.readingPositionDao().observeProgress().first()

        assertEquals(1, rows.size)
        assertEquals("b1", rows[0].bookId)
        assertEquals(7, rows[0].currentPage)
        assertEquals(0.25f, rows[0].fraction, 0f)
    }

    // ---- RP-169: locale-aware SQL ordering ---------------------------------

    @Test
    fun search_orders_titles_with_the_localized_collation() = runTest {
        db.bookDao().insert(book("b1", "Zulu"))
        db.bookDao().insert(book("b2", "Áztex"))
        val hits = db.bookDao().search("z").first()
        assertEquals(listOf("Áztex", "Zulu"), hits.map { it.title })
    }

    @Test
    fun collection_names_tie_break_with_the_localized_collation() = runTest {
        db.collectionDao().insert(CollectionEntity(id = "c1", name = "Zulu club", createdAt = 1L, sortKey = 0))
        db.collectionDao().insert(CollectionEntity(id = "c2", name = "Áztex club", createdAt = 2L, sortKey = 0))
        val names = db.collectionDao().observeAll().first().map { it.name }
        assertEquals(listOf("Áztex club", "Zulu club"), names)
    }
}

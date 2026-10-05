package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.BookStatus
import com.example.readflow.model.IndexState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-130 (F6): the manual "mark as finished / unread" writer, and how it
 * interacts with the savePosition choke point — manual COMPLETED is never
 * downgraded, while a genuinely completed position overrides a manual reset.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookStatusTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var repository: BookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BookRepository(
            bookDao = db.bookDao(),
            positionDao = db.readingPositionDao(),
            annotationDao = db.annotationDao(),
            sessionDao = db.sessionDao(),
            collectionDao = db.collectionDao(),
            database = db,
            fileStore = com.example.readflow.data.files.FileStore(context),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun book(id: String) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = "Book $id",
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
    fun setStatus_marksFinished_thenBackToUnread() = runTest {
        repository.insert(book("a"))
        repository.setStatus("a", BookStatus.COMPLETED)
        assertEquals("COMPLETED", db.bookDao().getById("a")?.status)
        assertEquals(BookStatus.COMPLETED, repository.get("a")?.status)

        repository.setStatus("a", BookStatus.NOT_STARTED)
        assertEquals("NOT_STARTED", db.bookDao().getById("a")?.status)
        assertEquals(BookStatus.NOT_STARTED, repository.get("a")?.status)
    }

    @Test
    fun manualCompleted_survivesTheNextOrdinarySavePosition() = runTest {
        repository.insert(book("b"))
        repository.setStatus("b", BookStatus.COMPLETED)

        repository.savePosition(
            bookId = "b",
            location = LocationJson("""{"page":2}"""),
            currentPage = 3,
            fraction = 0.3f,
            furthestPage = 3,
            now = 10L,
        )

        assertEquals(
            "a manual finish is never downgraded by an ordinary position",
            "COMPLETED",
            db.bookDao().getById("b")?.status,
        )
    }

    @Test
    fun completedProgress_overridesAManualReset() = runTest {
        repository.insert(book("c"))
        repository.setStatus("c", BookStatus.NOT_STARTED)

        repository.savePosition(
            bookId = "c",
            location = LocationJson("""{"page":9}"""),
            currentPage = 10,
            fraction = 1f,
            furthestPage = 10,
            now = 20L,
        )

        assertEquals(
            "progress truth wins: the real last page completes the book again",
            "COMPLETED",
            db.bookDao().getById("c")?.status,
        )
    }
}

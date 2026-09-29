package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.IndexState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
 * Wave C: collection CRUD + membership, soft-delete purge honouring the notes
 * choice, and cover clearing — against in-memory Room.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookRepositoryCollectionsTest {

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
    fun collection_create_listAndRejectDuplicateNames() = runTest {
        val created = repository.createCollection("Summer")
        assertNotNull(created)

        // Case-insensitive duplicate names are rejected.
        assertNull(repository.createCollection("summer"))

        assertEquals(listOf("Summer"), repository.observeCollections().first().map { it.name })
    }

    @Test
    fun collection_create_rejectsBlankNames() = runTest {
        assertNull(repository.createCollection("   "))
        assertTrue(repository.observeCollections().first().isEmpty())
    }

    @Test
    fun collection_membership_addRemove_toggle() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().insert(book("b2"))
        val collection = repository.createCollection("Road trips")!!

        repository.addBookToCollection(collection.id, "b1")
        assertEquals(listOf("b1"), repository.observeBookIdsOfCollection(collection.id).first())

        val members = repository.observeBooksOfCollection(collection.id).first()
        assertEquals(listOf("b1"), members.map { it.id })

        repository.removeBookFromCollection(collection.id, "b1")
        assertTrue(repository.observeBookIdsOfCollection(collection.id).first().isEmpty())
    }

    @Test
    fun collection_delete_removesGroupButNotBooks() = runTest {
        db.bookDao().insert(book("b1"))
        val collection = repository.createCollection("C")!!
        repository.addBookToCollection(collection.id, "b1")

        repository.deleteCollection(collection.id)

        assertTrue(repository.observeCollections().first().isEmpty())
        assertEquals(1, repository.observeLibrary().first().size)
    }

    @Test
    fun removedBook_isHidden_thenRestored_thenPurged() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().insert(book("b2"))

        repository.removeBook("b1", deleteNotes = false, now = 1_000L)
        assertEquals(listOf("b2"), repository.observeLibrary().first().map { it.id })
        assertTrue(repository.isSoftDeleted("b1"))

        repository.restoreBook("b1")
        assertFalse(repository.isSoftDeleted("b1"))
        assertEquals(2, repository.observeLibrary().first().size)

        // Removal again + expiry purges physically, honouring purgeNotes=false.
        repository.removeBook("b1", deleteNotes = false, now = 2_000L)
        repository.purgeExpiredBooks(olderThan = 3_000L)
        assertNull(db.bookDao().getById("b1"))
        assertEquals(listOf("b2"), repository.observeLibrary().first().map { it.id })
    }

    @Test
    fun purge_beforeWindow_deletesNothing() = runTest {
        db.bookDao().insert(book("b1"))
        repository.removeBook("b1", deleteNotes = true, now = 10_000L)
        repository.purgeExpiredBooks(olderThan = 5_000L)
        assertNotNull(db.bookDao().getById("b1"))
    }

    @Test
    fun clearCover_removesThumbnailPath_soPassRegenerates() = runTest {
        db.bookDao().insert(book("b1"))
        db.bookDao().setCover("b1", "/thumbs/b1.png")
        repository.clearCover("b1")
        assertNull(db.bookDao().getById("b1")!!.coverPath)
    }
}

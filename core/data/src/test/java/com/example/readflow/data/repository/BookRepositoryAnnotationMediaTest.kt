package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.IndexState
import com.example.readflow.model.NormRect
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F14.1 / ADR-013: full book removal owns nested object media without ever
 * deleting a file still referenced by another annotation row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookRepositoryAnnotationMediaTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var repository: BookRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fileStore = FileStore(context)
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
            fileStore = fileStore,
        )
    }

    @After
    fun tearDown() {
        db.close()
        fileStore.annotationsDir.deleteRecursively()
    }

    @Test
    fun `remove book deletes owned nested and legacy media after rows commit`() = runTest {
        val bookId = "book-delete"
        db.bookDao().insert(book(bookId))
        val nestedRef = "$bookId/group-1/image.webp"
        val nested = ownedFile(nestedRef)
        val legacy = ownedFile("$bookId/legacy.png")
        db.annotationDao().insert(
            objectAnnotation(
                id = "object",
                bookId = bookId,
                mediaRef = nestedRef,
            ),
        )
        db.annotationDao().insert(
            annotation(
                id = "legacy",
                bookId = bookId,
                mediaPath = legacy.absolutePath,
            ),
        )

        repository.removeBookCompletely(
            id = bookId,
            deleteNotes = true,
            storedPath = null,
            coverPath = null,
            readablePath = null,
        )

        assertFalse("nested object media deleted", nested.exists())
        assertFalse("legacy annotation media deleted", legacy.exists())
        assertTrue("annotation rows removed", db.annotationDao().forBook(bookId).isEmpty())
    }

    @Test
    fun `shared media survives until its final owning annotation is removed`() = runTest {
        val firstBook = "book-first"
        val secondBook = "book-second"
        db.bookDao().insert(book(firstBook))
        db.bookDao().insert(book(secondBook))
        val ref = "shared/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(objectAnnotation("first", firstBook, ref))
        db.annotationDao().insert(objectAnnotation("second", secondBook, ref))

        repository.removeBookCompletely(firstBook, true, null, null, null)

        assertTrue("shared media remains after first owner is removed", media.exists())

        repository.removeBookCompletely(secondBook, true, null, null, null)

        assertFalse("shared media removed with final owner", media.exists())
    }

    @Test
    fun `media owned by an unknown future payload survives book removal`() = runTest {
        val removedBook = "book-removed"
        val retainedBook = "book-retained"
        db.bookDao().insert(book(removedBook))
        db.bookDao().insert(book(retainedBook))
        val ref = "shared/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(objectAnnotation("removed", removedBook, ref))
        db.annotationDao().insert(unsupportedObjectAnnotation("future", retainedBook, ref))

        repository.removeBookCompletely(removedBook, true, null, null, null)

        assertTrue(
            "unknown future ownership prevents destructive media cleanup",
            media.exists(),
        )
    }

    @Test
    fun `keep notes leaves annotation media untouched`() = runTest {
        val bookId = "book-keep-notes"
        db.bookDao().insert(book(bookId))
        val ref = "$bookId/group-1/image.webp"
        val media = ownedFile(ref)
        db.annotationDao().insert(objectAnnotation("object", bookId, ref))

        repository.removeBookCompletely(bookId, false, null, null, null)

        assertTrue("kept-note media remains", media.exists())
        assertEquals(1, db.annotationDao().forBook(bookId).size)
    }

    private fun ownedFile(relativePath: String): File =
        fileStore.annotationsDir.resolve(relativePath).apply {
            parentFile?.mkdirs()
            writeText("media")
        }

    private fun book(id: String) = BookEntity(
        id = id,
        title = "Book $id",
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/books/$id.pdf",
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

    private fun annotation(
        id: String,
        bookId: String,
        mediaPath: String?,
    ) = AnnotationEntity(
        id = id,
        bookId = bookId,
        type = "IMAGE",
        anchorJson = "{}",
        sortKey = 1.0,
        quote = null,
        noteText = null,
        color = null,
        mediaPath = mediaPath,
        label = null,
        createdAt = 1L,
        updatedAt = 1L,
        deletedAt = null,
    )

    private fun unsupportedObjectAnnotation(
        id: String,
        bookId: String,
        mediaRef: String,
    ): AnnotationEntity = annotation(
        id = id,
        bookId = bookId,
        mediaPath = null,
    ).copy(
        type = "OBJECT",
        objectPayloadJson = """{"schemaVersion":99,"objects":[{"mediaRef":"$mediaRef"}]}""",
    )

    private fun objectAnnotation(
        id: String,
        bookId: String,
        mediaRef: String,
    ): AnnotationEntity {
        val payload = AnnotationObjectCodec.encode(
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
        return annotation(id, bookId, mediaPath = null).copy(
            type = "OBJECT",
            objectPayloadJson = payload,
        )
    }
}

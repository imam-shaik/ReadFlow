package com.example.readflow.data.importer

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookDao
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.SettingsRepository
import java.io.ByteArrayInputStream
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * RP-002: a failed import must never leave a stored file behind (F1.2 AC).
 *
 * Covers the three failure surfaces after the app-private copy exists:
 * unsupported content (sniff), a row-insert crash (kill-mid-import analog),
 * and the duplicate re-import path that must keep exactly one file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookImporterTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var context: Context
    private lateinit var fileStore: FileStore
    private lateinit var settings: SettingsRepository

    private var uriSeq = 0

    private val pdfBytes = "%PDF-1.7 content".toByteArray()

    /** Insert failure analog: DB row write dies after the file is already stored. */
    private class ExplodingBookDao(private val delegate: BookDao) : BookDao by delegate {
        override suspend fun insert(book: BookEntity): Unit = error("db is gone")
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fileStore = FileStore(context)
        settings = SettingsRepository(context)
    }

    @After
    fun tearDown() {
        db.close()
        fileStore.booksDir.deleteRecursively()
    }

    private fun importer(bookDao: BookDao = db.bookDao()) =
        BookImporter(context, fileStore, bookDao, settings)

    private fun uriWith(bytes: ByteArray): Uri {
        val uri = Uri.parse("content://readflow.test/doc/${uriSeq++}")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return uri
    }

    private fun storedFiles() = fileStore.booksDir.listFiles()?.toList().orEmpty()

    @Test
    fun import_storesSniffedCopy_andInsertsRow() = runTest {
        val result = importer().import(uriWith(pdfBytes))

        assertTrue(result.isSuccess)
        val outcome = result.getOrThrow()
        assertTrue(outcome is BookImporter.ImportOutcome.Imported)
        val bookId = (outcome as BookImporter.ImportOutcome.Imported).bookId
        val row = db.bookDao().getById(bookId)!!
        val files = storedFiles()
        assertEquals(1, files.size)
        assertEquals(row.storedPath, files[0].absolutePath)
        assertTrue(files[0].exists())
    }

    @Test
    fun import_unsupportedContent_leavesNoStoredFile() = runTest {
        val result = importer().import(uriWith("plain text, not a document".toByteArray()))

        assertTrue(result.isFailure)
        assertEquals("sniff failure must not orphan the stored copy", 0, storedFiles().size)
    }

    @Test
    fun import_rowInsertFailure_leavesNoStoredFile() = runTest {
        val result = importer(ExplodingBookDao(db.bookDao())).import(uriWith(pdfBytes))

        assertTrue(result.isFailure)
        assertEquals("insert failure must not orphan the stored copy", 0, storedFiles().size)
    }

    @Test
    fun reimport_sameContent_keepsSingleFile_andReportsDuplicate() = runTest {
        importer().import(uriWith(pdfBytes)).getOrThrow()

        val second = importer().import(uriWith(pdfBytes))

        assertTrue(second.getOrThrow() is BookImporter.ImportOutcome.Duplicate)
        assertEquals(1, storedFiles().size)
    }
}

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
import java.io.IOException
import java.io.InputStream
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
import org.robolectric.fakes.RoboCursor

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

    /** Survives the `.use {}` in queryDisplayName so querySize sees the same cursor. */
    private class StubCursor(columns: List<String>, rows: Array<Array<Any>>) : RoboCursor() {
        init {
            setColumnNames(columns)
            setResults(rows)
        }

        override fun close() {}
    }

    /** Counts how much of the source the importer actually streamed. */
    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var bytesRead = 0
            private set

        override fun read(): Int = delegate.read().also { if (it >= 0) bytesRead++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            delegate.read(b, off, len).also { if (it > 0) bytesRead += it }
    }

    /**
     * A source that keeps producing bytes until [capBeyond], then dies — a huge
     * stream. A copy that stops at the byte cap never touches the dead zone;
     * one that streams everything hits the failure (RP-003 incrementality).
     */
    private fun endlessStream(capBeyond: Int): InputStream = object : InputStream() {
        private var produced = 0

        override fun read(): Int {
            if (produced >= capBeyond) throw IOException("streamed past the cap")
            produced++
            return 'x'.code
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (produced >= capBeyond) throw IOException("streamed past the cap")
            val n = minOf(len, capBeyond - produced)
            b.fill('x'.code.toByte(), off, off + n)
            produced += n
            return n
        }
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

    @Test
    fun import_enforcesCap_whenProviderReportsNoSize() = runTest {
        settings.setImportMaxBytes(SMALL_CAP_BYTES)

        val result = importer().import(uriWith(ByteArray(4096) { 'x'.code.toByte() }))

        assertTrue("oversize import must fail without a provider size", result.isFailure)
        assertTrue(result.exceptionOrNull() is com.example.readflow.model.AppError.TooLarge)
        assertEquals(0, storedFiles().size)
    }

    @Test
    fun import_stopsStreaming_atTheCap() = runTest {
        settings.setImportMaxBytes(SMALL_CAP_BYTES)
        val uri = Uri.parse("content://readflow.test/doc/${uriSeq++}")
        shadowOf(context.contentResolver).registerInputStream(uri, endlessStream(capBeyond = 100))

        val result = importer().import(uri)

        assertTrue(
            "must abort mid-stream at the cap (got ${result.exceptionOrNull()})",
            result.exceptionOrNull() is com.example.readflow.model.AppError.TooLarge,
        )
        assertEquals(0, storedFiles().size)
    }

    @Test
    fun import_failsFast_whenProviderReportsOversizeSize() = runTest {
        settings.setImportMaxBytes(SMALL_CAP_BYTES)
        val uri = Uri.parse("content://readflow.test/doc/${uriSeq++}")
        val counting = CountingInputStream(ByteArrayInputStream(pdfBytes))
        shadowOf(context.contentResolver).registerInputStream(uri, counting)
        shadowOf(context.contentResolver).setCursor(
            uri,
            StubCursor(
                listOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                arrayOf(arrayOf<Any>("huge.pdf", 2_000_000_000L)),
            ),
        )

        val result = importer().import(uri)

        assertTrue(result.exceptionOrNull() is com.example.readflow.model.AppError.TooLarge)
        assertEquals("must fail before streaming anything", 0, counting.bytesRead)
        assertEquals(0, storedFiles().size)
    }

    @Test
    fun import_restoresDefaultCapBehaviour_forSmallFiles() = runTest {
        settings.setImportMaxBytes(SMALL_CAP_BYTES)

        val result = importer().import(uriWith(pdfBytes))

        assertTrue("a file under the cap still imports", result.isSuccess)
        assertEquals(1, storedFiles().size)
    }

    private companion object {
        /** Cap used by the RP-003 tests; small enough to cross with in-memory streams. */
        const val SMALL_CAP_BYTES = 64L
    }
}

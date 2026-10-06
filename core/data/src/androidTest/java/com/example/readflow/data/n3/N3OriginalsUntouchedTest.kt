package com.example.readflow.data.n3

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.model.AnnotationType
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * RP-178 (N3 AC — BUILD_PLAN non-negotiable N3 + F1.6 AC): the user's
 * original picked file must survive the whole pipeline with its SHA-256
 * and existence unchanged — import (streamed app-private copy), annotate
 * (DB sidecar), export (new file), annotation delete, and book removal
 * (app-private copy + rows). Instrumented on the RP-004 harness (Dep 004):
 * compiled here, executed on a device/emulator or CI runner.
 */
@RunWith(AndroidJUnit4::class)
class N3OriginalsUntouchedTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var fileStore: FileStore
    private lateinit var importer: BookImporter
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var pdfExporter: AnnotationPdfExporter
    private lateinit var original: File
    private lateinit var originalHash: String

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        // Wipe a previous run's app-private rows/files so assertions are fresh.
        context.deleteDatabase(DB_NAME)
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java).build()
        fileStore = FileStore(context)
        val settings = SettingsRepository(context)
        importer = BookImporter(context, fileStore, db.bookDao(), settings)
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            fileStore,
        )
        annotationRepository = AnnotationRepository(db.annotationDao())
        pdfExporter = AnnotationPdfExporter()

        // The "user original": a tiny PDF outside app-private filesDir —
        // external files are the closest SAF stand-in the test host allows.
        val external = context.getExternalFilesDir(null) ?: context.cacheDir
        original = File(external, "n3-original.pdf")
        original.writeBytes(
            ("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n").toByteArray(Charsets.US_ASCII),
        )
        originalHash = fileStore.sha256Of(original)
    }

    @After
    fun tearDown() {
        db.close()
        original.delete()
        fileStore.booksDir.listFiles()?.forEach { it.delete() }
        fileStore.annotationsDir.listFiles()?.forEach { it.delete() }
    }

    @Test
    fun originalSurvivesImportAnnotateExportDeleteAndRemoval() = runBlocking {
        assertTrue(original.exists())

        // 1. Import streams an app-private copy; the original is only read.
        val outcome = importer.import(Uri.fromFile(original)).getOrThrow()
        val bookId = (outcome as BookImporter.ImportOutcome.Imported).bookId
        assertOriginalUntouched("after import")
        val entity = db.bookDao().getById(bookId)!!
        val storedCopy = File(entity.storedPath)
        assertTrue("app-private copy must exist after import", storedCopy.exists())
        assertEquals("stored copy hash matches the original (dedupe key)", originalHash, entity.sha256)
        assertFalse(
            "stored copy must live in app-private storage",
            storedCopy.canonicalPath.startsWith(original.canonicalPath),
        )

        // 2. Annotate — sidecar DB row only; no write touches the original.
        val annotation = annotationRepository.create(
            bookId = bookId,
            type = AnnotationType.HIGHLIGHT,
            anchorJson = """{"page":1,"rects":[]}""",
            sortKey = 1.0,
            quote = "a quotable passage",
        )
        assertOriginalUntouched("after annotate")

        // 3. Export writes a NEW pdf beside the originals dir, never over them.
        val exported = pdfExporter.export(
            items = listOf(annotation),
            bookTitle = "N3 Book",
            target = fileStore.annotationsDir.resolve("n3-export.pdf"),
        )
        assertTrue("export must produce a new file", exported.exists())
        assertTrue(
            "export must land in app-private annotations dir",
            exported.canonicalPath.startsWith(fileStore.annotationsDir.canonicalPath),
        )
        assertOriginalUntouched("after export")

        // 4. Delete the annotation — soft-delete of the sidecar row.
        annotationRepository.softDelete(annotation.id)
        assertOriginalUntouched("after annotation delete")

        // 5. Remove the book exactly as the UI does: soft-delete, then the
        //    purge path hard-deletes rows + app-private files (N3-guarded).
        bookRepository.removeBook(bookId, deleteNotes = true, now = 1_000L)
        bookRepository.purgeExpiredBooks(olderThan = 2_000L)
        assertFalse("app-private copy must be gone after purge", storedCopy.exists())
        assertOriginalUntouched("after book removal")
    }

    @Test
    fun reimportOfTheOriginal_isDuplicate_andOriginalUnchanged() = runBlocking {
        val first = importer.import(Uri.fromFile(original)).getOrThrow()
        assertTrue(first is BookImporter.ImportOutcome.Imported)
        assertOriginalUntouched("after first import")

        // Second pick of the same bytes hits the hash-dedupe path — which
        // READS the original again to hash it; it must still be untouched.
        val second = importer.import(Uri.fromFile(original)).getOrThrow()
        assertTrue(
            "same bytes must dedupe to Duplicate",
            second is BookImporter.ImportOutcome.Duplicate,
        )
        assertOriginalUntouched("after duplicate import")
    }

    private fun assertOriginalUntouched(step: String) {
        assertTrue("original must still exist $step", original.exists())
        assertEquals(
            "original SHA-256 must be unchanged $step",
            originalHash,
            fileStore.sha256Of(original),
        )
    }

    private companion object {
        const val DB_NAME = "n3-originals-test.db"
    }
}

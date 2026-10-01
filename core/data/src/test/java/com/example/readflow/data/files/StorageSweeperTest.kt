package com.example.readflow.data.files

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** RP-002: cold-start sweep clears crash leftovers without touching live files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageSweeperTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var fileStore: FileStore
    private lateinit var sweeper: StorageSweeper

    private val staleAgeMs = StorageSweeper.SWEEP_MIN_AGE_MS * 2

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fileStore = FileStore(context)
        sweeper = StorageSweeper(
            fileStore = fileStore,
            bookDao = db.bookDao(),
            appScope = CoroutineScope(Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        db.close()
        listOf(
            fileStore.booksDir,
            fileStore.thumbnailsDir,
            fileStore.annotationsDir,
            fileStore.convertedDir,
        ).forEach { it.deleteRecursively() }
    }

    private fun File.stampAge(ageMs: Long) {
        assertTrue(setLastModified(System.currentTimeMillis() - ageMs))
    }

    private fun bookRow(id: String, storedPath: String) = BookEntity(
        id = id,
        title = "T",
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = storedPath,
        readablePath = null,
        coverPath = null,
        totalPages = null,
        totalWords = null,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = "PENDING",
        indexProgress = null,
        indexProgressTotal = null,
    )

    @Test
    fun sweep_deletesStaleTempFiles_inEveryStoreDir() = runTest {
        val bookTmp = fileStore.booksDir.resolve("half.pdf${StorageSweeper.TMP_SUFFIX}").apply {
            writeText("partial")
            stampAge(staleAgeMs)
        }
        val thumbTmp = fileStore.thumbnailsDir.resolve("cover.png${StorageSweeper.TMP_SUFFIX}").apply {
            writeText("partial")
            stampAge(staleAgeMs)
        }

        sweeper.sweep()

        assertFalse("stale book temp must go", bookTmp.exists())
        assertFalse("stale thumbnail temp must go", thumbTmp.exists())
    }

    @Test
    fun sweep_keepsFreshTempFiles_inFlightImport() = runTest {
        val freshTmp = fileStore.booksDir.resolve("mid-copy.pdf${StorageSweeper.TMP_SUFFIX}").apply {
            writeText("partial")
        }

        sweeper.sweep()

        assertTrue("an in-flight import's temp must survive", freshTmp.exists())
    }

    @Test
    fun sweep_deletesStaleUnreferencedBook_butKeepsReferencedAndSoftDeleted() = runTest {
        val orphan = fileStore.bookFile("orphan", "epub").apply {
            writeText("crash leftover")
            stampAge(staleAgeMs)
        }
        val referenced = fileStore.bookFile("keep", "pdf").apply {
            writeText("owned")
            stampAge(staleAgeMs)
        }
        val softDeleted = fileStore.bookFile("undo-window", "docx").apply {
            writeText("awaiting purge")
            stampAge(staleAgeMs)
        }
        db.bookDao().insert(bookRow("keep", referenced.absolutePath))
        db.bookDao().insert(
            bookRow("undo-window", softDeleted.absolutePath).copy(deletedAt = 1L),
        )

        sweeper.sweep()

        assertFalse("unreferenced crash leftover must go", orphan.exists())
        assertTrue("referenced book must survive", referenced.exists())
        assertTrue("soft-deleted book keeps files through the Undo window", softDeleted.exists())
    }

    @Test
    fun sweep_keepsFreshUnreferencedBook_importJustCompleted() = runTest {
        val fresh = fileStore.bookFile("brand-new", "pdf").apply { writeText("just inserted") }

        sweeper.sweep()

        assertTrue("a just-imported file must survive until its row exists", fresh.exists())
    }
}

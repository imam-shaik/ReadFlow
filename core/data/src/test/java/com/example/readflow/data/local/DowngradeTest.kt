package com.example.readflow.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.di.DatabaseModule
import com.example.readflow.model.IndexState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-017: a downgrade (older app opening a newer DB) must REFUSE to open and
 * keep every row — the old `fallbackToDestructiveMigrationOnDowngrade()`
 * silently wiped all tables instead.
 *
 * The test drives the production provider ([DatabaseModule.provideDatabase])
 * so builder configuration can't drift from the real graph.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DowngradeTest {

    private lateinit var context: Context

    /** A schema version newer than anything this build knows — sentinel, not magic. */
    private val newerThanThisBuild = 99

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        deleteDatabaseFiles()
    }

    @After
    fun tearDown() {
        deleteDatabaseFiles()
    }

    private fun deleteDatabaseFiles() {
        val main = context.getDatabasePath(ReadFlowDatabase.NAME)
        listOfNotNull(main, main.resolveSibling(main.name + "-wal"), main.resolveSibling(main.name + "-shm"))
            .forEach { it.delete() }
    }

    /** Sets `PRAGMA user_version` on the production DB file (simulates a newer install). */
    private fun bumpOnDiskVersion() {
        val path = context.getDatabasePath(ReadFlowDatabase.NAME).absolutePath
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("PRAGMA user_version = $newerThanThisBuild")
        }
    }

    /** Raw read that bypasses Room — proves the bytes on disk are untouched. */
    private fun rawTitleOf(id: String): String? {
        val path = context.getDatabasePath(ReadFlowDatabase.NAME).absolutePath
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT title FROM books WHERE id = ?", arrayOf(id)).use { c ->
                return if (c.moveToFirst()) c.getString(0) else null
            }
        }
    }

    /** Raw `PRAGMA user_version` — locks SCHEMA_VERSION to @Database(version). */
    private fun rawUserVersion(): Int {
        val path = context.getDatabasePath(ReadFlowDatabase.NAME).absolutePath
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("PRAGMA user_version", null).use { c ->
                return if (c.moveToFirst()) c.getInt(0) else 0
            }
        }
    }

    private fun book(id: String) = BookEntity(
        id = id,
        title = "Survives downgrade",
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
    fun downgrade_refusesToOpen_andKeepsEveryRow() = runTest {
        // 1. Normal use at this build's schema: library with one book.
        val first = DatabaseModule.provideDatabase(context)
        first.bookDao().insert(book("b1"))
        first.close()
        assertEquals("seed present", "Survives downgrade", rawTitleOf("b1"))
        // SCHEMA_VERSION (RP-017 preflight) must track @Database(version).
        assertEquals(
            "SCHEMA_VERSION tracks @Database(version)",
            ReadFlowDatabase.SCHEMA_VERSION,
            rawUserVersion(),
        )

        // 2. A newer install bumped the on-disk schema version.
        bumpOnDiskVersion()

        // 3. This build opens it again — it MUST refuse, not wipe. The refusal
        // happens at provideDatabase (preflight), before Room touches the file.
        var reopened: ReadFlowDatabase? = null
        val failure = runCatching { reopened = DatabaseModule.provideDatabase(context) }
            .exceptionOrNull()
            ?: runCatching { reopened!!.bookDao().getById("b1") }
                .exceptionOrNull()
                .also { reopened?.close() }

        assertNotNull("opening a newer schema must fail instead of wiping", failure)
        assertTrue(
            "the refusal must carry a downgrade message, got: ${failure!!.message}",
            failure.message.orEmpty().contains("owngrade", ignoreCase = true),
        )
        assertTrue(
            "the message must promise data safety, got: ${failure.message}",
            failure.message.orEmpty().contains("has not been modified", ignoreCase = true),
        )

        // 4. Every row survived the refused open.
        assertEquals("book intact", "Survives downgrade", rawTitleOf("b1"))
    }
}

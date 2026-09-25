package com.example.readflow.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * WS-5.2 migration harness (instrumented — needs a device or emulator; the
 * current machine is disk-blocked for emulator images). Schema v1 is created
 * from the exported JSON, migrated with [ReadFlowDatabase.MIGRATION_1_2] and
 * validated against v2. Newer migrations slot in below as additional cases.
 */
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ReadFlowDatabase::class.java,
    )

    @Test
    fun migrate1To2_keepsBookRowsAndAddsIndexProgress() = runTest {
        val dbName = "migration-test.db"
        helper.createDatabase(dbName, 1).use { v1 ->
            v1.execSQL(
                """
                INSERT INTO books (
                    id, title, author, format, sha256, sizeBytes, storedPath, readablePath,
                    coverPath, totalPages, totalWords, status, favorite, importedAt,
                    lastOpenedAt, languageTag, indexState
                ) VALUES (
                    'b1', 'Old Title', NULL, 'PDF', 'hash-b1', 123, '/b1.pdf', NULL,
                    NULL, 42, 4200, 'READING', 0, 1000,
                    NULL, NULL, 'READY'
                )
                """.trimIndent(),
            )
        }
        val v2 = helper.runMigrationsAndValidate(dbName, 2, true, ReadFlowDatabase.MIGRATION_1_2)
        v2.query("SELECT id, title, totalPages, indexProgress, indexProgressTotal FROM books WHERE id = 'b1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("b1", c.getString(0))
            assertEquals("Old Title", c.getString(1))
            assertEquals(42, c.getInt(2))
            // New v2 columns default to NULL for pre-existing rows (no back-fill needed).
            assertTrue(c.isNull(3))
            assertTrue(c.isNull(4))
        }
    }
}

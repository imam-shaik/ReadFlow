package com.example.readflow.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * WS-5.2 migration harness (instrumented — device/emulator or CI). Every step
 * with data-side assertions (1→2, 2→3, 3→4, 5→6) plus the full 1→4 chain is
 * exercised against the exported schema JSONs;
 * [MigrationTestHelper.runMigrationsAndValidate] checks the migrated DDL
 * exactly, and each case asserts the data-side defaults the
 * `ALTER TABLE ... DEFAULT` clauses hand to pre-existing rows.
 */
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ReadFlowDatabase::class.java,
    )

    /** Wipes any previous run's file so CI re-runs start from a clean schema. */
    private fun freshDatabase(name: String, version: Int): SupportSQLiteDatabase {
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(name)
        return helper.createDatabase(name, version)
    }

    @Test
    fun migrate1To2_keepsBookRowsAndAddsIndexProgress() = runTest {
        val dbName = "migration-test-1-2.db"
        freshDatabase(dbName, 1).use { v1 ->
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

    @Test
    fun migrate2To3_keepsGoalRows_andDefaultsPauseColumns() = runTest {
        val dbName = "migration-test-2-3.db"
        freshDatabase(dbName, 2).use { v2 ->
            v2.execSQL(
                """
                INSERT INTO goals (
                    id, bookId, startDate, targetDate, targetDays, readingDaysMask,
                    startPage, minutesPerDay, status, createdAt
                ) VALUES (
                    'g1', 'b1', '2026-01-01', NULL, 10, 127,
                    0, 30, 'ACTIVE', 1000
                )
                """.trimIndent(),
            )
        }
        val v3 = helper.runMigrationsAndValidate(dbName, 3, true, ReadFlowDatabase.MIGRATION_2_3)
        v3.query("SELECT pausedAt, pausedDays FROM goals WHERE id = 'g1'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue("pausedAt defaults to NULL (active goal)", c.isNull(0))
            assertEquals("pausedDays defaults to 0", 0, c.getInt(1))
        }
    }

    @Test
    fun migrate3To4_keepsBookRows_andDefaultsSoftDeleteColumns() = runTest {
        val dbName = "migration-test-3-4.db"
        freshDatabase(dbName, 3).use { v3 ->
            v3.execSQL(
                """
                INSERT INTO books (
                    id, title, author, format, sha256, sizeBytes, storedPath, readablePath,
                    coverPath, totalPages, totalWords, status, favorite, importedAt,
                    lastOpenedAt, languageTag, indexState, indexProgress, indexProgressTotal
                ) VALUES (
                    'b3', 'v3 Book', NULL, 'PDF', 'hash-b3', 456, '/b3.pdf', NULL,
                    NULL, 10, 1000, 'READING', 0, 2000,
                    NULL, NULL, 'READY', 5, 99
                )
                """.trimIndent(),
            )
        }
        val v4 = helper.runMigrationsAndValidate(dbName, 4, true, ReadFlowDatabase.MIGRATION_3_4)
        v4.query("SELECT title, indexProgress, deletedAt, purgeNotes FROM books WHERE id = 'b3'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("v3 Book", c.getString(0))
            assertEquals(5, c.getInt(1))
            assertTrue("deletedAt defaults to NULL (live book)", c.isNull(2))
            assertEquals("purgeNotes defaults to true", 1, c.getInt(3))
        }
    }

    @Test
    fun migrate5To6_keepsGoalRows_andAddsTheSnapshotAsNull() = runTest {
        val dbName = "migration-test-5-6.db"
        freshDatabase(dbName, 5).use { v5 ->
            v5.execSQL(
                """
                INSERT INTO goals (
                    id, bookId, startDate, targetDate, targetDays, readingDaysMask,
                    startPage, minutesPerDay, status, createdAt, pausedAt, pausedDays
                ) VALUES (
                    'g1', 'b1', '2026-01-01', NULL, 10, 127,
                    0, 30, 'DONE', 1000, NULL, 2
                )
                """.trimIndent(),
            )
        }
        val v6 = helper.runMigrationsAndValidate(dbName, 6, true, ReadFlowDatabase.MIGRATION_5_6)
        v6.query(
            "SELECT status, pausedDays, completedDaysTaken, completedPagesRead, completedPausedDays " +
                "FROM goals WHERE id = 'g1'",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DONE", c.getString(0))
            assertEquals("pausedDays survives", 2, c.getInt(1))
            assertTrue(
                "no snapshot is invented for a goal that closed before this build (RP-197)",
                c.isNull(2),
            )
            assertTrue(c.isNull(3))
            assertTrue(c.isNull(4))
        }
    }

    @Test
    fun migrate6To7_preservesLegacyAnnotation_andAddsNullObjectPayload() = runTest {
        val dbName = "migration-test-6-7.db"
        val legacyAnchor = """{"page":2,"rects":[],"quote":null,"ink":[{"points":[{"x":0.1,"y":0.2}],"widthDp":4.0,"colorArgb":-16777216}]}"""
        freshDatabase(dbName, 6).use { v6 ->
            v6.execSQL(
                """
                INSERT INTO annotations (
                    id, bookId, type, anchorJson, sortKey, quote, noteText, color,
                    mediaPath, label, createdAt, updatedAt, deletedAt
                ) VALUES (
                    'a1', 'b1', 'IMAGE', '$legacyAnchor', 1.25, 'quoted', 'note', 123,
                    '/private/media.png', 'label', 100, 200, NULL
                )
                """.trimIndent(),
            )
        }

        val v7 = helper.runMigrationsAndValidate(dbName, 7, true, ReadFlowDatabase.MIGRATION_6_7)
        v7.query(
            "SELECT id, bookId, type, anchorJson, sortKey, quote, noteText, color, " +
                "mediaPath, label, createdAt, updatedAt, deletedAt, objectPayloadJson " +
                "FROM annotations WHERE id = 'a1'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("a1", cursor.getString(0))
            assertEquals("b1", cursor.getString(1))
            assertEquals("IMAGE", cursor.getString(2))
            assertEquals("legacy ink anchor is byte-for-byte unchanged", legacyAnchor, cursor.getString(3))
            assertEquals(1.25, cursor.getDouble(4), 0.0)
            assertEquals("quoted", cursor.getString(5))
            assertEquals("note", cursor.getString(6))
            assertEquals(123, cursor.getInt(7))
            assertEquals("/private/media.png", cursor.getString(8))
            assertEquals("label", cursor.getString(9))
            assertEquals(100, cursor.getLong(10))
            assertEquals(200, cursor.getLong(11))
            assertTrue("live annotation stays live", cursor.isNull(12))
            assertTrue("legacy row receives no invented payload", cursor.isNull(13))
        }
    }

    @Test
    fun migrate1To4_fullChain_keepsBooks_andAppliesEveryStep() = runTest {
        val dbName = "migration-test-1-4.db"
        freshDatabase(dbName, 1).use { v1 ->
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
        val v4 = helper.runMigrationsAndValidate(
            dbName,
            4,
            true,
            ReadFlowDatabase.MIGRATION_1_2,
            ReadFlowDatabase.MIGRATION_2_3,
            ReadFlowDatabase.MIGRATION_3_4,
        )
        v4.query(
            "SELECT title, totalPages, indexProgress, indexProgressTotal, deletedAt, purgeNotes " +
                "FROM books WHERE id = 'b1'",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Old Title", c.getString(0))
            assertEquals(42, c.getInt(1))
            assertTrue(c.isNull(2))
            assertTrue(c.isNull(3))
            assertTrue("v4 soft-delete column added as NULL", c.isNull(4))
            assertEquals(1, c.getInt(5))
        }
    }

    @Test
    fun migrate1To7_fullChain_preservesLegacyRows_andInkAnchor() = runTest {
        val dbName = "migration-test-1-7-full-chain.db"
        val legacyAnchor =
            """{"page":2,"rects":[],"quote":null,"ink":[{"points":[{"x":0.1,"y":0.2}],"widthDp":4.0,"colorArgb":-16777216}]}"""
        freshDatabase(dbName, 1).use { v1 ->
            v1.execSQL(
                """
                INSERT INTO books (
                    id, title, author, format, sha256, sizeBytes, storedPath, readablePath,
                    coverPath, totalPages, totalWords, status, favorite, importedAt,
                    lastOpenedAt, languageTag, indexState
                ) VALUES (
                    'legacy-book', 'Legacy Paper', 'Ada Reader', 'PDF', 'legacy-sha256', 987654,
                    '/legacy/paper.pdf', NULL, NULL, 321, 65432, 'READING', 1, 1000,
                    2000, 'en', 'READY'
                )
                """.trimIndent(),
            )
            v1.execSQL(
                """
                INSERT INTO annotations (
                    id, bookId, type, anchorJson, sortKey, quote, noteText, color,
                    mediaPath, label, createdAt, updatedAt, deletedAt
                ) VALUES (
                    'legacy-annotation', 'legacy-book', 'IMAGE', '$legacyAnchor', 12.5,
                    'Quoted passage', 'Ink note', -16777216, '/legacy/media.png', 'Sketch',
                    3000, 4000, NULL
                )
                """.trimIndent(),
            )
        }

        val v7 = helper.runMigrationsAndValidate(
            dbName,
            7,
            true,
            ReadFlowDatabase.MIGRATION_1_2,
            ReadFlowDatabase.MIGRATION_2_3,
            ReadFlowDatabase.MIGRATION_3_4,
            ReadFlowDatabase.MIGRATION_4_5,
            ReadFlowDatabase.MIGRATION_5_6,
            ReadFlowDatabase.MIGRATION_6_7,
        )

        v7.query(
            "SELECT title, author, format, sha256, sizeBytes, storedPath, totalPages, " +
                "totalWords, status, favorite, importedAt, lastOpenedAt, languageTag, " +
                "indexState, indexProgress, indexProgressTotal, deletedAt, purgeNotes " +
                "FROM books WHERE id = 'legacy-book'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Legacy Paper", cursor.getString(0))
            assertEquals("Ada Reader", cursor.getString(1))
            assertEquals("PDF", cursor.getString(2))
            assertEquals("legacy-sha256", cursor.getString(3))
            assertEquals(987654, cursor.getLong(4))
            assertEquals("/legacy/paper.pdf", cursor.getString(5))
            assertEquals(321, cursor.getInt(6))
            assertEquals(65432, cursor.getInt(7))
            assertEquals("READING", cursor.getString(8))
            assertEquals(1, cursor.getInt(9))
            assertEquals(1000, cursor.getLong(10))
            assertEquals(2000, cursor.getLong(11))
            assertEquals("en", cursor.getString(12))
            assertEquals("READY", cursor.getString(13))
            assertTrue("v2 indexing columns remain empty", cursor.isNull(14))
            assertTrue(cursor.isNull(15))
            assertTrue("v4 soft-delete marker remains empty", cursor.isNull(16))
            assertEquals("v4 purge-notes default survives the full chain", 1, cursor.getInt(17))
        }

        v7.query(
            "SELECT id, bookId, type, anchorJson, sortKey, quote, noteText, color, " +
                "mediaPath, label, createdAt, updatedAt, deletedAt, objectPayloadJson " +
                "FROM annotations WHERE id = 'legacy-annotation'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("legacy-annotation", cursor.getString(0))
            assertEquals("legacy-book", cursor.getString(1))
            assertEquals("IMAGE", cursor.getString(2))
            assertEquals(
                "legacy PdfAnchor.ink JSON survives byte-for-byte",
                legacyAnchor,
                cursor.getString(3),
            )
            assertEquals(12.5, cursor.getDouble(4), 0.0)
            assertEquals("Quoted passage", cursor.getString(5))
            assertEquals("Ink note", cursor.getString(6))
            assertEquals(-16777216, cursor.getInt(7))
            assertEquals("/legacy/media.png", cursor.getString(8))
            assertEquals("Sketch", cursor.getString(9))
            assertEquals(3000, cursor.getLong(10))
            assertEquals(4000, cursor.getLong(11))
            assertTrue("live legacy annotation stays live", cursor.isNull(12))
            assertTrue("legacy row receives no invented object payload", cursor.isNull(13))
        }
    }
}

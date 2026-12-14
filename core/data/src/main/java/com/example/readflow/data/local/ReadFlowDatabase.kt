package com.example.readflow.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        BookEntity::class,
        ReadingPositionEntity::class,
        AnnotationEntity::class,
        SessionEntity::class,
        GoalEntity::class,
        ReminderEntity::class,
        DailyStatEntity::class,
        CollectionEntity::class,
        CollectionBookCrossRef::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class ReadFlowDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun readingPositionDao(): ReadingPositionDao
    abstract fun annotationDao(): AnnotationDao
    abstract fun goalDao(): GoalDao
    abstract fun reminderDao(): ReminderDao
    abstract fun sessionDao(): SessionDao
    abstract fun dailyStatDao(): DailyStatDao
    abstract fun collectionDao(): CollectionDao

    /** F13: whole-table snapshot/upsert surface for backup export + verified restore. */
    abstract fun backupDao(): BackupDao

    companion object {
        const val NAME = "readflow.db"

        /**
         * RP-017: must equal the `version` parameter of [@Database] — the
         * downgrade preflight (DatabaseModule) compares the on-disk
         * `PRAGMA user_version` against it before Room ever opens the file.
         * `DowngradeTest` locks the two together.
         */
        const val SCHEMA_VERSION = 7

        /**
         * v1 → v2 (WS-6.3): indexing progress columns on `books`. Additive
         * columns with defaults — no data moves, no back-fill needed.
         */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN indexProgress INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE books ADD COLUMN indexProgressTotal INTEGER DEFAULT NULL")
            }
        }

        /**
         * v2 → v3 (F12.2, ADR-003): goal pause support. Additive columns with SQL
         * defaults — no data moves, no back-fill. (Kotlin defaults alone would not
         * put DEFAULTs in the schema; Room validates the DDL exactly.)
         */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE goals ADD COLUMN pausedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE goals ADD COLUMN pausedDays INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v3 → v4 (F1.6, Wave C): soft-deletable books for the remove-with-undo
         * flow (deletedAt) + the captured notes choice for the purge worker
         * (purgeNotes, default true = remove notes with the book).
         */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN deletedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE books ADD COLUMN purgeNotes INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * RP-024: indices on the soft-delete markers every library/annotation
         * query filters on (`deletedAt IS NULL` / `IS NOT NULL`) — pure DDL,
         * no data moves. Names must match Room's generated
         * `index_<table>_<column>` convention (validated on open).
         */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_books_deletedAt ON books(deletedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_annotations_deletedAt ON annotations(deletedAt)")
            }
        }

        /**
         * RP-197 (F12.2 / B.4): the completion-sheet snapshot on `goals`.
         * Three nullable columns with SQL defaults — additive, no data moves,
         * no back-fill: a goal that closed before this build simply has no
         * sheet to replay. (Kotlin defaults alone would not put DEFAULTs in the
         * schema; Room validates the DDL exactly, as in MIGRATION_2_3.)
         */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE goals ADD COLUMN completedDaysTaken INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE goals ADD COLUMN completedPagesRead INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE goals ADD COLUMN completedPausedDays INTEGER DEFAULT NULL")
            }
        }

        /**
         * F14.1 / ADR-013: v6 -> v7 adds the versioned authoring-object
         * payload as one nullable TEXT column. The migration is deliberately
         * additive: every legacy annotation row keeps its original columns
         * byte-for-byte and `PdfAnchor.ink` is not rewritten.
         */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE annotations ADD COLUMN objectPayloadJson TEXT DEFAULT NULL")
            }
        }
    }
}

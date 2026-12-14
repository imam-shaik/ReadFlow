package com.example.readflow.data.di

import android.content.Context
import androidx.room.Room
import com.example.readflow.data.local.AnnotationDao
import com.example.readflow.data.local.BackupDao
import com.example.readflow.data.local.BookDao
import com.example.readflow.data.local.CollectionDao
import com.example.readflow.data.local.DailyStatDao
import com.example.readflow.data.local.GoalDao
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionDao
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.SessionDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReadFlowDatabase {
        refuseDowngradedSchema(context)
        return Room.databaseBuilder(context, ReadFlowDatabase::class.java, ReadFlowDatabase.NAME)
            .addMigrations(
                ReadFlowDatabase.MIGRATION_1_2,
                ReadFlowDatabase.MIGRATION_2_3,
                ReadFlowDatabase.MIGRATION_3_4,
                ReadFlowDatabase.MIGRATION_4_5,
                ReadFlowDatabase.MIGRATION_5_6,
                ReadFlowDatabase.MIGRATION_6_7,
            )
            // RP-017: NO fallbackToDestructiveMigrationOnDowngrade() — that call
            // wiped every table when an older build opened a newer DB. The
            // preflight above refuses with a clear message instead; without it
            // Room would still refuse, but only deep inside the first query
            // (where the library's .catch would swallow it into an empty UI).
            .build()
    }

    /**
     * RP-017: refuse to hand out a database whose on-disk schema is NEWER than
     * this build understands (app downgrade / restore-from-newer-backup).
     * Reads only `PRAGMA user_version` — the file is never migrated, wiped, or
     * otherwise modified (the message says so).
     */
    private fun refuseDowngradedSchema(context: Context) {
        val file = context.getDatabasePath(ReadFlowDatabase.NAME)
        if (!file.exists()) return
        val onDisk = runCatching {
            android.database.sqlite.SQLiteDatabase
                .openDatabase(file.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
                .use { db ->
                    db.rawQuery("PRAGMA user_version", null).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getInt(0) else 0
                    }
                }
        }.getOrNull() ?: return
        if (onDisk > ReadFlowDatabase.SCHEMA_VERSION) {
            throw IllegalStateException(
                "Can't downgrade: this library's database (schema $onDisk) is newer than this build " +
                    "(schema ${ReadFlowDatabase.SCHEMA_VERSION}). Update ReadFlow to open it — " +
                    "your data has not been modified.",
            )
        }
    }

    @Provides fun provideBookDao(db: ReadFlowDatabase): BookDao = db.bookDao()
    @Provides fun providePositionDao(db: ReadFlowDatabase): ReadingPositionDao = db.readingPositionDao()
    @Provides fun provideAnnotationDao(db: ReadFlowDatabase): AnnotationDao = db.annotationDao()
    @Provides fun provideGoalDao(db: ReadFlowDatabase): GoalDao = db.goalDao()
    @Provides fun provideReminderDao(db: ReadFlowDatabase): ReminderDao = db.reminderDao()
    @Provides fun provideSessionDao(db: ReadFlowDatabase): SessionDao = db.sessionDao()
    @Provides fun provideDailyStatDao(db: ReadFlowDatabase): DailyStatDao = db.dailyStatDao()
    @Provides fun provideCollectionDao(db: ReadFlowDatabase): CollectionDao = db.collectionDao()
    @Provides fun provideBackupDao(db: ReadFlowDatabase): BackupDao = db.backupDao()
}

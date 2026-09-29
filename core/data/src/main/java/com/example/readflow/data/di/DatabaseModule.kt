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
    fun provideDatabase(@ApplicationContext context: Context): ReadFlowDatabase =
        Room.databaseBuilder(context, ReadFlowDatabase::class.java, ReadFlowDatabase.NAME)
            .addMigrations(
                ReadFlowDatabase.MIGRATION_1_2,
                ReadFlowDatabase.MIGRATION_2_3,
                ReadFlowDatabase.MIGRATION_3_4,
            )
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()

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

package com.example.readflow.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter
    fun longListToJson(value: List<Long>): String = value.joinToString(",")

    @TypeConverter
    fun jsonToLongList(value: String): List<Long> =
        if (value.isEmpty()) emptyList() else value.split(",").map { it.toLong() }
}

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
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class ReadFlowDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun readingPositionDao(): ReadingPositionDao
    abstract fun annotationDao(): AnnotationDao
    abstract fun goalDao(): GoalDao
    abstract fun reminderDao(): ReminderDao
    abstract fun sessionDao(): SessionDao
    abstract fun dailyStatDao(): DailyStatDao
    abstract fun collectionDao(): CollectionDao

    companion object {
        const val NAME = "readflow.db"
    }
}

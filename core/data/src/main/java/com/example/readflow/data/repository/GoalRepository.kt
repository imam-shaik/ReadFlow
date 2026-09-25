package com.example.readflow.data.repository

import com.example.readflow.data.local.GoalDao
import com.example.readflow.data.local.GoalEntity
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Goals repository (spec F11). */
@Singleton
class GoalRepository @Inject constructor(
    private val goalDao: GoalDao,
) {
    fun observeAll(): Flow<List<Goal>> = goalDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeActiveForBook(bookId: String): Flow<Goal?> =
        goalDao.observeActiveForBook(bookId).map { it?.toDomain() }

    suspend fun get(id: String): Goal? = goalDao.getById(id)?.toDomain()

    suspend fun create(
        bookId: String,
        startDate: String,
        targetDays: Int,
        readingDaysMask: Int,
        startPage: Int,
        minutesPerDay: Int?,
        targetDate: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Goal {
        val goal = GoalEntity(
            id = UUID.randomUUID().toString(),
            bookId = bookId,
            startDate = startDate,
            targetDate = targetDate,
            targetDays = targetDays,
            readingDaysMask = readingDaysMask,
            startPage = startPage,
            minutesPerDay = minutesPerDay,
            status = GoalStatus.ACTIVE.name,
            createdAt = now,
        )
        goalDao.upsert(goal)
        return goal.toDomain()
    }

    suspend fun setStatus(id: String, status: GoalStatus) = goalDao.setStatus(id, status.name)

    private fun GoalEntity.toDomain() = Goal(
        id = id,
        bookId = bookId,
        startDate = startDate,
        targetDate = targetDate,
        targetDays = targetDays,
        readingDaysMask = readingDaysMask,
        startPage = startPage,
        minutesPerDay = minutesPerDay,
        status = runCatching { GoalStatus.valueOf(status) }.getOrDefault(GoalStatus.ACTIVE),
        createdAt = createdAt,
    )
}

package com.example.readflow.data.repository

import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.model.Reminder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Reminder persistence (spec F11); scheduling handled by [ReminderScheduler]. */
@Singleton
class ReminderRepository @Inject constructor(
    private val reminderDao: ReminderDao,
) {
    fun observeAll(): Flow<List<Reminder>> = reminderDao.observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun get(id: String): Reminder? = reminderDao.getById(id)?.toDomain()

    suspend fun create(
        goalId: String?,
        bookId: String?,
        timeMinutesOfDay: Int,
        daysMask: Int,
        enabled: Boolean = true,
        now: Long = System.currentTimeMillis(),
    ): Reminder {
        val entity = ReminderEntity(
            id = UUID.randomUUID().toString(),
            goalId = goalId,
            bookId = bookId,
            timeMinutesOfDay = timeMinutesOfDay,
            daysMask = daysMask,
            everyNDays = null,
            enabled = enabled,
            preciseTime = false,
            snoozedUntil = null,
            skipDate = null,
            lastFiredAt = null,
        )
        reminderDao.upsert(entity)
        return entity.toDomain()
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        val existing = reminderDao.getById(id) ?: return
        reminderDao.upsert(existing.copy(enabled = enabled))
    }

    suspend fun delete(id: String) = reminderDao.delete(id)

    suspend fun markFired(id: String, at: Long) = reminderDao.markFired(id, at)

    /** Current enabled rows — used by [ReminderChainRepairer] (E.3). */
    suspend fun enabledOnce(): List<Reminder> =
        observeAll().first().filter { it.enabled }

    private fun ReminderEntity.toDomain() = Reminder(
        id = id,
        goalId = goalId,
        bookId = bookId,
        timeMinutesOfDay = timeMinutesOfDay,
        daysMask = daysMask,
        everyNDays = everyNDays,
        enabled = enabled,
        preciseTime = preciseTime,
        snoozedUntil = snoozedUntil,
        skipDate = skipDate,
        lastFiredAt = lastFiredAt,
    )
}

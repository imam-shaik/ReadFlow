package com.example.readflow.data.repository

import com.example.readflow.data.local.AnnotationDao
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.Mappers
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationNumbering
import com.example.readflow.model.AnnotationType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Annotation repository (spec F9, D9 as amended by user contract issue #5).
 * Display numbers are computed here (not SQL window functions — API 28 lacks SQLite 3.25):
 * non-deleted annotations sorted by (sortKey, createdAt) get ONE contiguous global
 * sequence 1..N across all types. Every view numbers the UNFILTERED list first and
 * only then narrows it (RP-008), so the same annotation carries the same number in
 * the full list, a type filter and search results.
 */
@Singleton
class AnnotationRepository @Inject constructor(
    private val annotationDao: AnnotationDao,
) {
    fun observe(bookId: String, type: AnnotationType?): Flow<List<Annotation>> =
        observeAllTypes(bookId).map { all ->
            if (type == null) all else all.filter { it.type == type }
        }

    fun observeAllTypes(bookId: String): Flow<List<Annotation>> =
        annotationDao.observeForBook(bookId, null).map { list -> list.withNumbers() }

    /**
     * RP-148: a search is also scoped by the selected type — the ViewModel's
     * chip used to vanish the moment a query was typed. Numbers stay the
     * global sequence (computed before the filters, like [observe]).
     */
    fun search(bookId: String, query: String, type: AnnotationType? = null): Flow<List<Annotation>> =
        annotationDao.observeForBook(bookId, null).map { list ->
            val hits = list.withNumbers().filter { it.matches(query) }
            if (type == null) hits else hits.filter { it.type == type }
        }

    fun observeCounts(bookId: String): Flow<Map<AnnotationType, Int>> =
        annotationDao.observeCounts(bookId).map { rows ->
            rows.associate { Mappers.typeOf(it.type) to it.n }
        }

    /**
     * Single fetch with the same global number every view shows (never 0, RP-008).
     * A soft-deleted target has no place in the live sequence — it reports its
     * would-be number (live rows strictly before it), mirroring `countBeforeAll`.
     */
    suspend fun get(id: String): Annotation? {
        val entity = annotationDao.getById(id) ?: return null
        val live = annotationDao.forBook(entity.bookId)
            .filter { it.deletedAt == null }
            .sortedWith(compareBy({ it.sortKey }, { it.createdAt }))
        val index = live.indexOfFirst { it.id == id }
        val number = when {
            index >= 0 -> index + AnnotationNumbering.NUMBER_BASE
            else -> AnnotationNumbering.NUMBER_BASE + live.count {
                it.sortKey < entity.sortKey ||
                    (it.sortKey == entity.sortKey && it.createdAt < entity.createdAt)
            }
        }
        return entity.toDomain(number)
    }

    private fun Annotation.matches(query: String): Boolean =
        (noteText ?: "").contains(query, ignoreCase = true) ||
            (quote ?: "").contains(query, ignoreCase = true)

    suspend fun create(
        bookId: String,
        type: AnnotationType,
        anchorJson: String,
        sortKey: Double,
        quote: String?,
        noteText: String? = null,
        color: Int? = null,
        mediaPath: String? = null,
        label: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Annotation {
        val id = UUID.randomUUID().toString()
        val entity = AnnotationEntity(
            id = id,
            bookId = bookId,
            type = type.name,
            anchorJson = anchorJson,
            sortKey = sortKey,
            quote = quote,
            noteText = noteText,
            color = color,
            mediaPath = mediaPath,
            label = label,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
        )
        annotationDao.insert(entity)
        // Issue #5: global numbering — count every non-deleted annotation before
        // this one in reading order, regardless of type.
        val n = annotationDao.countBeforeAll(bookId, sortKey, now) + AnnotationNumbering.NUMBER_BASE
        return entity.toDomain(n)
    }

    suspend fun update(annotation: Annotation) {
        val existing = annotationDao.getById(annotation.id) ?: return
        annotationDao.update(
            existing.copy(
                noteText = annotation.noteText,
                color = annotation.color,
                label = annotation.label,
                mediaPath = annotation.mediaPath ?: existing.mediaPath,
                quote = annotation.quote ?: existing.quote,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun softDelete(id: String, now: Long = System.currentTimeMillis()) =
        annotationDao.softDelete(id, now)

    suspend fun undoDelete(id: String, now: Long = System.currentTimeMillis()) =
        annotationDao.undoDelete(id, now)

    suspend fun purgeExpired(olderThan: Long): List<AnnotationEntity> {
        val expired = annotationDao.expiredSoftDeleted(olderThan)
        expired.forEach { annotationDao.purge(it.id) }
        return expired
    }

    private fun List<AnnotationEntity>.withNumbers(): List<Annotation> {
        // Pure numbering: identical result to SQL ROW_NUMBER on every API level.
        val numbers = AnnotationNumbering.numbers(
            items = this,
            sortKeyOf = { it.sortKey },
            createdAtOf = { it.createdAt },
        )
        return mapIndexed { index, entity -> entity.toDomain(numbers[index]) }
    }

    private fun AnnotationEntity.toDomain(number: Int) = Annotation(
        id = id,
        bookId = bookId,
        type = Mappers.typeOf(type),
        anchorJson = anchorJson,
        sortKey = sortKey,
        quote = quote,
        noteText = noteText,
        color = color,
        mediaPath = mediaPath,
        label = label,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        displayNumber = number,
    )
}

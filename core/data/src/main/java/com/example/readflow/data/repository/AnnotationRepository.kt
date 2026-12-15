package com.example.readflow.data.repository

import com.example.readflow.data.local.AnnotationDao
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.Mappers
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationNumbering
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.AnnotationObjectPayloadResult
import com.example.readflow.model.annotation.LegacyInkAdapter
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
        require(type != AnnotationType.OBJECT) {
            "OBJECT rows require a versioned payload; use createObjectGroup"
        }
        return insertNew(
            bookId = bookId,
            type = type,
            anchorJson = anchorJson,
            sortKey = sortKey,
            quote = quote,
            noteText = noteText,
            color = color,
            mediaPath = mediaPath,
            label = label,
            objectPayloadJson = null,
            now = now,
        )
    }

    /**
     * F14.1 / ADR-013: creates one displayable authoring group. The row is a
     * single [AnnotationType.OBJECT] and therefore receives exactly one D9
     * number regardless of how many objects the envelope contains.
     */
    suspend fun createObjectGroup(
        bookId: String,
        anchorJson: String,
        sortKey: Double,
        envelope: AnnotationObjectEnvelope,
        quote: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Annotation = insertNew(
        bookId = bookId,
        type = AnnotationType.OBJECT,
        anchorJson = anchorJson,
        sortKey = sortKey,
        quote = quote,
        noteText = null,
        color = null,
        mediaPath = null,
        label = null,
        objectPayloadJson = AnnotationObjectCodec.encode(envelope),
        now = now,
    )

    private suspend fun insertNew(
        bookId: String,
        type: AnnotationType,
        anchorJson: String,
        sortKey: Double,
        quote: String?,
        noteText: String?,
        color: Int?,
        mediaPath: String?,
        label: String?,
        objectPayloadJson: String?,
        now: Long,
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
            objectPayloadJson = objectPayloadJson,
        )
        annotationDao.insert(entity)
        // Issue #5: global numbering — count every non-deleted annotation before
        // this one in reading order, regardless of type.
        val n = annotationDao.countBeforeAll(bookId, sortKey, now) + AnnotationNumbering.NUMBER_BASE
        return entity.toDomain(n)
    }

    suspend fun update(annotation: Annotation) {
        // The generic update contract never owns the authoring payload. The
        // SQL update touches only ordinary fields, so a concurrent restore
        // cannot be overwritten by a stale full-row copy.
        annotationDao.updateFields(
            id = annotation.id,
            noteText = annotation.noteText,
            color = annotation.color,
            label = annotation.label,
            mediaPath = annotation.mediaPath,
            quote = annotation.quote,
            now = System.currentTimeMillis(),
        )
    }

    /**
     * F14.1 / ADR-013: updates an existing object group without rewriting its
     * anchor. A legacy `PdfAnchor.ink` row may also receive a new payload:
     * its original ink remains in the anchor for old readers/exporters.
     */
    suspend fun updateObjectGroup(
        id: String,
        envelope: AnnotationObjectEnvelope,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val existing = annotationDao.getById(id) ?: return false
        val isObject = existing.type == AnnotationType.OBJECT.name
        val isLegacyInk = existing.type == AnnotationType.IMAGE.name && existing.hasLegacyInk()
        if (!isObject && !isLegacyInk) return false
        // ADR-013: a missing OBJECT payload is already presented as read-only.
        // A legacy IMAGE row remains eligible only through its explicit ink
        // compatibility path above.
        if (isObject && existing.objectPayloadJson == null) return false
        // ADR-013: an unsupported, malformed, or oversized payload is read-only
        // and must remain byte-for-byte recoverable. Refuse an in-place
        // overwrite instead of silently downgrading future data to version one.
        existing.objectPayloadJson?.let { payload ->
            if (AnnotationObjectCodec.decode(payload) !is AnnotationObjectPayloadResult.Supported) {
                return false
            }
        }
        val encoded = AnnotationObjectCodec.encode(envelope)
        // Compare-and-set closes the read/write race with a concurrent restore:
        // the write succeeds only if the validated payload is still current.
        val updated = annotationDao.updateObjectPayloadIfUnchanged(
            id = id,
            expectedType = existing.type,
            expectedPayload = existing.objectPayloadJson,
            newPayload = encoded,
            now = now,
        )
        return updated == 1
    }

    /**
     * Reads object content without mutating the annotation. New OBJECT rows
     * expose their versioned payload; legacy IMAGE rows expose their ink via
     * the non-destructive adapter. Unknown future payload versions remain
     * [AnnotationObjectPayloadResult.UnsupportedVersion] with the raw JSON.
     */
    fun objectContent(annotation: Annotation): AnnotationObjectContent? = when (annotation.type) {
        AnnotationType.OBJECT -> AnnotationObjectContent(
            source = AnnotationObjectContentSource.NEW_PAYLOAD,
            result = annotation.objectPayloadJson?.let(AnnotationObjectCodec::decode)
                ?: AnnotationObjectPayloadResult.Invalid(
                    rawJson = "",
                    reason = "OBJECT annotation has no object payload",
                ),
        )
        AnnotationType.IMAGE -> {
            // A legacy drawing row may already carry a newer object payload
            // while its original PdfAnchor.ink remains untouched. The explicit
            // payload wins; the adapter is only the compatibility fallback.
            val payload = annotation.objectPayloadJson
            if (payload != null) {
                AnnotationObjectContent(
                    source = AnnotationObjectContentSource.NEW_PAYLOAD,
                    result = AnnotationObjectCodec.decode(payload),
                )
            } else {
                val anchor = runCatching { Mappers.pdfAnchorFromJson(annotation.anchorJson) }.getOrNull()
                if (anchor == null || anchor.ink.isEmpty()) {
                    null
                } else {
                    AnnotationObjectContent(
                        source = AnnotationObjectContentSource.LEGACY_INK,
                        result = AnnotationObjectPayloadResult.Supported(
                            LegacyInkAdapter.toEnvelope(anchor),
                        ),
                    )
                }
            }
        }
        else -> null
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

    /** Remaining legacy media bindings after a purge, used to avoid shared-file deletion. */
    suspend fun remainingMediaPaths(): List<String> = annotationDao.allMediaPaths()

    /** Remaining rows that may own object media, including missing OBJECT payloads. */
    suspend fun remainingMediaOwnershipRows(): List<AnnotationEntity> =
        annotationDao.allObjectOwnershipRows(AnnotationType.OBJECT.name)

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
        objectPayloadJson = objectPayloadJson,
        displayNumber = number,
    )

    private fun AnnotationEntity.hasLegacyInk(): Boolean =
        runCatching { Mappers.pdfAnchorFromJson(anchorJson).ink }.getOrDefault(emptyList()).isNotEmpty()
}

/** Where an object payload came from; legacy ink is read-only compatibility data. */
enum class AnnotationObjectContentSource {
    NEW_PAYLOAD,
    LEGACY_INK,
}

/** Decoded object content plus its source, including recoverable failure states. */
data class AnnotationObjectContent(
    val source: AnnotationObjectContentSource,
    val result: AnnotationObjectPayloadResult,
)

package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.AnnotationDao
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import com.example.readflow.model.PdfAnchor
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.AnnotationObjectPayloadResult
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import com.example.readflow.model.annotation.StrokeFamily
import com.example.readflow.model.annotation.StrokeObject
import com.example.readflow.model.annotation.StrokePoint
import com.example.readflow.model.annotation.StrokeSegment
import com.example.readflow.model.annotation.StrokeStyle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-008 (issue #5 / F9): display numbers are ONE global sequence across all
 * types — every view (filter, search, single fetch) must show the same number
 * for the same annotation, and `get()` must never emit 0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationRepositoryTest {

    private lateinit var db: ReadFlowDatabase
    private lateinit var repository: AnnotationRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AnnotationRepository(annotationDao = db.annotationDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seed(
        id: String,
        type: AnnotationType,
        sortKey: Double,
        createdAt: Long,
        quote: String? = null,
        noteText: String? = null,
    ) {
        db.annotationDao().insert(
            AnnotationEntity(
                id = id,
                bookId = "b1",
                type = type.name,
                anchorJson = "{}",
                sortKey = sortKey,
                quote = quote,
                noteText = noteText,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = createdAt,
                updatedAt = createdAt,
                deletedAt = null,
            ),
        )
    }

    private fun envelope(strokeCount: Int = 2): AnnotationObjectEnvelope =
        AnnotationObjectEnvelope(
            objects = List(strokeCount) { index ->
                StrokeObject(
                    id = "stroke-$index",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = index,
                    style = StrokeStyle(
                        family = StrokeFamily.BALL,
                        widthDp = 4f,
                        colorArgb = 0xFF123456.toInt(),
                        opacity = 1f,
                        pressureSensitive = false,
                    ),
                    segments = listOf(
                        StrokeSegment(
                            id = "segment-$index",
                            points = listOf(
                                StrokePoint(0.1f, 0.1f),
                                StrokePoint(0.2f, 0.2f),
                            ),
                        ),
                    ),
                )
            },
        )

    private suspend fun seedThreeMixed() {
        seed("a1", AnnotationType.NOTE, sortKey = 1.0, createdAt = 1L, noteText = "first note")
        seed("a2", AnnotationType.HIGHLIGHT, sortKey = 2.0, createdAt = 2L, quote = "the quick brown fox")
        seed("a3", AnnotationType.NOTE, sortKey = 3.0, createdAt = 3L, noteText = "another fox note")
    }

    @Test
    fun observe_filteredViews_keepGlobalNumbers() = runTest {
        seedThreeMixed()

        val all = repository.observeAllTypes("b1").first()
        assertEquals(listOf(1, 2, 3), all.map { it.displayNumber })

        val notes = repository.observe("b1", AnnotationType.NOTE).first()
        assertEquals(listOf("a1", "a3"), notes.map { it.id })
        assertEquals(listOf(1, 3), notes.map { it.displayNumber })

        val highlights = repository.observe("b1", AnnotationType.HIGHLIGHT).first()
        assertEquals(listOf("a2"), highlights.map { it.id })
        assertEquals(listOf(2), highlights.map { it.displayNumber })
    }

    @Test
    fun search_keepsGlobalNumbers_andMatchesQuoteAndNote() = runTest {
        seedThreeMixed()

        val foxHits = repository.search("b1", "fox").first()
        assertEquals(listOf("a2", "a3"), foxHits.map { it.id })
        assertEquals(listOf(2, 3), foxHits.map { it.displayNumber })

        val shouted = repository.search("b1", "FOX").first()
        assertEquals(listOf("a2", "a3"), shouted.map { it.id })

        val noteHit = repository.search("b1", "another").first()
        assertEquals(listOf("a3"), noteHit.map { it.id })
        assertEquals(listOf(3), noteHit.map { it.displayNumber })
    }

    @Test
    fun search_combinedWithTheTypeFilter_narrowsToThatType() = runTest {
        seedThreeMixed()

        // No filter: both types that mention "fox" (the pre-RP-148 behaviour
        // the ViewModel kept even when a chip was selected).
        val unfiltered = repository.search("b1", "fox").first()
        assertEquals(listOf("a2", "a3"), unfiltered.map { it.id })

        val highlights = repository.search("b1", "fox", AnnotationType.HIGHLIGHT).first()
        assertEquals(listOf("a2"), highlights.map { it.id })

        val notes = repository.search("b1", "fox", AnnotationType.NOTE).first()
        assertEquals(listOf("a3"), notes.map { it.id })

        // A query whose only hit is of the other type yields nothing, not
        // "everything the query matched".
        val noHits = repository.search("b1", "quick", AnnotationType.NOTE).first()
        assertEquals(emptyList<String>(), noHits.map { it.id })
    }

    @Test
    fun get_returnsGlobalNumber_neverZero() = runTest {
        seedThreeMixed()

        assertEquals(2, repository.get("a2")!!.displayNumber)
        assertEquals(1, repository.get("a1")!!.displayNumber)
        assertEquals(3, repository.get("a3")!!.displayNumber)
        assertNull(repository.get("missing"))
    }

    @Test
    fun get_afterSoftDelete_stillNeverZero_andLiveRenumbers() = runTest {
        seedThreeMixed()
        repository.softDelete("a2")

        val live = repository.observeAllTypes("b1").first()
        assertEquals(listOf("a1", "a3"), live.map { it.id })
        assertEquals(listOf(1, 2), live.map { it.displayNumber })

        val deleted = repository.get("a2")!!
        assertEquals(2, deleted.displayNumber)
    }

    @Test
    fun create_assignsNextGlobalNumber_mixedTypes() = runTest {
        val first = repository.create(
            bookId = "b1",
            type = AnnotationType.NOTE,
            anchorJson = "{}",
            sortKey = 1.0,
            quote = null,
            noteText = "n1",
        )
        assertEquals(1, first.displayNumber)

        val second = repository.create(
            bookId = "b1",
            type = AnnotationType.HIGHLIGHT,
            anchorJson = "{}",
            sortKey = 2.0,
            quote = "q2",
        )
        assertEquals(2, second.displayNumber)

        val all = repository.observeAllTypes("b1").first()
        assertEquals(listOf(1, 2), all.map { it.displayNumber })
        val highlights = repository.observe("b1", AnnotationType.HIGHLIGHT).first()
        assertEquals(listOf(2), highlights.map { it.displayNumber })
    }

    @Test
    fun objectGroup_isOneRowAndOneGlobalNumber_evenWithManyObjects() = runTest {
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = """{"page":0,"rects":[],"quote":null,"ink":[]}""",
            sortKey = 1.0,
            envelope = envelope(strokeCount = 12),
        )

        val all = repository.observeAllTypes("b1").first()
        assertEquals(1, all.size)
        assertEquals(AnnotationType.OBJECT, all.single().type)
        assertEquals(1, created.displayNumber)
        assertNotNull(all.single().objectPayloadJson)
    }

    @Test
    fun genericCreate_rejectsObjectWithoutPayload() = runTest {
        val error = runCatching {
            repository.create(
                bookId = "b1",
                type = AnnotationType.OBJECT,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun createObjectGroup_rejectsUnsupportedSchemaBeforePersistence() = runTest {
        val error = runCatching {
            repository.createObjectGroup(
                bookId = "b1",
                anchorJson = "{}",
                sortKey = 1.0,
                envelope = AnnotationObjectEnvelope(
                    schemaVersion = 2,
                    objects = emptyList(),
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(db.annotationDao().forBook("b1").isEmpty())
    }

    @Test
    fun createObjectGroup_rejectsUnsafeMediaReferenceBeforePersistence() = runTest {
        val unsafeEnvelope = AnnotationObjectEnvelope(
            objects = listOf(
                ImageObject(
                    id = "image",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 0,
                    bounds = NormRect(0f, 0f, 0.2f, 0.2f),
                    mediaRef = "content://media/external/images/1",
                    opacity = 1f,
                ),
            ),
        )

        val error = runCatching {
            repository.createObjectGroup(
                bookId = "b1",
                anchorJson = "{}",
                sortKey = 1.0,
                envelope = unsafeEnvelope,
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(db.annotationDao().forBook("b1").isEmpty())
    }

    @Test
    fun updateObjectGroup_replacesPayload_andKeepsAnchor() = runTest {
        val anchor = """{"page":3,"rects":[],"quote":null,"ink":[]}"""
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = anchor,
            sortKey = 1.0,
            envelope = envelope(strokeCount = 1),
        )

        assertTrue(repository.updateObjectGroup(created.id, envelope(strokeCount = 3)))
        val row = db.annotationDao().getById(created.id)!!

        assertEquals(anchor, row.anchorJson)
        assertNotNull(row.objectPayloadJson)
        val content = repository.objectContent(repository.get(created.id)!!)!!
        assertEquals(AnnotationObjectContentSource.NEW_PAYLOAD, content.source)
        val supported = content.result as AnnotationObjectPayloadResult.Supported
        assertEquals(3, supported.envelope.objects.size)
    }

    @Test
    fun updateObjectGroup_rejectsUnsupportedSchemaAndPreservesTheExistingRow() = runTest {
        val anchor = """{"page":3,"rects":[],"quote":null,"ink":[]}"""
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = anchor,
            sortKey = 1.0,
            envelope = envelope(strokeCount = 1),
            now = 100L,
        )
        val before = db.annotationDao().getById(created.id)!!

        val error = runCatching {
            repository.updateObjectGroup(
                id = created.id,
                envelope = AnnotationObjectEnvelope(
                    schemaVersion = 2,
                    objects = emptyList(),
                ),
                now = 999L,
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        val after = db.annotationDao().getById(created.id)!!
        assertEquals(before.objectPayloadJson, after.objectPayloadJson)
        assertEquals(before.anchorJson, after.anchorJson)
        assertEquals(before.updatedAt, after.updatedAt)
    }

    @Test
    fun updateObjectGroup_rejectsUnsafeMediaReferenceAndPreservesTheExistingRow() = runTest {
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = """{"page":3,"rects":[],"quote":null,"ink":[]}""",
            sortKey = 1.0,
            envelope = envelope(strokeCount = 1),
            now = 100L,
        )
        val before = db.annotationDao().getById(created.id)!!
        val unsafeEnvelope = AnnotationObjectEnvelope(
            objects = listOf(
                ImageObject(
                    id = "image",
                    transform = ObjectTransform.IDENTITY,
                    zIndex = 0,
                    bounds = NormRect(0f, 0f, 0.2f, 0.2f),
                    mediaRef = "content://media/external/images/1",
                    opacity = 1f,
                ),
            ),
        )

        val error = runCatching {
            repository.updateObjectGroup(created.id, unsafeEnvelope, now = 999L)
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        val after = db.annotationDao().getById(created.id)!!
        assertEquals(before.objectPayloadJson, after.objectPayloadJson)
        assertEquals(before.anchorJson, after.anchorJson)
        assertEquals(before.updatedAt, after.updatedAt)
    }

    @Test
    fun ordinaryUpdate_preservesUnsupportedPayloadRaw() = runTest {
        val raw = """{"schemaVersion":99,"objects":[]}"""
        db.annotationDao().insert(
            AnnotationEntity(
                id = "future",
                bookId = "b1",
                type = AnnotationType.OBJECT.name,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
                noteText = null,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
                objectPayloadJson = raw,
            ),
        )
        val annotation = repository.get("future")!!

        repository.update(
            annotation.copy(
                noteText = "edited",
                objectPayloadJson = """{"schemaVersion":98,"objects":[]}""",
            ),
        )

        assertEquals(raw, db.annotationDao().getById("future")!!.objectPayloadJson)
        val content = repository.objectContent(repository.get("future")!!)!!
        assertTrue(content.result is AnnotationObjectPayloadResult.UnsupportedVersion)
    }

    @Test
    fun ordinaryUpdate_cannotReplaceSupportedObjectPayload() = runTest {
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = "{}",
            sortKey = 1.0,
            envelope = envelope(strokeCount = 1),
        )
        val original = db.annotationDao().getById(created.id)!!.objectPayloadJson

        repository.update(
            repository.get(created.id)!!.copy(
                objectPayloadJson = """{"schemaVersion":1,"objects":[]}""",
            ),
        )

        assertEquals(original, db.annotationDao().getById(created.id)!!.objectPayloadJson)
    }

    @Test
    fun updateObjectGroup_refusesUnsupportedOrMalformedPayload_andPreservesRawText() = runTest {
        val unsupported = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val malformed = """{"schemaVersion":1,"objects":"""
        listOf("unsupported" to unsupported, "malformed" to malformed).forEach { (id, raw) ->
            db.annotationDao().insert(
                AnnotationEntity(
                    id = id,
                    bookId = "b1",
                    type = AnnotationType.OBJECT.name,
                    anchorJson = "{}",
                    sortKey = 1.0,
                    quote = null,
                    noteText = null,
                    color = null,
                    mediaPath = null,
                    label = null,
                    createdAt = 1L,
                    updatedAt = 1L,
                    deletedAt = null,
                    objectPayloadJson = raw,
                ),
            )

            assertFalse(repository.updateObjectGroup(id, envelope(strokeCount = 1)))
            assertEquals(raw, db.annotationDao().getById(id)!!.objectPayloadJson)
        }
    }

    @Test
    fun updateObjectGroup_rejectsMissingObjectPayload() = runTest {
        db.annotationDao().insert(
            AnnotationEntity(
                id = "missing",
                bookId = "b1",
                type = AnnotationType.OBJECT.name,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
                noteText = null,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
                objectPayloadJson = null,
            ),
        )

        assertFalse(repository.updateObjectGroup("missing", envelope(strokeCount = 1)))
        assertNull(db.annotationDao().getById("missing")!!.objectPayloadJson)
    }

    @Test
    fun updateObjectGroup_rejectsOversizedPayloadAndPreservesRawText() = runTest {
        val raw = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1)
        db.annotationDao().insert(
            AnnotationEntity(
                id = "oversized",
                bookId = "b1",
                type = AnnotationType.OBJECT.name,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
                noteText = null,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
                objectPayloadJson = raw,
            ),
        )

        assertFalse(repository.updateObjectGroup("oversized", envelope(strokeCount = 1)))
        assertEquals(raw, db.annotationDao().getById("oversized")!!.objectPayloadJson)
    }

    @Test
    fun updateObjectGroup_compareAndSet_doesNotOverwriteConcurrentRestore() = runTest {
        val created = repository.createObjectGroup(
            bookId = "b1",
            anchorJson = "{}",
            sortKey = 1.0,
            envelope = envelope(strokeCount = 1),
            now = 100L,
        )
        val unsupported = """{"schemaVersion":99,"objects":[{"id":"future"}]}"""
        val interleavingDao = InterleavingAnnotationDao(db.annotationDao())
        interleavingDao.afterGet = {
            val current = db.annotationDao().getById(created.id)!!
            db.backupDao().restoreAnnotations(
                listOf(current.copy(objectPayloadJson = unsupported)),
            )
        }
        val interleavedRepository = AnnotationRepository(interleavingDao)

        assertFalse(
            interleavedRepository.updateObjectGroup(
                created.id,
                envelope(strokeCount = 2),
                now = 999L,
            ),
        )
        assertEquals(
            unsupported,
            db.annotationDao().getById(created.id)!!.objectPayloadJson,
        )
    }

    @Test
    fun legacyInk_isReadThroughAdapter_andCanReceiveNewPayloadWithoutAnchorRewrite() = runTest {
        val legacyAnchor = PdfAnchor(
            page = 2,
            rects = emptyList(),
            quote = null,
            ink = listOf(
                InkStroke(
                    points = listOf(NormPoint(0.1f, 0.2f), NormPoint(0.3f, 0.4f)),
                    widthDp = 5f,
                    colorArgb = 0xFFAABBCC.toInt(),
                ),
            ),
        )
        val legacyJson = Json.encodeToString(legacyAnchor)
        db.annotationDao().insert(
            AnnotationEntity(
                id = "legacy",
                bookId = "b1",
                type = AnnotationType.IMAGE.name,
                anchorJson = legacyJson,
                sortKey = 1.0,
                quote = null,
                noteText = null,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
            ),
        )

        val content = repository.objectContent(repository.get("legacy")!!)!!
        assertEquals(AnnotationObjectContentSource.LEGACY_INK, content.source)
        val supported = content.result as AnnotationObjectPayloadResult.Supported
        assertEquals(1, supported.envelope.objects.size)

        assertTrue(repository.updateObjectGroup("legacy", envelope(strokeCount = 1)))
        val row = db.annotationDao().getById("legacy")!!
        assertEquals(legacyJson, row.anchorJson)
        assertNotNull(row.objectPayloadJson)
        val updatedContent = repository.objectContent(repository.get("legacy")!!)!!
        assertEquals(AnnotationObjectContentSource.NEW_PAYLOAD, updatedContent.source)
        val updatedEnvelope = (updatedContent.result as AnnotationObjectPayloadResult.Supported).envelope
        assertEquals(1, updatedEnvelope.objects.size)
    }

    /** Runs one restore between the repository read and its compare-and-set write. */
    private class InterleavingAnnotationDao(
        private val delegate: AnnotationDao,
    ) : AnnotationDao by delegate {
        var afterGet: (suspend () -> Unit)? = null

        override suspend fun getById(id: String): AnnotationEntity? {
            val result = delegate.getById(id)
            afterGet?.let { callback ->
                afterGet = null
                callback()
            }
            return result
        }
    }
}

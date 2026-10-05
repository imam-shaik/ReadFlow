package com.example.readflow.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.model.AnnotationType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}

package com.example.readflow

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.model.IndexState
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-211: two defects in one indexer row.
 *
 * 1. **`CancellationException` swallowed by shape** — the per-book
 *    `runCatching { … }.getOrDefault(false)` (and the cover sweep's
 *    `runCatching`) turned a cancelled pass into a *failed book*: the pass
 *    reported `Outcome(failed = 1)` and wrote `FAILED` over `PENDING`.
 * 2. **Coverage clamp wrong** — the reflow delta was clamped to `[0.01, 1.0]`,
 *    so a walk that covered nothing still reported 1% coverage and the
 *    word-count estimate divided by it (a 100× over-count); the PDF branch
 *    could report more than the whole document.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocumentBookIndexerTest {

    private val bookId = "b1"

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fileStore = FileStore(context)
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            fileStore,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seed(indexState: IndexState, coverPath: String?) {
        db.bookDao().insert(
            BookEntity(
                id = bookId,
                title = "Indexed Book",
                author = null,
                format = "PDF",
                sha256 = "hash-b1",
                sizeBytes = 1L,
                storedPath = "/b1.pdf",
                readablePath = null,
                coverPath = coverPath,
                totalPages = 10,
                totalWords = 1_000,
                status = "READING",
                favorite = false,
                importedAt = 1L,
                lastOpenedAt = null,
                languageTag = null,
                indexState = indexState.name,
                indexProgress = null,
                indexProgressTotal = null,
            ),
        )
    }

    private fun indexer(engineFactory: DocumentEngineFactory): DocumentBookIndexer =
        DocumentBookIndexer(
            bookRepository = bookRepository,
            engineFactory = engineFactory,
            coverGenerator = CoverGenerator(bookRepository, fileStore, engineFactory),
        )

    private val cancelledEngine = DocumentEngineFactory { _, _ ->
        throw CancellationException("pass cancelled")
    }

    @Test
    fun indexPending_rethrowsCancellation_andLeavesTheBookPending() {
        runBlocking { seed(IndexState.PENDING, coverPath = "/b1.webp") }
        val indexer = indexer(cancelledEngine)

        val outcome = runBlocking { runCatching { indexer.indexPending { _, _, _ -> } } }

        assertTrue(
            "a cancelled pass must surface as CancellationException, not an Outcome " +
                "(was ${outcome.getOrNull()})",
            outcome.exceptionOrNull() is CancellationException,
        )
        val book = runBlocking { db.bookDao().getById(bookId) }
        assertEquals(
            "cancellation must not be recorded as an indexing failure",
            IndexState.PENDING.name,
            book?.indexState,
        )
    }

    @Test
    fun indexPending_rethrowsCancellationFromTheCoverSweep() {
        runBlocking { seed(IndexState.READY, coverPath = null) }
        val indexer = indexer(cancelledEngine)

        val outcome = runBlocking { runCatching { indexer.indexPending { _, _, _ -> } } }

        assertTrue(
            "the cover sweep must not swallow cancellation either",
            outcome.exceptionOrNull() is CancellationException,
        )
    }

    @Test
    fun aWalkThatDoesNotMoveCoversNothing() {
        val here = ReadingLocation.Reflow(locatorJson = "{}", position = 4, totalProgression = 0.4f)

        val covered = DocumentBookIndexer.fractionCovered(start = here, next = here, totalPages = null)

        assertEquals(0.0, covered, 0.0)
        assertNull(
            "no coverage means no measurable text layer, so no estimate",
            DocumentBookIndexer.estimateTotalWords(sampledWords = 500, coveredFraction = covered),
        )
    }

    @Test
    fun coverageNeverExceedsTheWholeDocument() {
        val covered = DocumentBookIndexer.fractionCovered(
            start = ReadingLocation.Pdf(page = 0),
            next = ReadingLocation.Pdf(page = 9),
            totalPages = 5,
        )

        assertEquals(1.0, covered, 0.0)
    }

    @Test
    fun theEstimateScalesByTheMeasuredCoverage() {
        assertEquals(1_000, DocumentBookIndexer.estimateTotalWords(500, 0.5))
        assertNull(DocumentBookIndexer.estimateTotalWords(500, 0.0))
    }
}

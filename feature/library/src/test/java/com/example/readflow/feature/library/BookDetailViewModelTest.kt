package com.example.readflow.feature.library

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.worker.BookCoverRegenerator
import com.example.readflow.model.IndexState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
 * RP-145: a user with no collections hit `combine(emptyList())` inside
 * `membershipsFlow`, which never emits — so `uiState` never resolved and the
 * detail route spun forever even though the book was right there.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookDetailViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        runBlocking { db.bookDao().insert(seedBook()) }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun zeroCollectionsStillResolvesTheBook() = runBlocking {
        val vm = createViewModel()
        // Real 2 s deadline: runBlocking's clock is wall time, so a stream that
        // never emits fails instead of hanging the suite.
        val state = withTimeoutOrNull(2_000) {
            vm.uiState.first { it.status != BookDetailStatus.Loading }
        }
        assertNotNull(
            "uiState must emit for a book whose library has zero collections",
            state,
        )
        assertEquals(bookId, state!!.book?.id)
        assertTrue(state.collections.isEmpty())
    }

    @Test
    fun unknownBookIdResolvesToNotFoundInsteadOfSpinning() = runBlocking {
        val vm = createViewModel(bookId = "no-such-book")
        val state = withTimeoutOrNull(2_000) {
            vm.uiState.first { it.status == BookDetailStatus.NotFound }
        }
        assertNotNull(
            "RP-161: a bad route id must reach NotFound, never spin forever",
            state,
        )
        assertNull("an unknown id has no book", state!!.book)
        assertEquals(BookDetailStatus.NotFound, state.status)
    }

    @Test
    fun oneCollectionCarriesTheMembershipFlag() = runBlocking {
        val collection = requireNotNull(bookRepository.createCollection("Favourites"))
        bookRepository.addBookToCollection(collection.id, bookId)
        val vm = createViewModel()
        val state = withTimeout(5_000) { vm.uiState.first { it.book != null } }
        assertEquals(1, state.collections.size)
        assertEquals(collection.id, state.collections[0].id)
        assertEquals("Favourites", state.collections[0].name)
        assertTrue(state.collections[0].contains)
    }

    // ---- RP-174: loading state for cover regeneration ----------------------

    @Test
    fun regenerateCover_reportsInFlightUntilTheRegeneratorReturns() = runBlocking {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val vm = createViewModel(
            regenerator = object : BookCoverRegenerator {
                override suspend fun regenerateFor(bookId: String) {
                    calls.incrementAndGet()
                    release.await()
                }
            },
        )
        // Reach Ready first so the regenerate action is meaningful.
        withTimeout(5_000) { vm.uiState.first { it.status == BookDetailStatus.Ready } }

        vm.regenerateCover()
        val inFlight = withTimeout(2_000) { vm.uiState.first { it.regenerateCoverInFlight } }
        assertTrue("regenerate must report in flight while the worker runs", inFlight.regenerateCoverInFlight)

        // A second tap while in flight is swallowed — one regeneration only.
        vm.regenerateCover()
        assertEquals(1, calls.get())

        release.complete(Unit)
        val done = withTimeout(2_000) { vm.uiState.first { !it.regenerateCoverInFlight } }
        assertFalse("in flight must clear once the regenerator returns", done.regenerateCoverInFlight)
        assertEquals(1, calls.get())
    }

    // ---- helpers ------------------------------------------------------------

    private fun createViewModel(
        bookId: String = this.bookId,
        regenerator: BookCoverRegenerator = NoopRegenerator,
    ) = BookDetailViewModel(
        savedStateHandle = SavedStateHandle(mapOf(BookDetailViewModel.ARG_BOOK_ID to bookId)),
        bookRepository = bookRepository,
        coverRegenerator = regenerator,
    )

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Detail Book",
        author = null,
        format = "PDF",
        sha256 = "hash-b2",
        sizeBytes = 1L,
        storedPath = "/b2.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 100,
        totalWords = 25_000,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

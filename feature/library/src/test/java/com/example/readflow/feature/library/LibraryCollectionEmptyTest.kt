package com.example.readflow.feature.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.worker.BookCoverRegenerator
import com.example.readflow.data.worker.IndexScheduler
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.IndexState
import com.example.readflow.model.ResultState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-170: an empty result under an active collection filter must read
 * NO_RESULTS (clear-filters escape), never NO_BOOKS (import call-to-action).
 * The scoping flow `collectionFilterId` is the authority for that branch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryCollectionEmptyTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        viewModel = LibraryViewModel(
            bookRepository = BookRepository(
                db.bookDao(),
                db.readingPositionDao(),
                db.annotationDao(),
                db.sessionDao(),
                db.collectionDao(),
                db,
                FileStore(context),
            ),
            importIntentBus = ImportIntentBus(),
            indexScheduler = IndexScheduler(context),
            settingsRepository = SettingsRepository(context),
            coverRegenerator = NoopRegenerator,
            sessionRecorder = SessionRecorder(
                sessionDao = db.sessionDao(),
                dailyStatDao = db.dailyStatDao(),
                goalDao = db.goalDao(),
                appScope = CoroutineScope(Dispatchers.Unconfined),
            ),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    @Test
    fun emptyCollectionUnderFilter_reportsNoResults_notNoBooks() {
        runBlocking {
            db.bookDao().insert(book("solo", "Solo"))
            withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }

            viewModel.setCollectionFilter("c1")
            val state = withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Empty }
            }
            assertEquals(EmptyReason.NO_RESULTS, (state.books as ResultState.Empty).reason)
            assertEquals("c1", state.collectionFilterId)

            // The escape hatch must clear the collection scope again.
            viewModel.clearSearchAndFilters()
            val cleared = withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
            assertEquals(null, cleared.collectionFilterId)
        }
    }

    @Test
    fun emptyLibraryUnderCollectionFilter_reportsNoResults_notNoBooks() {
        runBlocking {
            withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Empty } }
            viewModel.setCollectionFilter("c1")
            val state = withTimeout(5_000) {
                viewModel.uiState.first {
                    it.collectionFilterId == "c1" && it.books is ResultState.Empty
                }
            }
            assertEquals(EmptyReason.NO_RESULTS, (state.books as ResultState.Empty).reason)
        }
    }

    @Test
    fun freshEmptyLibrary_stillReportsNoBooks() {
        runBlocking {
            val state = withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Empty }
            }
            assertEquals(EmptyReason.NO_BOOKS, (state.books as ResultState.Empty).reason)
        }
    }

    @Test
    fun emptyLibraryWithNonDefaultSort_stillReportsNoBooks() {
        runBlocking {
            // Sort never excludes books (isFiltering excludes it) — the
            // empty library must keep the Import CTA after a sort change.
            viewModel.setSort(com.example.readflow.model.LibraryFilter.Sort.TITLE)
            val state = withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Empty }
            }
            assertEquals(EmptyReason.NO_BOOKS, (state.books as ResultState.Empty).reason)
        }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun book(id: String, title: String) = BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 0,
        totalWords = 0,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

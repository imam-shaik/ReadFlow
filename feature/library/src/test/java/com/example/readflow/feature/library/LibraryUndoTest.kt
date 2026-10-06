package com.example.readflow.feature.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.worker.BookCoverRegenerator
import com.example.readflow.data.worker.IndexScheduler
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-160: a second delete inside the first removal's undo window used to
 * overwrite the single slot — the first snackbar's Undo then restored only
 * the second book and the first deletion became unrecoverable. Removals
 * must accumulate into one window (keyed by revision), and Undo must
 * restore every book deleted in it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryUndoTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var viewModel: LibraryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        // LibraryViewModel's init collects IndexScheduler.observeImportInfo(),
        // which resolves WorkManager immediately.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        runBlocking {
            db.bookDao().insert(seedBook("a", "Undo Book A"))
            db.bookDao().insert(seedBook("b", "Undo Book B"))
            db.bookDao().insert(seedBook("c", "Undo Book C"))
        }
        viewModel = LibraryViewModel(
            bookRepository = bookRepository,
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
    fun rapidDeletesAccumulateIntoOneUndoWindow() {
        runBlocking {
            val initial = awaitSuccess().books()
            val bookA = initial.first { it.id == "a" }
            val bookB = initial.first { it.id == "b" }

            viewModel.deleteBook(bookA, deleteNotes = false)
            withTimeout(5_000) { awaitMissing("a") }
            val revisionAfterFirst = withTimeout(5_000) {
                viewModel.uiState.first { it.undoRevision > 0 }.undoRevision
            }

            viewModel.deleteBook(bookB, deleteNotes = false)
            withTimeout(5_000) { awaitMissing("b") }
            // RP-160: the second removal bumps the window instead of being
            // swallowed by the first snackbar's remaining time.
            withTimeout(5_000) {
                viewModel.uiState.first { it.undoRevision > revisionAfterFirst }
            }

            viewModel.undoRemoval()
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data
                    books != null && books.any { it.id == "a" } && books.any { it.id == "b" }
                }
            }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun awaitSuccess(): com.example.readflow.model.ResultState<List<com.example.readflow.model.Book>> =
        withTimeout(5_000) {
            viewModel.uiState.first { it.books is ResultState.Success }.books
        }

    private fun com.example.readflow.model.ResultState<List<com.example.readflow.model.Book>>.books() =
        (this as ResultState.Success).data

    private suspend fun awaitMissing(id: String) {
        viewModel.uiState.first { state ->
            val books = (state.books as? ResultState.Success)?.data
            books != null && books.none { it.id == id }
        }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook(id: String, title: String) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = title,
        author = "Undo Author",
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 10,
        totalWords = 1_000,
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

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-181: selection edge cases — stale ids, empty undo, sequential bulk.
 * The multi-select set can hold ids for books that no longer exist, and an
 * empty bulk delete used to bump the undo revision anyway, orphaning the
 * open snackbar window (consumeUndo of the shown revision could no longer
 * clear it).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibrarySelectionEdgeTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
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
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        runBlocking {
            db.bookDao().insert(seedBook("b1", "Edge One"))
            db.bookDao().insert(seedBook("b2", "Edge Two"))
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
    fun deleteSelection_withNothingSelected_createsNoUndoWindow() {
        runBlocking {
            awaitSuccess()
            viewModel.deleteSelection(deleteNotes = true)
            settle()
            val state = viewModel.uiState.value
            assertFalse("empty bulk delete must not open an undo window", state.undoPending)
            assertEquals(0, state.undoRevision)
        }
    }

    @Test
    fun sequentialEmptyFollowUp_keepsTheFirstUndoWindowClearable() {
        runBlocking {
            awaitSuccess()
            viewModel.toggleSelected("b1")
            viewModel.deleteSelection(deleteNotes = true)
            withTimeout(5_000) { viewModel.uiState.first { it.undoPending } }
            val revision = viewModel.uiState.value.undoRevision
            assertTrue(revision >= 1)

            // RP-181: a second bulk delete with an empty selection must not
            // bump the revision — the snackbar that showed [revision] has to
            // stay clearable via consumeUndo.
            viewModel.deleteSelection(deleteNotes = true)
            settle()
            assertEquals(revision, viewModel.uiState.value.undoRevision)

            viewModel.consumeUndo(expectedRevision = revision)
            settle()
            assertFalse(
                "consumeUndo of the shown revision must clear the window",
                viewModel.uiState.value.undoPending,
            )
        }
    }

    @Test
    fun deleteSelection_withOnlyStaleIds_skipsTheUndoWindow() {
        runBlocking {
            awaitSuccess()
            viewModel.toggleSelected("ghost-id")
            viewModel.deleteSelection(deleteNotes = true)
            withTimeout(5_000) { viewModel.uiState.first { it.selectedIds.isEmpty() } }
            settle()
            val state = viewModel.uiState.value
            assertFalse("stale-only bulk delete must not open an undo window", state.undoPending)
            assertEquals(0, state.undoRevision)
        }
    }

    @Test
    fun displaySelection_prunesIdsWhoseBooksAreGone() {
        runBlocking {
            awaitSuccess()
            viewModel.toggleSelected("b1")
            viewModel.toggleSelected("b2")
            withTimeout(5_000) {
                viewModel.uiState.first { it.selectedIds == setOf("b1", "b2") }
            }
            // b1 disappears from the library entirely (external removal).
            db.bookDao().deleteById("b1")
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data.orEmpty()
                    books.none { it.id == "b1" } && state.selectedIds.none { it == "b1" }
                }
            }
        }
    }

    private fun settle() {
        repeat(10) { Thread.sleep(25) }
    }

    private suspend fun awaitSuccess() {
        withTimeout(5_000) {
            viewModel.uiState.first { it.books is ResultState.Success }
        }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook(id: String, title: String) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1,
        storedPath = "/data/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = null,
        totalWords = null,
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

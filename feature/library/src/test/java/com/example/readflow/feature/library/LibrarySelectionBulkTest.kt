package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.library.R as LibraryR

/**
 * RP-155 (F1.4 "multi-select: add to collection, favourite, remove"):
 * the SelectionBar could favourite (always to `true`) and delete, but
 * offered no add-to-collection and no bulk unfavourite — half the spec's
 * multi-select contract.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibrarySelectionBulkTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var viewModel: LibraryViewModel
    private lateinit var collectionId: String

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
            db.bookDao().insert(seedBook("b1", "Bulk One"))
            db.bookDao().insert(seedBook("b2", "Bulk Two"))
            db.bookDao().insert(seedBook("b3", "Bulk Three"))
            collectionId = bookRepository.createCollection("Sci")!!.id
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
    fun bulkOperationsReachEverySelectedBookAndOnlyThose() {
        runBlocking {
            awaitSuccess()

            // Bulk favourite.
            select("b1", "b2")
            viewModel.setFavoritesForSelection(favorite = true)
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data
                    books != null &&
                        books.filter { it.id in setOf("b1", "b2") }.all { it.favorite } &&
                        books.first { it.id == "b3" }.let { !it.favorite } &&
                        state.selectedIds.isEmpty()
                }
            }

            // Bulk unfavourite (RP-155: the bar never offered it).
            select("b1", "b2")
            viewModel.setFavoritesForSelection(favorite = false)
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data
                    books != null &&
                        books.filter { it.id in setOf("b1", "b2") }.none { it.favorite } &&
                        state.selectedIds.isEmpty()
                }
            }

            // Add the whole selection to a collection; b3 stays out.
            select("b1", "b2")
            viewModel.addSelectionToCollection(collectionId)
            withTimeout(5_000) {
                bookRepository.observeBookIdsOfCollection(collectionId).first()
                    .let { "b1" in it && "b2" in it && "b3" !in it }
            }
            withTimeout(5_000) { viewModel.uiState.first { it.selectedIds.isEmpty() } }

            // Re-adding existing members is idempotent (no PK explosion).
            select("b1", "b2")
            viewModel.addSelectionToCollection(collectionId)
            withTimeout(5_000) { viewModel.uiState.first { it.selectedIds.isEmpty() } }
        }
    }

    @Test
    fun selectionBarKnowsAllFavouriteAndOffersAddToCollection() {
        runBlocking {
            bookRepository.setFavorite("b1", true)
            awaitSuccess()
            select("b1")
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // The only selected book is already a favourite → the star must
        // offer the UNfavourite action, not favourite-again.
        val unfavLabel = context.getString(LibraryR.string.library_selection_unfavorite)
        compose.onNodeWithContentDescription(unfavLabel).assertExists()
        compose.onNodeWithContentDescription(unfavLabel).performClick()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data
                    books != null &&
                        books.first { it.id == "b1" }.let { !it.favorite } &&
                        state.selectedIds.isEmpty()
                }
            }
        }
        compose.waitForIdle()
        compose
            .onNodeWithContentDescription(context.getString(LibraryR.string.library_selection_add_to_collection))
            .assertDoesNotExist()

        // Reselect → add-to-collection affordance → pick the collection.
        runBlocking {
            select("b1")
        }
        compose.waitForIdle()
        val addLabel = context.getString(LibraryR.string.library_selection_add_to_collection)
        compose.onNodeWithContentDescription(addLabel).assertExists()
        compose.onNodeWithContentDescription(addLabel).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sci").assertExists().performClick()
        runBlocking {
            withTimeout(5_000) {
                bookRepository.observeBookIdsOfCollection(collectionId).first().let { "b1" in it }
            }
            withTimeout(5_000) { viewModel.uiState.first { it.selectedIds.isEmpty() } }
        }
        compose.waitForIdle()
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun awaitSuccess() {
        withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
    }

    private suspend fun select(vararg ids: String) {
        ids.forEach { viewModel.toggleSelected(it) }
        withTimeout(5_000) {
            viewModel.uiState.first { it.selectedIds.containsAll(ids.toList()) }
        }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook(id: String, title: String) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = title,
        author = "Bulk Author",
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

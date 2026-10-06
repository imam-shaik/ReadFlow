package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.library.R as LibraryR

/**
 * RP-158: a failing library query was swallowed by
 * `booksFlow.catch { emit(emptyList()) }` — the UI then showed "No books
 * yet" (an import CTA) for a database failure, with no retry. The failure
 * must surface as `ResultState.Error(retryable)` with a retry affordance.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryDbFailureTest {

    @get:Rule
    val compose = createComposeRule()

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
        runBlocking { db.bookDao().insert(seedBook()) }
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
    fun databaseFailureSurfacesAsRetryableErrorNotNoBooks() {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
        }

        // Sabotage the next re-query: drop the table (FKs off so the child
        // reading_position rows don't block the drop). Changing the query
        // re-subscribes booksFlow, so the SELECT runs against the broken
        // schema instead of silently returning nothing.
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = OFF")
        db.openHelper.writableDatabase.execSQL("DROP TABLE books")
        viewModel.setQuery("after-the-drop")

        val state = runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Error }
            }
        }
        val error = state.books as ResultState.Error
        assertTrue("a database failure must stay retryable", error.retryable)

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithText(context.getString(LibraryR.string.library_error_title))
            .assertExists()
        compose.onNodeWithText(context.getString(LibraryR.string.library_load_failed_body))
            .assertExists()

        // Retry re-subscribes against the still-broken schema and must land
        // in a fresh Error — not crash and not flip to "No books yet".
        compose.onNodeWithText(context.getString(LibraryR.string.library_retry)).performClick()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Error && it.books !== error }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(LibraryR.string.library_error_title))
            .assertExists()
    }

    // ---- helpers ------------------------------------------------------------

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = "b1",
        title = "Db Failure Book",
        author = "Db Author",
        format = "PDF",
        sha256 = "hash-db",
        sizeBytes = 1L,
        storedPath = "/db.pdf",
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

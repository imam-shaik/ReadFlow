package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.library.R as LibraryR

/**
 * RP-154 (F1.4): the "Continue reading" section — reading books, most
 * recently opened first, as a horizontal section above "All books".
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryContinueReadingTest {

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
        runBlocking {
            db.bookDao().insert(seedBook("newer", "Newer Book", status = "READING", lastOpenedAt = 300L))
            db.bookDao().insert(seedBook("older", "Older Book", status = "READING", lastOpenedAt = 100L))
            db.bookDao().insert(seedBook("done", "Finished Book", status = "COMPLETED", lastOpenedAt = 900L))
            db.bookDao().insert(seedBook("fresh", "Fresh Book", status = "NOT_STARTED", lastOpenedAt = null))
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
    fun continueReadingSectionIsRecencyOrderedAndRendersWithPurposeLabel() {
        val state = runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    it.books is ResultState.Success && it.continueReading.isNotEmpty()
                }
            }
        }
        // Newest first; the finished book (newest open of all) and the
        // never-started book are out of the section.
        assertEquals(listOf("newer", "older"), state.continueReading.map { it.id })

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithText(context.getString(LibraryR.string.library_continue_reading))
            .assertExists()
        compose
            .onNodeWithContentDescription(
                context.getString(LibraryR.string.library_continue_reading_open, "Newer Book"),
            )
            .assertExists()
    }

    @Test
    fun continueCard_rendersThroughTheSharedBookCard() {
        // RP-173: the §7.1 BookCard shipped in core:ui but the continue card
        // hand-rolled its own layout (no author, no format chip). Assertions
        // are scoped to the continue card's purpose label, so only content
        // INSIDE that card counts. (Red first: author/chip text did not exist
        // in the card — see rp173-red-lib.txt.)
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    it.books is ResultState.Success && it.continueReading.isNotEmpty()
                }
            }
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val newerCard = compose.onNodeWithContentDescription(
            context.getString(LibraryR.string.library_continue_reading_open, "Newer Book"),
        )
        newerCard.assert(hasText("Continue Author"))
        newerCard.assert(hasText("PDF"))
        newerCard.assert(hasText("Newer Book"))
    }

    // ---- helpers ------------------------------------------------------------

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook(
        id: String,
        title: String,
        status: String,
        lastOpenedAt: Long?,
    ) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = title,
        author = "Continue Author",
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 10,
        totalWords = 1_000,
        status = status,
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = lastOpenedAt,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

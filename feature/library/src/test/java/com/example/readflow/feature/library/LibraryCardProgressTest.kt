package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionEntity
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

/**
 * RP-165 (F1.5): the book card contract is "cover, title, format chip,
 * progress bar, `107 / 254 pages · 42 % · 147 left`" — the library card
 * shipped the text label but no progress bar, and the shared
 * ProgressBarWithLabel (spec 7.1) was unused outside the stats screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryCardProgressTest {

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
            db.bookDao().insert(readingBook())
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = "reading",
                    locationJson = "{}",
                    currentPage = READING_PAGE,
                    fraction = READING_PAGE.toFloat() / READING_TOTAL,
                    furthestPage = READING_PAGE,
                    updatedAt = 1L,
                ),
            )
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
    fun readingBookCardShowsSharedProgressBarWithLabel() {
        runBlocking { awaitSuccess() }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val label = context.getString(
            com.example.readflow.feature.library.R.string.book_card_progress_pages,
            READING_PAGE,
            READING_TOTAL,
            42,
            READING_TOTAL - READING_PAGE,
        )

        // The shared 7.1 component renders the bar at the book's fraction…
        compose
            .onNode(
                hasProgressBarRangeInfo(
                    ProgressBarRangeInfo(
                        current = READING_PAGE.toFloat() / READING_TOTAL,
                        range = 0f..1f,
                    ),
                ),
                useUnmergedTree = true,
            )
            .assertExists()
        // …tagged for card-level assertions…
        compose.onNodeWithTag(CARD_PROGRESS_TAG, useUnmergedTree = true).assertExists()
        // …and announced exactly once (the component's own semantics).
        compose
            .onAllNodesWithContentDescription(label, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .let { nodes ->
                org.junit.Assert.assertEquals(
                    "the progress label must be announced exactly once",
                    1,
                    nodes.size,
                )
            }
        // …and the label text renders inside the bar itself.
        compose.onNodeWithTag(CARD_PROGRESS_TAG).assert(hasText(label))

        // The card no longer folds the label into its own contentDescription
        // (the bar announces it) — otherwise TalkBack would read it twice.
        compose
            .onNodeWithContentDescription("Reading Book, Author", useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun unstartedBookCardHasNoProgressBar() {
        runBlocking {
            db.bookDao().insert(unstartedBook())
            awaitSuccess()
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithTag(CARD_PROGRESS_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(notStarted).assertExists()
    }

    // ---- helpers ------------------------------------------------------------

    private val notStarted: String
        get() = context.getString(R.string.book_not_started)

    private suspend fun awaitSuccess() {
        withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun readingBook() = BookEntity(
        id = "reading",
        title = "Reading Book",
        author = "Author",
        format = "PDF",
        sha256 = "hash-reading",
        sizeBytes = 1L,
        storedPath = "/reading.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = READING_TOTAL,
        // Zero words -> zero minutes -> the card uses the pages-only label,
        // which keeps the expected string deterministic in this test.
        totalWords = 0,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private fun unstartedBook() = BookEntity(
        id = "fresh",
        title = "Fresh Book",
        author = null,
        format = "EPUB",
        sha256 = "hash-fresh",
        sizeBytes = 1L,
        storedPath = "/fresh.epub",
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

    private companion object {
        const val READING_PAGE = 107
        const val READING_TOTAL = 254
    }
}

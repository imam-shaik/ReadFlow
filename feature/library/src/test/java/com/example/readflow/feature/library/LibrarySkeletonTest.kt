package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-164 (F1.5/F2): not-yet-indexed books showed "Not started" and a bare
 * file icon where the spec wants skeletons - a skeleton for the page counts
 * that updates live when the indexer fills them in, and a shimmer placeholder
 * on the cover while it is still generating.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibrarySkeletonTest {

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
        runBlocking { db.bookDao().insert(pendingBook()) }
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
    fun pendingBookShowsSkeletonsThenLiveUpdateWhenIndexed() {
        runBlocking { awaitSuccess() }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // F1.5: page counts are a skeleton, never a premature "Not started".
        compose.onNodeWithTag(COUNT_SKELETON_TAG, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(notStarted).assertDoesNotExist()

        // F2: the cover is still generating - shimmer, not the bare icon.
        compose.onNodeWithTag(COVER_SHIMMER_TAG, useUnmergedTree = true).assertExists()

        // The indexer finishes: live update - real text replaces the
        // skeleton and the cover falls back to the static tile (no cover
        // was generated in this test).
        runBlocking {
            db.bookDao().updateIndex(
                id = "b1",
                totalPages = 10,
                totalWords = 1_000,
                state = IndexState.READY.name,
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(COUNT_SKELETON_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty() &&
                compose
                    .onAllNodesWithText(notStarted)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        compose.onNodeWithTag(COVER_SHIMMER_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun indexedBookShowsRealTextWithoutSkeletons() {
        runBlocking {
            db.bookDao().updateIndex(
                id = "b1",
                totalPages = 10,
                totalWords = 1_000,
                state = IndexState.READY.name,
            )
            awaitSuccess()
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithTag(COUNT_SKELETON_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag(COVER_SHIMMER_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(notStarted).assertExists()
    }

    @Test
    fun midIndexProgressShowsLiveTextNotSkeleton() {
        runBlocking {
            db.bookDao().setIndexProgress("b1", position = 3, total = 12)
            awaitSuccess()
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // While the indexer reports progress the live label wins over the
        // skeleton (the skeleton is for counts that do not exist yet).
        compose.onNodeWithTag(COUNT_SKELETON_TAG, useUnmergedTree = true).assertDoesNotExist()
        compose
            .onNodeWithText(context.getString(R.string.book_card_indexing, 3, 12))
            .assertExists()
    }

    // ---- helpers ------------------------------------------------------------

    /** Resource-resolved, never a hardcoded literal (strings live in resources). */
    private val notStarted: String
        get() = context.getString(R.string.book_not_started)

    private suspend fun awaitSuccess() {
        withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun pendingBook() = com.example.readflow.data.local.BookEntity(
        id = "b1",
        title = "Pending Book",
        author = "Author",
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 0,
        totalWords = 0,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.PENDING.name,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

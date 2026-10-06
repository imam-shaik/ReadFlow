package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
import com.example.readflow.model.BookFormat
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
 * RP-167 (N7 / Design §108): touch targets must be ≥48 dp — "24 dp visual
 * icon in a 48 dp container". The favourite toggle shipped a raw 20 dp
 * clickable icon and the Material FilterChips are 32 dp tall.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryTouchTargetTest {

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
    fun favoriteToggleTouchTargetIsAtLeast48dp() {
        runBlocking {
            db.bookDao().insert(book(favorite = true))
            awaitSuccess()
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val unfav = context.getString(R.string.book_action_unfavorite)
        compose.onNodeWithContentDescription(unfav).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription(unfav).assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun statusFilterChipTouchTargetIsAtLeast48dp() {
        runBlocking {
            db.bookDao().insert(book(favorite = false))
            awaitSuccess()
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val all = context.getString(R.string.library_filter_all)
        compose.onNodeWithContentDescription(all).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription(all).assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun formatFilterChipTouchTargetIsAtLeast48dp() {
        runBlocking {
            db.bookDao().insert(book(favorite = false))
            awaitSuccess()
            // Format chips only exist once the facet is active (RP-153).
            viewModel.toggleFormatFilter(BookFormat.PDF)
            withTimeout(5_000) {
                viewModel.uiState.first { it.formats == setOf(BookFormat.PDF) }
            }
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose
            .onNodeWithTag(FORMAT_FILTER_CHIP_TAG_PREFIX + BookFormat.PDF.name)
            .assertHeightIsAtLeast(48.dp)
        compose
            .onNodeWithTag(FORMAT_FILTER_CHIP_TAG_PREFIX + BookFormat.PDF.name)
            .assertWidthIsAtLeast(48.dp)
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun awaitSuccess() {
        withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun book(favorite: Boolean) = BookEntity(
        id = "b1",
        title = "Touch Book",
        author = null,
        format = "PDF",
        sha256 = "hash-touch",
        sizeBytes = 1L,
        storedPath = "/touch.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 0,
        totalWords = 0,
        status = "NOT_STARTED",
        favorite = favorite,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

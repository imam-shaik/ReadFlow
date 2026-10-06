package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-172: collection CRUD was dead API — `LibraryViewModel.createCollection`
 * and `deleteCollection` had no UI, rename did not exist at all, and the
 * collections menu was hidden entirely on a library with zero collections
 * (so create had no entry point either). The lifecycle: create a collection,
 * filter to it, rename it, delete it — the active filter must clear and the
 * empty reason must fall back to the Import CTA (RP-170 interplay).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryCollectionManageTest {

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
            coverRegenerator = object : BookCoverRegenerator {
                override suspend fun regenerateFor(bookId: String) = Unit
            },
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
    fun createRenameDelete_lifecycle() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // Create: the menu must be reachable even with ZERO collections.
        compose.onNodeWithContentDescription(
            context.getString(com.example.readflow.feature.library.R.string.library_collections),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_new),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(COLLECTION_NAME_FIELD_TAG).performTextInput("Sci-Fi")
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.book_detail_new_collection_create),
        ).performClick()
        val created = awaitUi("collection created") { it.collections.size == 1 }
        assertEquals("Sci-Fi", created.collections[0].name)
        assertNull(created.collectionFilterId)

        // Filter to it: rename/delete become available for the active one.
        compose.onNodeWithContentDescription(
            context.getString(com.example.readflow.feature.library.R.string.library_collections),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sci-Fi").performClick()
        val filtered = awaitUi("collection filter active") {
            it.collectionFilterId == created.collections[0].id &&
                it.books is ResultState.Empty &&
                (it.books as ResultState.Empty).reason == EmptyReason.NO_RESULTS
        }
        assertEquals(EmptyReason.NO_RESULTS, (filtered.books as ResultState.Empty).reason)

        // Rename: dialog opens pre-filled, the new name wins everywhere.
        compose.onNodeWithContentDescription(
            context.getString(com.example.readflow.feature.library.R.string.library_collections),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_rename),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(COLLECTION_NAME_FIELD_TAG).performTextClearance()
        compose.onNodeWithTag(COLLECTION_NAME_FIELD_TAG).performTextInput("Science Fiction")
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_rename_save),
        ).performClick()
        val renamed = awaitUi("collection renamed") {
            it.collections.size == 1 && it.collections[0].name == "Science Fiction"
        }
        assertEquals(created.collections[0].id, renamed.collectionFilterId)
        assertEquals(created.collections[0].id, renamed.collections[0].id)

        // Delete: collection gone, filter cleared, Import CTA back (RP-170).
        compose.onNodeWithContentDescription(
            context.getString(com.example.readflow.feature.library.R.string.library_collections),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_delete),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_delete_title),
        ).assertExists()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_delete),
        ).performClick()
        val deleted = awaitUi("collection deleted") {
            it.collections.isEmpty() &&
                it.collectionFilterId == null &&
                it.books is ResultState.Empty &&
                (it.books as ResultState.Empty).reason == EmptyReason.NO_BOOKS
        }
        assertNull(deleted.collectionFilterId)
        assertEquals(EmptyReason.NO_BOOKS, (deleted.books as ResultState.Empty).reason)
    }

    @Test
    fun createDialog_cancel_leavesTheLibraryUntouched() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithContentDescription(
            context.getString(com.example.readflow.feature.library.R.string.library_collections),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_collection_new),
        ).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(COLLECTION_NAME_FIELD_TAG).performTextInput("Never")
        compose.onNodeWithText(
            context.getString(com.example.readflow.feature.library.R.string.library_remove_cancel),
        ).performClick()
        val state = awaitUi("dialog closed") {
            it.collections.isEmpty() && it.collectionFilterId == null
        }
        assertEquals(EmptyReason.NO_BOOKS, (state.books as ResultState.Empty).reason)
    }

    /**
     * Drains the composed UI every poll (suspending waits starve Robolectric's
     * paused main looper — RP-171) and reads the ViewModel state directly.
     */
    private fun awaitUi(
        what: String,
        predicate: (LibraryUiState) -> Boolean,
    ): LibraryUiState {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val state = viewModel.uiState.value
            if (predicate(state)) return state
            Thread.sleep(25)
        }
        throw AssertionError("timed out waiting for $what; uiState=${viewModel.uiState.value}")
    }
}

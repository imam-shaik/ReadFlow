package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
import com.example.readflow.model.BookFormat
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.IndexState
import com.example.readflow.model.LibraryFilter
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
 * RP-146: the zero-results trap. Search and the filter row lived inside
 * `if (state.books is ResultState.Success)`, so the moment a query or filter
 * produced no matches the chrome vanished with the list — and with it every
 * way to undo the query or filter that caused the dead end.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryZeroResultsTrapTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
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
            db.bookDao().insert(seedBook())
            db.bookDao().insert(seedBook(id = "b2", title = EPUB_BOOK_TITLE, format = "EPUB"))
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
    fun searchFieldSurvivesZeroResultsAndTheClearActionRestoresTheList() {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
            viewModel.setQuery(QUERY)
            withTimeout(5_000) {
                viewModel.uiState.first {
                    val books = it.books
                    books is ResultState.Empty && books.reason == EmptyReason.NO_RESULTS
                }
            }
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // The trap: both used to disappear with the Success-only chrome.
        compose.onNodeWithText(QUERY).assertExists()
        compose.onNodeWithText(clearLabel()).assertExists()

        compose.onNodeWithText(clearLabel()).performClick()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    state.query.isEmpty() && state.books is ResultState.Success
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(BOOK_TITLE).assertExists()
    }

    @Test
    fun activeFormatFilterShowsAVisibleChipAndNarrowsTheList() {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
            viewModel.toggleFormatFilter(BookFormat.PDF)
            withTimeout(5_000) {
                viewModel.uiState.first { it.formats == setOf(BookFormat.PDF) }
            }
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // RP-153: the active facet must be visible without opening the menu.
        compose.onNodeWithTag(FORMAT_FILTER_CHIP_TAG_PREFIX + BookFormat.PDF.name)
            .assertIsDisplayed()
        // The list narrowed to the selected format…
        compose.onNodeWithText(EPUB_BOOK_TITLE).assertDoesNotExist()
        compose.onNodeWithText(BOOK_TITLE).assertExists()

        // …and the visible chip removes the facet again.
        compose.onNodeWithTag(FORMAT_FILTER_CHIP_TAG_PREFIX + BookFormat.PDF.name).performClick()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.formats.isEmpty() && it.books is ResultState.Success }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(EPUB_BOOK_TITLE).assertExists()
    }

    // ---- RP-185: ⋮ label + NOT_STARTED status chip ---------------------------

    @Test
    fun rowOverflowMenuIsLabelledForWhatItOpens() {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // The ⋮ button announced "Select books", but the menu it opens has no
        // select action (open / favourite / finish / delete) — the label must
        // describe the menu itself, matching the reader's overflow wording.
        // Every seeded row carries the button: exactly one node per book.
        compose.onAllNodesWithContentDescription(context.getString(LibraryR.string.library_open_menu))
            .assertCountEquals(2)
    }

    @Test
    fun filterRowOffersANotStartedStatusChipThatNarrowsTheList() {
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
            db.bookDao().insert(
                seedBook(id = "b3", title = READING_BOOK_TITLE, status = "READING"),
            )
            withTimeout(5_000) {
                viewModel.uiState.first { state ->
                    val books = (state.books as? ResultState.Success)?.data
                    books != null && books.any { it.title == READING_BOOK_TITLE }
                }
            }
        }

        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val notStartedTag =
            STATUS_FILTER_CHIP_TAG_PREFIX + LibraryFilter.StatusFilter.NOT_STARTED.name
        compose.onNodeWithTag(notStartedTag).assertIsDisplayed()
        compose.onNodeWithTag(notStartedTag).performClick()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    it.statusFilter == LibraryFilter.StatusFilter.NOT_STARTED
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag(notStartedTag).assertIsSelected()
        // The READING seed leaves the list — and its Continue-reading slot —
        // while NOT_STARTED books stay.
        compose.onNodeWithText(READING_BOOK_TITLE).assertDoesNotExist()
        compose.onNodeWithText(BOOK_TITLE).assertExists()
    }

    // ---- helpers ------------------------------------------------------------

    private fun clearLabel(): String =
        context.getString(LibraryR.string.library_clear_filters)

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun seedBook(
        id: String = "b1",
        title: String = BOOK_TITLE,
        format: String = "PDF",
        status: String = "NOT_STARTED",
    ) = com.example.readflow.data.local.BookEntity(
        id = id,
        title = title,
        author = "Trap Author",
        format = format,
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.${format.lowercase()}",
        readablePath = null,
        coverPath = null,
        totalPages = 10,
        totalWords = 1_000,
        // Default NOT_STARTED: these fixtures exist to test the zero-results
        // trap and the format facet, and a READING seed would also surface in
        // F1.4's "Continue reading" section — putting the title in two nodes.
        // RP-185's filter test opts into READING on purpose (seedBook(status)).
        status = status,
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private companion object {
        const val QUERY = "zzz-no-such-book"
        const val BOOK_TITLE = "Deep Search Book"
        const val EPUB_BOOK_TITLE = "Epub Format Book"
        const val READING_BOOK_TITLE = "Slow Reading Book"
    }
}

package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-168: (a) card math/date labels are precomputed in the ViewModel once
 * per book-list emission — not re-run in every row recomposition;
 * (b) the search field is debounced (300 ms) before the query hits the
 * repository, while the field itself updates per keystroke.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryPerfDebounceTest {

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
    fun cardMetaIsPrecomputedAndCachedPerBookList() {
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
            val state = withTimeout(5_000) {
                viewModel.uiState.first { it.books is ResultState.Success }
            }
            val firstMap = state.cardMeta
            val meta = firstMap["reading"]!!
            assertEquals(42, meta.percent)
            assertEquals(READING_TOTAL - READING_PAGE, meta.pagesLeft)
            assertEquals(0, meta.minutesLeft)
            assertEquals(expectedDateLabel(), meta.dateLabel)

            // An unrelated state change re-emits uiState over the SAME book
            // list — the meta map must be reused, not recomputed.
            viewModel.setSort(LibraryFilter.Sort.ADDED)
            val next = withTimeout(5_000) {
                viewModel.uiState.first { it.sort == LibraryFilter.Sort.ADDED }
            }
            assertSame("cardMeta must be computed once per book list", firstMap, next.cardMeta)
        }
    }

    @Test
    fun typingSearchFiltersOnlyAfterTheDebounce() {
        runBlocking {
            db.bookDao().insert(book("a", "Alpha Book"))
            db.bookDao().insert(book("b", "Beta Book"))
            withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        compose.onNode(hasSetTextAction()).performTextInput("Beta")

        // Give an eager (undebounced) implementation time to reach Room …
        Thread.sleep(120)
        compose.mainClock.advanceTimeBy(16)

        // The field reacts per keystroke …
        compose.onNode(hasSetTextAction()).assert(hasText("Beta"))
        // … but the list is still the pre-query one.
        compose.onNodeWithText("Alpha Book").assertExists()
        compose.onNodeWithText("Beta Book").assertExists()

        // Cross the debounce window; the query may now hit the repository.
        compose.mainClock.advanceTimeBy(SEARCH_DEBOUNCE_MS)
        Thread.sleep(120)
        compose.mainClock.advanceTimeBy(16)

        compose.onNodeWithText("Alpha Book").assertDoesNotExist()
        compose.onNodeWithText("Beta Book").assertExists()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun emptyQueryClearsImmediatelyWithoutWaitingForTheDebounce() {
        runBlocking {
            db.bookDao().insert(book("a", "Alpha Book"))
            withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
        }
        viewModel.setQuery("zzz")
        runBlocking {
            val empty = withTimeout(5_000) {
                viewModel.uiState.first {
                    it.books is ResultState.Empty && it.books.reason == EmptyReason.NO_RESULTS
                }
            }
            assertEquals("zzz", empty.query)
            // Clearing applies at once: no debounce may sit in front of "".
            viewModel.setQuery("")
            val cleared = withTimeout(5_000) {
                viewModel.uiState.first {
                    it.books is ResultState.Success && it.query.isEmpty()
                }
            }
            assertEquals(1, (cleared.books as ResultState.Success).data.size)
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun expectedDateLabel(): String =
        DATE_FORMATTER.format(
            java.time.Instant.ofEpochMilli(IMPORTED_AT).atZone(java.time.ZoneId.systemDefault()),
        )

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private fun readingBook() = BookEntity(
        id = "reading",
        title = "Reading Book",
        author = null,
        format = "PDF",
        sha256 = "hash-reading",
        sizeBytes = 1L,
        storedPath = "/reading.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = READING_TOTAL,
        totalWords = 0,
        status = "READING",
        favorite = false,
        importedAt = IMPORTED_AT,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private fun book(id: String, title: String) = BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 0,
        totalWords = 0,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = IMPORTED_AT,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private companion object {
        const val READING_PAGE = 107
        const val READING_TOTAL = 254
        const val IMPORTED_AT = 1L
    }
}

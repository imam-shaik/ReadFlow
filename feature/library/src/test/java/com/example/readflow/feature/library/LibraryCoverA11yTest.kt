package com.example.readflow.feature.library

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import java.io.File
import java.util.Base64

/**
 * RP-166 (a11y spec, BUILD_PLAN L417): "content descriptions on cover images
 * (`Cover of {title}`)". The card covers shipped `contentDescription = null`
 * — TalkBack skipped the image entirely. The PENDING shimmer stays
 * decorative (RP-164 decision): it is a placeholder, not a cover.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryCoverA11yTest {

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
    fun imageCoverAnnouncesCoverOfTitle() {
        runBlocking {
            db.bookDao().insert(
                book(id = "img", title = "Image Book", coverPath = tinyPngFile().absolutePath),
            )
            awaitSuccess()
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Cover of Image Book").assertExists()
    }

    @Test
    fun fallbackCoverAnnouncesCoverOfTitle() {
        runBlocking {
            db.bookDao().insert(book(id = "plain", title = "Plain Book", coverPath = null))
            awaitSuccess()
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Cover of Plain Book").assertExists()
    }

    @Test
    fun pendingCoverShimmerStaysDecorative() {
        runBlocking {
            db.bookDao().insert(
                book(
                    id = "pending",
                    title = "Pending Book",
                    coverPath = null,
                    indexState = IndexState.PENDING.name,
                ),
            )
            awaitSuccess()
        }
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // A placeholder that will become the cover is not the cover yet —
        // the card keeps announcing title/progress instead (RP-164).
        compose
            .onNodeWithContentDescription("Cover of Pending Book", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun awaitSuccess() {
        withTimeout(5_000) { viewModel.uiState.first { it.books is ResultState.Success } }
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    /** 1×1 transparent PNG so Coil has a real file to load. */
    private fun tinyPngFile(): File {
        val bytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==",
        )
        val file = File(context.cacheDir, "cover-a11y-test.png")
        file.writeBytes(bytes)
        return file
    }

    private fun book(
        id: String,
        title: String,
        coverPath: String?,
        indexState: String = IndexState.READY.name,
    ) = BookEntity(
        id = id,
        title = title,
        author = null,
        format = "PDF",
        sha256 = "hash-$id",
        sizeBytes = 1L,
        storedPath = "/$id.pdf",
        readablePath = null,
        coverPath = coverPath,
        totalPages = 0,
        totalWords = 0,
        status = "NOT_STARTED",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = indexState,
        indexProgress = null,
        indexProgressTotal = null,
    )
}

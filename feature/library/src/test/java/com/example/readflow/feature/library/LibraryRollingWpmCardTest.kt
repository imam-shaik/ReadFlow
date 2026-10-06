package com.example.readflow.feature.library

import android.content.Context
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
import com.example.readflow.data.local.SessionEntity
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.worker.BookCoverRegenerator
import com.example.readflow.data.worker.IndexScheduler
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressMath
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-182: library card time-left must use the user's rolling WPM (median of
 * recent sessions via SessionRecorder), not the hardcoded 230 default.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryRollingWpmCardTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase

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
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    @Test
    fun cardMinutesLeft_usesRollingSessionWpm_notTheHardcodedDefault() {
        runBlocking {
            // 1000 words left; sessions at 300 wpm → rolling median 300.
            // ceil(1000/300) = 4. The hardcoded 230 default would give 5.
            db.bookDao().insert(
                BookEntity(
                    id = "pace",
                    title = "Pace Book",
                    author = null,
                    format = "PDF",
                    sha256 = "hash-pace",
                    sizeBytes = 1L,
                    storedPath = "/pace.pdf",
                    readablePath = null,
                    coverPath = null,
                    totalPages = 100,
                    totalWords = TOTAL_WORDS,
                    status = "READING",
                    favorite = false,
                    importedAt = 1L,
                    lastOpenedAt = null,
                    languageTag = null,
                    indexState = IndexState.READY.name,
                    indexProgress = null,
                    indexProgressTotal = null,
                ),
            )
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = "pace",
                    locationJson = "{}",
                    currentPage = 0,
                    fraction = 0f,
                    furthestPage = 0,
                    updatedAt = 1L,
                ),
            )
            insertSession(id = "s1", startedAt = 3L, avgWpm = ROLLING_WPM)
            insertSession(id = "s2", startedAt = 2L, avgWpm = ROLLING_WPM)
            insertSession(id = "s3", startedAt = 1L, avgWpm = ROLLING_WPM)

            val bookRepository = BookRepository(
                db.bookDao(),
                db.readingPositionDao(),
                db.annotationDao(),
                db.sessionDao(),
                db.collectionDao(),
                db,
                FileStore(context),
            )
            val viewModel = LibraryViewModel(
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

            val expectedMinutes = ProgressMath.timeLeftMinutes(TOTAL_WORDS, ROLLING_WPM)
            assertEquals(4, expectedMinutes)
            val state = withTimeout(10_000) {
                viewModel.uiState.first { ui ->
                    (ui.books is ResultState.Success) &&
                        ui.cardMeta["pace"]?.minutesLeft == expectedMinutes
                }
            }
            assertEquals(expectedMinutes, state.cardMeta["pace"]!!.minutesLeft)
        }
    }

    @Test
    fun cardMinutesLeft_fallsBackToDefaultWpm_withoutSessions() {
        runBlocking {
            db.bookDao().insert(
                BookEntity(
                    id = "nosession",
                    title = "No Session Book",
                    author = null,
                    format = "PDF",
                    sha256 = "hash-nosession",
                    sizeBytes = 1L,
                    storedPath = "/nosession.pdf",
                    readablePath = null,
                    coverPath = null,
                    totalPages = 100,
                    totalWords = TOTAL_WORDS,
                    status = "READING",
                    favorite = false,
                    importedAt = 1L,
                    lastOpenedAt = null,
                    languageTag = null,
                    indexState = IndexState.READY.name,
                    indexProgress = null,
                    indexProgressTotal = null,
                ),
            )
            val bookRepository = BookRepository(
                db.bookDao(),
                db.readingPositionDao(),
                db.annotationDao(),
                db.sessionDao(),
                db.collectionDao(),
                db,
                FileStore(context),
            )
            val viewModel = LibraryViewModel(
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

            val expected = ProgressMath.timeLeftMinutes(
                TOTAL_WORDS,
                com.example.readflow.model.ReadingPace.WPM_DEFAULT,
            )
            val state = withTimeout(10_000) {
                viewModel.uiState.first { ui ->
                    (ui.books is ResultState.Success) &&
                        ui.cardMeta["nosession"]?.minutesLeft == expected
                }
            }
            assertEquals(expected, state.cardMeta["nosession"]!!.minutesLeft)
        }
    }

    private fun insertSession(id: String, startedAt: Long, avgWpm: Int) = runBlocking {
        db.sessionDao().insert(
            SessionEntity(
                id = id,
                bookId = "pace",
                startedAt = startedAt,
                activeMs = 60_000L,
                pagesAdvanced = 1,
                uniquePagesRead = 1,
                wordsRead = 500,
                mode = "PAGE",
                localDate = "2026-10-06",
                zoneId = "UTC",
                avgWpm = avgWpm,
            ),
        )
    }

    private object NoopRegenerator : BookCoverRegenerator {
        override suspend fun regenerateFor(bookId: String) = Unit
    }

    private companion object {
        const val TOTAL_WORDS = 1000
        const val ROLLING_WPM = 300
    }
}

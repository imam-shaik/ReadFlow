package com.example.readflow.feature.library

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.worker.ImportWorker
import com.example.readflow.data.worker.IndexScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.example.readflow.feature.library.R as LibraryR
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * RP-171: import messages must be LIVE in the UI — the "Importing." banner
 * never existed (dead resource + unread importInFlight) and the summary
 * sheet's duplicate/failure lines are pinned here against the real
 * ImportWorker pipeline (the row's "duplicate-import UI" acceptance).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryImportSummaryUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var viewModel: LibraryViewModel

    /** Fresh gate per batch — holds the worker mid-run until the test releases it. */
    private val gates = mutableListOf<CountDownLatch>()
    private val registeredUris = mutableListOf<Uri>()
    private val pdfBytes = "%PDF-1.7 content".toByteArray()

    private class GatedInputStream(
        private val gate: CountDownLatch,
        private val payload: ByteArray,
    ) : InputStream() {
        private var opened = false
        private var pos = 0

        private fun awaitGate() {
            if (!opened) {
                gate.await(10, TimeUnit.SECONDS)
                opened = true
            }
        }

        override fun read(): Int {
            awaitGate()
            if (pos >= payload.size) return -1
            return payload[pos].toInt() and 0xFF.also { pos++ }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            awaitGate()
            if (pos >= payload.size) return -1
            val n = minOf(len, payload.size - pos)
            System.arraycopy(payload, pos, b, off, n)
            pos += n
            return n
        }
    }

    private val factory: WorkerFactory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? =
            if (workerClassName == ImportWorker::class.java.name) {
                ImportWorker(
                    appContext,
                    workerParameters,
                    BookImporter(appContext, FileStore(appContext), db.bookDao(), SettingsRepository(appContext)),
                    IndexScheduler(appContext),
                )
            } else {
                null
            }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setWorkerFactory(factory)
                .setExecutor(SynchronousExecutor())
                .build(),
        )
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
            importIntentBus = com.example.readflow.data.importer.ImportIntentBus(),
            indexScheduler = IndexScheduler(context),
            settingsRepository = SettingsRepository(context),
            coverRegenerator = object : com.example.readflow.data.worker.BookCoverRegenerator {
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
        gates.forEach { it.countDown() }
        db.close()
    }

    @Test
    fun duplicateImportBatch_showsTheDuplicateSummaryLines() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // First batch: the PDF is new — "1 added". Gated so the WorkManager
        // collector observes the ENQUEUED/RUNNING emission before the worker
        // can finish — issue #1's runId guard suppresses summaries for runs
        // whose live state the session never saw.
        val (uri1, gate1) = gatedUri()
        beginGatedImport(uri1)
        gate1.countDown()
        val first = awaitUi("first import summary") { it.importSummary != null }
        assertEquals(1, first.importSummary!!.added)
        assertEquals(0, first.importSummary!!.duplicates)
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(LibraryR.string.library_summary_added, 1)).assertExists()
        viewModel.consumeImportSummary()
        compose.waitForIdle()

        // Second batch with the SAME bytes — the duplicate-import UI.
        val (uri2, gate2) = gatedUri()
        beginGatedImport(uri2)
        gate2.countDown()
        val second = awaitUi("second import summary") { it.importSummary != null }
        assertEquals(0, second.importSummary!!.added)
        assertEquals(1, second.importSummary!!.duplicates)
        compose.waitForIdle()
        compose.onNodeWithText(
            context.getString(LibraryR.string.library_summary_added, 0),
        ).assertExists()
        compose.onNodeWithText(
            context.getString(LibraryR.string.library_summary_duplicates, 1),
        ).assertExists()
        compose.onNodeWithText(context.getString(LibraryR.string.library_summary_done)).assertExists()
        viewModel.consumeImportSummary()
    }

    @Test
    fun inFlightImport_showsTheImportingBanner_untilTheBatchFinishes() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val (uri, gate) = gatedUri()
        beginGatedImport(uri)
        compose.waitForIdle()
        compose.onNodeWithTag(IMPORT_PROGRESS_TAG).assertExists()
        compose.onNodeWithText(context.getString(LibraryR.string.library_importing)).assertExists()

        gate.countDown()
        awaitUi("import summary") { it.importSummary != null }
        compose.waitForIdle()
        compose.onNodeWithTag(IMPORT_PROGRESS_TAG).assertDoesNotExist()
        compose.onNodeWithText(context.getString(LibraryR.string.library_importing)).assertDoesNotExist()
        viewModel.consumeImportSummary()
    }

    @Test
    fun genericImportFailure_reasonComesFromResources() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        val (uri, gate) = gatedThrowingUri()
        beginGatedImport(uri)
        gate.countDown()
        val state = awaitUi("import summary") { it.importSummary != null }
        assertEquals(1, state.importSummary!!.failures.size)
        compose.waitForIdle()
        // RP-171: the generic failure reason must be the shared resource,
        // not the worker's hardcoded English sentinel.
        val reason = context.getString(com.example.readflow.data.R.string.import_failure_generic)
        compose.onNodeWithText(
            context.getString(LibraryR.string.library_summary_failed_reason, reason),
        ).assertExists()
        viewModel.consumeImportSummary()
    }

    /**
     * Starts a gated import and waits until BOTH the ViewModel flag and the
     * underlying WorkManager run are visibly live. Suspending waits starve
     * Robolectric's paused main looper, so updates queued there never arrive —
     * these helpers drain the looper ([compose.waitForIdle]) every iteration.
     */
    private fun beginGatedImport(uri: Uri) {
        viewModel.importBooks(listOf(uri))
        awaitUi("import in flight") { it.importInFlight }
        awaitWorkRunning()
    }

    private fun awaitWorkRunning() {
        val deadline = System.currentTimeMillis() + 10_000
        val workManager = WorkManager.getInstance(context)
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val future = workManager.getWorkInfosForUniqueWork(IndexScheduler.IMPORT_UNIQUE_NAME)
            if (future.isDone && future.get().any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                }
            ) {
                // Give the ViewModel's own import-info collector time to drain
                // the same updates before the gate opens and the run can end.
                repeat(3) {
                    compose.waitForIdle()
                    Thread.sleep(25)
                }
                return
            }
            Thread.sleep(25)
        }
        throw AssertionError("import work never reported ENQUEUED/RUNNING")
    }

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
        val infos = runCatching {
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(IndexScheduler.IMPORT_UNIQUE_NAME)
                .get(2, TimeUnit.SECONDS)
        }.getOrDefault(emptyList())
        val st = viewModel.uiState.value
        throw AssertionError(
            "timed out waiting for $what; infos=" + infos.joinToString { w ->
                "${w.id.toString().take(8)}:${w.state}:out=${w.outputData.keyValueMap}"
            } + "; uiState(inFlight=${st.importInFlight}, summary=${st.importSummary})",
        )
    }

    /** Fresh gate per batch — holds the worker mid-run until the test releases it. */
    private fun gatedUri(): Pair<Uri, CountDownLatch> {
        val gate = CountDownLatch(1)
        gates.add(gate)
        val uri = Uri.parse("content://readflow.test/import/${registeredUris.size}")
        shadowOf(context.contentResolver).registerInputStream(uri, GatedInputStream(gate, pdfBytes))
        registeredUris.add(uri)
        return uri to gate
    }

    /** Escapes runCatching as a non-AppError, hitting the generic failure path. */
    private fun gatedThrowingUri(): Pair<Uri, CountDownLatch> {
        val gate = CountDownLatch(1)
        gates.add(gate)
        val uri = Uri.parse("content://readflow.test/import/throwing")
        shadowOf(context.contentResolver).registerInputStream(uri, object : InputStream() {
            override fun read(): Int {
                gate.await(10, TimeUnit.SECONDS)
                throw IllegalStateException("boom")
            }
        })
        registeredUris.add(uri)
        return uri to gate
    }
}

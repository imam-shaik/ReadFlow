package com.example.readflow.feature.library

import android.content.Context
import android.net.Uri
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * RP-174: the import banner must expose the worker's per-file progress
 * (`ImportWorkInfo.position/total` are published by ImportWorker but were
 * dropped by the ViewModel) — determinate bar when the totals are known,
 * cleared the moment the batch ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryImportProgressTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var viewModel: LibraryViewModel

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
    fun inFlightImport_exposesPositionAndTotal_thenClearsThem() {
        compose.setContent { LibraryScreen(onOpenBook = {}, viewModel = viewModel) }
        compose.waitForIdle()

        // One gated file: ImportWorker publishes position=1/total=1 BEFORE it
        // reads the stream, so the blocked run still reports determinate state.
        val (uri, gate) = gatedUri()
        beginGatedImport(uri)

        val live = awaitUi("import progress") {
            it.importPosition != null && it.importTotal != null
        }
        assertEquals(1, live.importPosition)
        assertEquals(1, live.importTotal)

        // UI pin: the banner bar is determinate at 1/1 (progress = 1f).
        compose.onNodeWithTag(IMPORT_PROGRESS_TAG).assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(current = 1f, range = 0f..1f, steps = 0),
            ),
        )

        gate.countDown()
        awaitUi("import summary") { it.importSummary != null }
        val done = awaitUi("progress cleared") {
            it.importPosition == null && it.importTotal == null
        }
        assertNull(done.importPosition)
        assertNull(done.importTotal)
        compose.waitForIdle()
        compose.onNodeWithTag(IMPORT_PROGRESS_TAG).assertDoesNotExist()
        viewModel.consumeImportSummary()
    }

    // ---- helpers ------------------------------------------------------------

    private fun beginGatedImport(uri: Uri) {
        viewModel.importBooks(listOf(uri))
        awaitUi("import in flight") { it.importInFlight }
        awaitWorkRunning()
    }

    private fun awaitWorkRunning() {
        val deadline = System.currentTimeMillis() + 10_000
        val workManager = androidx.work.WorkManager.getInstance(context)
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val future = workManager.getWorkInfosForUniqueWork(IndexScheduler.IMPORT_UNIQUE_NAME)
            if (future.isDone && future.get().any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                }
            ) {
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
        val st = viewModel.uiState.value
        throw AssertionError(
            "timed out waiting for $what; " +
                "uiState(inFlight=${st.importInFlight}, pos=${st.importPosition}, total=${st.importTotal}, " +
                "summary=${st.importSummary})",
        )
    }

    private fun gatedUri(): Pair<Uri, CountDownLatch> {
        val gate = CountDownLatch(1)
        gates.add(gate)
        val uri = Uri.parse("content://readflow.test/import/${registeredUris.size}")
        shadowOf(context.contentResolver).registerInputStream(uri, GatedInputStream(gate, pdfBytes))
        registeredUris.add(uri)
        return uri to gate
    }
}

package com.example.readflow.data.worker

import android.content.Context
import android.net.Uri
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
import com.example.readflow.data.repository.SettingsRepository
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * RP-019: cancelling an import batch must actually STOP it — pre-fix the loop
 * had no cancellation check between URIs and a CancellationException surfacing
 * as an import failure was swallowed into the `failures` list, so a cancelled
 * worker kept importing the remaining files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportWorkerTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var fileStore: FileStore

    /** Opens the gate only after cancel was issued — holds uri1 mid-copy. */
    private val firstCopyGate = CountDownLatch(1)
    private val registeredUris = mutableListOf<Uri>()

    private val pdfBytes = "%PDF-1.7 content".toByteArray()

    private class GatedInputStream(
        private val gate: CountDownLatch,
        private val payload: ByteArray,
    ) : InputStream() {
        private var opened = false
        private var pos = 0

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

        private fun awaitGate() {
            if (!opened) {
                gate.await(10, TimeUnit.SECONDS)
                opened = true
            }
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
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        fileStore = FileStore(context)
        val config = Configuration.Builder()
            .setWorkerFactory(factory)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    }

    @After
    fun tearDown() {
        firstCopyGate.countDown()
        db.close()
        fileStore.booksDir.deleteRecursively()
    }

    private fun uri(blocking: Boolean): Uri {
        val uri = Uri.parse("content://readflow.test/import/${registeredUris.size}")
        val stream: InputStream = if (blocking) {
            GatedInputStream(firstCopyGate, pdfBytes)
        } else {
            ByteArrayInputStream(pdfBytes)
        }
        shadowOf(context.contentResolver).registerInputStream(uri, stream)
        registeredUris.add(uri)
        return uri
    }

    private fun awaitTerminal(id: java.util.UUID): WorkInfo.State {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val state = androidx.work.WorkManager.getInstance(context).getWorkInfoById(id).get()?.state
            if (state != null && state.isFinished) return state
            Thread.sleep(50)
        }
        error("work did not reach a terminal state in time")
    }

    @Test
    fun cancel_midBatch_stopsImportingRemainingUris() {
        val scheduler = IndexScheduler(context)
        val uris = listOf(
            uri(blocking = true),
            uri(blocking = false),
            uri(blocking = false),
        )
        scheduler.enqueueImport(uris)

        // Wait until the batch is live (uri1 blocked mid-copy), then cancel
        // through the production path (RP-019: cancelImport).
        val deadline = System.currentTimeMillis() + 10_000
        var liveId: java.util.UUID? = null
        while (System.currentTimeMillis() < deadline) {
            val infos = androidx.work.WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(IndexScheduler.IMPORT_UNIQUE_NAME)
                .get(10, TimeUnit.SECONDS)
            liveId = infos.firstOrNull()?.id
            if (infos.any { it.state == WorkInfo.State.RUNNING }) break
            Thread.sleep(50)
        }
        scheduler.cancelImport()
        firstCopyGate.countDown()

        val terminal = awaitTerminal(liveId ?: error("import work never became live"))
        assertEquals("cancelled batch must end CANCELLED", WorkInfo.State.CANCELLED, terminal)

        val imported = kotlinx.coroutines.runBlocking { db.backupDao().allBooks().size }
        assertTrue(
            "cancel must stop the batch — imported $imported of 3 after cancel",
            imported < 3,
        )
    }
}

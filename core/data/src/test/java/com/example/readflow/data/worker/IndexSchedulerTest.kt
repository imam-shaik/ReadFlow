package com.example.readflow.data.worker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-018: a [IndexScheduler.requestIndexing] arriving while a pass is live
 * used to be dropped (ExistingWorkPolicy.KEEP), so books marked PENDING after
 * the running pass snapshotted its work list were never indexed until some
 * later cold start. The scheduler must chain a follow-up pass instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IndexSchedulerTest {

    private lateinit var context: Context
    private lateinit var scheduler: IndexScheduler

    /** Gates every index worker so the first pass stays RUNNING on demand. */
    private val gate = CompletableDeferred<Unit>()

    private class GatedIndexWorker(
        context: Context,
        params: WorkerParameters,
        private val gate: CompletableDeferred<Unit>,
    ) : androidx.work.CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            gate.await()
            return Result.success()
        }
    }

    private val factory: WorkerFactory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? =
            if (workerClassName == BookIndexWorker::class.java.name) {
                GatedIndexWorker(appContext, workerParameters, gate)
            } else {
                null
            }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setWorkerFactory(factory)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        scheduler = IndexScheduler(context)
    }

    @After
    fun tearDown() {
        gate.complete(Unit)
    }

    private fun chainStates(): List<androidx.work.WorkInfo.State> =
        androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(BookIndexWorker.UNIQUE_NAME)
            .get(10, TimeUnit.SECONDS)
            .map { it.state }

    private fun chainIds(): List<java.util.UUID> =
        androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(BookIndexWorker.UNIQUE_NAME)
            .get(10, TimeUnit.SECONDS)
            .map { it.id }

    /** The policy resolves on a WorkManager thread (listener) — poll, don't race it. */
    private fun awaitTrue(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    @Test
    fun requestIndexing_whilePassIsLive_appendsFollowUpPass() {
        scheduler.requestIndexing()
        // First pass is now live (gate holds it: RUNNING/ENQUEUED, never finished).
        awaitTrue {
            chainStates().any { it == androidx.work.WorkInfo.State.RUNNING || it == androidx.work.WorkInfo.State.ENQUEUED }
        }

        // The dropped request (pre-fix KEEP) is exactly the defect: a book
        // imported right now would be marked PENDING with no pass left to read it.
        scheduler.requestIndexing()

        awaitTrue { chainStates().size == 2 }
        assertEquals(
            "a second request while a pass is live must chain a follow-up pass (RP-018)",
            2,
            chainStates().size,
        )
    }

    @Test
    fun requestIndexing_afterChainFinished_startsOneFreshPass() {
        scheduler.requestIndexing()
        gate.complete(Unit)
        runBlocking { withTimeout(10_000) { awaitAllSucceeded() } }
        val finishedIds = chainIds()

        scheduler.requestIndexing()

        // The finished chain is replaced, not appended to — one fresh pass
        // with a new identity (SynchronousExecutor may already have run it).
        awaitTrue { chainIds().none { it in finishedIds } && chainIds().size == 1 }
        assertEquals(
            "a request after completion starts exactly one fresh pass (no stacking)",
            1,
            chainIds().size,
        )
    }

    private suspend fun awaitAllSucceeded() {
        while (true) {
            val states = chainStates()
            if (states.isNotEmpty() && states.all { it == androidx.work.WorkInfo.State.SUCCEEDED }) return
            kotlinx.coroutines.delay(50)
        }
    }
}

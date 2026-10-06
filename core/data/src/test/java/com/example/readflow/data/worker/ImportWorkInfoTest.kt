package com.example.readflow.data.worker

import androidx.work.Data
import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the import-work snapshot mapping (issue #1 + audit fix).
 * The audit caught the P2 defect where a live run's id was reported as a stale
 * SUCCEEDED id, silently swallowing the fresh batch's summary.
 */
class ImportWorkInfoTest {

    private fun info(
        state: WorkInfo.State,
        id: UUID = UUID.randomUUID(),
        output: Map<String, Any> = emptyMap(),
    ): WorkInfo {
        val data = Data.Builder().apply {
            output.forEach { (key, value) ->
                when (value) {
                    is Int -> putInt(key, value)
                    is Array<*> -> putStringArray(key, value.filterIsInstance<String>().toTypedArray())
                }
            }
        }.build()
        // WorkManager 2.12 WorkInfo(Kotlin) ctor: (id, state, tags, outputData, progress, …).
        return WorkInfo(id, state, emptySet(), data, Data.EMPTY, 0, 0)
    }

    @Test
    fun `running batch reports the live run id, not a stale succeeded one`() {
        val stale = info(WorkInfo.State.SUCCEEDED)
        val live = info(WorkInfo.State.RUNNING)

        val snapshot = IndexScheduler.ImportWorkInfo.from(listOf(stale, live))

        assertTrue(snapshot.running)
        assertEquals(live.id, snapshot.runId)
    }

    @Test
    fun `enqueued-only batch counts as running and reports the enqueued id`() {
        val stale = info(WorkInfo.State.SUCCEEDED)
        val queued = info(WorkInfo.State.ENQUEUED)

        val snapshot = IndexScheduler.ImportWorkInfo.from(listOf(stale, queued))

        assertTrue(snapshot.running)
        assertEquals(queued.id, snapshot.runId)
    }

    @Test
    fun `finished work prefers the succeeded entry for the summary replay`() {
        val succeeded = info(WorkInfo.State.SUCCEEDED)
        val failed = info(WorkInfo.State.FAILED)

        val snapshot = IndexScheduler.ImportWorkInfo.from(listOf(failed, succeeded))

        assertFalse(snapshot.running)
        assertEquals(succeeded.id, snapshot.runId)
    }

    @Test
    fun `no work at all reports an honest empty snapshot`() {
        val snapshot = IndexScheduler.ImportWorkInfo.from(emptyList())

        assertFalse(snapshot.running)
        assertNull(snapshot.runId)
        assertNull(snapshot.added)
    }

    @Test
    fun `missing output counts are reported as null (no invented numbers)`() {
        val finished = info(WorkInfo.State.SUCCEEDED)

        val snapshot = IndexScheduler.ImportWorkInfo.from(listOf(finished))

        assertFalse(snapshot.running)
        assertNull(snapshot.added)
        assertNull(snapshot.duplicates)
    }

    @Test
    fun `multiple succeeded entries report the session-seen live run not the first`() {
        // RP-181 gate finding: after a second batch finishes, WorkManager can
        // surface BOTH succeeded runs under the unique name. Picking the first
        // one re-reports the already-shown batch (wrong numbers) and fails the
        // runId guard, so the fresh summary is swallowed.
        val stale = info(
            WorkInfo.State.SUCCEEDED,
            output = mapOf(ImportWorker.KEY_ADDED to 1, ImportWorker.KEY_DUPLICATES to 0),
        )
        val live = info(
            WorkInfo.State.SUCCEEDED,
            output = mapOf(ImportWorker.KEY_ADDED to 0, ImportWorker.KEY_DUPLICATES to 1),
        )

        val snapshot = IndexScheduler.ImportWorkInfo.from(
            listOf(stale, live),
            preferredRunIds = setOf(live.id),
        )

        assertFalse(snapshot.running)
        assertEquals(live.id, snapshot.runId)
        assertEquals(0, snapshot.added)
        assertEquals(1, snapshot.duplicates)
    }

    @Test
    fun `no preference falls back to the first succeeded entry`() {
        val first = info(WorkInfo.State.SUCCEEDED, output = mapOf(ImportWorker.KEY_ADDED to 7))
        val second = info(WorkInfo.State.SUCCEEDED, output = mapOf(ImportWorker.KEY_ADDED to 8))

        val snapshot = IndexScheduler.ImportWorkInfo.from(listOf(first, second))

        assertEquals(first.id, snapshot.runId)
        assertEquals(7, snapshot.added)
    }
}

package com.example.readflow.data.worker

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

    private fun info(state: WorkInfo.State, id: UUID = UUID.randomUUID()): WorkInfo =
        WorkInfo(id, state, emptySet(), androidx.work.Data.EMPTY, androidx.work.Data.EMPTY, 0, 0)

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
}

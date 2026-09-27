package com.example.readflow.data.worker

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.map

/**
 * WorkManager entry point for WS-6.3 indexing. Feature modules never touch
 * WorkManager directly (they depend only on core:data); enqueueing is KEEP so
 * import bursts and cold starts never stack duplicate indexing passes.
 */
@Singleton
class IndexScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Requests one indexing pass over every PENDING book. Idempotent. */
    fun requestIndexing() {
        val request = OneTimeWorkRequestBuilder<BookIndexWorker>().build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(BookIndexWorker.UNIQUE_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * F1.2: enqueue an import batch as unique persisted work. APPEND_OR_REPLACE
     * keeps successive picker batches ordered without stacking duplicates.
     */
    fun enqueueImport(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        val request = OneTimeWorkRequestBuilder<ImportWorker>()
            .setInputData(
                androidx.work.workDataOf(ImportWorker.KEY_URIS to uris.map { it.toString() }.toTypedArray()),
            )
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(IMPORT_UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Observes the latest import work for progress/summary UI (WorkManager Flow API). */
    fun observeImportInfo(): kotlinx.coroutines.flow.Flow<ImportWorkInfo> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(IMPORT_UNIQUE_NAME)
            .map { infos -> ImportWorkInfo.from(infos) }

    /** UI-facing snapshot of the unique import work chain. */
    data class ImportWorkInfo(
        val running: Boolean,
        /** WorkManager run identity — lets the UI tell a live run from a stale replay. */
        val runId: java.util.UUID?,
        val position: Int?,
        val total: Int?,
        val added: Int?,
        val duplicates: Int?,
        val failures: List<String>,
    ) {
        companion object {
            fun from(infos: Collection<androidx.work.WorkInfo>): ImportWorkInfo {
                val running = infos.any { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                val latest = infos.firstOrNull { it.state == androidx.work.WorkInfo.State.SUCCEEDED }
                    ?: infos.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }
                    ?: infos.firstOrNull()
                val progress = latest?.progress
                val output = latest?.outputData
                return ImportWorkInfo(
                    running = running,
                    runId = latest?.id,
                    position = progress?.getInt(ImportWorker.KEY_POSITION, 0)?.takeIf { it > 0 },
                    total = progress?.getInt(ImportWorker.KEY_TOTAL, 0)?.takeIf { it > 0 },
                    added = output?.getInt(ImportWorker.KEY_ADDED, -1)?.takeIf { it >= 0 },
                    duplicates = output?.getInt(ImportWorker.KEY_DUPLICATES, -1)?.takeIf { it >= 0 },
                    failures = output?.getStringArray(ImportWorker.KEY_FAILURES).orEmpty().toList(),
                )
            }
        }
    }

    companion object {
        const val IMPORT_UNIQUE_NAME = "book_import"
    }
}

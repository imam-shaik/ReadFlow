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
    /**
     * Requests one indexing pass over every PENDING book.
     *
     * RP-018: the old `ExistingWorkPolicy.KEEP` DROPPED the request whenever a
     * pass was live — an import finishing mid-run left its books PENDING with
     * no pass left to read them. The policy is now state-aware:
     *  - a live chain (ENQUEUED/RUNNING) gets exactly one APPENDED follow-up
     *    pass, so no request is ever dropped;
     *  - a finished/failed/cancelled chain is REPLACED, so cold starts and
     *    import bursts never grow an unbounded history (and a poisoned
     *    APPEND child can never inherit a failed parent).
     * The query runs through a future listener, so callers (Application on
     * the main thread) never block on WorkManager.
     */
    fun requestIndexing() {
        val request = OneTimeWorkRequestBuilder<BookIndexWorker>().build()
        val workManager = WorkManager.getInstance(context)
        val infos = workManager.getWorkInfosForUniqueWork(BookIndexWorker.UNIQUE_NAME)
        infos.addListener(
            {
                val live = runCatching {
                    infos.get().any {
                        it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                            it.state == androidx.work.WorkInfo.State.RUNNING
                    }
                }.getOrDefault(false)
                workManager.enqueueUniqueWork(
                    BookIndexWorker.UNIQUE_NAME,
                    if (live) ExistingWorkPolicy.APPEND else ExistingWorkPolicy.REPLACE,
                    request,
                )
            },
            { runnable -> runnable.run() },
        )
    }

    /**
     * F1.2: enqueue an import batch as unique persisted work. APPEND_OR_REPLACE
     * keeps successive picker batches ordered without stacking duplicates.
     *
     * Returns the WorkRequest id — the ViewModel uses it as the run identity
     * for the one-shot summary guard (issue #1) without having to race the
     * WorkManager Flow's live-state emissions.
     */
    fun enqueueImport(uris: List<android.net.Uri>): java.util.UUID? {
        if (uris.isEmpty()) return null
        val request = OneTimeWorkRequestBuilder<ImportWorker>()
            .setInputData(
                androidx.work.workDataOf(ImportWorker.KEY_URIS to uris.map { it.toString() }.toTypedArray()),
            )
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(IMPORT_UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        return request.id
    }

    /**
     * Observes the latest import work for progress/summary UI (WorkManager Flow API).
     *
     * [preferredRunIds] is evaluated per emission: WorkManager can surface BOTH
     * a previous succeeded run and the current one under the unique name, and
     * mapping must report the run this session enqueued/observed live — picking
     * the first succeeded entry re-shows the old batch and swallows the fresh one.
     */
    fun observeImportInfo(
        preferredRunIds: () -> Set<java.util.UUID> = { emptySet() },
    ): kotlinx.coroutines.flow.Flow<ImportWorkInfo> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(IMPORT_UNIQUE_NAME)
            .map { infos -> ImportWorkInfo.from(infos, preferredRunIds()) }

    /**
     * RP-019: the real cancel path for an import batch — no production code
     * could stop a running import before this. Cancels the unique chain;
     * [ImportWorker] observes cancellation between files (and never records
     * it as a "failed file").
     */
    fun cancelImport() {
        WorkManager.getInstance(context).cancelUniqueWork(IMPORT_UNIQUE_NAME)
    }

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
            /**
             * @param preferredRunIds run ids this session enqueued or observed
             * live. When the chain is finished but contains several SUCCEEDED
             * entries, the preferred one wins over list order — see
             * [observeImportInfo].
             */
            fun from(
                infos: Collection<androidx.work.WorkInfo>,
                preferredRunIds: Set<java.util.UUID> = emptySet(),
            ): ImportWorkInfo {
                val running = infos.any { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                // Audit fix (P2): while a batch is live, `latest` MUST be the live
                // work — pre-fix it preferred an old SUCCEEDED entry, so the UI
                // latched a stale run id and the fresh batch's summary was
                // silently swallowed. Finished runs still prefer the newest
                // SUCCEEDED entry for the one-shot summary replay contract.
                val latest = if (running) {
                    infos.firstOrNull { it.state == androidx.work.WorkInfo.State.RUNNING }
                        ?: infos.firstOrNull { it.state == androidx.work.WorkInfo.State.ENQUEUED }
                } else {
                    val succeeded = infos.filter { it.state == androidx.work.WorkInfo.State.SUCCEEDED }
                    succeeded.firstOrNull { it.id in preferredRunIds }
                        ?: succeeded.firstOrNull()
                        ?: infos.firstOrNull()
                }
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

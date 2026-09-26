package com.example.readflow.data.worker

import android.content.Context
import android.net.Uri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.model.AppError
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * F1.2 import pipeline as WorkManager work: copy+hash+sniff+dedupe per URI runs
 * in a persisted worker, so killing the process mid-import loses nothing —
 * remaining URIs resume when the app returns (queued work survives reboot).
 *
 * Per-file progress is published for the UI; per-file results come back as
 * output data so the library can show the "3 added, 1 duplicate, 1 failed" sheet.
 */
@HiltWorker
class ImportWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val importer: BookImporter,
    private val indexScheduler: IndexScheduler,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uris = inputData.getStringArray(KEY_URIS).orEmpty()
        if (uris.isEmpty()) return Result.success()

        var added = 0
        var duplicates = 0
        val failures = mutableListOf<String>()
        val total = uris.size

        uris.forEachIndexed { index, raw ->
            setProgress(
                Data.Builder()
                    .putInt(KEY_POSITION, index + 1)
                    .putInt(KEY_TOTAL, total)
                    .build(),
            )
            val uri = Uri.parse(raw)
            importer.import(uri).fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is BookImporter.ImportOutcome.Imported -> added++
                        BookImporter.ImportOutcome.Duplicate -> duplicates++
                    }
                },
                onFailure = { e ->
                    failures.add((e as? AppError)?.userMessage ?: GENERIC_FAILURE)
                },
            )
        }

        // Freshly imported books are PENDING — the indexing pass fills page/word
        // counts; covers arrive with indexing in :app (engine access lives there).
        indexScheduler.requestIndexing()

        return Result.success(
            Data.Builder()
                .putInt(KEY_ADDED, added)
                .putInt(KEY_DUPLICATES, duplicates)
                .putStringArray(KEY_FAILURES, failures.toTypedArray())
                .build(),
        )
    }

    companion object {
        const val KEY_URIS = "uris"
        const val KEY_POSITION = "position"
        const val KEY_TOTAL = "total"
        const val KEY_ADDED = "added"
        const val KEY_DUPLICATES = "duplicates"
        const val KEY_FAILURES = "failures"

        const val GENERIC_FAILURE = "This file couldn't be imported."
    }
}

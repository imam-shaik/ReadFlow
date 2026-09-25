package com.example.readflow.data.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.example.readflow.data.repository.IndexProgress
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * WS-6.3 background indexing (spec F1.4): walks the library and fills in
 * `totalPages` / `totalWords`, moving each book PENDING → READY with an inline
 * "Indexing… n of M" state the library can display without blocking.
 *
 * The actual indexing needs the document engines, which only :app may see
 * (module rule: features→core, engines bound in :app), so the work is
 * delegated to the [BookIndexer] abstraction bound in :app.
 */
@HiltWorker
class BookIndexWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val indexer: BookIndexer,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val outcome = indexer.indexPending(onProgress = { position, total, bookId ->
            setProgress(
                Data.Builder()
                    .putInt(IndexProgress.KEY_POSITION, position)
                    .putInt(IndexProgress.KEY_TOTAL, total)
                    .putString(IndexProgress.KEY_BOOK_ID, bookId)
                    .build(),
            )
        })
        return Result.success(
            Data.Builder()
                .putInt(IndexProgress.KEY_INDEXED, outcome.indexed)
                .putInt(IndexProgress.KEY_FAILED, outcome.failed)
                .build(),
        )
    }

    companion object {
        /** Unique-work name so re-enqueues never stack (cold start + import). */
        const val UNIQUE_NAME = "book_index"

        /** Book id argument for single-book re-index requests. */
        const val ARG_BOOK_ID = "bookId"
    }
}

package com.example.readflow.data.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.readflow.data.repository.BookRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * F1.6 (Wave C): hard-deletes soft-deleted books whose Undo window has passed.
 * Enqueued on cold start (unique, KEEP) beside [AnnotationPurgeWorker]; shares
 * the same 24-hour window. The repository's purge path removes DB rows, saved
 * position, sessions and app-private files (stored copy / cover / converted
 * cache) — never the user's original picked file (N3).
 */
@HiltWorker
class BookPurgeWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val bookRepository: BookRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val cutoff = System.currentTimeMillis() - PURGE_DELAY_MS
        bookRepository.purgeExpiredBooks(olderThan = cutoff)
        return Result.success()
    }

    companion object {
        /** Undo window (F1.6/F9.6): same 24 h as annotation soft-deletes. */
        const val PURGE_DELAY_MS = 24L * 60 * 60 * 1000

        /** Unique-work name so cold starts never stack duplicate purge jobs. */
        const val UNIQUE_NAME = "book_purge"
    }
}

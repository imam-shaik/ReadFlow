package com.example.readflow.data.worker

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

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
}

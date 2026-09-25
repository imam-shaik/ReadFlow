package com.example.readflow.data.worker

/**
 * Indexing contract (WS-6.3). Implemented in :app, which is the only place
 * allowed to see the document engines; core:data keeps the worker + scheduling.
 */
interface BookIndexer {
    /**
     * Indexes every PENDING book (page/word counts, PENDING → READY), reporting
     * per-book progress to [onProgress] as a 1-based position within [total].
     * The callback is suspend so implementations can call suspending APIs
     * (e.g. WorkManager's setProgress) directly from inside the pass.
     */
    suspend fun indexPending(
        onProgress: suspend (position: Int, total: Int, bookId: String) -> Unit,
    ): Outcome

    data class Outcome(val indexed: Int, val failed: Int)
}

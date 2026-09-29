package com.example.readflow.data.worker

/**
 * F2 (Wave C): cover regeneration seam. Lives beside [BookIndexer] so feature
 * modules can request a re-render without depending on :app's engine access.
 */
interface BookCoverRegenerator {

    /**
     * Clears and re-renders the cover for [bookId] (typographic generated cover
     * for formats without a native one). Best-effort: a failed render leaves the
     * book coverless and the next indexing pass retries.
     */
    suspend fun regenerateFor(bookId: String)
}

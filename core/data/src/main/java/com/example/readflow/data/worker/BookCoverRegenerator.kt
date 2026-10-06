package com.example.readflow.data.worker

/**
 * F2 (Wave C): cover regeneration seam. Lives beside [BookIndexer] so feature
 * modules can request a re-render without depending on :app's engine access.
 */
interface BookCoverRegenerator {

    /**
     * Re-renders the cover for [bookId] (typographic generated cover for
     * formats without a native one), render-then-swap: the existing cover
     * stays in the DB and on disk until the new bytes are atomically in
     * place. Best-effort: a failed render keeps the previous cover and the
     * next indexing pass retries.
     */
    suspend fun regenerateFor(bookId: String)
}

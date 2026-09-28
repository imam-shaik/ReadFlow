package com.example.readflow

import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.worker.BookIndexer
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.model.IndexState
import com.example.readflow.model.ReadingLocation
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WS-6.3 implementation of [BookIndexer]: opens each PENDING book through the
 * format-aware engine factory and records page/word counts. Runs entirely on
 * [Dispatchers.IO] — the library stays interactive while "Indexing… n of M"
 * is shown inline on the affected cards (F1.4).
 *
 * The same pass is where F2 thumbnails arrive (ImportWorker hands covers off
 * to indexing because engines live here), and it sweeps any inline progress
 * left behind by an interrupted pass so no card claims "Indexing…" forever.
 */
@Singleton
class DocumentBookIndexer @Inject constructor(
    private val bookRepository: BookRepository,
    private val engineFactory: DocumentEngineFactory,
    private val coverGenerator: CoverGenerator,
) : BookIndexer {

    override suspend fun indexPending(
        onProgress: suspend (position: Int, total: Int, bookId: String) -> Unit,
    ): BookIndexer.Outcome = withContext(Dispatchers.IO) {
        // Issue #2: sweep inline progress left by any earlier interrupted pass
        // BEFORE indexing — a pass that dies mid-book must not leave the next
        // launch showing "Indexing… n of M" forever on untouched cards.
        bookRepository.clearStaleIndexProgress()
        generateCovers()
        val pending = bookRepository.pendingIndexBooks()
        var indexed = 0
        var failed = 0
        pending.forEachIndexed { index, book ->
            val position = index + 1
            onProgress(position, pending.size, book.id)
            bookRepository.setIndexProgress(book.id, position, pending.size)
            val ok = runCatching {
                val session = engineFactory.open(book, password = null).getOrNull()
                    ?: return@runCatching false
                session.use { opened ->
                    val totalPages = opened.progress.value.totalPages.takeIf { it > 0 }
                    val window = opened.textWindow(ReadingLocation.Pdf(page = 0), TEXT_PROBE_CHARS)
                    val words = window.text.split(WORD_SPLIT)
                        .count { it.isNotBlank() }
                        .takeIf { it > 0 }
                    bookRepository.updateIndex(
                        id = book.id,
                        totalPages = totalPages,
                        totalWords = words,
                        state = IndexState.READY.name,
                    )
                    true
                }
            }.getOrDefault(false)
            if (ok) {
                indexed++
            } else {
                failed++
                bookRepository.updateIndex(
                    id = book.id,
                    totalPages = null,
                    totalWords = null,
                    state = IndexState.FAILED.name,
                )
            }
        }
        bookRepository.clearStaleIndexProgress()
        BookIndexer.Outcome(indexed = indexed, failed = failed)
    }

    /** F2: renders a thumbnail for every book that still has none. Best-effort — a
     * bad book can never abort the pass (issue #2: an early failure skipped the
     * remaining books AND the end-of-pass sweep). */
    private suspend fun generateCovers() {
        bookRepository.coverlessBooks().forEach { book ->
            runCatching { coverGenerator.generateIfMissing(book) }
        }
    }

    companion object {
        /** Text probed per book for the word-count estimate (named constant, rule 13). */
        const val TEXT_PROBE_CHARS = 64_000

        /** Word splitter for the probed text. */
        val WORD_SPLIT = Regex("\\s+")
    }
}

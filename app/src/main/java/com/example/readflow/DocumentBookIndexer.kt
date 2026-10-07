package com.example.readflow

import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.worker.BookIndexer
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.model.IndexState
import com.example.readflow.model.ReadingLocation
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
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
                    // F10: sample from the session's own current position (PDF page 0,
                    // reflow start) so the walk works format-agnostically.
                    val start = opened.currentLocation()
                    val window = opened.textWindow(start, TEXT_PROBE_CHARS)
                    val sampledWords = window.text.split(WORD_SPLIT)
                        .count { it.isNotBlank() }
                        .takeIf { it > 0 }
                    // Scale the sampled density to the fraction of the document the
                    // window covered (PDF: pages / totalPages; reflow: progression
                    // delta). Null when the document has no measurable text layer —
                    // the recorder then falls back to the default words-per-page.
                    val totalWords = sampledWords?.let { words ->
                        val covered = fractionCovered(start, window.next, totalPages)
                        estimateTotalWords(words, covered)
                    }
                    bookRepository.updateIndex(
                        id = book.id,
                        totalPages = totalPages,
                        totalWords = totalWords,
                        state = IndexState.READY.name,
                    )
                    true
                }
            }.onFailure { e ->
                // RP-211: a cancelled pass must abort, not book a FAILED row —
                // `runCatching` catches the CancellationException too.
                if (e is CancellationException) throw e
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
                .onFailure { e ->
                    // RP-211: same rule as the index loop — never swallow
                    // cancellation; every other failure stays cosmetic.
                    if (e is CancellationException) throw e
                }
        }
    }

    companion object {
        /** Text probed per book for the word-count estimate (named constant, rule 13). */
        const val TEXT_PROBE_CHARS = 64_000

        /** Word splitter for the probed text. */
        val WORD_SPLIT = Regex("\\s+")

        /**
         * Fraction of the document covered by the sampled window: PDF by pages,
         * reflow by the progression carried in the walk's end location.
         *
         * RP-211: the fraction is clamped to `[MIN_COVERAGE, MAX_COVERAGE]` —
         * a walk that did not move reports *nothing* (so the estimate falls
         * back to the default words-per-page) instead of a floor of 1% that
         * would multiply the word count by 100, and a window that runs past
         * the last page can never report more than the whole document.
         */
        fun fractionCovered(start: ReadingLocation, next: ReadingLocation?, totalPages: Int?): Double {
            val end = next ?: return MAX_COVERAGE // walk reached the document end
            return when {
                start is ReadingLocation.Pdf && end is ReadingLocation.Pdf -> {
                    val pages = totalPages?.takeIf { it > 0 } ?: return MIN_COVERAGE
                    ((end.page - start.page).coerceAtLeast(1)).toDouble() / pages
                }
                start is ReadingLocation.Reflow && end is ReadingLocation.Reflow ->
                    (end.totalProgression - start.totalProgression).toDouble()
                else -> MIN_COVERAGE
            }.coerceIn(MIN_COVERAGE, MAX_COVERAGE)
        }

        /** Scaled estimate; null unless the coverage is measurable. */
        fun estimateTotalWords(sampledWords: Int, coveredFraction: Double): Int? =
            if (coveredFraction > MIN_COVERAGE) {
                (sampledWords / coveredFraction).toInt().coerceAtLeast(0)
            } else {
                null
            }

        /** RP-211: a document covered from a point onward reports nothing. */
        const val MIN_COVERAGE = 0.0

        /** RP-211: a window can never cover more than the whole document. */
        const val MAX_COVERAGE = 1.0
    }
}

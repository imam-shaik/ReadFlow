package com.example.readflow.model

/**
 * Library sort / filter selection (spec F1.4) — pure Kotlin, test-first.
 * The ViewModel applies [appliedTo] to the Room-observed list so UI never
 * reimplements ordering rules.
 */
object LibraryFilter {

    enum class Sort(val labelKey: Int) {
        RECENT(0),
        TITLE(0),
        AUTHOR(0),
        PROGRESS(0),
        ADDED(0),
    }

    /** Status filter (F1.4): all, or one status bucket. */
    enum class StatusFilter { ALL, READING, NOT_STARTED, FINISHED, FAVORITES }

    data class Selection(
        val sort: Sort = Sort.RECENT,
        val status: StatusFilter = StatusFilter.ALL,
        val formats: Set<BookFormat> = emptySet(),
    ) {
        val isFiltering: Boolean get() = status != StatusFilter.ALL || formats.isNotEmpty()
    }

    /** Compare key for [Sort] — all keys are total, stable and locale-safe. */
    private fun sortKey(sort: Sort): (Book) -> Comparable<*> = when (sort) {
        Sort.RECENT -> { b -> b.lastOpenedAt ?: Long.MIN_VALUE }
        Sort.ADDED -> { b -> b.importedAt }
        Sort.TITLE -> { b -> b.title.lowercase() }
        Sort.AUTHOR -> { b -> (b.author ?: "").lowercase() }
        Sort.PROGRESS -> { b -> b.progress.fraction }
    }

    /** RECENT/ADDED/PROGRESS read most-first; TITLE/AUTHOR read A→Z. */
    private val descendingSorts = setOf(Sort.RECENT, Sort.ADDED, Sort.PROGRESS)

    /** Ties broken by title so ordering is stable across recompositions. */
    fun appliedTo(books: List<Book>, selection: Selection): List<Book> {
        val filtered = books.filter { book ->
            val statusOk = when (selection.status) {
                StatusFilter.ALL -> true
                StatusFilter.FAVORITES -> book.favorite
                StatusFilter.READING -> book.status == BookStatus.READING
                StatusFilter.NOT_STARTED -> book.status == BookStatus.NOT_STARTED
                StatusFilter.FINISHED -> book.status == BookStatus.COMPLETED
            }
            val formatOk = selection.formats.isEmpty() || book.format in selection.formats
            statusOk && formatOk
        }
        val key = sortKey(selection.sort)
        val base = if (selection.sort in descendingSorts) {
            compareByDescending(key)
        } else {
            compareBy(key)
        }
        return filtered.sortedWith(base.thenBy { it.title.lowercase() })
    }

    /** Toggles a book in the multi-select set (F1.4); select-none clears all. */
    fun toggled(selected: Set<String>, bookId: String?): Set<String> {
        if (bookId == null) return selected
        return if (bookId in selected) selected - bookId else selected + bookId
    }
}

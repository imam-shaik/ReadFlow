package com.example.readflow.model

/**
 * Library sort / filter selection (spec F1.4) — pure Kotlin, test-first.
 * The ViewModel applies [appliedTo] to the Room-observed list so UI never
 * reimplements ordering rules.
 */
object LibraryFilter {

    /**
     * Library sort (F1.4). The labels live in `feature:library` — the screen
     * maps every entry through an exhaustive `when`, so a new entry does not
     * compile until it names a real string resource. RP-059 removed the old
     * `labelKey: Int` here: it was `0` for every entry and nothing read it.
     */
    enum class Sort { RECENT, TITLE, AUTHOR, PROGRESS, ADDED }

    /** Status filter (F1.4): all, or one status bucket. */
    enum class StatusFilter { ALL, READING, NOT_STARTED, FINISHED, FAVORITES }

    /**
     * The reader's library choices (F1.4): sort, filters, search text and the
     * active collection. [query] and [collectionId] are recorded facets — the
     * screen scopes them through the repository (SQL `LIKE`, collection
     * membership) before handing the list to [appliedTo], which is why they
     * also appear in [isFiltering] and in equality: the selection state must
     * describe everything the user picked.
     */
    data class Selection(
        val sort: Sort = Sort.RECENT,
        val status: StatusFilter = StatusFilter.ALL,
        val formats: Set<BookFormat> = emptySet(),
        /** F1.4 title/author search text; blank = no query. */
        val query: String = "",
        /** F1.4 active collection; null = the whole library. */
        val collectionId: String? = null,
    ) {
        val isFiltering: Boolean
            get() = status != StatusFilter.ALL || formats.isNotEmpty() ||
                query.isNotBlank() || collectionId != null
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

    /**
     * Applies the status / format / collection facets, then the sort. Ties are
     * broken by title so ordering is stable across recompositions.
     *
     * [Selection.query] is **not** re-applied here: the screen scopes it with
     * the repository's `title LIKE '%' || :query || '%'`, where `%` and `_`
     * are wildcards — re-implementing that rule in Kotlin would disagree with
     * the results the user has already been shown. [collectionMemberIds] is the
     * mirror case: `null` means the caller scoped the list itself (the screen's
     * path) and the facet is a no-op; supply the collection's book ids to have
     * it applied here.
     */
    fun appliedTo(
        books: List<Book>,
        selection: Selection,
        collectionMemberIds: Set<String>? = null,
    ): List<Book> {
        val filtered = books.filter { book ->
            val statusOk = when (selection.status) {
                StatusFilter.ALL -> true
                StatusFilter.FAVORITES -> book.favorite
                StatusFilter.READING -> book.status == BookStatus.READING
                StatusFilter.NOT_STARTED -> book.status == BookStatus.NOT_STARTED
                StatusFilter.FINISHED -> book.status == BookStatus.COMPLETED
            }
            val formatOk = selection.formats.isEmpty() || book.format in selection.formats
            val collectionOk = selection.collectionId == null ||
                collectionMemberIds == null ||
                book.id in collectionMemberIds
            statusOk && formatOk && collectionOk
        }
        val key = sortKey(selection.sort)
        val base = if (selection.sort in descendingSorts) {
            compareByDescending(key)
        } else {
            compareBy(key)
        }
        return filtered.sortedWith(base.thenBy { it.title.lowercase() })
    }

    /**
     * F1.4 "Continue reading": books in [BookStatus.READING], most recently
     * opened first (never-opened last; title breaks ties), capped so the
     * horizontal section stays one screenful. Deliberately READING-only —
     * finished/archived books are not "to be continued", and PAUSED books
     * reach the reader through the status filter instead of this shortcut.
     */
    const val CONTINUE_READING_LIMIT = 5

    fun continueReading(books: List<Book>): List<Book> =
        books
            .filter { it.status == BookStatus.READING }
            .sortedWith(
                compareByDescending<Book> { it.lastOpenedAt ?: Long.MIN_VALUE }
                    .thenBy { it.title.lowercase() },
            )
            .take(CONTINUE_READING_LIMIT)

    /** Toggles a book in the multi-select set (F1.4); select-none clears all. */
    fun toggled(selected: Set<String>, bookId: String?): Set<String> {
        if (bookId == null) return selected
        return if (bookId in selected) selected - bookId else selected + bookId
    }
}

package com.example.readflow.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.data.worker.IndexScheduler
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.BookCollection
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.LibraryFilter
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ReadingPace
import com.example.readflow.model.ResultState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryUiState(
    val query: String = "",
    val books: ResultState<List<Book>> = ResultState.Loading,
    val importInFlight: Boolean = false,
    /** F1.2 import summary sheet: "3 added, 1 duplicate, 1 failed: why". */
    val importSummary: ImportSummary? = null,
    /** F1.4 UI selection state. */
    val sort: LibraryFilter.Sort = LibraryFilter.Sort.RECENT,
    val statusFilter: LibraryFilter.StatusFilter = LibraryFilter.StatusFilter.ALL,
    /** F1.4 format facets, surfaced so the chrome can show what is active. */
    val formats: Set<BookFormat> = emptySet(),
    /** F1.4 "Continue reading": reading books, most recently opened first. */
    val continueReading: List<Book> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val gridView: Boolean = false,
    /** F1.6 (Wave C): set while an undoable removal is showing. */
    val undoPending: Boolean = false,
    /** RP-160: the undo window's revision — bumps per removal; the snackbar keys its window on it. */
    val undoRevision: Int = 0,
    /** C.3: collections for the filter menu; null id = no collection filter. */
    val collections: List<BookCollection> = emptyList(),
    val collectionFilterId: String? = null,
    /**
     * RP-168: card labels' numbers, precomputed per book — the rows read
     * them instead of running ProgressMath/date formatting on every
     * recomposition. Keyed by book id; computed once per book-list emission.
     */
    val cardMeta: Map<String, BookCardMeta> = emptyMap(),
    /**
     * RP-174: live import progress from the running worker (per-file
     * position/total); null while idle or before the worker publishes
     * totals — the banner falls back to an indeterminate bar then.
     */
    val importPosition: Int? = null,
    val importTotal: Int? = null,
)

/**
 * RP-168: what a card label needs beyond [Book] itself, computed in the
 * ViewModel once per book-list emission. String assembly (resources,
 * branches) stays in composition — only the math and the date move here.
 * [dateLabel] uses the shared library [DATE_FORMATTER] (same package).
 */
data class BookCardMeta(
    val dateLabel: String,
    val percent: Int,
    val pagesLeft: Int,
    val minutesLeft: Int,
) {
    companion object {
        /**
         * RP-182: [wpm] is the user's rolling pace (session median via
         * SessionRecorder); previews and cold-path fallbacks use the default.
         */
        fun of(book: Book, wpm: Int = ReadingPace.WPM_DEFAULT): BookCardMeta = BookCardMeta(
            dateLabel = DATE_FORMATTER.format(
                java.time.Instant.ofEpochMilli(book.importedAt)
                    .atZone(java.time.ZoneId.systemDefault()),
            ),
            percent = ProgressMath.percent(book.progress.fraction),
            pagesLeft = if (book.progress.currentPage > 0 && book.progress.totalPages > 0) {
                ProgressMath.pagesLeft(book.progress.currentPage, book.progress.totalPages)
            } else {
                0
            },
            minutesLeft = ProgressMath.timeLeftMinutes(
                ProgressMath.wordsLeft(book.totalWords, book.progress.fraction),
                wpm,
            ),
        )
    }
}

/** Outcome roll-up for a batch import (F1.2). */
data class ImportSummary(
    val added: Int,
    val duplicates: Int,
    val failures: List<String>,
)

/** F1.6 (Wave C): a removal that can still be undone. */
data class UndoableRemoval(
    val bookIds: List<String>,
    val deleteNotes: Boolean,
    /**
     * RP-160: bumps on every removal that joins the window. The snackbar
     * shows one window per revision, and `consumeUndo` only finalises the
     * revision it actually displayed — so a rapid second delete can be
     * neither swallowed by the first snackbar nor cleared by its expiry.
     * ([deleteNotes] is informational: each book's purge fate is persisted
     * on its row at soft-delete time.)
     */
    val revision: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val importIntentBus: ImportIntentBus,
    private val indexScheduler: IndexScheduler,
    private val settingsRepository: SettingsRepository,
    private val coverRegenerator: com.example.readflow.data.worker.BookCoverRegenerator,
    private val sessionRecorder: SessionRecorder,
) : ViewModel() {

    private val queryFlow = MutableStateFlow("")

    /** C.3: active collection filter (null = whole library). */
    private val collectionFilterId = MutableStateFlow<String?>(null)

    /** RP-158: bumped by [retryLoad]; flatMapLatest re-subscribes the query. */
    private val retryTrigger = MutableStateFlow(0)

    private val booksFlow: Flow<ResultState<List<Book>>> =
        combine(queryFlow, collectionFilterId, retryTrigger) { q, cid, _ -> q to cid }
            .flatMapLatest { (q, cid) ->
                val base = if (q.isBlank()) bookRepository.observeLibrary() else bookRepository.observeSearch(q)
                val scoped =
                    if (cid == null) {
                        base
                    } else {
                        bookRepository.observeBookIdsOfCollection(cid).combine(base) { members, books ->
                            val memberSet = members.toSet()
                            books.filter { it.id in memberSet }
                        }
                    }
                val success: Flow<ResultState<List<Book>>> = scoped.map { ResultState.Success(it) }
                // RP-158: a failed query surfaces as a retryable error — never
                // as an empty list that the UI would render as "No books yet".
                // The catch lives INSIDE flatMapLatest: only this subscription
                // ends, so retryLoad()'s trigger can re-subscribe the query
                // (an outer catch would complete booksFlow and strand retry).
                // Cancellation is not a failure (RP-211): rethrow it untouched.
                success.catch { e ->
                    if (e is CancellationException) throw e
                    emit(ResultState.Error(AppError.Io(cause = e), retryable = true))
                }
            }

    /** RP-168: card meta cache — recompute only when the book list itself changes. */
    private var cardMetaSource: List<Book>? = null
    private var cardMetaWpm: Int = ReadingPace.WPM_DEFAULT
    private var cardMetaCache: Map<String, BookCardMeta> = emptyMap()

    private fun cardMetaFor(books: List<Book>, wpm: Int): Map<String, BookCardMeta> {
        if (books !== cardMetaSource || wpm != cardMetaWpm) {
            cardMetaSource = books
            cardMetaWpm = wpm
            cardMetaCache = books.associate { it.id to BookCardMeta.of(it, wpm) }
        }
        return cardMetaCache
    }

    /**
     * RP-182: the user's rolling reading pace (median of recent sessions,
     * [ReadingPace.WPM_DEFAULT] until session data exists). Refreshed on init
     * and whenever the library list re-emits — a finished reading session
     * changes book rows, so the next library paint picks up the new pace.
     */
    private val rollingWpmFlow = MutableStateFlow(ReadingPace.WPM_DEFAULT)

    private val _importInFlight = MutableStateFlow(false)
    private val _importSummary = MutableStateFlow<ImportSummary?>(null)

    /** RP-174: per-file import progress published by ImportWorker. */
    private val _importPosition = MutableStateFlow<Int?>(null)
    private val _importTotal = MutableStateFlow<Int?>(null)
    private val selection = MutableStateFlow(LibraryFilter.Selection())
    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _gridView = MutableStateFlow(false)

    /** F1.6 (Wave C): the current undoable removal, if any. */
    private val pendingUndo = MutableStateFlow<UndoableRemoval?>(null)

    /**
     * Issue #1: runs this session enqueued (and/or saw go live), and the run
     * last summarised. Enqueue-time ids are authoritative — the WorkManager
     * Flow can coalesce away a live RUNNING emission, but the request id is
     * known the moment [importBooks] fires.
     */
    private val importEnqueuedIds: MutableSet<java.util.UUID> = mutableSetOf()
    private var importSummaryShownFor: java.util.UUID? = null

    val uiState: StateFlow<LibraryUiState> =
        combine(
            queryFlow, booksFlow, _importInFlight, _importSummary,
            selection, _selectedIds, _gridView, pendingUndo,
            bookRepository.observeCollections(), collectionFilterId,
            // RP-174: appended — existing indices above stay put.
            _importPosition, _importTotal,
            // RP-182: appended — rolling pace for card time-left.
            rollingWpmFlow,
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val booksRaw = values[1] as ResultState<List<Book>>
            val books = (booksRaw as? ResultState.Success)?.data.orEmpty()
            @Suppress("UNCHECKED_CAST")
            val sel = values[4] as LibraryFilter.Selection
            @Suppress("UNCHECKED_CAST")
            val selectedIds = values[5] as Set<String>
            // RP-181: prune the selection DISPLAY to books that still exist.
            // `_selectedIds` keeps the raw set (bulk ops filter stale ids at
            // call time); the SelectionBar count must not show ghosts.
            val selectedIdsLive = selectedIds.intersect(books.mapTo(mutableSetOf()) { it.id })
            @Suppress("UNCHECKED_CAST")
            val undo = values[7] as UndoableRemoval?
            @Suppress("UNCHECKED_CAST")
            val collections = values[8] as List<BookCollection>
            val query = values[0] as String
            // RP-170: the ACTIVE COLLECTION is read from the authoritative
            // collectionFilterId flow (the selection copy is a mirror).
            val activeCollectionId = values[9] as String?
            @Suppress("UNCHECKED_CAST")
            val wpm = values[12] as Int
            val visible = LibraryFilter.appliedTo(books, sel)
            LibraryUiState(
                query = query,
                books = when (booksRaw) {
                    // RP-158: the failure outranks the empty checks - an
                    // errored query would otherwise read as NO_BOOKS.
                    is ResultState.Error -> booksRaw
                    else -> when {
                        // RP-170: NO_BOOKS only when nothing can EXCLUDE books
                        // — query, status/format facets, active collection.
                        // Full Selection() equality was wrong: a mere sort
                        // change (not a filter, see Selection.isFiltering)
                        // flipped an empty library to NO_RESULTS, hiding the
                        // Import CTA behind a "Clear filters" that cannot
                        // clear a sort.
                        books.isEmpty() && query.isBlank() && activeCollectionId == null &&
                            sel.status == LibraryFilter.StatusFilter.ALL &&
                            sel.formats.isEmpty() ->
                            ResultState.Empty(EmptyReason.NO_BOOKS)
                        books.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                        else -> ResultState.Success(visible)
                    }
                },
                continueReading = LibraryFilter.continueReading(visible),
                importInFlight = values[2] as Boolean,
                importSummary = values[3] as ImportSummary?,
                sort = sel.sort,
                statusFilter = sel.status,
                formats = sel.formats,
                selectedIds = selectedIdsLive,
                gridView = values[6] as Boolean,
                undoPending = undo != null,
                undoRevision = undo?.revision ?: 0,
                collections = collections,
                // RP-132's _message removal shrank the combine from 11 flows
                // to 10; every index above was re-based but this one was not,
                // so the library route threw AIOOBE(10) on its first emission
                // and the screen spun forever (caught by RP-146's test).
                collectionFilterId = activeCollectionId,
                // RP-168: computed once per book-list emission, reused across
                // unrelated uiState emissions (identity-cached in cardMetaFor).
                // RP-182: recomputed when the rolling pace changes too.
                cardMeta = cardMetaFor(books, wpm),
                importPosition = values[10] as Int?,
                importTotal = values[11] as Int?,
            )
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    init {
        // "Open with" / "Share to" (F1.1): consume URIs posted by MainActivity.
        viewModelScope.launch {
            importIntentBus.uris.collect { uris ->
                if (uris != null) {
                    importIntentBus.consume()
                    importBooks(uris)
                }
            }
        }
        // F1.2: reflect the persisted import work in the UI â€” progress comes from
        // the running worker, the summary sheet from the finished batch's output.
        viewModelScope.launch {
            indexScheduler.observeImportInfo {
                importEnqueuedIds - listOfNotNull(importSummaryShownFor)
            }.collect { info ->
                _importInFlight.value = info.running
                // RP-174: mirror the worker's per-file progress; cleared the
                // moment the run stops so the banner never shows stale bars.
                _importPosition.value = if (info.running) info.position else null
                _importTotal.value = if (info.running) info.total else null
                val runId = info.runId
                if (info.running) {
                    return@collect
                }
                val addedCount = info.added
                // Issue #1: WorkManager keeps finished work forever, so the first
                // emission after app start replays an old SUCCESS and re-opened
                // the summary sheet on every launch. Only surface a summary for a
                // run this session enqueued, and only once per run.
                if (addedCount != null && runId != null && runId in importEnqueuedIds && runId != importSummaryShownFor) {
                    importSummaryShownFor = runId
                    _importSummary.value = ImportSummary(
                        added = addedCount,
                        duplicates = info.duplicates ?: 0,
                        failures = info.failures,
                    )
                }
            }
        }
        // Issue #2: the grid/list choice is a persisted preference, not
        // session memory — read it once; this screen is its only writer.
        viewModelScope.launch {
            _gridView.value = settingsRepository.settings.first().gridView
        }
        // RP-182: rolling pace for card time-left — on init, and again whenever
        // the library list re-emits (a finished session changes book rows).
        viewModelScope.launch { refreshRollingWpm() }
        viewModelScope.launch {
            booksFlow.collect { refreshRollingWpm() }
        }
    }

    private suspend fun refreshRollingWpm() {
        rollingWpmFlow.value = sessionRecorder.rollingWpm()
    }

    fun setQuery(value: String) {
        queryFlow.value = value
        // RP-059: the selection records every facet the user chose, so
        // isFiltering / equality / the empty-reason branch see the query too.
        selection.value = selection.value.copy(query = value)
    }

    /** RP-158: re-subscribe the library query after a failure (flatMapLatest restarts it). */
    fun retryLoad() {
        retryTrigger.value++
    }

    /**
     * RP-146: the way out of the zero-results trap — resets every facet that
     * could have emptied the list (query, status, formats, collection) in one
     * action. Sort and grid are view preferences, not filters, and stay.
     */
    fun clearSearchAndFilters() {
        setQuery("")
        setCollectionFilter(null)
        selection.value = selection.value.copy(
            status = LibraryFilter.StatusFilter.ALL,
            formats = emptySet(),
        )
    }

    // -- F1.4 sort / filter / grid / multi-select -----------------------------

    fun setSort(sort: LibraryFilter.Sort) {
        selection.value = selection.value.copy(sort = sort)
    }

    fun setStatusFilter(status: LibraryFilter.StatusFilter) {
        selection.value = selection.value.copy(status = status)
    }

    fun toggleFormatFilter(format: BookFormat) {
        val current = selection.value.formats
        selection.value = selection.value.copy(
            formats = if (format in current) current - format else current + format,
        )
    }

    fun toggleSelected(bookId: String?) {
        _selectedIds.value = LibraryFilter.toggled(_selectedIds.value, bookId)
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun setGridView(grid: Boolean) {
        _gridView.value = grid
        viewModelScope.launch { settingsRepository.setGridView(grid) }
    }

    /** C.3: filter the grid to one collection (null = whole library). */
    fun setCollectionFilter(collectionId: String?) {
        collectionFilterId.value = collectionId
        // RP-059: recorded on the selection as well, so an empty grid under a
        // collection filter reports NO_RESULTS instead of NO_BOOKS.
        selection.value = selection.value.copy(collectionId = collectionId)
    }

    /** F1.4 bulk favourite over the multi-select set. */
    fun setFavoritesForSelection(favorite: Boolean) {
        val ids = _selectedIds.value
        viewModelScope.launch {
            ids.forEach { id ->
                bookRepository.get(id)?.let { bookRepository.setFavorite(id, favorite) }
            }
            clearSelection()
        }
    }

    fun importBook(uri: Uri) = importBooks(listOf(uri))

    /**
     * F1.2: imports enqueue persisted WorkManager work â€” process death mid-batch
     * loses nothing, and the work resumes when the app returns. Progress and the
     * result summary are observed from the unique work chain below.
     */
    fun importBooks(uris: List<Uri>) {
        if (_importInFlight.value) return
        indexScheduler.enqueueImport(uris)?.let(importEnqueuedIds::add)
        _importInFlight.value = true
    }

    /** Dismisses the summary sheet after the user acknowledges it. */
    fun consumeImportSummary() {
        _importSummary.value = null
    }    /**
     * F1.6 (Wave C): removal is now a soft delete — an undoable snackbar follows;
     * the physical purge happens 24 h later via [BookPurgeWorker]. The notes
     * choice decides the fate at purge time and is captured here.
     */
    fun deleteBook(book: Book, deleteNotes: Boolean) {
        viewModelScope.launch {
            bookRepository.removeBook(book.id, deleteNotes)
            // RP-160: join the open window instead of clobbering it.
            pendingUndo.update { current ->
                UndoableRemoval(
                    bookIds = (current?.bookIds.orEmpty() + book.id).distinct(),
                    deleteNotes = deleteNotes,
                    revision = (current?.revision ?: 0) + 1,
                )
            }
        }
    }

    /**
     * F1.4 bulk removal with the same notes choice; selection cleared after.
     *
     * RP-181: an empty selection is a no-op (no undo window, no revision
     * bump) — a second bulk delete after the first cleared the selection
     * used to orphan the first snackbar's consume key. Stale ids (books
     * gone from the library) are filtered out so only real removals join
     * the undo window.
     */
    fun deleteSelection(deleteNotes: Boolean) {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            clearSelection()
            val existing = ids.filter { bookRepository.get(it) != null }
            if (existing.isEmpty()) return@launch
            existing.forEach { id -> bookRepository.removeBook(id, deleteNotes) }
            pendingUndo.update { current ->
                UndoableRemoval(
                    bookIds = (current?.bookIds.orEmpty() + existing).distinct(),
                    deleteNotes = deleteNotes,
                    revision = (current?.revision ?: 0) + 1,
                )
            }
        }
    }

    /** F1.6 undo: restores every book of the open window (RP-160: all removals since the last consume). */
    fun undoRemoval() {
        val removal = pendingUndo.value ?: return
        // RP-181: a window with no book ids is not undoable — clear it.
        if (removal.bookIds.isEmpty()) {
            pendingUndo.value = null
            return
        }
        pendingUndo.value = null
        viewModelScope.launch {
            removal.bookIds.forEach { bookRepository.restoreBook(it) }
        }
    }

    /**
     * Snackbar dismissed or expired — the removal becomes final at purge
     * time. RP-160 keyed: only the revision this snackbar actually showed
     * may be cleared; a newer removal (revision) keeps its own window.
     */
    fun consumeUndo(expectedRevision: Int) {
        pendingUndo.update { current ->
            if (current?.revision == expectedRevision) null else current
        }
    }

    fun toggleFavorite(book: Book) {
        viewModelScope.launch { bookRepository.setFavorite(book.id, !book.favorite) }
    }

    /** F6 (RP-130): the card menu's manual "mark as finished / unread". */
    fun setBookStatus(bookId: String, status: BookStatus) {
        viewModelScope.launch { bookRepository.setStatus(bookId, status) }
    }

    /** F2 (Wave C): ask the indexing pass to re-render the cover. */
    fun regenerateCover(book: Book) {
        viewModelScope.launch { coverRegenerator.regenerateFor(book.id) }
    }

    // -- F1.4 collections (Wave C) --------------------------------------------

    val collectionsFlow: StateFlow<List<BookCollection>> =
        bookRepository.observeCollections()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Books of [collectionId], observed for the filter chip action. */
    fun booksIn(collectionId: String): Flow<List<Book>> =
        bookRepository.observeBooksOfCollection(collectionId)

    fun createCollection(name: String) {
        viewModelScope.launch { bookRepository.createCollection(name.trim()) }
    }

    /** F1.4 (RP-172): rename via the repo's blank/duplicate guards. */
    fun renameCollection(collectionId: String, name: String) {
        viewModelScope.launch { bookRepository.renameCollection(collectionId, name) }
    }

    /** F1.4 (RP-172): deleting the ACTIVE collection must release the filter —
     *  otherwise the screen keeps scoping to a dead id (RP-170 empty-reason
     *  authority) and the collection menu would show no selection at all. */
    fun deleteCollection(collectionId: String) {
        if (collectionFilterId.value == collectionId) setCollectionFilter(null)
        viewModelScope.launch { bookRepository.deleteCollection(collectionId) }
    }

    /** Toggles membership of [bookId] in [collectionId]. */
    fun toggleBookInCollection(collectionId: String, bookId: String) {
        viewModelScope.launch {
            val members = bookRepository.observeBookIdsOfCollection(collectionId).first()
            if (bookId in members) {
                bookRepository.removeBookFromCollection(collectionId, bookId)
            } else {
                bookRepository.addBookToCollection(collectionId, bookId)
            }
        }
    }

    /** F1.4 (RP-155): adds every selected book to [collectionId]; already-present
     *  members are skipped (idempotent), then the selection is cleared. */
    fun addSelectionToCollection(collectionId: String) {
        val ids = _selectedIds.value.toList()
        viewModelScope.launch {
            val members = bookRepository.observeBookIdsOfCollection(collectionId).first().toSet()
            ids.filter { it !in members }.forEach { id ->
                bookRepository.addBookToCollection(collectionId, id)
            }
            clearSelection()
        }
    }
}

package com.example.readflow.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.worker.IndexScheduler
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.LibraryFilter
import com.example.readflow.model.NormRect
import com.example.readflow.model.ResultState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryUiState(
    val query: String = "",
    val books: ResultState<List<Book>> = ResultState.Loading,
    val importInFlight: Boolean = false,
    val message: String? = null,
    /** F1.2 import summary sheet: "3 added, 1 duplicate, 1 failed: why". */
    val importSummary: ImportSummary? = null,
    /** F1.4 UI selection state. */
    val sort: LibraryFilter.Sort = LibraryFilter.Sort.RECENT,
    val statusFilter: LibraryFilter.StatusFilter = LibraryFilter.StatusFilter.ALL,
    val selectedIds: Set<String> = emptySet(),
    val gridView: Boolean = false,
)

/** Outcome roll-up for a batch import (F1.2). */
data class ImportSummary(
    val added: Int,
    val duplicates: Int,
    val failures: List<String>,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val importer: BookImporter,
    private val fileStore: FileStore,
    private val engineFactory: DocumentEngineFactory,
    private val importIntentBus: ImportIntentBus,
    private val indexScheduler: IndexScheduler,
) : ViewModel() {

    private val queryFlow = MutableStateFlow("")

    private val booksFlow = queryFlow.flatMapLatest { q ->
        if (q.isBlank()) bookRepository.observeLibrary() else bookRepository.observeSearch(q)
    }.catch { emit(emptyList()) }

    private val _importInFlight = MutableStateFlow(false)
    private val _message = MutableStateFlow<String?>(null)
    private val _importSummary = MutableStateFlow<ImportSummary?>(null)
    private val selection = MutableStateFlow(LibraryFilter.Selection())
    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _gridView = MutableStateFlow(false)

    val uiState: StateFlow<LibraryUiState> =
        combine(
            queryFlow, booksFlow, _importInFlight, _message, _importSummary,
            selection, _selectedIds, _gridView,
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val books = values[1] as List<Book>
            @Suppress("UNCHECKED_CAST")
            val sel = values[5] as LibraryFilter.Selection
            @Suppress("UNCHECKED_CAST")
            val selectedIds = values[6] as Set<String>
            val query = values[0] as String
            LibraryUiState(
                query = query,
                books = when {
                    books.isEmpty() && query.isBlank() && sel == LibraryFilter.Selection() ->
                        ResultState.Empty(EmptyReason.NO_BOOKS)
                    books.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                    else -> ResultState.Success(LibraryFilter.appliedTo(books, sel))
                },
                importInFlight = values[2] as Boolean,
                message = values[3] as String?,
                importSummary = values[4] as ImportSummary?,
                sort = sel.sort,
                statusFilter = sel.status,
                selectedIds = selectedIds,
                gridView = values[7] as Boolean,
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
    }

    fun setQuery(value: String) {
        queryFlow.value = value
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

    fun consumeMessage() {
        _message.value = null
    }

    fun importBook(uri: Uri) = importBooks(listOf(uri))

    fun importBooks(uris: List<Uri>) {
        if (_importInFlight.value) return
        _importInFlight.value = true
        viewModelScope.launch {
            var added = 0
            var duplicates = 0
            val failures = mutableListOf<String>()
            uris.forEach { uri ->
                importer.import(uri).fold(
                    onSuccess = { outcome ->
                        when (outcome) {
                            is BookImporter.ImportOutcome.Imported -> {
                                added++
                                _message.value = null
                                val book = bookRepository.get(outcome.bookId)
                                if (book != null) {
                                    runCatching { generateCover(book) }
                                }
                            }
                            BookImporter.ImportOutcome.Duplicate -> duplicates++
                        }
                    },
                    onFailure = { e ->
                        failures.add((e as? AppError)?.userMessage ?: IMPORT_FAILED_MESSAGE)
                    },
                )
            }
            _importInFlight.value = false
            _importSummary.value = ImportSummary(added, duplicates, failures)
            // WS-6.3: metadata/pages indexing happens in the background, never here.
            indexScheduler.requestIndexing()
        }
    }

    /** Dismisses the summary sheet after the user acknowledges it. */
    fun consumeImportSummary() {
        _importSummary.value = null
    }

    /**
     * Renders the first page to a bounded-width PNG in app-private storage (spec F1).
     * Best-effort: EPUB/DOCX covers arrive with their engine; failures keep coverPath null.
     * Render + encode happen on [Dispatchers.IO]; only the DB write hops back.
     */
    private suspend fun generateCover(book: Book) {
        if (book.coverPath != null) return
        withContext(Dispatchers.IO) {
            val opened = engineFactory.open(book, password = null).getOrNull() ?: return@withContext
            try {
                val page = opened.renderRegion(0, FULL_PAGE, COVER_RENDER_SCALE) ?: return@withContext
                val scaled = if (page.width > COVER_WIDTH_PX) {
                    val height = (page.height * COVER_WIDTH_PX.toFloat() / page.width).toInt()
                        .coerceAtLeast(1)
                    android.graphics.Bitmap.createScaledBitmap(page, COVER_WIDTH_PX, height, true)
                } else {
                    page
                }
                val bytes = ByteArrayOutputStream().use { out ->
                    scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, COVER_PNG_QUALITY, out)
                    out.toByteArray()
                }
                val target = fileStore.thumbnailsDir.resolve("${book.id}.png")
                fileStore.writeAtomic(target, bytes)
                bookRepository.setCover(book.id, target.absolutePath)
                if (scaled !== page) scaled.recycle()
                page.recycle()
            } catch (_: Exception) {
                // Cover is cosmetic — never fail the import over it.
            } finally {
                opened.close()
            }
        }
    }

    fun deleteBook(book: Book) {
        viewModelScope.launch {
            bookRepository.delete(book.id)
            runCatching { java.io.File(book.storedPath).delete() }
        }
    }

    /** F1.4 bulk delete with Undo support pending; selection cleared after. */
    fun deleteSelection() {
        val ids = _selectedIds.value
        viewModelScope.launch {
            ids.forEach { id ->
                bookRepository.get(id)?.let { book ->
                    bookRepository.delete(book.id)
                    runCatching { java.io.File(book.storedPath).delete() }
                }
            }
            clearSelection()
        }
    }

    fun toggleFavorite(book: Book) {
        viewModelScope.launch { bookRepository.setFavorite(book.id, !book.favorite) }
    }

    companion object {
        const val DUPLICATE_MESSAGE = "This book is already in your library."
        const val IMPORT_FAILED_MESSAGE = "Import failed. Please try again."

        /** Cover geometry (rule 13: named constants, no magic numbers). */
        const val COVER_WIDTH_PX = 480
        const val COVER_RENDER_SCALE = 1f
        const val COVER_PNG_QUALITY = 90

        private val FULL_PAGE = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

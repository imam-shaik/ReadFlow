package com.example.readflow.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.files.GeneratedCover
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
        // F1.2: reflect the persisted import work in the UI — progress comes from
        // the running worker, the summary sheet from the finished batch's output.
        viewModelScope.launch {
            indexScheduler.observeImportInfo().collect { info ->
                _importInFlight.value = info.running
                val addedCount = info.added
                if (!info.running && addedCount != null) {
                    _importSummary.value = ImportSummary(
                        added = addedCount,
                        duplicates = info.duplicates ?: 0,
                        failures = info.failures,
                    )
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

    /**
     * F1.2: imports enqueue persisted WorkManager work — process death mid-batch
     * loses nothing, and the work resumes when the app returns. Progress and the
     * result summary are observed from the unique work chain below.
     */
    fun importBooks(uris: List<Uri>) {
        if (_importInFlight.value) return
        indexScheduler.enqueueImport(uris)
        _importInFlight.value = true
    }

    /** Dismisses the summary sheet after the user acknowledges it. */
    fun consumeImportSummary() {
        _importSummary.value = null
    }

    /**
     * F2 covers, best-effort per format: PDF renders page 1; EPUB extracts the
     * publication cover; DOCX/DOC (and any cover-less format) fall back to a
     * generated typographic cover — never a generic file icon. Render + encode
     * on [Dispatchers.IO]; only the DB write hops back; failures keep the book
     * coverless without failing the import.
     */
    private suspend fun generateCover(book: Book) {
        if (book.coverPath != null) return
        withContext(Dispatchers.IO) {
            val bitmap: android.graphics.Bitmap? = when (book.format) {
                com.example.readflow.model.BookFormat.PDF -> {
                    val opened = engineFactory.open(book, password = null).getOrNull()
                        ?: return@withContext
                    try {
                        opened.renderRegion(0, FULL_PAGE, COVER_RENDER_SCALE)
                            ?.let { scaleDown(it) }
                    } finally {
                        opened.close()
                    }
                }
                com.example.readflow.model.BookFormat.EPUB -> {
                    val opened = engineFactory.open(book, password = null).getOrNull()
                        ?: return@withContext
                    try {
                        opened.coverBitmap(COVER_WIDTH_PX)
                    } finally {
                        opened.close()
                    }
                }
                else -> null // DOCX/DOC: converted EPUBs rarely carry a cover
            }
            val finalBitmap = bitmap ?: GeneratedCover.render(
                title = book.title,
                author = book.author,
                width = COVER_WIDTH_PX,
                height = COVER_HEIGHT_PX,
            )
            try {
                val bytes = ByteArrayOutputStream().use { out ->
                    finalBitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, COVER_PNG_QUALITY, out)
                    out.toByteArray()
                }
                val target = fileStore.thumbnailsDir.resolve("${book.id}.png")
                fileStore.writeAtomic(target, bytes)
                bookRepository.setCover(book.id, target.absolutePath)
            } finally {
                finalBitmap.recycle()
            }
        }
    }

    /** Bounded-width scale helper shared by the PDF path. */
    private fun scaleDown(page: android.graphics.Bitmap): android.graphics.Bitmap =
        if (page.width > COVER_WIDTH_PX) {
            val height = (page.height * COVER_WIDTH_PX.toFloat() / page.width).toInt().coerceAtLeast(1)
            android.graphics.Bitmap.createScaledBitmap(page, COVER_WIDTH_PX, height, true)
        } else {
            page
        }

    /**
     * F1.6 removal with the notes choice: "Remove book and its notes" deletes the
     * annotation rows + media; "Remove, keep notes archive" keeps rows. Both leave
     * the user's original picked file untouched (N3) and cascade position/sessions.
     */
    fun deleteBook(book: Book, deleteNotes: Boolean) {
        viewModelScope.launch {
            bookRepository.removeBookCompletely(
                id = book.id,
                deleteNotes = deleteNotes,
                storedPath = book.storedPath,
                coverPath = book.coverPath,
                readablePath = book.readablePath,
            )
        }
    }

    /** F1.4 bulk removal with the same notes choice; selection cleared after. */
    fun deleteSelection(deleteNotes: Boolean) {
        val ids = _selectedIds.value
        viewModelScope.launch {
            ids.forEach { id ->
                bookRepository.get(id)?.let { book ->
                    deleteBook(book, deleteNotes)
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
        const val COVER_HEIGHT_PX = 720
        const val COVER_RENDER_SCALE = 1f
        const val COVER_PNG_QUALITY = 90

        private val FULL_PAGE = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

package com.example.readflow.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.importer.BookImporter
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.EmptyReason
import com.example.readflow.model.ResultState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LibraryUiState(
    val query: String = "",
    val books: ResultState<List<Book>> = ResultState.Loading,
    val importInFlight: Boolean = false,
    val message: String? = null,
    /** F1.2 import summary sheet: "3 added, 1 duplicate, 1 failed: why". */
    val importSummary: ImportSummary? = null,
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
    private val fileStore: com.example.readflow.data.files.FileStore,
    private val engineFactory: com.example.readflow.document.DocumentEngineFactory,
    private val importIntentBus: com.example.readflow.data.importer.ImportIntentBus,
) : ViewModel() {

    private val queryFlow = MutableStateFlow("")

    private val booksFlow = queryFlow.flatMapLatest { q ->
        if (q.isBlank()) bookRepository.observeLibrary() else bookRepository.observeSearch(q)
    }.catch { emit(emptyList()) }

    private val _importInFlight = MutableStateFlow(false)
    private val _message = MutableStateFlow<String?>(null)
    private val _importSummary = MutableStateFlow<ImportSummary?>(null)

    val uiState: StateFlow<LibraryUiState> =
        combine(queryFlow, booksFlow, _importInFlight, _message, _importSummary) {
                q, books, importing, message, summary,
            ->
            LibraryUiState(
                query = q,
                books = when {
                    books.isEmpty() && q.isBlank() -> ResultState.Empty(EmptyReason.NO_BOOKS)
                    books.isEmpty() -> ResultState.Empty(EmptyReason.NO_RESULTS)
                    else -> ResultState.Success(books)
                },
                importInFlight = importing,
                message = message,
                importSummary = summary,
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
                                bookRepository.get(outcome.bookId)?.let { generateCover(it) }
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
        }
    }

    /** Dismisses the summary sheet after the user acknowledges it. */
    fun consumeImportSummary() {
        _importSummary.value = null
    }

    /**
     * Renders the first page to a bounded-width PNG in app-private storage (spec F1).
     * Best-effort: EPUB/DOCX covers arrive with their engine; failures keep coverPath null.
     */
    private suspend fun generateCover(book: com.example.readflow.model.Book) {
        if (book.coverPath != null) return
        val opened = engineFactory.open(book, password = null).getOrNull() ?: return
        try {
            val page = opened.renderRegion(0, FULL_PAGE, COVER_RENDER_SCALE) ?: return
            val scaled = if (page.width > COVER_WIDTH_PX) {
                val height = (page.height * COVER_WIDTH_PX.toFloat() / page.width).toInt().coerceAtLeast(1)
                android.graphics.Bitmap.createScaledBitmap(page, COVER_WIDTH_PX, height, true)
            } else {
                page
            }
            val bytes = java.io.ByteArrayOutputStream().use { out ->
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

    fun deleteBook(book: Book) {
        viewModelScope.launch {
            bookRepository.delete(book.id)
            runCatching { File(book.storedPath).delete() }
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

        private val FULL_PAGE = com.example.readflow.model.NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

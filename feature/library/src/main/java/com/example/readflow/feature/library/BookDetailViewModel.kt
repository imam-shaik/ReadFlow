package com.example.readflow.feature.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.worker.BookCoverRegenerator
import com.example.readflow.model.Book
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * C.1: everything the detail route shows — full metadata, reading progress,
 * favourite, cover regeneration, collection membership and the undoable removal.
 */
/**
 * RP-161: load lifecycle of the detail route. Before, the UI only had
 * `book == null` (spinner) and a `missing` flag that required an explicit
 * removal — a bad route id therefore spun forever. The sealed state makes
 * "not found" reachable without a removal and keeps the spinner honest.
 */
sealed interface BookDetailStatus {
    /** No library emission yet — spinner. */
    data object Loading : BookDetailStatus

    /** The library loaded and this id is not in it (bad link or purge). */
    data object NotFound : BookDetailStatus

    /** The book is on screen. */
    data object Ready : BookDetailStatus
}

data class BookDetailUiState(
    val book: Book? = null,
    val status: BookDetailStatus = BookDetailStatus.Loading,
    val collections: List<CollectionMembership> = emptyList(),
    val undoPending: Boolean = false,
    /** RP-174: cover regeneration in flight — the button disables and spins. */
    val regenerateCoverInFlight: Boolean = false,
)

/** A collection with this book's membership flag baked in for the checkbox UI. */
data class CollectionMembership(
    val id: String,
    val name: String,
    val contains: Boolean,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BookDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val coverRegenerator: BookCoverRegenerator,
) : ViewModel() {

    private val bookId: String = checkNotNull(savedStateHandle[ARG_BOOK_ID])

    private val undoable = MutableStateFlow(false)

    /** RP-174: cover regeneration in flight (double-tap guard + button state). */
    private val regenerateInFlight = MutableStateFlow(false)

    /**
     * Per-collection membership flows, flat-mapped into one list flow.
     *
     * RP-145: `combine(List<Flow>)` over an **empty** list never emits, which
     * stalled the whole `uiState` combine and left the detail route spinning
     * forever for a user with no collections. Zero collections short-circuit
     * to an empty membership list instead.
     */
    private val membershipsFlow: kotlinx.coroutines.flow.Flow<List<Pair<String, Boolean>>> =
        bookRepository.observeCollections()
            .map { collections -> collections.map { it.id } }
            .map { ids ->
                val perCollection = ids.map { id ->
                    bookRepository.observeBookIdsOfCollection(id)
                        .map { members -> id to (bookId in members) }
                }
                if (perCollection.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(perCollection) { it.toList() }
                }
            }
            .flatMapLatest { it }

    val uiState: StateFlow<BookDetailUiState> = combine(
        bookRepository.observeLibrary().map { books -> books.firstOrNull { it.id == bookId } },
        bookRepository.observeCollections(),
        membershipsFlow,
        undoable,
        regenerateInFlight,
    ) { book, collections, memberships, canUndo, regenerating ->
        val containsById = memberships.toMap()
        BookDetailUiState(
            book = book,
            // The first emission is also the verdict: combine cannot run
            // before the library flow answers, so `null` here means the id
            // really is absent (RP-161), not "still loading".
            status = if (book == null) BookDetailStatus.NotFound else BookDetailStatus.Ready,
            collections = collections.map { collection ->
                CollectionMembership(
                    id = collection.id,
                    name = collection.name,
                    contains = containsById[collection.id] ?: false,
                )
            },
            undoPending = canUndo,
            regenerateCoverInFlight = regenerating,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBED_TIMEOUT_MS), BookDetailUiState())

    fun toggleFavorite() {
        val book = uiState.value.book ?: return
        viewModelScope.launch { bookRepository.setFavorite(book.id, !book.favorite) }
    }

    /**
     * F2: re-render the cover through the :app pipeline.
     * RP-174: reports in flight while the regenerator runs and swallows a
     * second tap until it returns (one regeneration per press).
     */
    fun regenerateCover() {
        if (regenerateInFlight.value) return
        regenerateInFlight.value = true
        viewModelScope.launch {
            try {
                coverRegenerator.regenerateFor(bookId)
            } finally {
                regenerateInFlight.value = false
            }
        }
    }

    fun addTo(collectionId: String) {
        viewModelScope.launch { bookRepository.addBookToCollection(collectionId, bookId) }
    }

    fun removeFrom(collectionId: String) {
        viewModelScope.launch { bookRepository.removeBookFromCollection(collectionId, bookId) }
    }

    fun createCollectionAndAdd(name: String) {
        viewModelScope.launch {
            val created = bookRepository.createCollection(name) ?: return@launch
            bookRepository.addBookToCollection(created.id, bookId)
        }
    }

    /**
     * C.1 removal: soft delete so Undo stays possible; the notes choice decides
     * the fate of annotations at purge time (captured for the purge worker via
     * the removal record — kept with the same semantics as the library dialog).
     * The route flips to `NotFound` on its own once the book leaves the
     * library, so only the undo window is tracked here (RP-161).
     */
    fun remove(deleteNotes: Boolean) {
        viewModelScope.launch {
            bookRepository.removeBook(bookId, deleteNotes)
            undoable.value = true
        }
    }

    /** Undo restores the book; the screen refreshes from Room. */
    fun undoRemoval() {
        undoable.value = false
        viewModelScope.launch {
            bookRepository.restoreBook(bookId)
        }
    }

    fun consumeUndo() {
        undoable.value = false
    }

    companion object {
        const val ARG_BOOK_ID = "bookId"

        const val SUBSCRIBED_TIMEOUT_MS = 5_000L
    }
}

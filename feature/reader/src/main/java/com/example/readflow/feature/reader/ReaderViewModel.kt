package com.example.readflow.feature.reader

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.data.repository.LocationJson
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ReaderUiState {
    data object Loading : ReaderUiState
    data class Ready(
        val book: Book,
        val progress: ProgressSnapshot,
        val savedMessage: String? = null,
    ) : ReaderUiState

    data class Error(val message: String, val retryable: Boolean) : ReaderUiState
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val engineFactory: DocumentEngineFactory,
    private val sessionRecorder: com.example.readflow.data.repository.SessionRecorder,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    private val _state = MutableStateFlow<ReaderUiState>(ReaderUiState.Loading)
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var session: DocumentSession? = null
    private var progressJob: kotlinx.coroutines.Job? = null
    private var flushJob: kotlinx.coroutines.Job? = null

    init {
        open()
    }

    fun open() {
        _state.value = ReaderUiState.Loading
        viewModelScope.launch {
            val book = bookRepository.get(bookId)
            if (book == null) {
                _state.value = ReaderUiState.Error(AppError.NotFound().userMessage, retryable = false)
                return@launch
            }
            val result = engineFactory.open(book, password = null)
            result.fold(
                onSuccess = { s ->
                    session?.close()
                    session = s
                    bookRepository.markOpened(bookId, System.currentTimeMillis())
                    sessionRecorder.start(bookId)
                    flushJob?.cancel()
                    flushJob = viewModelScope.launch {
                        while (true) {
                            kotlinx.coroutines.delay(com.example.readflow.data.repository.SessionRecorder.AUTO_FLUSH_INTERVAL_MS)
                            sessionRecorder.flush()
                        }
                    }
                    val saved = bookRepository.savedLocation(bookId)
                    if (saved != null) runCatching { s.goTo(saved) }
                    progressJob?.cancel()
                    progressJob = viewModelScope.launch {
                        s.progress.collect { snapshot ->
                            _state.value = ReaderUiState.Ready(book, snapshot)
                        }
                    }
                },
                onFailure = { e ->
                    val appError = e as? AppError
                    _state.value = ReaderUiState.Error(
                        message = appError?.userMessage ?: "Couldn't open this document.",
                        retryable = e is AppError.Io,
                    )
                },
            )
        }
    }

    fun previousPage() = step(-1)

    fun nextPage() = step(+1)

    private fun step(delta: Int) {
        val s = session ?: return
        val location = s.currentLocation() as? ReadingLocation.Pdf ?: return
        val target = location.page + delta
        val totalPages = s.progress.value.totalPages
        if (target < 0 || totalPages <= 0 || target >= totalPages) return
        navigateTo(location.copy(page = target))
    }

    fun goTo(page: Int) {
        val s = session ?: return
        val location = s.currentLocation() as? ReadingLocation.Pdf ?: return
        navigateTo(location.copy(page = page))
    }

    private fun navigateTo(location: ReadingLocation.Pdf) {
        val s = session ?: return
        viewModelScope.launch {
            s.goTo(location)
            persistLocation(s, location)
            sessionRecorder.pageAdvanced()
        }
    }

    private suspend fun persistLocation(session: DocumentSession, location: ReadingLocation) {
        val snapshot = session.progress.value
        bookRepository.savePosition(
            bookId = bookId,
            location = LocationJson(Mappers.locationToJson(location)),
            currentPage = snapshot.currentPage,
            fraction = snapshot.fraction,
            furthestPage = snapshot.currentPage,
            now = System.currentTimeMillis(),
        )
    }

    /** Renders one page for the reader surface; scale is in page-pixel units (density-scaled). */
    suspend fun renderPage(page: Int, scale: Float): Bitmap? = withContext(Dispatchers.Main) {
        session?.renderRegion(page, FULL_PAGE, scale)
    }

    override fun onCleared() {
        flushJob?.cancel()
        progressJob?.cancel()
        sessionRecorder.stopAsync()
        session?.close()
        session = null
    }

    companion object {
        private val FULL_PAGE = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

package com.example.readflow.feature.speedread

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.SpeedTiming
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SpeedUiState(
    val loading: Boolean = true,
    val words: List<String> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val wpm: Int = SpeedTiming.DEFAULT_WPM,
    val pauses: SpeedTiming.PauseLevel = SpeedTiming.PauseLevel.NORMAL,
    val message: String? = null,
    val done: Boolean = false,
) {
    val currentWord: String get() = words.getOrNull(index).orEmpty()
    val fraction: Float
        get() = if (words.isEmpty()) 0f else (index + 1f) / words.size
}

@HiltViewModel
class SpeedViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
    private val engineFactory: DocumentEngineFactory,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    private val _state = MutableStateFlow(SpeedUiState())
    val state: StateFlow<SpeedUiState> = _state.asStateFlow()

    private var session: DocumentSession? = null
    private var playbackJob: Job? = null

    init {
        loadText()
    }

    private fun loadText() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, message = null) }
            val settings = settingsRepository.settings.first()
            val baseWpm = SpeedTiming.clampWpm(settings.speedDefaultWpm)
            _state.update { it.copy(wpm = baseWpm) }

            val book = bookRepository.get(bookId)
            if (book == null) {
                _state.update { it.copy(loading = false, message = AppError.NotFound().userMessage) }
                return@launch
            }
            val opened = engineFactory.open(book, password = null)
            opened.fold(
                onSuccess = { s ->
                    session = s
                    val from = bookRepository.savedLocation(bookId) ?: ReadingLocation.Pdf(0)
                    val window = s.textWindow(from, SPEED_WINDOW_CHARS)
                    val words = SpeedTiming.tokenize(window.text)
                    if (words.isEmpty()) {
                        _state.update { it.copy(loading = false, message = NO_TEXT_MESSAGE) }
                    } else {
                        _state.update { it.copy(loading = false, words = words, index = 0) }
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            loading = false,
                            message = (e as? AppError)?.userMessage ?: "Couldn't open this book.",
                        )
                    }
                },
            )
        }
    }

    fun togglePlay() {
        if (_state.value.playing) pause() else play()
    }

    fun play() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.words.isEmpty()) return
        _state.update { it.copy(playing = true, done = false) }
        playbackJob = viewModelScope.launch {
            var i = _state.value.index
            val words = _state.value.words
            while (i < words.size) {
                val word = words[i]
                _state.update { it.copy(index = i) }
                delay(SpeedTiming.delayMsFor(word, _state.value.wpm, _state.value.pauses))
                i++
            }
            _state.update { it.copy(playing = false, done = true, index = words.lastIndex) }
        }
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playing = false) }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playing = false, index = 0, done = false) }
    }

    fun nextWord() {
        pause()
        _state.update { it.copy(index = (it.index + 1).coerceAtMost(it.words.lastIndex.coerceAtLeast(0))) }
    }

    fun previousWord() {
        pause()
        _state.update { it.copy(index = (it.index - 1).coerceAtLeast(0)) }
    }

    fun setWpm(wpm: Int) {
        pause()
        _state.update { it.copy(wpm = SpeedTiming.clampWpm(wpm)) }
    }

    override fun onCleared() {
        playbackJob?.cancel()
        session?.close()
        session = null
    }

    companion object {
        /** One import window keeps memory bounded (spec: unbounded memory is forbidden). */
        const val SPEED_WINDOW_CHARS = 20_000
        const val NO_TEXT_MESSAGE = "This document has no extractable text for speed reading yet."
    }
}

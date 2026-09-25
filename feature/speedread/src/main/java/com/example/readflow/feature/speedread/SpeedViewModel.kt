package com.example.readflow.feature.speedread

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.model.RsvpTimeline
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SpeedUiState(
    val loading: Boolean = true,
    val words: List<String> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val wpm: Int = RsvpTimeline.DEFAULT_WPM,
    val pauses: SpeedTiming.PauseLevel = SpeedTiming.PauseLevel.NORMAL,
    val message: String? = null,
    val done: Boolean = false,
    /** F11.3 grouping: tokens shown per display step (1–5). */
    val grouping: Int = 1,
    /** F11.3: index of the ORP letter inside [currentWord] (fixed centre guide). */
    val orpIndex: Int = 0,
    /** F11.5 warm-up: true while the 70→100 % ramp is active. */
    val warmup: Boolean = false,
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
            val baseWpm = RsvpTimeline.clampWpm(settings.speedDefaultWpm)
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

    /**
     * §6.1 deadline scheduler: each chunk's display deadline is an absolute
     * sum from the playback anchor (`anchorMs + Σ chunk delays`). No measured
     * latency is ever added to the schedule, so per-token drift cannot
     * accumulate (< 5 % over 5 min acceptance). Pausing/resuming or changing
     * the WPM re-anchors the schedule at the cursor.
     */
    fun play() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.words.isEmpty()) return
        _state.update { it.copy(playing = true, done = false) }
        playbackJob = viewModelScope.launch {
            val words = _state.value.words
            val grouping = RsvpTimeline.chunkSize(_state.value.grouping)
            val anchorMs = System.nanoTime() / NANOS_PER_MS
            val warmupStartMs = anchorMs
            var scheduledMs = 0L
            var step = _state.value.index
            while (isActive && step < words.size) {
                val chunkEnd = minOf(step + grouping, words.size)
                val chunk = words.subList(step, chunkEnd)
                val nowMs = System.nanoTime() / NANOS_PER_MS
                val warmupActive = nowMs - warmupStartMs < RsvpTimeline.WARMUP_DURATION_MS
                val effectiveWpm = if (warmupActive) {
                    RsvpTimeline.warmupWpm(_state.value.wpm, nowMs - warmupStartMs)
                } else {
                    _state.value.wpm
                }
                _state.update {
                    it.copy(
                        index = step,
                        orpIndex = RsvpTimeline.orpIndex(chunk.first()),
                        warmup = warmupActive,
                    )
                }
                scheduledMs += chunk.sumOf { RsvpTimeline.delayMsFor(it, effectiveWpm) }
                val remaining = anchorMs + scheduledMs - System.nanoTime() / NANOS_PER_MS
                if (remaining > 0) delay(remaining)
                step = chunkEnd
            }
            if (words.isNotEmpty()) {
                _state.update { it.copy(playing = false, done = true, index = words.lastIndex, warmup = false) }
            }
        }
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playing = false, warmup = false) }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playing = false, index = 0, done = false, warmup = false) }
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
        _state.update { it.copy(wpm = RsvpTimeline.clampWpm(wpm)) }
    }

    /** F11.2 tiered presets. */
    fun applyPreset(preset: RsvpTimeline.Preset) {
        setWpm(preset.wpm)
    }

    fun setGrouping(size: Int) {
        pause()
        _state.update { it.copy(grouping = RsvpTimeline.chunkSize(size)) }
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

        /** Nanoseconds per millisecond for the deadline clock. */
        const val NANOS_PER_MS = 1_000_000L
    }
}

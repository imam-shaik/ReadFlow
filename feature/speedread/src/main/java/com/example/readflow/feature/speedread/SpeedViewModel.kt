package com.example.readflow.feature.speedread

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.LocationJson
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.model.RsvpTimeline
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.SpeedTiming
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** RP-105: exit-position writes that must outlive [viewModelScope]. */
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    val bookId: String = checkNotNull(savedStateHandle["bookId"]) { "bookId missing from route" }

    /**
     * RP-107: no speed-reading launch may reach the default uncaught handler —
     * a failure is logged and the UI keeps its last state instead of crashing.
     */
    private val safeHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.w(LOG_TAG, "speed-read coroutine failed", throwable)
    }

    private val _state = MutableStateFlow(SpeedUiState())
    val state: StateFlow<SpeedUiState> = _state.asStateFlow()

    private var session: DocumentSession? = null
    private var playbackJob: Job? = null

    /** F11 exit mapping: the location the current speed window started from. */
    private var windowStartLocation: ReadingLocation? = null

    /** Last token index already persisted — avoids re-writing the same stop position. */
    private var persistedIndex: Int = -1

    init {
        loadText()
    }

    private fun loadText() {
        viewModelScope.launch(context = safeHandler) {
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
                    if (!isActive) {
                        // RP-107: superseded open must not leak the session.
                        s.close()
                        return@launch
                    }
                    session = s
                    // RP-142: the engine's own start position is the format-correct
                    // default — a PDF gets page 0, a reflowable book its own locator.
                    val from = bookRepository.savedLocation(bookId) ?: s.currentLocation()
                    val window = s.textWindow(from, SPEED_WINDOW_CHARS)
                    // §7.4: tokenizing a full window is CPU work — never on Main.
                    val words = withContext(Dispatchers.Default) { SpeedTiming.tokenize(window.text) }
                    if (words.isEmpty()) {
                        _state.update { it.copy(loading = false, message = NO_TEXT_MESSAGE) }
                    } else {
                        windowStartLocation = from
                        persistedIndex = -1
                        _state.update { it.copy(loading = false, words = words, index = 0) }
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            loading = false,
                            message = (e as? AppError)?.userMessage ?: GENERIC_OPEN_FAILURE,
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
        playbackJob = viewModelScope.launch(context = safeHandler) {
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
                scheduledMs += RsvpTimeline.chunkDelayMs(chunk, effectiveWpm)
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
        flushExitPosition()
    }

    /**
     * F11 exit mapping (RP-105): persist the reader location for the token on
     * screen, so the normal reader resumes within ±1 sentence of the stop point.
     * Engines that cannot map tokens return null and the previously saved
     * position stands. Also persists the last WPM as the new default (F11.5).
     * Awaiting form: [pause]/[stop] call it through the wrapper, back-navigation
     * and teardown run it under `NonCancellable`.
     */
    suspend fun flushExitPositionNow(tokenIndex: Int, session: DocumentSession?) {
        val from = windowStartLocation ?: return
        val s = session ?: return
        val snapshot = _state.value
        if (snapshot.words.isEmpty()) return
        val index = tokenIndex.coerceIn(0, snapshot.words.lastIndex)
        if (index != persistedIndex) {
            val mapped = s.locationAfterTokens(from, index)
            if (mapped != null) {
                val progress = s.progress.value
                val page1Based = (mapped as? ReadingLocation.Pdf)?.page?.plus(1) ?: progress.currentPage
                bookRepository.savePosition(
                    bookId = bookId,
                    location = LocationJson(Mappers.locationToJson(mapped)),
                    currentPage = page1Based,
                    fraction = progress.fraction,
                    // RP-106: the repository keeps the stored maximum, so this can
                    // never lower what the reader already reached.
                    furthestPage = page1Based,
                    now = System.currentTimeMillis(),
                )
                persistedIndex = index
            }
        }
        settingsRepository.setDefaultWpm(snapshot.wpm)
    }

    /** RP-105: fire-and-forget flush behind pause(). */
    private fun flushExitPosition() {
        val index = _state.value.index
        viewModelScope.launch(context = safeHandler) { flushExitPositionNow(index, session) }
    }

    /** RP-105: awaiting flush — the back handler completes it before navigating. */
    suspend fun flushExitPositionNow() {
        flushExitPositionNow(_state.value.index, session)
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        // RP-105: Stop is an exit too — capture the cursor before it resets.
        val stopIndex = _state.value.index
        viewModelScope.launch(context = safeHandler) { flushExitPositionNow(stopIndex, session) }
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

    /** F11.1 readability presets: speed **and** words-per-chunk land together. */
    fun applyPreset(preset: RsvpTimeline.Preset) {
        setWpm(preset.wpm)
        setGrouping(preset.grouping)
    }

    /** F11.5 Controls: the spec's plain speed steps; grouping is untouched. */
    fun applyWpmPreset(preset: RsvpTimeline.WpmPreset) {
        setWpm(preset.wpm)
    }

    fun setGrouping(size: Int) {
        pause()
        _state.update { it.copy(grouping = RsvpTimeline.chunkSize(size)) }
    }

    /**
     * RP-105: leaving speed reading lands the exit position even though
     * [viewModelScope] is already cancelled — the write runs under
     * `NonCancellable` on the application scope, and the session is closed only
     * after that write finished using it.
     */
    override fun onCleared() {
        playbackJob?.cancel()
        val s = session
        session = null
        val lastIndex = _state.value.index
        appScope.launch(NonCancellable + safeHandler) {
            try {
                flushExitPositionNow(lastIndex, s)
            } finally {
                s?.close()
            }
        }
    }

    companion object {
        /** RP-107: log tag for speed-read coroutine failures (never user-facing). */
        private const val LOG_TAG = "ReadFlowSpeed"

        /** One import window keeps memory bounded (spec: unbounded memory is forbidden). */
        const val SPEED_WINDOW_CHARS = 20_000
        const val NO_TEXT_MESSAGE = "This document has no extractable text for speed reading yet."
        const val GENERIC_OPEN_FAILURE = "Couldn't open this book."

        /** Nanoseconds per millisecond for the deadline clock. */
        const val NANOS_PER_MS = 1_000_000L
    }
}

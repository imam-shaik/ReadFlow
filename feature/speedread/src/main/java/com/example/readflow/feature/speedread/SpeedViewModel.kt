package com.example.readflow.feature.speedread

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.LocationJson
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.chapterLabelFor
import com.example.readflow.model.ActiveTimeLedger
import com.example.readflow.model.AppError
import com.example.readflow.model.Annotation
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.PdfAnchor
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.RsvpTimeline
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.ReflowAnchor
import com.example.readflow.model.SpeedTiming
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * RP-122 (F11 appearance, spec `docs/BUILD_PLAN.md:335`): how the speed
 * display looks, read from [SettingsRepository] once the window loads. The
 * shared reading controls (theme, font family, font size) travel with the
 * speed-only options so the whole display moves together; the screen never
 * touches DataStore itself (rule 8).
 */
data class SpeedAppearance(
    val readerTheme: String = "LIGHT",
    val fontFamily: String? = null,
    val fontSizePercent: Int? = null,
    val fontWeight: String = SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_NORMAL,
    val dyslexiaFont: Boolean = false,
    val orpColor: Int = SettingsRepository.AppSettings.ORP_COLOR_FOLLOW_TEXT,
    val guideLines: Boolean = true,
    val chunkWidthPercent: Int = SettingsRepository.AppSettings.DEFAULT_SPEED_CHUNK_WIDTH_PERCENT,
)

/** RP-122: one settings read feeds exactly one immutable appearance value. */
private fun SettingsRepository.AppSettings.toSpeedAppearance() = SpeedAppearance(
    readerTheme = readerTheme,
    fontFamily = typeFontFamily,
    fontSizePercent = typeFontSizePercent,
    fontWeight = speedFontWeight,
    dyslexiaFont = speedDyslexiaFont,
    orpColor = speedOrpColor,
    guideLines = speedGuideLines,
    chunkWidthPercent = speedChunkWidthPercent,
)

/**
 * RP-131 (F11): the one thing the speed screen renders.
 *
 * [SpeedUiState] carries five booleans and a nullable message, and several of
 * the combinations they allow cannot happen in a session that behaves
 * (`loading && done`, a `message` once words are on screen, `done && playing`).
 * The screen used to pick between them with an order-dependent `when`, so which
 * branch won depended on where a future reader happened to insert it. This
 * sealed set is where that choice is made once, in [SpeedUiState.phase], and
 * the screen's top-level `when` is exhaustive over it.
 *
 * The playback chrome — [SpeedUiState.playing], [SpeedUiState.warmup],
 * [SpeedUiState.countdown], [SpeedUiState.done] — deliberately stays out: they
 * are independent overlays *on* the ready screen (a countdown can run while
 * paused, warm-up only while playing), so they are axes rather than phases and
 * folding them in would invent states that cannot occur.
 */
sealed interface SpeedPhase {
    /** Text has not resolved yet: the spinner, whatever else is known. */
    data object Loading : SpeedPhase

    /**
     * Nothing to play and [message] is what the reader is told — an open that
     * failed or a book with no readable text. Only reachable with no words on
     * screen, so it can never cover text the reader could have used.
     */
    data class Unavailable(val message: String) : SpeedPhase

    /** Words are on screen; the playback chrome drives what happens next. */
    data object Ready : SpeedPhase
}

data class SpeedUiState(
    val loading: Boolean = true,
    val words: List<String> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val wpm: Int = RsvpTimeline.DEFAULT_WPM,
    /**
     * RP-050 (F11 §6.1): the stored "Punctuation pauses" strength driving the
     * deadline scheduler — Off/Light/Normal/Strong, filled from settings when
     * the window loads (the old `pauses: SpeedTiming.PauseLevel` was never
     * read, so the setting never reached playback).
     */
    val pauseSetting: RsvpTimeline.PauseSetting = RsvpTimeline.PauseSetting.NORMAL,
    val message: String? = null,
    val done: Boolean = false,
    /** F11.1 grouping: tokens shown per display step (1–5). */
    val grouping: Int = 1,
    /** F11.1: index of the ORP letter inside [currentWord] (fixed centre guide). */
    val orpIndex: Int = 0,
    /** F11 Controls warm-up: true while the 70→100 % ramp is active. */
    val warmup: Boolean = false,
    /**
     * RP-111 (F11): the 3-2-1 gate before a fresh start - 3 → 2 → 1, then 0
     * when playback is allowed to run. 0 also means "not counting down".
     */
    val countdown: Int = 0,
    /**
     * RP-113 (F11 context reveal): the surrounding sentences shown while
     * paused; null while hidden.
     */
    val revealedContext: String? = null,
    /**
     * RP-114 (F11 bookmark current word): true while a bookmark already
     * covers [currentWord], so the control can show its pressed state.
     */
    val bookmarked: Boolean = false,
    /**
     * RP-120 (F11 honesty K8): the reader's own comprehension rating for this
     * run, 0..100, or null while nobody has rated it. Never assumed to be
     * 100 %: an unrated run must not quote an effective speed at all.
     */
    val comprehensionPercent: Int? = null,
    /**
     * RP-122 (F11 appearance): the settings-driven look of this display -
     * filled when the window loads, defaults until then.
     */
    val appearance: SpeedAppearance = SpeedAppearance(),
) {
    /**
     * RP-131: which single screen this state is, and the precedence that
     * decides it — `loading` first (a message raised while the spinner is up
     * must not become an error the reader cannot dismiss), then a message with
     * nothing to play, otherwise ready. The screen reads this instead of
     * re-deriving the same order from the raw booleans.
     */
    val phase: SpeedPhase
        get() = when {
            loading -> SpeedPhase.Loading
            message != null && words.isEmpty() -> SpeedPhase.Unavailable(message)
            else -> SpeedPhase.Ready
        }

    val currentWord: String get() = words.getOrNull(index).orEmpty()
    val fraction: Float
        get() = if (words.isEmpty()) 0f else (index + 1f) / words.size

    /**
     * RP-120 (F11 K8): `effective WPM = WPM x comprehension %`, from the pure
     * [RsvpTimeline.effectiveWpm] - and only while a rating exists, because
     * speed without comprehension is exactly the claim this metric forbids.
     */
    val effectiveWpm: Int?
        get() = comprehensionPercent?.let { RsvpTimeline.effectiveWpm(wpm, it) }
}

@HiltViewModel
class SpeedViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
    /** RP-114 (F11): bookmark the word the reader is on — same repo as F9. */
    private val annotationRepository: AnnotationRepository,
    private val engineFactory: DocumentEngineFactory,
    /**
     * RP-121 (F11 persistence): the speed run is a reading session too - it is
     * started here with [SessionRecorder.MODE_SPEED] and stopped on teardown,
     * so `reading_sessions` finally gets the rows spec F11 asks for.
     */
    private val sessionRecorder: SessionRecorder,
    /**
     * Session writes that must outlive [viewModelScope]: the exit position
     * (RP-105) and bookmark presses (RP-114).
     */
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

    /**
     * RP-121 (F10 idle auto-pause): debounce clock for [reportActivity], in
     * `elapsedRealtime` like the reader's own report - at most one report per
     * `IDLE_TIMEOUT / ACTIVITY_REPORT_DIVISOR` however fast the reader taps.
     */
    private var lastActivityReportAtMs: Long = 0L

    /**
     * The playback half of [reportActivity]: the loop's own monotonic clock,
     * so hands-off reading reports on the same cadence without another timer.
     */
    private var lastPlaybackReportAtMs: Long = 0L

    /**
     * RP-112: the same tokens as [SpeedUiState.words], kept structured - the
     * F11 step controls (sentence/paragraph) and the context reveal need
     * sentence and paragraph boundaries, which the plain strings thrown away.
     */
    private var tokens: List<SpeedTiming.Token> = emptyList()

    /** RP-111: the 3-2-1 gate, cancelled by pause/stop/skip/teardown. */
    private var countdownJob: Job? = null

    /**
     * RP-111: true once playback has really run, so the gate greets a *fresh*
     * start only - counting 3-2-1 again on every resume after pause would make
     * pause unusable.
     */
    private var playbackStarted: Boolean = false

    /**
     * RP-111: millisecond clock the countdown reads. Production is the
     * monotonic nano clock; tests point it at their virtual scheduler so the
     * pure [SpeedTiming.countdownTick] boundary maths is exercised end to end.
     */
    internal var clockMs: () -> Long = { System.nanoTime() / NANOS_PER_MS }

    /** F11 exit mapping: the location the current speed window started from. */
    private var windowStartLocation: ReadingLocation? = null

    /**
     * RP-119 (D11): where the *next* import window starts, straight from the
     * engine. Null once the loaded window is the last one, which is how
     * playback tells the end of a window apart from the end of the book.
     */
    private var windowNext: ReadingLocation? = null

    /** Last token index already persisted — avoids re-writing the same stop position. */
    private var persistedIndex: Int = -1

    /**
     * RP-114 (F11): this book's live bookmarks. A cold Room flow — the toggle
     * re-reads it on demand and the [SpeedUiState.bookmarked] watcher below
     * subscribes for as long as this screen exists.
     */
    private val bookmarks: Flow<List<Annotation>> =
        annotationRepository.observe(bookId, AnnotationType.BOOKMARK)

    init {
        loadText()
        // RP-114: the pressed state depends on two things that both move — the
        // token under the reader and the bookmark set — so answer whenever
        // either changes instead of patching it at a handful of call sites.
        viewModelScope.launch(context = safeHandler) {
            combine(bookmarks, _state) { live, snapshot -> live to snapshot.index }
                .distinctUntilChanged()
                .collect { (live, index) ->
                    val anchor = bookmarkAnchor()
                    val word = tokens.getOrNull(index)?.text.orEmpty()
                    val covered = anchor != null && word.isNotEmpty() &&
                        live.any { it.anchorJson == anchor && it.quote == word }
                    if (_state.value.bookmarked != covered) {
                        _state.update { it.copy(bookmarked = covered) }
                    }
                }
        }
    }

    private fun loadText() {
        viewModelScope.launch(context = safeHandler) {
            _state.update { it.copy(loading = true, message = null) }
            val settings = settingsRepository.settings.first()
            val baseWpm = RsvpTimeline.clampWpm(settings.speedDefaultWpm)
            _state.update {
                it.copy(
                    wpm = baseWpm,
                    appearance = settings.toSpeedAppearance(),
                    // RP-050: the stored strength reaches the scheduler through
                    // this state — RsvpTimeline.PauseSetting.from tolerates any
                    // spelling a backup may have carried.
                    pauseSetting = RsvpTimeline.PauseSetting.from(settings.speedPunctuationPauses),
                )
            }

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
                    val structured = withContext(Dispatchers.Default) {
                        SpeedTiming.tokenizeStructured(window.text)
                    }
                    val words = structured.map { it.text }
                    if (words.isEmpty()) {
                        _state.update { it.copy(loading = false, message = NO_TEXT_MESSAGE) }
                    } else {
                        windowStartLocation = from
                        // RP-119: the slide target. The engine already hands
                        // back where the following slice begins; dropping it
                        // here is what used to end playback at 20 000 chars.
                        windowNext = window.next
                        persistedIndex = -1
                        tokens = structured
                        // RP-111: a freshly loaded window is a fresh start, so
                        // the next play runs the 3-2-1 gate.
                        playbackStarted = false
                        _state.update { it.copy(loading = false, words = words, index = 0) }
                        // RP-121 (F11 persistence): this run is a reading
                        // session of its own kind. It starts only now that the
                        // screen really has text, and after the update, so a
                        // stats failure can never keep a reader from reading.
                        sessionRecorder.start(bookId, SessionRecorder.MODE_SPEED)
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

    /**
     * RP-121 (F10 idle auto-pause): keep the active-time window open while
     * this screen is used. The ledger only credits
     * `[interaction, interaction + IDLE_TIMEOUT_MS)`, and a reader watching
     * words fly touches nothing - so the taps and the playback loop both
     * report through here, debounced to the reader's own cadence.
     */
    private fun reportActivity() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastActivityReportAtMs < ActiveTimeLedger.IDLE_TIMEOUT_MS / ACTIVITY_REPORT_DIVISOR) {
            return
        }
        lastActivityReportAtMs = now
        sessionRecorder.onActivity()
    }

    fun togglePlay() {
        val snapshot = _state.value
        when {
            // RP-111: tapping play during the gate skips it - the reader asked
            // for playback, not for the countdown to finish.
            snapshot.countdown > 0 -> skipCountdown()
            snapshot.playing -> pause()
            else -> play()
        }
    }

    /**
     * RP-111 (F11): the 3-2-1 gate. A fresh start counts through the pure
     * [SpeedTiming.countdownTick] clock (RP-040) and only then runs
     * [startPlayback]; a resume after pause goes straight to playback. The
     * loop is bounded by [SpeedTiming.COUNTDOWN_TICKS], so a stalled clock can
     * never spin the job, and cancellation (pause/stop/skip) stops it before
     * playback is allowed to start.
     */
    private fun startCountdown() {
        countdownJob = viewModelScope.launch(context = safeHandler) {
            val startedAtMs = clockMs()
            repeat(SpeedTiming.COUNTDOWN_TICKS) {
                _state.update { it.copy(countdown = SpeedTiming.countdownTick(clockMs() - startedAtMs)) }
                delay(SpeedTiming.COUNTDOWN_TICK_MS)
            }
            _state.update { it.copy(countdown = 0) }
            startPlayback()
        }
    }

    /** RP-111: end the gate without letting it start playback afterwards. */
    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        if (_state.value.countdown != 0) _state.update { it.copy(countdown = 0) }
    }

    /** RP-111: the gate is over early - go now. */
    private fun skipCountdown() {
        cancelCountdown()
        startPlayback()
    }

    /**
     * §6.1 deadline scheduler: each chunk's display deadline is an absolute
     * sum from the playback anchor (`anchorMs + Σ chunk delays`). No measured
     * latency is ever added to the schedule, so per-token drift cannot
     * accumulate (< 5 % over 5 min acceptance). Pausing/resuming or changing
     * the WPM re-anchors the schedule at the cursor.
     *
     * RP-111: a resume reaches this directly; a fresh start reaches it only
     * after [startCountdown] has run.
     */
    private fun startPlayback() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.words.isEmpty()) return
        playbackStarted = true
        // RP-121 (F10): the loop reports activity itself from here on, on the
        // playback clock rather than the tap clock.
        lastPlaybackReportAtMs = System.nanoTime() / NANOS_PER_MS
        _state.update { it.copy(playing = true, done = false, countdown = 0) }
        playbackJob = viewModelScope.launch(context = safeHandler) {
            // Re-taken whenever the window slides (RP-119): the tokens and the
            // chunk table below belong to the window the cursor is in.
            var words = _state.value.words
            val grouping = RsvpTimeline.chunkSize(_state.value.grouping)
            // RP-050 (F11 §6.1): the stored strength, taken once per run like
            // the grouping — Off adds no pause, Strong stretches the marks.
            val pauseSetting = _state.value.pauseSetting
            // RP-118 (F11.2): the chunk each cursor position falls in comes
            // from the pure, boundary-aware grouping, so a chunk stops at a
            // sentence, clause or paragraph instead of running through it.
            // [tokens] and [words] are set together when the window loads.
            var chunkEnds = SpeedTiming.chunkEnds(tokens, grouping)
            val anchorMs = System.nanoTime() / NANOS_PER_MS
            val warmupStartMs = anchorMs
            var scheduledMs = 0L
            var step = _state.value.index
            while (isActive) {
                if (step >= words.size) {
                    // RP-119 (D11): this window is spent. Slide to the next
                    // slice and keep the deadline schedule running, or stop
                    // when the book itself is over.
                    if (!slideToNextWindow()) break
                    words = _state.value.words
                    chunkEnds = SpeedTiming.chunkEnds(tokens, grouping)
                    step = 0
                    continue
                }
                val chunkEnd = chunkEnds[step]
                val chunk = words.subList(step, chunkEnd)
                val nowMs = System.nanoTime() / NANOS_PER_MS
                // RP-121 (F10): watching the words fly *is* reading. Without
                // this report the idle ledger would stop crediting one idle
                // timeout after play, and every hands-off run would record
                // only its first 90 seconds.
                if (nowMs - lastPlaybackReportAtMs >= ACTIVITY_REPORT_INTERVAL_MS) {
                    lastPlaybackReportAtMs = nowMs
                    sessionRecorder.onActivity()
                }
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
                scheduledMs += RsvpTimeline.chunkDelayMs(chunk, effectiveWpm, pauseSetting)
                val remaining = anchorMs + scheduledMs - System.nanoTime() / NANOS_PER_MS
                if (remaining > 0) delay(remaining)
                step = chunkEnd
            }
            // `isActive`: a pause landing between two suspension points must
            // not be reported as "the book is finished".
            if (isActive && _state.value.words.isNotEmpty()) {
                _state.update {
                    it.copy(playing = false, done = true, index = it.words.lastIndex, warmup = false)
                }
            }
        }
    }

    /**
     * RP-119 (D11 lazy windows): the cursor reached the end of the loaded
     * window, so the window slides - the engine's `next` locator fetches the
     * following slice, its tokens become the new cursor space, and the exit
     * position base ([windowStartLocation]) moves with it so a stop inside the
     * new window maps back to a reader position inside that window.
     *
     * False when there is nowhere to slide: no `next` (the book really is
     * over), no session, or a slice without a single readable token - an
     * engine that kept handing back blank slices would otherwise spin this
     * loop forever. The boundary schedule itself is untouched: [startPlayback]
     * keeps its anchor, so the slide costs no deadline and no drift.
     */
    private suspend fun CoroutineScope.slideToNextWindow(): Boolean {
        val s = session ?: return false
        val to = windowNext ?: return false
        val window = s.textWindow(to, SPEED_WINDOW_CHARS)
        if (!isActive) return false
        val structured = withContext(Dispatchers.Default) {
            SpeedTiming.tokenizeStructured(window.text)
        }
        if (!isActive || structured.isEmpty()) return false
        windowStartLocation = window.from
        windowNext = window.next
        // The same index means a different word in a different window, so the
        // "already persisted" marker must not survive the slide.
        persistedIndex = -1
        tokens = structured
        _state.update {
            it.copy(
                words = structured.map { token -> token.text },
                index = 0,
                orpIndex = RsvpTimeline.orpIndex(structured.first().text),
            )
        }
        return true
    }

    /**
     * RP-111 (F11): play runs the 3-2-1 gate the first time a window is played
     * (or after Stop) and resumes straight away afterwards. A second press
     * while either is running is ignored, so no two playback loops can ever
     * compete for the cursor.
     */
    fun play() {
        val snapshot = _state.value
        if (snapshot.loading || snapshot.words.isEmpty()) return
        if (snapshot.playing || snapshot.countdown > 0) return
        reportActivity()
        if (playbackStarted) startPlayback() else startCountdown()
    }

    fun pause() {
        cancelCountdown()
        playbackJob?.cancel()
        playbackJob = null
        _state.update { it.copy(playing = false, warmup = false) }
        flushExitPosition()
    }

    /**
     * RP-115 (F11 auto-pause): the screen went away — app backgrounded, screen
     * off (both report ON_STOP), or the session interrupted. Playback that kept
     * ticking while nobody watches would eat the window unseen, so it pauses
     * exactly like the pause button (same position flush). An already-idle
     * session is left alone, so returning never causes a needless write.
     */
    fun onBackgrounded() {
        if (_state.value.playing || _state.value.countdown > 0) pause()
    }

    /**
     * F11 exit mapping (RP-105): persist the reader location for the token on
     * screen, so the normal reader resumes within ±1 sentence of the stop point.
     * Engines that cannot map tokens return null and the previously saved
     * position stands. Also persists the last WPM as the new default (F11 Controls).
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
        cancelCountdown()
        playbackJob?.cancel()
        playbackJob = null
        // RP-105: Stop is an exit too — capture the cursor before it resets.
        val stopIndex = _state.value.index
        viewModelScope.launch(context = safeHandler) { flushExitPositionNow(stopIndex, session) }
        // RP-111: a stopped session is fresh again, so Play counts 3-2-1 anew.
        playbackStarted = false
        _state.update {
            it.copy(playing = false, index = 0, done = false, warmup = false, revealedContext = null)
        }
    }

    fun nextWord() {
        pause()
        _state.update { it.copy(index = (it.index + 1).coerceAtMost(it.words.lastIndex.coerceAtLeast(0))) }
    }

    fun previousWord() {
        pause()
        _state.update { it.copy(index = (it.index - 1).coerceAtLeast(0)) }
    }

    /**
     * RP-112 (F11 ⏮ sentence-back): one sentence backwards. The pure RP-040
     * boundary decides the landing index - at the start of the window it
     * reports 0, so pressing back at the top never moves the reader.
     */
    fun previousSentence() {
        stepToIndex(SpeedTiming.previousSentenceStartIndex(tokens, _state.value.index))
    }

    /**
     * RP-117 (F11 swipe ← = sentence-forward): the mirror of
     * [previousSentence]. At the last sentence the RP-040 boundary reports the
     * last index, so swiping forward at the end stops there instead of running
     * past the window.
     */
    fun nextSentence() {
        stepToIndex(SpeedTiming.nextSentenceStartIndex(tokens, _state.value.index))
    }

    /**
     * RP-112 (F11 paragraph-back): to the start of the paragraph being read
     * (blank-line bounded by RP-040); 0 while already inside the first one.
     */
    fun previousParagraph() {
        stepToIndex(SpeedTiming.paragraphStartIndex(tokens, _state.value.index))
    }

    /**
     * RP-112: a boundary step shares one rule - pause first (the deadline
     * scheduler would overwrite the index on its next chunk), then clamp into
     * the loaded window.
     */
    private fun stepToIndex(target: Int) {
        pause()
        reportActivity()
        _state.update { it.copy(index = target.coerceIn(0, it.words.lastIndex.coerceAtLeast(0))) }
    }

    /**
     * RP-113 (F11 context reveal): pause → show the sentence being read plus
     * [SpeedTiming.CONTEXT_SENTENCES_EACH_SIDE] on each side → resume. A second
     * press closes it, and an empty window reveals nothing instead of a blank
     * panel.
     */
    fun toggleContextReveal() {
        if (_state.value.revealedContext != null) {
            dismissContext()
            return
        }
        val reveal = SpeedTiming.contextWindow(tokens, _state.value.index)
            .joinToString(separator = " ") { it.text }
        if (reveal.isEmpty()) return
        pause()
        _state.update { it.copy(revealedContext = reveal) }
    }

    /** RP-113: hide the reveal without resuming - the reader chooses what next. */
    fun dismissContext() {
        if (_state.value.revealedContext != null) {
            _state.update { it.copy(revealedContext = null) }
        }
    }

    /**
     * RP-113: the reveal's Resume - hide it and pick playback back up. A reveal
     * opened *after* playing resumes straight away (RP-111 keeps the gate
     * retired for a resume); one opened before any playback is a fresh start
     * and is still greeted by the 3-2-1.
     */
    fun resumeFromContext() {
        dismissContext()
        play()
    }

    // ---- RP-114 (F11): bookmark the word being read --------------------------

    /**
     * RP-114 (F11 "bookmark current word"): the token under the reader becomes
     * an F9 bookmark, so it appears in the Annotation Center with the same
     * global display number as every other mark (D9). Identity is the stored
     * anchor plus the *word* (RP-126): pressing again on a word already
     * bookmarked removes it, while another word in the same window adds a
     * second one. The label is the chapter the word sits in (F9.8), never an
     * anchor key. Playback is not disturbed - the write is a suspend call that
     * does not touch the index.
     */
    fun bookmarkCurrentWord() {
        val s = session ?: return
        val location = windowStartLocation ?: return
        val word = tokens.getOrNull(_state.value.index)?.text.orEmpty()
        if (word.isEmpty()) return
        val anchor = anchorJsonFor(location)
        // Data safety: a bookmark press must survive the reader leaving right
        // after it, so the write runs on the application scope (RP-105 did the
        // same for the exit position).
        appScope.launch(context = safeHandler) {
            val existing = bookmarks.first().firstOrNull { it.anchorJson == anchor && it.quote == word }
            if (existing != null) {
                annotationRepository.softDelete(existing.id)
            } else {
                annotationRepository.create(
                    bookId = bookId,
                    type = AnnotationType.BOOKMARK,
                    anchorJson = anchor,
                    sortKey = sortKeyFor(location, s.progress.value),
                    quote = word,
                    label = chapterLabelFor(s.toc, location),
                )
            }
        }
    }

    /** Identity of the position the speed window opened at; null before load. */
    private fun bookmarkAnchor(): String? = windowStartLocation?.let { anchorJsonFor(it) }

    /**
     * D9 anchor/sortKey mapping - deliberately the same formulas
     * `ReaderViewModel` keeps, so a word bookmarked here is indistinguishable
     * from one made in the reader (jump target, reading order). Within one
     * window the sortKey is constant, so two words tied on it fall back to
     * creation order in the global sequence.
     */
    private fun anchorJsonFor(location: ReadingLocation): String = when (location) {
        is ReadingLocation.Pdf -> Mappers.pdfAnchorToJson(
            PdfAnchor(page = location.page, rects = emptyList(), quote = null),
        )
        is ReadingLocation.Reflow -> Mappers.reflowAnchorToJson(
            ReflowAnchor(locatorJson = location.locatorJson),
        )
    }

    /** D9 reading-order key: PDF page + offset; reflow totalProgression (0..1). */
    private fun sortKeyFor(location: ReadingLocation, snapshot: ProgressSnapshot): Double =
        when (location) {
            is ReadingLocation.Pdf -> location.page.toDouble()
            is ReadingLocation.Reflow ->
                if (location.totalProgression > 0.0) location.totalProgression.toDouble()
                else snapshot.fraction.toDouble()
        }

    fun setWpm(wpm: Int) {
        _state.update { it.copy(wpm = RsvpTimeline.clampWpm(wpm)) }
    }

    /**
     * RP-117 (F11 "±10/±25 steps"): one press of a step control. The delta is
     * signed, the clamp is [setWpm]'s - so a step at either end of 50-3000
     * parks on the boundary instead of running away.
     */
    fun stepWpm(delta: Int) {
        setWpm(_state.value.wpm + delta)
    }

    /** F11.1 readability presets: speed **and** words-per-chunk land together. */
    fun applyPreset(preset: RsvpTimeline.Preset) {
        setWpm(preset.wpm)
        setGrouping(preset.grouping)
    }

    /** F11 Controls: the spec's plain speed steps; grouping is untouched. */
    fun applyWpmPreset(preset: RsvpTimeline.WpmPreset) {
        setWpm(preset.wpm)
    }

    /**
     * RP-120 (F11 honesty K8): the reader's own comprehension rating, in
     * percent - spec 7.4 allows exactly this for the reader's own books
     * (no auto-generated quiz), and it only feeds the display
     * ([SpeedUiState.effectiveWpm]). No schedule, no position, so unlike
     * the speed controls it never disturbs a running playback.
     */
    fun setComprehension(percent: Int) {
        _state.update { it.copy(comprehensionPercent = percent.coerceIn(0, 100)) }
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
        countdownJob?.cancel()
        playbackJob?.cancel()
        val s = session
        session = null
        val lastIndex = _state.value.index
        appScope.launch(NonCancellable + safeHandler) {
            try {
                flushExitPositionNow(lastIndex, s)
            } finally {
                // RP-121 (F11 persistence): leaving the screen is what ends the
                // session, so the `mode=SPEED` row is written here - after the
                // position flush, before the engine session is closed.
                sessionRecorder.stop()
                s?.close()
            }
        }
    }

    companion object {
        /** RP-107: log tag for speed-read coroutine failures (never user-facing). */
        private const val LOG_TAG = "ReadFlowSpeed"

        /**
         * RP-119 (D11): one import window is budgeted in *tokens*, not in an
         * arbitrary character count - about [SPEED_WINDOW_TOKENS] words is
         * what the reader gets per slice, converted to the characters the
         * engine's `textWindow` asks for at [AVG_CHARS_PER_TOKEN] (an average
         * word plus its separator). Playback slides to the next slice instead
         * of stopping here (see [slideToNextWindow]), and only one slice is
         * ever resident: memory stays bounded (unbounded memory is forbidden).
         */
        const val SPEED_WINDOW_TOKENS = 2_000
        const val AVG_CHARS_PER_TOKEN = 6
        const val SPEED_WINDOW_CHARS = SPEED_WINDOW_TOKENS * AVG_CHARS_PER_TOKEN
        const val NO_TEXT_MESSAGE = "This document has no extractable text for speed reading yet."
        const val GENERIC_OPEN_FAILURE = "Couldn't open this book."

        /** Nanoseconds per millisecond for the deadline clock. */
        const val NANOS_PER_MS = 1_000_000L

        /**
         * RP-121 (F10): active-time reports are debounced to the idle timeout
         * divided by this - the same cadence the page reader reports at, so
         * one report every 30 s is all the ledger ever needs.
         */
        const val ACTIVITY_REPORT_DIVISOR = 3

        /** RP-121 (F10): playback's own report cadence, from the loop clock. */
        const val ACTIVITY_REPORT_INTERVAL_MS = ActiveTimeLedger.IDLE_TIMEOUT_MS / ACTIVITY_REPORT_DIVISOR
    }
}

# Wave A — Stats & Progress polish [F6][F8][F10]

Commit: `fcc9a45` — feat(stats): idle auto-pause ledger, activity wiring,
words-per-page estimate, animated progress.

## What was built

### A.1 Idle auto-pause (F10)
- NEW `core/model/.../ActiveTimeLedger.kt` — pure, test-first data class.
  Semantics: active time is the union of `[interaction, interaction+IDLE_TIMEOUT)`
  windows (IDLE_TIMEOUT_MS = 90s). `onActivity` extends the horizon while the
  chain is unbroken; `creditUntil(now)` returns the settled delta and never
  restarts the clock, so stat flushes are invisible to the ledger.
- `SessionRecorder` owns a mutex-guarded ledger: `start()` seeds it,
  `onActivity()` (previously a no-op stub) extends it and flushes,
  `flushLocked()` credits `creditUntil(now)` deltas. Replaces the old
  nano-cap logic that could mis-attribute idle wall-clock time.
- `ReaderViewModel.onUserActivity()` debounced at IDLE_TIMEOUT/3 (30s) —
  UI gesture stream never floods the recorder; pace estimate refreshed on
  activity. Volume-key page turns (when volumeKeyTurn is on) report activity.
- `ReaderScreen` Scaffold observes all touches (including consumed ink-gesture
  pointers) via an Initial-pass `pointerInput` interceptor, then hoists to the VM.

### A.2 Words-per-page estimate
- `DocumentBookIndexer` no longer assumes the 64k-char probe covers the whole
  document: `fractionCovered()` (PDF: pages walked / totalPages; reflow:
  progression delta) + `estimateTotalWords()` scale the sampled density.
  Probe starts from the session's own `currentLocation()` (format-agnostic).
  Null coverage → `updateIndex(totalWords = null)` → SessionRecorder keeps its
  250-words-per-page fallback at runtime.

### A.3 Rolling WPM (verified pre-existing, wired)
- `SessionRecorder.rollingWpm()` → median of last WINDOW_SESSIONS (10) DAO
  wpms; `ReaderViewModel` seeds `estimatedWpm` at open and refreshes on
  activity via new `refreshPaceEstimate()`.

### A.4 Motion-aware progress
- Bottom bar `LinearProgressIndicator` animates via `animateFloatAsState`
  with `Motion.STANDARD_MS` tween; snaps under `settings.reduceMotion`.

## Verification
- `./gradlew :app:compileDebugKotlin` — BUILD SUCCESSFUL.
- `./gradlew assembleDebug testDebugUnitTest lint --max-workers=1` — BUILD
  SUCCESSFUL in 5m5s; lint 0 errors all modules.
- Unit tests: **194/194** (core/model 146 incl. 8 new ActiveTimeLedger tests,
  core/data 39, document/pdf 9), 0 failures (counted from JUnit XMLs).

## Known gaps / UNVERIFIED (hardware)
- Runtime gesture feel (ink + tap while activity tracking is live) and the
  animated bar on-device: deferred to Wave H device matrix (API 29/33/35).
- `Motion.IDLE_PAUSE_MS` in core/ui is now redundant with
  `ActiveTimeLedger.IDLE_TIMEOUT_MS`; left in place, candidate for a hygiene
  sweep (no behavior impact).

## Next-phase readiness
Wave B (goals) unblocked: GoalRepository/GoalEngine/GoalsViewModel read next;
pure date→mask tests first, then pause/resume/extend/mark-done/edit ops,
wizard finish-by-date + reading-day chips, goal detail + completion sheet.

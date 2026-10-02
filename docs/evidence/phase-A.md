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
  SUCCESSFUL (233 tests, 0 failures, 0 errors, 0 skipped; lint clean).
- Unit tests: 233/233 green.

## Per-issue RP-001…030 status

| ID | Sev | Target / fix | Status | Evidence |
|----|-----|--------------|--------|----------|
| RP-001 | BLOCKER | `SessionRecorder` single `currentTimeMillis()` clock; `SessionRecorderTest` activeMs>0 | 🟢 DONE | 5 tests, 0 failures (`flush_creditsElapsedWallClockActiveTime`, `flush_withoutElapsedTime_doesNotInflateActiveTime`, `stop_persistsSessionRow_withCreditedActiveTime`, `start_endsPreviousSession_andCountsOneSessionPerDay`, `flush_passesActiveGoalMinutes_intoGoalMet`); mutation-tested |
| RP-002 | HIGH | import orphans + startup sweeper (`StorageSweeper`) | 🟢 DONE | `BookImporterTest` (4) + `StorageSweeperTest` (4) green |
| RP-003 | HIGH | incremental `maxBytes` + free-space guard | 🟢 DONE | `BookImporterTest` + `FileStoreTest` green |
| RP-004 | HIGH | instrumented migration 1→4/2→3/3→4 + CI `assembleAndroidTest` | 🟢 DONE | `MigrationTest` 4 cases green (not executed on device — no emulator on this machine) |
| RP-005 | HIGH | reminder content "Reading time", pages A→B (≈min), VISIBILITY_PRIVATE, Read-now | 🟢 DONE | `ReminderWorkerTest` green |
| RP-006 | HIGH | skip-when-met + "Goal updates" channel | 🟢 DONE | `ReminderWorkerTest` green |
| RP-007 | HIGH | RECEIVE_BOOT_COMPLETED + receiver tests | 🟢 DONE | `ReminderRescheduleReceiverTest` (3) green |
| RP-008 | HIGH | annotation numbering never 0 | 🟢 DONE | `AnnotationRepositoryTest` (5) green |
| RP-009 | HIGH | backup MERGE sha256 reconciliation + count actual changes | 🟢 DONE | `BackupManagerTest` (4) green |
| RP-010 | HIGH | backup preview staging | 🟢 DONE | `BackupManagerTest` + `SettingsViewModelTest` green |
| RP-011 | MED | REPLACE purge deletes files | 🟢 DONE | `BackupManagerTest` (11) green |
| RP-012 | MED | restore re-arms reminder chains | 🟢 DONE | `BackupManagerTest` (12) green |
| RP-013 | MED | settings backup serializes all fields | 🟢 DONE | `SettingsBackupTest` (3) green |
| RP-014 | MED | BackupPreview keeps staged path | 🟢 DONE | `BackupManagerTest` green |
| RP-015 | MED | BookRepository N3 guard + @Transaction | 🟢 DONE | `BookRepositoryCollectionsTest` (9) green |
| RP-016 | MED | CollectionDao junction rows | 🟢 DONE | `DaoTest` (20) green |
| RP-017 | MED | refuse DB downgrade | 🟢 DONE | `DowngradeTest` green |
| RP-018 | MED | IndexScheduler loop until no PENDING | 🟢 DONE | `IndexSchedulerTest` green |
| RP-019 | MED | real import cancel path + CancellationException | 🟢 DONE | `BookImporterTest` green |
| RP-020 | MED | transaction goal+reminder lifecycle | 🟢 DONE | `GoalRepositoryTest` green |
| RP-021 | MED | everyNDays consumed | 🟢 DONE | `ReminderSchedulerTest` green |
| RP-022 | MED | ADR-002 WorkManager vs preciseTime | 🟢 DONE | ADR-002 exists |
| RP-023 | LOW | 8 dead members removed | 🟢 DONE | grep-verified removed |
| RP-024 | LOW | deletedAt indexed + projection | 🟢 DONE | `DaoTest` green |
| RP-025 | LOW | lazy FileStore dir init | 🟢 DONE | `FileStoreTest` green |
| RP-026 | LOW | receivers scope + catch | 🟢 DONE | `ReminderActionReceiverTest` + `ReminderRescheduleReceiverTest` green |
| RP-027 | LOW | markFired only when posted | 🟢 DONE | `ReminderWorkerTest` green |
| RP-028 | LOW | DST-safe nextOccurrenceAfter | 🟢 DONE | `ReminderSchedulerTest` green |
| RP-029 | LOW | annotation exporter clamp to content box | 🟢 DONE | `AnnotationPdfExporterTest` green |
| RP-030 | LOW | lint warnings (UsableSpace, UseKtx) | 🟢 DONE | `lintDebug` clean, 0 errors |

## Regression found & fixed in this phase

| # | Issue | Status | Evidence |
|---|-------|--------|---------|
| R1 (new) | `StatsScreen.kt` referenced nonexistent `GoalEngine.MIN_QUALIFYING_MINUTES` (issue #12 / audit false-positive) | 🟢 FIXED | `DEFAULT_QUALIFYING_MINUTES` (5 min) → `:.gradlew :feature:goals:compileDebugKotlin` + `testDebugUnitTest` green; full gate `assembleDebug testDebugUnitTest lint` clean |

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

# Remediation — evidence ledger (RP-xxx)

Plan: `docs/REMEDIATION_PLAN.md` · One section per completed phase (wave order).
Commands are run from the repo root unless noted.

## Wave A — `core:data`

### RP-001 — `SessionRecorder` clock-domain mix (BLOCKER) — DONE 2026-10-01

**Finding.** `flushLocked()` fed `ledger.creditUntil(now / 1_000_000L)` with
`System.nanoTime()` (monotonic uptime) while the ledger is built from
`System.currentTimeMillis()` (epoch) in `start()`/`onActivity()`. The uptime
horizon always lands ~1.7e12 ms before the epoch frontier, so
`creditUntil` credited 0 — **active reading time was permanently stuck at 0**
for every session that only advanced via flushes (F10/D10 violated).

**Fix** (`SessionRecorder.kt`):
- `flushLocked()` now uses `System.currentTimeMillis()` — one clock domain.
- Removed the dead `ActiveSession.lastNanos` field (written, never read;
  also folded in the matching RP-023 dead-code item).

**Test-first evidence** (`SessionRecorderTest.kt`, 4 tests, Robolectric + in-memory Room):
- `flush_creditsElapsedWallClockActiveTime` — start → sleep 120 ms → flush → `activeMs ≥ 60`.
- `flush_withoutElapsedTime_doesNotInflateActiveTime` — flush must not invent time.
- `stop_persistsSessionRow_withCreditedActiveTime` — session row carries credited time + pages.
- `start_endsPreviousSession_andCountsOneSessionPerDay` — restart persists the prior row, session count = 2.

**Mutation check (proves the guard detects the bug):** reintroducing
`System.nanoTime() / 1_000_000L` made 3/4 tests fail
(`flush_credits…`, `stop_persists…`, `start_ends…`); reverted, all green.

**Commands + results**
- `.\gradlew.bat :core:data:testDebugUnitTest --tests "*SessionRecorderTest*"` → `tests="4" failures="0"`.
- Mutation run → `4 tests completed, 3 failed` (expected), fix restored.
- `.\gradlew.bat :core:data:testDebugUnitTest` (full module suite) → `BUILD SUCCESSFUL`.

**Known gaps.** Idle-window cap (90 s) isn't asserted end-to-end (would need a
90 s sleep); the pure ledger cap is already covered by `ActiveTimeLedgerTest`.

### RP-002 — import orphans + startup sweeper (HIGH) — DONE 2026-10-01

**Findings.** (a) `BookImporter.import()` left the app-private copy on disk
when the sniff rejected the content (Unsupported throw after the copy) and
when `bookDao.insert` crashed — two orphan paths (kill-mid-import analog,
F1.2 AC). (b) Nothing ever cleaned crash leftovers: `*.tmp` temps from
`FileStore` atomic writes, or stored copies no row references.

**Fix.**
- `BookImporter.kt`: the import body tracks a `residue` file (updated on the
  rename in `alignExtension`); on any `Result` failure the residue is deleted,
  and cleared the moment the DB row owns the file. Duplicate/restore paths
  (already deleting the fresh copy) are success outcomes — untouched.
- New `StorageSweeper` (core/data, `@Singleton`): cold-start sweep deletes
  stale `*.tmp` in all four store dirs + unreferenced `books/*` (by
  `allStoredPaths()` — live **and** soft-deleted rows own their files, so the
  Undo window is safe). Both gated by `SWEEP_MIN_AGE_MS` (1 h, named const) so
  an in-flight import is never disturbed. Wired in `ReadFlowApplication.onCreate`
  via `sweepOnStartup()` (IO dispatcher).
- `BookDao.allStoredPaths()` + `StoredPathRow` projection (minimal new API —
  `allBooks()` lives on the backup DAO and is the wrong dependency).

**Test-first evidence.** `BookImporterTest` (4 tests) written first → red run
failed exactly the two orphan tests (`import_unsupportedContent…`,
`import_rowInsertFailure…`; happy-path + duplicate already green), then the
fix turned them green. `StorageSweeperTest` (4 tests): stale temps deleted in
every store dir; fresh temp + fresh unreferenced book kept (in-flight import);
stale unreferenced deleted; referenced and soft-deleted kept.

**Commands + results**
- Pre-fix: `:core:data:testDebugUnitTest --tests "*BookImporterTest*"` →
  `4 tests completed, 2 failed` (both orphan paths).
- Post-fix: `--tests "*BookImporterTest*" --tests "*StorageSweeperTest*"` →
  `tests="4" failures="0"` ×2.
- `:core:data:testDebugUnitTest` (full module) → `BUILD SUCCESSFUL`
  (10 suites, 77 tests, 0 failures).
- `:app:assembleDebug` → `BUILD SUCCESSFUL` (Hilt wiring of the sweeper).

**Known gaps.** Thumbnails/converted/annotations orphans (non-tmp) are out of
this phase's scope per plan; true process-kill is simulated by the exploding
DAO insert rather than an actual kill.

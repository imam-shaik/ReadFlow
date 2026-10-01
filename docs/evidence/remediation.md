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

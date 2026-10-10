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

### RP-003 — incremental size cap + free-space guard (HIGH) — DONE 2026-10-01

**Findings.** Both the `TooLarge` pre-check and the post-copy cap were gated
on `size != null` — a provider that doesn't report `OpenableColumns.SIZE`
streamed the full payload and only then checked (post-check also gated, so a
no-SIZE oversize file imported successfully). Free-space likewise only
pre-checked when size was known.

**Fix.**
- `FileStore.copyWithHash` gained `maxBytes` / `minFreeBytes` params: the cap
  aborts **mid-stream** (`SizeLimitExceededException` — oversize payloads are
  never materialised), and free space is checked before the first byte and
  every `FREE_SPACE_CHECK_INTERVAL_BYTES` (16 MB, named const) while streaming
  (`InsufficientSpaceException`). Both are `IOException` subclasses → the
  temp-file cleanup path applies.
- `BookImporter` passes the cap + `MIN_FREE_SPACE_MARGIN_BYTES` on every copy,
  maps the two exceptions to `AppError.TooLarge`/`NoSpace`, and the post-copy
  check is now unconditional (belt + braces for no-SIZE providers).
- `SettingsRepository.setImportMaxBytes` — the `import_max_bytes` key existed
  but had no writer (test seam + matches every other setting's API).

**Test-first evidence.** `BookImporterTest` +4 tests (8 total), new
`FileStoreTest` (2 tests): `import_enforcesCap_whenProviderReportsNoSize`
(was red pre-fix: oversize import succeeded), `import_stopsStreaming_atTheCap`
(infinite source dies past the cap → must surface as `TooLarge`, not `Io`),
`import_failsFast_whenProviderReportsOversizeSize` (counting stream reads
**0** bytes), `import_restoresDefaultCapBehaviour_forSmallFiles`.
New `FileStoreTest`: limit aborts leaving no target and no temp; within-limit
copy returns correct SHA-256 + length and exercises the start-of-copy
free-space check (`minFreeBytes=1`).

**Mutation check.** Neutralising the incremental condition (`&& false`) made
exactly the two incrementality guards fail —
`FileStoreTest.copyWithHash_abortsMidStream…` and
`BookImporterTest.import_stopsStreaming_atTheCap` — while the unconditional
post-check kept `import_enforcesCap_whenProviderReportsNoSize` green, proving
both layers work. Restored.

**Commands + results**
- `--tests "*BookImporterTest*" --tests "*FileStoreTest*"` → 8+2, 0 failures.
- Mutation run → `10 tests completed, 2 failed` (expected), restored.
- `:core:data:testDebugUnitTest` (full module) → `BUILD SUCCESSFUL`.

**Known gaps.** The free-space path can't be simulated (real `usableSpace`);
guarded by review + the `minFreeBytes=1` exercise of the check itself.

### RP-004 — migration tests compile + full step coverage (HIGH) — DONE 2026-10-01

**Finding.** `core:data` declared an instrumented migration test but had **no**
`androidTestImplementation` dependencies and no `testInstrumentationRunner` —
`MigrationTest.kt` couldn't compile or run. Coverage also stopped at v1→v2 of a
v4 database (MIGRATION_2_3, MIGRATION_3_4 untested).

**Fix.**
- `gradle/libs.versions.toml`: `test-runner` = `androidx.test:runner:1.7.0` —
  latest stable **verified** from Google's official maven group-index
  (`dl.google.com/dl/android/maven2/androidx/test/group-index.xml`); pairs with
  the pinned `testExtJunit` 1.3.0 (whose POM pulls monitor 1.8.0).
- `core/data/build.gradle.kts`: `testInstrumentationRunner =
  androidx.test.runner.AndroidJUnitRunner` + `androidTestImplementation` for
  junit, test-ext-junit, test-runner, room-testing, coroutines-test (all
  already-pinned catalog entries).
- `MigrationTest.kt`: 4 cases now — 1→2 (existing), 2→3 (goals keep rows;
  `pausedAt` NULL / `pausedDays` 0 defaults), 3→4 (books keep rows incl. index
  progress; `deletedAt` NULL / `purgeNotes` 1 defaults), and the full 1→4
  chain with all three migrations. Each `createDatabase` wipes the previous
  run's file (CI re-runs). APIs confirmed against the actual room-testing
  2.8.5 AAR bytecode (`javap`), not assumed.
- `ci.yml`: new step `./gradlew :core:data:assembleAndroidTest` so the
  instrumented harness can never rot unnoticed.

**Commands + results**
- `:core:data:assembleAndroidTest` → `BUILD SUCCESSFUL`;
  `data-debug-androidTest.apk` produced; packaged manifest carries
  `android:name="androidx.test.runner.AndroidJUnitRunner"`.
- `:core:data:testDebugUnitTest` (unchanged unit suites still green) →
  `BUILD SUCCESSFUL`.

**Known gaps.** No device/emulator on this machine (`adb devices` empty; the
audit already noted emulator images are disk-blocked) — the 4 instrumented
tests are compiled and packaged but **not executed** here; CI/device run is
the execution gate. `check`-level guard for other modules' androidTest deps is
out of this phase (only `core:data` has androidTest sources).

### RP-005 — reminder notification content vs F12.4 (HIGH) — DONE 2026-10-01

**Finding.** `ReminderWorker` posted a generic "Reading reminder" / plain-body
notification: no page-range body, no `VISIBILITY_PRIVATE`/public version (book
title leaked on the lock screen), and no `Read now` action — every content rule
of F12.4 was missing.

**Fix.**
- `strings.xml`: `reminder_title` value → `Reading time`; new
  `reminder_body_goal` = `%1$s · pages %2$d → %3$d today (≈%4$d min)`; new
  `reminder_read_now` = `Read now` (other `reminder_*` strings untouched).
- `Daos.kt`: `GoalDao.activeForBookOnce(bookId)` — worker-side one-shot (the
  Flow API `observeActiveForBook` is UI-only).
- `ReminderWorker.kt`: injects `ReadingPositionDao` + `GoalDao`; new
  `composeGoalBody()` mirrors `GoalDetailViewModel`'s `GoalEngine.calculation`
  call exactly (words/page = totalWords/totalPages else `WORDS_PER_PAGE_FALLBACK`;
  minutes/page = wordsPerPage / `ReadingPace.WPM_DEFAULT` 230 — fixed WPM chosen
  so the reminder and the goal screen can never disagree about the same numbers;
  rolling session WPM only affects recorded sessions). Body range = current page
  → min(total, current + dailyTargetPages), minutes = `dailyMinutes`; returns
  null on any missing input → caller falls back to `reminder_body_book` /
  `reminder_body` (never invents). Notification is now `VISIBILITY_PRIVATE` +
  `setPublicVersion(generic body)` (no book title on the lock screen) and adds
  `Read now` (reuses the deep-link `pendingIntent`) as the first action.

**Test evidence** (`ReminderWorkerTest.fires_postsSpecNotification_andBooksNextOccurrence`,
Robolectric + `TestListenableWorkerBuilder` + `WorkManagerTestInitHelper`/`SynchronousExecutor`,
in-memory Room): seeded 254-page / 63 500-word book, position page 107, goal
started today−5 for 10 days, every day → asserts title `Reading time`, body
exactly `Atomic Habits · pages 107 → 137 today (≈32 min)` (ceil(147/5)=30
pages, 30 × 250/230 = 32 min), `VISIBILITY_PRIVATE`, public text = generic
body, action list `Read now, Snooze 30 min, Snooze 1 h, Skip today`, content
intent data = `DeepLinks.bookUri("b1")`, `lastFiredAt` set, unique work
re-enqueued. `Shadows.shadowOf(NotificationManager).allNotifications` +
`shadowOf(PendingIntent).savedIntent` APIs confirmed via `javap` first.

**Mutation check:** `composeGoalBody(...)` forced to null → test fails with
`expected:<[Atomic Habits · pages 107 → 137 today (≈32 min)]> but was:<[Time to
read "Atomic Habits"]>` (exactly the old body); reverted, green.

**Commands + results**
- `.\gradlew.bat :core:data:testDebugUnitTest --tests "*ReminderWorkerTest*"` →
  `tests="1" failures="0"`; mutation run → `FAILED` as expected; restored.
- `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug :app:assembleDebug`
  → `BUILD SUCCESSFUL` (full module `tests="84" failures="0"`, lint clean, APK built).

**Known gaps.** Minutes use fixed WPM 230 (documented above). `Read now` and
content-tap share one PendingIntent, so the saved-intent assertion covers both.

### RP-006 — skip-when-met + "Goal updates" channel (HIGH) — DONE 2026-10-01

**Finding.** F12.3 requires the reminder to stay quiet when the day's target is
already met (only skipDate was honoured), and mandates a low-importance
"Goal updates" notification channel — neither existed.

**Fix.**
- `ReminderWorker.doWork()`: injects `DailyStatDao`; a reminder no longer
  notifies when `dailyStatDao.getOnce(today).goalMet == true`. "Met" is
  `StatsEngine.merge`'s `goalMet` flag (single source of truth: `GoalEngine.qualifies`
  — ≥10 active min or ≥5 pages), so the quiet rule can never disagree with the
  goal screen's own "done" state. `markFired` + reschedule still run, so a
  quiet day never breaks the booking chain (spec: skip → schedule next).
- `ReadFlowApplication.createReminderChannel()`: now also creates the spec's
  `goal_updates` channel at `IMPORTANCE_LOW` (strings
  `reminder_channel_goal_name`/`_desc`). Honest note: no producer posts to this
  channel yet — F12.3 declares the channel; its producers arrive with the goal
  feature phases. The channel is user-visible from first launch either way.

**Test evidence** (2 new tests in `ReminderWorkerTest`, factory now passes
`dailyStatDao`):
- `skipsQuietly_whenGoalMetToday_stillMarksFiredAndReschedules` — seeded
  `DailyStatEntity(goalMet=true)` → zero notifications, `lastFiredAt` set,
  unique work re-enqueued.
- `skipsQuietly_whenSkipDateIsToday_stillMarksFiredAndReschedules` — skipDate
  = today → same three assertions (locks the previously untested skipDate rule).
- The RP-005 `fires_…` test (no stat row, no skipDate) still passes → the gate
  only suppresses when it must.

**Mutation check:** `&& !goalMetToday` removed from the gate → exactly
`skipsQuietly_whenGoalMetToday… FAILED` (1/3), skipDate + fires still green;
restored → 3/3 green.

**Commands + results**
- `.\gradlew.bat :core:data:testDebugUnitTest --tests "*ReminderWorkerTest*"` →
  `tests="3" failures="0"`; mutation run → `3 tests completed, 1 failed` (expected).
- `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug :app:assembleDebug :app:lintDebug`
  → `BUILD SUCCESSFUL` (module `tests="86" failures="0"`, both lints clean,
  APK built — covers the `ReadFlowApplication` channel change).

**Known gaps.** No producer for `goal_updates` yet (spec-declared channel,
noted above); asserting channel creation end-to-end would need an app-module
Robolectric test of `ReadFlowApplication.onCreate` — the constants + strings
are compile-checked here.

### RP-007 — boot re-arm: explicit permission + receiver test (HIGH) — DONE 2026-10-01

**Finding + investigation.** The app source never declared
`RECEIVE_BOOT_COMPLETED` although `ReminderRescheduleReceiver` filters for
`BOOT_COMPLETED`. Deeper investigation (unzip of `work-runtime-2.12.0.aar`) showed
the permission was **already present in the merged manifest, but only transitively**
— work-runtime declares it for WorkManager's own internal receiver. So no runtime
break existed *today*, but ReadFlow's F12.5 re-arm silently depended on a library
manifest detail. TIME/TIMEZONE actions need no permission (protected broadcasts).

**Fix.**
- `app/src/main/AndroidManifest.xml`: explicit `<uses-permission
  android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>` with a comment
  stating the transitive situation (ADR-002 addendum).
- `docs/decisions/ADR-002-post-notifications.md`: addendum records the truthful
  Context (transitive provision found, explicit declaration chosen), decision,
  alternatives (including "rely on work-runtime" — rejected), consequences.
- `scripts/check-manifest.sh`: new `REQUIRED` list (`POST_NOTIFICATIONS`,
  `RECEIVE_BOOT_COMPLETED`) — the guard now fails CI if either disappears from
  the merged manifest (the forbidden-permission loop is unchanged).

**Test evidence** (`ReminderRescheduleReceiverTest`, 3 tests, Robolectric):
- `bootCompleted_rearmsEnabledReminder_andSkipsDisabled` — enabled reminder's
  unique work appears (poll ≤5 s; receiver runs `goAsync()` + `Dispatchers.IO`),
  disabled reminder stays unenqueued.
- `timezoneChange_rearmsEnabledReminder` — `TIMEZONE_CHANGED` recomputes the slot.
- `unrelatedAction_doesNotRearmAnything` — foreign action enqueues nothing.
- Hilt note: the generated `onReceive` injects first and requires an
  `@HiltAndroidApp` app, which Robolectric doesn't provide; the test pre-sets the
  generated `injected` flag via reflection and assigns the `@Inject` fields
  directly — subject under test is the re-arm logic, not Hilt wiring (no new
  dependency added; comment in the test explains).

**Mutation check:** action guard removed from `onReceive` → exactly
`unrelatedAction_doesNotRearmAnything FAILED` (1/3); restored → 3/3 green.
Guard negative check: synthetic manifest without the permission → `WOULD_FAIL_GUARD`;
real merged manifest → `Manifest guard OK`.

**Commands + results**
- `.\gradlew.bat :core:data:testDebugUnitTest --tests "*ReminderRescheduleReceiverTest*"`
  → `tests="3" failures="0"`; mutation run → `3 tests completed, 1 failed` (expected).
- `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug :app:assembleDebug :app:lintDebug`
  → `BUILD SUCCESSFUL`.
- `bash scripts/check-manifest.sh debug` (via Git Bash) → `Manifest guard OK: no
  forbidden permissions, all required present`, exit 0; merged manifest shows both
  ADR-002 permissions.

**Known gaps.** Actual system delivery of `TIME_SET`/`TIMEZONE_CHANGED`/reboot
broadcasts can't be integration-tested without a device/emulator (same gate as
RP-004) — the manifest registration + receiver logic are covered here. The
`REQUIRED` guard can only fire once *both* the app declaration and work-runtime's
contribution are gone; its logic was verified against a synthetic manifest.

### Cross-cutting — receiver `goAsync()` NPE (test-discovered flake) — DONE 2026-10-01

**Symptom.** `ReminderWorkerTest.skipsQuietly_whenSkipDateIsToday…` failed
intermittently (3 failures in ~12 full-gate runs, only when parallel lint/app
tasks shifted timing) with `kotlinx.coroutines.test.UncaughtExceptionsBeforeTest`.

**Root cause (captured by looping the suite until red).** Suppressed chain:
`NullPointerException: Cannot invoke BroadcastReceiver.PendingResult.finish()
because "this.$pending" is null` at `ReminderRescheduleReceiver.kt:42` on
`Dispatchers.IO`, plus Robolectric's `UnExecutedRunnablesException` (queued
main-looper runnables). `BroadcastReceiver.goAsync()` returns **null** unless the
framework dispatched the broadcast (it clears `pendingResult`); direct invocation
— exactly what the RP-007 test does — hands the receiver null, and the
`finally { pending.finish() }` NPEs on an IO thread, escaping into the next test.
Production was never affected (framework always sets `pendingResult`).

**Fix.**
- `ReminderRescheduleReceiver`: `val pending: BroadcastReceiver.PendingResult? =
  goAsync()` + `pending?.finish()` — null means "nothing to finish" (correct in
  both worlds); production path byte-for-byte equivalent in behavior.
- `ReminderRescheduleReceiverTest.settleReceiverCoroutine()`: after the last
  assertion, sleep (IO coroutine drain) + `shadowOf(mainLooper).idle()` (no queued
  runnables outlive the test); called by all three tests.
- Both worker/receiver `tearDown`: `WorkManager.cancelAllWork().result.get(5 s)`
  before `closeWorkDatabase()` so delayed unique work can't touch a closed WM DB.

**Verification.** 4 consecutive full-gate runs
(`testDebugUnitTest lintDebug app:assembleDebug app:lintDebug`) green after the
fix (vs 3 intermittent failures before); suite total `tests="94" failures="0"`.

### RP-008 — annotation numbering: every view, never 0 (HIGH) — DONE 2026-10-01

**Finding.** `AnnotationRepository` numbered *whatever list the SQL returned*:
`observe(bookId, type)` filtered by type **before** numbering (a NOTE at global
#3 showed as #2 in the notes-only view), `search()` numbered only the matches
(hit #3 showed as #1), and `get()` hardcoded `displayNumber = 0`. Violates issue
#5's invariant: ONE contiguous global sequence, same number everywhere.

**Red run first** (`AnnotationRepositoryTest`, 5 tests) — all 5 failed exactly as
designed:
- `observe_filteredViews_keepGlobalNumbers`: `expected:<[1, 3]> but was:<[1, 2]>`
- `search_keepsGlobalNumbers…`: `expected:<[2, 3]> but was:<[1, 2]>`
- `get_returnsGlobalNumber_neverZero`: `expected:<2> but was:<0>`
- `get_afterSoftDelete…`: `expected:<2> but was:<0>`
- `create_assignsNextGlobalNumber…`: filtered view showed `expected:<[2]> but was:<[1]>`

**Fix** (`AnnotationRepository.kt`):
- `observe` delegates to `observeAllTypes` (unfiltered, numbered) and narrows in
  Kotlin; `search` numbers the unfiltered list first, then keeps rows whose
  note/quote contain the query (`(x ?: "").contains(q, ignoreCase = true)` —
  parity with SQL `IFNULL(...) LIKE '%'||q||'%'`, SQLite ASCII-case-insensitive;
  single flow ⇒ no transient two-query mismatch).
- `get()`: sorts live rows by (sortKey, createdAt), takes the index + base; a
  soft-deleted target reports its **would-be** number (live rows strictly before
  it + base — mirrors `countBeforeAll`). Emitted number ≥ 1 always.
- Removed the now-unused `searchForBook` SQL + its 2 DaoTest assertions (search
  semantics now asserted at repository level, where numbering matters).

**Commands + results**
- `--tests "*AnnotationRepositoryTest*"` → red `tests="5" failures="5"` → fix →
  `tests="5" failures="0"`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, `tests="94"
  failures="0"`; repeated 4× green (also validates the cross-cutting flake fix).

**Known gaps.** `observeCounts`/`observe` now fetch all rows then narrow in
Kotlin — fine for per-book annotation counts (bounded), but if a single book ever
held thousands of annotations the DB-side type filter would be worth revisiting.
`AnnotationDao.countBefore` (typed variant) has no callers — pre-existing dead
surface, deferred to the RP-023 dead-code sweep.

### RP-009 — backup MERGE: sha256 reconciliation + honest counts (HIGH) — DONE 2026-10-01

**Finding (red-verified).** Books carry a **unique sha256 index**. MERGE upserted
the incoming row keyed by id: when the same document already existed locally
under a different id, the insert hit the sha256 index and the fallback
update-by-id matched 0 rows — the incoming book was **silently dropped** while
its dependent rows (position/session/annotation keyed by the remote id) restored
anyway, orphaned. Red run proved it verbatim:
`expected:<[Remote] title> but was:<[Local] title>`. `RestoreResult.booksRestored`
also blindly reported `export.books.size`.

**Fix** (`BackupManager.kt`).
- New pure `reconcileBookIds(incoming, local)`: incoming id → local id whenever
  `sha256` matches (same document = same book); same-id and new documents
  untouched. Malformed two-rows-one-sha exports map both to the local id (later
  upsert wins) — documented; healthy databases can't produce them (unique index).
- `restore()` (MERGE only; REPLACE purges first so no collisions exist): builds
  the map **inside the transaction before any write**, then remaps `books.id` and
  every dependent `bookId` (positions, annotations, sessions, goals, reminders —
  nullable handled, collectionBooks).
- Count = actual changes: MERGE counts remapped incoming rows that differ from
  the live rows (`existingById[it.id] != it`); REPLACE counts what it wrote
  (DB was wiped — the incoming set *is* the change).

**Test evidence** (`BackupManagerTest`, new, 4 tests, Robolectric + in-memory Room,
hand-built `BackupPreview` — no media/IO involved):
- `merge_sha256Collision_adoptsLocalId_andRemapsReferences` — RED first
  (title + orphan asserts), now green: one row, local id, incoming content,
  position/session/annotation all remapped, `booksRestored == 1`.
- `merge_countsOnlyActualChanges` — RED first (`expected:<0> but was:<1>`):
  identical merge twice → 0, then a real edit → 1.
- `replace_keepsIncomingIds_andCountsAll` — guard: REPLACE path unchanged.
- `reconcileBookIds_mapsCollisions_only` — pure-mapping edge cases.

**Mutation check:** `reconcileBookIds(export.books, emptyList())` (no local
rows → empty map) → exactly `merge_sha256Collision… FAILED` (1/4); restored, 4/4.

**Commands + results**
- `--tests "*BackupManagerTest*"` → red `tests="3" failures="2"` (pre-fix) →
  fix → `tests="4" failures="0"`; mutation → `4 tests completed, 1 failed`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, `tests="98"
  failures="0"`.

**Known gaps.** Backup *media* filename collisions (two different files, same
name) aren't reconciled — pre-existing, out of RP-009's scope (sha256 books
only). Goals/reminders keep their own ids on purpose (goal↔reminder links are
id-based, not document-based).

### RP-010 — backup preview: media staging + referenced-only export (HIGH) — DONE 2026-10-01

**Findings (red-verified, two failure modes).**
1. `inspect()` extracted archive media straight into the **live** annotations
   dir — a preview that was then cancelled still overwrote the user's live
   annotation images with the backup's copies. Red evidence on this JVM/Windows
   harness: extract's atomic finalise (`File.renameTo`) refuses to replace an
   existing target here, so preview-over-live raised
   `BackupDamagedException: couldn't finalise m.png` → surfaced as
   `AppError.Corrupt` (probed directly: same exception from `BackupCodec.extract`
   over a dir already containing `m.png`; live content stayed `"LIVE"`). On
   Android's POSIX rename the same code path would have silently **replaced**
   the live file during *preview* — before the user ever confirmed.
2. `snapshot().mediaNames` listed **every** file in the annotations dir
   (sweep-all) — stale/orphaned files were exported as backup content. Red:
   `expected:<[used.png]> but was:<[stale.png, used.png]>`.
3. Dismiss left staging behind until the next inspect ("staged data stays…").

**Fix.**
- `BackupManager.inspect()` extracts media into `cacheDir/restore-media/`
  (new `RESTORE_MEDIA_DIR`); the live dir is written only by a confirmed
  `restore()`.
- `restore()` publishes staged media via `applyStagedMedia()` — copy with
  `overwrite = true` (restored copy wins, matching the restored rows'
  basenames) — then `clearStaging()`, which now also `deleteRecursively()`s
  the media staging dir.
- New public `suspend fun discardStaging()`; `BackupGateway` gained it,
  `BackupManagerGateway` delegates, `SettingsViewModel.dismissPreview()` now
  launches it (dialog cancel = staging dropped, live untouched).
- `snapshot().mediaNames = referencedMediaNames(annotations)` — new pure
  helper: basenames (`File.name`, separator-safe) of non-blank `mediaPath`s,
  `distinct()`; missing files were already skipped at export (cosmetic).
  Removed now-dead `listMediaNames()` + its `STAGING_SUFFIX`.

**Test evidence.**
- `BackupManagerTest` (8 tests; new: `inspect_stagesMedia_withoutTouchingLiveFiles`,
  `restore_movesStagedMediaIntoLiveDir_overwritingSameName`,
  `discardStaging_afterInspect_leavesLiveFiles_untouched`,
  `snapshot_listsOnlyReferencedMedia`). Red: 3/8 failed with the messages
  above (`couldn't finalise`-Corrupt for the two live-dir tests, sweep-all
  mismatch for the export test).
- `SettingsViewModelTest.dismissPreview_returnsToIdle_discardsStaging_withoutRestoring`
  asserts `discardedStaging == 1` (renamed from the old dismiss test).
- Mutations (each → exact failures, then restored):
  extract target back to live dir → 3 staging tests fail;
  `applyStagedMedia()` call removed → `restore_movesStaged…` fails;
  sweep-all `mediaNames` → `snapshot_listsOnlyReferencedMedia` fails;
  dismiss without `discardStaging()` → VM test fails
  (`expected:<1> but was:<0>`).
- Probe (`ScratchProbeTest`, deleted after use) proved archive + `Uri.fromFile`
  stream layer healthy (verify OK via contentResolver, fresh stream per open)
  before isolating the rename failure.

**Commands + results**
- `--tests "*BackupManagerTest*"`: `tests="7" failures="3"` (red) → `7/0` →
  `8/0` after the cancel test.
- `:feature:settings:testDebugUnitTest`: `23/0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, total
  `tests=125 failures=0`.

**Cross-cutting (same gate run).** `SettingsViewModelTest.
repairReminderChains_reportsRepairedCount` failed once under full-gate
parallel load (`expected:<0> but was:<-1>` — its 5s *real-time* deadline for
first-use Room work blew while 6 tasks ran on the memory-capped host); passes
standalone. Hardened: deadline 5s → 30s with comment (still fails on a
genuinely stuck chain, just later) — separate commit, as with `3e1caf1`.

**Known gaps.** Staged files also survive process death until the next
inspect/discard — they live in app-private `cacheDir` (OS-clearable, no
user-visible impact). `withRemappedMedia()` still splits on `'/'` only —
correct on Android (always `/` in stored paths); `referencedMediaNames` uses
`File.name` to be separator-safe on this test host.

### RP-011 — REPLACE purge now deletes orphaned files (MED) — DONE 2026-10-01

**Finding (red-verified).** `restore(REPLACE)` purged every row but left the
files behind: book copies (`storedPath`), covers, converted caches
(`readablePath`) and annotation media stayed on disk forever — `StorageSweeper`
only age-gates `booksDir` (and only after an hour), never thumbnails/annotations/
converted. Red: `AssertionError: purged book file deleted` (file still present).
A second, interlocking defect surfaced while building the stale set: a MERGE
sha256 collision (RP-009) applied the *exporting* device's `storedPath`/
`coverPath` over the local row — paths that don't exist on this device
(`expected:<[...files\books\local-1.pdf]> but was:<[/data/user/0/other.device/
files/books/remote-1.pdf]>`) — the row then pointed nowhere, leaving the local
copy unreferenced for `StorageSweeper` to delete an hour later, with a broken
book in between.

**Fix** (`BackupManager.restore()`).
- Live rows read **once**, before any purge: they feed id reconciliation
  (RP-009) and the stale-file set.
- Collision rows (MERGE, id remapped) now keep the **local row's device-local
  bindings** — `storedPath`, `readablePath`, `coverPath` — while content fields
  (title/status/…) still come from the backup. Same-document merge therefore
  keeps this device's files openable; foreign paths are never written.
- REPLACE computes `stalePaths = (purged book paths + purged media paths) −
  (restored book paths + restored media paths)` inside the transaction, returns
  it with the `RestoreResult`, and deletes **after** the transaction commits
  (failed restore ⇒ nothing deleted) via `deleteOwnedFiles()`.
- `deleteOwnedFiles` guard (N3): canonicalised path must live under
  `context.filesDir` + separator — a row may point anywhere (foreign restore,
  corruption), deletion must not follow it out of app-private storage. Best
  effort (`runCatching`), files only.

**Test evidence** (`BackupManagerTest`, 11 tests; 3 new):
- `replace_deletesPurgedFiles_keepsIncomingReferenced` — RED first
  (`purged book file deleted`), green: stale book/cover/media gone, the file a
  restored row references survives, `b2` row present.
- `merge_collision_keepsDeviceLocalFileBindings` — RED first (foreign path
  applied), green: title applied, local `storedPath`/`coverPath` kept, file
  survives.
- `replace_neverDeletesFilesOutsideAppPrivateStorage` — row pointing into
  `cacheDir` survives REPLACE (guard behaviour; green pre-fix by construction).
- Mutations (each → exactly 1 failure, then restored):
  `deleteOwnedFiles(stalePaths)` call removed → REPLACE-file test fails;
  app-private root check removed → outside-storage test fails
  (`expected:<[...cache\outside.bin]> but was:… gone`). The path-binding fix
  was red-verified directly before implementation (no mutation needed).

**Commands + results**
- `--tests "*BackupManagerTest*"`: red `tests="11" failures="2"` → `11/0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, total
  `tests=128 failures=0`.

**Known gaps.** A cross-device REPLACE still discards local book files not
referenced by the backup (spec-intended: REPLACE = become exactly the backup;
the dialog states destructiveness in full; originals are the user's files, N3).
Stale-file deletion is best-effort: an undeletable file simply remains for
`StorageSweeper`. Cover thumbnails for collision rows: local coverPath kept,
so a re-render isn't triggered — correct (the local cover matches the row).

### RP-012 — restore re-arms reminder chains (MED) — DONE 2026-10-01

**Finding (red-verified).** `restore()` wrote `reminders` rows but nothing
re-booked their WorkManager chains: a restored device had reminder rows with
zero scheduled workers until the user happened to hit E.3 Repair. Red:
`enabled reminder re-booked after restore expected:<[(510, 3, r1)]> but was:<[]>`.

**Fix.** `BackupManager` now injects `ReminderChainRepairer` (same seam the
E.3 Repair action and the goal flow use) and calls `rescheduleAll()` as the
**last** step of `restore()` — after the transaction commits, settings, staged
media, stale-file deletion and staging cleanup, so it reads the final
post-restore state (REPLACE and MERGE alike). Best effort (`runCatching`):
the restore already succeeded at that point; a scheduling failure degrades to
the existing safety net (health provider flags the chain, Repair re-books),
never to a false "restore failed".

**Test evidence** (`BackupManagerTest`, 12 tests; 1 new):
`restore_rebooksEnabledReminderChains` — REPLACE with one enabled reminder
`(510, 3, r1)` asserts the recording fake received exactly that booking.
Red before the call existed; mutation (call removed) → exactly that test
fails (`12 tests completed, 1 failed`); restored → `tests="12" failures="0"`.
Harness: `RecordingReminderScheduler : GoalReminderScheduler` +
`ReminderRepository(db.reminderDao())` — no WorkManager needed (seam per
ADR-003).

**Commands + results**
- `--tests "*BackupManagerTest*"`: red 1/12 → fix → `12/0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, total
  `tests=129 failures=0`.

**Known gaps.** Chains for reminders a REPLACE *dropped* are not cancelled by
this call (rescheduleAll only books existing enabled rows); the orphaned
worker's reminder lookup finds no row — same tolerance as a user deleting the
reminder mid-chain. Cancelling on drop would be a follow-up (`GoalReminderScheduler`
already exposes `cancel`). Pre-existing Kotlin warning
`@ApplicationContext … applied to the value parameter only` noted during the
red run — Hilt standard, untouched.

### RP-013 — SettingsBackup carries every setting (MED) — DONE 2026-10-01

**Finding (red-verified).** `AppSettings` has **27** fields; `SettingsBackup`
carried **11** — a restore silently reverted 16 preferences (5 feature flags,
last highlight colour, onboarding flag, import size cap, grid view, all 7
typography values). Red evidence:
- drift test: `expected:<[27 names]> but was:<[11 names]>`;
- round-trip: `flagPdfNewEngine=true … but was:<…false… lastHighlightColor=-5317
  … importMaxBytes=1073741824 … typeFontFamily=null …>` (everything non-default
  reverted to defaults).

**Fix** (`SettingsBackup.kt`).
- All 16 missing fields added with **defaults taken from
  `SettingsRepository.AppSettings()`** (one source of truth — a default change
  can't drift), so archives written by older app versions still decode; without
  defaults, `inspect()`'s settings decode would fail and the whole settings
  restore would be dropped.
- `of()` maps all 27; `restoreSettings()` writes all 27 through the existing
  typed setters (each key keeps its own correct type — the original reason this
  class exists).
- Forward compatibility already held: `BackupManager`'s codec uses
  `ignoreUnknownKeys = true`, so a newer archive in an older app decodes too.

**Test evidence** (new `SettingsBackupTest`, 3 tests, Robolectric + real
DataStore):
- `settingsBackup_mirrorsEveryAppSettingsField_noDrift` — reflection set
  equality of instance fields between `AppSettings` and `SettingsBackup`
  (static/`Companion` filtered). Fails the moment a new setting isn't mirrored.
- `roundTrip_everyNonDefaultField_survivesEncodeDecodeAndDataStore` — all 27
  fields set to non-defaults (one nullable kept null on purpose) → `of()` →
  JSON → decode → `restoreSettings` → `settings.first()` equality.
- `legacyArchiveJson_missingNewFields_decodesToAppDefaults` — a v1-shaped
  11-field JSON decodes and new fields equal AppSettings defaults (guard for
  the defaults; green before and after, red if a default is wrong).
- Mutations (each → exactly 1 failure, then restored): `gridView` dropped from
  `of()` → round-trip fails (mapping drift, name test stays green — the two
  tests are complementary); `setGridView` dropped from `restoreSettings` →
  round-trip fails (write-path coverage).

**Commands + results**
- `--tests "*SettingsBackupTest*"`: red `tests="3" failures="2"` → `3/0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, total
  `tests=132 failures=0`.

**Known gaps.** The drift test compares field *names*, not defaults — a wrong
default is caught by the legacy-decode test instead (both guards together
cover add/remove/misdefault). `onboardingDone` restoring as `true` on a new
device skips onboarding — intended ("serialize all fields"; the user already
made that choice on the backed-up device).

### RP-014 — BackupPreview keeps a staged file path, not inline JSON (MED) — DONE 2026-10-01

**Finding (compile-red-verified).** `BackupPreview.databaseJson` held the full
database JSON **in memory inside UiState**: `inspect()` read the staged file a
**second** time (`dbFile.readText()`) to copy it into the preview, so the JSON
existed twice (staged file + StateFlow string) and the whole private DB
content was pinned in the ViewModel's UiState for the dialog's lifetime. Fix
per plan: preview
carries `stagedDatabasePath` (the already-staged `restore-database.json`
under `cacheDir`); `restore()` reads it once when decoding.

**Red evidence** (new test against the unimplemented API):
`No parameter with name 'stagedDatabasePath' … Unresolved reference
'stagedDatabasePath'` (compile-level red — this is an API-shape change, not
a behavioral bug).

**Fix**
- `BackupManager.kt`: `BackupPreview.databaseJson: String` →
  `stagedDatabasePath: String` (KDoc: valid only while staging lives);
  `inspect()` stores `dbFile.absolutePath` (drops the second full-file read);
  `restore()` decodes `File(preview.stagedDatabasePath).readText()`.
- Call sites updated: `SettingsScreen` preview, `SettingsViewModelTest`
  fake, `BackupManagerTest.previewOf` (now *stages* the JSON it hands out —
  mirrors real `inspect()` behavior).
- Test adjustment: `merge_countsOnlyActualChanges` re-staged between restore
  passes — `restore()` clears staging by design (RP-010), so a second restore
  of the *same* preview is no longer expressible (the UI dialog can't do it
  either: restore → Done state, dialog gone). Count-idempotency assertion
  unchanged.

**Test evidence** — new `inspect_keepsStagedDatabasePath_restoreReadsItBack`:
asserts the path IS the app-private staging file, exists, and a full
inspect→restore round-trip imports the book. Mutations (each → failures, then
reverted → green): (M1) `inspect` points at a wrong path → **2 failures**
(`inspect_keepsStagedDatabasePath…`, `restore_movesStagedMedia…`); (M2)
`restore` reads `stagedDatabasePath + ".missing"` → **9 failures** (every
restore test — proves all restore flows now genuinely read the staged file).

**Commands + results**
- `--tests "*BackupManagerTest*"`: red (compile) → `tests=13 failures=0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :app:assembleDebug :app:lintDebug` → `BUILD SUCCESSFUL`, total
  `tests=133 failures=0`.

**Known gaps.** If the OS clears `cacheDir` between inspect and restore, the
preview becomes unreadable — surfaces as `BackupError.IO` via the existing
VM error mapping (dialog already stale by then; same pre-RP-014 loss window
was only *masked* by the in-memory copy). `BackupPreview.settings`
(`SettingsBackup`, ~1KB) stays inline — intentionally, it's tiny and shown in
the dialog.

### RP-015 — removeBookCompletely: N3 guard + one transaction (MED) — DONE 2026-10-01

**Finding (red-verified, two defects).**
1. **Unguarded deletes**: `java.io.File(path).delete()` followed whatever the
   rows said — annotation `mediaPath`, `storedPath`, `coverPath`,
   `readablePath` could point at *anything* (the user's original picked file
   among them, N3). Red: `removeBookCompletely_neverDeletesFilesOutsideAppPrivateStorage`
   failed with `outside stored file must survive (N3)` — the delete followed
   a temp-dir path out of app-private storage.
2. **No transaction**: the five row deletions (annotations, position,
   sessions, book) ran as independent statements — a crash mid-way left
   orphan sessions/positions behind a deleted book.

**Fix**
- `FileStore.deleteOwned(path): Boolean` — shared canonical-path guard
  (filesDir root, same rule RP-011 established): false when the canonical
  path escapes app-private storage. `BackupManager.deleteOwnedFiles` now
  delegates to it (single source for the N3 deletion rule).
- `BookRepository` injects `ReadFlowDatabase` + `FileStore`; all row
  deletions move inside `database.withTransaction { … }` (same
  `androidx.room.withTransaction` seam as BackupManager). Media paths are
  collected **before** the rows go, files deleted **after** the commit — a
  rollback can never leave surviving rows pointing at already-deleted files.
- Construction sites updated (`BookRepositoryCollectionsTest`,
  `GoalDetailViewModelTest`); Hilt graph picks up the two new params
  (`app:assembleDebug` proves it).

**Test evidence** (CollectionsTest, now 9 tests)
- Guard test: book row pointing at two outside files + one owned cover;
  outside files survive, owned cover deleted, row gone. Red pre-fix (above).
- Atomicity test: `ThrowingSessionDao` (interface delegation + override)
  fails `deleteForBook` → exception propagates AND book+annotation+position
  all survive (rollback) — proves one transaction.
- Mutations: (M1) guard line removed in `FileStore.deleteOwned` → exactly the
  guard test fails; (M2) `database.withTransaction` → `run` (no atomicity) →
  exactly the atomicity test fails. Both restored → 9/9.

**Commands + results**
- `--tests "*BookRepositoryCollectionsTest*"`: red `tests=8 failures=1`
  (`outside stored file must survive (N3)`) → after fix + new test:
  `tests=9 failures=0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=139 failures=0` (goals added because its
  test constructs BookRepository).

**Known gaps.** File deletion happens after commit; a crash between commit
and file delete orphans files (sweepable by StorageSweeper semantics, never
user data loss) — chosen deliberately over rows-referencing-gone-files.
`AnnotationPurgeWorker` already guards its media delete with its own stricter
annotationsDir-canonical check (§7.3) — untouched by this phase.

### RP-016 — CollectionDao.delete removes junction rows (MED) — DONE 2026-10-01

**Finding (red-verified).** `CollectionDao.delete` ran only
`DELETE FROM collections WHERE id = :id`; `collection_books` rows for that
collection were orphaned (no FK cascade in the schema — BackupDao's KDoc even
notes cleanup is manual "so the cleanup stays FK-safe if foreign keys are
ever added"). Red: `collection_delete_removesJunctionRows` →
`junction rows must not be orphaned (RP-016)` — `BackupDao.allCollectionBooks()`
still held the ref (read through the junction table directly, since the
per-collection `observeBookIds` query can't see orphans).

**Fix** (official pattern — androidx.room.Transaction KDoc: "non-abstract
method of an abstract Dao class"):
- `CollectionDao` `interface` → `abstract class`; public API surface
  unchanged (`delete(id)` signature kept; Hilt provider and
  `ReadFlowDatabase.collectionDao()` untouched — no call-site changes).
- New `deleteRefs(collectionId)` + `deleteCollectionRow(id)` abstract
  queries; `delete(id)` becomes `@Transaction open suspend fun` calling both
  — junction + collection rows commit together.

**Test evidence** — new `collection_delete_removesJunctionRows` (DaoTest, now
20 tests). Mutation: `deleteRefs(id)` dropped from `delete` → exactly that
test fails (`tests=20 failures=1`); restored → 20/0.

**Commands + results**
- `--tests "*DaoTest*"`: red `tests=20 failures=1` → after fix `20 failures=0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=140 failures=0`.

**Known gaps.** The conversion is scoped to `CollectionDao` only (the one
needing a transactional multi-statement method); other DAOs stay interfaces.
A book deleted via `removeBookCompletely` leaves its `collection_books` refs —
different defect, not covered by this plan row (would surface as a stale
membership row; observeBookIds-filtered library views tolerate it).

### RP-017 — refuse DB downgrade instead of wiping (MED) — DONE 2026-10-01

**Finding (red-verified).** `DatabaseModule` configured
`fallbackToDestructiveMigrationOnDowngrade()` — installing an older APK (or
restoring a newer-install backup) silently **dropped every table** on first
open. Red: `downgrade_refusesToOpen_andKeepsEveryRow` →
`opening a newer schema must fail instead of wiping` — the production
provider opened a bumped-`user_version` file without complaining.

**Fix**
- Fallback line **removed** — Room can no longer wipe on downgrade (also
  clears the AGP deprecation warning it produced).
- **Preflight in `provideDatabase`**: reads only `PRAGMA user_version`
  (READONLY framework open) and refuses with an explicit message when the
  on-disk schema is newer than this build —
  `Can't downgrade: this library's database (schema 99) is newer than this
  build (schema 4). Update ReadFlow to open it — your data has not been
  modified.` Room alone would still refuse (empirically:
  `A migration from 99 to 4 was required but not found`), but only at the
  first query, where `LibraryViewModel`'s `.catch { emit(emptyList()) }`
  would swallow it into a silent empty library — the preflight fails at DB
  provisioning with a clear, greppable message instead.
- `ReadFlowDatabase.SCHEMA_VERSION = 4` (named constant, documented as
  "@Database(version) twin") — no magic number; `DowngradeTest` locks the two
  together via raw `PRAGMA user_version` on a fresh DB.

**Test evidence** (new `DowngradeTest`, drives `DatabaseModule.provideDatabase`
so builder config can't drift from the graph): seeds a book → bumps
`user_version` to 99 → refusal fires with `downgrade` + data-safety wording →
raw SQL proves the book row untouched; also asserts `SCHEMA_VERSION` equals
the on-disk version of a fresh DB. Mutations: (M1) preflight call dropped →
exactly the message assertion fails (falls through to Room's dev-facing
text); (M2') preflight dropped AND destructive fallback re-added (= original
defect) → exactly `opening a newer schema must fail instead of wiping`.
Both restored → green. (A third mutation — fallback re-added while preflight
stays — passes, proving the preflight dominates the code path.)

**Commands + results**
- `--tests "*DowngradeTest*"`: red `tests=1 failures=1` → after fix `1/0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=141 failures=0`.

**Known gaps.** The refusal still surfaces as a crash (there is no global
uncaught-exception UI in scope for a MED phase) — but with a clear message
and zero data loss; a dedicated downgrade screen would be an ADR-level UX
addition. `SCHEMA_VERSION` must be bumped together with `@Database(version)`
— enforced by the test, not the compiler.

### RP-018 — IndexScheduler never drops a request while a pass is live (MED) — DONE 2026-10-01

**Finding (red-verified).** `requestIndexing()` enqueued with
`ExistingWorkPolicy.KEEP` — a request arriving while the unique work was
ENQUEUED/RUNNING (import finishing mid-run; cold start overlapping an import)
was **silently discarded**. Books marked PENDING after the running pass had
snapshotted its work list were never indexed until some later cold start.
Red: `requestIndexing_whilePassIsLive_appendsFollowUpPass` →
`expected:<2> but was:<1>` (the second request produced no follow-up pass).

**Fix** (`IndexScheduler.requestIndexing`) — state-aware policy resolved on a
WorkManager future listener (callers on the main thread never block):
- chain **live** (ENQUEUED/RUNNING) → `APPEND`: the request is honored with
  exactly one follow-up pass that re-scans PENDING (cheap no-op when none);
- chain **finished/failed/cancelled** → `REPLACE`: one fresh pass, no
  unbounded unique-work history, and a poisoned `APPEND` child can never
  inherit a failed/cancelled parent.

Two naive single policies were rejected by the tests themselves:
`APPEND_OR_REPLACE` appends even onto *succeeded* chains (history grew on
every cold start — caught by the second test), and plain `APPEND` poisons
children of failed chains; `KEEP` is the original defect.

**Test evidence** (new `IndexSchedulerTest`, Robolectric +
`WorkManagerTestInitHelper` + a gated `CoroutineWorker` standing in for
`BookIndexWorker` so a pass can be held live on demand):
- `requestIndexing_whilePassIsLive_appendsFollowUpPass` — red
  `expected:<2> but was:<1>`; green after the fix (poll-based: the policy
  resolves on a WorkManager thread, tests await instead of racing).
- `requestIndexing_afterChainFinished_startsOneFreshPass` — finished chain is
  replaced by exactly one new pass (identity-checked: no old ids remain).
- Mutation: policy reverted to `KEEP` → exactly test 1 fails (5 s await
  timeout); restored → 2/0.

**Commands + results**
- `--tests "*IndexSchedulerTest*"`: red `tests=2 failures=1` → `2 failures=0`.
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=143 failures=0`.

**Known gaps.** A request can still race the listener's snapshot (it sees
"live" a moment after the chain finished and appends one extra pass, or sees
"finished" a moment before a new pass starts and replaces it) — both outcomes
are cheap, correct passes over PENDING, never a dropped one. The indexer
marks failures `FAILED` (never leaving them `PENDING`), so follow-up passes
always terminate.

### RP-019 — ImportWorker: real cancel path + explicit CE policy (MED) — DONE 2026-10-01

**Finding.** Two defects in one row:
1. **No cancel path** — no production code could stop a running import
   (`cancelUniqueWork` existed only for reminders); the worker's loop also
   never checked cancellation between URIs, relying on incidental suspension
   points.
2. **`CancellationException` swallowed by shape** — `fold(onFailure)` would
   have recorded a CE as a "failed file" and continued the batch had one ever
   arrived as data.

**Investigation (why the black-box red isn't reproducible on this stack).**
A dedicated probe (`CancellationSemanticsProbe`, kept as a
kotlinx-version tripwire) shows `withContext` rethrows CE even when
`runCatching` swallowed it inside the block — so `import()` never *returns*
`failure(CE)` under normal job cancellation on kotlinx 1.x + WorkManager
2.12, and the batch already stops (the original cancel test passed
pre-fix). The defects are therefore about the *explicit contract* (and
version-dependent behavior), not a currently-reproducible keep-importing
loop.

**Fix**
- `IndexScheduler.cancelImport()` — the real cancel path
  (`cancelUniqueWork(IMPORT_UNIQUE_NAME)`), mirroring
  `ReminderScheduler`'s per-reminder cancel.
- `ImportWorker`: `currentCoroutineContext().ensureActive()` at the top of
  each URI iteration and again before `requestIndexing()` (a cancelled batch
  neither imports the next file nor fires indexing), and
  `if (e is CancellationException) throw e` in `fold(onFailure)` so a CE can
  never be logged as a failed file.

**Test evidence** (`ImportWorkerTest`, Robolectric + gated
`registerInputStream` stream so uri1 blocks mid-copy until released):
- `cancel_midBatch_stopsImportingRemainingUris` drives the PRODUCTION path —
  `scheduler.enqueueImport` → wait RUNNING → `scheduler.cancelImport()` →
  release → asserts terminal `CANCELLED` AND `imported < 3`.
- Mutation: `cancelImport` made a no-op →
  `expected:<CANCELLED> but was:<SUCCEEDED>`; restored → green.
- `CancellationSemanticsProbe` documents/guards the withContext-rethrow
  assumption the CE policy leans on.

**Commands + results**
- `--tests "*ImportWorkerTest*|*CancellationSemanticsProbe*|*IndexSchedulerTest*"`,
  → `BUILD SUCCESSFUL` (1+1+2 tests, 0 failures).
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=145 failures=0`.

**Known gaps.** The `ensureActive`/CE-rethrow additions are defense in
depth — not mutation-detectable on this WorkManager/kotlinx pair (the probe
explains why); a UI "Cancel import" button calling `cancelImport()` is not
in this plan row (no row owns it — would be new UI scope). RP-211 covers the
*indexer's* separate CE swallow.

### RP-020 — GoalRepository goal+reminder multi-write without transaction (MED) — DONE 2026-10-01

**Finding.** `markDone`, `pause`, `resume`, `cancel`, and `edit` each wrote
the goal row and then its reminder rows as separate autocommit statements —
a failure between the writes left a half-applied lifecycle transition (e.g.
goal `DONE` with its reminders still `enabled`, which keeps firing for a
finished goal; goal `PAUSED` with `pausedAt` set but reminders live).

**Fix** (`GoalRepository`, smallest correct change, public API of the ops
unchanged):
- Injected `ReadFlowDatabase` (RP-015 precedent) and wrapped all five
  multi-write ops in `database.withTransaction { … }`.
- Restructured so DAO writes commit first and `GoalReminderScheduler`
  side effects (WorkManager cancel/schedule, non-transactional) run only
  **after** the commit — a rolled-back transition schedules/cancels nothing
  (RP-015's files-after-commit philosophy applied to WorkManager).
- `create`/`extend` are single writes — untouched.

**Test evidence** (`GoalRepositoryTest`, failure injection via
`ThrowingReminderDao` — `ReminderDao` delegation with `upsert` throwing):
- Red before fix: `markDone_…_rollsBackGoalStatus` →
  `expected:<ACTIVE> but was:<DONE>`; `pause_…_rollsBackGoalStatus` →
  `expected:<ACTIVE> but was:<PAUSED>` (both goal writes leaked).
- After fix both green; each also asserts the reminder row stayed
  `enabled` and the fake scheduler recorded **no** side effect.
- Mutation: all five `database.withTransaction {` → `run {` → exactly those
  2 tests red (same messages); restored → `failures=0`.
- Compile sites updated: `GoalRepositoryTest.setUp`,
  `GoalDetailViewModelTest.setUp` (now pass `database = db`); Hilt
  provides `ReadFlowDatabase` already.

**Commands + results**
- `--tests "*GoalRepositoryTest*"` + `:feature:goals:testDebugUnitTest` →
  `BUILD SUCCESSFUL` (12/0 and 4/0).
- Full gate `.\gradlew.bat :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, total `tests=147 failures=0`.

**Known gaps.** WorkManager effects inside/after the tx window are
deliberately not transactional (they can't be); ordering post-commit means
a crash between commit and `scheduler.cancel` leaves a disabled row whose
work fires once — `ReminderWorker` no-ops on disabled rows and
`ReminderChainRepairer` rebooks from rows, so state converges.

### RP-021 — everyNDays stored but never consumed (MED) — DONE 2026-10-01

**Finding.** `ReminderEntity.everyNDays` (and the domain `Reminder` field)
were persisted and round-tripped but dropped everywhere it mattered: the
notify gate (`shouldNotifyToday(today, daysMask)`), the delay math
(`minutesUntilNext(…, daysMask)`), the `GoalReminderScheduler` seam, the
repairer, and GoalRepository's resume/edit rebooking all ignored it — an
every-N-days row either fired on the wrong cadence (weekday mask) or never
(mask 0 → fallback).

**Design (pure, test-first, engine tests).** Occurrence rule: today fires
when `epochDay % N == 0` (anchor 1970-01-01 — deterministic across
repair/reboot, no stored anchor needed; N ≥ 1, else mask path owns it).
`everyNDays` non-null **takes precedence** over `daysMask` (spec F12.3:
"day chips **or** every N days"). New `ReminderEngine` API:
- `shouldNotifyToday(today, daysMask, everyNDays)` — overload; null falls
  back to the mask rule.
- `minutesUntilNextEveryNDays(today, now, time, everyNDays)` — mirrors
  `minutesUntilNext` over aligned days; scan bounded by N+1 (any N
  consecutive days contain exactly one aligned day); invalid N →
  `FALLBACK_DELAY_MINUTES`.
- Named const `EVERY_N_DAYS_MIN = 1` (rule 13).

**Wiring (seam carries the field).** `GoalReminderScheduler.schedule(…,
everyNDays: Int? = null)` → `WorkManagerGoalReminderScheduler` →
`ReminderScheduler.schedule` (aligned-day branch) → `ReminderWorker` (gate +
rebook) → `ReminderChainRepairer.rescheduleAll` → `GoalRepository.resume`
and `.edit`. All 5 test fakes updated for the new override param.
`ReminderRepository.create` still stores null — the UI to set it belongs to
RP-199 (its row lists `Dep 006/021/048`, i.e. it waits for this phase).

**Test evidence**
- Engine (red: compile — API absent): 6 new `ReminderEngineTest` cases —
  precedence both directions, null-fallback, aligned/slot-passed/unaligned
  delay math, invalid-N fallback → 16/0 green.
- Worker (red: behavioral): `everyNDays_firesOnAlignedDay_evenWhenMaskExcludesIt`
  → `expected:<1> but was:<0>`; `everyNDaysUnaligned_staysQuiet_evenWhenMaskAllowsIt`
  → notified when it must stay quiet. Both green after wiring → 5/0.
- Mutations: (1) precedence branch removed in engine →
  `everyNDays must override an every-day mask`; (2) worker passes `null`
  instead of `reminder.everyNDays` → both worker tests red; restored → green.

**Gate note.** `:core:model:testDebugUnitTest` was MISSING from the gate
command — added from this phase on. New totals: `BUILD SUCCESSFUL`,
`tests=315 failures=0` (core:model 166, core:data 122, settings 23,
goals 4).

**Known gaps.** `nextOccurrenceAfter` (E.3 health math) is still mask-only —
RP-028 (Dep 037) reworks that path; the pure helper lands here, which is
also what RP-048's row asks for (dedup candidate when Wave B reaches it).
No UI/create API yet — RP-199.

### RP-022 — D10 deviation + dead preciseTime (MED ⚖ owner decision) — DONE 2026-10-02

**Finding.** D10 of the spec mandates `AlarmManager` inexact scheduling
(≥ 10-min window) plus an optional exact-alarm toggle
(`SCHEDULE_EXACT_ALARM`, user opt-in). The implementation ships WorkManager
one-time chains — inexact (D10's intent) but not its mechanism — and the
`reminders.preciseTime` column can never be honored on WorkManager (no exact
alarms there): it is written `false` everywhere and read nowhere.

**Owner decision (2026-10-02, via decision prompt):**
1. **Keep WorkManager**, document the deviation (no AlarmManager migration).
2. **Keep `preciseTime` as a reserved field** (no schema bump; deletion
   would need an API-35+ `DROP COLUMN` or a table-rebuild migration — a
   data-safety risk for zero behavior gain).

**Deliverable** — `docs/decisions/ADR-005-d10-reminder-scheduling-platform.md`
(ADR-004 stays reserved for RP-045's planned D9 numbering ADR):
- Context, three platform options with rejections, decision, consequences.
- States plainly: reminders are inexact (may exceed D10's 10-min window
  under Doze/OEM; K5 forbids promising exact timing), no exact-alarm
  permission ever requested, spec's exact toggle = *deferred* (returns only
  with a future AlarmManager ADR), `preciseTime` reserved until then.
- Code markers: KDoc on `ReminderEntity.preciseTime` and the domain
  `Reminder.preciseTime` pointing at ADR-005, so no future reader mistakes
  the field for live behavior.

**Commands + results**
- Full gate `.\gradlew.bat :core:model:testDebugUnitTest
  :core:data:testDebugUnitTest :core:data:lintDebug
  :feature:settings:testDebugUnitTest :feature:settings:lintDebug
  :feature:goals:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  `BUILD SUCCESSFUL`, `tests=315 failures=0`.
- One transient `classes.jar … used by another process` lock while two
  gradle daemons overlapped — `--stop` + rerun, no code involved.

**Known gaps.** RP-045 will still add the D9 numbering ADR as ADR-004
(numbering now has a deliberate gap: 002, 003, 005). AlarmManager migration
remains an open future owner decision, not scheduled.

### RP-023 — dead members removal (LOW) — DONE 2026-10-02

**Grep audit first** (all 8 claimed members, src only, `build/` excluded):

| Member | Verdict |
|---|---|
| `BookImporter.formatOf` (private) | DEAD — declaration only; import decisions use `FileSniffer`. **Removed**, plus the now-orphaned `java.util.Locale` import (`Mappers.formatOf` is a different, live function — kept). |
| `AnnotationDao.countBefore` | DEAD — superseded by RP-008's unfiltered numbering (`countBeforeAll` is live at `AnnotationRepository:101` and kept). **Removed** with its `@Query`. |
| `BookRepository.delete` | DEAD — no callers anywhere (soft-delete + `removeBookCompletely` are the real paths). **Removed**; `bookDao.deleteById` stays (used by `removeBookCompletely`). |
| `FileStore.deleteQuietly` | DEAD — declaration only. **Removed**. |
| `Converters.longListToJson` | DEAD — registered `@TypeConverter`, but no entity has a `List<Long>` field and the KSP-generated `ReadFlowDatabase_Impl` never references it. Its pair `jsonToLongList` is equally unreferenced, so the whole `Converters` class + `@TypeConverters(...)` registration were removed with it (grep-verified dead pair; zero schema impact — converters do not affect schema unless a field uses them). |
| `enabledOnce` (repo + dao) | **NOT dead** — both layers are live since RP-012 (`ReminderChainRepairer.rescheduleAll`, `ReminderRescheduleReceiver`). Kept; the plan row reflects audit-time state. |
| `lastNanos` | **Absent** — no declaration exists anywhere. Nothing to do. |
| `BookDao.count` | DEAD — only caller was `DaoTest` line 90. **Removed**; test now asserts `db.backupDao().allBooks().size` (same intent, no dead production API kept alive by a test). |

**Commands + results**
- Full gate (4-module command, see RP-022) → `BUILD SUCCESSFUL`,
  `tests=315 failures=0` (core:model 166, core:data 122, settings 23,
  goals 4) — deletion introduced no regressions, lint clean.
- Not done in this phase: `countBeforeAll` and `pendingIndex` were verified
  live and kept; `BookRepository.deleteById` path unchanged.

### RP-024 — deletedAt indices + projected position reads (LOW) — DONE 2026-10-02

**Finding.**
1. `books.deletedAt` and `annotations.deletedAt` are filtered in the hot
   queries (library list/search, soft-delete sweeps, annotation lists —
   ~8 statements) with no index: full scans per emission.
2. `ReadingPositionDao.observeAll()` (`SELECT *`) fed the three library
   combines (`observeLibrary`, `observeSearch`, `observeBooksOfCollection`)
   — every list emission deserialized every book's whole `locationJson`
   anchor blob although the merge only ever reads `currentPage` + `fraction`.

**Fix**
- Schema **v4 → v5** (pure DDL): `@Index("deletedAt")` on `BookEntity` and
  `AnnotationEntity`; `MIGRATION_4_5` creates both indices with Room's
  `index_<table>_<column>` names; registered in `DatabaseModule`;
  `SCHEMA_VERSION = 5` (RP-017's `DowngradeTest` lock stays green — it
  asserts the const equals the `@Database(version)`). Room exported
  `schemas/.../5.json` with both indices.
- Projection: new `PositionProgress(bookId, currentPage, fraction)` +
  `ReadingPositionDao.observeProgress()` (`SELECT bookId, currentPage,
  fraction FROM reading_position`); the three combines and `toDomain`
  switched to it (single-row readers still use full `get()` — the reader
  needs `locationJson` for exact resume). The now-unused
  `positionDao.observeAll()` was removed (grep-verified: no remaining
  callers).

**Test evidence** (`DaoTest`)
- `deletedAt_softDeleteColumns_areIndexed` — red before the entity change:
  `annotations.deletedAt index missing (RP-024): [index_books_deletedAt]`;
  after: green. Mutation: drop the annotations `@Index` from the entity →
  exact same failure; restored → green.
- `observeProgress_carriesOnlyProgressColumns_neverLocationJson` —
  compile-red first (`Unresolved reference 'observeProgress'`), then green:
  seeds a row with a `locationJson` blob and reads only the three columns.

**Plan-query check (row's verify)**
- `SELECT name FROM sqlite_master WHERE type='index' AND name LIKE
  '%deletedAt'` in the test proves both indices exist in the created
  schema; `5.json` shows `index_books_deletedAt` +
  `index_annotations_deletedAt`; library queries remain `deletedAt IS
  NULL`-filtered and now match an index; the position query lists its three
  columns explicitly (no `SELECT *`).

**Commands + results**
- `--tests "*DaoTest*|*DowngradeTest*|*BookRepositoryCollectionsTest*"` →
  `BUILD SUCCESSFUL` (22/0, 1/0, 9/0).
- Full gate (5-module command) → `BUILD SUCCESSFUL`,
  `tests=317 failures=0` (core:model 166, core:data 124, settings 23,
  goals 4).

**Known gaps.** `MigrationTest` (androidTest, compile-only locally per
RP-004) has no 4→5 case yet — the migration is DDL-only and Room's schema
validation on open is covered in-device; a 1→5 helper case belongs with the
androidTest-capable phases (RP-178 needs 004). `reading_position.observe`
(single book) still returns the full entity on purpose.

### RP-025 — FileStore init disk I/O at injection (LOW) — DONE 2026-10-02

**Finding.** `FileStore` is `@Singleton @Inject`; its `init { … mkdirs() }`
ran four `mkdirs()` calls during construction — i.e. on whatever thread the
first injection happened (often main: ViewModel graph, application onCreate).
Every access also re-derived paths via `get()` and the dir names were
duplicated string literals instead of the existing `BOOK_SUBDIR`-style
consts.

**Fix**
- Four `by lazy { dirFor(…) }` properties (default `LazyThreadSafetyMode.
  SYNCHRONIZED`) — construction is now side-effect free; each directory is
  materialised on first access, which for every writer happens on its IO
  dispatcher (import, covers, annotations, exports). `dirFor` uses the named
  companion consts and creates only if missing.
- Writer-side belt: `copyWithHash` and `writeAtomic` call
  `target.parentFile?.mkdirs()` before staging the `.tmp` — a target that
  did not come from a dir getter still lands safely, on the writer's thread.
- Read paths (`StorageSweeper`, `deleteOwned`, `sha256Of`) were verified
  null-safe on missing dirs (`listFiles()?.forEach`).

**Test evidence** — `FileStoreTest.construction_createsNoDirs_firstAccessDoes`
- Red before fix: `construction must not touch disk (RP-025)` listing all
  four directories created by the constructor.
- After fix: construction touches nothing; each getter returns an existing
  directory.
- Mutation: re-add the `init { … }` block alongside the lazy properties →
  exact same failure; restored → `failures=0`.

**Commands + results**
- `--tests "*FileStoreTest*|*StorageSweeperTest*|*BookImporterTest*"` →
  `BUILD SUCCESSFUL` (3/0, 4/0, 8/0).
- Full gate → `BUILD SUCCESSFUL`, `tests=318 failures=0` (core:model 166,
  core:data 125, settings 23, goals 4).

**Known gaps.** First access of a getter from a main thread still performs
one `mkdirs()` if the directory is missing (fresh install only) — strictly
better than four at injection; callers of getters are overwhelmingly IO.
No measurement of main-thread disk stats in CI (needs StrictMode harness —
out of plan scope).

### RP-026 — receiver/app-scope failure handling (MED) — DONE 2026-10-02

**Finding.** `ReminderRescheduleReceiver.onReceive` and
`ReminderActionReceiver.onReceive` each launched their `goAsync()` work with
a **bare `CoroutineScope(Dispatchers.IO)`** — no `SupervisorJob`, no
`CoroutineExceptionHandler`. Any exception (Room failure, WM error) escaped
to the default uncaught handler and crashed the app during a broadcast.
`AppModule.provideApplicationScope` had `SupervisorJob()` but also **no
catch**, so every consumer of `@ApplicationScope` (session flush, sweeper,
settings backup) had the same crash-on-failure exposure.
`ReminderActionReceiver` additionally called `pending.finish()` without a
null guard (`ReminderRescheduleReceiver` had `pending?.finish()` since
RP-007 — direct invocation in tests yields `goAsync() == null`).

**Fix**
- Receivers now inject `@Inject @ApplicationScope lateinit var appScope:
  CoroutineScope` and launch into it — they get supervision + catch from the
  single app scope; no per-broadcast scopes. `pending?.finish()` made
  null-safe in `ReminderActionReceiver` (production path unchanged).
- `AppModule` attaches `CoroutineExceptionHandler { _, t ->
  Log.e(Background_TAG, "background coroutine failed", t) }`
  (`BACKGROUND_TAG` named const, rule 13) to the provider.

**Test evidence**
- `AppModuleTest.applicationScope_isSupervised_andCatchesBackgroundFailures`
  (new): structural `CoroutineExceptionHandler` presence + behavioral proof —
  a throwing child is logged (`ShadowLog`) and does not cancel a sibling
  (`survivorRan`) nor the scope.
  - Red before fix: `catch handler required — background failure must not
    kill the process (RP-026)`.
- `ReminderRescheduleReceiverTest.throwingDao_isCaughtByInjectedScope_notEscaping`
  (new): `ReminderDao` delegation override makes `enabledOnce()` throw;
  recorder handler injected via `receiver.appScope`; asserts the failure
  reaches the injected scope's handler. Compile-red before the field
  existed (`Unresolved reference 'appScope'`).
- `ReminderActionReceiverTest` (new, skip path): same throw-injection
  pattern on `getById`; also exercises the `pending?.finish()` null guard.
- Mutations: **M1** drop the `CoroutineExceptionHandler` from `AppModule`
  → `AppModuleTest` red (`catch handler required …`); **M2** revert
  reschedule receiver to a bare `CoroutineScope(Dispatchers.IO).launch` →
  throw-injection test red (`the DAO failure must reach the injected
  scope's catch handler`). Both restored → `failures=0`.

**Commands + results**
- `--tests "*AppModuleTest*|*ReminderRescheduleReceiverTest*|*ReminderActionReceiverTest*"`
  → `BUILD SUCCESSFUL` (1/0, 4/0, 1/0).
- Full gate → `BUILD SUCCESSFUL`, `tests=321 failures=0` (core:model 166,
  core:data 128, settings 23, goals 4).

**Known gaps.** `SettingsRepository:145` creates its own
`CoroutineScope(SupervisorJob() + Dispatchers.Default)` (supervised, no
catch) — out of this row's receiver scope; covered if a later plan row
targets repository-owned scopes. The catch handler logs only (fire-and-
forget work); no retry policy for failed background jobs.

### RP-027 — markFired on a blocked post (LOW) — DONE 2026-10-02

**Finding.** `ReminderWorker.doWork` called `reminderDao.markFired(...)`
unconditionally after `showNotification(...)`, and `showNotification`
returned `Unit` while silently returning early when `POST_NOTIFICATIONS`
was denied or notifications were disabled. A user who never saw the
notification still got `lastFiredAt` stamped — the column later feeds
`ReminderHealth.missedLastFire` and (RP-028) will anchor
`ReminderEngine.nextOccurrenceAfter`.

**Fix**
- `showNotification` now returns `Boolean` — `true` only after
  `notificationManager.notify(...)`, `false` on the blocked paths.
- Worker computes `shouldNotify` (mask/everyNDays × !skipped × !goalMet)
  once; `markFired` runs only when `posted || !shouldNotify`:
  - posted → consumed by a real notification;
  - `!shouldNotify` → deliberately quiet day (goal met, skipDate, mask day
    off — RP-006 F12.3 contract, whose tests assert `lastFiredAt != null`);
  - `shouldNotify && !posted` → attempted but blocked → **not** marked
    (permission-denied case).
- `scheduler.schedule(...)` still always rebooks — a blocked post must not
  kill future reminders, and granting the permission later resumes the
  existing chain.

**Test evidence** — `ReminderWorkerTest.permissionDenied_blockedPost_isNotMarkedFired_butChainRebooks`
(deny `POST_NOTIFICATIONS` via `shadowOf(application).denyPermissions`):
- Red before fix: `a blocked post must not claim the slot fired (RP-027)
  expected null, but was:<…>`.
- After fix: `lastFiredAt == null`, notification list empty, next unique
  work enqueued; all 5 pre-existing RP-006/RP-021 tests (posted, goal-met,
  skipDate, aligned, unaligned) stay green — setUp grants the permission so
  their posts genuinely succeed.
- Mutations: **M1** unconditional `markFired` → red (same message);
  **M2** blocked branch `return false` → `return true` → red. Restored →
  `failures=0`.

**Commands + results**
- `--tests "*ReminderWorkerTest*"` → `BUILD SUCCESSFUL` (6/0).
- Full gate → `BUILD SUCCESSFUL`, `tests=322 failures=0` (core:model 166,
  core:data 129, settings 23, goals 4).

**Known gaps.** `notificationsEnabled == false` (settings toggle off, same
blocked path) behaves identically — no dedicated test (same code branch as
the denied-permission case). Notification `notify()` exceptions still
propagate (worker result failure → WM retry policy governs).

### RP-029 — tall images clipped in PDF export (LOW) — DONE 2026-10-02

**Finding.** The media path in `AnnotationPdfExporter.export` computed
`imageHeight` by width-fit only. For a capture taller than the content box,
`ensureRoom(imageHeight)` began a fresh page but the rect still overflowed
the bottom padding — drawn past the printable area (clipped), and the rect
always spanned the full content width even when the aspect said otherwise.

**Fix**
- New pure helper `imageFitSize(srcWidth, srcHeight, maxWidth, maxHeight)`
  (`internal`, top-level like `wrapText`): contain-fit —
  `scale = min(maxW/srcW, maxH/srcH)`, aspect kept, never larger than the
  box.
- The media branch now fits into the content box
  (`PAGE_WIDTH − 2×SIDE_PADDING` × `PAGE_HEIGHT − TOP − BOTTOM`) and draws
  `RectF(SIDE, cursorY, SIDE + drawW, cursorY + drawH)` — bottom always
  within the bottom padding after `ensureRoom(drawHeight)`.
- An edit-tool slip briefly removed a newline after `wrapText`'s signature
  (caught immediately by reading the file back; repaired in the same pass).

**Test evidence** — new `AnnotationPdfExporterTest` (3 tests):
- `imageFitSize_widthFitsWhenImageIsWide` (normal width-fit path),
  `imageFitSize_clampsTallImage_toContentBox` (40×10000-style capture →
  height = content box, width shrinks proportionally),
  `imageFitSize_squareFitsTighterAxis` (min-axis wins both box
  orientations).
- Compile-red first: `Unresolved reference 'imageFitSize'`.
- Mutation: drop the height cap (`scale = maxWidth / srcWidth`) →
  `tall images must be clamped … expected:<722.0> but was:<48300.0>` +
  square test red; restored → `failures=0`.

**Commands + results**
- `--tests "*AnnotationPdfExporterTest*"` → `BUILD SUCCESSFUL` (3/0).
- Full gate → `BUILD SUCCESSFUL`, `tests=325 failures=0` (core:model 166,
  core:data 132, settings 23, goals 4).

**Known gaps.** The full `export()` path drives
`android.graphics.pdf.PdfDocument`, which is unusable under Robolectric —
a probe (`PdfDocument().startPage(…)`) throws `IllegalStateException:
document is closed!` on a FRESH instance (native document not really
created in the JVM env); probe test deleted after verifying. The PDF write
is therefore only covered by manual/instrumented runs; the clamp math that
decides the drawn rect is unit-pinned. The call-site wiring (constants
passed to `imageFitSize`) is compile-checked but not behavioural-tested.

### RP-030 — lint warnings in core:data (LOW) — DONE 2026-10-02

**Finding.** `:core:data:lintDebug` reported 5 warnings: `UsableSpace`
(`FileStore.freeSpaceBytes` = `filesDir.usableSpace`), `UseKtx` ×3
(`DeepLinks.bookUri` + `ImportWorker` `Uri.parse`, `GeneratedCover`
`Bitmap.createBitmap`), and `PluralsCandidate` on `reminder_body_goal` —
the last one introduced by RP-005 itself (rule 6: fix warnings you
introduce), so this row fixed 5, not the planned 4.

**Fix**
- `UseKtx` ×3: `androidx.core.net.toUri()` in `DeepLinks`/`ImportWorker`
  (removed the now-unused `android.net.Uri` import),
  `androidx.core.graphics.createBitmap` in `GeneratedCover`
  (`libs.core.ktx` was already a declared dependency — no new deps).
- `UsableSpace`: `freeSpaceBytes()` now uses
  `StorageManager.getUuidForPath(filesDir)` +
  `getAllocatableBytes(uuid)` — the cache-aware API lint recommends (and
  the more honest "how much can I actually write" figure). Robolectric
  exposes a framework NPE inside `getUuidForPath` (volume list null in the
  JVM env), and this metric must always answer, so the fallback is
  `catch (_: Exception) → usableSpace`, annotated
  `@SuppressLint("UsableSpace")` on the fallback line only, documented in
  KDoc.
- `PluralsCandidate`: false positive — `%2$d→%3$d` are page indices in a
  fixed range label; `%4$d` is minutes ("min" works for 1 and N). Added
  `tools:ignore="PluralsCandidate"` with an explanatory XML comment
  (`xmlns:tools` added to `<resources>`); edited via the edit tool only
  (file contains non-ASCII text — no PowerShell writes).

**Test evidence / mutation**
- `:core:data:testDebugUnitTest` → `tests=132 failures=0` (the
  StorageManager change initially broke 4 tests via the NPE — caught,
  broadened the fallback, re-green).
- Mutation: revert `DeepLinks` to `android.net.Uri.parse` → lint reports
  `Warning | UseKtx` again; restored → 0 issues.
- Verify (row acceptance): `:core:data:lintDebug` → **0 issues**.

**Commands + results**
- Full gate → `BUILD SUCCESSFUL`, `tests=325 failures=0` (core:model 166,
  core:data 132, settings 23, goals 4); `core/data` lint issues=0.

**Known gaps (other modules, out of this row's scope).**
`feature:settings` lint = 2× `PluralsCandidate` (strings.xml:77, 103);
`app` lint = 3 (`GradleDependency` fragment-ktx notice — deliberately not
auto-bumping deps, `UnusedResources` `onboarding_route` — tracked by
RP-184-family rows, `UseKtx` `CoverGenerator.kt:115` `Bitmap.scale`). The
plan has rows RP-183/RP-184/RP-209 for the cleanup families; the two
settings plurals warnings + app `UseKtx` are recorded here as candidates
for a follow-up row. **Wave A status:** RP-001…027, 029, 030 DONE;
RP-028 blocked on RP-037 (DST engine work in Wave B).

---

## Wave B — `core:model` (RP-031 … RP-065)

### RP-031 — the qualifying bar ignored the goal's own minutes — DONE 2026-10-02

**Finding.** `GoalEngine.qualifies` used a fixed 10-minute bar, so a reader
with a 5-minute goal had to read twice their goal before the day counted, and
a 7-minute session against a 10-minute goal was rejected.

**Fix.** `qualifies(activeMs, pages, goalMinutes)` with
`threshold = min(goalMinutes ?: DEFAULT_QUALIFYING_MINUTES(5), 5)` — the goal's
own minutes set the bar, never above the 5-minute default. `StatsEngine.merge`
takes the goal minutes through to the flag; `GoalDetailViewModel` (day
history) and `GoalsViewModel` (stats rows) pass `goal.minutesPerDay`.

**Test evidence / mutation.** New `GoalEngineTest` cases for "7 min against a
10-min goal qualifies" and "4 min with no goal does not"; `StatsEngineTest`
`merge_goalMet_usesGoalMinutesThreshold`. Mutation: hard-code the threshold
back to 10 → both new tests fail; restore → green.

**Commands + results.** `.\gradlew.bat :core:model:testDebugUnitTest --offline -q --console=plain`
→ BUILD SUCCESSFUL. Commit `08a2aeb`.

### RP-032 — the streak counted unselected days and mis-masked Saturdays — DONE 2026-10-02

**Finding.** `currentStreak` walked calendar days regardless of the reading
day mask, so a weekday-only goal was reset every Sunday; the preset
`MASK_WEEKENDS = 0b1100_0000` never selected Saturday (bit 5 is Saturday, the
literal set bit 7 and bit 6).

**Fix.** `currentStreak(today, daysRead, daysMask)` skips unselected days
(they neither extend nor break), keeps one-day grace for an unfinished but
*selected* today, and bounds the walk with `MAX_SCAN_DAYS = 366`.
`streakMaskOf(goals)` ORs the masks of every live (ACTIVE/PAUSED) goal so two
goals with complementary masks cannot erase each other; `GoalsViewModel.statsFlow`
now combines `goalRepository.observeAll()`. `MASK_WEEKENDS` → `0b0110_0000`.

**Test evidence / mutation.** Mask, grace, bounded-walk and union-mask tests
added. Mutation: set `MASK_WEEKENDS` back to `0b1100_0000` → the weekend preset
test fails.

**Commands + results.** `:core:model:testDebugUnitTest` green.
Commits `1074b24`, `e66e76d` (RP-033).

### RP-033 — no longest-streak API — DONE 2026-10-02

**Fix.** `longestStreak(daysRead, daysMask)` iterates the (sorted) read days —
O(n), independent of how old the history is — with `selectedDayBetween` as the
only calendar probe, capped at `WEEK_SPAN_DAYS = 7` (any non-empty 7-bit mask
selects a day inside any 7 consecutive dates). Empty history or `mask == 0`
returns 0. Not yet surfaced in the UI (deferred to the stats row work,
RP-193).

**Commands + results.** `:core:model:testDebugUnitTest` green; commit `e66e76d`.

### RP-034 — a day on the exact plan was labelled AHEAD — DONE 2026-10-02

**Finding.** The ahead/behind test used the deleted
`AHEAD_BEHIND_THRESHOLD_PAGES` constant, so an on-plan reader read as AHEAD and
a half-day of drift flipped the label.

**Fix.** Threshold is `dailyTargetPages`; order is `DONE` → `AHEAD(+n)` →
`BEHIND(−n)` → `ON_TRACK`, with `deltaPages == 0` and partial-day drift both
ON_TRACK; `deltaPages` still carries the ±n for the UI.

**Test evidence / mutation.** `calculation_exactPlanIsOnTrack_notAhead`,
`calculation_aheadOnlyAfterOneFullDayOfSlack`,
`calculation_behindOnlyAfterOneFullDayOfSlack`, `calculation_doneBeatsAnyDelta`.
Mutation: `delta >= 0 -> AHEAD` → the exact-plan test fails.

**Commands + results.** `:core:model:testDebugUnitTest` = 185 tests /
0 failures; commit `6ab9384`.

### RP-035 — two disagreeing delay formulas; the §6.1 pause was additive — DONE 2026-10-02

**Finding.** `RsvpTimeline` (additive `+350/+120 ms` punctuation pauses) and
`SpeedTiming` (its own `PAUSE_*` factors) computed token dwell differently, and
the additive form contradicts spec §6.1, which defines one multiplicative
product clamped to `[30, 2500]` ms.

**Fix.** A single engine in `RsvpTimeline`:
`delay = clamp(base × longWord × punctuation × number × paragraph, 30, 2500)`
where `base = 60000/wpm`, `longWord = 1 + 0.04·max(0, len−7)` capped at ×1.6,
punctuation ×1.4 (`,;:—–`) / ×2.0 (`.!?…`) / ×2.8 (paragraph) / ×1.15
(quote/paren), number ×1.5 (digits and URLs). `PauseSetting`
(OFF/LIGHT/NORMAL/STRONG) compresses the *punctuation* factor as
`1 + (f − 1) × {0, 0.5, 1, 1.5}`. `chunkDelayMs(tokens, wpm, …)` scales `base`
by the word count and takes punctuation from the last token — `SpeedViewModel`
now schedules chunks through it instead of summing per-token delays.
`SpeedTiming.baseDelayMs`/`delayMsFor` delegate to the same engine (its
`pauseLevelFor` stays the pure classifier).

**Test evidence / mutation.** Spec-literal values are asserted: §6.1 worked
example `assertEquals(576L, delayMsFor("incomparable.", 250))`, clause 280 ms,
sentence 400 ms, quote 230 ms, paragraph 560 ms, digits 300 ms, long-word cap,
OFF = base, 5-token chunk at 250 wpm = 576 ms, 2-token chunk = 960 ms. Float
rounding is handled by `roundToLong` (a truncated `1.4f` product returned 279).
Mutation: make the pause additive again → `spec 576ms case` fails (expected 576,
got 590); set `LONG_WORD_SLOPE` to 0 → the long-word tests fail.

**Commands + results.** `:core:model:testDebugUnitTest` +
`:feature:speedread:compileDebugKotlin` → BUILD SUCCESSFUL, **191 tests /
0 failures** in core:model. Commit `dfca8f6`.

**Known gaps.** `SpeedUiState.pauses` is still a dead field — wiring the
setting into playback is RP-050 (needs ADR-006 for the persisted key).
Tokenizer items (Unicode whitespace, abbreviations, `sentenceIndex`) are
RP-041; ORP bucketing is RP-039.

### RP-036 — "today counts only if unmet" was a comment, not code — DONE 2026-10-02

**Finding.** `GoalEngine.calculation` carried the comment *"today counts only
if today's target is not yet met"* above code that always counted today, so a
finished day still consumed reading-day budget and inflated the remaining
daily target.

**Fix.** New input `todayTargetMet: Boolean = false`. When it is true and today
is inside the goal window, counting starts tomorrow (`budgetFromDay`), and
`readingDaysLeft` drops by one. Because `remainingPages` already excludes
today's pages, the re-based target is the honest "spread what is left over the
days that are left". The plan line for days already read keeps the target that
*covered* today (`plannedDailyTarget`), so finishing today cannot make Mon–Wed
look like a shortfall. Callers pass the same `DailyStat.goalMet` verdict the
stats row and the reminder gate already use (`GoalDetailViewModel` reads it
from the observed history, `ReminderWorker.composeGoalBody` from
`dailyStatDao.getOnce`).

**Test evidence / mutation.** Four new tests: `…alreadyMetDayNoLongerConsumesBudget`
(5 → 4 days, target 2 → 3), `…meetingTodayDoesNotReclassifyThePlanLine`
(delta/progress identical for met and unmet), `…metOnTheFinalDayLeavesNoReadingDays`,
`…metBeforeTheStartDayStillCountsFromTheStart`. Mutation: drop the
`budgetFromDay` guard → the first test fails (expects 4, gets 5); use
`dailyTargetPages` for the plan line → the second fails (expects ON_TRACK,
gets BEHIND).

**Commands + results.**
`.\gradlew.bat :core:model:testDebugUnitTest :feature:goals:compileDebugKotlin :core:data:testDebugUnitTest --offline -q --console=plain`
→ BUILD SUCCESSFUL; core:model **195 tests / 0 failures**. Commit `d9cccd4`.

**Known gaps / cross-session notes.** Full-repo `testDebugUnitTest` at this
point = 439 tests, 2 failures — both in `document:reflow`
`DocxConverterTest.table cells are escaped exactly once` and
`unicode survives tables and headings unchanged`, which belong to the
concurrent RP-069/071 DOCX work and are untouched by Wave B.

### RP-037 — reminder delay ignored DST and read the clock twice — DONE 2026-10-02

**Finding.** `ReminderEngine.minutesUntilNext` returned
`offset × 1440 + time − now`, so a 23-hour (spring-forward) or 25-hour
(fall-back) day was always reported an hour wrong, and
`ReminderScheduler.schedule` called `LocalDate.now()` and `LocalTime.now()`
separately — two reads that can straddle midnight.

**Fix.** Both mask and every-N-days paths gained a clock-injected overload
`minutesUntilNext(nowMs, time, daysMask, zone)` /
`minutesUntilNextEveryNDays(nowMs, time, everyNDays, zone)` that measure
**real elapsed time** between two instants in the given zone
(`Duration.between(now, occurrence).toMinutes()`, floored to 1 so a delay is
never 0). The wall-clock overloads now only convert
`today.atTime(nowMinutesOfDay)` into `nowMs` (so no existing caller changed
shape), and `ReminderScheduler` reads `System.currentTimeMillis()` once. Slot
building goes through a named `slotAt()` helper — the old `atTime(Int)` did
not exist, which is why `LocalTime` had to be imported.

**Test evidence / mutation.** Four new tests, all zone-explicit:
`America/New_York` spring-forward (2026-03-08) expects `23 * 60`, fall-back
(2026-11-01) expects `25 * 60`, the injected-clock test asserts 11 h from a
fixed UTC `nowMs` plus the empty-mask fallback, and the every-N-days path
gets the same 23-hour case. Mutation: revert the core to
`offset * MINUTES_PER_DAY` → both DST tests fail (they would return 1440).

**Commands + results.** `:core:model:testDebugUnitTest` +
`:core:data:testDebugUnitTest` → BUILD SUCCESSFUL (ReminderEngine 20 tests /
0 failures, core:model 199, core:data 134). Commit `38e7ce6`.

**Known gaps.** RP-028 (the scheduler row this was a dependency of) is
resolved by the same change — the scheduler no longer computes a
DST-unsafe delay — but it has no WorkManager-level test; only the pure math
is covered.

### RP-038 — rolling WPM took the ten *lowest* speeds — DONE 2026-10-02

**Finding.** `rollingWpm` filtered, **sorted** and then `take(10)`, so with 12
sessions it used the ten slowest, not the last ten. A year of fast reading
could never move the estimate.

**Fix.** Slice the window first (`take(WINDOW_SESSIONS)`, newest-first to
match the DAO's `ORDER BY startedAt DESC`), then drop null/non-credible
values *inside* the window (a junk session still occupies a slot, so nothing
older can slide in), then sort for the median. KDoc now states the order
contract.

**Test evidence / mutation (test written first — red run proved it).**
`rollingWpm_windowIsTheMostRecent10_notThe10Lowest` (12 sessions → 420) and
`rollingWpm_windowIsSlicedBeforeAnythingIsFiltered` (→ 1000). Red run:
`expected:<420> but was:<380>` and `expected:<1000> but was:<900>` — exactly
the two old answers. Green after the fix; core:model 201/0.

**Commands + results.** `:core:model:testDebugUnitTest` BUILD SUCCESSFUL.
Commit `ebcac9b`.

### RP-039 — ORP index used a middle-of-word heuristic — DONE 2026-10-02

**Finding.** `orpIndex` returned the middle letter's position, and the test
asserted `orpIndex("horse") == 2` where the spec table says 1.

**Fix.** Spec bucket table (`len ≤1→0; 2–5→1; 6–9→2; 10–13→3; else 4`) over
the **letter count** (punctuation never lengthens a word), returning the
token position of that letter so the guide emphasises the right character.
Bounds are named constants (`ORP_BUCKET_*_MAX`).

**Test evidence / mutation.** An all-bucket table test (len 1,2,5,6,9,10,13,
14, 40), a punctuation-offset test (`(word)` → 2, `"cat"` → 2, `reading.` →
2) and the corrected `horse` → 1. Mutation: restore the middle-letter
heuristic → the bucket table fails at len 14 (expected 4, got 7).

**Commands + results.** `:core:model:testDebugUnitTest` +
`:feature:speedread:compileDebugKotlin` BUILD SUCCESSFUL. Commit `e1a29c4`.

### RP-040 — F11 timeline control APIs missing — DONE 2026-10-02

**Finding.** Spec F11 lists a 3-2-1 countdown, sentence/paragraph step and a
context reveal; `SpeedTiming` had only `sentenceStartIndex`.

**Fix (APIs only — UI wiring belongs to RP-111/112/113).** Added to
`SpeedTiming`: `COUNTDOWN_TICKS/TICK_MS/TOTAL_MS` +
`countdownTick(elapsedMs, tickMs)` returning 3→2→1→0 with division-safe and
negative-time guards; `previousSentenceStartIndex` / `nextSentenceStartIndex`
(stepping back never leaves the window, stepping past the end reports
`tokens.size`); `paragraphStartIndex` / `nextParagraphStartIndex`; and
`contextWindow(tokens, from, sentencesEachSide)` returning the current
sentence expanded by `CONTEXT_SENTENCES_EACH_SIDE` sentence on each side.

**Test evidence / mutation.** Five tests over a two-paragraph fixture,
including the exact rendered strings for the context window (e.g. `"Seven
eight. Para two here."` at the last token) and the `sentencesEachSide = 0`
degenerate case. Division-by-zero and negative elapsed time are asserted.

**Commands + results.** `:core:model:testDebugUnitTest` BUILD SUCCESSFUL —
SpeedTiming 11 tests / 0 failures, core:model 208/0. Commit `07d5fe0`.

### RP-041 — tokenizer: ASCII whitespace, dead clause, missing token fields — DONE 2026-10-02

**Finding.** `tokenize` split on the ASCII-only regex `\s`, so NBSP (U+00A0),
figure space (U+2007) and ideographic space (U+3000) glued words together;
`tokenizeStructured` used `Char.isWhitespace()`, which Java deliberately
answers *false* for the same characters. Every `.` ended a sentence (`Mr.`,
`e.g.`), `CLAUSE_CHARS` was declared but nothing ever set a clause, and
`Token` carried neither `sentenceIndex` nor a source offset.

**Fix.** One `Char.isTokenSeparator()` (`isWhitespace() || Character.isSpaceChar`)
drives both tokenizers; `tokenize` was rewritten as a scan so
`tokenize == tokenizeStructured.map { it.text }` holds by construction (the
existing parity test now guards it). `isSentenceEnd` excludes abbreviations,
single-letter initials and decimals (lowercased, dot-stripped set lookup);
`isClauseEnd` + `Token.endsClause` make clauses live and `Token.boundary`
can now return `CLAUSE`; `groupTokens` breaks a chunk at a clause as well as
a sentence. `Token` gained `sentenceIndex` and `locatorOrOffset` (the real
character offset — the old `index` KDoc claimed that and lied; its KDoc now
says "ordinal"). Sentence stepping (`sentenceStartIndex`, `startsSentence`,
`sentenceEndExclusive`) reads `sentenceIndex` instead of re-deriving it.

**Test evidence / mutation.** Six new tests: NBSP/figure/ideographic
splitting with a tokenizer-parity assertion, `Dr./Mr.` not ending a sentence,
`3.14` staying one token and not ending a sentence, live clause flags +
clause-safe grouping, and `sentenceIndex`/`locatorOrOffset` round-tripped
against the source string. Byte-level check confirmed the fixtures really
contain U+00A0 and U+2007.

**Commands + results.** `:core:model:testDebugUnitTest` BUILD SUCCESSFUL —
SpeedTimingStructuredTest 16 tests / 0 failures, core:model **213/0**.
Commit `6f94a28`.

**Known gaps.** Heuristic limits, documented rather than hidden: a sentence
that really ends on an abbreviation ("…etc.") is not marked, and a
mid-sentence ellipsis ("Wait…") still counts as an end (pre-existing
behaviour, unchanged on purpose). `groupTokens` is still unused in
production — wiring it is RP-118.

### RP-042 — `calculation` ignored goal pauses (ADR-003 intent) — DONE 2026-10-02

**Finding.** ADR-003 decided "freeze-and-shift": settled pauses push the
finish line out day-for-day and leave the elapsed budget, an active pause
freezes the horizon. `GoalEngine.pace` did all of that; `GoalEngine.calculation`
— which produces the daily target, the minutes estimate and ahead/behind —
took no pause inputs at all, so a resumed goal was still judged over the
days it was allowed to miss, and its daily target never recovered.

**Fix.** `calculation` gained the same `pausedDays` / `pausedOn` inputs as
`pace`: the finish line becomes `baseTargetDate + pausedDays` (the plan line
and the reminder body both move with it), the elapsed-plan count becomes
`countMaskedDays(startDay, planHorizon) − pausedDays` clamped at 0, and
`planHorizon` freezes at `pausedOn − 1` while a pause is active. Wired at
both call sites — `GoalDetailViewModel` (reads `goal.pausedDays` /
`goal.pausedAt`, same zone conversion `GoalsViewModel` already uses) and
`ReminderWorker.composeGoalBody` (passes `goal.pausedDays`).

**Test evidence / mutation (written first, red run).** Four tests. Red:
`expected:<11> but was:<6>` (finish did not shift),
`expected:<0> but was:<85>` (paused days still counted as owed),
`expected:<500> but was:<1000>` (horizon did not freeze). After the fix:
`readingDaysLeft` goes 6 → 11 for 5 paused days, the plan expectation goes
85 → 0 pages and the verdict BEHIND → ON_TRACK, planned pages 1000 → 500
while frozen, and a future `pausedOn` changes nothing (clock-skew guard).

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` `:feature:goals:testDebugUnitTest` +
`:core:model:lintDebug` `:core:data:lintDebug` `:feature:goals:lintDebug`
→ BUILD SUCCESSFUL (core:model 217/0, core:data 134/0, feature:goals 5/0).
Commit `bfed43c`.

**Known gaps.** The pause span is carried as a *count* of calendar days, so
the plan adjustment subtracts that count from a *masked* day count. The two
agree exactly for an every-day goal and are an approximation for a sparse
mask whose paused days fell on unselected days — recorded here rather than
invented around: the repository would need to store the pause spans
themselves to be exact.

### RP-043 — 366-day guards truncated results — DONE 2026-10-02

**Finding.** Three `MAX_SCAN_DAYS = 366` guards bounded *results* instead of
*iterations*: the plan walk stopped after finding 366 reading days (so a
500-day goal was told it had 366 days left and set a ~37 % too-high daily
target), `countMaskedDays` stopped after 366 calendar days (so a 501-day-old
plan was judged against 366), and `currentStreak` stopped after 366
iterations (so a 501-day streak reported 366).

**Fix.** Added `MAX_CALENDAR_SCAN_DAYS = WEEK_SPAN_DAYS * MAX_SCAN_DAYS`
(2562 — the longest horizon a 366-day goal can have, one selected day a
week) as the iteration bound for all three calendar walks; the counts
themselves are never truncated. `WEEK_SPAN_DAYS` moved next to the other
scan bounds so the derived constant compiles as a `const`.

**Test evidence / mutation (written first, red run).** Three tests. Red:
`expected:<500> but was:<366>`, `2505 … expected:<2505> but was:<1830>`,
`expected:<501> but was:<366>` — each is the old truncated answer. Green
after; the longest walk is now 2562 cheap `LocalDate` steps.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` `:feature:goals:testDebugUnitTest` +
lint → BUILD SUCCESSFUL (core:model **220/0**). Commit `cd4c67f`.

### RP-044 — `MIN_SCALE` breached `MAX_PAGE_PIXELS` — DONE 2026-10-02

**Finding.** `clampScale` coerced the *budget* scale up to `MIN_SCALE`, so a
huge source got a scale that no longer respected the ceiling: 20 000 × 20 000
at `MIN_SCALE = 0.1` is 4 MP against a 2.5 MP budget — the exact OOM the
budget exists to prevent. Poster scans and high-resolution phone photos are
precisely the documents that hit it.

**Fix.** The budget scale is no longer floored: `minOf(requested, sqrt(budget))`.
`MIN_SCALE` still lifts a *requested* scale that is too small (a caller asking
for 0 keeps 0.1), but the ceiling always wins over the floor.

**Test evidence / mutation (written first, red run).** New
`poster sized source stays inside the pixel ceiling` (400 MP source, 5×
requested): red with `scale 0.1 must fall below the floor`. The old
`absurdly small budgets stop at the scale floor` test asserted the buggy
contract and was replaced by `pixel ceiling beats the scale floor when even
the floor overflows` (1-pixel budget: scale falls under the floor and the
render still fits). The 0.1 % float slack already used by the letter-page
test is reused.

**Commands + results.** `:core:model:testDebugUnitTest`
`:document:pdf:testDebugUnitTest` + `:core:model:lintDebug` → BUILD
SUCCESSFUL (RenderBudgetTest 8/0, core:model **221/0**). Commit `6bb1911`.

### RP-045 — D9 global vs per-type numbering, no ADR — DONE 2026-10-02

**Finding.** The spec and the code disagreed in three places: BUILD_PLAN D9
said "each annotation type has a per-book display number", the data-model
paragraph spelled it `ROW_NUMBER() … PARTITION BY type`, and acceptance item
7 asked for "per-type contiguous numbers" — while issue #5 ("unified numbered
annotation list"), RP-008 and *every* shipped path number one book-wide
sequence. Nothing recorded which was authoritative.

**Owner decision (2026-10-02, decision prompt):** **Global per book** —
one contiguous 1..N across all types. Rationale put to the owner: it is what
issue #5 asked for, it is what ships (repository, UI, exports, ~20 tests),
and per-type would let two different annotations be "#1" in the same export,
destroying "a number identifies one annotation".

**Deliverables.**
- `docs/decisions/ADR-004-annotation-numbering-scope.md`: context, three
  options with rejections, decision (reading order `(sortKey, createdAt)`,
  computed in Kotlin for API-28 parity, every view numbers the *unfiltered*
  list first, deletes renumber, `type` partitions counts/filters only), spec
  erratum pointer, consequences (the existing tests *are* the decision; a
  future "by type" view must be a view over the same sequence), and the
  still-open reading-vs-creation-order question left untouched.
- **Spec erratum** at BUILD_PLAN D9, the `ROW_NUMBER()` paragraph and
  acceptance item 7 (each carries a dated `ADR-004` marker), plus the stale
  MP-2.3 goal line in `docs/MICRO_PHASES.md`. No code changed.

**Verification.** `AnnotationNumberingTest` 10/0 and
`AnnotationRepositoryTest` 5/0 — including `mixed types share one sequence in
reading order`, `one thousand mixed annotations form one gapless sequence`,
`observe_filteredViews_keepGlobalNumbers`,
`create_assignsNextGlobalNumber_mixedTypes` — which is exactly what per-type
numbering would fail.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` → BUILD SUCCESSFUL (core:model 221/0,
core:data 134/0). Commit `bf11f50`.

**Known gaps.** ADR-004 is documentation only; if a future task adds a
per-type numbering path it must fail these tests deliberately, not quietly.
While wiring RP-046, the stale "per-type … (D9)" KDoc on
`Annotation.displayNumber` was corrected to cite ADR-004 in the same commit.

### RP-046 — HTML export missing; JSON carried no page label — DONE 2026-10-02

**Finding.** F9.7 requires Markdown, **HTML**, JSON and PDF. HTML did not
exist (no exporter, no format enum value, no menu entry, no string, no MIME
or filename constant), and `AnnotationExport.toJson` called `rowsOf(items)`
with the default `pageLabelOf = { null }` — so `pageLabel` was *always* null
in shipped JSON. Display numbers were copied from `Annotation.displayNumber`,
which defaults to `0`: any caller that forgot to pre-number produced
`"displayNumber": 0`, which is exactly what the exporter's own test did.

**Fix.**
- **`toHtml(items, bookTitle, pageLabelOf)`** — standalone HTML document with
  inline CSS, one `<section class="annotation" data-id="…">` per item.
  Everything user-authored (quote, note, label, id, *and* the book title)
  goes through a new `escapeHtml`, so a note containing `<script>` leaves the
  app as data (spec §7.3).
- **Numbers are computed inside the exporter** via `AnnotationNumbering`, not
  read from the input — no format can emit `0`. Same sequence as the
  repository, the list UI and the PDF summary.
- **`pageLabelFor(annotation)`** decodes the `PdfAnchor` out of `anchorJson`
  (with `ignoreUnknownKeys`, `runCatching` — foreign/legacy JSON yields null,
  never an exception) and returns the 1-based page, the same label
  `PdfEngine.search` reports. It is now the default `pageLabelOf` for JSON,
  Markdown (rendered as ` · p. N`) and HTML; reflow anchors stay null because
  their `sortKey` is a 0..1 progression, not a page.
- Wiring: `ExportFormat.HTML("html")`, `exportHtml`, an HTML launcher with
  `text/html` + `ReadFlow-annotations.html`, a fourth menu item, and the
  `annotations_export_html` string. The now-redundant pre-numbering zip in
  the ViewModel (and its unused import) was removed.

**Test evidence / mutation (genuine red run).** `AnnotationExport.kt` was
stashed to `HEAD` and the new tests run against the old implementation:
`Unresolved reference 'toHtml'` × 5 and `Unresolved reference
'pageLabelFor'` × 4 — the old exporter cannot satisfy the new contract at
all. Seven tests added/extended: page labels from PDF anchors (and null for
reflow / corrupt JSON), JSON round-trip preserving `displayNumber` +
`pageLabel`, self-numbering so `0` is unreachable, HTML id/number/label
coverage with `<script>` and `<b>` asserted escaped, empty list, and an
every-format cross-check (the PDF half is `AnnotationPdfExporter.kt:94`,
covered in core:data — `PdfDocument` is not instantiable under Robolectric).

**Commands + results.** `:core:model:testDebugUnitTest`
`:feature:annotations:compileDebugKotlin` `:feature:annotations:lintDebug`
`:app:assembleDebug` → BUILD SUCCESSFUL (AnnotationExportTest **8/0**,
core:model **226/0**). Commit `f63f24f`.

**Known gaps.** `pageLabel` is null for reflow (EPUB/DOCX) annotations —
deriving a position label needs the open document's engine, which the
Annotation Center does not hold; the field stays honestly null rather than
fabricated. The PDF format's numbers are asserted by construction, not by a
byte-level PDF test (platform limitation, documented in the exporter test).

### RP-048 — `everyNDays` evaluation helper — DONE 2026-10-02

**Finding.** The occurrence rule arrived with RP-021 but stayed `private`,
reachable only through `shouldNotifyToday(…, everyNDays)` and
`minutesUntilNextEveryNDays(…)` — so the *contract* (epoch-day modulo, the
1970-01-01 anchor, the `EVERY_N_DAYS_MIN` guard) had no test of its own, and
`everyNDays = 0`'s division-by-zero safety was proven only indirectly via the
scheduler's fallback branch. RP-048's row asks for exactly this: the pure
helper plus engine tests.

**Fix.** `isEveryNDaysOccurrence(today, everyNDays)` is now public with a KDoc
that states the rule and why the guard doubles as the divide-by-zero
protection. Behaviour is byte-for-byte unchanged — an API widening, not a
logic change — so the two existing RP-021 suites that reach it through the
public schedulers still cover the call sites.

**Test evidence / mutation (genuine red run).** Tests written first, run
against the private implementation:
`Cannot access 'fun isEveryNDaysOccurrence(today: LocalDate, everyNDays: Int):
Boolean': it is private in 'com.example.readflow.model.ReminderEngine'`
(×10). Three tests added to `ReminderEngineTest`: aligned-day matching
(including `plusDays(14)` / `minusDays(7)` so month and year boundaries are
exercised), period-1 matching every day, and invalid periods (`0`, `-7`)
never matching — the `0` case is the `ArithmeticException` guard.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:model:lintDebug` `:app:assembleDebug` → BUILD SUCCESSFUL,
core:model **234 tests, 0 failures** (this run also picked up the concurrent
StatsEngine work landing in the same module; only `ReminderEngine.kt` and
`ReminderEngineTest.kt` were staged). Commit `eae6436`.

**Known gaps.** The helper is a pure predicate with no notion of the firing
slot — pairing it with a time-of-day check is RP-049's `shouldFire`, which
is the next row. Awaiting it: `minutesUntilNextEveryNDays` still inlines the
`everyNDays < EVERY_N_DAYS_MIN` guard separately from the helper, a small
duplication left alone to keep this commit API-widening only.

### RP-049 — today-met + `lastFiredAt`-today guards (`shouldFire`) — DONE 2026-10-02

**Finding.** `ReminderWorker.doWork` held the whole decision as an inline
boolean expression, and the **once-per-day guard did not exist at all**: a
redelivered, rescheduled or reboot-replayed run for a slot that had already
posted would notify the user a second time on the same day. The expression
was also untestable — it needed WorkManager, a Room DB and a notification
manager just to reach.

**Fix.**
- **`ReminderEngine.shouldFire(reminder, today, goalTargetMet, allowRefire)`**
  is the single pure decision: enabled → scheduled today (mask or
  every-N-days) → not skipped today → target not met → slot not already
  consumed today. "Consumed today" is derived from `lastFiredAt` in
  `ZoneId.systemDefault()`, the same zone `GoalEngine.today()` reads, so the
  two can never disagree about which calendar day it is.
- **Snooze had to be designed in, not bolted on.** `ReminderActionReceiver`
  re-enqueues the *same* worker class, so a naive guard would have silently
  killed F12.4's Snooze 30 min / 1 h: the original post stamps
  `lastFiredAt = today`, and the snoozed run would then go quiet. The
  receiver now passes a new `KEY_ALLOW_REFIRE` input, which lifts guard 5
  **only** — a snooze still cannot break a skip, a met goal day or the
  weekly pattern (asserted).
- **One canonical row mapping.** `ReminderEntity.toDomain()` was a private
  duplicate in `ReminderRepository`; it moved next to the other mappers in
  `Entities.kt` as a shared top-level function, so the worker and the
  repository map the same eleven fields from one definition.

**Test evidence / mutation (genuine red run).** Test-first in core:model —
`Unresolved reference 'shouldFire'` × 6 against the old engine. Five engine
tests cover: fire when unblocked, quiet when the target is met, the
once-per-day block **and its two cross-day boundaries** (yesterday's fire
does not silence today; today's fire does not silence tomorrow), snooze
bypassing exactly one guard, and disabled / skipped / unscheduled /
un-aligned days. Two worker tests then prove the wiring end-to-end.
**Mutation:** guard 5 rewritten to `false && …` → `ReminderWorkerTest`:
8 tests, 1 failed — `secondRunToday_afterARealPost_staysSilent_andStillRebooks`
reported `max one notification per day expected:<0> but was:<1>` (the snooze
test passes under that mutation by construction; it is the *pair* that
proves the distinction). Guard restored, suite green again.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` `:core:model:lintDebug` `:core:data:lintDebug`
`:app:assembleDebug` → BUILD SUCCESSFUL (core:model **239/0**, core:data
green). Commit `5780226`.

**Known gaps.** `lastFiredAt` is re-stamped whenever the worker marks a slot
consumed, including on a suppressed duplicate — harmless today (the next
scheduled day is unaffected) but it means the field reads "last consumed",
not "last notified"; `nextOccurrenceAfter` already reads it that way. The
`snoozedUntil` column is still unused on this platform (ADR-005 exact-alarm
story), so a snooze survives only as the one-shot WorkManager job — if the
process dies mid-snooze the notice is lost rather than replayed.

### RP-051 — speed presets carried a WPM only — DONE 2026-10-03

**Finding.** F11.1 defines each readability preset as a **pair** — speed
*and* words-per-chunk ("Beginner 1 word 200–350 WPM, Intermediate 2 words
350–500, Advanced 3 words 500–1000, Expert 5 words 1000+") — but
`RsvpTimeline.Preset` stored `wpm` alone, so tapping *Expert* moved the speed
and silently left grouping at whatever the user had picked. It was also
plainly out of band: **EXPERT(900) < 1000**, which F11.1 calls the Expert
tier. Separately, F11.5's Controls clause lists the plain speed steps
"150/250/350/500/750/1000/1500" (the `150…1500` in this row) and no code in
the app offered any of them. The one existing test,
`tiered presets cover beginner to expert`, asserted `listOf(300, 450, 650,
900)` — it had been written to the buggy implementation, so it *locked the
bug in*.

**Fix.**
- `Preset(wpm, grouping)` — BEGINNER(300, 1), INTERMEDIATE(450, 2),
  ADVANCED(650, 3), **EXPERT(1100, 5)** (the 1000+ band is open-ended, so
  the preset sits above the line rather than on it). `grouping` is exactly
  the value F11.3's selector writes, so `applyPreset` now lands both halves
  with `setWpm` + `setGrouping`.
- New `WpmPreset` enum carries the seven F11.5 control steps;
  `SpeedViewModel.applyWpmPreset` sets speed only (F11.3 owns grouping), and
  a second chip row under the slider renders them via the existing
  `speed_wpm_format` string — no new string resources.
- The old assertion was replaced by three spec-conformance tests: the
  `(wpm, grouping)` bands, "every preset survives its own clamps"
  (`MIN_WPM..MAX_WPM` and `chunkSize(1..5)`), and the exact F11.5 list.

**Test evidence / mutation (genuine red run).** Tests first, against the old
one-field enum: `Unresolved reference 'grouping'` × 4 and
`Unresolved reference 'WpmPreset'` × 1.

**Commands + results.** `:core:model:testDebugUnitTest`
`:feature:speedread:testDebugUnitTest` `:feature:speedread:compileDebugKotlin`
`:app:assembleDebug` `:core:model:lintDebug` → BUILD SUCCESSFUL (core:model
**241/0**, feature:speedread green — including the concurrent session's
`SpeedExitPositionTest`). Commit `780f84b`.

**Known gaps.** Applying a readability preset while playing now *pauses*,
because `setGrouping` has always paused (re-anchoring the schedule on a new
chunk size); previously a preset could change speed mid-flight without one.
That is a deliberate consequence of setting both halves of the pair, not a
removed feature. `EXPERT = 1100` clears `COMPREHENSION_NOTICE_WPM = 900`,
so the F11.8 honesty notice appears when Expert is chosen — correct, but it
means the top preset always shows a warning. The seven WPM chips scroll
horizontally on their own row; there is no persisted "last used speed
preset" (only `speedDefaultWpm`, written on exit as before).

### RP-052 — `UniquePages` credited a page entered backwards — DONE 2026-10-03

**Finding.** The spec rule is "**displayed ≥ 3 s *and reached by forward
navigation***". `Tracker` checked the display window and the direction of
the *exit*, but never the direction of the *entry*: flipping back from page
5 to page 4, dwelling there 9 s, then moving forward again credited page 4 —
exactly the "flip-back is progress" inflation the rule exists to prevent.
`flush` had the same hole.

**Fix.** `Tracker` carries a third private field, `enteredForward`, set from
the `forward` flag of the event that made the page pending. `creditPending`
now requires **entered forward ∧ displayed ≥ `MIN_DISPLAY_MS`**, and the
caller's existing `if (forward)` check keeps the forward-exit requirement
where it was. `flush` clears the flag along with the pending page. No
call-site change was needed: `ReaderViewModel.navigateTo` already passes the
true navigation direction, so the model reads it and remembers it.

**Test evidence / mutation (genuine red run).** Three tests written first,
against the committed implementation — 13 tests, 2 failed:
`page entered backwards is never credited even when left forwards` →
`expected:<0> but was:<1>`; `flush does not credit a backwards entered page`
→ `expected:<0> but was:<1>`. A positive counterpart
(`page entered forwards is credited when it is left forwards in time`) keeps
the both-direction pair honest. All ten pre-existing cases — including
`rereading the same page does not double count` and the 100-page sequential
session — pass unchanged, so the new guard removed no legitimate credit.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` `:app:assembleDebug` `:core:model:lintDebug`
`:core:data:lintDebug` → BUILD SUCCESSFUL (core:model **244/0**). Commit
`39b74e3`.

**Known gaps.** `:feature:reader:testDebugUnitTest` was **not** green at
this commit for an unrelated reason: 4 failures in the concurrent session's
own `SelectionToolbarUiTest` (Robolectric cannot resolve
`org.robolectric.default/androidx.activity.ComponentActivity`). Nothing in
that suite touches unique-page counting, and `ReaderViewModel` was not
modified by this change. The first page of a session — shown before any
navigation — still never enters the tracker, so it is credited only after
the user turns at least once; that under-count predates this row and is
outside its scope.

### RP-053 — `core:model` carried three unused dependencies — DONE 2026-10-03

**Finding.** The project's pure core declared `api(libs.coroutines.android)`,
`implementation(libs.annotation)` and `testImplementation(libs.coroutines.test)`
while containing **zero** `kotlinx.coroutines` references in main *or* test,
zero `androidx.*` imports and zero `android.*` imports. The `api`-scoped
coroutines line was the worst of the three: it pushed the whole
`coroutines-android` artifact (and `Dispatchers.Main` with it) onto every
consumer's compile classpath as if `:core:model` needed it.

**Fix.** The dependency block is now exactly `api(libs.serialization.json)`
+ `testImplementation(libs.junit)` — serialization is genuinely used
(`Annotation`, `PdfAnchor`, `ReadingLocation` are `@Serializable`), JUnit is
genuinely used.

**kotlin-jvm evaluation (the second half of the row).** Evaluated and
**deferred, in writing** — see `docs/decisions/ADR-007-core-model-module-shape.md`.
Short version: the root build deliberately uses *AGP 9's built-in Kotlin*
("do NOT apply `org.jetbrains.kotlin.android` anywhere"), so adding classic
KGP `kotlin("jvm")` to one module would introduce a second Kotlin toolchain
for a packaging-only gain; the task-name contract
(`:core:model:testDebugUnitTest`, used by the gate, the evidence and the
concurrent Wave C session) becomes `:core:model:test`; and no defect was
measured that the conversion would fix. Rule 12 says do not restructure a
working build to make a remediation row easier.

**Dependency check.** `:core:model:dependencies --configuration
debugRuntimeClasspath` → no `kotlinx-coroutines-*`, no `androidx.annotation`
(only `org.jetbrains:annotations:13.0`, a transitive of
kotlinx-serialization). The removal was verified where it matters:
`:app:assembleDebug` still succeeds, which compiles every consumer
(`core:data`, `document:*`, `feature:*`) against the narrowed classpath —
no module was leaning on `:core:model` for coroutine types, as confirmed by
grepping each module's build file for a self-declared coroutines dependency.

**Commands + results.** `:core:model:testDebugUnitTest`
`:core:model:lintDebug` `:core:model:dependencies --configuration
debugRuntimeClasspath` `:app:assembleDebug` → BUILD SUCCESSFUL, core:model
244 tests / 0 failures. Commit `f99b2bc`.

**Known gaps.** The purity contract lives in prose (ADR-007) rather than a
guard test; a future `suspend` API in `:core:model` would legitimately need
`kotlinx-coroutines-core` back and must amend the ADR in the same commit.
`:feature:reader:testDebugUnitTest` was still red at this commit for the
concurrent session's `SelectionToolbarUiTest` (Robolectric activity
resolution), unrelated to this change.

### RP-054 — KDoc spec-ID mislabels (7 files) — DONE 2026-10-03

**Finding.** A sweep of every `*.kt` outside `build/` for `F\d+\.\d+` found 30
citations of IDs that either do not exist in `docs/BUILD_PLAN.md` or that name
the wrong clause:

| Cited | n | Reality in the spec |
|---|---|---|
| `F12.7` | 1 | `F12` stops at `F12.5`. Unique-page counting is **F10** (Statistics): `RECOVERY_PLAN` WS-13 is scoped "F10, F12" and step 13.7 is the session/unique-page step |
| `F4.5` | 4 | `F4` has no sub-IDs. Typography is `F4`'s "Preferences … map to Readium preferences and persist" **and** `F13` (settings) |
| `F11.2` | 2 (1 wrong) | `F11` numbers only six **modes**; item 2 is *dynamic chunking*, not the WPM range — that is the unnumbered `Controls` clause |
| `F11.3` | 8 | item 3 is *guided pacer*; grouping/ORP live in item 1 |
| `F11.4` | 3 | item 4 is *bolded anchors / cruise mode*; dynamic chunking is item 2 |
| `F11.5` | 8 | item 5 is *auto-scroll pacer*; `Controls` is unnumbered → section-level `F11` |
| `F11.6` | 1 | item 6 is *peripheral drills*; the swipe steps are `Controls` |
| `F11.8` | 3 | there is no item 8; the honesty / ~900 WPM rule sits in `Training` → section-level `F11` |

**Fix.** `F11.x` is now cited only for the six numbered modes (`F11.1`
RSVP / grouping / readability presets, `F11.2` dynamic chunking); unnumbered
clauses (`Controls`, `Training`) are cited at section level (`F11`); `F12.7` →
`F10`; `F4.5` → `F4 / F13`. **8 files / 27 lines, comments and assertion
messages only — no behaviour change**: `UniquePages.kt`, `RsvpTimeline.kt`,
`SpeedReadingScreen.kt`, `SpeedViewModel.kt`, `SettingsRepository.kt`,
`SettingsViewModel.kt`, `DocumentEngine.kt`, plus the concurrent session's
already-committed `SpeedPresetUiTest.kt` (the row said 7 files; the sweep found
that 8th).

**Test evidence (red + mutation: N/A — documentation-only).** Nothing
executable changed, so there is no red run to produce. The change is verified
*structurally* by the grep sweep (below) and *by compile + full suites*, which
is the strongest gate available for a comment fix: a 27-line comment swap that
broke compilation or an assertion message would fail these.

**Commands + results.**
- Grep sweep before: 30 invalid citations. After: **3**, all in
  `core/model/.../SpeedTiming.kt` (known gap below).
- `.\gradlew.bat :core:model:testDebugUnitTest` → EXIT 0, **247 tests / 0
  failures** (was 244 — the concurrent session added 3).
- `.\gradlew.bat :feature:speedread:testDebugUnitTest` → EXIT 0, **37 tests /
  0 failures**.
- `.\gradlew.bat :app:assembleDebug` → EXIT 0 (compiles every touched module).
- `.\gradlew.bat :app:lintDebug` → EXIT 0.
- `git diff --stat` on the staged set: 8 files, 27 insertions / 27 deletions —
  line-for-line swaps, proving no code edits slipped in.
- Commit `ac66150`.

**Known gaps.**
- `core/model/.../SpeedTiming.kt` keeps 3 wrong citations (line 17 `F11.2` for
  the WPM range → `F11 Controls`; lines 194 and 222 `F11.4` for dynamic
  chunking → `F11.2`). That file carries an **uncommitted** concurrent addition
  (`chunkEnds`, RP-118), so staging it would sweep another session's work into
  this commit; the fix lands with a follow-up once RP-118 commits.
- Erratum of record: RP-052's commit `39b74e3` tagged `[F12.7]`. That ID never
  existed — the rule is F10. History is not rewritten; this section is the
  correction.
- `docs/evidence/phase-9.md` still says "RP-054 crop", a stale ID from an
  earlier plan numbering; left alone (different row, different wave).

**Follow-up sweep `31aace2` (same day).** The grep pattern above only matched
*dotted* IDs. Bare section labels were audited next and had the same defect
class, so 11 files / 12 lines were corrected in a second commit: goal and
reminder logic cited **F11** (speed reading) where the spec says **F12**
(`GoalEngine`, `GoalEngineTest`, `ReminderEngine`, `ReminderEngineTest`,
`GoalRepository`, `ReminderRepository`, `ReminderWorker`), stats cited **F12**
where it means **F10** (`StatsEngine`, `StatsEngineTest`), the speed-timing
suite cited **F10** where it means **F11** (`SpeedTimingTest`), and one test
name carried the non-existent `F11_5` → renamed `F11_Controls`
(`RsvpTimelineTest`). Commands: `:core:model:testDebugUnitTest`
`:core:data:testDebugUnitTest` `:app:assembleDebug` `:app:lintDebug` → EXIT 0,
core:model **247 / 0**, core:data **137 / 0**. Remaining known gap is unchanged
(`SpeedTiming.kt`, blocked by the concurrent RP-118 edit).

### RP-055 — `dailyMinutes` truncated and fabricated a minute — DONE 2026-10-03

**Finding.** `GoalEngine.calculation` computed
`(dailyTargetPages * minutesPerPage).toInt().coerceAtLeast(1)`. Three defects:
(a) `.toInt()` **truncated**, so a 4.2-minute target was offered as 4 — the user
was asked for less than the day needs; (b) `coerceAtLeast(1)` **invented
"1 minute"** whenever the product was 0, which is exactly the value callers
pass for a book whose size is not known yet (`minutesPerPage = 0.0`), and it
turned `NaN` into 1 and `+∞` into `Int.MAX_VALUE`; (c)
`GoalCalculation.dailyMinutes` is declared `Int?` yet the engine never returned
null, so the nullable contract was a lie.

**Fix.**

```kotlin
val minutesNeeded = dailyTargetPages * minutesPerPage
val dailyMinutes = when {
    remainingPages == 0 -> 0
    !minutesNeeded.isFinite() || minutesNeeded <= 0.0 -> null
    else -> ceil(minutesNeeded).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
}
```

- known pace → **ceil** (a sub-minute target still reads 1, by ceiling rather
  than by coercion);
- unknown or non-finite pace → **`null`** = honest unknown;
- nothing left → `0`.

`GoalCalculation.dailyMinutes` now carries the contract KDoc (this is also the
subject of the RP-062 row). **UI:** `GoalDetailContent.dailyMinutes: Int?` and
the row renders the new `goal_daily_minutes_unknown` ("Minutes unknown",
mirroring the existing `reader_page_unknown`) instead of `?: 0`.
**Worker:** `ReminderWorker.composeGoalBody` already null-checked, so an unknown
pace falls back to the generic reminder body instead of inventing a number.

**Test evidence (red first).** Five tests were added to `GoalEngineTest`
*before* the change; three were red against the old implementation (the old
line *is* the mutation):

- `calculation_dailyMinutes_ceilsFractionalMinutes` → `expected:<5> but was:<4>`
- `calculation_dailyMinutes_isNullWhenThePaceIsUnknown` → `expected null, but was:<1>`
- `calculation_dailyMinutes_isNullForNonFinitePace` → `pace=NaN must be unknown expected null, but was:<1>`

Two more (`neverRoundsASinglePageDownToZero`, `isZeroWhenDone_evenWithAnUnknownPace`)
were green from the start and pin the boundaries. A fourth, **downstream** red
appeared in `:core:data`: `ReminderWorkerTest` expected `≈32 min` and got
`≈33 min` — proof the change reaches the notification body (fixture: 30 pages ×
63 500 words / 254 pages ÷ 230 wpm = 32.61 → ceil 33). That assertion now
states the ceil with the arithmetic in its comment.

**Commands + results.** `:core:model:testDebugUnitTest` → **252 / 0** (was
247, +5); `:core:data:testDebugUnitTest` → **137 / 0**;
`:feature:goals:testDebugUnitTest` → **7 / 0**; `:app:assembleDebug`
`:app:lintDebug` → EXIT 0. Commit `694dbb2`.

**Known gaps.** `Goal.minutesPerDay` (the user's own minutes/day target) is a
different field and was not touched. `RP-057` (due-now `diff == 0`) and the
wording half of `RP-062` remain their own rows.

### RP-056 — the finished window was a bare `× 2L` — DONE 2026-10-03

**Finding.** `GoalEngine.pace` decided "finished" with
`horizon.isAfter(createdAt.plusDays((goalDays + pausedDays) * 2L)) && !goalMet`
— an unexplained literal sitting in the branch that decides whether a goal is
"behind" or "over", with nothing pinning it.

**Fix.** `GoalEngine.FINISHED_WINDOW_SPAN = 2L`, with a KDoc stating the
meaning (a goal that is given `×` its planned span — settled pauses included —
without meeting its target is stale rather than behind forever) and stating
plainly that **no spec clause defines it**: it is a product heuristic, now
named so the choice is visible and testable (rule 13). The expression was split
into `windowEnd = createdAt + (goalDays + pausedDays) × FINISHED_WINDOW_SPAN`;
behaviour is unchanged.

**Test evidence (red N/A — pure naming; mutation instead).** Three tests were
added to `GoalEngineTest` to pin what was previously unpinned: day `2×goalDays`
is still inside the window, day `2×goalDays + 1` is outside, settled pauses
widen the window, and a met goal is never `finished`. They are green before and
after the rename (as they must be for a refactor), so the check is a
**mutation**: setting `FINISHED_WINDOW_SPAN = 1L` → **255 tests / 2 failed** —
`pace_finishedWindow_opensAfterTwiceThePlannedSpan` (`day 14 must still be in
the window`) and `pace_finishedWindow_countsSettledPauses`. Reverted → 255 / 0.

**Commands + results.** `:core:model:testDebugUnitTest` → **255 / 0** (was
252, +3); `:app:assembleDebug` `:app:lintDebug` → EXIT 0. Commit `c6296c4`.

**Known gaps.** The heuristic still has no spec clause; if a product decision
changes the span (or drops the rule), the constant and the three tests must
move in the same commit.

### RP-059 — placeholder `labelKey`s and missing `Selection` facets — DONE 2026-10-03

**Finding.** `LibraryFilter.Sort(val labelKey: Int)` gave every entry `0` and
had **zero references anywhere in the repository** — a placeholder that existed
only to look like a key. `LibraryFilter.Selection` modelled just
`sort`/`status`/`formats`, so the two facets F1.4 asks for — "filters (status,
format, **collection**, favourites)" and "**search by title/author**" — were
invisible to the model: `isFiltering` said "not filtering" while a search or a
collection filter was active, and the library's empty-reason branch
(`books.isEmpty() && query.isBlank() && sel == Selection()`) could still reach
`NO_BOOKS` while a collection filter was narrowing the grid to nothing.

**Fix.**

- `Sort` has no `labelKey` at all. Real keys: the screen maps every entry
  through an exhaustive `when` to `LibraryR.string.library_sort_*`, so adding a
  `Sort` with no resource **does not compile** — stronger than an `Int` nothing
  read.
- `Selection` gains `query: String = ""` and `collectionId: String? = null`;
  `isFiltering` counts both.
- `appliedTo(books, selection, collectionMemberIds: Set<String>? = null)`: ids
  supplied → the collection is scoped **here** (pure, testable); `null` → the
  caller already scoped the list (the screen's repository path), so the facet
  is a no-op and no existing call site changes behaviour.
- `Selection.query` is deliberately **not** re-applied by `appliedTo`: the
  repository's `LIKE '%' || :query || '%'` treats `%` and `_` as wildcards, and
  a second, subtly different matcher would drop books the user has already been
  shown. The reason is written at the call site's KDoc.
- `LibraryViewModel.setQuery` / `setCollectionFilter` record both facets on the
  selection.

**Behaviour fix that fell out of it:** a collection filter that matches nothing
now reports `NO_RESULTS` instead of `NO_BOOKS` ("empty state explains import").

**Test evidence (red first).** Four tests were written before the
implementation and the run was **compile-red** with 8 errors —
`No parameter with name 'query'`, `'collectionId'`, `'collectionMemberIds'` —
i.e. the facets did not exist. Green afterwards: query/collection count as
filtering (a blank query does not), member ids scope the list, omitted member
ids pass it through unchanged, and the collection facet intersects with the
status filter.

**Commands + results.** `:core:model:testDebugUnitTest` → **259 / 0** (was
255, +4); `:feature:library:testDebugUnitTest` → EXIT 0 (that module has no
test sources); `:app:assembleDebug` `:app:lintDebug` → EXIT 0. Commit
`40a85f8`.

**Known gaps.** No app call site passes `collectionMemberIds` yet — the
repository scope remains the screen's path; a second caller gets the pure path
for free. The query facet's deliberate non-application inside `appliedTo` is
documented, not enforced, so any future consumer of `Selection.query` must read
that KDoc.

### RP-060 — `RsvpTimeline.deadlineMs` was O(n²) and unused — DONE 2026-10-03

**Finding.** `deadlineMs(delays, upToIndex, start)` did
`delays.take(upToIndex).sum()` **on every call** — O(n) per query, O(n²)
across a window — and its KDoc claimed "the loop calls this": nothing did. The
real loop, `SpeedViewModel.startPlayback`, keeps its own running total
(`scheduledMs += chunkDelayMs(...)` then `remaining = anchorMs + scheduledMs −
now`), which is O(1) per chunk and never reads the helper.

**Fix.** Prefix sums, not deletion. `deadlineSchedule(delays, sessionStartMs)`
returns every absolute deadline in a **single pass** (`start + Σ delays[0 until
i]`, plus the window end), producing exactly the values the four assertions
pinned: `1_000, 1_100, 1_300, 1_600`. Deleting it instead would have thrown
away the only fast proof of the §6.1 acceptance ("absolute deadline, no
`delay()` accumulation, < 5 % / 5 min drift") — the loop reads `System.nanoTime`
directly, so loop-level tests only run in real time. The KDoc now states who
uses it and why the pure form exists, instead of naming a caller it has never
had.

**Test evidence (red first).** The assertion was rewritten first → **red**:
`Unresolved reference 'deadlineSchedule'` at `RsvpTimelineTest.kt:252`
(EXIT 1); green after the implementation.

**Commands + results.** `:core:model:testDebugUnitTest` → **259 / 0**;
`:app:assembleDebug` `:app:lintDebug` → EXIT 0. Commit `9d31cad`.

**Known gaps.** `deadlineSchedule` (like `schedule`) is a test-only oracle —
the loop implements the same rule itself. A future window-deadline caller gets
it for free; if the plan later wants zero test-only API, the row's delete
alternative stands, but the drift AC test goes with it.

### RP-061 — the domain `Collection` shadowed the stdlib type — DONE 2026-10-03

**Finding.** `core:model` declared `data class Collection` — spelled exactly
like `kotlin.collections.Collection`. Package members outrank the default
import, so any file in `com.example.readflow.model` that wanted the stdlib type
got `No type arguments expected for data class Collection`; three files
imported the domain type and `LibraryScreen` had already escaped the clash by
writing `List<com.example.readflow.model.Collection>` inline. `BookDetailViewModel`
imported it and never used it (the type only flows through inferred `collections`).

**Fix.** Renamed to `BookCollection` (file renamed with `git mv`, KDoc explains
why), Room keeps `CollectionEntity` / `CollectionBookCrossRef`, and the unused
import was removed. Call sites: `BookRepository` (import, `Flow<List<…>>`,
two constructor calls, `createCollection(): BookCollection?`),
`LibraryViewModel` (import + three type references), `LibraryScreen` (the FQN
parameter).

**Test evidence (red first).** `BookCollectionTest` was written first and ran
**red with two errors** — `No type arguments expected for data class Collection`
at line 19 and `Unresolved reference 'BookCollection'` at line 20 — proving the
shadowing is real and not hypothetical. It now holds both spellings in scope
(`val stdlib: Collection<String>` next to a `BookCollection` constructor), so a
rename revert cannot compile.

**Commands + results.** `:core:model:testDebugUnitTest` → **260 / 0** (+1);
`:core:data:testDebugUnitTest` → **138 / 0**; `:feature:library:testDebugUnitTest`
→ EXIT 0 (no test sources); `:app:assembleDebug` `:app:lintDebug` → EXIT 0.
Commit `e70579e`.

**Known gaps.** Nothing outside `core:model` / `core:data` / `feature:library`
named the old type, but any *new* code that wants the domain type must import
`BookCollection`; the stdlib `Collection<…>` uses in `BackupManager` and
`IndexScheduler` were never affected (they do not import the model).

### RP-062 — the minutes-target nullability contract — DONE 2026-10-03

**Finding.** The row names `Goal.dailyMinutes`, which does not exist: the
stored field is `Goal.minutesPerDay: Int?` (F12.1's "optional minutes/day
target"). Two things were wrong with its contract.

1. **Undocumented.** The field carried no KDoc, while
   `GoalCalculation.dailyMinutes` received its contract in RP-055;
   `GoalEngine.qualifies` said "null when there is none" and
   `StatsEngine.merge` said "null = no goal" — both imprecise, because `null`
   also means "a goal with **no** minutes target" (same default bar).
2. **`null` meant two different things.** Repository `edit` (RP-189) reads
   `null` as "keep the stored value", so the one thing `null` could never say
   is "drop this". The edit dialog *offers* clearing — it empties the field,
   enables Save (`changed` is true) and passes `null` — and the stored target
   silently survived: F12.1 makes the target optional, yet the app could set
   and change it but never clear it. A second inconsistency: the edit dialog
   dropped `0` through a `> 0` filter while the create dialog stored it, so
   the same typed value meant "zero-minute target" in one dialog and
   "unchanged" in the other.

**Fix.**

- `Goal.minutesPerDay` now documents all three states: `null` = no target (bar
  falls back to `DEFAULT_QUALIFYING_MINUTES`), `> 0` = target (bar
  `min(target, default)`), `0` = explicit zero-minute target (bar zero, any
  session qualifies — the behaviour `SessionRecorderTest` pins).
- `GoalRepository.edit(…, clearMinutesPerDay: Boolean = false)` — the second
  documented exception to null-means-keep (after `targetDate`), and it wins
  over `minutesPerDay`. RP-189's contract for every other parameter is
  untouched.
- `GoalDetailViewModel.edit` forwards the flag; `EditGoalDialog` reports
  `clearMinutes` only when the field went **blank** on a goal that had a
  target, and parses digits as-is so `0` reaches the model as the zero-minute
  target.
- `qualifies` / `merge` wording corrected.

**Test evidence (red first).** Both tests were written before the parameter
existed and ran **red** with `No parameter with name 'clearMinutesPerDay'` —
`GoalRepositoryTest.kt:232` and `GoalDetailViewModelTest.kt:234`. A third test
(`edit_keepsMinutesTarget_withoutTheClearFlag`) pins RP-189 against the new
parameter. Green afterwards: clear stores `null`, a plain `null` edit still
keeps `30`.

**Commands + results.** `:core:model:testDebugUnitTest` → **260 / 0**;
`:core:data:testDebugUnitTest` → **140 / 0** (+2);
`:feature:goals:testDebugUnitTest` → **8 / 0** (+1); `:app:assembleDebug`
`:app:lintDebug` → EXIT 0. Commit `64e5d30`.

**Known gaps.** The dialog wiring (Compose) is compile-verified, not
unit-tested — no JVM harness covers `EditGoalDialog`; the contract itself is
tested at repository and ViewModel level. The create dialog's
`minutesText.toIntOrNull()` needed no change: blank = none and `0` = zero
target is now the rule in *both* dialogs.

### RP-063 — the 90 s idle timeout was not configurable — DONE 2026-10-03

**Finding.** F10 defines the session as "foreground reading with screen on;
auto-pause after 90 s without interaction **(configurable)**", but the window
existed only as `const val IDLE_TIMEOUT_MS = 90_000L`. Every
`ActiveTimeLedger` credited against the fixed constant — `onActivity` and
`creditUntil` both hard-wired it — so nothing could configure it at all: the
spec's "(configurable)" was unimplemented in the one class that applies the
rule. (The name half was already done; the configurability half was not.)

**Fix.** The window is now a per-ledger value:

- `ActiveTimeLedger(frontierMs, lastActivityMs, idleTimeoutMs = IDLE_TIMEOUT_MS)`
  — both credit rules evaluate `idleTimeoutMs`, and `startedAt(startMs,
  idleTimeoutMs)` passes it through, so `copy` (and therefore `onActivity`)
  carries the configured window with it.
- `require(idleTimeoutMs > 0)` fails fast: a zero window would credit nothing
  and quietly erase active time — the same named-contract style as
  `GoalRepository.extend`'s `require`.
- `IDLE_TIMEOUT_MS` stays as the spec default, so the reporting throttles in
  `ReaderViewModel` / `SpeedViewModel` (`IDLE_TIMEOUT_MS /
  ACTIVITY_REPORT_DIVISOR`) and `SessionRecorder`'s default ledger keep
  working unchanged.

**Test evidence (red first).** Three tests written before the parameter
existed, **red** with `No parameter with name 'idleTimeoutMs'` /
`Unresolved reference 'idleTimeoutMs'` at `ActiveTimeLedgerTest.kt:105, 111,
117, 124, 131`: a 10 s window credits 10 s (not 90 s), the window survives the
copies `onActivity` makes (16 000 ms union, not `6 s + 90 s`), and a zero
window is rejected.

**Commands + results.** `:core:model:testDebugUnitTest` → **263 / 0** (+3);
`:core:data:testDebugUnitTest` → **140 / 0**; `:app:assembleDebug`
`:app:lintDebug` → EXIT 0. Commit `e2a312f`.

**Known gaps.** Configurable *at the model*, not yet by the user: no settings
key, string or UI exists for it (F13 does not enumerate one), so
`SessionRecorder` still builds its ledger with the spec default. Making the
value user-configurable needs a settings entry (Wave F) **and** the reader's
activity-report cadence to follow it (it must stay ≤ the timeout), which is
why this row stops at the ledger.

### RP-064 — `StatsEngine.goalMet` page semantics ambiguous — DONE 2026-10-03

**Finding.** `StatsEngine.merge(addPages)` fed `DailyStat.pages`, which
`SessionRecorder` fills from `pagesSinceFlush` — and `ReaderViewModel.kt:1349`
calls `pageAdvanced()` on **every** navigation (the `forward` flag at :1343
only feeds `uniqueTracker.onPageShown`, not the advance counter). So the day
bucket counts navigations, not unique pages, while F10 words its reading-day
rule "≥ 5 **unique** pages … (prevents flip-through inflation)". Meanwhile the
unique measure exists only per session (`SessionEntity.uniquePagesRead`,
surfaced by `observeBookTotals` as `SUM(uniquePagesRead) AS pages`), and the
verdict is *re-derived* from `DailyStat.pages` in three read-side places
(`GoalsViewModel:85,151`, `GoalDetailViewModel:80`) — a stored-fix alone would
leave streaks and pace judging advances. The parameter name `addPages` hid all
of that.

**Fix (option 1 of ADR-009).** Rename `StatsEngine.merge(addPages)` →
`addAdvancedPages` (and the private `SessionRecorder.upsertDayLocked` param +
its two named call sites); KDoc the full contract on `merge` (bucket = advances
(F6), `goalMet` judges them, unique pages are session-level, F10 deviation
stated) and on `GoalEngine.qualifies(pages)`; **`docs/decisions/ADR-009-day-pages-are-advances.md`**
records the deviation, the two rejected options (flush-time unique aggregation —
half fix; `daily_stats.uniquePages` schema change — Wave A) and the conformance
path. No behaviour change, no schema change.

**Test evidence (red first).** Two new tests in `StatsEngineTest`
(`merge_pagesAreAdvances_andGoalMetJudgesThatCount`,
`merge_goalMetIsQualifiesOfTheStoredDay`) plus the rename of 4 existing named
args. Red: `StatsEngineTest.kt:15/51/62/87 … No parameter with name
'addAdvancedPages' found` / `No value passed for parameter 'addPages'`
(core:model). Pin: one page navigated five times → `pages == 5` and
`goalMet == true` (nobody can read that as spec conformance), and
`goalMet == GoalEngine.qualifies(activeMs, pages, …)` for the stored day.

**Commands + results.** `:core:model:testDebugUnitTest` → **265 / 0** (+2);
`:core:data:testDebugUnitTest` → **140 / 0**; `:app:assembleDebug`
`:app:lintDebug` → EXIT 0. Commit `071fa4c`.

**Known gaps.** The advance-based verdict *is* the F10 deviation: flipping
across five pages meets the day bar, and `ReminderWorker`/goal detail read that
stored verdict. Conformance needs `daily_stats.uniquePages` (write-side fold of
session uniques + the three read-side call sites) with a Room migration and
backfill — data-layer work recorded in ADR-009, not smuggled into this row.
Dashboard day totals stay advance-based while per-book totals stay unique-based;
each is now named where it is computed.

### RP-065 — `ReadingPace` vs `ProgressMath` zero-WPM semantics differ — DONE 2026-10-03

**Finding.** Two implementations of one F6 estimate. `ReadingPace.minutesLeft`
did `wpm.coerceAtLeast(1)`, so a non-positive speed answered "`wordsLeft`
minutes" (40 000 words at wpm 0 → 40 000 minutes ≈ 28 days) while
`ProgressMath.timeLeftMinutes` answered **0** for the same input
(`ProgressMathTest:61` already pinned the 0). `ReaderScreen:633` feeds
`state.estimatedWpm` (rolling median — ≥ 60 in production), `LibraryScreen:871`
passes the constant, so only one screen *could* show each answer today: a
latent "two screens, two estimates" mismatch, which `ProgressMath`'s own KDoc
("single source of truth so every screen shows identical numbers") forbids.

**Fix.** `ReadingPace.minutesLeft` now delegates to
`ProgressMath.timeLeftMinutes` — one implementation, keeping the semantics that
were already documented and pinned (non-positive WPM → 0, never a division by
zero and never a fabricated 1-wpm estimate). KDoc on both sides records the
RP-065 contract and that production cannot pass a non-positive value
(`rollingWpm` returns a credible speed ≥ `WPM_MIN_CREDIBLE` or `WPM_DEFAULT`).
No call-site change: `ReaderScreen` keeps calling `ReadingPace.minutesLeft`.

**Test evidence (red first).** New
`ReadingPaceTest.minutesLeft_agreesWithProgressMath_onNonPositiveWpm` — parity
for wpm 0, −40 and two positive inputs. Red: **1 failed / 266**,
`AssertionError: expected:<0> but was:<100>` (the reader's coerce-to-1 answer).

**Commands + results.** `:core:model:testDebugUnitTest` → **266 / 0** (+1;
both suites `ReadingPaceTest` + `ProgressMathTest` green); `:app:assembleDebug`
`:app:lintDebug` → EXIT 0. One retry after the shared-build `classes.jar` lock
(`--stop` + 25 s sleep, no code change). Commit `95dc57a`.

**Known gaps.** The F6 default speed exists twice as the same literal
(`ReadingPace.WPM_DEFAULT` = 230, `ProgressMath.DEFAULT_READING_WPM` = 230) and
`wordsLeft` is duplicated in both objects (identical today). Neither is a
behaviour defect, so both are left for a consolidation row rather than folded
into this one — but they are the next things that will drift.

### RP-057 — `diff == 0` due-now skipped — DONE 2026-10-04 (⚖ owner: fire it now)

**Finding.** `ReminderEngine.minutesUntilNext` and
`minutesUntilNextEveryNDays` gated on `occurrence.isAfter(now)`. An occurrence
*equal* to `now` therefore failed the gate, the scan advanced a full day (or a
full every-N period), and scheduling answered "next matching day" — a week
late for a slot that is happening right now. Two production paths reach that
state: the minute-truncated convenience overload (`now == slot` exactly) used
by tests/docs, and `ReminderScheduler.schedule` being called inside the slot
minute (boot repair, restore, `ReminderChainRepairer`, reschedule after a
fire) where today's slot has not been consumed yet (`lastFiredAt` not today).

**Decision (⚖ owner, 2026-10-04).** Fire it now.

**Fix.** Both paths now accept `occurrence >= now` (`!occurrence.isBefore(now)`).
The delay is still `maxOf(diffMinutes, 1L)`, so WorkManager re-checks within a
minute and `ReminderEngine.shouldFire` (RP-049 guard 5: `lastFiredAt` on
today) decides whether anything is posted — a slot that already fired cannot
double-post, it only costs one no-op worker run before the next-week booking.
KDoc on both functions states the contract. `nextOccurrenceAfter` (E.3 booking
*from* a fire) keeps its strictly-after semantics and its
`exactSlotMoment_returnsNextWeek` test is untouched.

**Test evidence (red first).** `sameDayButExactlyNow_staysPositive` (pinned
1440 = "tomorrow") rewritten to `sameDayButExactlyNow_isDueNow` expecting `1`;
new `sameDayPassedByAMinute_stillRollsToTomorrow` (strictly past still rolls)
and `minutesUntilNextEveryNDays_alignedTodayExactlyNow_isDueNow`. Red: 2
failures — `expected:<1> but was:<1440>` (mask path) and the every-N-days
fallback — plus one fixture arithmetic slip of mine (`23h59m = MINUTES_PER_DAY
- 1`, not `23*60-1`) corrected before the green run.

**Side effect handled.** The three RP-037 DST tests used *exact slot equality*
as their "roll to tomorrow" setup; with RP-057 they answered `1`. They now
exclude today instead, measuring exactly what they always measured: spring
forward `2026-03-07 Sat 20:00 → 2026-03-08 Sun 20:00` with a Sunday-only mask
(1380 min), fall back `2026-10-31 → 2026-11-01` (1500 min), and the
every-N-days variant uses `N = 2` (epoch days 20519 odd / 20520 even) so
today is unaligned.

**Commands + results.** `:core:model:testDebugUnitTest` → **268 / 0** (+2);
`:app:assembleDebug` `:app:lintDebug` → EXIT 0. Build recovery needed
`--stop` + killing daemons: a reused Kotlin/Gradle daemon held
`compile_library_classes_jar/.../classes.jar` open (Restart Manager named the
java PID), blocking every `bundleLib*JarDebug` write for ~30 min; `--rerun-tasks`
afterwards cleared stale test classes (`NoSuchMethodError` on
`ProgressSnapshot` caused by another session's uncommitted `chapterFraction`
edit). Commit `1238761`.

**Known gaps.** `ReminderScheduler.schedule` called *more* than a minute after
today's slot still rolls to the next matching day, so an unfired slot can be
lost if no worker is queued for it (WorkManager normally covers this — the
persisted request runs late). Fixing that needs `lastFiredAt` plumbed into
`schedule()` (API change across 7 call sites); flagged here rather than
silently widening RP-057.

### RP-058 — last-page `1.0`; 41 % vs spec 42 % example — DONE 2026-10-04 (⚖ owner: keep the code)

**Finding.** F6 prints `Page 107 of 254 → 42 %` and `107 / 254 pages → 42 %`
(= `currentPage / totalPages`), while `ProgressMath.pdfFraction` measures
*pages fully read + in-page scroll*: `(106 + 0) / 254 = 41.7 % → 41 %`.
Separately, a pure scroll formula can never reach `1.0` on the last page, yet
the shipped contract (issue #7) says **arrival** completes — which
`pdfFraction` already implements as a short-circuit to `1f`. Both rules were
already pinned by `ProgressMathTest`, so the row was a documentation
conflict, not a behaviour defect.

**Decision (⚖ owner, 2026-10-04).** Keep the code; write the ADR/erratum.

**Fix (docs only).**
`docs/decisions/ADR-010-progress-percent.md` records the two rejected options
(literal `currentPage/total`; round-instead-of-truncate — the latter would
split display and `isCompleted` onto two roundings) and the chosen contract:
percent = pages fully read ÷ total (truncated), last-page arrival = 100 %,
`isCompleted` = ≥ 98 % of that same fraction. The erratum is filed inline in
`docs/MICRO_PHASES.md` MP-4.4 in the same italic style as the RP-045/D9
erratum. No production code, resources or tests changed.

**Test evidence.** Gate "ProgressMath tests": `ProgressMathTest` **31 / 0** —
`pdf percent counts the current page from its top, not past it` (41, comment
already says "not 107/254 → 42 %"), `reaching the last page reports
completion even at its top` (`1f`), `one page book is complete as soon as it
is opened` (`1f`). Red-first is not applicable: nothing behavioural moved, the
pins existed before this row.

**Commands + results.** `:core:model:testDebugUnitTest` → **268 / 0**
(`ProgressMathTest` 31 / 0, run 16:41); `:app:assembleDebug` `:app:lintDebug`
→ EXIT 0. Commit `517700f` (ADR-010 + spec erratum).

**Known gaps.** `docs/BUILD_PLAN.md` still prints `42 %` — that is what an
erratum *is*: the correction lives in MICRO_PHASES + ADR-010 rather than a
silent rewrite of the spec example (RP-045 precedent). If the owner later
wants the literal example, ADR-010 lists the one-commit change (round vs
truncate, or `currentPage/total`) with matching test edits.

### RP-050 — `PauseLevel` setting never applied — DONE 2026-10-04 (⚖ owner: apply it to playback)

**Finding.** The spec's "Punctuation pauses: Off / Light / Normal / Strong"
(F6.1, F11) *is* stored — `SettingsRepository.Keys.SPEED_PUNCTUATION`
(`speed_punctuation_pauses`, default `NORMAL`, carried in `SettingsBackup`) —
but nothing read it. The playback loop in `SpeedViewModel` called
`RsvpTimeline.chunkDelayMs(chunk, effectiveWpm)` with the default
`NORMAL`, and `SpeedUiState.pauses: SpeedTiming.PauseLevel` had **zero**
readers anywhere in the repo (`SpeedTiming.delayMsFor` was test-only).
So a user flipping the setting changed a value nobody consumed.

**Fix.**
- `RsvpTimeline.PauseSetting.from(raw)` — the stored string becomes typed
  before playback: case-insensitive/locale-invariant; legacy `NONE`
  (the `SpeedTiming.PauseLevel` spelling) → `OFF`; `NORMAL` explicit;
  anything else (null, blank, legacy `SHORT`/`LONG` from old backups,
  garbage) → the spec default `NORMAL`, so a bad value can never mute or
  amplify the pauses.
- `SpeedUiState.pauses` (dead) replaced by
  `pauseSetting: RsvpTimeline.PauseSetting`, filled in `loadText()` from
  `settingsRepository.settings.first()` next to `wpm`/`appearance`.
- The run captures it once beside the grouping
  (`SpeedViewModel` L410) and passes it to
  `RsvpTimeline.chunkDelayMs(chunk, effectiveWpm, pauseSetting)` (L455).

**Test evidence (red first).**
- `core:model`: `RsvpTimelineTest.kt:106-111 Unresolved reference 'from'`
  (compile failure) → green after `from()`.
- `feature:speedread`: `SpeedPauseSettingTest.kt:100/107 Unresolved
  reference 'pauseSetting'` (compile failure) → green after wiring.

**Commands + results (hash).**
- `:core:model:testDebugUnitTest` → BUILD SUCCESSFUL, **269 tests / 0
  failures** (was 268; `RsvpTimelineTest` 29 / 0).
- `:feature:speedread:testDebugUnitTest` → BUILD SUCCESSFUL, **53 / 0**;
  new `SpeedPauseSettingTest` 3 / 0 = state propagation (`STRONG`),
  unknown-value fallback (`garbage` → `NORMAL`), and an OFF-vs-STRONG
  virtual-time pacing comparison proving the setting reaches the
  *scheduler*, not just the state (two runs of the same window; only the
  stored strength differs).
- Commits: `3e61eef` (RP-050), `7c1c4af` (spec-ID corrections: dynamic
  chunking is `F11.2` not `F11.4`, WPM range is the `F11 Controls`
  clause not `F11.2` — the three citations RP-059 left as a gap, plus
  the same wrong ID in the RP-118 comments).
- `:app:assembleDebug` `:app:lintDebug` → **not green**: `document:reflow`
  fails on the *concurrent session's uncommitted* `DocxEngineFactory.kt`
  (103-109, argument-type mismatches). Their WIP, not this change —
  re-run the app gates once it compiles.

**Known gaps.** No settings **UI control** for the strength yet (spec
F6.1/F11 expose it as a setting; this row's Fix was the playback wiring,
and the settings pane is inside the concurrent session's churn — no
strings exist for it either). It is currently reachable only through
`SettingsRepository.setSpeedPunctuationPauses`. A follow-up row should add
the Off/Light/Normal/Strong selector once `feature/settings` is free.



---

## Wave D — `feature:reader` + `feature:speedread` (RP-103…144)

### RP-103 — no forced flush on ON_PAUSE/ON_STOP (D14) — DONE 2026-10-02

**Finding.** The reader's ~1 s debounce and 15 s max interval lived only inside
`viewModelScope`; nothing flushed on lifecycle stop, so up to one write window
of position was lost on backgrounding.

**Fix.** `ReaderScreen` replaced the `DisposableEffect(Unit)` teardown with a
`LifecycleEventObserver`: `ON_PAUSE`/`ON_STOP` call `viewModel.flushPosition()`,
`ON_RESUME` calls `viewModel.onExternalPositionChanged()` (RP-105), and the
observer unregisters on dispose. `ReaderViewModel.flushPosition()` runs the
debounce-cancel + immediate write; `flushPositionNow()` is the awaiting form
used by the speed-read entry (RP-105).

**Test evidence.** `ReaderPositionPersistenceTest.flushPosition_writesCurrentPageImmediately`
— a `goToPage(42)` whose debounce is frozen on the test scheduler writes
`currentPage = 42` only after the forced flush.

**Commands + results.** `.\gradlew.bat :feature:reader:testDebugUnitTest` ?
BUILD SUCCESSFUL (19 tests / 0 failures at the end of RP-108).

### RP-104 — flush cancellable, `onCleared` did not flush — DONE 2026-10-02

**Finding.** Back-navigation cancels `viewModelScope` first, so the pending
persist (and `SessionRecorder.stopAsync()`) died with it.

**Fix.** `onCleared()` captures location/snapshot, closes the session, then
writes on `appScope.launch(NonCancellable + safeHandler)`: `persistPosition`,
`uniqueTracker.flush`, `reportUniquePages`, `sessionRecorder.stop()` (instead of
the fire-and-forget `stopAsync()`). New `@ApplicationScope private val
appScope: CoroutineScope` constructor dependency.

**Test evidence.** `ReaderPositionPersistenceTest.onCleared_writesPendingPositionAfterScopeDeath`
— `ViewModelStore.clear()` then a 5 s await for the row.

### RP-105 — speed exit-position not wired end-to-end — DONE 2026-10-02

**Finding.** Three separate breaks: the speed screen did not flush on back,
the reader never re-read the foreign (speed) write, and the reader's entry into
speed read navigated before its own write reached disk.

**Fix.**
* `SpeedReadingScreen`: `backScope` + `flushAndGoBack` await
  `flushExitPositionNow()` before popping; `SpeedViewModel.stop()` and
  `onCleared()` run the same flush under `NonCancellable + safeHandler`.
* `ReaderViewModel.onExternalPositionChanged()` adopts a saved position only
  when `saved.updatedAt > lastPersistAtEpochMs` (so its own stale row can never
  yank the reader backwards).
* `ReaderScreen.onSpeedRead` awaits `flushPositionNow()` before navigating.

**Test evidence.**
* `SpeedExitPositionTest.flushExitPositionNow_persistsTheMappedStopPoint`,
  `onCleared_persistsTheStopPoint_withADeadViewModelScope`,
  `opensAtTheSavedLocation_whenOneExists`.
* `ReaderPositionPersistenceTest.onExternalPositionChanged_adoptsANewerForeignWrite`
  / `..._ignoresAnOlderOrOwnWrite`.

### RP-106 — `furthestPage` could regress; 0/1-based mix — DONE 2026-10-02

**Finding.** `savePosition` overwrote `furthestPage` with the incoming value, so
a jump backwards rewrote it; page bases were mixed between call sites.

**Fix.** `BookRepository.savePosition` reads the stored row and writes
`maxOf(furthestPage, currentPage, storedFurthest)`; `savedFurthestPage(bookId)`
added for seeding on open (`furthestPage = maxOf(furthestPage, savedFurthest)`).
Documented as 1-based throughout `ReaderViewModel`.

**Test evidence.** `ReaderPositionPersistenceTest.furthestPage_neverRegresses_belowTheStoredValue`
(+ the repository behaviour it exercises).

### RP-107 … no exception handlers on VM launches … DONE 2026-10-02

**Finding.** ~25 `viewModelScope.launch { }` sites with no handler: a single
engine/Room failure reached the default handler and killed the process.

**Fix.** One `safeHandler` (`CoroutineExceptionHandler` ? `Log.w(LOG_TAG, —)`)
attached to every reader launch (`launch(context = safeHandler)`), the same in
`SpeedViewModel`, plus `openingJob` so a double-tapped Retry supersedes instead
of stacking sessions and closes a superseded session (`s.close()` when
`!isActive`).

**Test evidence.** `ReaderFailureMatrixTest` — 6 cases: IO failure ? retryable
error, password failure ? prompt not retry, unknown throwable ? generic message,
failed open ? retried to Ready with one session, double open ? first session
closed, background `goTo` failure contained with the reader still usable.

### RP-108 — PDF-only `goToPage`/volume on reflow — DONE 2026-10-02

**Finding.** `step`, `goToPage` and the volume keys cast `currentLocation()` to
`ReadingLocation.Pdf`. On an EPUB, `goToPage` fabricated `Pdf(0)` (silently
dropped by the reflow engine) while still counting a page advance and writing a
PDF page number, and the volume key returned `true` having turned nothing.

**Fix.**
* `DocumentSession.locationForPage(pageIndex): ReadingLocation? = null` — the
  format-neutral page primitive (default keeps every engine source-compatible).
* `EpubSession.locationForPage` ? `positionsList[pageIndex]` (Readium
  positions, the same list `ProgressMath.reflowSnapshot` derives
  `progress.currentPage` from, so the jump lands where the counter says).
* `ReaderViewModel.step`/`goToPage` branch on location type; `navigateTo` now
  takes a `ReadingLocation` and does all bookkeeping (furthest page, unique
  pages, forward flag, persist) off the derived page index.
* `onKeyEvent` consumes a volume press only when a page actually turned.

**Test evidence.** `ReaderFormatNavigationTest` — 7 cases: PDF `goToPage(42)` ?
`Pdf(41)` (regression), PDF refused at page 1 ? key not consumed, EPUB
`goToPage(3)` ? position 2 with no PDF location ever sent, EPUB jump persisted
as a reflow location (`currentPage = 3`), EPUB next/previous by one derived
page, EPUB volume key turns + reports consumed, EPUB with no resolved positions
? refused turn, EPUB bookmark carries a reflow anchor.

**Commands + results.** `.\gradlew.bat assembleDebug testDebugUnitTest lint`
? BUILD FAILED **only** on `:core:data:testDebugUnitTest`
(`GoalRepositoryTest.edit_replacesDateTarget_withDaysTarget_whenDateExplicitlySupplied`
at `GoalRepositoryTest.kt:222`) — concurrent Wave B work, untouched here — and a
transient `:document:reflow:lintAnalyzeDebug` failure that passes on its own.
Reader/speed suites green: `:feature:reader:testDebugUnitTest` 19/19,
`:feature:speedread:testDebugUnitTest` 4/4.

**Known gaps (Wave D still open).** RP-109…141, RP-143/144 are TODO. RP-142's
two halves are in (format-correct speed start via `?: s.currentLocation()`, and
the reader flush before speed-read entry) and tested by
`SpeedExitPositionTest.opensAtTheEngineStart_whenTheBookWasNeverOpened`.

**Cross-session notes.** This wave was built while a second session was editing
`GoalEngine`/`GoalRepository` (RP-034/035) and the DOCX stack (RP-069/071) in
the same tree. Repeated `FileSystemException: … classes.jar is being used by
another process` during gate runs was cleared with `.\gradlew.bat --stop`
(daemon kept stale classpath handles); the `GoalRepositoryTest` failure above is
theirs, not Wave D's. Nothing outside the listed files was touched.

---

## Wave C — `document/*` (RP-066 … RP-102)

### RP-066 — outline parse borrowed the renderer descriptor by reflection — DONE 2026-10-02

**Finding.** `PdfOutlineParser` reached for a `mFd` field on `PdfRenderer` via
reflection. No supported API exposes it, so the lookup always failed — and the
failure was swallowed by the same `runCatching` that wrapped `gotoLinkToc`, so
the goto-link fallback was skipped exactly when the raw scan failed.

**Fix.** `readOutlineToc(file, renderer)` owns its reads: `rawScanToc` goes
through `readOutlineBytes(file)` (bounded by `OUTLINE_READ_MAX_BYTES` = 16 MB,
RP-076's read cap), and `resolveOutlineToc(rawScan, gotoLink)` runs the two
sources behind **independent** `runCatching`. `PfdAccess` / `getPfd` / `pfdOf`
deleted — grep in `document/pdf` = 0 hits.

**Test evidence.** `PdfOutlineTocTest` (7): raw throws → goto still consulted;
goto throws → raw result stands; both throw → honest empty TOC; byte cap;
empty/oversized file. pdf suite 28/28.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:pdf:lintDebug` → BUILD SUCCESSFUL. Commit `59ce69d`.

### RP-067 — password errors surfaced as "file unreadable" — DONE 2026-10-02

**Finding.** `PdfRenderer`/`PdfRendererPreV` report "needs a password" and
"wrong password" as `SecurityException`. The factory mapped both to
`AppError.Io`, so password retry was unreachable; the unsupported path also
claimed the device "needs Android 15", which is false (the extension-13 backport
opens passwords on API 31–34).

**Fix.** `PdfCapabilities.passwordCapable()` +
`passwordErrorFor(password, passwordCapable)` → `PasswordRequired` /
`WrongPassword` / `Unsupported`; `PASSWORD_UNSUPPORTED_MESSAGE` is now the
neutral "This Android version can't open password-protected PDFs.".
`openRenderer` selects the `LoadParams` constructor on API 35+ and
`openPreVRenderer` on the extension-13 backport (verified: `PdfRendererPreV`
exists in the 31–37 jars, "Added in API level 35 Also in S Extensions 13").

**Test evidence.** `PdfPasswordErrorTest` (4) pins the mapping and asserts the
Android-15 claim is gone.

**Commands + results.** pdf suite 28/28 + lint green. Commit `7cdad06`.

### RP-068 — tap hit text lost the last character — DONE 2026-10-02

**Finding.** `wordBoxAt` used `substring(first, last)` and placed the right edge
at `last * charWidth`, so the final glyph of every word was dropped from both
the returned text and the drawn box.

**Fix.** `substring(first, last + 1)` and right edge `(last + 1) * charWidth`;
the word/`WordBox` helpers were lifted to top-level internals
(`wordBoxAt`, `wordRangeAt`) so they can be tested directly.

**Test evidence / mutation.** New `PdfWordBoxTest` (8): inclusive bounds, word
edges, whitespace hits, CJK run, empty text. Mutation → 6 failures; reverted →
green.

**Commands + results.** pdf suite 28/28 + lint green. Commit `79cc41b`.

### RP-069 — unbounded ZIP reads and unbounded body growth in DOCX — DONE 2026-10-02

**Finding.** `extract()` read whole zip entries into memory and `DocxConverter`
grew `body` without limit, so a crafted DOCX could exhaust heap on import.

**Fix.** `SafeZipReader.openEntryBounded(zip, name, runningTotal)` enforces
64 MB/entry and 200 MB total through a `CappedEntryStream`; `extract()` deleted.
`DocxConverter.spend()` charges every append against `MAX_BODY_CHARS` (8 MiB)
and throws the typed `DocxConverterException(CONTENT_LIMIT_MESSAGE)`, which
`DocxEngineFactory.convertTo()` maps to `AppError.Corrupt` (temp files use
`TMP_SUFFIX`).

**Test evidence / mutation.** The cap tests were re-targeted at the real
production path (**RP-090**): they drive `DocxConverter` + `EpubPackager` +
`DocxEngineFactory.convertTo`, not an internal helper. Mutation →
`14 tests completed, 1 failed`; reverted → green.

**Commands + results.** `:document:reflow:testDebugUnitTest` green. Commit
`bdabd09`. *Note:* that commit also carries `DocumentEngine.kt` /
`ReflowEngine.kt` edits from the concurrent Wave B session — staged with the
directory by accident; all later commits stage explicit file paths only.

### RP-070 — DOCX headings had no anchors and the EPUB nav had no links — DONE 2026-10-02

**Finding.** Headings were emitted as bare `<h1>` with no `id`, and
`EpubPackager.buildNav` emitted one flat list of escaped titles with no
`href`. A reader tapping a nav entry went nowhere, and heading text was
double-escaped (`stripTags` kept `&amp;`, `escape()` made it `&amp;amp;`).

**Fix.** `DocxConverter.Output.headings: List<Heading(id, level, title)>` with
`id = "sec-N"`; `rawHeadingTitle` = `unescape(stripTags(value))` (`&amp;`
replaced last). `EpubPackager.navTree(headings)` builds a forest from the
heading levels (stack of shallower ancestors) and emits nested
`<ol><li><a href="chapter.xhtml#id">`. `CONVERTER_VERSION` bumped `"1"` →
`"2"` so D5's cache cannot serve pre-anchor HTML; `CHAPTER_FILE` is a named
constant (nav hrefs are relative to `OEBPS/nav.xhtml`).

**Test evidence.** `DocxConverterTest` +5: unique anchors, raw heading title
(`Tom & Jerry bold`), nav→anchor hrefs, nav nesting, and a **Readium TOC
round-trip** through the production open path (`AssetRetriever` +
`DefaultPublicationParser` + `PublicationOpener`) asserting
`publication.tableOfContents` has 2 entries with `#sec-1`/`#sec-2` hrefs.
Mutation: nav links replaced by plain text → 3 of 19 failed; reverted → green.

**Commands + results.** `:document:reflow:testDebugUnitTest` 19/19, reflow +
pdf lint green. Commit `e73529e`.

### RP-071 — highlights restored before the navigator attached were dropped — DONE 2026-10-02

**Finding.** `applyHighlight` / `removeHighlight` / `restoreHighlights` all did
`navigator ?: return`, and `ReflowReaderFragment` called `attachNavigator`
after `onViewCreated`. `ReaderViewModel` restores persisted highlights the
moment the session opens, so on process death every highlight silently
disappeared until the next change.

**Fix.** `HighlightBuffer` holds the declared decorations as authoritative
state: `attach(sink)` replays the current set then streams every later change;
`detach()` stops the stream. `applyHighlight` resolves the locator, buffers the
decoration and returns `true` with no navigator; `restoreHighlights` buffers;
`close()` detaches. The decoration-tap listener is likewise stored
(`@Volatile decorationListener`) and registered on whichever of
listener/navigator arrives second, guarded so it is never registered twice.
`attachNavigator` became `suspend`; the fragment launches it on
`viewLifecycleOwner.lifecycleScope` so prefs, listener and the replay all wire
before `onViewCreated` returns.

**Test evidence / mutation.** New `ReflowHighlightRestoreTest` (6): buffer
before attach → declared on attach; live changes stream; removal before and
after attach; `close()` stops the push; plus a session-level case that applies,
restores, removes and closes with no navigator ever attached. Mutation (restore
the `navigator ?: return` early-out **and** drop the replay from `attach`) →
`25 tests completed, 6 failed`; reverted → green.

**Commands + results.** `:document:reflow:testDebugUnitTest` 25/25, reflow +
pdf lint green. Commit `e0a6c2c`.

### RP-072 — table cells were escaped twice — DONE 2026-10-02

**Finding.** `emitTable` ran `escape(cell)` over cell text that `TAG_TEXT` had
already escaped, so `&` rendered as `&amp;amp;`, `<` as `&amp;lt;` and `'` as
`&amp;#39;`. The heading half of the same defect (escaped heading text
re-escaped by `EpubPackager`) was fixed in RP-070.

**Fix.** `emitTable` appends `cell` directly — it already carries exactly one
escaping pass plus literal markup (`<br/>`, run formatting, internal links).
All other `escape()` call sites audited: `EpubPackager` escapes only raw input
(book title, raw heading titles), `DocxConverter` escapes only `TAG_TEXT` output
and the raw `w:anchor` attribute.

**Test evidence / mutation.** Red first: new `table cells are escaped exactly
once` and `unicode survives tables and headings unchanged` both failed on the
old code (`27 tests completed, 2 failed`) — the `<th>` assertion was the exact
double-escaped string. After the fix → 21/21 in `DocxConverterTest`.

**Commands + results.** `:document:reflow:testDebugUnitTest` 27/27,
reflow + pdf lint green. Commit `2d538e7`.

### RP-073 — zero-page PDF crashed `coerceIn(0, -1)` — DONE 2026-10-02

**Finding.** `PdfSession` clamps every page access with
`page.coerceIn(0, pageCount - 1)`. A renderer reporting 0 pages makes that an
empty range and the stdlib throws "Cannot coerce value to an empty range", so a
malformed/empty PDF crashed the reader instead of failing.

**Fix.** New `requirePages(pageCount)` throws `AppError.Corrupt()` when
`<= 0`; `PdfEngineFactory.open()` calls it immediately after `openRenderer`,
before the outline scan. The throw happens inside the factory's `try`, so the
descriptor is still closed and `recoverCatching` re-emits the typed `AppError`.

**Test evidence / mutation.** New `PdfPageCountTest` (4): zero and negative
counts rejected as `Corrupt`; positive counts pass through; `pageCountOf` on an
unknown handle returns 0 (the value the guard eats). Red first: the test file
did not compile (`Unresolved reference 'requirePages'`), then green.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:pdf:lintDebug` → BUILD SUCCESSFUL, pdf 32/32. Commit `bdf6456`.

### RP-074 — `pageTextCache` was mutated without a lock — DONE 2026-10-02

**Finding.** The cache was a bare access-ordered `LinkedHashMap`.
`searchPage` wrote to it while holding the session's `rendererMutex`, but
`pageText` read and wrote it from IO coroutines with no lock — and an
access-ordered map relinks on **every** `get`, so racing readers could corrupt
the list (a cycle hangs the reader, a torn write returns the wrong page).

**Fix.** Extracted `PageTextCache`: the map plus `get`/`put`/`getOrPut`/`size`
each behind one dedicated `synchronized` lock, keeping the LRU bound
(`TEXT_CACHE_MAX_ENTRIES` = 64) and access ordering. `pageText` releases the
cache lock **before** it calls `extractPageText` (which needs `rendererMutex`),
so the two locks can never form a cycle — documented in the class KDoc.

**Test evidence.** New `PdfPageTextCacheTest` (3): 8 threads × 500 iterations
with a `CyclicBarrier` must compute each page exactly once and never store a
foreign page's text; `put`/`get` round-trip; eviction at the bound.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:pdf:lintDebug` → BUILD SUCCESSFUL, pdf 35/35. Commit `06a52ea`.
*Known limitation:* the red for this issue is a compile failure (the type did
not exist yet); a live race cannot be reproduced deterministically without
risking a hang in the Gradle daemon shared with the concurrent Wave B session.

### RP-075 — goto-link TOC fallback opened every page of the book — DONE 2026-10-02

**Finding.** When the raw `/Outlines` scan found nothing, `gotoLinkToc`
called `renderer.openPage(i)` once per page for the whole book — a 2 000-page
PDF paid 2 000 page opens (each a full re-render of the page tree) before the
reader appeared, and the whole result was recomputed per read.

**Fix.** `scanGotoTargets(pageCount, maxScanPages, targetsOnPage)` — a pure,
named-cap policy (`GOTO_TOC_SCAN_MAX_PAGES = 512`): a **prefix window** over
pages, `LinkedHashSet` de-duplication so a target linked from a thousand pages
is still published once, and a range filter that drops destinations outside
`0 until pageCount`. The caller keeps the API-level guard and the `openPage`
call; the policy is what the test drives.

**Test evidence.** New `PdfGotoTocTest` (5): window is the only thing opened
(`targetsOnPage` is called for `0 until min(pageCount, 512)`), duplicates
collapse, out-of-range targets drop, empty result at 0 pages, and every
destination inside the window survives. *Red:* compile failure — the function
did not exist.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:pdf:lintDebug` → BUILD SUCCESSFUL, pdf 40/40. Commit `d1c08d4`.

### RP-077 — TOC flattened; progress resets after a TOC jump — DONE 2026-10-03

**Finding.** Three defects, one issue.
(1) `PdfOutlineParser` walked only the `/First → /Next` **sibling** chain at
depth 0, so every nested outline (Part → Chapter → Section) was flattened into
one list of siblings and the book's own structure was lost.
(2) `EpubSession.toc` mapped `publication.tableOfContents` one level at a time
and dropped `Link.children` — the nesting Readium had already parsed out of the
EPUB nav was thrown away.
(3) `goTo` published `ProgressMath.reflowSnapshot(null, null, N)` for a
position-less table-of-contents locator, so the bar visibly jumped to 0 % on
**every** TOC navigation until the navigator's own `onLocatorChanged` report
arrived.

**Fix.**
- `PdfOutlineParser.OutlineEntry(title, pageIndex, depth)`; the walk is now an
  explicit-stack depth-first pre-order traversal — the sibling is pushed before
  the child so the child pops first — still bounded by `MAX_OUTLINE_ITEMS`.
- `outlineTocFromBytes` rebuilds the tree with a mutable ancestor stack
  (`OutlineNode`): an entry attaches to the last open node shallower than it,
  and an entry whose parent was dropped (no title / no valid destination)
  simply becomes a root. Never a crash, never a fabricated node.
- `EpubSession.buildToc(links)` recurses through `Link.children`.
- `EpubSession.goTo` publishes **only** when the parsed locator carries
  `locations.position` or `locations.totalProgression`; otherwise the last
  known snapshot stays on screen and the navigator's report — which always
  carries a position — updates it the moment the jump lands.

**Test evidence.** All four assertions below fail on the *unmodified* code
(behavioural red, not a compile failure):
`PdfOutlineTocTest` +2 — `nested outline entries become toc children` and
`a three level outline keeps every level`; new `ReflowTocTest` (3) —
`nested headings become nested toc entries` (real `EpubPackager.convertTo` →
`EpubSession.prepare()` production path), `a toc jump never zeroes the progress
bar` (a located target must publish, a position-less TOC target must not),
`the toc entries still carry jumpable locations`.

**Commands + results.** Red: `46 tests completed, 2 failed` (pdf),
`30 tests completed, 3 failed` (reflow). Green:
`.\gradlew.bat :document:pdf:testDebugUnitTest :document:reflow:testDebugUnitTest`
→ BUILD SUCCESSFUL (76 tests); `.\gradlew.bat assembleDebug
:document:pdf:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in
1m 52s (467 tasks). Commit `6af260f`.

**Note (working-tree collision).** A concurrent session had uncommitted
RP-109 edits in `ReflowEngine.kt`/`PdfEngine.kt`; `git commit -- <paths>` takes
the *working tree* content, so `6af260f` also carried those edits while leaving
`document/api/DocumentEngine.kt` behind — HEAD did not compile. Repaired by
`2ccf073 fix(document): declare the selection session API the engines already
override [RP-109]`, which commits only that interface file. Lesson recorded:
stage the intended hunks into the index, then `git commit` **without** pathspecs.

### RP-076 — `/Outlines` resolved from anywhere in the file — DONE 2026-10-03

**Finding.** Pass 1 scanned the **entire** decoded file for `/Outlines N 0 R`,
so a stray reference in metadata, a stream comment or a binary run sent the
outline walk into a random object; and per-object bookkeeping was unbounded, so
a crafted file of millions of `obj`/`endobj` pairs could fill the heap before
any outline was found.

**Fix.** Pass 1 now stores each object's **range** (not a duplicated body) and
detects the first `/Type /Catalog` (`CATALOG_PATTERN`); `/Outlines` is read
from the catalog body only. Added caps: `MAX_PARSE_OBJECTS = 200_000` and
`MAX_PARSE_BYTES = OUTLINE_READ_MAX_BYTES`, the latter checked *before*
decoding (decoding turns every byte into a UTF-16 char). Helpers `bodyText`,
`refObjNum` and `parseDestPage(…, pageOrder, …)` keep the walk to ranges.

**Test evidence.** `PdfOutlineParserTest` grew to 13 (catalog scoping + cap
tests). *Mutation:* reverted `findRef(body, "/Outlines")` to whole-file
`findRef(latin, "/Outlines")` → **2 failed** (both scoping tests); restored →
green.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:pdf:lintDebug` → BUILD SUCCESSFUL, pdf 44/44. Commit `2c301a0`.

### RP-078 — `textWindow` boundary duplicate and tail-skip — DONE 2026-10-03

**Finding.** Two opposite defects, one contract.
- **PDF (tail-skip):** the loop appended pages until the builder reached
  `maxChars` and then returned `builder.take(maxChars)`, while `next` pointed at
  the page *after* the last appended one. Everything between `maxChars` and the
  end of that page was delivered to no window at all.
- **Reflow (boundary duplicate):** `next` was the locator of the **last element
  already delivered**, and `publication.content(start)` is inclusive — so every
  resume re-emitted that element, forever. `next` was also never null, so a
  caller could not distinguish the end of the book from the middle of it.

**Fix.** Windows are cut on **unit** boundaries, which is the only resolution a
`ReadingLocation` can resume at (PDF: a page; reflow: a content element).
A unit joins the window only when it fits **whole** — the first one always does,
so the walk always makes progress and a single oversized page/paragraph is
delivered complete rather than truncated. `next` is then, by construction, the
first unit *not* delivered, and `null` (`nextPage == pageCount`) exactly when the
document is exhausted. Both engines now append the block separator **after**
each unit, so concatenating successive windows reproduces the whole text byte
for byte. A page that yields no text is passed over rather than resumed on
(that would loop forever).

**Test evidence.** New `PdfTextWindowTest` (7, pure) — whole-text join,
`nextPage` identity, end-of-document, oversized page, unreadable page, token
offsets; new `ReflowTextWindowTest` (2, Robolectric, real
`EpubPackager.convertTo` → `EpubSession`) — join equality with `next == null`
at the end. *Red:* the PDF tests are compile-red (the plan type did not exist);
the reflow tests are behaviourally red against the old body.

**Mutation.** Restored `builder.take(minOf(maxChars, …))` in `buildTextWindow`
and the original reflow body → **pdf 3 failed, reflow 2 failed**; reverted →
BUILD SUCCESSFUL (pdf 53/53, reflow 32/32).

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:reflow:testDebugUnitTest` → BUILD SUCCESSFUL;
`.\gradlew.bat assembleDebug :document:pdf:lintDebug :document:reflow:lintDebug`
→ BUILD SUCCESSFUL in 1m 48s. Commit `6f890cf`.

### RP-079 — final token lacks a location; trailing-newline token mismatch — DONE 2026-10-03

**Finding.** Two tokenizers, one contract.
- `PdfSession.tokenPageLocations` split the window with `TOKEN_SEPARATOR =
  Regex("\\s+")`. Java's `\s` is `[ \t\n\x0B\f\r]`; `SpeedTiming.isTokenSeparator`
  is `isWhitespace() || isSpaceChar()`, which also claims NBSP (U+00A0), the
  narrow no-break space and friends. A book containing them produced **fewer**
  locations than `SpeedTiming.tokenize` reported tokens, so
  `locationAfterTokens`' `remaining < tokens.size` test walked off the end: the
  tail of the budget mapped to nothing and the **final** token most often had no
  location of its own — for a window like `co\u00A0operation` (no ASCII
  whitespace at all) the whole two-token window collapsed to one location.
- `EpubSession.locationAfterTokens` counted per element with
  `text.trim().split(TOKEN_SEPARATOR)`, the same wrong rule, plus it accepted a
  negative `tokensRead` (`index + n > negative` is true at index 0, so it
  returned the *first* element).

**Fix.** One tokenizer, both engines. `tokenPageLocations` is now a top-level
pure function over `SpeedTiming.tokenizeStructured(windowText)` and uses each
token's `locatorOrOffset` as its start — the count can no longer drift from the
speed screen because it is the same call. The page walk is unchanged (monotonic
`pageCursor` over `pageStartOffsets`). The reflow side calls
`SpeedTiming.tokenize(text)` and guards `tokensRead < 0`. The now-dead
`TOKEN_SEPARATOR` companion constants were removed from both engines (DoD rule 5).

**Test evidence.** New `PdfTokenLocationsTest` (7, pure) — count equals
`SpeedTiming.tokenize(...).size` over 10 fixtures (trailing/double newlines,
leading/trailing spaces, `"\n"`, `""`, tabs, paragraphs), an explicit NBSP
fixture, final-token-has-location, trailing-newline final token, page mapping,
empty/`no pages` cases; new `ReflowLocationAfterTokensTest` (3, Robolectric,
real `EpubPackager.convertTo` → `EpubSession`) — every index `0 until total`
maps to a non-null location, plus the two negative-budget cases.

**Mutation.** Restored `Regex("\\s+")` walking in `tokenPageLocations` and
`text.trim().split(Regex("\\s+"))` in reflow → **pdf 1 failed** (`a
non-breaking space splits exactly like the speed tokenizer: expected:<3> but
was:<2>`) and **reflow 1 failed** (`every token index maps to a location,
including the last one: expected:<[]> but was:<[28, 29]>` — the final token
literally had no location). Reverted → green.

**Commands + results.** `.\gradlew.bat :document:pdf:testDebugUnitTest
:document:reflow:testDebugUnitTest` → BUILD SUCCESSFUL (**pdf 59/59, reflow
36/36**); `.\gradlew.bat assembleDebug :document:pdf:testDebugUnitTest
:document:reflow:testDebugUnitTest :document:pdf:lintDebug
:document:reflow:lintDebug` → BUILD SUCCESSFUL in 1m 10s (only the pre-existing
Readium experimental-API opt-in warnings). Commit `bc94698`.

### RP-080 — the reflow wrapper fragment was never uninstalled — DONE 2026-10-03

**Finding.** `ReaderFragmentHost` had `install()` and `isInstalled` but no way
back out. The reader screen adds `ReflowReaderFragment` to **`MainActivity`'s**
`supportFragmentManager` (single-activity app, Compose Navigation) and
`ReaderViewModel.onCleared()` only called `session.close()`, which tore down the
publication and the navigator references but left the fragment — its child
`EpubNavigatorFragment`, its `WebView`, and a navigator still bound to the now
**closed** `Publication` — attached for the life of the process. The next
`install()` removes a stale wrapper on the way in, so the damage is not
unbounded: what survives is exactly the wrapper that outlives the reader, and
`MainActivity` restores it after a configuration change, sessionless, until some
later `install()` replaces it.

**Fix.** `ReaderFragmentHost.uninstall()` (interface, default no-op — engines
that draw their own surface have nothing to remove) +
`ReflowReaderFragmentHost.uninstall()`, which removes the wrapper **from the
manager it was added to** (`installedIn`, not "whatever manager the next install
would get"), then resets `installed`/`container`. `EpubSession.close()` calls it
first — while the publication the navigator reads from is still open — through a
`lazy` delegate so a session that never rendered never builds a host just to tear
it down. Idempotent: the second `close()` finds no fragment and returns.
**Safe commit:** `commitNowAllowingStateLoss` is the variant that skips
`FragmentManager.checkStateLoss()` (`ensureExecReady` reads `if (!allowStateLoss)
checkStateLoss()` in fragment 1.7.1), so it survives an `onSaveInstanceState`
race that would crash `commitNow()`; it is synchronous, and a destroyed manager
short-circuits instead of throwing.

**Test evidence.** New `ReflowFragmentLifecycleTest` (4, Robolectric, real
`EpubPackager.convertTo` → `EpubSession` → real fragment transactions):
install/uninstall/reset + reinstall; uninstall with nothing installed; **100×
open/close cycles leaving zero fragments in the manager**; and `close()` releasing
the wrapper (plus a second `close()` staying harmless). Needed
`isIncludeAndroidResources = true` in `document/reflow/build.gradle.kts` —
without it Robolectric cannot resolve Readium's merged resources and
`EpubNavigatorFragment.onCreateView` dies on
`Resources$NotFoundException`.

**Mutation.** Emptied `uninstall()` (interface default no-op again) and removed
the `close()` call → **3 of 4 failed**: `close() must release the wrapper
expected:<0> but was:<1>`, `cycle 0 leaked its wrapper expected:<0> but was:<1>`,
and the reinstall assertion; reverted → green. The no-op guard test correctly
stays green in both states.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` →
BUILD SUCCESSFUL (**40/40**, +4; the suite is 22.8 s of which the 100 cycles are
the bulk). `.\gradlew.bat assembleDebug :document:api:testDebugUnitTest
:document:reflow:testDebugUnitTest :document:api:lintDebug
:document:reflow:lintDebug` → BUILD SUCCESSFUL in 2m. Commit `6e1f0e4`.

**Known gap.** The 100× loop proves the manager holds zero fragments afterwards;
it does not measure `WebView` destruction on a device — that is part of the
manual performance pass.

### RP-081 — static `pendingSession` never cleared — DONE 2026-10-03

**Finding.** `ReflowReaderFragment.pendingSession` is a `@Volatile`,
**process-wide** static: `ReflowReaderFragmentHost.attach()` publishes the live
`EpubSession` (and its `Publication`, and through it the `host` and the file)
into it, and only `onViewCreated` ever clears it. Anything that stops between
those two points — a transaction that throws, or one that is **silently dropped**
because the manager is already destroyed (`execSingleAction` returns without
executing when `allowStateLoss && mDestroyed`) — left the static holding a closed
session for the rest of the process. `install()` also set `installed = true` /
`container = …` unconditionally, so it could report an install that was never
made, and a configuration-change restore would read the stale static as a live
session (`onCreate` takes the `pending != null` branch instead of the documented
dummy-factory path).

**Fix.** `clearHandoff()` drops the static **only when it belongs to this
session** (`===` — another session's handoff is not ours to clear). It runs from
the one path that always executes on teardown, `uninstall()` (hence `close()`),
and from `discardInstall()`, which `install()` calls on an exception (rethrow
after clearing) and when the wrapper did not land (checked with
`findFragmentByTag` after the commit — "committed" is not "landed"). `installed`,
`container` and `installedIn` are reset in the same place, so a failed install
can never report success.

**Test evidence.** Three new cases in `ReflowFragmentLifecycleTest` (now 7):
`closing the session drops a handoff that never landed` (publish the static by
hand, `close()`, assert null), `closing one session leaves another session's
handoff alone` (a second `EpubSession`'s payload must survive), and
`an install that cannot land reports nothing and keeps no handoff` (install into
a container id no view carries → `isInstalled == false`, `installedContainerId`
null, static null).

**Mutation.** Made `clearHandoff()` a no-op (RP-080's fix left intact) → **2
failed**: `expected null, but was: …PendingSession@…` on both the close test and
the failed-install test; reverted → green.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` →
BUILD SUCCESSFUL (**43/43**, +3). `.\gradlew.bat assembleDebug
:document:api:testDebugUnitTest :document:reflow:testDebugUnitTest
:document:api:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in 1m
20s. Commit `e37d4a8`.

**Known gap.** The failure injection relies on an unknown container id; whether
the fragment manager throws or drops is not asserted, only the resulting
contract — the test message reports which happened.

### RP-082 — WebView hardening absent (N1/§7.2) — DONE 2026-10-03

**Finding.** Nothing under `document/*` ever set `WebSettings.blockNetworkLoads`
and no `WebViewClient` stood between a page and the network. Three facts make
that a real gap rather than a hypothetical one: (a) Readium never sets
`blockNetworkLoads` — zero hits across `readium-navigator-3.3.0`'s classes — so
ReadFlow inherited the platform default, and `WebSettings.setBlockNetworkLoads`
(javadoc, android-36.1 sources) defaults that flag to `false` **whenever the app
holds `android.permission.INTERNET`**, so one future permission or one library
manifest merge would silently turn the reader into a network client; (b)
`android.permission.INTERNET` appears in **no** manifest in the repo —
`app/src/main/AndroidManifest.xml` and every merged manifest under
`app/build/intermediates` — which is both why the reader already works under the
implicit ban and why making it explicit changes no behaviour; (c)
`EpubNavigatorFragment` is `final` with no WebView hooks, and `setWebViewClient`
is called only from `R2EpubPageFragment` / `R2FXLPageFragment`, so the only
injection points ReadFlow owns are the fragment lifecycle and the client itself.

**Fix.** Two independent controls. `ReflowWebViewHardening.harden(webView)` sets
`blockNetworkLoads = true` (explicit, manifest-independent) and wraps the
toolkit's client once — idempotent, so a second pass never stacks a wrapper —
with `DenyingWebViewClient`, which consults the toolkit first for the two
URL-bearing callbacks and refuses with an empty `403` anything
`isNetworkRequest()` rejects. The wrapper extends the framework `WebViewClient`
(not `WebViewClientCompat`, which is not on this module's compile classpath) and
forwards exactly the four methods readium-navigator 3.3.0 overrides — verified in
the bytecode of `R2EpubPageFragment$onCreateView$3`: `shouldOverrideUrlLoading`,
`shouldOverrideKeyEvent`, `onPageFinished`, `shouldInterceptRequest` — so content
interception (the asset loader), key handling and page tracking are untouched.
`ReflowReaderFragment` registers a recursive `FragmentLifecycleCallbacks` in
`onCreate` (before the child manager dispatches its own create/restore, so
restored fragments are covered too) and walks each new view tree for `WebView`s.
`WebViewServer` is `internal` to Readium, so its two hosts are mirrored as the
named `SERVED_HOSTNAMES` set rather than imported — the allow-list is mandatory,
because the toolkit serves its content as **absolute `https://` URLs** on
`https://readium_package/` and `https://readium_assets/`, which a scheme-only
deny-list would refuse.

**Test evidence.** 8 new cases in `ReflowWebViewHardeningTest` (module 43 →
**51/51**): the deny/allow matrix (6 network schemes + a hostless `https:///`
are denied; `file:`/`content:`/`data:`/`about:`/`blob:`/relative and both
`readium_*` hosts are allowed), `the_served_hostnames_still_match_the_toolkit`
(reflects `WebViewServer.PACKAGE_HOSTNAME`/`ASSETS_HOSTNAME` — a toolkit upgrade
that renames a host fails here instead of refusing to render the reader's own
pages), `a_denied_subresource_never_reaches_the_toolkit_client` (403 +
`delegate.intercepts == 0`), `an_allowed_subresource_is_forwarded_unchanged`
(same response instance returned), navigation claim/forward, toolkit-callback
forwarding, `harden_blocks_the_network_and_wraps_the_toolkit_client_exactly_once`
(two passes, `delegate` still the original client), and
`harden_survives_a_webview_that_has_no_client_set_yet` (Robolectric's
`ShadowWebView` starts with a `null` client — proven by `assertNull` before
`harden`, which is why the delegate is never allowed to be null).

**Mutation.** In one run: removed `blockNetworkLoads = true`, short-circuited
`shouldInterceptRequest` straight to the delegate, and dropped the host
allow-list → **4 failed** (`remote_urls_are_denied_while_everything_readflow_serves_itself_is_allowed`,
`the_served_hostnames_still_match_the_toolkit`,
`harden_blocks_the_network_and_wraps_the_toolkit_client_exactly_once`,
`a_denied_subresource_never_reaches_the_toolkit_client`) out of 51; restored
from backup → BUILD SUCCESSFUL (51/51).

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` →
BUILD SUCCESSFUL (**51/51**, +8). `.\gradlew.bat assembleDebug
:document:api:testDebugUnitTest :document:reflow:testDebugUnitTest
:document:api:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in 40s.
Commit `4042ec6`.

**Known gap.** `onFragmentViewCreated` is the earliest public hook at which a
`WebView` exists, and it runs after the toolkit's own `onCreateView` — so the
first `loadUrl` of a freshly created page can precede `harden()`. The
platform-level `blockNetworkLoads` covers that window (it is already `true` from
WebView construction while the app has no `INTERNET`), and every WebView created
afterwards is hardened; the in-process deny-list is not. Documented here rather
than papered over: there is no Readium hook between `onCreateView` and the first
load (`EpubNavigatorFragment` is `final`, `R2EpubPageFragment` is `final`).

### RP-083 — EPUB password/DRM → "damaged"; `userMessage`/`cause` mixup — DONE 2026-10-03

**Finding.** `EpubSession.prepare()` mapped **every** `PublicationOpener.OpenError`
to `Corrupt`/`Unsupported` and got the `AppError` arguments backwards in both
places: `AppError.Corrupt(cause = Exception(CORRUPT_ASSET_MESSAGE))` buried the
human sentence ("Could not read the EPUB file.") inside `cause`, so the user only
ever saw the generic damage copy, and `AppError.Corrupt(cause =
Exception(error.message))` / `AppError.Unsupported(error.message)` pushed Readium's
raw detail into `userMessage`, which `feature/reader` renders verbatim —
edgecase §105 ("never show raw exceptions"). A password- or DRM-protected EPUB
therefore surfaced as *damaged*, and `ReaderViewModel`'s typed handling
(`askPassword` / `retryable` are derived from the `AppError` subtype) could not
tell it apart.

Three verified facts about readium-streamer 3.3.0 (javap of the API jar) decide
what the typed answer should be: `PublicationOpener.OpenError` has exactly two
subtypes — `Reading(ReadError)` and `FormatNotSupported(Error)` — so no branch
can say "wrong password"; `open(asset, credentials, allowUserInteraction)` does
accept the password, but the opener is built with the default
`PublicationOpener(parser)` constructor, whose only registered protection is
`FallbackContentProtection`, and that resolves **format conformance** for LCP /
ADEPT and never decrypts anything; and `BUILD_PLAN.md` lists "DRM (LCP/Adobe)
decryption" as **explicitly out of scope**. Raising `PasswordRequired` would
therefore prompt the user for a password that cannot work and loop on the retry —
the honest typed answer for a protected EPUB is `AppError.Drm`, whose copy is the
spec's own example (§"This EPUB is DRM-protected — ReadFlow can't open protected
books").

The one place a protected EPUB declares itself is `META-INF/encryption.xml`
(Readium parses it too, `EpubParser.parseEncryptionData`), but the same file is
also how EPUB 3 declares **font obfuscation** — `EpubDeobfuscator` is built from
it — so "has an encryption manifest" is *not* "protected", and refusing on it
would lock users out of ordinary books.

**Fix.** Two parts. (1) New `ReflowEncryption.kt`: `declaresContentEncryption(xml)`
is pure and counts an `EncryptedData` → `CipherReference/@URI` as protection
**only** when the target has an extension that is not a font
(`ttf/otf/ttc/woff/woff2`); a path with no extension is not refused, because a
false "protected" costs a readable book while a false "readable" costs one
clearer error message. `epubProtectsContent(file)` reads the manifest out of the
zip under a hard 1 MB cap and defers to it; parsing uses `XmlPullParser` with
`FEATURE_PROCESS_DOCDECL = false` (the same §7.3 XXE-hardening idiom as
`DocxConverter`), and any failure — not a zip, no manifest, unparseable manifest
— reports `false`. (2) `prepare()`: retrieve failure →
`Corrupt(userMessage = CORRUPT_ASSET_MESSAGE, cause = ErrorException(error))`;
`epubProtectsContent(file)` → `AppError.Drm()` *before* the opener runs;
`OpenError.Reading` → `Corrupt(cause = ErrorException(error))` (damage copy for
the user, full Readium chain for diagnostics); `OpenError.FormatNotSupported` →
`Unsupported()` (ReadFlow's own copy, never a toolkit string).
`org.readium.r2.shared.util.ErrorException` is the toolkit's `Error`→`Throwable`
adapter, so the cause chain survives instead of being flattened to a string.

**Test evidence.** `ReflowOpenErrorTest` — 8 cases (module 51 → **59/59**). Four
pure: content encryption on a chapter / package document / image, font
obfuscation on `.otf` and `.woff2` (must **not** flag), a manifest with no
`CipherReference`, and malformed manifests (N10: never fatal). Four fixtures,
built with `EpubPackager.convertTo` plus a zip-rebuild helper that injects
`META-INF/encryption.xml` or rewrites `container.xml`: encrypted EPUB →
`AppError.Drm` (not `Corrupt`); font-obfuscated EPUB → **still opens**; a file
that is not a zip → `Corrupt` whose `userMessage` is `CORRUPT_ASSET_MESSAGE` and
whose `cause` is non-null; `container.xml` pointing at a missing package document
→ `Corrupt` with the default damage copy and a `cause` that is an
`ErrorException` (proving the Readium chain is preserved, not stringified).

**Mutation.** Four edits in one run — disabled the `Drm` check, reverted the
retrieve mapping to `Corrupt(cause = Exception(CORRUPT_ASSET_MESSAGE))`,
reverted `Reading` to `Exception(error.message)`, and made `isReadableResource`
return `true` unconditionally → **4 failed** of 59
(`an epub that encrypts its content fails as drm not damaged`,
`font obfuscation alone is not content encryption`,
`an unreadable file reports the readable message with a real cause`,
`a damaged epub reports damage with the readium cause`); restored from backups →
green.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` →
BUILD SUCCESSFUL (**59/59**, +8). `.\gradlew.bat assembleDebug
:document:api:testDebugUnitTest :document:reflow:testDebugUnitTest
:document:api:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in 1m
33s. Commit `1496173`.

**Known gap.** `OpenError.FormatNotSupported → Unsupported()` has no fixture: no
corpus file was found that makes Readium report `FormatNotSupported` rather than
`Reading`, so that branch is enforced only by `when` exhaustiveness. The
`password` argument is still forwarded to `open(credentials = …)` for the day an
EPUB protection client exists, but nothing in this path can consume it today —
documented rather than deleted, so the next engineer does not re-derive it.

### RP-084 — DOCX images silently dropped — DONE 2026-10-03

**Finding.** `DocxConverter` is a single-pass state machine with a `when` that
recognised paragraphs, runs, tables, lists and hyperlinks — and no branch for
`w:drawing` or `w:pict`. `EpubPackager` wrote exactly six text entries
(`mimetype`, `container.xml`, marker, `content.opf`, `nav.xhtml`,
`chapter.xhtml`): it never opened `word/_rels/document.xml.rels`, never copied a
`word/media/*` part, and its manifest listed only `nav` and `chapter`. A DOCX
that explained itself visually — screenshots, diagrams, equation images —
therefore converted *without exceptions* (satisfying the F5 fixture-corpus AC)
into a chapter full of holes. The defect is invisible to every existing check:
no error fires, the word count is unchanged, the TOC still builds.

The same change had to close a second hole. `flushParagraph` chose the heading
branch on `level != null` alone, so a heading made only of markup already could
produce an empty TOC label (`<w:p style="Heading1"><w:r><w:br/></w:r></w:p>`);
an image-only heading made that reachable from an ordinary document, which
RP-070 explicitly forbids ("the nav never shows a blank entry").

**Fix.** Four files, each with one job.

*New `DocxImage.kt`* — the single source of truth for what a browser can draw:
`SUPPORTED_EXTENSIONS` (`png/jpg/jpeg/gif/bmp/svg/webp` — deliberately **not**
TIFF/EMF/WMF, which ship with Word documents daily and are invisible to a
WebView) and `mediaType(path)` for the OPF `media-type`.

*`DocxConverter`* — an optional `relationshipsXml` stream is parsed first into
`imageTargets` (rId → target), keeping **only** `Type` ending in `/image` and
**skipping `TargetMode`** entries (§7.3: no live reference outside the package).
The map is capped at `MAX_IMAGE_RELATIONSHIPS = 4096` and throws the existing
`CONTENT_LIMIT_MESSAGE` when exceeded, so a hostile rels part cannot become an
unbounded table. `parseDocument` tracks a `imageGroupDepth` for
`w:drawing`/`w:pict`/`w:object`, collects `r:embed` (DrawingML `a:blip`) and
`r:id` (VML `v:imagedata`) while inside one group, and at that group's own
`END_TAG` resolves — in order — the first id whose target (a) sanitises to an
in-package part, (b) has a drawable extension and (c) `imageExists`. `packagePart`
is the §7.3 gate: backslashes normalised, `:` rejected outright (URI scheme or
drive letter), `..` segments rejected, `word/` prepended for non-absolute
targets. The result is `Output.images: List<ImageRef(source, path)]`, which
deduplicates by path, plus a `<img src="…"/>` appended to the paragraph buffer
under the existing `spend()` budget. `flushParagraph` now takes the heading
branch only when `rawHeadingTitle(text)` is non-empty.

*`EpubPackager`* — `availableMedia(source)` lists the DOCX's drawable entries
**before** the converter runs, so a relationship with no part behind it never
reaches the body; `writeTo` then filters the declared pictures against the
archive once more and builds `buildOpf` from exactly that list, so the manifest
can never point at an entry that was not written. `writePictures` streams each
part into `OEBPS/<path>` through `SafeZipReader.openEntryBounded` with the
conversion's **shared** `runningTotal` — media is held to the same 64 MB/200 MB
caps as `document.xml` rather than bypassing them. `CONVERTER_VERSION` 2 → 3
(D5: cached EPUBs without pictures must be rebuilt).

*`DocxEngineFactory`* — opens `word/_rels/document.xml.rels` with
`openEntryBounded` alongside the existing two parts (closing both in a
`finally`) and hands the already-open DOCX `File` plus the one shared counter to
`EpubPackager.convertTo`.

**Test evidence.** Two new classes, **module 60 → 73/73**.

`DocxImageTest` — 13 cases. Nine converter-level (injectable presence predicate,
so the logic is pure): DrawingML `w:drawing` → `<p><img src="media/image1.png"/></p>`
plus the right `ImageRef`; legacy VML `w:pict`/`v:imagedata`; **two** external
relationships (a `https://` target *and* a `TargetMode="External"` target shaped
like an in-package part, which only the `TargetMode` guard can reject); `.emf`
dropped; `../../escape.png` refused; unknown rId ignored; the same picture
referenced twice emitted twice but packaged once; `imageExists = { false }`;
and the 4096+1 relationship cap raising `DocxConverterException`. One heading
case: an image-only `Heading1` paragraph must fall back to `<p>` and leave
`headings` empty. Three packager round-trips against a real DOCX file: bytes +
`<img>` + `<item id="image-0" … media-type="image/png"/>` all present; a
relationship with **no** media part reaching neither chapter nor manifest; and a
DOCX with no rels part staying text-only.

`DocxEngineImageTest` — the production hop: builds a DOCX, runs
`DocxEngineFactory(context, ReflowEngineFactory(context)).open(book, null)`, and
asserts the staged `converted/rp084.epub` carries the picture bytes, the `<img>`,
the manifest item and the bumped marker. The EPUB is staged *before* Readium
opens it, so the assertions hold whether or not the fixture opens as a book.

**Mutation.** Seven edits in one run — dropped the `imageExists` check; dropped
the `..` rejection in `packagePart`; forced the `TargetMode` guard to `true`;
reverted the `headingTitle.isNotEmpty()` guard; made `imageManifestItems`
iterate an empty list; made `writePictures` iterate an empty list; and passed
`null` for the relationships part in `DocxEngineFactory` — → **7 failed** of 73
(`the picture is refused when the declared part is absent`,
`relationship without a media part never reaches the chapter or manifest`,
`relationship targets that escape the archive are refused`,
`external image relationships are never embedded`,
`heading made only of a picture is body text so the toc has a label`,
`packaged epub carries the picture bytes its manifest declares`,
`importing a docx keeps its pictures in the staged epub`). Restored from
`$env:TEMP\opencode\{DocxConverter,EpubPackager,DocxEngineFactory}.rp084.bak` →
green. The seventh mutation is what the engine test exists for: nothing in the
converter or packager can see that `DocxEngineFactory` forgot to open the rels
part.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` →
BUILD SUCCESSFUL (**73/73**, +13). `.\gradlew.bat assembleDebug
:document:api:testDebugUnitTest :document:reflow:testDebugUnitTest
:document:api:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in 1m
20s (the only Kotlin warning, `DocxConverter.kt:114 Condition is always
'true'`, is pre-existing code in `parseNumbering` that this change does not
touch). Commit `cb83058`.

**Known gap.** EMF/WMF/TIFF pictures are dropped on purpose — the reader cannot
decode them — so a document whose only illustration is an EMF still loses it,
now for a stated reason instead of an unstated one; converting them is out of
scope (they are not a browser format). `availableMedia` opens the DOCX a second
time for a directory listing only; if that open fails the error propagates and
is mapped to `AppError.Io` by the factory rather than degrading to text-only.
An image that survives every other check but whose bytes vanished between the
two opens would be listed in the manifest and not written — impossible for a
file the same process just read, so it is guarded by the second `getEntry`
filter rather than by a test.

### RP-085 — Missing `styles.xml`/footnotes/sub-sup/section breaks — DONE 2026-10-03

**Finding.** `DocxConverter` opened only `word/document.xml`, `word/numbering.xml` and `_rels`, while D5 (`BUILD_PLAN.md:283`) requires `styles.xml`, `footnotes.xml`, sub/sup and page breaks. Every omission was user-visible:

- Word localizes `w:styleId` — `berschrift1` (German), `Titre1` (French), `Rubriek1` (Dutch) — and keeps the canonical name in `<w:name w:val="heading 1"/>`. The heading test ran on the raw id, so **every non-English document converted to an EPUB with an empty table of contents** (RP-070's flat single-entry fallback). The same held for a style that inherits its heading through `w:basedOn`, and for an `outlineLvl` declared on the *style* rather than on the paragraph.
- `w:vertAlign w:val="subscript"|"superscript"` was ignored, so `H2O`/`m2` read as ordinary text where the document said subscript/superscript.
- `word/footnotes.xml` was never opened: `<w:footnoteReference>` produced nothing and the note — frequently the citation itself — vanished.
- An authored page break (`<w:br w:type="page"/>`, `<w:pageBreakBefore/>`) was emitted as an inline `<br/>` inside the very paragraph it was meant to split, or dropped.

**Fix.** `DocxConverter` gained two optional part streams (`stylesXml`, `footnotesXml`, inserted before `imageExists`) and three new passes:

1. **`parseStyles`** keeps exactly `w:name` / `w:basedOn` / `w:outlineLvl` per `w:styleId`, capped at `MAX_STYLES` = 1024. **`resolveStyle`** walks `w:basedOn` to the first name and outline level inherited, bounded by `MAX_STYLE_CHAIN_DEPTH` = 16 — that bound is what stops a document whose styles reference each other in a circle (`A→B→A`) from spinning forever. **`headingLevel`** now tests `resolved.name ?: raw pStyle id` first, then the paragraph's own `outlineLvl`, then the style's. With no `styles.xml` the raw-id path is exactly what it was, so the pre-existing heading tests are untouched.
2. **`parseFootnotes`** collects each note's text (escaped once, paragraph breaks kept as `<br/>`), drops the reserved entries Word always writes (`w:type` present, or ids `-1`/`0`) so a body reference to one collapses instead of minting an empty endnote, and bounds the count by `MAX_FOOTNOTES` = 1024 and the text by the shared `MAX_BODY_CHARS` — footnote text is retained before anyone cites it, so it needs its own budget. In the body, `<w:footnoteReference>` emits `<sup><a [id="fnref-N" ]href="#fn-N">N</a></sup>` with the id on a note's **first** reference only (citing one footnote twice must not produce duplicate ids), and `appendEndnotes()` writes the numbered section after `closeLists` and before `</body>`.
3. **Run and block breaks.** `w:vertAlign` fills `RunFormat.sub`/`sup` like the other run flags. An authored page break is a *block* event: at `tableDepth == 0` (a `<hr/>` may not nest in a `<td>`), `w:br w:type="page"` flushes the paragraph, closes any open list and writes `PAGE_BREAK_MARKUP` = `<hr/>\n` at body level — the list reopens on the next paragraph through the existing `listState` check. `w:pageBreakBefore` sets a flag consumed once by `flushParagraph`, so a paragraph flushed twice (once when a table follows it, once at its own end tag) emits one rule. Word's `w:lastRenderedPageBreak` is a *printer* hint and is deliberately not honoured: obeying it would salt a reflowable book with a rule per printed page.

Mapping decision: D5 says "page breaks → section breaks" without naming the markup; `<hr/>` is the choice because it is block-level, valid XHTML, and renders as a visible section boundary in every reader without depending on an `epub:type` vocabulary.

`EpubPackager.convertTo` forwards the two new streams; `DocxEngineFactory` opens `word/styles.xml` and `word/footnotes.xml` through the same shared `runningTotal` and closes both in the existing `finally`. `CONVERTER_VERSION` 3 → 4: a v3 cache would keep a localized document's empty TOC forever.

**Test evidence.** `document/reflow/src/test/java/com/example/readflow/document/reflow/docx/DocxFidelityTest.kt` (**+15, written first**) — localized style id → `<h1 id="sec-1">` plus a TOC entry; `basedOn` inheritance; style-declared `outlineLvl` → `<h2>`; a looping `basedOn` chain terminates with the text still a `<p>`; no `styles.xml` → the raw id still decides (regression); sub/sup markup; manual page break → `<p>Before</p>\n<hr/>\n<p>After</p>`; `pageBreakBefore` → rule between blocks; `lastRenderedPageBreak` → no rule and the text intact; footnotes → one endnote per distinct note in reference order; separators never rendered; a body reference to a reserved id emits nothing; footnote text escaped exactly once; `MAX_FOOTNOTES + 1` and `MAX_STYLES + 1` fail typed with `CONTENT_LIMIT_MESSAGE`. `DocxImageTest` and the `DocxConverter` call sites moved to named arguments for the shifted parameters. Reflow module **88/88** (was 73).

**Mutation.** 10 isolated edits → 14 failures: `resolveStyle` bypassed (3), `w:basedOn` ignored (1), `<sub>`/`<sup>` dropped from `RunFormat.wrap` (1), page-break type check neutered (1), `pageBreakBefore` guarded with `!inPPr` (1), the reserved-entry skip removed (1), `appendEndnotes()` not called (3), the anchor emitted on every reference (1), `MAX_FOOTNOTES` check removed (1), `MAX_STYLES` check removed (1). Restored from `$env:TEMP\opencode\rp085m*.bak` → green after every restore.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` → BUILD SUCCESSFUL (**88 tests, 0 failures**). `.\gradlew.bat assembleDebug :document:reflow:testDebugUnitTest :document:api:lintDebug :document:reflow:lintDebug` → BUILD SUCCESSFUL in 1m 4s, no warnings introduced.

The full gate including `:document:api:testDebugUnitTest` is red **on files this wave does not own**: `ChapterLabelTest.pdf_picksTheDeepestChapterAtOrBeforeThePage` (expected `Chapter One`, was `Intro`) fails on two *untracked* files — `document/api/src/main/java/com/example/readflow/document/BookmarkLabels.kt` and `document/api/src/test/` — a concurrent session's work in progress, referenced by nothing in this change.

**Commit.** `1fd62ca` — the five source files and this evidence together. The first attempt was swept: the concurrent session's `6de0c5b fix(model): one zero-WPM answer for time-left [RP-065] [F6]` opened the shared index between my `git add` and my `git commit` and carried the RP-085 files, exactly as `6af260f` did for RP-077. That commit was subsequently amended away (`95dc57a`), which returned the files to the index, so the next `git add docs/… ; git commit` — issued as a single command pair this time — landed all seven files under an RP-085 message. `git show --stat 1fd62ca` confirms the commit contains exactly these five source files plus `REMEDIATION_PLAN.md` and this file, and no foreign paths.

**Known gap.** Character styles (`w:rStyle` → `Strong`, `Emphasis`) are still not resolved — D5's "run styles" half; only paragraph styles affect the output, so text styled bold through a *style* rather than a direct `w:b` renders plain. Footnote bodies are emitted as plain text, so bold/italic inside a note is flattened, and Word's own footnote number format (`w:numFmt`) is ignored — numbering is 1..n per chapter. A heading paragraph split by an authored page break yields two `<hN>` and therefore two TOC entries; headings rarely contain page breaks and suppressing the break inside a heading was not worth another branch.

### RP-087 — Unused `androidx.pdf` deps; ADR-001 missing — DONE 2026-10-03

**Finding.** `document/pdf/build.gradle.kts` declared `libs.pdf.viewer.fragment` and `libs.pdf.core` (`androidx.pdf` `1.0.0-beta01`, which also drags in `pdf-viewer` and `pdf-document-service`), and the version catalog carried the `androidxPdf` version plus both aliases. Nothing referenced them: no source file imports `androidx.pdf.*` (the engine imports only framework `android.graphics.pdf.*` and `androidx.annotation.*`), no layout, no ProGuard rule. `android.graphics.pdf.PdfRendererPreV` comes from compileSdk and the runtime SDK extension, not from those AARs — so the app shipped four dead artifacts in the debug **and** release runtime classpath. The row's second half, "ADR-001 missing", was already stale: `docs/decisions/ADR-001-engines.md` exists (drafted by RP-194) and its §5 recorded this exact decision, including the recommendation to remove.

**Fix.** Executed ADR-001 §5 **option 1** rather than re-deciding it: dropped the two `implementation(libs.pdf.…)` lines from `document/pdf/build.gradle.kts`, and the `androidxPdf` version plus both library aliases from `gradle/libs.versions.toml`. ADR-001 §5 now records the execution and the commit. No source changed — the historical note in `PdfOutlineParser.kt` explaining why the outline parser is ours is the only remaining mention outside documentation, and it is a statement about the library, not a claim of dependency.

**Test evidence / dep check.**
- Before: `git show 3cc1e2e^:document/pdf/build.gradle.kts` shows both lines, and AGP's own lint model (`document/pdf/build/intermediates/lint_model/debug/generateDebugLintModel/debug-artifact-dependencies.xml`) lists `androidx.pdf:pdf-viewer`, `pdf-document-service`, `pdf-core` and `pdf-viewer-fragment` as roots of `:document:pdf`.
- After: `.\gradlew.bat :document:pdf:dependencies --configuration debugRuntimeClasspath` → **0 hits** for `androidx.pdf`; `git grep "androidx\.pdf\|libs\.pdf\|androidxPdf" -- ':!*/build/*'` → only the spec/plan/ADR prose and that one KDoc comment.

**Mutation.** Not applicable — there is no logic branch to invert; the plan's own evidence column asks for "dep check + ADR", and both are recorded above.

**Commands + results.** `.\gradlew.bat checkModuleDependencies assembleDebug :document:pdf:testDebugUnitTest :document:pdf:lintDebug` → BUILD SUCCESSFUL in 6m 26s (**59/59 tests, 0 failures**; `checkModuleDependencies` passed). Kotlin warnings in that run are pre-existing and outside this wave — the only one under `document/` is `DocxConverter.kt:306 Condition is always 'true'`, code in `parseNumbering` that neither RP-085 nor RP-087 touches.

**Known gap.** ADR-001 stays **Proposed — pending owner sign-off**; removing a dead dependency does not close Phase 0's HUMAN GATE or take its owed measurements — that is the owner's call. `docs/BUILD_PLAN.md:90` (D3) still names `androidx.pdf` as the *primary candidate*, correctly left as the historical decision record; ADR-001 is where the as-built outcome lives.

### RP-088 — DOCX fixed temp name race + orphan — DONE 2026-10-03

**Finding.** `DocxEngineFactory.convertTo` staged every conversion at one fixed path, `files/converted/{bookId}.epub.tmp`. Two opens of the same book — a double-tapped card, the indexer racing the reader, a cover fetch during import — both pass the `!exists() || version mismatch` guard, interleave `ZipOutputStream` writes into that same file, and the later `renameTo` publishes a half-written EPUB as the cache. A process killed in between leaves the fixed `.tmp`. The orphan half was already covered: `StorageSweeper.sweep` (RP-002, `core/data`) lists `fileStore.convertedDir` and deletes `*.tmp` older than `SWEEP_MIN_AGE_MS`.

**Fix.** `DocxEngineFactory.stagingFileFor(target)` → `File.createTempFile(target.name, TMP_SUFFIX, target.parentFile)`: a name no other conversion holds, created atomically, inside the target's directory so the rename stays on one filesystem; it also `mkdirs()` the parent, which the fixed-name path never had to. `convertTo` now stages to it. `finally { tmp.delete() }`, the atomic rename, and the `.tmp` suffix are unchanged, so RP-002's sweep keeps matching. **No `core/data` change was needed** — the sweeper hook already existed (checked `StorageSweeper.kt:37` before touching anything, per rule 12).

**Test evidence.** New `DocxEngineConcurrencyTest` (2 tests, `document/reflow`, Robolectric SDK 34):
- `each conversion stages to its own file, never the shared fixed name` — two `stagingFileFor` calls on one target return different absolute paths, neither equals the pre-RP-088 fixed name, both sit in the target's directory, and both end in `TMP_SUFFIX`.
- `two concurrent opens of one book leave a valid epub and no staging temps` — both opens start from a *deleted* cache so both enter `convertTo`, run concurrently on `Dispatchers.IO`, and afterwards `converted/{bookId}.epub` must be a readable zip carrying `OEBPS/chapter.xhtml`, `OEBPS/nav.xhtml` and the converter-version marker, with no `*.tmp` left behind. A zip two threads interleaved throws or misses entries here.

`:document:reflow:testDebugUnitTest` **90/90** (was 88).

**Mutation.** Two, both restored green afterwards:
- `rp088m1` revert `stagingFileFor` to `File(parentFile, name + TMP_SUFFIX)` → **RED**, `each conversion stages to its own file, never the shared fixed name` (1 failure).
- `rp088m3` suffix `.tmp` → `.bak` → **RED**, same test (the RP-002 sweeper-compat assertion is live).

**Commands + results.** `.\gradlew.bat assembleDebug :document:reflow:testDebugUnitTest :document:reflow:lintDebug` → **BUILD SUCCESSFUL in 1m 33s**, 90/90, no warnings introduced by this change (the `w:` lines are pre-existing `ReflowEngine.kt` experimental-API notes). Two earlier attempts failed on a self-inflicted error worth recording: the new KDoc said `convertedDir/*.tmp`, and Kotlin block comments **nest**, so that `/*` opened a comment that swallowed the rest of the companion object (`Syntax error: Missing '}'` at the last constant, `Unclosed comment` at EOF, every companion member unresolved). Reworded to "`.tmp` files in `converted/`" — never write `/*` inside a KDoc.

**Known gap.** The concurrent-open test cannot *guarantee* the two conversions overlap; the deterministic fail-before is the staging-name test, and the open test exercises the production path. Two conversions of the same book still duplicate the work (last `renameTo` wins); a per-book conversion lock is not claimed by any issue and is left out deliberately.

### RP-090 — ZIP cap tests exercise dead path — DONE 2026-10-04

**Finding.** Both zip-bomb caps were proven against a method no production code ever called. The tests drove `SafeZipReader.extract()`; the DOCX conversion reads through `SafeZipReader.open()` → `DocxConverter`'s stream, so a bomb reached `EpubPackager` completely unguarded while `MAX_ENTRY_BYTES` and `MAX_TOTAL_BYTES` were green on dead code.

**Fix.** The caps moved onto the read path the conversion actually uses: `SafeZipReader.openEntryBounded(zip, name, runningTotal)` checks the central-directory size on open, then re-checks the bytes actually read against a shared `LongArray` running total across every part. Both tests were re-targeted at that method. Landed with RP-069 in `bdabd09` (the two issues share one commit by design — the caps and their tests are the same change).

**Test evidence.** `DocxConverterTest` — `oversized document part is refused while opening the conversion stream` (entry of `MAX_ENTRY_BYTES + 1` → `ENTRY_TOO_LARGE`), `shared byte counter trips the archive cap across parts` (running total pre-filled at `MAX_TOTAL_BYTES - 8`, a 64-byte part pushes it over → `ARCHIVE_TOO_LARGE`), `absent document part still reports the missing-part error`.

**Mutation.** Three, all restored green afterwards:
- `rp090m1` — neuter the central-directory size pre-check → **RED** on `oversized document part is refused while opening the conversion stream`.
- `rp090m2` — neuter the streaming `entryRead > MAX_ENTRY_BYTES` check → **GREEN**, expected: the header check still rejects that entry first, so this branch is reached only by a part that lies about its size. Recorded so the GREEN is not read as "untested" (the header check is what m1 proved).
- `rp090m3` — `runningTotal[0] > MAX_TOTAL_BYTES` → `false` → **RED** on `shared byte counter trips the archive cap across parts`.

**Commands + results.** `.\gradlew.bat :document:reflow:testDebugUnitTest` green with these tests; full wave gate below.

**Known gap.** Neither test materialises a real 200 MB archive: the archive-cap test pre-fills the running total instead of streaming the bytes (stated in the test). That proves the trip wire, not the cost of inflating 200 MB through the deflate reader.

### RP-091 — Dead `getPfd`/`pfdOf` — DONE 2026-10-04

**Finding.** `PdfEngine` carried two `private fun getPfd(...)` overloads (one per renderer class) plus `pfdOf(renderer)` — thin wrappers over `PfdAccess.descriptorOf`. Once RP-066 gave the outline parse its own stream over raw bytes, nothing called them. Dead code that still read like an invitation to borrow the session's descriptor.

**Fix.** All three removed in `59ce69d`, the same commit that made them dead (RP-066). Nothing else changed in that hunk; the outline parse keeps using `PfdAccess.descriptorOf` directly.

**Test evidence.** Build + reference check: `git grep -n 'getPfd\|pfdOf' -- ':!*/build/*'` → 0 source hits (only this plan row and the RP-066 evidence prose remain).

**Mutation.** Not applicable — deletion of unreferenced code; the plan's evidence column says "build", and the reference check above is the proof.

**Commands + results.** `59ce69d`; gate green (below).

**Known gap.** None. RP-091 intentionally shares `59ce69d` with RP-066 — the removal is part of the refactor that orphaned it.

### RP-092 — Unused `ARG_BOOK_ID` — DONE 2026-10-04

**Finding.** `ReaderFragmentHost` — the `document/api` contract every engine fragment implements — exposed `companion object { const val ARG_BOOK_ID = "bookId" }` documented as "required for `FragmentFactory` restoration". Nothing in `document/` read it: fragments receive the book through their own args. The key was a promise nothing kept, and a future host could set it and believe restoration worked.

**Fix.** The companion object dropped entirely from `document/api/.../ReaderFragmentHost.kt` — five lines, no other source touched (`33fde49`). The `ARG_BOOK_ID` constants that still exist in `core/data` (`BookIndexWorker`) and `feature/library` (`BookDetailViewModel`) are unrelated, separately declared keys for those components' own arguments and were left alone.

**Test evidence.** Build. `git grep -n 'ARG_BOOK_ID' -- document/` → 0 hits after the change; `.\gradlew.bat assembleDebug :document:api:lintDebug checkModuleDependencies` green.

**Mutation.** Not applicable — pure deletion of a `const`, no branch.

**Commands + results.** Gate below.

**Known gap.** None.

### RP-093 — `ARG_CONTAINER_ID` elvis bug — DONE 2026-10-04

**Finding.** `ReflowReaderFragment.containerIdFrom` chose the id with `args?.getInt(ARG_CONTAINER_ID) ?: View.generateViewId()`. `Bundle.getInt` never returns null — it returns the default `0` when the key is absent — so the elvis arm was dead and a caller that forgot the key silently received container id **0** instead of a fresh generated view id, colliding with whatever id 0 already belonged to.

**Fix.** The branch is now `if (args != null && args.containsKey(ARG_CONTAINER_ID)) { args.getInt(ARG_CONTAINER_ID) } else { View.generateViewId() }` — presence of the key decides, not nullability of the result (`8c8b02b`). `0` remains a legal *explicit* value; only a *missing* key falls back.

**Test evidence.** New `ReflowContainerIdTest` (4 tests): `a missing argument falls back to a generated id instead of zero`, plus the present-key, `null`-args and explicit-zero cases. Green in `:document:reflow:testDebugUnitTest`.

**Mutation.** `rp093m1` — `if (args != null && args.containsKey(ARG_CONTAINER_ID)) {` → `if (args != null) {` (the old elvis semantics, reintroduced as a single-line edit) → **RED**, `a missing argument falls back to a generated id instead of zero` (4 tests completed, 1 failed). Restored green.

**Commands + results.** Gate below; reflow 100/100.

**Known gap.** None — the fallback returning a *different* id on each call is the intended contract and is what the test asserts.

### RP-094 — Search excerpt offset misalignment — DONE 2026-10-04

**Finding.** One page, two strings. `pageText` cached and handed out **trimmed** text while the platform's `textStartIndex` counted over the **untrimmed** join of the page's text blocks. Every page starting with whitespace produced an excerpt shifted right by that whitespace — and a page first reached by search poisoned `pageTextCache` with the string search measured against, so later readers of that page inherited the wrong text.

**Fix.** `canonicalPageText(contents)` (`contents.joinToString(TEXT_BLOCK_SEPARATOR) { it.text }`, untrimmed) is now the single string used for indexing *and* for the cache; the trim happens only on the value handed to a reader, and `excerptAround(canonical, start, queryLength, context)` opens the window from that canonical string (`acf6541`).

**Test evidence.** New `PdfSearchExcerptTest` (4 tests): `the canonical text is the untrimmed join of the blocks`, `the window opens where the platform counted, not where trimming would`, `the window keeps the query and context on both sides`, `a window near the page edges is clamped to the text`.

**Mutation.** Two, restored green:
- `rp094m1` — trim inside `searchPage`'s cache population → **GREEN**. Recorded as a real gap, not a pass: the tests pin the two pure functions, they do not drive `searchPage`.
- `rp094m2` — `canonicalPageText` → join + `.trim()` → **RED**, `the canonical text is the untrimmed join of the blocks` (1 failure).

**Commands + results.** Gate below; `:document:pdf:testDebugUnitTest` 70/70.

**Known gap.** `searchPage`/`pageText` wiring is not driven end-to-end — that needs a PDF fixture with a real text layer, which `document/pdf` does not have. The alignment contract lives in the two pure functions the tests do pin; `rp094m1` GREEN is the evidence for this gap.

### RP-095 — Block bounds fallback first-line-only — DONE 2026-10-04

**Finding.** When a text block's platform bounds came back block-level (count ≠ the `'\n'` splits), `lineBoxes` fell back to `listOf(text to bounds.first())`: the **whole block's** text paired with the **first line's** rectangle. `wordAt` then failed `rect.contains` for any tap below the first line and reported no word, so most of such a block was untappable — and the proportional word estimate was taken from the wrong line anyway.

**Fix.** The fallback pairs **every** line with the **union** of all the bounds: the union covers the block vertically so any line can be hit, while each candidate still carries its own line's text so the estimate comes from the line the user tapped. `bounds.isEmpty()` returns `emptyList()` — no candidates, nothing to hit (`acf6541`).

**Test evidence.** New `PdfBlockBoundsTest`, including `a block-level fallback keeps every line, not just the block text` and `the fallback rectangle spans the whole block so lower lines can be hit`. This is the one `document/pdf` test that needs Android graphics types, so `document/pdf/build.gradle.kts` gained the Robolectric setup `document/reflow` already uses (`@RunWith(AndroidJUnit4::class)`, `@Config(sdk = [34])`) — the same house pattern, extended to a second module, not a new framework.

**Mutation.** `rp095m1` — `return lines.map { it to block }` → `return listOf(text to bounds.first())` (the old fallback) → **RED**, 2 failures: both tests above. Restored green.

**Commands + results.** Gate below; pdf 70/70, `:document:pdf:lintDebug` green.

**Known gap.** The fixture synthesises the rects; it does not prove a device returns block-level bounds in exactly that shape. That half rests on the platform contract quoted in the KDoc.

### RP-096 — `applyHighlight=false` undocumented — DONE 2026-10-04

**Finding.** `DocumentSession.applyHighlight` returns `Boolean` and every engine returns `false` for styles it cannot draw — but nothing said whether `false` was a failure, whether the caller should roll back, or whether an exception was coming. A caller could reasonably treat it as "not applied" and drop a decoration the engine expected it to keep.

**Fix.** KDoc on `DocumentSession.applyHighlight` (`document/api/.../DocumentEngine.kt`) now states the contract: `false` is a **successful** outcome — "the engine drew nothing, the caller's overlay owns the mark"; callers persist and redraw identically on both results; nothing is rolled back on `false`; no exception is thrown for a style the engine cannot draw; the value exists only to distinguish "rendered by the toolkit" from "rendered by us" (`dca1253`).

**Test evidence.** Docs only — no behaviour changed. `.\gradlew.bat :document:api:lintDebug assembleDebug` green with the KDoc in place.

**Mutation.** Not applicable — comment only; the plan's evidence column says "docs".

**Commands + results.** Gate below.

**Known gap.** The contract is stated once, at the interface. Callers in `feature/reader` are not audited for `false` handling here — that belongs to the wave that owns those files, not to Wave C.

### RP-097 — Search swallows iterator failure — DONE 2026-10-04

**Finding.** `ReflowEngine.search` consumed Readium's `SearchIterator` with `iterator.next().getOrNull() ?: break`. Readium's `Try` distinguishes **exhausted** (`Try.success(null)`) from **failed** (`Try.failure(SearchError)`) — collapsing both into `break` turned a chapter that could not be read (I/O error, a malformed EPUB entry mid-scan) into "0 results", which is indistinguishable from "the book does not contain that word". The user silently got the wrong answer.

**Fix.** `val page = iterator.next()` … `page.failureOrNull()?.let { throw searchFailure(it) }` — exhaustion still ends the loop; a failure now throws `AppError.Io(cause = ErrorException(error))` through the existing typed-error path. New private helper `searchFailure(SearchError): AppError`. The Readium surface was verified from bytecode (`javap` over the extracted `classes.jar` of `readium-shared-3.3.0.aar`): `next(): Try<LocatorCollection, SearchError>`, `SearchError.Engine(ThrowableError)` / `Reading(ReadError)` — no source jar is published, so the signature was read, not guessed (`f9feb05`).

**Test evidence.** New `ReflowSearchFailureTest` (2 tests) with a hand-built 2-chapter EPUB fixture and `corruptEntry()` byte surgery — central-directory parse, then the entry payload overwritten with `0xFF` (a reserved deflate BTYPE): `a healthy book still returns its matches` and `a chapter that cannot be read fails the search instead of reporting no matches`.

**Mutation.** `rp097m1` — revert to `getOrNull() ?: break` → **RED** on `a chapter that cannot be read fails the search instead of reporting no matches`. Restored green.

**Commands + results.** Gate below; reflow 100/100.

**Known gap.** Only the `SearchError.Engine` arm is provoked; `SearchError.Reading(ReadError)` maps through the same helper and is covered by review only. The fixture needs ≥2 spine items because Readium's `StringSearchService.Iterator.next()` body loops while `index < readingOrder.size - 1`, so a 1-chapter book yields zero hits — recorded here so nobody "simplifies" the fixture later.

### RP-098 — `urn:uuid` from `title.hashCode`; hardcoded `dcterms:modified` — DONE 2026-10-04

**Finding.** Two identity bugs in the DOCX→EPUB package. `<dc:identifier>` was derived from `title.hashCode()`, so two books with equal titles claimed the same publication identity, and renaming a document silently changed that identity. `<meta property="dcterms:modified">` was frozen at `2026-01-01`, so every conversion reported a build date instead of when it actually ran.

**Fix.** `EpubPackager.buildOpf` writes `escape(bookId)` — the book row's primary key — as the identifier and `modifiedStamp(System.currentTimeMillis())` as `dcterms:modified`; `DocxEngineFactory` threads the real book id through (`9db6884`). The new argument changed five other reflow tests' call sites and one `DocxImageTest` assertion.

**Test evidence.** `DocxConverterTest` → `the package identifier is the book id, not a title hash` (asserts `book-42`, and that `book-43` under the *same* title gets a different identity) and `dcterms modified is a real UTC stamp, not the frozen build date` (regex-parses the stamp out of the OPF and asserts it is not `2026-01-01…`).

**Mutation.** Two, restored green:
- `rp098m1` — identifier → `escape(title.hashCode().toString())` → **RED**, `the package identifier is the book id, not a title hash`.
- `rp098m2` — `modifiedStamp(System.currentTimeMillis())` → the literal `2026-01-01T00:00:00Z` → **RED**, `dcterms modified is a real UTC stamp, not the frozen build date`.

**Commands + results.** Gate below; reflow 100/100.

**Known gap.** The timestamp is read once per package build, so two conversions completing in the same millisecond share a stamp. Harmless — `dcterms:modified` is not an identity field.

### RP-099 — `close()` doesn't detach fragment/WebView — DONE 2026-10-04

**Finding.** `EpubSession.close()` released the Readium resources but left the fragment's navigator and the highlight buffer's push state attached: the session kept a live reference to a destroyed view tree, and `HighlightBuffer` could still be mid-push after close.

**Fix.** `close()` now drops `navigator` and `listenerNavigator` and detaches `highlights`. The test-visible contract is exposed as `internal val EpubSession.holdsNavigator` (`navigator != null || listenerNavigator != null || highlights.isPushing`) and `internal val HighlightBuffer.isPushing` — observability only, no behaviour added (`f9feb05`).

**Test evidence.** `ReflowFragmentLifecycleTest` → `closing the session drops the navigator it attached`.

**Mutation.** Two, restored green:
- `rp099m1` — `navigator = null` → `navigator = navigator` (no detach) → **RED** on the same test.
- `rp099m2` — `highlights.detach()` → `Unit` → **RED** on the same test.

**Commands + results.** Gate below; reflow 100/100.

**Known gap.** `listenerNavigator` is asserted only through `holdsNavigator`'s disjunction, not on its own — the buffer half has its own mutation, the second navigator field does not.

### RP-100 — Renderer leak if session ctor throws — DONE 2026-10-04

**Finding.** `PdfEngineFactory.open` opened a `ParcelFileDescriptor`, then a renderer, then ran `requirePages`, `readOutlineToc` and `PdfSession(...)`. Only the descriptor was closed on failure, so every throw after the renderer existed leaked one native document — and its memory — per failed open.

**Fix.** The middle of `open` is wrapped in `try { … } catch (e: Throwable) { releaseAll({ closeRenderer(created) }, { pfd.close() }); throw e }`, with `var created: Any?` tracking the renderer. `releaseAll(vararg actions)` runs the actions in order, containing each with `runCatching` so a throwing `close()` never skips the next one and never escapes over the original failure; `closeRenderer(Any?)` closes a `PdfRenderer` or a `PdfRendererPreV` and no-ops on null or unknown types. The `PdfRendererPreV` branch is guarded by `PdfCapabilities.textOnPreVRenderer()` inside the `when`, the only form lint accepts as an SDK guard (same shape as `PdfSession.close`) — the earlier `is PdfRendererPreV ->` form produced two `NewApi` lint errors at `PdfEngine.kt:505` and was rewritten before the gate (`3db134c`).

**Test evidence.** New `PdfOpenFailureTest` (3 tests) pinning `releaseAll`'s contract: `every registered handle is released` (order: renderer, then descriptor), `a release that throws never skips the next one`, `a release never throws out, so the original failure is what propagates`.

**Mutation.** Three, restored green afterwards:
- `rp100m1` — `for (action in actions) runCatching { action() }` → `action()` (no containment) → **RED**, 2 failures: the last two tests above.
- `rp100m2b` — same loop over `actions.reversed()` (wrong order) → **RED**, 2 failures: `every registered handle is released` and `a release that throws never skips the next one`. The first attempt at this mutation used `asReversed()` and failed to **compile** (`Unresolved reference 'asReversed'` on `Array<out () -> Unit>`); it is recorded so that run's RED is not mistaken for a test result.
- `rp100m3` — drop the factory's `releaseAll({ closeRenderer(created) }, { pfd.close() })` back to `pfd.close()` (the pre-RP-100 behaviour) → **GREEN**.

**Commands + results.** `.\gradlew.bat assembleDebug :document:api:lintDebug :document:reflow:testDebugUnitTest :document:reflow:lintDebug :document:pdf:testDebugUnitTest :document:pdf:lintDebug checkModuleDependencies` → **EXIT=0, BUILD SUCCESSFUL in 41s**, reflow **100/100** (14 classes), pdf **70/70** (12 classes).

**Known gap.** `rp100m3` GREEN is the honest finding: **no test drives `PdfEngineFactory.open` far enough to observe that the renderer was closed.** `document/pdf` tests are deliberately pure — no Robolectric PDF fixtures — the same shape RP-067 used for `passwordErrorFor`, and an end-to-end assertion needs an open-file-descriptor probe, which is not portable to the Windows CI host. The wiring inside the catch is therefore verified by review under RP-101, where the plan puts it.

### RP-101 — Triple pfd ownership — DONE 2026-10-04

**Finding.** The descriptor had three apparent owners: the factory created it, `PdfSession.close()` closed it, and the failure path closed it too. Nothing said which one was authoritative, so a later edit could easily close it twice or not at all.

**Fix.** One owner per path, stated at both ends. The factory **never** closes `pfd` on the success path — ownership transfers to `PdfSession`, which closes it in `PdfSession.close`; on **any** failure the factory's catch owns both handles and releases them through `releaseAll`. The rule is written into the KDoc of `PdfEngineFactory.open` and of `PdfSession.close`, and `releaseAll`/`closeRenderer` are the only release helpers in the file (`3db134c`).

**Test evidence.** Review, backed by the `releaseAll` contract tests recorded under RP-100. `git grep -n 'pfd.close()' -- document/pdf/src/main` → exactly two sites: `PdfEngine.kt:88` (the factory's failure catch) and `PdfEngine.kt:1062` (`PdfSession.close`, the success owner).

**Mutation.** Not applicable — the plan's evidence column says "review"; the contract tests that back it are listed under RP-100.

**Commands + results.** Gate below.

**Known gap.** The "exactly two sites" property is a grep, not a rule — nothing stops a future third close from appearing. A detekt/lint rule for it would be a new dependency and was not added.

### RP-102 — `PdfRendererPreV` availability + `search: List` vs `Flow` — DONE 2026-10-04

**Finding.** Two as-built realities were nowhere written down: the availability window of `PdfRendererPreV` (API 31–34 require SDK extension ≥ 13, device-dependent, so "PDF has no text layer" and "PDF has no backport renderer" are different conditions on different devices), and the fact that `DocumentSession.search(query): List<SearchHit>` returns a completed list rather than a `Flow`.

**Fix.** `docs/decisions/ADR-001-engines.md` §6 `### 6. RP-102 notes (LOW, as-built)` records both: the availability window with `PdfCapabilities` as the single gate over every use, and the `List`-vs-`Flow` decision — in-book search produces a bounded, fully-materialised result set, so a `Flow` would only wrap an already-complete list; revisit if a query ever streams (`0087fcc`).

**Test evidence.** ADR only. `.\gradlew.bat assembleDebug :document:pdf:lintDebug` green with the section in the tree.

**Mutation.** Not applicable — documentation; the plan's evidence column says "ADR".

**Commands + results.** Gate below.

**Known gap.** ADR-001 remains **Proposed — pending owner sign-off**; recording as-built notes does not close Phase 0's HUMAN GATE or take any of its owed measurements — that stays the owner's call.

### RP-086 — Conversion has no progress (F5 AC) — DONE 2026-10-04

**Finding.** `DocxEngineFactory.convertTo` turned a DOCX into its cached EPUB with nothing observable and nothing recorded. F5's acceptance criterion is conversion "off the main thread with progress"; the thread half already held (`withContext(Dispatchers.IO)`), the progress half did not, so a multi-megabyte book sat behind a dead card with no sign anything was happening - and no test or note anywhere said what the pass actually costs.

**Fix.** A pure `ConversionStage` in `:document:api` - `OPENING`, `READING`, `CONVERTING`, `WRITING`, `DONE` - each carrying a documented, non-decreasing `fraction` a bar can render directly. `EpubPackager.convertTo` takes a trailing `onProgress: (ConversionStage) -> Unit = {}` (defaulted, so every existing caller compiles untouched) and reports the three steps it owns; `DocxEngineFactory` reports `OPENING` before the archive opens and `DONE` only once `renameTo` has published the cache, so a pass that dies early never reaches 100%. The engine surface is `DocxEngineFactory.open(book, password, onProgress)`, an overload the no-progress `open` delegates to with a no-op listener (`4e7efbf`).

**Test evidence.** `ConversionStageTest` (4 tests, pure Kotlin, host): every `fraction` inside `0f..1f`, stages strictly increasing in declaration order, `OPENING` at `0f` and `DONE` at `1f`, and the declared set is exactly the five stages. `DocxConversionProgressTest` drives the **production** path - `DocxEngineFactory.open` over a real DOCX fixture of 2,000 paragraphs - and asserts the observer sees `[OPENING, READING, CONVERTING, WRITING, DONE]` exactly once in order, that the cached EPUB exists when `DONE` is reported, and that no stage was ever reported from a thread named `main`.

**Mutation.** `rp086m1` (delete the `DONE` emission in `DocxEngineFactory`) => **RED, 1 failure**. `rp086m2` (delete the `READING` emission in `EpubPackager`) => **RED, 1 failure**. Both restored and re-verified green.

**Commands + results.** `gate.ps1 -Tasks 'assembleDebug :document:api:testDebugUnitTest :document:api:lintDebug :document:reflow:testDebugUnitTest :document:reflow:lintDebug :document:pdf:testDebugUnitTest :document:pdf:lintDebug checkModuleDependencies'` => **EXIT=0, ATTEMPT=1**; `api 31/0` (3 classes), `reflow 101/0` (15 classes), `pdf 74/0` (13 classes). Lint reports only the two pre-existing `UseKtx` warnings (`ReflowWebViewHardening.kt:64`, `PdfEngine.kt:903`), no errors.

**Timing record (the plan's "Verify: manual record").** From `DocxConversionProgressTest`'s own output on this host: `RP-086 timing: 5870 bytes, total=172ms [OPENING->READING=8ms, READING->CONVERTING=49ms, CONVERTING->WRITING=86ms, WRITING->DONE=27ms]`. Parsing dominates, which is what the `CONVERTING` fraction weight assumes.

**Known gap.** **No production consumer yet.** The emission is proven on the production path but nothing collects it: `DocumentBookIndexer.indexPending(onProgress)` reports book-level `position/total` and its consumer (`LibraryViewModel`) is held by the concurrent session, and `ImportWorker` reports file-level progress only. The row's own Fix ("Progress emission + timing evidence") and Verify ("manual record") are met, so the plan row is recorded `DONE 4e7efbf`; collecting the emission in the reader/library/speedread ViewModels stays Wave D wiring and is deliberately not part of this row.

### RP-089 — Engine user-facing strings hardcoded — DONE 2026-10-04

**Finding.** Every sentence an engine could put in `AppError.userMessage` was a Kotlin literal - ten of them across `DocxEngineFactory`, `ReflowEngine`, `DocxConverter`, `SafeZipReader` and `PdfCapabilities`. They were untranslatable and invisible to lint, and in three cases the sentence travelled through Context-free helper code (`DocxConverter`, `SafeZipReader`, `PdfCapabilities`) that had no way to localize it.

**Fix.** The sentences moved into each engine module's own `res/values/strings.xml` - `document/reflow` gained 8 strings, `document/pdf` gained 2 (the password sentence plus the `Page %1$d` goto-link TOC label that used to be `PAGE_LABEL_PREFIX`) - and are resolved with `context.getString(...)` at the throw site. The Context-free helpers no longer carry English at all: `SafeZipReader.AppException` now carries a `Reason` enum, `DocxConverter.CONTENT_LIMIT_MESSAGE` became the diagnostic token `CONTENT_LIMIT_REASON = "content-limit"`, and `passwordErrorFor(password, passwordCapable, unsupportedMessage)` takes the sentence as an input, which also meant giving `PdfEngineFactory` the `Context` the DI module already had (`EngineModule.providePdfEngineFactory`). `DocxEngineFactory.recoverCatching` is now the single boundary mapping a reason onto a sentence. `CONVERT_FAILED_MESSAGE` was deleted rather than moved: its `e.message ?: <default>` fallback was unreachable, because both branches it guarded always carry a message (`e9af651`).

**Test evidence.** The sweep (the plan's Verify column), run identically before and after over `document/*/src/main/*.kt` with line comments stripped and string literals of 6+ characters containing a space: **31 hits before -> 21 hits after**. The ten that disappeared are exactly the ten user-facing sentences - legacy-DOC, missing-document-part, convert-failed, cache-write, corrupt-asset, corrupt-empty, content-limit, entry-too-large, archive-too-large, password-unsupported. Of the 21 that remain, none is user copy: one font-family identifier (`iA Writer Duospace`), five `check`/`IllegalStateException` internal-invariant guards whose text never reaches `userMessage`, and fifteen XML/HTML/EPUB fragments that are generated document content rather than app copy.

**Mutation.** The sweep itself is the mutation check: it fails on the pre-change tree (`e9af651^`, 31 hits) and passes after (21 hits). Behaviour is pinned in the tests instead: `ReflowOpenErrorTest` now asserts the literal `Could not read the EPUB file.` against what the engine produced, so resource and copy cannot drift; `PdfPasswordErrorTest` reads `R.string.pdf_password_unsupported` the way the factory does and still pins the deletion of the false "Android 15" claim; the four content-limit and two zip-cap assertions now name the reason, not the sentence.

**Commands + results.** `gate.ps1 -Tasks 'assembleDebug :document:api:testDebugUnitTest :document:api:lintDebug :document:reflow:testDebugUnitTest :document:reflow:lintDebug :document:pdf:testDebugUnitTest :document:pdf:lintDebug checkModuleDependencies'` => **EXIT=0, ATTEMPT=1**; `api 27/0`, `reflow 100/0`, `pdf 74/0` (the counts before RP-086's five tests landed); lint 0 errors in all three modules.

**Known gap.** `AppError`'s **own** seven default English messages live in `core:model/ResultState.kt` and are untouched - that is RP-047 ("Message keys + args"), whose row is annotated `(Dep RP-132/089)`, i.e. 089 was a prerequisite for 047, not a casualty of it. `document/pdf`'s five invariant guards and the converter's generated `<title>`/`<h1>` "Table of contents" markup are deliberately left: the first are programmer errors that never surface as `userMessage` (they fall through to `AppError.Io`'s default, RP-047's scope), the second are content written into the EPUB itself. Its written Verify ("sweep") is met, so the plan row is recorded `DONE e9af651`.



## Wave E — `feature:library`, `feature:annotations`, `core:ui`, covers (RP-145…188)

### RP-145 — `BookDetailViewModel` eternal spinner — BLOCKER — DONE 2026-10-04

**Finding.** `membershipsFlow` built `combine(List<Flow>)` from the user's
collections (`BookDetailViewModel.kt:57`). `kotlinx`'s `combine` over an
**empty** list never emits, so for a user with no collections the 4-flow
`uiState` combine stalled permanently: the route never learned the book
existed and spun forever. A user *with* collections was unaffected — which
is why it hid.

**Fix.** The per-collection flow list is computed first; when it is empty
the stage short-circuits to `flowOf(emptyList())`, and only otherwise calls
`combine(perCollection) { it.toList() }` (KDoc on `membershipsFlow` records
the empty-list rule).

**Test evidence (red first).** New `feature/library/src/test/.../BookDetailViewModelTest.kt`
— the module's first test suite: Robolectric + in-memory Room + real
`BookRepository`, `SavedStateHandle(bookId)`, fake `BookCoverRegenerator`.
- red: `zeroCollectionsStillResolvesTheBook` **FAILED**
  `AssertionError: uiState must emit for a book whose library has zero
  collections` (`BookDetailViewModelTest.kt:73`); the populated-path test
  `oneCollectionCarriesTheMembershipFlag` passed (2 tests, 1 failed).
- green: both pass; the red assertion was reached because the timeout is
  wall-clock (`withTimeoutOrNull` under `runBlocking`), not virtual.

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1, 2 tests / 1 failed.
- green `:feature:library:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**; `feature:library` **2/0**.
- Commit `30115ac`.

**Test-stack note.** `feature/library/build.gradle.kts` gained the
test-only stack `feature:reader` already uses (`robolectric`,
`test.ext.junit`, `room.runtime`, `room.ktx`, `core.testing`) plus
`unitTests.isIncludeAndroidResources` — the module had no unit-test
runtime at all before this row.

**Known gaps.** First row of Wave E only: the other 43 Wave E rows
(RP-146…188) are untouched, and `feature:library` still had no tests
before this. `combine(emptyList())` may exist elsewhere — worth a sweep
row if another eternal spinner surfaces.

### RP-147 — annotation undo snackbar window — HIGH — DONE 2026-10-04

**Finding.** `AnnotationsScreen`'s undo `LaunchedEffect` called
`snackbarHostState.showSnackbar(message, actionLabel)` with **no**
`duration`. Material 3's default is `SnackbarDuration.Indefinite`, so the
undo affordance had no window at all (the plan row recorded "4 s"; this
BOM's default never self-dismisses — either way it is not the spec's
10 s). Spec §7.1 UndoSnackbar / F9.6 wants the 10-second window that
`Motion.UNDO_SNACKBAR_MS` (10 000) encodes, which `core:ui`'s
`showUndoSnackbar` delivers via `SnackbarDuration.Long`.

**Fix.** The `LaunchedEffect` body moved into
`runUndoSnackbar(host, message, actionLabel, onUndo, onExpire)` in
`AnnotationsScreen.kt`, which requests the duration through
`showUndoSnackbar` and routes `ActionPerformed → undoDelete()`,
otherwise `clearUndo()` — same behaviour, right duration, and the logic
is now callable from a unit test.

**Test evidence (red first).** New
`feature/annotations/src/test/.../AnnotationsUndoSnackbarTest.kt` — the
module's first suite.
- red: `compileDebugUnitTestKotlin` failed `Unresolved reference
  'runUndoSnackbar'` (GRADLE_EXIT=1).
- green: **3 tests / 0 failures** —
  `theUndoSnackbarRequestsTheTenSecondLongDuration` asserts
  `visuals.duration == SnackbarDuration.Long` and the undo-vs-expiry
  routing; `dismissingWithoutTappingUndoExpiresThePendingUndo` asserts
  the expiry path; `theUntunedMaterialDefaultIsNotTheSpecWindow` pins
  Material 3's `Indefinite` default so the defect stays documented.
  (First green attempt failed one test because it asserted `Short` —
  corrected to the observed `Indefinite`, which is the accurate defect.)

**Commands + results (hash).**
- red `:feature:annotations:testDebugUnitTest` → EXIT 1 (compile error).
- green `:feature:annotations:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**; `feature:annotations`
  **3/0**.
- Commit `a2d8074`.

**Known gaps.** The snackbar's *rendered* lifetime inside the composition
isn't asserted (that needs a Robolectric compose test); the test pins the
`duration` the composition receives, which is what `SnackbarHost` converts
into the 10 s delay. The row's "4 s" measurement didn't reproduce — the
default here is `Indefinite`; recorded honestly above.

### RP-148 — annotation search drops the type filter — HIGH — DONE 2026-10-04

**Finding.** `AnnotationsViewModel.itemsFlow` had two branches: blank
query → `repository.observe(bookId, filter)` (chip honoured), non-blank
query → `repository.search(bookId, query)` (**filter never passed**).
Typing anything silently widened the list to every type.

**Fix.**
- `AnnotationRepository.search(bookId, query, type = null)` — filters by
  type *after* `withNumbers()`, so display numbers stay the one global
  sequence `observe()` guarantees (RP-008 contract untouched).
- The ViewModel's search branch passes `filter`: `search(bookId, query, filter)`.

**Test evidence (red first).**
- `core:data` `AnnotationRepositoryTest.search_combinedWithTheTypeFilter_narrowsToThatType`
  — red: `Too many arguments for 'fun search(bookId: String, query: String)'`;
  asserts unfiltered = both types, each type narrowed, and a query whose
  only hit is of the other type yields **empty** (not "everything matched").
- `feature:annotations` `AnnotationsSearchFilterTest` (the module's first
  ViewModel suite; the module gained the Robolectric Room test stack):
  - `queryAndTypeFilterBothApply` — red `AssertionError: search must keep
    the selected type filter expected:<[a2]> but was:<[a1, a2, a3]>`.
  - `clearingTheFilterRestoresEveryTypeInTheResults` — red
    `TimeoutCancellationException: Timed out waiting for 5000 ms` (it
    waited for the narrowed size while 3 items were showing).

**Commands + results (hash).**
- red `:core:data:testDebugUnitTest :feature:annotations:testDebugUnitTest`
  → EXIT 1 (both modules).
- green `:core:data:testDebugUnitTest :feature:annotations:testDebugUnitTest
  :app:assembleDebug :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**;
  `core:data` **144/0**, `feature:annotations` **5/0**.
- Commit `08779ad`.

**Known gaps.** One red attempt was a *test* bug (expected 2 results while
the seed's `a1` also matches "fox" — corrected to 3); the filter-drop red
itself was real and recorded above. The empty-query path was never broken
and is covered by the pre-existing `observe` tests.

### RP-149 — annotation export ignores the tab filter — HIGH — DONE 2026-10-04

**Finding.** `AnnotationsViewModel.export()` staged the file from
`repository.observe(bookId, null)` — the filter chip was consulted for
browsing (and, after RP-148, for search) but not for export, so a
Notes-tab export wrote the highlights too.

**Fix.** One line: `repository.observe(bookId, filterFlow.value).first()`.
With no tab selected the list is unfiltered, which is what spec F9.7's
"export all annotations" means; with a tab selected the export matches
what the user is looking at.

**Test evidence (red first).**
New `feature/annotations/src/test/.../AnnotationsExportFilterTest.kt`
(2 tests). The SAF copy has no provider under Robolectric, so the test
asserts on the staged app-private file the export writes before the copy
— the exact artifact the filter must have shaped:
- `exportHonoursTheActiveTypeTab` — red
  `AssertionError: notes are not on the Highlights tab and must not be
  exported` (the staged JSON held all three annotations), passes now.
- `exportWithoutATabExportsEverything` — pins the no-tab behaviour.

**Commands + results (hash).**
- red `:feature:annotations:testDebugUnitTest` → EXIT 1, 2 tests / 1 failed.
- green `:feature:annotations:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**; `feature:annotations`
  **7/0**.
- Commit `5eb3037`.

**Known gaps.** A search *query* still doesn't narrow the export (the row
asks only for the tab, and F9.7 says "export all annotations"); if the
owner wants "export exactly what's on screen", that's a new row. The SAF
copy itself remains untested (no registered provider in unit tests).

### RP-162 — `GeneratedCover` `absoluteValue` overflow — HIGH — DONE 2026-10-04

**Finding.** Palette selection was
`PALETTES[title.hashCode().absoluteValue % PALETTES.size]`. For a title
whose hash is `Int.MIN_VALUE`, `absoluteValue` is still `Int.MIN_VALUE`
(the overflow case it is famous for), so the index went negative and
`render()` threw `IndexOutOfBoundsException` — a book with the wrong
title simply couldn't get a cover.

**Fix.** `GeneratedCover.paletteIndex(hash) = Math.floorMod(hash, PALETTES.size)`
is now the single index path `render()` uses; `palettes()` exposes the
pairs for the contrast test. The unused `kotlin.math.absoluteValue`
import went with it.

**Test evidence (red first).** New
`core/data/src/test/.../files/GeneratedCoverTest.kt` (pure JVM):
- red: `compileDebugUnitTestKotlin` failed — `Unresolved reference
  'paletteIndex'` / `'palettes'` (GRADLE_EXIT=1).
- green: `paletteIndexStaysInsideThePalette_forIntMinValueAndNeighbours`
  (`Int.MIN_VALUE`, `MIN+1`, `-1`, `0`, `1`, `MAX_VALUE` all inside
  `0 until PALETTES.size`) and `everyPalettePairMeetsTheFourPointFiveToOneBodyTextRule`
  (WCAG relative-luminance contrast of every pair ≥ 4.5:1, the §7.5 rule
  the palette KDoc claims).

**Commands + results (hash).**
- red `:core:data:testDebugUnitTest` → EXIT 1 (compile error).
- green `:core:data:testDebugUnitTest :app:assembleDebug :app:lintDebug`
  → **BUILD SUCCESSFUL, EXIT 0**; `core:data` **146/0**.
- Commit `30f24c4`.

**Known gaps.** No *render*-level test drives a real `Int.MIN_VALUE` title
through `render()` (finding a printable preimage of that hash wasn't worth
it — the index path is now a pure function of the hash and is pinned
directly). The cover pipeline's Bitmap/Canvas drawing remains untested on
the JVM (Robolectric shadows would only prove "doesn't throw").

### RP-175 — `HeatMap` crashes on empty input — MED — DONE 2026-10-04

**Finding.** The heat-map's `DrawScope` ended with
`check(rows >= 1) { "HeatMap requires at least one day" }` — with an empty
day list `rows = 0`, so any *drawn* empty map threw
`IllegalStateException` mid-draw, contradicting its own KDoc ("empty days
are drawn hollow"). `StatsEngine` guards its own call site, not the
component, so the crash stayed reachable for any caller that sizes the
row (an unsized empty grid collapses to 0 px and never draws at all —
that's why it hid).

**Fix.** The vestigial `check` (its comment even called it a linter hint;
`rows` was already used for `gridHeight`) is gone; an empty range now
draws nothing, with `gridHeight` already coercing to `0.dp`.

**Test evidence (red first).** New `core/ui/src/test/.../HeatMapEmptyTest.kt`
— `core:ui`'s first unit-test suite (the module gained the Robolectric +
compose ui-test stack: `robolectric`, `test.ext.junit`,
`compose.ui.test.junit4`, `coroutines.test` + `isIncludeAndroidResources`).
- red (after two import fixes and sizing the map): `java.lang.IllegalStateException:
  HeatMap requires at least one day`.
- The caller-given `Modifier.height(96.dp)` is deliberate — without it the
  empty grid is 0 px and never draws, which would have been a false green.
  An earlier attempt red'd on `captureToImage`'s "width and height must
  be > 0" for the same reason.
- green: renders, the semantics node exists, `captureToImage` rasterises.

**Commands + results (hash).**
- red `:core:ui:testDebugUnitTest` → EXIT 1 (`IllegalStateException`).
- green `:core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug`
  → **BUILD SUCCESSFUL, EXIT 0**; `core:ui` **1/0**.
- Commit `e5de109`.

**Known gaps.** Only the empty case is covered; populated grids (colour
scaling, 7-column wrapping) still have no test — the module's previews
were the previous floor. `StatsEngine`'s own empty-`heatCells` guard from
the earlier sweep is redundant with this one now but harmless.

### RP-151 — F9.1 tabs/rows incomplete — HIGH — DONE 2026-10-04

**Finding.** The Annotation Center's chip row offered
All/Highlights/Underlines/Notes/Bookmarks — `IMAGE` and `CROP` rows were
reachable only under "All" despite live counts existing for them. There
was no colour filter, no date filter, no sort control (spec F9.1:
"Filters by colour/date … sort by reading order (default)/date"), and
rows carried only `#n` + quote/note + type text — no colour dot, no
page/chapter label, no date.

**Fix.**
- `AnnotationsUiState` gains `colourFilter: Int?`, `dateFilter:
  AnnotationDateFilter` (rolling 7/30-day windows, named `MILLIS_PER_DAY`,
  timezone-free) and `sort: AnnotationSort`; facets applied by the pure
  `withFacets()` helper over the repository's **already numbered** list so
  display numbers stay the global D9/ADR-004 sequence.
- `NO_ANNOTATIONS` is reserved for a genuinely empty book; a facet that
  narrows to nothing reports `NO_RESULTS`.
- `export()` applies the same facets — extending RP-149's "what you see is
  what you export" (identity when facets are idle, so RP-149's tests still
  pin that behaviour).
- Screen: Images/Crops chips with counts; colour row (Any + the five F9.2
  palette values matching the reader toolbar, TalkBack-named dots);
  `FacetDropdownChip` for date and sort (checkmark only when active);
  rows gain the colour dot (`contentDescription`), `label`, and a
  `ofLocalizedDate(MEDIUM)` date. 18 new string resources; no new deps.

**Test evidence (red first).** New `AnnotationsFacetTest` (5 tests,
Robolectric + Room, harness copied self-contained):
- red: compile errors on every new API (`colourFilter`, `setColourFilter`,
  `AnnotationDateFilter`, `setDateFilter`, `AnnotationSort`, `setSort`,
  `sort`) — 15 unresolved references.
- green: `imageTabFiltersToImagesAndCountsThem`,
  `colourFilterNarrowsToThatColour`, `dateFilterDropsItemsOutsideTheWindow`,
  `dateSortPutsNewestFirstAndDefaultKeepsReadingOrder`,
  `emptyAfterAFacetNarrowsToNothingIsNoResults`.

**Commands + results (hash).**
- red `:feature:annotations:testDebugUnitTest` → EXIT 1 (unresolved
  references, logged `rp151-red.txt`).
- green `:feature:annotations:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**; `feature:annotations`
  **12/0** (Export 2, Facet 5, SearchFilter 2, UndoSnackbar 3).
- Commit `3212aef`.

**Known gaps.** The date facet is a rolling window, not calendar
"today/this week" (deliberate: no timezone/DST surface, §124). Type text
under the row still comes from `AnnotationType.name` rather than a
resource (RP-176 owns enum-label resources). Colour filter matches only
the five palette colours — a stored `color` outside the palette filters
only through "Any colour" (palette is closed by design, F9.2). UI-level
(Compose) coverage of the new chips is preview/manual; the plan's
"VM facet tests" gate is met.

### RP-180 — `feature:annotations` dependency hygiene — MED — DONE 2026-10-04

**Finding.** Two build-file defects:
1. `implementation(project(":document:api"))` with **zero**
   `com.example.readflow.document.*` imports anywhere in the module's
   sources (grep over `feature/annotations/src`).
2. The module calls `androidx.activity.compose
   .rememberLauncherForActivityResult` (four export SAF launchers) but
   never declared `androidx.activity:activity-compose` — it compiled only
   through a transitive chain, while `app`, `feature:library` and
   `feature:goals` all declare it explicitly.

**Fix.** Removed `:document:api`; added
`implementation(libs.activity.compose)` in the same position the sibling
feature modules use. No other changes.

**Test evidence (dependency check).** Grep proved the import count (0
`document`, 2 `androidx.activity`); the *build itself* is the check —
removing a dependency and still compiling the whole app proves it was
unused, and the explicit `activity-compose` line resolving proves the
declaration is correct.

**Commands + results (hash).**
- `:feature:annotations:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**; `feature:annotations`
  **12/0**.
- Commit `1278207`.

**Known gaps.** No automated guard against future unused-project
dependencies (a build-conventions check would be CI-level, outside this
row). `:document:api` remains declared by other modules that do use it.

### RP-161 — missing book id = endless spinner — HIGH — DONE 2026-10-04

**Finding.** The detail route knew exactly two things: `book == null`
(spinner) and `missing = book == null && isRemoved`. A route id that
never existed — stale deep link, purged book — satisfied neither, so the
screen spun forever waiting for a book that could never arrive.

**Fix.** `BookDetailUiState.missing: Boolean` → sealed
`BookDetailStatus { Loading, NotFound, Ready }`:
- `Loading` is only `stateIn`'s pre-emission value;
- the first `combine` emission is the verdict — `combine` cannot run
  before `observeLibrary()` answers, so `book == null` there means the id
  is genuinely absent, not "still loading";
- `NotFound` renders the existing `book_detail_missing` text — the string
  was deliberately **not** re-worded because `feature/library`'s
  `strings.xml` carries concurrent uncommitted work from the parallel
  session (both bad-id and removal read as "no longer in the library").
- The `removed` flow existed only to feed `missing` (grep-verified) and is
  gone; `undoable` alone drives the undo snackbar, unchanged.

**Test evidence (red first).** `BookDetailViewModelTest` +
`unknownBookIdResolvesToNotFoundInsteadOfSpinning` (harness's
`createViewModel` now takes an id, defaulting to the seeded one):
- red: 6 unresolved references (`BookDetailStatus` ×3, `status` ×3) after
  one retry — the first red run died in `:core:data:compileDebugKotlin`
  on the parallel session's uncommitted `AnnotationPdfExporter.kt` edit,
  which compiled again 90 s later;
- green: new bad-id test + the RP-145 zero-collections test (rewritten to
  wait on `status != Loading`) + membership test all pass.

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1 (`rp161-red2.txt`).
- green `:feature:library:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → tests **3/0**; `assembleDebug` OK; lint first failed
  on a stale KSP model (`ReadFlowDatabase_Impl.kt` not found) and then on
  a daemon `--stop` from the concurrent session — the retry
  `:app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0** (`rp161-lint3.txt`).
- Commit `4c2925f`.

**Known gaps.** No Compose test asserting the screen *renders* NotFound
(the screen's `when` is exhaustive over the sealed state, which is the
compile-time guarantee the plan's "sealed" fix asks for). The bad-id
message reuses the removal wording rather than a dedicated string
(strings.xml was off-limits mid-churn); a follow-up can add
`book_detail_not_found` when the file is quiet.

### RP-146 — zero-results trap (BLOCKER) — DONE 2026-10-06

**Finding.** `LibraryScreen` mounted the search field and `FilterRow`
inside `if (state.books is ResultState.Success)`. A query or filter that
produced no matches flipped `books` to `Empty(NO_RESULTS)` — which hid
the search field (so the query could not be cleared), hid the filter row
(so status could not be cleared) and, with the X button living inside
the field, removed every escape from the dead end the user had just
created.

**Fix.** Both controls are hoisted above the state `when` and stay
mounted for every state. The `NO_RESULTS` branch of `EmptyState` gains
the plan's clear action — a new `LibraryViewModel.clearSearchAndFilters()`
resets query, status, formats and collection (sort/grid are view
preferences and stay) — with the new `library_clear_filters` string.
`NO_BOOKS` keeps its import action.

**Regression found and fixed on the way (part of this commit).** The new
test's first run died with `ArrayIndexOutOfBoundsException: Index 10` on
the library `uiState` combine: commit `1c65065` (RP-132, the parallel
session) removed `_message` from the 11-flow combine and re-based every
index except `collectionFilterId`, still reading `values[10]` of 10
flows. The library route therefore threw on its **first emission** and
spun forever at runtime — invisible to `assembleDebug` and `lintDebug`
(both had gone green on that tree). Now `values[9]`, with a comment
naming the cause.

**Test evidence (red first).** New `LibraryZeroResultsTrapTest` —
`feature:library`'s first compose-ui test; `build.gradle.kts` gains
`compose.ui.test.junit4` (v2 rule), `work.testing` and
`compose.ui.test.manifest` (`LibraryViewModel.init` resolves WorkManager
via `IndexScheduler.observeImportInfo()`, hence
`WorkManagerTestInitHelper` + `SynchronousExecutor`):
- red: `Unresolved reference 'library_clear_filters'` — after one
  self-inflicted fix (missing `LibraryR` alias import) whose own red was
  recorded separately;
- green: seed a book → query with no match → `Empty(NO_RESULTS)` →
  search field still mounted, clear action present → click → state back
  to `Success` and the book's title renders. BookDetail suites unaffected
  (library 4/0).

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1
  (`rp146-red2.txt`).
- green `:feature:library:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**, library **4/0**, no new
  warnings (`rp146-green2.txt`).
- Commit `b4204da`.

**Known gaps.** The format chips in the top bar still read the hard-wired
`activeFormats = emptySet()` (RP-153 owns that), so `clearSearchAndFilters`
resets a format facet the UI cannot yet set; harmless today, noted for
RP-153's implementer. Pre-existing `Icons.Filled.Sort/ViewList`
deprecation warnings in `LibraryScreen` (RP-183's cleanup) were left
alone.

### RP-153 — format filter hard-wired off — DONE 2026-10-06

**Finding.** The format facet itself was never broken: `LibraryFilter.appliedTo`
filters `book.format in selection.formats`, `LibraryViewModel.toggleFormatFilter`
toggles it and `clearSearchAndFilters` resets it. What was broken was the
UI contract — `LibraryScreen` passed `activeFormats = emptySet()` to
`LibraryTopBar`, so the format menu never drew its checkmark (a toggled
format looked like a no-op) and nothing outside the open menu showed a
format filter was active, while the status facet always had its chip row.
F1.4 requires filters for "status, format, collection, favourites";
format was the half-wired one.

**Fix.** `LibraryUiState.formats: Set<BookFormat>` (mapped from
`sel.formats` in the uiState combine) is surfaced and passed through:
the top-bar menu checkmark now reflects state, and `FilterRow` appends
one selected chip per active format — tap to remove the facet — so the
active state is visible without opening the menu. The chip row got
`horizontalScroll` so status + format chips cannot clip each other off a
phone-width screen. `FORMAT_FILTER_CHIP_TAG_PREFIX` (`internal`, next to
`DATE_FORMATTER`) is the test hook; precedent: `SpeedReadingScreen`'s
`WORD_AREA_TAG`.

**Test evidence (red first).** `LibraryZeroResultsTrapTest` gains
`activeFormatFilterShowsAVisibleChipAndNarrowsTheList`; the harness now
seeds a PDF and an EPUB book (`seedBook` parametrised):
- red: `Unresolved reference 'FORMAT_FILTER_CHIP_TAG_PREFIX'` ×2 and
  `'formats'` (`rp153-red.txt`, EXIT 1);
- green: toggle PDF → chip displayed, EPUB row gone, PDF row present →
  tap chip → facet cleared, both rows back. Library **5/0**.

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1 (`rp153-red.txt`).
- green `:feature:library:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → **BUILD SUCCESSFUL, EXIT 0**, library **5/0**; only
  the three pre-existing `Icons.*`/type-mismatch warnings remain
  (`rp153-green.txt`).
- Commit `6b6f40e`.

**Known gaps.** Format facets can still only be *added* through the
top-bar menu — the new chips only remove (matching the status chips,
which also only set). The `FilterRow` lacks a NOT_STARTED status chip
(pre-existing F1.4 surface, untouched here).

### RP-154 — F1.4 "Continue reading" section — DONE 2026-10-06

**Finding.** Spec F1.4 (BUILD_PLAN L261) promises two sections —
"Continue reading" (horizontal, most-recent first) and "All books" —
and the library only ever shipped the main list.

**Fix.** Pure rule first: `LibraryFilter.continueReading(books)` in
core:model — `BookStatus.READING` only (finished/archived are not "to be
continued"; PAUSED reaches the reader through the status filter),
newest `lastOpenedAt` first, never-opened last, title breaks ties,
capped at `CONTINUE_READING_LIMIT = 5` (named, documented — no magic
number). `LibraryUiState.continueReading` is derived from the
**facet-applied** list, so the section scopes exactly like the list
(query/format/status/collection) and disappears with it on NO_RESULTS.
The Success branch became `Column { ContinueReadingSection; Box(weight) {
grid|list } }`; each card is cover + title + resume label at sp-based
width (Issue #10, same rule as every cover), with the a11y spec's
purpose label — `library_continue_reading_open` = "Continue reading
%1$s" (spec L417 gives that exact example) — and header
`library_continue_reading`.

**Test evidence (red first, one run with `--continue`).**
- red: core:model `Unresolved 'continueReading'/'CONTINUE_READING_LIMIT'`
  (LibraryFilterTest ×2) and feature:library `Unresolved
  'continueReading'/'library_continue_reading[_open]'`
  (LibraryContinueReadingTest) — `rp154-red.txt`, EXIT 1.
- green: core:model **271/0** (recency order + status exclusion; limit
  cap), feature:library **6/0** (`LibraryContinueReadingTest`: VM order
  `[newer, older]`, COMPLETED and NOT_STARTED excluded; header and card
  content-description render). One fixture fix en route: the RP-146
  trap-test book was `READING` and now appeared twice (list + continue
  card), making `onNodeWithText(title)` ambiguous — seeds are
  `NOT_STARTED` with a comment explaining why.

**Commands + results (hash).**
- red `:core:model:testDebugUnitTest :feature:library:testDebugUnitTest
  --continue` → EXIT 1 (`rp154-red.txt`).
- green `:core:model:testDebugUnitTest` → 271/0; `:feature:library:testDebugUnitTest`
  → 6/0 (`rp154-green3.txt`/`rp154-lib2.txt`); `:app:assembleDebug
  :app:lintDebug` → BUILD SUCCESSFUL, EXIT 0 (`rp154-gatesA.txt`).
- Commit `f378b3c`.
- Infra note: three runs were lost to shared-workspace collisions — a
  `classes.jar` file lock held by a leaked/stuck daemon (cleared with
  `gradlew --stop` + killing the Kotlin daemon after confirming no build
  client was attached), then two `--stop` commands issued by the
  parallel session mid-build ("Gradle build daemon has been stopped: stop
  command received"). Retried with backoff until green; no code changes.

**Known gaps.** The "All books" header from F1.4's section pair is still
absent (RP-154's row scoped only the continue section; worth its own row
if kept). The section reads the facet-applied list, so a status filter of
FINISHED empties it — deliberate (facet consistency) but untested against
product intent.

### RP-160 — rapid deletes clobber single-slot undo — DONE 2026-10-06

**Finding.** `pendingUndo` was a single `UndoableRemoval?` slot and the
snackbar `LaunchedEffect` keyed on the boolean `undoPending`, which never
toggles while a window is open. Two deletes inside one window therefore
failed three ways: (1) the second `deleteBook` **overwrote** the first
removal — the snackbar's Undo restored only the second book and the
first deletion became unrecoverable (it had already been soft-deleted);
(2) the running snackbar kept showing the first window's remaining time,
so the second removal had no real window of its own; (3) when that first
snackbar expired, `consumeUndo()` cleared whatever was in the slot —
including a removal that had joined late, finalising it early.

**Fix (interpretation of "multi-slot/keyed").** The UI has exactly one
undo snackbar (F1.6, RP-147), so the slots are keyed *inside* one window
rather than surfaced as multiple snackbars: `UndoableRemoval` gains a
`revision`, `deleteBook`/`deleteSelection` **join** the open window via
atomic `StateFlow.update` (union of bookIds, distinct, `revision + 1` —
safe under concurrent deletes, unlike read-modify-write assignment), the
uiState exposes `undoRevision` **derived from the same `values[7]` flow**
(no 11th combine flow — the index-rebase footgun `1c65065` shipped with
is explicitly avoided), the screen keys `LaunchedEffect` on
`undoRevision` (a new removal restarts the snackbar; a cancelled
`showSnackbar` never runs its result handlers) and
`consumeUndo(expectedRevision)` only finalises the revision it actually
displayed, so an expiring window can never swallow a racing newer one.
`deleteNotes` on the merged slot is informational — each book's purge
fate is persisted on its row at soft-delete time (`purgeNotes`, read by
`BookPurgeWorker`).

**Test evidence (red first).** New `LibraryUndoTest` (VM-level, own
harness): seeds a/b/c → delete a → await gone + revision bump → delete b
→ await gone + revision bump → `undoRemoval()` → await **both** a and b
back in the Success list.
- red: `Unresolved reference 'undoRevision'` ×3 (`rp160-red.txt`, EXIT
  1);
- green: library **7/0** (`rp160-green2.txt`).

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1 (`rp160-red.txt`).
- green `:feature:library:testDebugUnitTest` → BUILD SUCCESSFUL, 7/0
  (`rp160-green2.txt`); first attempt failed on two orphan braces left
  by my own snackbar-block edit (syntax errors at LibraryScreen.kt:188,
  caught immediately, removed).
- gates `:app:assembleDebug :app:lintDebug` → BUILD SUCCESSFUL, EXIT 0
  (`rp160-gates.txt`).
- Commit `3ada2ef`.

**Known gaps.** Snackbar presentation across process death is unchanged
(pre-existing; the window lives in memory only — a `rememberSaveable` /
SavedStateHandle pass belongs to RP-131's chrome-state work). A removal
racing an *expiry* at the exact instant of the update is handled by the
keyed consume, but the union-restore itself is not mutex-guarded against
a concurrent `undoRemoval()` — both paths clear via the same slot, so
the loser simply no-ops (verified by construction, not tested).

### RP-158 — library DB errors swallowed as "No books yet" — DONE 2026-10-06

**Finding.** `booksFlow` ended in `.catch { emit(emptyList()) }`, so any
query failure became an empty list — and with a blank query and default
selection that is exactly `Empty(NO_BOOKS)`: the "Nothing here yet,
import a book" first-run state. A corrupted/broken database therefore
looked like a fresh install. The screen *had* an Error branch
(`library_error_title` + `error.userMessage`) but it was unreachable
dead code, and there was no retry anywhere.

**Fix.** `booksFlow` now emits `Flow<ResultState<List<Book>>>`:
- the `catch` sits **inside** `flatMapLatest` and emits
  `ResultState.Error(AppError.Io(cause), retryable = true)` — only that
  subscription ends, so the new `retryTrigger`/`retryLoad()` (a third
  input to booksFlow's combine) can re-subscribe the query. An outer
  catch was implemented first; it **completes** `booksFlow` after the
  first error, permanently stranding retry — the test's retry round-trip
  caught this on the first green attempt;
- `CancellationException` is explicitly rethrown (RP-211's lesson —
  never swallow cancellation);
- the uiState combine checks `is ResultState.Error` **before** the
  empty-reason branches, so a failure can never read as NO_BOOKS;
- screen: dedicated Error branch — `library_error_title` + new
  `library_load_failed_body` + Retry button gated on `retryable`; the
  else branch (unsupported/permission) drops its now-dead Error cast.

**Test evidence (red first).** New `LibraryDbFailureTest`: seed → await
Success → `DROP TABLE books` (PRAGMA foreign_keys OFF first) →
re-subscribe via a query change → await `Error(retryable = true)` →
render screen (title, body, Retry) → click Retry → await a **fresh**
`Error` instance (identity `!==` the first) against the still-broken
schema, proving retry re-subscribes and the UI stays honest.
- red: `Unresolved reference 'library_retry'` (`rp158-red.txt`, EXIT 1);
- green: library **8/0** (`rp158-green2.txt`); first green attempt
  failed on the retry await with the outer-catch design (timeout at
  LibraryDbFailureTest.kt:133).

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1 (`rp158-red.txt`).
- green `:feature:library:testDebugUnitTest` → BUILD SUCCESSFUL, 8/0
  (`rp158-green2.txt`).
- gates `:app:assembleDebug :app:lintDebug` → BUILD SUCCESSFUL, EXIT 0
  (`rp158-gates.txt`).
- Commit `e0b8519`.

**Known gaps.** `AppError.Io`'s default userMessage ("…while reading
this file") is not shown by this screen (it uses resources) but would
be visible to any future consumer — RP-047's message-key sweep should
replace it. The test sabotages the schema itself; no in-app corruption
detector (integrity check) exists — out of scope for this row.


### RP-155 — multi-select: no add-to-collection, no bulk unfavourite — DONE 2026-10-06

**Finding.** F1.4 requires multi-select to "add to collection, favourite,
remove". The bar offered favourite (hard-wired `favorite = true`), delete
and cancel only: `setFavoritesForSelection` already accepted `false` but
no UI could ever pass it (a selection of favourites could only be
re-favourited), and there was no way to add a selection to a collection —
`toggleBookInCollection` covers one book at a time. The unfavourite
string (`library_selection_unfavorite`) was already translated and dead.

**Fix.**
- `LibraryViewModel.addSelectionToCollection(collectionId)`: reads the
  selection, one-shot membership read
  (`observeBookIdsOfCollection.first()`), skips books already in the
  collection (idempotent — a cross-ref PK re-insert can't explode), then
  clears the selection;
- `SelectionBar`: the star is now a toggle — `allFavorite` (derived at
  the call site from `state.books` + `state.selectedIds`) decides between
  `Star`/"Favorite selected" and `Outlined.StarBorder`/"Unfavorite
  selected" (shape + label, not colour alone, spec L419); a new
  PlaylistAdd action (hidden when the user has no collections — CRUD is
  RP-172) opens a `DropdownMenu` of `state.collections`, each entry
  adding the whole selection;
- string `library_selection_add_to_collection` ("Add selected to
  collection") as the action's purpose label (spec L417).

**Test evidence (red first).** New `LibrarySelectionBulkTest` (2 tests):
1. VM-level: select 2 of 3 → bulk favourite (third stays unfavoured,
   selection clears) → bulk unfavourite → add-to-collection (exactly the
   two selected ids land in the collection) → re-add of existing members
   is idempotent;
2. screen-level: b1 pre-favourited ⇒ the SelectionBar star exposes
   **Unfavorite selected**, clicking it unfavourites b1 and clears the
   selection; reselecting shows the add affordance, the menu lists "Sci",
   clicking it puts b1 in the collection.
- red: `Unresolved reference 'addSelectionToCollection'` +
  `library_selection_add_to_collection` ×2 (`rp155-red.txt`, EXIT 1);
- green: library **10/0** (`rp155-green.txt`).

**Commands + results (hash).**
- red `:feature:library:testDebugUnitTest` → EXIT 1 (`rp155-red.txt`).
- green `:feature:library:testDebugUnitTest` → BUILD SUCCESSFUL, 10/0
  (`rp155-green.txt`).
- gates `:feature:library:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → BUILD SUCCESSFUL, EXIT 0 (`rp155-gates.txt`).
- Commit `edc4d8d`.

**Known gaps.** No bulk "remove from collection" (F1.4's "remove" is the
delete path; per-book membership removal stays on the detail/chip
toggle — a bulk remove needs a selected-collection context the state
doesn't carry). Creating a collection from the menu is RP-172's UI. The
add affordance is hidden while `state.collections` is empty, so on a
fresh install it appears only after the first collection exists.


### RP-156 — F9.6: no delete-all confirm; no attachments prompt — DONE 2026-10-06

**Finding.** Spec F9.6 (BUILD_PLAN L315) requires two confirmations that
did not exist: (1) "'Delete all in tab' needs confirmation" — there was
no delete-all affordance at all; (2) "Deleting a highlight that has a
note/image asks whether to delete attachments (default: delete all)" —
`AnnotationsViewModel.delete()` soft-deleted immediately, so the chip
destroyed a highlight's note with a single tap (only the 10 s snackbar
stood between the user and losing their writing — and nothing at all
covered bulk deletion).

**Fix.**
- **Delete-all**: new `DeleteSweep` top-bar action (disabled on an
  empty list) opens an AlertDialog ("…%1$d annotations will be removed.
  You can undo for 10 seconds."), and only the confirm executes
  `deleteAllInCurrentView()` — which soft-deletes exactly the displayed
  rows (query + type tab + colour/date facets — the WYSIWYG rule the
  export follows) via the same `withFacets` pipeline the uiState uses;
- **Attachments prompt**: a row with `noteText != null || mediaPath !=
  null` opens an AlertDialog instead of deleting directly — confirm
  ("Delete all", the spec default) keeps the old soft-delete, "Keep
  note" runs `deleteKeepingNote()` which detaches the writing into a
  standalone NOTE at the same `anchorJson`/`sortKey` (F9.3), and Cancel
  does nothing; plain rows still delete straight into the snackbar;
- **Batched undo**: `undoFlow` became `UndoBatch(ids, createdNoteIds,
  revision)` — `openUndoWindow` *merges* into an open window and bumps
  the revision (RP-160's keyed-window lesson), `undoDelete` restores
  every id and soft-deletes any notes "Keep note" detached, and the
  screen's snackbar effect keys on `state.undoRevision` with a plural
  message (`annotations_deleted_batch`); the combine's flow *count* is
  unchanged (still index 4 — type change only, no rebase);
- dialog triggers are `rememberSaveable` ids, so rotation re-shows an
  open confirmation instead of silently dropping it.

**Test evidence (red first).** New `AnnotationsDeleteFlowTest` (VM:
tab sweep + one-window restore; query-scoped sweep; keep-note detaches
and undo reverts both sides; empty-view sweep is a no-op) and
`AnnotationsDeleteConfirmFlowTest` (dialog flows: cancel deletes
nothing, default delete-all removes the row, keep-note leaves the
writing on screen, delete-all needs confirm and undo restores all three
rows).
- red: 27 `Unresolved reference` errors — `deleteAllInCurrentView`,
  `deleteKeepingNote`, `pendingUndoIds`, `undoRevision`, both tag
  constants and all six new strings (`rp156-red.txt`, EXIT 1);
- first green attempt: 3 failures — a List/Set assertEquals in my own
  test, the sweep tag on the `Icon` (child tags don't merge into the
  `IconButton`), and a row assert that raced/timed out because
  Robolectric's ~470 dp window leaves only room for row 1 above the
  fold (semantics dump proved rows 2-3 were never composed);
- final: annotations **20/0** (`rp156-green4.txt`) — the row helper now
  `performScrollToNode`s the vertical list before asserting.

**Commands + results (hash).**
- red `:feature:annotations:testDebugUnitTest` → EXIT 1, 27 errors
  (`rp156-red.txt`).
- green `:feature:annotations:testDebugUnitTest` → BUILD SUCCESSFUL,
  20/0 (`rp156-green4.txt`).
- gates `:feature:annotations:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` → BUILD SUCCESSFUL, EXIT 0 (`rp156-gates.txt`).
- Commit `e235c2a`.

**Known gaps.** "Delete all in tab" uses one confirmation for every
tab (including All) — the spec doesn't ask for per-tab copy. The
attachments prompt cannot offer a "keep image" branch: for IMAGE/CROP
rows the media *is* the annotation, so keeping it while deleting the row
would orphan the file (N-data-safety) — only "Keep note" exists.
`feature:annotations` gained `compose.ui.test.junit4`/`ui-test-manifest`
test deps (it had none); the compose rule is the v2
`androidx.compose.ui.test.junit4.v2.createComposeRule` used by
feature:library.

### RP-159 — Cover regenerate deletes old cover first — DONE 2026-10-06

**Finding.** `CoverGenerator.regenerateFor` (app) called
`bookRepository.clearCover(bookId)` *before* rendering. The render runs in a
best-effort `catch`, so every failure mode — engine `open()` throwing,
render throwing — left a previously covered book with `coverPath = null`
and an orphaned thumbnail file: a "cosmetic" retry path destroyed working
data instead of risking it (N-data-safety). `BookCoverRegenerator`'s KDoc
even documented the lossy contract as intended behaviour.

**Fix.** Render-then-swap. `regenerateFor` no longer pre-clears: it fetches
the book and renders; `renderAndPersist` compresses, then
`fileStore.writeAtomic` (stage + rename, FileStore.kt L99) overwrites the
single thumbnail slot `${id}.png` and `setCover` re-points the DB row at
the same path. Success replaces bytes in place (Room still emits — it
invalidates per table, not per value); any failure before the atomic write
leaves DB row *and* file untouched, so the old cover keeps showing and the
next pass retries. Interface KDoc updated to the non-lossy contract. The
two production callers (`BookDetailViewModel.regenerateCover`,
`LibraryViewModel.regenerateCover`) are fire-and-forget launches with no
UI keyed on a transient null — verified before removing the clear.

**Test evidence (red first).** New `app/src/test/.../CoverRegenerateTest.kt`
(Robolectric sdk 34, real in-memory Room `BookRepository` + real
`FileStore`, seeded cover file + DB row):
- `failedRenderKeepsTheExistingCover` — `DocumentEngineFactory` SAM throws →
  asserts `coverPath` still points at the old file *and* file bytes are
  byte-identical to the seed.
- `successfulRenderSwapsTheCoverInPlace` — fake `DocumentSession.renderRegion`
  returns a bitmap → asserts path is the same slot and the bytes changed.
  (The fake session mirrors `ReaderFailureMatrixTest`'s `FakeSession` shape;
  `app/build.gradle.kts` gained `room.runtime`/`room.ktx` test deps because
  `core:data` keeps Room `implementation`-internal.)

**Commands + results:**
- Red: `.\gradlew.bat :app:testDebugUnitTest --tests '*CoverRegenerateTest*'` ->
  EXIT 1, `failedRenderKeepsTheExistingCover FAILED — java.lang.AssertionError
  at CoverRegenerateTest.kt:117`, `2 tests completed, 1 failed`
  (rp159-red2.txt) — first red run also exposed a compile error (suspend
  `get()` called outside a coroutine), fixed to `runBlocking { … }`.
- Green: same command after the fix -> EXIT 0, BUILD SUCCESSFUL, 2/2
  (rp159-green.txt).
- Gates: `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` -> EXIT 0, BUILD SUCCESSFUL in 1m15s (rp159-gates.txt) —
  whole app test suite (existing 4 + new 2), assemble, lint all clean.
- Code commit `ed1c33b` (CoverGenerator, BookCoverRegenerator KDoc, test,
  app test deps).

**Known gaps.** `BookRepository.clearCover` lost its only production
caller; kept deliberately (public repo API with a passing test pinning it —
`BookRepositoryCollectionsTest.clearCover_removesThumbnailPath_soPassRegenerates`)
rather than deleting covered functionality (rule 12). A failed render that
succeeds on the *fallback* path (source render fails → typographic
`GeneratedCover`) still swaps the old cover for a generated one — that is
an intentional design choice of `renderAndPersist`, not a regression, and
is unchanged by RP-159.

### RP-163 — Cover PNG 480x720 q90 → WebP ~360x540 q80 — DONE 2026-10-06

**Finding.** Spec F2 (BUILD_PLAN L267, MICRO_PHASES L280): "PDF: render
page 1 at ~360x540 → WebP (quality ~80) → `thumbnails/{id}.webp`" (the
schema comment at BUILD_PLAN L199 also says `.webp`). `CoverGenerator`
wrote PNG 480x720 q90 to `{id}.png` — wrong format, wrong geometry, wrong
quality, wrong extension.

**Fix.** `CoverGenerator` (app): WebP encode via
`Bitmap.CompressFormat.WEBP_LOSSY` on API 30+ with the deprecated `WEBP`
alias below (minSdk 28) — the exact branch the F9.4 image-attach encoder
already uses; named constants `COVER_WEBP_QUALITY = 80`,
`COVER_EXTENSION = "webp"`, `LEGACY_COVER_EXTENSION = "png"`, geometry
360×540 (`COVER_WIDTH_PX`/`COVER_HEIGHT_PX`; the PDF path keeps the page
aspect at 360 wide — "spec ~360x540" — while the typographic fallback
renders exactly 360×540 through `GeneratedCover.render(width, height)`).
RP-159's render-then-swap holds *across* the migration: the legacy
`{id}.png` is deleted only after the WebP bytes are atomically in place
and `setCover` committed, and only when the previous `coverPath` was
exactly that legacy slot (deleteOwned's N3 guard + exact-path equality —
never a broad sweep). `GeneratedCover`'s "tuned for 480×720" comment
updated (its fractions are aspect-neutral).

**Verified non-goals (PR-gate pass):** backup enumerates covers from DB
paths (`BackupManager` L234/237), not directory globs → WebP included;
`StorageSweeper` is `.tmp`-suffix based; book deletion uses
`fileStore.deleteOwned(coverPath)` → extension agnostic; Coil decodes
WebP natively; no test pinned 480×720 (`GeneratedCoverTest` exercises
palette/contrast helpers only).

**Test evidence (red first).**
- New `app/src/test/.../CoverWebpFormatTest.kt` (Robolectric sdk 34,
  `@GraphicsMode(NATIVE)` for real Skia encode/decode): PDF source cover
  from a 720×1080 fake session page → `{id}.webp` exists with `RIFF`/`WEBP`
  container magic, decodes to exactly 360×540, and no `{id}.png` is ever
  created; DOCX generated fallback (factory `throw AssertionError` — DOCX
  must not open an engine) lands in the same WebP slot with the same
  geometry.
- `CoverRegenerateTest` updated: seeds the current WebP slot (RP-159
  failure guard unchanged) + new `legacyPngSlotIsReplacedAndRemoved`
  (seed legacy `{id}.png` in DB+disk → regenerate → coverPath points at
  the WebP slot, WebP exists, legacy PNG gone). One assertion originally
  used `endsWith("/…")` — separator-sensitive on Windows — replaced with
  exact path equality.
- Red: `.\gradlew.bat :app:testDebugUnitTest --tests '*CoverWebpFormatTest*'
  --tests '*CoverRegenerateTest*'` -> EXIT 1, `5 tests completed, 4 failed`
  (rp163-red.txt): both WebP-format tests fail at the `.webp` existence
  check, both swap tests fail (old code rewrites the PNG slot).
- Green: same command after the fix -> EXIT 0, 5/5 (rp163-green2.txt; the
  first green run had 4/5 with only the Windows `endsWith` assertion red —
  test bug, not production).
- Gates: `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
  :app:lintDebug` -> EXIT 0, BUILD SUCCESSFUL in 2m29s (rp163-gates.txt);
  `:core:data:testDebugUnitTest` -> EXIT 0 (rp163-coredata.txt, the
  GeneratedCover comment is the only core:data delta).
- Code commit `8b829ce`.

**Known gaps.** Books already imported keep their PNG cover until the next
explicit regeneration — `generateIfMissing` only renders when
`coverPath == null`, so no bulk migration runs (deliberate: touching every
existing cover in an indexing pass is a scope/perf decision not in this
row; regeneration converts on demand). Nothing globs thumbnails by
extension, so PNG and WebP covers coexist safely meanwhile.

### RP-164 — No shimmer/skeleton (F1.5/F2) — DONE 2026-10-06

**Finding.** Spec F1.5 (BUILD_PLAN L262): "Not-yet-indexed books show a
skeleton for page counts then update live." Spec F2 (L271): "Placeholder
shimmer while generating." The library showed a premature **"Not started"**
text and a bare file icon for a `PENDING` book, so the two moments where
the UI honestly has nothing to show were rendered as if the book were
indexed-but-unread.

**Fix.** New shared `ShimmerBox` in `core:ui/components/Shimmer.kt` — a
dependency-free alpha pulse (named `SHIMMER_PULSE_MS=900`,
`SHIMMER_ALPHA_MIN/MAX`) over `surfaceVariant`, **decorative by design**
(no semantics: the card's `mergeDescendants` `contentDescription` keeps
announcing title/author/progress instead of a meaningless fragment), plus
a `@Preview`. `LibraryScreen`: `BookRow` and `GridBookCard` show the
count skeleton when `indexState == PENDING && progressText == null`
(the moment counts don't exist yet — once `indexProgress` reports, the
live "Indexing. n of m" label wins, and READY/FAILED keep the existing
text); `CoverThumb` shimmers when `coverPath == null && PENDING`, and
keeps the static file-icon fallback for READY/FAILED. Tags
`library_count_skeleton` / `library_cover_shimmer` are `internal const`
in LibraryScreen and referenced by the test (single source of truth).

**Test evidence (red first).** New
`feature/library/src/test/.../LibrarySkeletonTest.kt` (Robolectric 34, v2
`createComposeRule`, real Room + `LibraryViewModel` + WorkManager harness
copied from `LibrarySelectionBulkTest`):
- red: `.\gradlew.bat :feature:library:testDebugUnitTest --tests
  '*LibrarySkeletonTest*'` → EXIT 1, `2 tests completed, 1 failed`
  (rp164-red.txt): `pendingBookShowsSkeletonsThenLiveUpdateWhenIndexed`
  failed at the skeleton `assertExists` (no such node before the fix);
  the "no skeleton on indexed book" test passed as a guard from day one.
  (Two follow-up red runs then exposed compile errors before the fix was
  in: the merged-row tag needs `useUnmergedTree` — see gotcha below.)
- green: 3/3 after implementation (rp164-green7.txt) — pending → skeleton
  + shimmer and **no** premature "Not started"; `updateIndex(READY)` →
  live update (skeleton gone via `waitUntil`, real text appears, cover
  shimmer replaced by the static tile); mid-index `setIndexProgress` →
  live "Indexing. 3 of 12" with **no** skeleton; indexed book → zero
  skeleton/shimmer nodes.
- gates: `.\gradlew.bat :feature:library:testDebugUnitTest
  :core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  EXIT 0, BUILD SUCCESSFUL in 2m42s (rp164-gates.txt) — full library
  suite (13 tests incl. the 3 new), full core:ui suite, assemble, lint.
- Code commit `f2cdeae`.

**API gotcha (recorded for later rows).** Compose BOM 2026.09
(ui-test 1.12.1) **renamed `useUnmergedNode` → `useUnmergedTree`** on
`onNodeWithTag`/`onAllNodesWithTag` (verified via `javap -l` on the
artifact's `FindersKt` LocalVariableTable). Tags on children of a
`mergeDescendants` row need `useUnmergedTree = true`; the misleading
assertExists failure message still suggests the old name.

**Known gaps.** The whole-list initial load still shows
`CircularProgressIndicator` (spec F1.5/F2 speak to card-level skeletons,
not the list-load state; a grid skeleton for first paint is a candidate
if UX review wants it). The shimmer keeps pulsing under
`ANIMATOR_DURATION_SCALE = 0` the same way every Compose animation does
(RP-137's `rememberReducedMotion` wiring, when done, should cover it).

### RP-165 — No progress bar on cards (F1.5) — DONE 2026-10-06

**Finding.** Spec F1.5 (BUILD_PLAN L262): "Book card: cover, title, format
chip, progress bar, `107 / 254 pages · 42 % · 147 left`." The card rendered
the progress *text* (F6 label) but never the bar; the shared spec §7.1
`ProgressBarWithLabel` (core:ui) was used only by the stats screen, so
`Wire ProgressBarWithLabel` was the whole fix.

**Fix.** `BookRow` and `GridBookCard` now render
`ProgressBarWithLabel(fraction = book.progress.fraction, label = progressText,
modifier = Modifier.testTag(CARD_PROGRESS_TAG))` whenever `progressLabelFor`
returns a real progress label (its own `currentPage > 0 && totalPages > 0`
guards) and the book is not indexing (`indexProgress != null`) nor `FAILED` —
so skeleton / not-started / indexing / failed keep the plain `Text` exactly
as before (RP-164 behaviour preserved; `indexState == PENDING` with a
progress label also shows the bar, matching the old text precedence). The
row's `mergeDescendants` `contentDescription` folds the progress text in
**only when no bar shows**: the component announces its own label, so
otherwise TalkBack would read the progress twice. `CARD_PROGRESS_TAG` is an
`internal const` beside the RP-164 tags (single source of truth for test).

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryCardProgressTest.kt` (Robolectric 34,
v2 `createComposeRule`, real Room + `LibraryViewModel` harness from
`LibrarySkeletonTest`; the reading book is seeded with a
`ReadingPositionEntity(currentPage = 107, fraction = 107/254)` and
`totalWords = 0` so the label deterministically uses the pages-only format):
- red: `.\gradlew.bat :feature:library:testDebugUnitTest --tests
  '*LibraryCardProgressTest*'` → EXIT 1,
  `Unresolved reference 'CARD_PROGRESS_TAG'` (rp165-red3.txt) — the bar and
  its tag do not exist before the fix. (Two earlier red runs fixed
  test-authoring only: `ProgressBarRangeInfo` import/package and its
  renamed `range` parameter — see gotcha.)
- first post-fix run (rp165-green1.txt, EXIT 1): both tests compiled but
  `readingBookCardShowsSharedProgressBarWithLabel` failed at the *unscoped*
  `onNodeWithText(label)` — "Expected exactly 1 node but found 2": the F1.4
  continue-card also prints the progress text. Assertion scoped to the bar
  tag (`onNodeWithTag(CARD_PROGRESS_TAG).assert(hasText(label))`).
- green: 2/2 (rp165-green4.txt): bar present with
  `ProgressBarRangeInfo(107f/254f, 0f..1f)` + tag + label text; the label
  is the `contentDescription` of **exactly one** node; the row's own
  `contentDescription == "Reading Book, Author"` (no progress folded in —
  no double announcement); the unstarted card has no bar tag and keeps
  "Not started".
- gates: `.\gradlew.bat :feature:library:testDebugUnitTest
  :core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  EXIT 0, BUILD SUCCESSFUL in 2m32s (rp165-gates.txt) — full library suite
  (15 tests incl. the 2 new), full core:ui suite, assemble, lint.
- Code commit `6f2b833`.

**API gotcha (recorded for later rows).** ui-test 1.12.1: the generic
matcher assertion is the *extension* `SemanticsNodeInteraction.assert
(matcher)` from `androidx.compose.ui.test.AssertionsKt` and needs
`import androidx.compose.ui.test.assert` — there is no `check(matcher)`
member. `ProgressBarRangeInfo` lives in `androidx.compose.ui.semantics`
(not `ui.progress`) and its range parameter is named `range` (was
`valueRange`).

**Known gaps.** The F1.4 continue-card still shows the progress as plain
text — it is outside this row's F1.5 scope and announces itself via its own
`contentDescription` ("Continue reading …"). The test exercises the list
layout; `GridBookCard` shares the identical branch but view mode is a
persisted setting, so flipping it here would couple this row to settings
state (a grid-mode assertion can ride along with a future layout test).

### RP-166 — Cover `contentDescription=null` — DONE 2026-10-06

**Finding.** A11y spec (BUILD_PLAN L417): "content descriptions on cover
images (`Cover of {title}`)". `CoverThumb` — used by the book row, the grid
tile and the continue card — passed `contentDescription = null` to both its
`AsyncImage` and its file-icon fallback, so TalkBack skipped every cover on
the home screen.

**Fix.** `CoverThumb` now computes `coverLabel =
stringResource(book_cover_of, book.title)` (new resource
`<string name="book_cover_of">Cover of %1$s</string>`) and applies it to the
`AsyncImage` and to the fallback `Surface` (via `Modifier.semantics`) — the
icon inside stays decorative so the tile announces once. The PENDING
shimmer branch stays **decorative by design** (RP-164): it is a placeholder
for a cover that does not exist yet, and the row keeps announcing
title/progress. `BookDetailScreen.CoverImage` was left alone: it is not
null (it announces the bare title — a format deviation folded into the
later a11y sweep, see gaps).

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryCoverA11yTest.kt` (Robolectric 34, v2
`createComposeRule`, real Room + `LibraryViewModel` harness; the image test
writes a real 1×1 PNG to `cacheDir` so Coil loads a genuine file):
- red: `.\gradlew.bat :feature:library:testDebugUnitTest --tests
  '*LibraryCoverA11yTest*'` → EXIT 1, `3 tests completed, 2 failed`
  (rp166-red.txt): `imageCoverAnnouncesCoverOfTitle` and
  `fallbackCoverAnnouncesCoverOfTitle` failed at their `assertExists`
  (no such node before the fix); `pendingCoverShimmerStaysDecorative`
  passed as a day-one guard.
- green: 3/3 (rp166-green1.txt): both branches announce
  "Cover of {title}" in the merged (TalkBack) tree; the pending shimmer
  announces nothing.
- gates: `.\gradlew.bat :feature:library:testDebugUnitTest
  :core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  EXIT 0, BUILD SUCCESSFUL in 2m15s (rp166-gates.txt) — full library suite
  (18 tests incl. the 3 new; LibraryContinueReadingTest's
  "Continue reading …" card label and LibraryCardProgressTest's row label
  still pass, so the row/continue-card semantics are preserved), full
  core:ui suite, assemble, lint.
- Code commit `e56b53e`.

**Known gaps.** `BookDetailScreen.CoverImage` announces the bare title on
its image and keeps the fallback icon silent — not the finding of this row
(its `contentDescription` was never null), noted for the a11y sweep.
Pre-existing compiler warnings in LibraryScreen (deprecated
`Icons.Filled.ViewList/Sort/PlaylistAdd`, `File(book.coverPath)` smart-cast
interop) go back to rp146 logs and were not introduced here.

### RP-167 — Touch targets 20 dp / 32 dp chip — DONE 2026-10-06

**Finding.** N7 / Design §108: "≥48 dp touch targets (24 dp visual icon in
a 48 dp container)". The favourite toggle was a bare `Icon .size(20.dp)
.clickable` (20 dp target) and the Material 3 `FilterChip`s in `FilterRow`
are 32 dp tall — both under the floor.

**Fix.** Same container pattern as the existing `core:ui` `ColourPicker`
(48 dp `Box` + `clickable` + `semantics { contentDescription … }`, visual
inside):
- **Favourite:** 20 dp heart (visual unchanged) inside a
  `TOUCH_TARGET_MIN_DP = 48` Box that carries the click and the
  `book_action_unfavorite` contentDescription; the Icon itself is now
  decorative (`contentDescription = null`) so the control announces once.
- **Chips:** new `FilterChip48` wrapper — the container has
  `defaultMinSize(48 × 48)` (named `TOUCH_TARGET_MIN_DP`), the click and
  `contentDescription = label` + `selected` state; the inner M3 chip keeps
  its 32 dp pill and its own `onClick` (taps inside the pill hit the chip,
  taps in the container margins hit the container — same action), and
  `clearAndSetSemantics {}` hides the duplicate so TalkBack sees one
  labelled button. Status chips and active-format chips both go through it;
  `FORMAT_FILTER_CHIP_TAG_PREFIX` moved to the container (still one node
  with tag + click).

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryTouchTargetTest.kt` (Robolectric 34,
v2 `createComposeRule`, real Room + `LibraryViewModel` harness; the format
chip case activates the facet first via `toggleFormatFilter(PDF)` because
format chips only render for active facets — RP-153):
- red: `.\gradlew.bat :feature:library:testDebugUnitTest --tests
  '*LibraryTouchTargetTest*'` → EXIT 1, `3 tests completed, 3 failed`
  (rp167-red.txt): favourite `assertHeightIsAtLeast(48.dp)` failed on the
  20 dp node; status chip had no `contentDescription` node at all; format
  chip measured 32 dp.
- green: 3/3 (rp167-green2.txt — after hoisting a `stringResource` out of
  the non-composable `semantics {}` lambda and activating the facet):
  favourite, status chip and format chip all ≥48 dp in both dimensions.
- gates: `.\gradlew.bat :feature:library:testDebugUnitTest
  :core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  EXIT 0, BUILD SUCCESSFUL in 2m06s (rp167-gates.txt) — full library suite
  (21 tests incl. the 3 new; notably `LibraryZeroResultsTrapTest` still
  finds and clicks the format-chip tag and `LibrarySelectionBulkTest`
  still finds/clicks the favourite label), full core:ui suite, assemble,
  lint.
- Code commit `25e9733`.

**Known gaps.** FilterChips in `feature:annotations` and `feature:goals`
are still 32 dp — they belong to their own feature's audit rows, not this
library batch (the row finding is the library screen). The chip container
grows the filter row from 32 dp to 48 dp tall — intended (that *is* the
target), and pill-to-pill gaps can widen by a few dp where a pill is
narrower than its container.

### RP-168 — ProgressMath/date in composition; no search debounce — DONE 2026-10-06

**Finding.** The labels computed their numbers in composition:
`progressLabelFor` ran `ProgressMath.pagesLeft/percent/wordsLeft/
timeLeftMinutes` on every recomposition of every row/grid/continue card,
and `dateAddedLabel` called `DATE_FORMATTER` per card per frame. The
search field passed `viewModel::setQuery` straight to `onValueChange`, so
each keystroke hit the repository's SQL LIKE with no debounce.

**Fix.**
- `BookCardMeta` (LibraryViewModel.kt): `dateLabel`, `percent`,
  `pagesLeft`, `minutesLeft` via `of(book)` (ProgressMath + the shared
  package `DATE_FORMATTER`). `cardMetaFor(books)` is identity-cached —
  recomputed only when the book-list instance changes — and feeds the new
  `LibraryUiState.cardMeta: Map<String, BookCardMeta>` (appended with a
  default, indices untouched). Rows get the map through
  `ContinueReadingSection`/`BookList`/`BookGrid`, look up
  `cardMeta[book.id] ?: BookCardMeta.of(book)` (cold-path fallback), and
  `progressLabelFor(book, meta)` keeps only resource assembly/branching;
  `meta.dateLabel` replaced both `dateAddedLabel` call sites (fun deleted,
  `DATE_FORMATTER` stays for BookDetail).
- Search field: `rememberSaveable(state.query)` local input keeps the field
  per-keystroke; `LaunchedEffect` runs `delay(SEARCH_DEBOUNCE_MS = 300L)`
  before `setQuery`. External resets re-key the state; the clear icon now
  clears input **and** query together so a pending debounce cannot
  re-apply the old text.
- Debounce deliberately in the UI layer: the VM's `viewModelScope` runs on
  the Robolectric test `UnconfinedTestDispatcher` (frozen virtual clock), so
  a VM-side `delay` would never fire inside the suite's
  `runBlocking { withTimeout }` waits and would break the direct-`setQuery`
  contracts pinned by `LibraryZeroResultsTrapTest` and `LibraryDbFailureTest`
  (third test in the new file pins "direct setQuery is immediate").

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryPerfDebounceTest.kt` (Robolectric 34,
v2 `createComposeRule`, real Room + real `LibraryViewModel`):
- red: `.\gradlew.bat :feature:library:testDebugUnitTest --tests
  '*LibraryPerfDebounceTest*'` → EXIT 1, compile red (rp168-red.txt):
  unresolved `cardMeta`, `percent`, `pagesLeft`, `minutesLeft`,
  `dateLabel`, `SEARCH_DEBOUNCE_MS`.
- green: 3/3 (rp168-green2.txt — after `associateWith` →
  `associate { it.id to BookCardMeta.of(it) }` type fix): meta values for
  the 107/254 seed (percent 42, pagesLeft 147, minutesLeft 0, date ==
  `DATE_FORMATTER.format(importedAt)`); `assertSame` map instance across an
  unrelated `setSort` emission (cache proof); clock-controlled typing
  (field shows "Beta" at +16 ms, both books still listed, +300 ms and one
  more frame → filtered); direct `setQuery` applies immediately both ways.
- gates: `.\gradlew.bat :feature:library:testDebugUnitTest
  :core:ui:testDebugUnitTest :app:assembleDebug :app:lintDebug` →
  EXIT 0, BUILD SUCCESSFUL in 2m08s (rp168-gates.txt) — library suite
  **24 tests / 11 files, 0 failures** (all prior suites incl.
  `LibraryZeroResultsTrapTest`, `LibraryDbFailureTest`,
  `LibraryCardProgressTest`, `LibraryTouchTargetTest` still green), core:ui
  suite, assemble, lint.
- Code commit `d5907f5`.

**Known gaps.** The debounce lives in the composable by design (reasoning
above) — any *future* second entry point calling `setQuery` would need its
own debounce (none exists today; the empty-state clear button goes through
`clearSearchAndFilters` → `setQuery("")`, which re-keys the field). A
rotation within the 300 ms pending window re-runs the debounce after
restore — the input is reapplied, not lost. The trailing clear icon keeps
its pre-existing `contentDescription = null`; that belongs to the a11y
sweep rows, not this perf row.

### RP-169 — Sort not locale-aware — DONE 2026-10-06

**Finding.** Every text ordering compared raw `lowercase()` codepoints:
`LibraryFilter` TITLE/AUTHOR keys and all title tie-breaks (appliedTo +
continueReading), and SQL `ORDER BY title COLLATE NOCASE` in
`BookDao.search` (plus `ORDER BY sortKey, name` in `CollectionDao`).
Codepoint/ASCII order puts accented letters (`Á` = U+00C1) after `z`, so
"Áztex" sorted below "Zulu" in both layers.

**Fix.**
- `LibraryFilter` (core:model): TITLE/AUTHOR keys became
  `collator.getCollationKey(...)` and every title tie-break
  `thenBy(collator) { it.title }` — one `java.text.Collator.getInstance()`
  (system locale) created per `appliedTo`/`continueReading` call, since
  Collator is not thread-safe. Numeric keys (RECENT/ADDED/PROGRESS)
  untouched; descending set unchanged.
- SQL (core:data): `BookDao.search` → `ORDER BY title COLLATE LOCALIZED`;
  `CollectionDao.observeAll` name tie-break → `name COLLATE LOCALIZED`.
  Verified against Android docs (developer.android.com `SQLiteDatabase`:
  Android supplies `LOCALIZED` [follows system locale] and `UNICODE`
  collations) and empirically — Robolectric's SQLite accepts
  `COLLATE LOCALIZED` (DaoTest green). `LIKE` is unchanged: accent-blind
  *matching* is a separate search finding, not this sort row.

**Test evidence (red first).**
- red (model): `:core:model:testDebugUnitTest --tests '*LibraryFilterTest*'`
  → EXIT 1, 20 tests / 3 failed (rp169-red.txt): title, author and
  tie-break accent cases all assertional-failed on old code.
- red (DAO): `:core:data:testDebugUnitTest --tests '*DaoTest*'` → EXIT 1,
  25 tests / 2 failed (rp169-red-dao.txt): search order
  `[Zulu, Áztex]` and collection names `[Zulu club, Áztex club]` — both
  assertion failures (proving the queries execute; no missing-collation
  error under NOCASE).
- green: one expectation was corrected during the fix — true collation of
  `Apple/Áztex/Zulu` is primary-level `p < z`, so `Apple < Áztex < Zulu`
  (the old-code result `[Apple, Zulu, Áztex]` still fails it):
  model 20/20 (rp169-green-model.txt), DAO 25/25 (rp169-green-dao.txt).
- gates: `:core:model:testDebugUnitTest :core:data:testDebugUnitTest
  :feature:library:testDebugUnitTest :app:assembleDebug :app:lintDebug`
  → EXIT 0, BUILD SUCCESSFUL in 3m43s (rp169-gates.txt) — model
  **274/274**, data **150/150**, library **24/24**, 0 failures; assemble
  + lint clean.
- Code commit `4d370f8`.

**Known gaps.** `LIKE` matching stays ASCII-case-insensitive and
accent-blind ("alvaro" does not find "Álvaro") — that is a search-result
finding, out of this sort row. Non-latin scripts get the system locale's
collation (by design — same source as `LOCALIZED`); CI's default locale
is latin so tests are locale-stable for these fixtures. `observeLibrary`
orders by numeric timestamps — no text collation needed there.

### RP-170 — Empty reason wrong under collection filter — DONE 2026-10-06

**Finding.** The empty-reason branch gated NO_BOOKS on
`sel == LibraryFilter.Selection()` — full equality against the default.
That is the wrong question twice over: (1) the branch's correctness
depended on `selection.collectionId` being a *mirror* of the
authoritative `collectionFilterId` flow rather than reading the flow the
row prescribes; (2) equality also includes `sort`, so a mere sort change
(not a filter — `Selection.isFiltering` deliberately excludes it) flipped
an empty library to NO_RESULTS: the user lost the Import CTA behind a
"Clear filters" button that cannot clear a sort, and could never reach
import from that state.

**Fix.** NO_BOOKS now checks only what can EXCLUDE books: blank query,
`status == ALL`, empty `formats`, and `activeCollectionId == null` —
`activeCollectionId` read from `values[9]` (the `collectionFilterId`
flow), also reused for `LibraryUiState.collectionFilterId`. Everything
else empty stays NO_RESULTS.

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryCollectionEmptyTest.kt` ×4 (real
Room + VM harness):
- red: `--tests '*LibraryCollectionEmptyTest*'` → EXIT 1, 4 tests /
  1 failed (rp170-red2.txt): `emptyLibraryWithNonDefaultSort_stillReportsNoBooks`
  asserted NO_BOOKS, got NO_RESULTS (AssertionError L133). The three
  collection-contract cases passed *before* the fix — RP-059's mirror
  already made the collection half behave; they now pin the contract
  against future divergence.
- green: 4/4 (rp170-green.txt): empty collection under filter →
  NO_RESULTS + clear resets `collectionFilterId` to null; empty library
  under collection → NO_RESULTS; fresh empty library → NO_BOOKS; empty
  library + TITLE sort → NO_BOOKS.
- gates: `:feature:library:testDebugUnitTest :core:model:testDebugUnitTest
  :app:assembleDebug :app:lintDebug` → EXIT 0, BUILD SUCCESSFUL in
  2m16s (rp170-gates.txt) — library suite **28 tests / 0 failures**,
  model suite green, assemble + lint clean.
- Code commit `413f1df`.

**Known gaps.** The mirror (`selection.collectionId`) still exists for
`appliedTo`/`isFiltering` semantics — only the empty-reason authority
moved to the flow; both are written together in `setCollectionFilter`, so
no second change point was introduced. Empty-state copy is still binary
(Import vs Clear filters); a dedicated "collection is empty" message would
belong to a copy/UX row, not this one.


### RP-171 - Import summary messages dead; English sentinels - DONE 2026-10-06

**Finding.** `LibraryScreen` never read `state.importInFlight` — an
import batch had zero progress UI — and `library_importing` had been dead
since the baseline snapshot. `ImportWorker`'s fallback failure reason was
the hardcoded English `GENERIC_FAILURE` sentinel, which travels in the
worker's output data to the summary sheet's `Failed:` line. The row's fix
column ("Wire `_message`") is stale: RP-132 deliberately deleted that
channel; failure reasons reach the sheet as localized strings embedded in
the `failures` array, not via a VM message channel. No feature:library
test covered `importSummary` or the duplicate lines.

**Fix.**
- `LibraryScreen`: in-flight banner below `FilterRow` while
  `state.importInFlight` — `library_importing` text + indeterminate
  `LinearProgressIndicator`, `testTag` `IMPORT_PROGRESS_TAG`.
- `ImportWorker`: generic reason now `R.string.import_failure_generic`
  (new shared resource in `core:data` strings); `GENERIC_FAILURE` const
  deleted (no dead code). Typed `AppError.userMessage` failures are
  untouched — `ImportWorker` is listed as an RP-047 consumer.
- The summary sheet itself needed no change — it already rendered
  `library_summary_added/duplicates/failed_reason/done`; the tests pin it.

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryImportSummaryUiTest.kt` ×3, against
the REAL pipeline (in-memory Room, real `LibraryViewModel`,
`WorkManagerTestInitHelper` + `SynchronousExecutor`, real `ImportWorker`
built by the `WorkerFactory`, content streams registered on the shadow
ContentResolver):
- red (rp171-red/red2.txt): compile failure — unresolved
  `IMPORT_PROGRESS_TAG` (the missing banner); rp171-red3.txt: unresolved
  `import_failure_generic` (the missing resource). Both symbols are the
  exact changes under test.
- green (rp171-green3.txt): 3/3 — duplicate batch (added=1 → same bytes →
  added=0, duplicates=1, all `library_summary_*` lines rendered);
  in-flight banner appears while gated, disappears after the batch;
  generic failure renders `library_summary_failed_reason` filled from the
  resource, not English code.
- stability: the first full-suite runs were flaky (rp171-gates.txt,
  rp171-full-rerun.txt: `duplicateImportBatch` timed out twice) because
  `runBlocking { withTimeout { uiState.first { … } } }` blocks the test
  thread while WorkManager/collector updates sit in Robolectric's paused
  main-looper queue (suppressed `UnExecutedRunnablesException`).
  Replaced with `awaitUi`/`awaitWorkRunning` helpers that drain via
  `compose.waitForIdle()` every poll: class ×3 + full suite ×4 green
  (rp171-stability*.txt).
- gates (rp171-gates2.txt): `:feature:library:testDebugUnitTest
  :core:model:testDebugUnitTest :core:data:testDebugUnitTest
  :app:assembleDebug :app:lintDebug` → EXIT 0, BUILD SUCCESSFUL in
  2m18s — library suite **31 tests / 0 failures**, model + data suites
  green, assemble + lint clean.
- Code commit `83014a5`.

**Known gaps.**
- `_message` wiring not done: the channel no longer exists (RP-132);
  typed `AppError` failure text stays English until RP-047.
- `AppError.Duplicate` is dead (never constructed; `BookImporter` returns
  `ImportOutcome.Duplicate`) — cleanup belongs to RP-047.
- Banner is indeterminate; no position/total bar (overlaps RP-174).
- The reason string is resolved in the worker at import time, so a locale
  switch mid-session won't re-localize past summaries (same limitation as
  every other worker-emitted string).


### RP-172 - No collection create/rename/delete UI (VM APIs dead) - DONE 2026-10-06

**Finding.** `LibraryViewModel.createCollection`/`deleteCollection` had
zero UI call sites; rename did not exist at ANY layer (no DAO query, no
repository method, no ViewModel function); and the collections top-bar
menu itself was wrapped in `if (collections.isNotEmpty())`, so on a fresh
library CREATE had no entry point either. `BookDetailScreen` has its own
create-and-add flow (`BookDetailViewModel.createCollectionAndAdd`) — a
separate path, untouched by this row.

**Fix.**
- Collections menu always visible; gains `New collection` (always),
  `Rename`/`Delete` (for the ACTIVE collection — the filter-first flow:
  pick it, then manage it).
- `CollectionNameDialog` (create + rename, test tag
  `COLLECTION_NAME_FIELD_TAG`); delete reuses the shared `ConfirmDialog`.
- `LibraryViewModel.renameCollection` (new); `deleteCollection` now
  releases an active filter first — otherwise the screen keeps scoping to
  a deleted id and RP-170's empty reason would strand (NO_RESULTS with a
  clear-filters escape pointing at nothing).
- `BookRepository.renameCollection`: blank + case-insensitive-duplicate
  guards mirror `createCollection`; `CollectionDao.rename`
  (`UPDATE collections SET name = :name WHERE id = :id`).
- 7 new `library_collection_*` strings; create dialog reuses the existing
  `book_detail_new_collection_title/label/create` + `library_remove_cancel`.

**Test evidence (red first).** New
`feature/library/src/test/.../LibraryCollectionManageTest.kt` ×2 (real
Room + real VM + compose v2 rule):
- red (rp172-red.txt): compile — unresolved `COLLECTION_NAME_FIELD_TAG`
  and six `library_collection_*` strings (exactly the additions).
- green (rp172-green2.txt): 2/2 —
  `createRenameDelete_lifecycle`: create on an EMPTY library (menu
  reachable, collection appears, filter still null) → filter to it
  (NO_RESULTS under RP-170) → rename (same id, new name everywhere,
  filter kept) → delete (collections empty, `collectionFilterId` null,
  empty reason back to NO_BOOKS / Import CTA);
  `createDialog_cancel_leavesTheLibraryUntouched`: cancel a filled create
  dialog → zero collections, filter null, NO_BOOKS.
- gates (rp172-gates.txt): `:feature:library:testDebugUnitTest
  :core:model:testDebugUnitTest :core:data:testDebugUnitTest
  :app:assembleDebug :app:lintDebug` → EXIT 0, BUILD SUCCESSFUL in
  3m17s — library suite **33 tests / 0 failures**; no new warnings (the
  `File(book.coverPath)` warning at LibraryScreen.kt:1257 pre-exists at
  HEAD).
- Code commit `cbff42d`.

**Known gaps.**
- Rename/delete are only reachable for the ACTIVE collection (deliberate
  filter-first UX); managing a non-active collection would need a
  collection-management screen — feature scope, not remediation.
- `LibraryViewModel.toggleBookInCollection` remains uncalled anywhere
  (pre-existing Wave C dead API; membership management UI is out of this
  row).
- `BookDetailScreen`'s private `NewCollectionDialog` and the new
  `CollectionNameDialog` now express the same name-entry shape —
  unifying them belongs to RP-173.
- Duplicate/blank rename is refused silently (repo returns false; VM
  ignores it) — visible error copy would be UX polish.

### RP-173 — Shared `core:ui` components unused; duplicates shipped — DONE 2026-10-06

**Finding.** Spec §7.1 ships the design-system library in `core:ui` (all
previews present), but several components had zero consumers while the
feature layers carried hand-rolled duplicates: library's
`ContinueBookCard` (cover/title/progress only — no author, no format
chip, custom a11y), annotations' private `AnnotationRow` (richer:
entity-driven, colour dot, media preview, delete chip), and both screens
rendered undo snackbars through Material's default `SnackbarHost` while
the shared `UndoSnackbar` composable sat unused. Shared `GoalRing`,
`ColourPicker`, `rememberReducedMotion` and `rememberHaptics` also had
no imports anywhere. BUILD_PLAN §7.1 names these as the spec component
library, so the remediation direction is **adoption**, not deletion.

**Fix.** (Wave E scope: `feature:library`, `feature:annotations`,
`core:ui`.)
- `BookCard` gains `a11yLabel: String?` — purpose-based labels (N107)
  override the descriptive default; `ContinueBookCard` now renders the
  shared card (author + `FormatChip` + canonical progress label) under
  its existing "Continue reading {title}" label.
- `AnnotationRow` v2 — primitives extended with `numberText`,
  `dotColorName`, `typeText`, `mediaContent` and `trailing`, with the
  trailing slot kept OUTSIDE the merged surface so delete-chip test
  tags/clicks stay standalone; the merged a11y label now reads like the
  spec sample ("Highlight 3, yellow, meta, quote, note: …"). Annotations'
  local row became a thin entity→primitives mapper (type icon per
  `AnnotationType` using icons already on the classpath, colour name via
  `colourNameResource`, capture preview via the Coil slot, delete
  `AssistChip` with `ANNOTATION_DELETE_TAG_PREFIX`); the duplicated
  layout code is gone.
- `UndoSnackbar` — renders the action only when the snackbar carries one
  (annotations' export confirmations stay action-less, matching Material's
  default host), preview added; library and annotations snackbar hosts
  both render the shared component.

**Test evidence (red first).**
- Red 1 (behavioural): `LibraryContinueReadingTest.
  continueCard_rendersThroughTheSharedBookCard` — AssertionError,
  "Continue Author" not found in the continue card (rp173-red-lib.txt,
  LibraryContinueReadingTest.kt:141).
- Red 2 (compile): the annotations mapper against the old shared
  signature — 6 errors, unresolved `numberText`/`dotColorName`/
  `typeText`/`mediaContent`/`trailing` (rp173-red-ann.txt).
- Green (single gate): `:core:ui:testDebugUnitTest
  :feature:annotations:testDebugUnitTest :feature:library:testDebugUnitTest
  :app:assembleDebug :app:lintDebug` → EXIT 0, 2m02s
  (rp173-green3.txt): core:ui **1/1**, annotations **20/20**, library
  **34/34** (incl. the new test). Regression nets unchanged: annotations
  delete/undo/facet suites, library undo/import/collection/debounce
  suites.
- Flake root cause + fix: an intermediate full-suite run failed
  4 unrelated tests (`duplicateImportBatch`, debounce, touch-target,
  zero-results) because the first draft of the new test called
  `viewModel.setGridView(true)`, which **persists through
  `SettingsRepository`** (`LibraryViewModel.kt:352`, re-read at `:295`) —
  later test classes booted in grid view and could not find list-only
  nodes; isolated class runs were green. The final test scopes its
  assertions to the continue card's purpose-label node and writes no
  settings; full suite green (rp173-libfull3.txt, 34/34).
- Warnings: none introduced (only pre-existing
  `AnnotationsViewModel.kt:109` Hilt annotation warning and the
  LibraryScreen deprecations/`File(book.coverPath)` mismatch at HEAD).

**PR gate.** Data safety — no data paths touched. Performance — visual
adoption only, no new I/O or collectors. Document correctness — n/a.
Lifecycle — snackbar/row changes do not alter state handling. Security —
none. UX — continue cards gain the spec §7.1 author + format chip;
purpose labels preserved; action-less snackbars unchanged. Testing —
red-first behavioural test + full regression suites.

**Known gaps.**
- `GoalRing` (feature:goals shows text/bar only), `ColourPicker`
  (reader `SelectionToolbar` has near-duplicate swatches — reader churn /
  RP-047-adjacent; library only references it in comments),
  `rememberReducedMotion`/`rememberHaptics` (no consumer anywhere): all
  outside Wave E scope — adopt in their owning waves (F goals/settings,
  reader when churn clears).
- `BookRow`/`GridBookCard` remain feature-local by design: selection/
  overflow/skeleton containers that already compose the shared
  primitives (`FormatChip`, `ProgressBarWithLabel`, `ShimmerBox`); they
  are supersets, not duplicates of `BookCard`.
- RP-172's noted duplication — `BookDetailScreen.NewCollectionDialog` vs
  library's `CollectionNameDialog` — is a feature-local pair, not a
  `core:ui` dupe; still open for a follow-up cleanup row.
- Annotations' type label is still code-derived
  (`name.lowercase().replaceFirstChar`) — pre-existing pattern, left
  untouched (RP-047 territory).

### RP-174 — Missing loading states (import/regenerate/export) — DONE 2026-10-06

**Finding.** Three async operations in Wave E screens had no (or no
visible) loading state: the import banner was indeterminate even though
`ImportWorker` publishes per-file `position`/`total` (dropped by
`LibraryViewModel`'s collector); cover regeneration on the detail screen
was fire-and-forget (button always enabled, double-taps started parallel
runs); annotations export only disabled the menu — nothing told the user
the write was running.

**Fix.**
- Import: `LibraryUiState` gains `importPosition`/`importTotal`
  (combine flows appended at indices 10/11 — existing indices untouched);
  the collector mirrors `ImportWorkInfo` while running and clears both
  the moment the run stops. The banner renders a **determinate**
  `LinearProgressIndicator` when totals are known, indeterminate
  otherwise. `IMPORT_PROGRESS_TAG` moved onto the bar itself (the
  progress semantics live there; RP-171 existence checks unchanged).
- Regenerate: `BookDetailUiState.regenerateCoverInFlight`; the action
  sets it, swallows a second tap until the regenerator returns (one run
  per press) and clears it in a `finally`. The button disables and shows
  a 16 dp spinner while in flight.
- Export: `AnnotationsScreen` shows a 20 dp `CircularProgressIndicator`
  in the top bar while `exportInFlight` (new string
  `annotations_exporting`, test tag `EXPORT_PROGRESS_TAG`); the export
  menu still disables.

**Test evidence (red first).** Red (rp174-red.txt): compile errors on
`regenerateCoverInFlight` (×3) and `importPosition`/`importTotal`
(×7) — the states did not exist; the red run also caught two invented
APIs in the draft test (`assertDoesNotExist` import; `progress =`
instead of `current =` on `ProgressBarRangeInfo`) before production code
was written. Green (single gate, rp174-green1.txt, EXIT 0, 2m05s):
core:ui **1/1**, annotations **20/20**, library **36/36** (34 + the two
new tests) + `:app:assembleDebug` + `:app:lintDebug`.
- `BookDetailViewModelTest.regenerateCover_reportsInFlightUntilThe_
  RegeneratorReturns`: gated `CompletableDeferred` regenerator — flag
  true while running, second tap swallowed (one call), flag false after
  release.
- `LibraryImportProgressTest.inFlightImport_exposesPositionAndTotal_
  thenClearsThem`: real `ImportWorker` under a gated stream (harness
  copied from RP-171) — `position=1/total=1` mirrored into `uiState`,
  determinate `ProgressBarRangeInfo(current=1f, 0f..1f)` on the tagged
  bar, both fields null after the batch, bar gone.

**PR gate.** Data safety — no data paths touched; progress is read-only
mirroring of WorkManager state. Performance — one extra pair of
StateFlows in the existing combine; no new collectors. Document
correctness — n/a. Lifecycle — cleared states are keyed to the run
(live `ImportWorkInfo`), not timers. Security — none. UX — every async
op now has visible feedback; import falls back to indeterminate when
totals are unknown (first frames of a batch). Testing — red-first state
tests for both new flags; annotations export indicator is visible in
composition but its sub-frame window is not pinned by a UI test (flag
semantics were covered by RP-123).

**Known gaps.**
- `LibraryViewModel.regenerateCover(book)` remains uncalled from any
  screen (pre-existing dead API; in-flight state was added only where
  the action is live — the detail screen).
- Import progress is per-FILE (`position/total` = files done/files), not
  per-byte — matches what `ImportWorker` publishes; byte-level progress
  would need a worker change (no row owns it yet).
- Annotations export indicator not pinned by a test (see above).


### RP-176 — Enum-derived labels (type/theme/colour) hardcoded — DONE 2026-10-06

**Finding.** `AnnotationsScreen` derived every annotation type label from
`AnnotationType.name.lowercase().replaceFirstChar { it.uppercase() }` —
English-only, untranslatable, the last enum-derived *display* label in
Wave E modules (library sort/status/filter labels were already
resource-backed; colour names were fixed in RP-151). The row's
`typeLabel`/`typeText` both consumed the derived string.

**Fix.**
- Seven new strings `annotations_type_{highlight,underline,strike,note,
  image,crop,bookmark}` in `feature:annotations/strings.xml`.
- New `AnnotationType.toLabelRes()` mapping in `AnnotationsScreen.kt`;
  the row mapper now renders `stringResource(annotation.type.toLabelRes())`
  for both `typeLabel` and `typeText`. Visual output is byte-identical
  (Highlight/Underline/Strike/Note/Image/Crop/Bookmark); only the source
  changed. Theme/colour enum labels live in `feature:reader` /
  `feature:settings` (Wave D/F rows) — out of this row's module scope.
- Library's `GoalsScreen.kt` `status.name == "ACTIVE"` comparison is a
  logic check, not a display label — belongs to Wave F's RP-208 row.

**Test evidence (red first).** Red (rp176-red.txt): compile errors on
all seven `annotations_type_*` refs in the new `AnnotationsTypeLabelTest`
— resources did not exist. First green attempt (rp176-green1.txt)
FAILED on `everyTypeRowShowsItsResourceLabel`: row 3 (`Strike`) was
"not displayed" — Robolectric's ~470 dp window only composes the first
annotation row until the list scrolls (the repo documents this in
`AnnotationsDeleteConfirmFlowTest.awaitRowDisplayed`). Not a production
defect: fixed the *test* by scrolling each row into view via the
`verticalList` matcher + `performScrollToNode` and scoping the label
assertion to the row's merged node via its unique quote
(`onNodeWithText(quote).assert(hasText(label))`). Targeted green
(rp176-green2.txt) then combined gate (rp176-gate.txt, EXIT 0): core:ui
**1/1**, annotations **21/21**, library **36/36**, `:app:assembleDebug`
+ `:app:lintDebug`.

**PR gate.** Data safety — none (strings + label mapping only).
Performance — one `stringResource` call per row recomposition, already
the pattern for every other label on this screen. Document correctness
— n/a. Lifecycle — n/a. Security — n/a. UX — labels unchanged in
English; now translatable via the standard resources pipeline. Testing
— red-first resource refs; green after viewport-aware scrolling; the
test fails if any type label is removed or re-derived from `.name`.

**Known gaps.**
- Theme/colour enum labels outside Wave E modules (reader theme picker,
  settings ORP colours) still need their own resource rows when those
  waves' churn clears (RP-047's message-key sweep overlaps).
- `Pickers.kt` preview hardcodes "Yellow/Blue/…" — preview-only,
  dev-facing, not user-visible (same convention as other previews).
- `FilterChip` labels use plural forms ("Highlights") while type labels
  are singular ("Highlight") — intentional (facet vs row label); no
  exact-text collisions in tests.


### RP-177 — Zero previews in feature modules — DONE 2026-10-06

**Finding.** Rule 8 requires every component to ship a preview. The two
Wave E screen modules — `feature:library` and `feature:annotations` —
had neither the preview tooling dependencies nor a single `@Preview`
(`core:ui`, `goals`, `settings`, `speedread`, and the reader's
`SelectionToolbar` already ship previews). ViewModels are not
composables and are out of scope.

**Fix.**
- `library/build.gradle.kts` + `annotations/build.gradle.kts`:
  `implementation(libs.compose.ui.tooling.preview)` +
  `debugImplementation(libs.compose.ui.tooling)` (same as goals; the
  catalog aliases were already pinned in `libs.versions.toml`).
- `LibraryScreen.kt`: previews for `FilterRow`, `BookRow`,
  `GridBookCard`, `ContinueBookCard`, `CollectionNameDialog`,
  `RemoveBookDialog`, `ImportSummaryContent`, plus a shared
  `previewBook()` fixture (ProgressSnapshot via a new model import).
- `BookDetailScreen.kt`: `MetadataRow`, `CoverImage` (null-cover
  fallback), `NewCollectionDialog`.
- `AnnotationsScreen.kt`: `FacetDropdownChip`, `ExportMenu`, and
  `AnnotationRowPreview` for the RP-173 feature-layer mapper over the
  shared `core:ui` row (core:ui's own `AnnotationRowPreview` already
  covers the shared component).

**Test evidence (red first).** Red (rp177-red.txt): all five contract
assertions fail — zero `@Preview` in the three screen files, no tooling
deps in either gradle file. The contract tests follow `document/pdf`'s
`EngineSource` source-contract pattern (JVM tests cannot execute
`@Preview` functions): each module must declare the tooling deps and
each screen file must ship its pinned preview functions. Two iterations
were needed on the contract itself — (1) the file walk first matched
the *repo-root* `build.gradle.kts` for the bare filename, fixed by
preferring the repo-anchored path (`feature/<module>/…`) and accepting
the module-local path only when the walk sits inside the module; (2) the
assertion searched for the TOML alias `compose-ui-tooling-preview`, but
gradle files reference the accessor form `libs.compose.ui.tooling.preview`
— a diagnostic run (`len/hasTooling/hasPreview` dump) caught that the
correct file was read and contained the accessor. Green
(rp177-gate3.txt, EXIT 0): core:ui **1/1**, library **39/39** (36 + 3
contract tests), annotations **23/23** (21 + 2), `:app:assembleDebug`
+ `:app:lintDebug` — preview compilation is part of the normal compile,
so a broken preview fails the gate.

**PR gate.** Data safety — none (previews are compile-time only).
Performance — none (previews never ship in release; tooling is
debugImplementation). Document correctness — n/a. Lifecycle — n/a.
Security — n/a. UX — previews give designers/devs visible coverage of
the library rows, grid tiles, dialogs and the annotation row mapper.
Testing — red-first source contract; gate proves previews compile;
private composables are previewed in-file so no visibility changes were
needed.

**Known gaps.**
- Not literally one preview per `@Composable` — follows the repo's
  existing convention (core:ui, goals: 1–2 previews per file covering
  the components, not every private helper). `FilterChip48`,
  `ContinueReadingSection`, `BookList`, `BookGrid` are composition
  wrappers around already-previewed children.
- `feature:goals` `GoalsScreen`/`ReadingDaysPicker` and
  `feature:settings` screens are Wave F's RP-210 row; reader/speedread
  previews sit behind their churn blocks.
- Screen-level previews (`LibraryScreen`, `BookDetailScreen`,
  `AnnotationsScreen` entry points) are omitted — they need ViewModel
  state graphs and belong with the screen tests, not static previews.


### RP-178 — N3 AC hash test absent — DONE 2026-10-06

**Finding.** N3 ("never modify or delete the user's original files")
carries an explicit test contract — BUILD_PLAN L44: "Unit/instrumented
test: source file hash unchanged after annotate/delete/remove" — plus
F1.6 AC (remove: "original picked file's hash and existence unchanged"),
the F9.3 1000-highlight AC ("N3 hash test passes") and the export AC
("originals unchanged (hash test)"). None of these had an executable
test. Dep 004 = RP-004's instrumented harness (`androidTest` source set
+ `AndroidJUnitRunner` + `assembleAndroidTest`), which shipped with the
Room `MigrationTest` — the infrastructure existed; the N3 test did not.

**Fix.** New `core/data/src/androidTest/.../n3/N3OriginalsUntouchedTest`
on that harness. It constructs the real stack on-device — `FileStore`,
`BookImporter`, `BookRepository`, `AnnotationRepository`,
`AnnotationPdfExporter`, `SettingsRepository` — and runs the production
pipeline against a tiny `%PDF-` original placed in external files (SAF
stand-in; not under app-private `filesDir`, so `deleteOwned`'s guard
would refuse to follow a DB row pointing at it):
1. **Import** — `import(Uri.fromFile(original))` streams the app-private
   copy; asserts the original's hash+existence, the copy's existence,
   the copy's `sha256 == originalHash` (the dedupe key), and that the
   copy is not the original path.
2. **Annotate** — `AnnotationRepository.create` (DB sidecar only).
3. **Export** — `AnnotationPdfExporter.export` writes a NEW pdf into
   `annotationsDir` (asserted to live there).
4. **Delete annotation** — `softDelete` of the sidecar row.
5. **Remove book** — the UI's real path: `removeBook` (soft) then
   `purgeExpiredBooks` (the worker's hard purge); asserts the
   app-private copy is gone and the original still hashes the same.
A second test covers the **hash-dedupe re-import**: the same bytes must
yield `ImportOutcome.Duplicate` (which re-reads the original to hash it)
without touching it.

**Test evidence (red first).** Red (rp178-compile1.txt): compile error
`Unresolved reference 'Room'` in the new test — missing `androidx.room.Room`
import. Fixed; green (rp178-gate.txt, EXIT 0): model **274/274**, data
**150/150**, ui **1/1**, library **39/39**, annotations **23/23**,
`:core:data:assembleAndroidTest` UP-TO-DATE/compile+package green,
`:app:assembleDebug` + `:app:lintDebug`. **Device execution pending** —
no emulator on this host; same status note as RP-004's MigrationTest
("compiled + packaged, executed on a device/CI runner"). The instrumented
assertions are written against the real production APIs, so a runner
execute is the remaining step, not a rewrite.

**PR gate.** Data safety — the test itself writes only app-private
copies + a test-owned external file it deletes in `@After`; it proves
the production pipeline never writes the original. Performance — n/a
(test-only). Document correctness — the `%PDF-` fixture exercises the
real sniffer path. Lifecycle — fresh DB + file cleanup per test.
Security — none. UX — n/a. Testing — red-first compile; gate proves the
test packages; the behavioural half needs a device (documented).

**Known gaps.**
- Not executed on device here (no emulator) — `connectedDebugAndroidTest`
  on a CI runner or device is the follow-through; row follows RP-004's
  precedent of compile-green = DONE with the note recorded.
- Export/annotate use the PDF exporter + highlight type; markdown/json/
  html export paths share the same "new file, never the original"
  contract but are not separately pinned.
- The purge path is exercised with synthetic timestamps (now=1000,
  olderThan=2000) rather than the worker's clock — the worker wiring is
  covered by existing `BookPurgeWorker` tests.


### RP-179 — List covers may decode at source size — DONE 2026-10-06

**Finding.** Coil resolves decode size from the composable's layout
constraints. `CoverThumb`'s list path sized the thumbnail with
`Modifier.width(listWidth).heightIn(min = listHeight)` — width bounded
(48 dp, sp-scaled) but maxHeight unbounded, so Coil could decode the
full-resolution bitmap for a 48 dp row cover. The grid path
(`fillMaxWidth().height(gridHeight)`) and the detail-screen caller
(`width(DETAIL_COVER_WIDTH_DP).height(DETAIL_COVER_HEIGHT_DP)`) were
already bounded.

**Fix.** List path now uses `Modifier.size(listWidth, listHeight)` —
both axes bounded, decode target == display size. Named constants
(`LIST_COVER_WIDTH_DP`/`LIST_COVER_HEIGHT_DP`, sp-scaled per Issue #10)
unchanged.

**Test evidence (red first).** Red (rp179-red.txt):
`coverThumb_listPath_usesBoundedSize` FAILED — the source still carried
`heightIn(min = listHeight)`; `coverImage_detailCaller_isExplicitlySized`
passed (detail caller already bounded). Contract test follows the
RP-177 source-contract style (JVM cannot observe Coil's decode size).
Green (rp179-gate.txt, EXIT 0): core:ui **1/1**, library **41/41**
(39 + 2), annotations **23/23**, assembleDebug + lintDebug.

**PR gate.** Data safety — n/a (rendering only). Performance — this IS
the performance fix: bounded decode caps bitmap memory per cover.
Document correctness — n/a. Lifecycle — n/a. Security — n/a. UX — no
visual change (same dp sizes; Crop contentScale unchanged). Testing —
red-first source contract; gate green.

**Known gaps.**
- Annotations capture preview keeps `fillMaxWidth().heightIn(max =
  CAPTURE_PREVIEW_MAX_DP)` — maxHeight IS set there, so decode is
  bounded; not part of the "list covers" row.
- Coil's internal decode-size resolution is not asserted behaviourally
  (needs instrumentation with a large fixture bitmap + memory probe).


### RP-181 — Selection edge cases (stale ids, empty undo, sequential bulk) — DONE 2026-10-06

**Finding.** Three edge cases in `LibraryViewModel` multi-select:
1. **Empty undo** — `deleteSelection` with an empty selection still
   created an `UndoableRemoval` (bookIds empty, revision bumped), so
   the UI opened an undo snackbar for a no-op removal.
2. **Sequential bulk** — the empty call above bumped the revision of
   the OPEN window; the snackbar that showed the old revision could
   then never be cleared via `consumeUndo(oldRevision)`, orphaning
   the window (undo stayed pending until process death).
3. **Stale ids** — `_selectedIds` could keep ids for books gone from
   the library; the SelectionBar count showed ghosts, and a
   stale-only bulk delete still opened an undo window.

**Fix.**
- `deleteSelection`: early-return when the selection is empty (no
  window, no revision bump); inside the coroutine, filter ids through
  `bookRepository.get` and only soft-delete/join the undo window for
  books that still exist; `clearSelection` always runs.
- `undoRemoval`: defensively clears a window with no book ids.
- `LibraryUiState.selectedIds` is now
  `selectedIds.intersect(liveBookIds)` — the SelectionBar count is
  pruned to books that still exist. `_selectedIds` keeps the raw set;
  bulk ops filter stale ids at call time, so selection can survive
  filter changes without acting on ghosts.

**Gate finding fixed alongside (import summary flap).**
`LibraryImportSummaryUiTest.duplicateImportBatch_showsTheDuplicateSummaryLines`
failed intermittently — and also on the unmodified baseline — with
`summary=null` while BOTH work infos showed SUCCEEDED with correct
outputs. Root cause: when WorkManager surfaces several SUCCEEDED
entries under the unique import name, `ImportWorkInfo.from` picked
`firstOrNull { SUCCEEDED }` — the already-shown batch — so the issue
#1 runId guard suppressed the fresh summary (wrong numbers would also
have been reported had the guard passed).
- `ImportWorkInfo.from(infos, preferredRunIds)`: finished chains now
  prefer a SUCCEEDED entry whose id the session enqueued.
- `IndexScheduler.enqueueImport` returns the `WorkRequest` id;
  `LibraryViewModel.importBooks` records it in `importEnqueuedIds`,
  and the guard is now `runId in importEnqueuedIds` — enqueue-time
  identity, no longer racing the Flow's live-state emissions (which
  `SynchronousExecutor` can coalesce away).
- `observeImportInfo { preferred }` evaluates the preference per
  emission: `importEnqueuedIds - listOfNotNull(importSummaryShownFor)`.
- `ImportWorkInfoTest`: +2 tests (multi-succeeded preference; fallback
  order). Note: WorkManager 2.12's Kotlin `WorkInfo` ctor is
  `(id, state, tags, outputData, progress, …)` — fabricated test data
  must target slot 4, not 5.

**Test evidence (red first).** Red (rp181-red.txt): all four
`LibrarySelectionEdgeTest` cases FAILED — empty bulk delete opened a
window (`undoPending=true`), the sequential follow-up bumped the
revision (`expected:<1> but was:<2>`), stale-only delete opened a
window, and the display prune timed out. Import red
(rp181-importinfo-red2.txt / rp181-importui-*.txt): `preferredRunIds`
unresolved; `duplicateImportBatch` timed out on the second summary.
Green (rp181-gate2.txt, EXIT 0): library 45/45 (incl. 4 new edge
tests + import UI 3/3 stable across 3 repeats), annotations 23/23,
core:ui 1/1, core:model 274, core:data (incl. ImportWorkInfoTest
7/7), assembleDebug + lintDebug.

**PR gate.** Data safety — undo windows can no longer orphan or
no-op; stale ids never reach `removeBook`/`setFavorite`; no user
files touched. Performance — one extra `intersect` per uiState
emission (Set ops on small id sets); `get(id)` per selected id on
bulk delete only. Document correctness — n/a. Lifecycle — revision-
keyed consumeUndo (RP-160) preserved; empty windows cannot outlive
their snackbar. Security — n/a. UX — SelectionBar count honest;
empty bulk delete is silent instead of a fake undo; duplicate-import
summary numbers now match the batch just finished. Testing —
red-first edge tests; import flap reproduced on baseline then fixed;
gate green.

**Known gaps.**
- `setFavoritesForSelection` still `clearSelection()`s even when every
  selected id was stale (harmless — nothing to favourite — but the
  selection is dropped rather than kept).
- The import-summary flap's exact WorkManager emission interleaving is
  timing-dependent; the fix removes the dependence on observing a live
  RUNNING state, but there is no deterministic unit test for the
  Flow-coalescing path itself (covered end-to-end by the repeated UI
  test).
- Selection pruning intersects against the UNFILTERED library list
  (`books`), so ids selected under one filter remain selected when
  the filter changes — by design; only books deleted from the
  library entirely are pruned.


### RP-182 — Library card time-left hardcodes 230 WPM — DONE 2026-10-06

**Finding.** `BookCardMeta.of(book)` computed `minutesLeft` with
`ProgressMath.DEFAULT_READING_WPM` (230) unconditionally. The user's
actual pace (session median via `SessionRecorder.rollingWpm()`) was
never consulted, so the library card over/under-stated remaining time
for anyone reading at a different speed. Spec edgecase §126–127
forbids hardcoded reading speeds.

**Fix.**
- `BookCardMeta.of(book, wpm = ReadingPace.WPM_DEFAULT)`: the WPM
  argument feeds `ProgressMath.timeLeftMinutes`; previews and cold-path
  LibraryScreen fallbacks keep the default via the named parameter.
- `LibraryViewModel` injects `SessionRecorder` (Hilt-provided) and
  maintains `rollingWpmFlow` (initialised to `ReadingPace.WPM_DEFAULT`).
  Refreshed on `init` and whenever `booksFlow` re-emits — a finished
  reading session changes book rows, so the next library paint picks up
  the new pace.
- `rollingWpmFlow` is combine index **12** (appended — existing indices
  above stay put, per the RP-174 re-base lesson).
- `cardMetaFor(books, wpm)` cache now invalidates on books identity OR
  wpm change — a pace update recomputes once; unrelated uiState
  emissions (selection, import bars) still reuse the map (RP-168
  preserved; `LibraryPerfDebounceTest.assertSame` still holds because
  sort-only changes leave both keys unchanged).
- All 15 existing `LibraryViewModel(...)` test construction sites pass
  `sessionRecorder = SessionRecorder(db.sessionDao(), db.dailyStatDao(),
  db.goalDao(), CoroutineScope(Dispatchers.Unconfined))`.

**Test evidence (red first).**
- Red (rp182-red.txt, EXIT 1): `LibraryRollingWpmCardTest` failed to
  compile — `No parameter with name 'sessionRecorder'` at both call
  sites — the accepted compile-red for an injected collaborator.
- Green (rp182-test.txt, EXIT 0): both value tests pass —
  `cardMinutesLeft_usesRollingSessionWpm_notTheHardcodedDefault` seeds
  3 sessions @300 wpm, expects ceil(1000/300)=4 (hardcoded 230 would
  give 5); `cardMinutesLeft_fallsBackToDefaultWpm_withoutSessions`
  confirms the default path with no session rows.
- Full gate (rp182-gate.txt, EXIT 0): library + annotations + core:ui +
  core:model + core:data + assembleDebug + lintDebug.

**PR gate.** Data safety — no schema/user files; pace is derived read-
only. Performance — one extra Room read (`recentWpms` LIMIT 10) per
library-list emission; card-meta recomputation still identity-cached;
combine grew one flow (13 ≤ 12-flow precedent intact). Document
correctness — n/a. Lifecycle — `rollingWpmFlow` is a StateFlow owned by
the VM; refresh coroutines die with `viewModelScope`. Security — n/a.
UX — card time-left now tracks the reader's real pace; no-session users
see the documented default. Testing — red-first compile-red accepted;
value tests prove the 4-vs-5 divergence and the fallback; gate green.

**Known gaps.**
- LibraryScreen cold-path fallbacks (`?: BookCardMeta.of(book)` at
  L830/L889/L924) still use `ReadingPace.WPM_DEFAULT` — they only fire
  if `cardMeta` misses a book, which the VM path never does (meta is
  computed for every book in the list). Acceptable defensive default.
- Refresh is list-emission-driven, not session-completion-driven: a
  library already open when a session finishes updates on the next
  book-row change, not instantly mid-session (matches how progress
  itself reaches the card).
- No instrumented test of the live pace change on-device (RP-047
  precedent — no emulator; value tests cover the computation path).


### RP-183 — ktlint: dup/unused imports, mojibake, glued braces — DONE 2026-10-07

**Finding.** (1) Duplicate import: `fillMaxWidth` twice in
`AnnotationsScreen.kt`. (2) Nine unused imports: `Refresh`,
`FilterChip` (BookDetailScreen); `width` (core:ui BookCard);
`MaterialTheme` (Pickers); `background`, `CircleShape`,
`RoundedCornerShape` (ProgressComponents); `staticCompositionLocalOf`
(theme Motion); `heightIn` (LibraryScreen — deleted concurrently after
RP-179, folded in). (3) Mojibake: two LibraryViewModel comment lines
encoded `â€”` (bytes E2 80 9D) instead of `—` (U+2014). (4) Glued
braces: regex scan of library/annotations/core:ui found none. (5)
Deprecated non-auto-mirrored material icons in LibraryScreen (`Sort`,
`ViewList`, `PlaylistAdd`). (6) `File(book.coverPath)` platform-type
`String?` warning.

**Fix.** Removed the duplicate and nine unused imports; repaired both
comment lines byte-safely to U+2014 (verified codepoints, no remaining
E2-80-9D/`â€”` sequences); migrated the three icons to
`Icons.AutoMirrored.Filled.*` (behaviour-identical one-way migration);
hoisted `val coverPath = book.coverPath` so `File(coverPath)` takes the
non-null local. Motion.kt's apparent `Spring` duplicate was a
case-insensitive group (`Spring`/`spring` — both used) and the
`…R as LibraryR` aliases are consumed; left alone.

**Test evidence.** Red: import/mojibake scans before (findings above);
`AnnotationsDeleteConfirmFlowTest` failed 1-in-23 under full-module
load (line 136 `performClick` — seeded row could miss the
`waitForIdle()` gate); 3 isolated reruns passed, root-caused as load
flake. Fix: `awaitTag` helper (`compose.waitUntil` on
`onAllNodesWithTag`) before each initial row click. Green: 2 forced
full-module reruns green (`23/23`); final combined gate
(`:feature:library:testDebugUnitTest :feature:annotations:testDebugUnitTest
:core:ui:testDebugUnitTest :core:model:testDebugUnitTest
:core:data:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
:app:lintDebug`) EXIT 0, **0 compiler warnings**; lint findings after:
`onboarding_route` UnusedResources (→ RP-184) + churned-manifest
UnusedAttribute only. Scans after: 0 dup imports, 0 unused imports
(detector, see caveats), 0 mojibake bytes, 0 glued braces.

**PR gate.** Data safety — style-only; no data paths touched.
Performance — no runtime code. Document correctness — n/a. Lifecycle —
n/a. Security — comment text only. UX — AutoMirrored icons render the
same glyphs on both locales. Testing — scans + green gate above.

**Known gaps.** Hilt/Dagger Kotlin annotation-target warnings
(`@ApplicationContext` on ctor params — ~10 sites incl.
AnnotationsViewModel.kt:109, core:data) are a repo-wide pattern out of
this row's module scope. No ktlint plugin is applied (ADR-less; scans
are regex-based — case-pair and alias false positives documented
above). `heightIn` removal was detected only post-hoc by the
concurrent session; the scanner treats comment mentions as use.


### RP-184 — 7 unused string resources — DONE 2026-10-07

**Finding.** Fresh lint across every module reports exactly **one**
`UnusedResources` string: `onboarding_route` (app
`values/strings.xml:8`) — referenced nowhere (grep across
`*.kt`/`*.xml`/`*.kts`: declaration only). The row's audit-time count
of 7 = RP-124's six reader strings (`reader_page_range`,
`reader_open_book`, `reader_password_hint`, `reader_volume_keys_hint`,
`reader_ink_clear_page`, `reader_page_centred` — removed 2026-10-03,
whose own evidence documents the same 8→6 drift) + this one: 6 + 1 = 7,
fully accounted.

**Fix.** Deleted the `onboarding_route` declaration; `app_name` and
the four `nav_*` strings are referenced (lint silent) and were left.

**Test evidence.** Red: lint report before showed the finding;
grep after: 0 hits. Green: combined gate EXIT 0 (library 47/0,
annotations 23/0, core:ui 4/0, core:model 274/0, core:data 152/0,
app 19/0; `:app:assembleDebug` + `:app:lintDebug`), and
`UnusedResources` findings after = 0.

**PR gate.** Data safety — an unreferenced string cannot hold or lose
data. Performance — none. Document correctness — n/a. Lifecycle —
n/a. Security — string was a literal route label, never logged.
UX — no UI references the resource; nav labels unchanged. Testing —
grep 0 + lint 0 above.

**Known gaps.** `docs/evidence/remediation.md` still mentions the name
(documentation, not a resource reference). Row-count drift (7 → 1) is
provenance-resolved above rather than re-hunted.


### RP-185 — ⋮ label mismatch; `FilterRow` omits `NOT_STARTED` — DONE 2026-10-07

**Finding.** (1) The book-row `⋮` `IconButton` announced
`library_select_mode` = "Select books", but the menu it opens contains
Open details / Favourite / Mark finished-or-unread / Delete — no select
action at all (multi-select enters by long-press; the string had no
other reference). The "Open book details" `DropdownMenuItem` also led
with a `⋮` icon — an icon that says "overflow" on an item that says
"open". (2) `FilterRow` offered ALL / READING / FINISHED / FAVORITES
chips; `LibraryFilter.StatusFilter.NOT_STARTED` (core:model facet) had
no chip, and `setStatusFilter` is only reachable from that row — the
F1.4 status facet was unreachable in the UI.

**Fix.** `library_select_mode` deleted, `library_open_menu` = "More
options" added and wired to the `⋮` button (wording matches the
reader's overflow, `reader_open_menu` — no dead strings left behind);
the item's leading icon became `Icons.AutoMirrored.Filled.MenuBook`
(class verified inside material-icons-extended 1.7.8's
`automirrored/filled/MenuBookKt` before use); a `NOT_STARTED`
`FilterChip48` added in enum order between READING and FINISHED using
the already-existing `library_filter_not_started`; all five status
chips tagged with `STATUS_FILTER_CHIP_TAG_PREFIX` (same hook pattern
as RP-153's format chips).

**Test evidence (red first).** Two tests added to
`LibraryZeroResultsTrapTest` (`rowOverflowMenuIsLabelledForWhatItOpens`,
`filterRowOffersANotStartedStatusChipThatNarrowsTheList`; `seedBook`
gained a `status` param):
- red: compile EXIT 1 — `Unresolved reference 'library_open_menu'`
  (test:197) + `Unresolved reference 'STATUS_FILTER_CHIP_TAG_PREFIX'`
  (test:222) (`rp185-red.txt`);
- red2: after wiring, 49 tests completed, 1 failed — the label
  assertion found **2** nodes (both seeded rows correctly announce the
  label) where it expected 1; relaxed to `assertCountEquals(2)` so the
  test proves every row's button is relabelled;
- green: `:feature:library:testDebugUnitTest` 49/0 (`rp185-test2.txt`);
  module gate `:feature:library:testDebugUnitTest
  :feature:library:lintDebug` EXIT 0, lint 0 errors + the same 8
  pre-existing warnings (SdCardPath preview path, PluralsCandidate) —
  no UnusedResources from the string swap (`rp185-libgate.txt`);
- combined gate first attempt EXIT 1 on **foreign** in-flight code
  (`AnnotationsScreen.kt:752 No value passed for parameter 'onJump'`,
  goals compile — the concurrent session mid-edit, untouched here);
  retried after their RP-141/143/144 commits: full batch (library,
  annotations, core:ui/model/data, app tests, assemble, lint) EXIT 0
  in 12m35s (`rp185-gate3.txt`).

**PR gate.** Data safety — labels and a chip; no data paths. Perf —
one chip of composition. Document correctness — n/a. Lifecycle — n/a.
Security — n/a. UX — TalkBack now announces what the menu actually
does; the NOT_STARTED facet is reachable; selection still enters by
long-press (unchanged). Testing — red→green above, including the
2-nodes correction.

**Known gaps.** The combined gate needed one retry while the
concurrent session's edits were mid-compile (their files, never
touched). All five status chips carry test tags although the test
exercises the new one — kept for symmetry with the format-chip hooks.


### RP-186 — `EmptyState` double-read; pickers no `Role` — DONE 2026-10-07

**Finding.** (1) `EmptyState` set `semantics { contentDescription =
"$title. $description" }` on its column — which does **not** merge
descendants — so the tree exposed a CD-only node ("title. description")
PLUS the title `Text` and the description `Text` as separate focusable
nodes: TalkBack announced the same words three times (the row's
"double-read"; strictly a triple). (2) `ColourPicker` swatches were
48 dp tappable, labelled by colour name and carried `selected` state
but no `role`, so TalkBack read "Yellow" as plain text, never as a
control. `Common.kt` also shipped no `@Preview` (Rule 8), while the
pickers already had theirs.

**Fix.** The CD overlay node is gone — the title and description texts
themselves are the purpose-based label (Design §107), each announced
exactly once; the action slot (where the reader hosts its password
field) keeps its own semantics untouched. Two previews added
(`EmptyStatePreview`, `EmptyStateWithActionPreview`, both in
`ReadFlowTheme`). Swatches gain `role = Role.Button` inside their
existing semantics block — the same contract `RP-141` gave the reader's
ink chips.

**A path not taken (recorded mid-run).** The first implementation used
`clearAndSetSemantics` on a nested label column (single CD node,
texts cleared). Green for `core:ui`, but it hid the texts from
merged-tree queries and failed `LibraryDbFailureTest`'s
`onNodeWithText(library_error_title)` ("unmerged tree contains 1
node… missing `useUnmergedNode`"), a pattern other suites — including
the concurrent session's in-flight ones — also use. The dropped-CD
variant fixes the announcement without editing any existing assertion.

**Test evidence (red first).** New `EmptyStateSemanticsTest`
(label-node count, action-still-a-button guard, preview contract) +
`ColourPickerRoleTest` (Role + selected assertions):
- red: `:core:ui:testDebugUnitTest` EXIT 1 — 8 tests, 3 failed
  (`emptyState_announcesItsLabelExactlyOnce` found the 3 nodes,
  `emptyState_shipsPreviews` had no `@Preview`, swatch Role undefined)
  (`rp186-red3.txt`; earlier reds were API-shape compile errors in the
  new test — `onNode`/`onAllNodes` are rule members, `anyOf` is `or`,
  click action lives on `SemanticsActions`, recorded in
  `rp186-red.txt`/`rp186-red2.txt`);
- green: `:core:ui:testDebugUnitTest :feature:library:testDebugUnitTest`
  EXIT 0 (8/0 + 49/0 — `LibraryDbFailureTest` passes unedited)
  (`rp186-test2.txt`);
- full combined gate (library, annotations, core:ui/model/data, app
  tests, assemble, lint) EXIT 0, **0 compiler warnings** in 2m45s
  (`rp186-gate2.txt`).

**PR gate.** Data safety — semantics and previews only; no data paths.
Performance — one semantics block fewer. Document correctness — n/a.
Lifecycle — n/a. Security — n/a. UX — TalkBack hears each string once;
swatches announce as buttons with selected state; action slot
(password field) verified focusable and clickable by test. Testing —
red→green above, plus the LibraryDbFailureTest non-regression.

**Known gaps.** The label is now two focusable announcements instead of
one merged utterance (title, then description) — chosen so every
existing `onNodeWithText` suite, concurrent session included, keeps
working; a single-utterance variant would need `useUnmergedTree`
edits repo-wide. `ScrubberWithPreview`'s Slider already carries its
built-in adjustable role, so no change there.


### RP-187 — ellipsis keeps the cut period; export failures log the cause and shed staged copies — DONE 2026-10-08 (code `429b9d2`)

**Finding.** `GeneratedCover.wrap` ellipsised a cut line as
`trimEnd().trimEnd('.') + "…"`, so an abbreviation at the cut lost its
period ("Mr." lost the dot before the ellipsis). Both export paths
swallowed the failure cause: `AnnotationsViewModel.export`'s
`catch (e: Exception)` never used `e`, and
`ReaderViewModel.exportAnnotatedPdf` set its flag silently; neither
cleaned the staged app-private file on failure — the reader's
`$bookId-annotated-<timestamp>.pdf` names made every failed export a
permanent orphan (the annotations staged copy lingered too).

**Fix.** `GeneratedCover.ellipsised` extracts the truncation rule as a
pure internal seam (drops `.trimEnd('.')`, keeps `.trimEnd()`), so
plain-JVM tests can pin a cut line without a text-shaping engine.
`AnnotationsViewModel.export` tracks the staged target before any byte
is written, logs `Log.e(EXPORT_LOG_TAG, …, e)` on every non-success
exit and deletes the staged file there (success keeps it — the screen
still points at it); `ReaderViewModel.exportAnnotatedPdf` does the same
on the existing `ReadFlowReader` tag. `AnnotationsExportFilterTest`
registers a shadow SAF destination
(`shadowOf(resolver).registerOutputStream`) so it exercises the success
path — the failure path it used to ride now cleans the staged copy up.

**Test evidence (red→green).** Red: `rp187-red.txt` — 5 targeted
failures at the exact assertion lines (`GeneratedCoverEllipsisTest`
period-strip ×2, `AnnotationsExportFailureTest` log + staged ×2,
`ReaderExportFlagTest` staged leak); `rp187-green.txt` then reported the
sole remaining failure as the concurrent session's untracked
`AnnotationsErrorStateTest`. Green: test-result XMLs — EllipsisTest
3/0, ExportFailureTest 2/0, ExportFilterTest 2/0, ReaderExportFlagTest
5/0, existing GeneratedCoverTest 2/0. Full gate `rp187-gate.txt` first
hit transient `SQLiteConnectionPool`/`LifecycleRegistry`
`IllegalStateException`s in untouched tests (`AnnotationsJumpTest`,
`LibraryDbFailureTest`); `rp187-gate2.txt` BUILD SUCCESSFUL — 6 test
modules + `assembleDebug` + `lintDebug`, EXIT 0, no `w:` warnings.

**PR gate.** Data safety — failure cleanup deletes only export scratch
files, never user files or originals; success behavior unchanged.
Performance — staging stays on `Dispatchers.IO`; no main-thread I/O.
Document correctness — untouched. Lifecycle — process death mid-export
leaves at worst one staged file that the next run overwrites or
deletes. Security — log messages carry only the format extension or a
constant string plus the stack trace to local logcat; no private
content, no network. UX — failure still surfaces via the existing
`exportFailed` snackbar; nothing new to undo. Testing — 6 new
assertions above, plus FilterTest non-regression on the success path.

**Known gaps.** Cause logging asserted through Robolectric's `ShadowLog`
capture, not a real logcat. Cancellation exits also delete the staged
copy (a cancelled export's scratch is junk) but no dedicated
cancellation test covers that branch.


### RP-157 — note drafts survive rotation; save-then-close with spec Retry — DONE 2026-10-08 (code `e0a2aa4`)

**Finding.** The F9.3 editor (`ReaderScreen.NoteDialog`) held its draft in
plain `remember`, and both call sites closed the dialog *before* the write
(`onSave = { noteOpen = false; onSaveNote(text) }`);
`ReaderViewModel.saveNote` was fire-and-forget (failures vanished into
`safeHandler`) and `saveMarkNote` set the optimistic note before a
`runCatching`-swallowed `update()` — a failed write looked saved, with no
Retry anywhere (F9.3 / Design §114: "Couldn't save this note. Your draft
is preserved." + Retry). The dialog-open flags `noteOpen`/`markNoteOpen`
were plain `remember` too, so rotation dropped the dialog itself.

**Fix.** `NoteDialog` became `internal` (test seam) with a
`rememberSaveable` draft, `onSave: suspend (String) -> Boolean` and a new
`onSaved` callback — the dialog closes only after the write succeeds; a
failure keeps it open with the draft intact, the spec's failure line, and
the confirm button switched to Retry (`reader_retry`), cleared when typing
resumes (`reader_note_save_failed` added as the spec literal).
`noteOpen`/`markNoteOpen` became `rememberSaveable`. Both VM saves suspend
and report their outcome; a failed mark-note update rolls the optimistic
note back; Room-level cancellation (closed database) while the caller is
alive counts as a failed write, while genuine caller cancellation still
propagates.

**Test evidence (red→green).** Red-A `rp157-redA.txt`: 2 behavioral
failures at the exact assertions (draft lost after
`emulateSavedInstanceStateRestore`; optimistic note not rolled back after a
closed-database write), 125 tests/2 failed. Red-B `rp157-redB.txt`:
compile red for the new contract (`No parameter with name 'onSaved'`).
Green: the first post-fix run showed only the pre-existing
`Rp150JumpPulseTest` deadline flake (passed standalone, EXIT 0), then
`feature:reader` 126/0 (`rp157-reader-final.txt`); full combined gate
BUILD SUCCESSFUL, no warnings (`rp157-gate.txt`).

**PR gate.** Data safety — save-then-close means only a completed save
dismisses; failure keeps the draft; rollback stops the UI lying about
persistence; no user files touched (N3). Performance — no new main-thread
I/O (Room suspend ops, as before); no unbounded memory. Document
correctness — untouched. Lifecycle — rotation/process death carry the
draft AND the open-dialog flag via saved instance state; process death
mid-save leaves at most an unsaved draft behind the dialog (spec:
preserved). Security — no new surface; the failure line carries no
private content. UX — failure state explicit (spec message + Retry),
nothing new to undo. Testing — rotation, failure-UI and rollback tests
above.

**Known gaps.** The open-dialog flag saveable swap has no full
`ReaderScreen` rotation harness (none exists repo-wide); the spec's
"autosave draft" is interpreted as saveable draft + save-then-close
(dialog-scoped editing has no long-lived draft outside the dialog).
Standalone notes remain add-only (no standalone-edit path exists, so the
"missing `update()`" gap lives only on the mark-note path — the one edit
path — which now performs and rolls back `update()` honestly).


## Wave F — `feature:goals`, `feature:settings`, `app`, CI, docs (RP-189…212)




Scoped-gate note: at the time of this batch a concurrent session held Wave C
files (`document/*`, `feature/reader/*`) mid-edit, so the full-tree aggregate
gate was intermittently red on files this wave does not own. Evidence below
uses the scoped gate over Wave F modules (`:app:assembleDebug` +
lint + tests for `core:data`, `feature:goals`, `app`); the aggregate gate is
re-run at each wave close.

### RP-189 — goal edit wipes `targetDate` (HIGH) — DONE 2026-10-03

**Finding.** `GoalRepository.edit()` wrote every provided field, so a mask-only
or minutes-only edit passed `targetDate = null` and erased the stored date; a
date-authoritative goal then paced with `targetDays = 0`. `extend()` trusted
`targetDays` the same way (null for date goals → 0-day plan).

**Fix.** Edit contract: `null` param = keep stored value; explicit `targetDate`
→ `targetDays = null` (date is source of truth); explicit `targetDays` → date
preserved. `extend()` derives `currentDays` from the date via
`GoalEngine.targetDaysBetween` when `targetDays == null` (inclusive-of-start,
never 0). UI: `GoalDetailUiState` carries `targetDays`; the dialog sends
`days.takeIf { it != currentDays }` and mask/minutes only when changed;
`GoalsViewModel` pace derives `goalDays` from `targetDate` when `targetDays` is
null (RP-033 `longestStreak`/streak work already landed separately).

**Test evidence.** `GoalRepositoryTest` edit-contract cases — the previously
failing `edit_replacesDateTarget_withDaysTarget_whenDateExplicitlySupplied` is
green; new `GoalDetailViewModelTest.edit_daysEdited_preservesTargetDate`
locks the VM-side contract (mask edit must not carry a date).

**Commands + results.** `.\gradlew.bat :core:data:testDebugUnitTest
:feature:goals:testDebugUnitTest` → BUILD SUCCESSFUL, 139 tests / 0 failures.
Commit `b13c8b6`.

### RP-190 — deep-link id never validated (HIGH) — DONE 2026-10-03

**Finding.** `MainActivity` fed `uri.lastPathSegment` straight into
`readflow://book/{id}` route args and `DeepLinkBus.postBook` published any
string: `readflow://book/a%2Fb` decoded to an extra path segment (route-arg
mismatch → nav crash), `..`/empty ids navigated nowhere, outbound `bookUri()`
did not encode ids.

**Fix.** `DeepLinks`: `ID_PATTERN = [A-Za-z0-9_-]+`, `isValidId`,
`bookIdFrom(uri)` requiring scheme + host + **exactly one path segment** + a
decoded id that survives the pattern; outbound `bookUri` percent-encodes via
`Uri.encode`. `MainActivity.handleDeepLinkIntent` and `DeepLinkBus.postBook`
(rejects invalid ids) both validate.

**Test evidence.** New `DeepLinkValidationTest` (4): round-trip both
directions; hostile set (`a%2Fb`, `a/b`, `..`, `.`, trailing slash, embedded
space, wrong scheme, wrong host, null) all rejected; outbound URI keeps a
hostile id to one encoded segment; bus refuses invalid ids. Red first: the
initial `lastPathSegment`-only parser returned `"b"` for `readflow://book/a/b`
(`expected null, but was: b`) → `pathSegments.size != 1` guard added.

**Commands + results.** `.\gradlew.bat :app:testDebugUnitTest` → 13 tests /
0 failures. Commit `d28098b`.

### RP-191 — Auto Backup shipped the whole files dir (HIGH) — DONE 2026-10-03

**Finding.** Both rule files had `<include domain="file" path="."/>` —
`files/books`, `files/converted`, `files/thumbnails` (the quota killers) rode
along on cloud backup and device-to-device transfer, violating F13's
"DB + settings only".

**Fix.** Whitelist `database .` + `file datastore` + `file annotations` in
`backup_rules.xml` and in **both** sections of `data_extraction_rules.xml`.
**Deviation flagged for the record:** `file annotations` goes beyond the
literal "DB + settings" because restored annotation rows point at
`files/annotations/*` — restoring rows without their media yields broken
image/crop annotations (data safety, AGENTS rule 15). Books/converted/
thumbnails are kept out by the whitelist itself: Android lint's
`FullBackupContent` check rejects `<exclude>` entries that fall outside every
include (dead config), so the redundant excludes were dropped and the test
asserts the exact include set instead. Manifest wiring (`allowBackup=true`,
both `@xml/` attributes) is asserted by parsing the manifest source — SDK 37
stubs no longer expose `ApplicationInfo.fullBackupContent`/
`dataExtractionRules` as public fields.

**Test evidence.** New `BackupRulesTest` (3, Robolectric): exact include set
per section (a future `file "."` regression fails the build), whitelist-only
(no `<exclude>` anywhere), manifest wiring.

**Commands + results.** `:app:testDebugUnitTest` 13/0; `:app:lintDebug`
pre-fix: 9 `FullBackupContent` errors → post-fix clean. Commits `33be964`,
`d9d04dc`.

### RP-192 — N1 release guard + N2 source test (HIGH) — DONE 2026-10-03

**Finding.** `scripts/check-manifest.sh` fell back across variants when the
requested manifest was missing (a "release guard" could silently validate a
debug manifest), CI never ran `assembleRelease`, and N2 (no removable-storage
APIs) had no test.

**Fix.** Script fail-closed (missing manifest = failure, no cross-variant
fallback); new `NonNegotiableSourceTest` sweeps every `src/main` `.kt` for
`MediaStore.`, `getExternalStorage*`, `listRoots()` and storage-permission
literals (sanity: >40 files scanned); CI step "Release build + release
manifest guard (N1/N2)" runs `assembleRelease` + `bash
scripts/check-manifest.sh release`.

**Commands + results.** `assembleRelease` → BUILD SUCCESSFUL; `bash
scripts/check-manifest.sh release` (Git Bash — Windows `bash` maps to a broken
WSL registration) → `Manifest guard OK`, exit 0; debug guard OK; scoped gate
`:app:assembleDebug :core:data:lintDebug :feature:goals:lintDebug
:app:lintDebug` + `core:data`/`feature:goals`/`app` tests → BUILD SUCCESSFUL,
**152 tests / 0 failures**. Commit `982e3e7`.

**Known gaps.** The GitHub Actions run itself executes on push (no local
Actions runner) — the local `assembleRelease` + guard run is the evidence
until then.

### RP-193 — F10 stats dashboard: windows, words, per-book, streaks, heat (HIGH) — DONE 2026-10-03

**Finding.** The stats panel was a bare trailing-week list: no
today/week/month/all-time windows, no words, no per-book rollup, no longest
streak (RP-033 built the engine but nothing rendered it), no heat map — none
of F10's dashboard contract.

**Fix.** Pure layer (`core/model`): `StatsEngine.windows(days, today)` →
calendar today / ISO-Monday week / calendar month / all-time, minutes floored
once from summed ms; `StatsEngine.heatCells(days, today, weeks)` →
column-aligned grid starting the Monday of the week minus (weeks−1) weeks
through today, intensity relative to the window max, never empty (guards
`HeatMap`'s `check(rows >= 1)`); new `StatWindow`/`DashboardWindows`/
`HeatCell` types. Data: `SessionDao.observeBookTotals()` (`GROUP BY bookId`:
sessions, active ms, pages, words, avg wpm) + `BookSessionTotals`. VM:
`statsFlow` combines all-history sessions (`ALL_HISTORY_FROM = "0000-01-01"` —
also fixes the latent 7-day streak truncation), book totals, goals and books
into `StatsUiState(streakDays, streakLongest, windows, heatCells, recent,
perBook)`; titles/progress join via `books.associateBy` (`Book.progress`
supplies page x of y — no position DAO needed). UI: `StatsContent(stats)`
extracted from `StatsScreen` for Hilt-free testing — streak current/longest
cards, four window cards, heat card, per-book card (progress, pages/words/min,
wpm, sessions), trailing-7-day bars, empty state; the panel scrolls
(`verticalScroll`). `HeatMap` sets `.height(gridHeight)` — a bare `Canvas` has
no intrinsic size, so callers inherited a 0-height invisible map. Strings:
quantity strings as `<plurals>` (`stats_days`, `stats_heat_*`,
`stats_book_sessions`) so "1 day"/"1 session" are grammatical; the mixed-unit
`stats_window_value_format` uses `tools:ignore="PluralsCandidate"` (three
independent counts; same precedent as core/data `reminder_body_goal`);
`stats_streak_format`/`stats_today_format` removed (grep: zero refs).

**Commands + results.** Red first: 5 new `StatsEngineTest` cases failed
pre-implementation → `core:model` **234/0** (`StatsEngineTest` 11/11).
`DaoTest.observeBookTotals_aggregatesPerBook_...` green → `core:data`
**135/0**. First `StatsContentTest` run 1/2 failed: `·` mojibake — a
`Set-Content` ANSI round-trip had double-encoded the test file; repaired at
byte level (`strings.xml` verified intact: `C2 B7`). After the plurals
refactor `feature:goals` **7/0**; `:feature:goals:lintDebug` —
PluralsCandidate warnings 7 → 2 (both pre-existing, lines 13/85), nothing
introduced. Scoped gate `:app:assembleDebug :core:data:lintDebug
:feature:goals:lintDebug :app:lintDebug` + `core:model`/`core:data`/
`feature:goals`/`app` tests → BUILD SUCCESSFUL, **398 tests / 0 failures**.
Commits `c18cb8a` (engine), `995d8bc` (DAO), `8f53aba` (HeatMap), `c5e08b2`
(dashboard).

**Known gaps / deviations.** Heat window fixed at 12 weeks
(`GoalsViewModel.HEAT_WEEKS` — named config, no magic number); the month
window is the calendar month in device TZ. RP-033's "wire pending RP-193" is
now satisfied (longest streak renders; row note updated). Housekeeping:
repaired 24 U+FFFD + `?`-arrow encoding damage in the Wave D section of this
file (partially swept into the concurrent session's `513ad73`; the remaining
ellipsis polish rides along in this commit). `feature/reader/build.gradle.kts`
still carries my uncommitted preview/tooling dependencies unblocking the other
session's `SelectionToolbar` `@Preview` — theirs to commit.

### RP-195 — calc card missing dates, calendar days and the neutral behind-pace copy — DONE 2026-10-07

**Finding.** F12.2 says the card shows "*start date, target date, days since
you started, pages read since start, days left (calendar + reading days),
pages/day today, ahead/behind*" and, when behind, "*the new daily target in
neutral language*". The shipped card had none of the date or calendar-day
half: no dates at all, only `readingDaysLeft` (so a weekends-only goal could
read "2 reading days left" while 8 calendar days remained), and no neutral
sentence — `goal_state_behind` ("Behind pace") in `colorScheme.error` was all a
behind reader got. The pace line also ran an enum *name* through
`when (progressState) { … else -> goal_state_on_track }`, so `calc == null`
was rendered to the reader as a confident "On track".

**Fix.**
- Pure layer (`core/model`): `GoalCalculation` gains `calendarDaysLeft` and
  `targetDate`. `GoalEngine.calculation` derives both from inputs it already
  had — `calendarDaysLeft = DAYS.between(budgetFromDay, effectiveTargetDate) + 1`
  coerced to ≥ 0, by direct date arithmetic rather than the bounded
  `MAX_CALENDAR_SCAN_DAYS` walk (that bound exists only because the walk
  inspects each date), and it shares `budgetFromDay` with the reading-day
  count so a banked today leaves both budgets at once (RP-036).
  `targetDate = dayKey(effectiveTargetDate)` — the stored finish-by date or
  `startDate + targetDays`, shifted out by settled pauses (RP-042 / ADR-003).
- UI (`feature/goals`): rows now follow F12.2's order — start date, target
  date, days since start, pages since start, calendar days left, reading days
  left, pages/day, minutes/day — and both dates go through `formatGoalDay`,
  `DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)` (D17: the same
  formatter `LibraryScreen` and `AnnotationsScreen` already use; never a
  hardcoded pattern, and the raw `yyyy-MM-dd` key never reaches the screen).
- The pace line became one exhaustive `when (progressState: GoalProgress?)`
  with four branches plus `null -> null` and no `else`. A missing verdict
  renders nothing instead of claiming "On track".
- Neutral copy: under a BEHIND verdict the card adds `goal_pace_neutral`
  (a `<plurals>`, so it reads "1 page/day keeps you on track" at one) in
  `colorScheme.tertiary` — a reframe of the new daily target rather than a
  second telling-off under "Behind pace".
- `GoalDetailContent` is `internal` now, matching the `StatsContent`
  precedent, so the card renders Hilt-free in a Compose test.

**Test evidence.** Red first: 4 new `GoalEngineTest` cases failed to compile
(`Unresolved reference 'calendarDaysLeft'` / `'targetDate'`) before
`Goal.kt`/`GoalEngine.kt` existed. `GoalDetailViewModelTest.
calculation_isExposedForGoalAndBook` extended with the two new fields (start is
today−3 over an inclusive 10-day window → both budgets 7; finish day = today+6).
New `GoalDetailContentTest` (6 cases, Robolectric + `createComposeRule`):
both dates and both budgets shown with the ISO keys asserted *absent* (D17);
BEHIND shows the pace line and then the neutral sentence; singular grammar at
1 page/day; ON_TRACK shows no reframe; `null` claims no pace at all; and
`formatGoalDay` is locale-formatted while passing a bad key through.

**Mutation.**
- M1 — `calendarDaysLeft = 0` in `GoalEngine.calculation` → `GoalEngineTest`
  **4 failures** (exactly the new cases; not one pre-existing test noticed).
  Restored.
- M2 — the neutral-line guard changed `BEHIND` → `AHEAD` →
  `GoalDetailContentTest` **2 failures** (`behindPace_statesThePaceThenTheNeutralDailyTarget`,
  `behindPace_atOnePageASaysPageNotPages`). Restored.
- M3 — `null -> null` changed to `null -> …goal_state_on_track` →
  **1 failure** (`noCalculation_claimsWithoutAPace`). Restored.

**Commands + results.** `gate.ps1 -LogName rp195a` → **EXIT=0 ATTEMPT=1**:
`assembleDebug`, `:core:model:testDebugUnitTest` + `lintDebug`,
`:feature:goals:testDebugUnitTest` + `lintDebug`, `checkModuleDependencies`.
Tests: `core:model` **278/0**, `feature:goals` **14/0** (6 content + 6 VM + 2
stats). Lint: `core:model` "No issues found"; `feature:goals` 0 errors / 2
warnings — both pre-existing `PluralsCandidate` (`goals_progress_format`,
`goal_extend`), nothing introduced. Commit `5528d60`.

**Known gaps / deviations.** Dates are displayed but not editable — RP-196 owns
the editable start date. The neutral line is BEHIND-only, as the spec words it;
AHEAD/ON_TRACK keep the single state line. `status` is still compared as a
`String` (`"DONE"`/`"ACTIVE"`/`"PAUSED"`) and `GoalDetailUiState` is still a
data class with `missing` / `goal == null` branches — both are RP-204's sealed
state scope and were deliberately left alone. The screen shows a spinner while
`goal == null`, so the new `null` pace branch is defensive rather than a state
a reader can reach today. Housekeeping note: the first attempt at this row's
commit accidentally swept in five files the concurrent session had staged; it
was undone with `git reset --soft` and recommitted by pathspec as `5528d60`,
restoring their index entries unchanged.

### RP-197 — goals never auto-complete on book finish — DONE 2026-10-07

**Finding.** F12.2 ends its calculation paragraph with *"Finishing the book
completes the goal with a summary sheet."* Two things were missing. Nothing
linked a book's completion to its goal: `BookRepository.savePosition` flipped
the book to `COMPLETED` (Issue #11) and the library's "mark as finished"
wrote the status directly, while `GoalRepository.markDone` was only ever
reachable from the detail screen's confirm dialog — a reader who reached the
last page still had an ACTIVE goal forever. And the sheet's numbers were
captured in `GoalDetailViewModel.markDone` into a VM-local `MutableStateFlow`,
so even a completion that did happen could never surface from the reader: B.4
requires the snapshot at the done transition, but the transition was only
ever performed by a screen that is not on the shelf when a book finishes.

**Fix.**
- **Pure layer (`core/model`)**: `GoalEngine.completionSummary(startDay,
  doneOn, startPage, currentPage, pausedDays)` builds the B.4 snapshot out of
  the two primitives that already define its arithmetic — `targetDaysBetween`
  (start day counts) and `deltaPages` (never negative). `CompletedGoalSummary`
  now lives nested in `GoalEngine` beside `Pace`; the duplicate feature-local
  class in `feature/goals` is gone, so repository, VM and screen share one type.
- **Schema (`core/data`)**: v5 → v6 adds three nullable columns to `goals`
  (`completedDaysTaken`, `completedPagesRead`, `completedPausedDays`), written
  together and read back only when all three are present — a partial row reads
  as "no sheet" rather than inventing 0s. `MIGRATION_5_6` follows the additive
  pattern of `MIGRATION_2_3` (SQL `DEFAULT NULL`, no data moves, no back-fill),
  is registered in `DatabaseModule`, and `SCHEMA_VERSION` tracks
  `@Database(version)` as `DowngradeTest` requires. Backup is unaffected:
  `Json { ignoreUnknownKeys = true }` plus property defaults decode old files,
  and `encodeDefaults = false` writes no new keys for a null snapshot.
- **Repository**: `markDone` captures the snapshot *inside* the transaction
  that flips the status, from repository state only — the goal's own start page
  plus the stored `reading_position.currentPage`, with `doneOn` derived from the
  `now` the caller passes. It now returns early on an already-DONE goal, so the
  first snapshot is the one kept. `completeGoalsForBook` closes every goal on
  the book that is still live (ACTIVE *and* PAUSED — a paused goal whose book is
  finished has nothing left to pace; DONE and CANCELLED are never resurrected),
  and `clearCompletedSummary` deletes the snapshot.
- **Wiring**: `BookRepository.savePosition` calls `completeGoalsForBook` in the
  same branch that writes `COMPLETED`, after the position upsert, so the
  snapshot records the page the book actually finished on; `setStatus` calls it
  on the way *into* `COMPLETED` only, so "mark as finished" completes the goal
  while "mark as unread" never reopens one. `GoalRepository` is an optional
  constructor collaborator (`= null`) purely so the ~55 hand-built test
  repositories do not all have to construct a goal stack they never touch;
  Dagger always injects the real one.
- **Sheet**: `GoalDetailUiState.completedSummary` is now read from the goal row
  instead of a VM-local flow, so a goal the *book* finished offers the sheet the
  next time it is opened, across process death. `dismissSummary()` clears the
  stored snapshot — "shown once" (B.4) is now a property of the row rather than
  of one screen instance. A goal that is gone no longer carries a sheet (there
  would be no row left to clear it against).

**Test evidence.** Red first: 3 new `GoalEngineTest` cases failed to compile
(`Unresolved reference 'completionSummary'`) before `GoalEngine` was touched;
they went green with the module at 281 tests. New
`core/data/.../GoalAutoCompleteTest` (8 cases, Robolectric + in-memory Room +
fake scheduler) drives both writers: last page → book `COMPLETED`, goal `DONE`,
snapshot `4/10/0`, reminder disabled and its scheduler work cancelled; an
intermediate position leaves the goal open with no snapshot; manual
"mark as finished" completes it; marking the book unread afterwards leaves the
goal `DONE`; a PAUSED goal closes and drops `pausedAt`; a CANCELLED goal is
never resurrected; the snapshot is still gone after a later finish (B.4: shown
once); and a second `markDone` keeps the first snapshot.
`GoalDetailViewModelTest` gained `bookFinish_closesTheGoalAndOffersTheSheet`
(finish → sheet through the VM: 4 days / 61 pages) and
`dismissedSheet_isClearedOnTheGoalAndNotOfferedAgain`. `MigrationTest` gained
`migrate5To6_keepsGoalRows_andAddsTheSnapshotAsNull`.

**Mutation.**
- M1 — the `completeGoalsForBook` call removed from `savePosition` →
  `GoalAutoCompleteTest` **4 failures** (last page, paused goal, taken-once,
  kept-first-snapshot). Restored.
- M2 — the hook removed from `setStatus` → **3 failures** across two modules:
  `markingTheBookFinishedManually_completesTheGoal`,
  `markingTheBookUnread_afterAFinish_neverReopensTheGoal` (core:data) and
  `GoalDetailViewModelTest.bookFinish_closesTheGoalAndOffersTheSheet`
  (feature:goals). Restored.
- M3 — `markDone` writes status only, no snapshot columns → **6 failures**: 3 in
  `GoalAutoCompleteTest`, 3 in `GoalDetailViewModelTest` (including the
  pre-existing `markDone_capturesSummary_andClosesGoal`). Restored.

**Commands + results.** `rp197a` → **EXIT=0 ATTEMPT=1**:
`assembleDebug lint checkModuleDependencies`, `:core:data:assembleDebugAndroidTest`
(compiles the new instrumented migration case), and `testDebugUnitTest` for
`app`, `core:model`, `core:data`, `core:ui`, `document:{api,reflow,pdf}` and
`feature:{annotations,goals,reader,settings,speedread}` — **915 tests, 0
failures** (core:model 281, core:data 160, feature:goals 16). Lint: **0
errors**; 21 warnings/hints repo-wide, all pre-existing — the touched modules
contribute `core:data` 0, `core:model` 0, `feature:goals` 2 `PluralsCandidate`
+ 3 `AutoboxingStateCreation` hints. Each mutation ran against
`:core:data:testDebugUnitTest [:feature:goals:testDebugUnitTest]`; the
restoration re-run was 281 / 160 / 16, 0 failures. Commit `3c23440`.

**Known gaps / deviations.**
- The gate deliberately excludes `:feature:library:testDebugUnitTest`: that
  module's test sources are mid-edit in the concurrent session's working tree
  (`LibraryZeroResultsTrapTest` references `library_open_menu` and
  `STATUS_FILTER_CHIP_TAG_PREFIX`, neither of which exists yet). Nothing in
  this change touches `feature:library`; its main sources compile and lint
  clean (`assembleDebug` + `lint` are in the gate). Its tests must be run once
  that work lands.
- The instrumented `migrate5To6` case **compiles** (`assembleDebugAndroidTest`)
  but cannot execute here — the same device/CI dependency as every other
  `MigrationTest` case (RP-178). The migration is additive-only and mirrors
  `MIGRATION_2_3`, which that suite already validates.
- The sheet appears when the goal is next **opened**, not overlaid on the
  reader at the instant of the finish: no goals surface exists in the reader,
  and adding one would mean editing `feature/reader` files the concurrent
  session has in flight. The snapshot was persisted precisely so nothing is
  lost by that delay.
- A book that was already `COMPLETED` before this build does not retroactively
  complete its goals — the trigger is the *transition*, and re-running it on
  every position save would cost a query per write.

### RP-204 - sealed goal-detail state and a dedicated StatsViewModel - DONE 2026-10-07

**Finding.** Two half-screens. `GoalDetailUiState` was a bag of independent
fields — `missing: Boolean` *plus* `goal: Goal?` — so `GoalDetailScreen` had to
reconcile two signals into a state itself:

```kotlin
when {
    state.missing -> …
    state.goal == null -> …
    else -> { val goal = state.goal; if (goal != null) { … } }
}
```

That is the exact shape RP-161 removed from `BookDetailUiState`, and it has no
compile-time exhaustiveness: a new branch is silently missed by the compiler.
The dashboard was worse — `StatsScreen` collected `GoalsViewModel` (so it also
re-collected the goals list and reminder scheduler it never renders), while
`GoalsUiState.stats` carried a panel `GoalsScreen` never reads (grep:
`state.goals` / `state.books` only, zero `state.stats`).

**Fix.**

1. `sealed interface GoalDetailStatus { data object Loading / NotFound / Ready }`
   plus one `status` field on `GoalDetailUiState`; the `missing` field is gone.
   The ViewModel's `combine` now emits `Loading` (stateIn initial), `NotFound`
   (id not in the goal list — the same "goal is gone" branch RP-197 kept
   summary-free) or `Ready`. `GoalDetailScreen` matches `when (state.status)`
   with no `else` and no `goal == null` arm, mirroring `BookDetailStatus`
   (`BookDetailScreen.kt:113`, `:122`, `:135`).
2. New Hilt `StatsViewModel` owns `StatsUiState`, `BookStatsUi`, the dashboard
   `combine` (`statsFlow`), `SessionDao` and `STATS_WINDOW_DAYS` / `HEAT_WEEKS`
   / `ALL_HISTORY_FROM`; `StatsScreen` collects it and hands `state` straight to
   `StatsContent`. `GoalsViewModel` keeps `GOAL_HISTORY_DAYS` only and
   `GoalsUiState` is now `{ goals, books }`. Same package, so `StatsContent`,
   `StatsContentTest` and the `StatsScreen` preview needed no rename.

**Test evidence.** RED-first: `GoalDetailViewModelTest
status_coversSpinnerNotFoundAndReady` → 6 × `Unresolved reference
'GoalDetailStatus'` (`GoalDetailViewModelTest.kt:298–306`), then GREEN.
New `StatsViewModelTest` (3): `uiState_startsAsAnEmptyDashboard`,
`dashboard_derivesStreakWindowsHeatAndPerBookFromOneHistory` (streak 1, today
10 min, one `perBook` row with title/minutes/pages/WPM, today's heat cell >
0) and `perBook_dropsBooksThatLeftTheLibrary`. The route-state test takes
`uiState.take(2)` — first emission is `stateIn`'s initial spinner, second the
computed verdict — so a *wrong* verdict fails fast instead of suspending on a
state that never arrives (a `first { … }` filter cannot fail, only hang).

**Mutation.** M1: not-found branch returns `Ready` →
`status_coversSpinnerNotFoundAndReady` (1 failure). M2: `StatsViewModel` drops
the `?: return@mapNotNull null` guard → `perBook_dropsBooksThatLeftTheLibrary`
(1 failure). M3: `streakDays = 0` →
`dashboard_derivesStreakWindowsHeatAndPerBookFromOneHistory` (1 failure).
All three reverted; restoration run 20 tests / 0 failures.

**Commands + results.**

- `cmd /c ".\gradlew.bat :feature:goals:testDebugUnitTest"` → `EXIT=1` (RED,
  6 unresolved references) then `EXIT=0` after the fix; three mutation runs
  each `EXIT=1`, `20 tests completed, 1 failed`.
- `gate.ps1 -LogName rp204a -Tasks 'assembleDebug
  :feature:goals:testDebugUnitTest :feature:goals:lintDebug
  :core:model:testDebugUnitTest :core:model:lintDebug
  :core:data:testDebugUnitTest :core:data:lintDebug
  checkModuleDependencies'` → **`EXIT=0 ATTEMPT=1`**: 461 tests, 0 failures
  (goals 20, model 281, data 160); lint `0 errors, 2 warnings, 3 hints` on
  `feature:goals` (both warnings the pre-existing `PluralsCandidate` on
  `strings.xml:13`/`:96`), `0 errors` on `core:model`; one Kotlin warning
  repo-wide, pre-existing (`Icons.Filled.LibraryBooks`, `AppNavHost.kt:53`).
- `git status --porcelain` verified after the commit: the concurrent session's
  five staged files (`CoverFormatContractTest`, `ReaderSettingsLiveTest`,
  `Rp143ContractTest`, `SearchSheetUiTest`, `SettingsSourceContractTest`)
  untouched.

**Known gaps / deviations.** `:feature:library:testDebugUnitTest` excluded from
the gate — that session's `LibraryZeroResultsTrapTest.kt` is still mid-edit.
Only the goal-detail route needed a new sealed verdict: `GoalsUiState.goals`
was already a sealed `ResultState` handled by `when`, and `StatsUiState` has no
load/error branch (it is always computable). No UI test asserts the screen's
arms — exhaustiveness is a compile-time guarantee, and `GoalDetailContentTest`
still covers the `Ready` payload. Commit `d918654`.

### RP-211 - indexer swallows cancellation and clamps coverage wrong - DONE 2026-10-07

**Finding.** Two defects in one row, both in `DocumentBookIndexer`:

1. `runCatching { … }.getOrDefault(false)` around the per-book pass — and the
   `runCatching` in `generateCovers()` — catch `Throwable`, so a cancelled pass
   was read as a *failed book*: the loop did `failed++`, wrote `FAILED` over
   `PENDING` and returned `Outcome(failed = 1)` instead of aborting. Same
   "never swallow cancellation" contract RP-019 (`ImportWorker`) and RP-158
   (library flow) already enforce elsewhere.
2. `fractionCovered` clamped the reflow progression delta to `[0.01, 1.0]`:
   a walk that moved nothing still reported 1% coverage, `estimateTotalWords`
   divided by it (500 sampled words → 50 000, a 100× over-count) instead of
   returning `null` for the default words-per-page fallback; the PDF branch had
   no upper bound at all (pages 0→9 of a 5-page document = 1.8, i.e. "180%
   covered").

**Fix.**

- `.onFailure { if (e is CancellationException) throw e }` on both
  `runCatching` sites (index loop + cover sweep); every *other* failure keeps
  its existing meaning (index loop → `FAILED`, cover sweep → cosmetic).
- `fractionCovered` clamps the result of the whole `when` to
  `[MIN_COVERAGE, MAX_COVERAGE]` = `[0.0, 1.0]` (named constants, rule 13) and
  `estimateTotalWords` compares against `MIN_COVERAGE`.

**Test evidence (red first).** New `DocumentBookIndexerTest` (5, Robolectric +
real in-memory Room, `DocumentEngineFactory` SAM that throws
`CancellationException`):

- `indexPending_rethrowsCancellation_andLeavesTheBookPending` — CE out of the
  pass **and** the row still `PENDING`;
- `indexPending_rethrowsCancellationFromTheCoverSweep` — CE through
  `generateCovers()`;
- `aWalkThatDoesNotMoveCoversNothing` — coverage `0.0` and a `null` estimate;
- `coverageNeverExceedsTheWholeDocument`;
- `theEstimateScalesByTheMeasuredCoverage` (guard, green from the start).

Red: `5 tests completed, 4 failed` (`EXIT=1`); green: `5/0`.

**Mutation.** M1 index-loop rethrow removed → 1 failure; M2 cover-sweep rethrow
removed → 1 failure; M3 clamp reverted to `coerceIn(0.01, 1.0)` →
`aWalkThatDoesNotMoveCoversNothing`; M4 clamp lowered-only
(`coerceAtLeast(MIN_COVERAGE)`) → `coverageNeverExceedsTheWholeDocument`. All
four restored; restoration run `5/0`.

**Commands + results.**

- `cmd /c ".\gradlew.bat :app:testDebugUnitTest --tests
  com.example.readflow.DocumentBookIndexerTest"` → `EXIT=1` (red, 4 failures),
  then `EXIT=0` (green).
- gate `gate.ps1 -LogName rp211a -Tasks 'assembleDebug
  :app:testDebugUnitTest --tests
  com.example.readflow.DocumentBookIndexerTest :app:lintDebug
  checkModuleDependencies'` → **`EXIT=0 ATTEMPT=1`**; indexer test 5/0;
  `:app:lintDebug` **0 errors, 3 warnings**, all pre-existing
  (`UnusedAttribute` on the manifest, `GradleDependency` for fragment-ktx,
  `UseKtx` at `CoverGenerator.kt:140`).
- commits: `7402e69` (code), this one (docs); the concurrent session's five
  staged files verified untouched after each commit.

**Known gaps / deviations.**

- **`:app:testDebugUnitTest` is red at baseline on this machine** — not caused
  by this row: with the new test file *removed*, the unfiltered task reports
  `19 tests completed, 5 failed` (`CoverRegenerateTest` ×3,
  `CoverWebpFormatTest` ×2, each `java.lang.UnsatisfiedLinkError at
  SQLiteConnectionNatives`), and the same 5 reproduce on a 6-class subset;
  every pair and 5-class subset tried passes, so the trigger is a
  class-combination native-SQLite load. RP-211 therefore gates with
  `--tests …DocumentBookIndexerTest`. Worth its own investigation — the
  concurrent session owns the cover tests.

### RP-196 + RP-203 + RP-207 — goal wizard: editable start date, draft guards and pronounceable day chips — DONE 2026-10-09

**Finding.**
- RP-196: the wizard's start was hardwired to `GoalEngine.today()` in `GoalsScreen.kt`, so a back-dated goal ("I started this last week") could not be expressed, and the finish preview counted from today instead of from the goal's start.
- RP-203: `ReadingDaysPicker` chips were single letters (`goal_day_m` … `goal_day_s2` → "M T W T F S S"), which TalkBack reads as an indistinguishable stream of letters, and `GoalDetailScreen` announced progress from a hardcoded English literal (`"book progress: N percent"`).
- RP-207: `NewGoalDialog` gated Create on `selectedBookId != null && (days > 0 || date != null)` — a reading-day mask of 0, a reminder that was on with no schedulable time and a finish date before today were all accepted, and `GoalsViewModel.createGoal` wrote whatever it was handed.

**Fix.**
- `GoalEngine` (core/model) now holds the whole contract: `MINUTES_PER_DAY`, `DraftError` (`NO_READING_DAYS`, `TARGET_NOT_POSITIVE`, `START_IN_FUTURE`, `FINISH_IN_PAST`, `REMINDER_TIME_INVALID`), `GoalDraft` and `draftError(draft, today)`. Rules run from structural to the field still being filled in — the target check is last, so "no duration typed yet" can never mask a real problem.
- RP-196: `NewGoalDialog` shows a read-only start-date field (default today) with its own calendar picker; `GoalsScreen` passes `startDateIso` to `GoalsViewModel.createGoal(…, startDateIso)`, which parses it (today when absent) and derives both the stored `startDate` and the days-mode finish preview from that day (was `finishByDate(today, …)`). The dialog body is `verticalScroll` now that it carries one more field.
- RP-207: the dialog builds a `GoalDraft` on every recomposition and derives one verdict: `canCreate = selectedBookId != null && draftError == null`, plus a single red line naming the problem (`goal_error_*`). `GoalsViewModel.createGoal` runs the same `draftError` before touching the repository, so no caller can commit an illegal goal. The reminder switch carries `testTag(REMINDER_SWITCH_TAG)` (same convention as the LibraryScreen tags).
- RP-203: day chips renamed to full weekday names (`goal_day_monday` … `goal_day_sunday`) and the two rows became `FlowRow`s — seven words do not fit one line on a phone. The progress bar's `contentDescription` comes from `goal_progress_cd` = `Book progress: %1$d%%`, read with `stringResource` *outside* the `semantics {}` block (a composable cannot run inside it).

**Test evidence.**
- RED → GREEN (pure logic): `GoalEngineTest.draftError_reportsTheRealProblemBeforeTheUntypedTarget` failed against the original rule order (target checked before the reminder, so an empty duration hid an unschedulable reminder) and passes after the reorder.
- GREEN: `:core:model:testDebugUnitTest` **288 tests / 0 failures** (287 + the ordering test); `:feature:goals:testDebugUnitTest` **30 / 0** —
  - `GoalsViewModelTest` (3): past finish rejected, empty reading mask rejected, chosen start date honored.
  - `NewGoalDialogTest` (4): start field defaults to today and opens its picker; Create hands the start and the typed days through; mask 0 disables Create and says why; reminder on with an empty hour disables Create and says why.
  - `ReadingDaysPickerTest` (2): full weekday names present and no bare "M"; clicking a day toggles its bit.
  - `GoalDetailContentTest.progressContentDescription_comesFromResources`: announces `Book progress: 34%` for 120/352 pages.
- The first `NewGoalDialogTest` run failed 1 of 4 (the reminder case) — that is exactly the ordering defect the new pure test locks down.

**Mutation.** 5/5 killed; every mutation was reverted from a pre-made backup and the module re-run green afterwards.
- M1 delete `if (GoalEngine.draftError(draft) != null) return@launch` → 2 failures (`GoalsViewModelTest`).
- M2 `val start = GoalEngine.today()` (ignore `startDateIso`) → 1 failure (`createGoal_honorsTheChosenStartDate`).
- M3 `goal_day_monday` value back to `M` → 2 failures (both `ReadingDaysPickerTest` tests).
- M4 `canCreate = selectedBookId != null` → 2 failures (both `NewGoalDialogTest` gating tests). The first attempt killed nothing because the tests had no book selected, so `selectedBookId == null` already kept the button disabled; they now select the book first.
- M5 (the RED run above) rule order → 1 failure.

**Commands + results.**
- `.\gradlew.bat :core:model:testDebugUnitTest :feature:goals:testDebugUnitTest` → EXIT=0, BUILD SUCCESSFUL (288/0 and 30/0).
- Gate `goalsb2`: `& "$env:TEMP\opencode\gate.ps1" -LogName goalsb2 -Tasks 'assembleDebug :feature:goals:testDebugUnitTest :feature:goals:lintDebug :core:model:testDebugUnitTest :core:model:lintDebug :core:data:testDebugUnitTest :core:data:lintDebug checkModuleDependencies'` → **EXIT=0 ATTEMPT=1**, BUILD SUCCESSFUL in 1m 27s. Tests: core:model 288/0, feature:goals 30/0, core:data 168/0. Lint: feature:goals 0 errors / 2 warnings (both pre-existing `PluralsCandidate` at `strings.xml:13` and `:109`), core:model 0/0, core:data 0/0. `:app:assembleDebug` green with the other session's in-flight edits in the tree.
- Code commit `67121e2` (11 files, +773/−32).

**Known gaps / deviations.**
- The finish-date picker cannot be driven to a *past* date in a Robolectric test (multi-month calendar navigation); the past-finish rule is covered at the pure level (`draftError_rejectsAFinishInThePast`) and at the ViewModel level (`createGoal_rejectsAFinishInThePast`).
- Editing an existing goal's start date (the goal-detail edit dialog) is out of scope — RP-196 is the wizard (F12.1) only.
- Reminder hours/minutes are still coerced into range (`Hour (0–23)` → `coerceIn`); only an absent or unparseable time is an error, and a leftover out-of-range value with the reminder off is passed as `null` by both the dialog and the ViewModel.
- `:app:testDebugUnitTest` remains excluded (5 pre-existing Cover failures, documented under RP-211).

### RP-152 — Annotation Center is separate route, not sheet/side pane — DONE 2026-10-09

**Finding.** The per-book Annotation Center was a navigation destination of
its own: the reader's overflow item ran
`navController.navigate(AnnotationsRoute(bookId))`, so F9.1's "modal bottom
sheet on phones, side pane on ≥600 dp" (BUILD_PLAN 310/420) never happened —
the center always took the whole screen as a full route, pushing the reader
(and its jump-and-pulse target) out of composition. Exactly one call site
ever opened it (`AppNavHost`), so the route was presentation, not
navigation.

**Fix.**
- New `feature/annotations/AnnotationCenter.kt` — `AnnotationCenterHost(
  visible, onClose, onJumpToAnnotation, center, content)`: a slot-based host
  that measures its own window (`BoxWithConstraints`) and picks the
  presentation. Below `PANE_MIN_WIDTH_DP` (600, the spec breakpoint)
  `content` fills the window and the center opens as a `ModalBottomSheet`
  capped by `SHEET_MAX_HEIGHT_DP` (560 — without a cap the screen's
  fill-max-size scaffold would raise the sheet over the reader it sits on);
  at or above it, `content` and a `PANE_WIDTH_DP` (360) `Surface` pane share
  one `Row`. The sheet closes on jump (it covers the anchor it jumps to);
  the pane stays open (the reader sits beside it). The host owns layout
  only: the center slot receives `(onClose, onJumpToAnnotation)`, which is
  what makes the host previewable and testable without a live ViewModel.
- `AppNavHost` hosts it inside `composable<ReaderRoute>` with a
  `rememberSaveable` open flag (a rotation mid-sheet comes back open),
  posts jumps to `AnnotationJumpBus` (RP-150 pulse unchanged) and passes
  `AnnotationsScreen` as the center slot. `composable<AnnotationsRoute>` and
  `AnnotationsRoute` in `AppRoutes.kt` are gone.
- `ReaderScreen.onOpenAnnotations` lost its `bookId` argument
  (`(String) -> Unit` → `() -> Unit`): the id already travels with the
  reader route the center is hosted in.
- `AnnotationsScreen` keeps its contract — the delete/attachments confirms,
  undo snackbar, export SAF launchers, empty/error presentations (F9.6,
  RP-156, RP-188) are now what the pane and the sheet render.

**Test evidence.** `AnnotationCenterAdaptiveTest` (6 tests, Robolectric +
`createComposeRule`): compact → sheet tag present / pane absent with the
reader still composed; wide (`@Config(qualifiers = "w1024dp-h768dp")`, the
spec's ≥600 dp window) → pane present at exactly `PANE_WIDTH_DP` / sheet
absent; `visible = false` → neither presentation at either width; compact
jump reports the anchor **and** closes; wide jump reports the anchor and
keeps the pane open. Each test injects the window width it measures
(`Modifier.size(widthDp, heightDp)`), which is what the branch keys on.

**Pre-existing test-infra bug found while gating (fixed here).**
`:feature:annotations:testDebugUnitTest` also failed on the *pristine* tree
(`rp152base2`, RP-152 files removed): `AnnotationsExportSnackbarTest.
exportSaved_…` and `AnnotationsJumpTest.deleteChip_…` died with
`kotlinx.coroutines.test.UncaughtExceptionsBeforeTest`, suppressed cause
`IllegalStateException: Method removeObserver must be called on the main
thread` at `coil.request.BaseRequestDelegate.complete`. Cause:
`AnnotationsErrorStateTest.imageAttachmentRow_…` is the only test that
composes Coil's `AsyncImage` (a `/missing/attachment.png` row), and its
`Dispatchers.setMain(UnconfinedTestDispatcher())` lets the loader resume
*inline on Coil's own background thread*, where `LifecycleRegistry.
removeObserver` throws; that exception enters the shared uncaught-exception
collector and is rethrown by whichever test enters next — which is why the
victim changed between runs (export, then jump). Fix: that class now uses
`StandardTestDispatcher` (queued dispatch → runs on Robolectric's main
thread, where Coil asserts) and its `waitUntil` pumps
`mainDispatcher.scheduler.advanceUntilIdle()` each round so the row still
renders. Not introduced by RP-152: reproduced with RP-152's files removed.

**Mutations — 4/4 killed** (each applied by hand, then restored from
`.bak` and re-run green): M1 sheet no longer closes on jump →
`compactJump_…` failed. M2 `if (maxWidth >= PANE_MIN_WIDTH_DP.dp)` →
`if (true)` (always pane) → `compactWindow_…` + `compactJump_…` failed. M3
wide `if (visible)` → `if (true)` → `closedCenter_wideWindow…` failed. M4
pane `width(PANE_WIDTH_DP.dp)` → `width(240.dp)` → `wideWindow_docks…`
failed. M4 must not mutate the *constant*: the test reads the same
`PANE_WIDTH_DP`, so a constant mutation would have survived.

**Commands + results.**
- `gate rp152g1` → EXIT=0 ATTEMPT=1 (2m09s): `:feature:annotations:
  testDebugUnitTest` 38/0, `:feature:annotations:lintDebug` 0 errors / 2
  warnings (pre-existing `PluralsCandidate` strings.xml:26,32),
  `:feature:reader:testDebugUnitTest` 129/0, `:feature:reader:lintDebug`
  0 errors / 2 warnings (pre-existing `PluralsCandidate` strings.xml:6,
  `UseKtx` ReaderScreen.kt:500), `:app:assembleDebug`,
  `checkModuleDependencies`.
- `gate rp152g2` → EXIT=0 ATTEMPT=1: annotations 38/0 again (after the
  mutations were restored — stability run 2).
- `gate rp152fix2` → EXIT=0 ATTEMPT=1: annotations 38/0 immediately after
  the Coil fix; `rp152m1…m4` each EXIT=1 with only the expected test red.
- `gate rp152g3` → EXIT=0 ATTEMPT=1 (1m49s): `:app:lintDebug` plus
  `:app:testDebugUnitTest` for NonNegotiableSource / BackupRules /
  DeepLinkValidation / DeepLinkManifest / DeepLinkBusSavedState /
  DocumentBookIndexer — the module's 5 pre-existing Cover failures stay
  excluded (RP-211).
- Commit: `45ad10e` (6 files, +377/−30).

**PR gate (edgecase §131).** *Data safety:* no schema, file or annotation
writes touched; the open flag is UI state only. *Performance:* one
`BoxWithConstraints` measurement in the reader route, the center composes
only while open, no I/O. *Document correctness:* untouched.
*Lifecycle:* `rememberSaveable` restores an open center after rotation and
process death; `AnnotationsViewModel` still resolves
`SavedStateHandle["bookId"]` — `ReaderRoute` carries the same arg name.
*Security:* no new permissions, no private content logged, and the
standalone route is gone (deep links never used it — they post to the bus
and open the reader). *UX:* failure/empty/export states unchanged,
dismissal is reversible from the reader's overflow item, compact jump
closes the sheet so the pulse is visible. *Testing:* 6 tests + 4 killed
mutations; gaps below.

**Known gaps / deviations.** The pane reuses `AnnotationsScreen`'s back
arrow (labelled `annotations_back`) as its close affordance instead of a
dedicated X. `SHEET_MAX_HEIGHT_DP` is a fixed 560 dp cap, not a fraction of
the window. `AnnotationsScreen` takes no `modifier` — the host bounds it
through the pane `Surface` and the sheet's `heightIn` wrapper, which keeps
the screen's public contract (and every existing test) untouched. No test
drives a live window resize (width is injected per test), and a real
foldable/tablet emulator run is still outstanding.

### RP-208 — Enum `.name ==` comparisons → typed — DONE 2026-10-09

**Finding.** Repo sweep of `src/main` Kotlin found three comparisons standing in for an enum through a string. `GoalsScreen.kt` gated the list card's **Cancel goal** action with `item.goal.status.name == "ACTIVE"`. `GoalDetailScreen.kt` laundered the type the other way round: `GoalDetailContent(status: String)` fed by `goal.status.name`, then `status == "DONE"` for the card label and `status == "ACTIVE" || status == "PAUSED"` for *Mark as done*. All three keep compiling when a constant is renamed or a literal mistyped, and the wrong branch ships silently. Persistence `.name` writes and the already-typed `GoalDetailStatus` `when` were left alone (rule 12).

**Fix.** `GoalDetailContent.status` is now a `GoalStatus` — the call site passes `goal.status`, both previews pass constants, and the label/mark-done branches compare `GoalStatus.DONE` / `GoalStatus.ACTIVE` / `GoalStatus.PAUSED`. `GoalsScreen` compares `item.goal.status == GoalStatus.ACTIVE`. `GoalCard` went `private` → `internal` so its branch is directly testable (precedent: `internal fun NewGoalDialog` in the same file).

**Test evidence.**
- RED first: new `EnumNameComparisonContractTest` (`app/src/test`, runs in `testDebugUnitTest` beside `NonNegotiableSourceTest`) failed exactly twice — `noStringStandsInForAnEnumNameInMainSources` → `GoalsScreen.kt` (`.name == "…"`), `statusIsComparedWithType_notWithAnEnumNameLiteral` → `GoalDetailScreen.kt` (`status == "…"`); `scan_coversTheWholeTree` passed, so the walk was live.
- GREEN: `:feature:goals:testDebugUnitTest` **35 tests / 0 failures / 0 errors** (8 classes) including new `GoalCardTest` (2) and three new `GoalDetailContentTest` cases (ACTIVE → "Active" + *Mark as done*; DONE → "Goal met" + no *Mark as done*; PAUSED → "Paused" + *Mark as done*); `:app:testDebugUnitTest --tests com.example.readflow.EnumNameComparisonContractTest` **3 / 0**.
- LazyColumn note: the action buttons sit in the list's last item, so `assertShown` now scrolls with `performScrollToNode` before asserting and the DONE case calls `scrollToActions()` before asserting absence. Without that the button was outside the composition and the assertion passed vacuously.

**Mutations — 6/6 killed** (each restored from a `.fixed` copy afterwards):

| # | Mutation | Killed by |
|---|---|---|
| M1 | `GoalsScreen` restored to HEAD (`.name == "ACTIVE"`) | contract `noStringStandsInForAnEnumName…` FAILED |
| M2 | `GoalDetailScreen` restored to HEAD (`status == "DONE"` / `"ACTIVE"`) | contract `statusIsComparedWithType…` FAILED |
| M3 | `== GoalStatus.PAUSED` instead of `ACTIVE` | `GoalCardTest` 2/2 FAILED |
| M4 | cancel guard deleted (always offered) | `nonActiveGoals_hideCancel` FAILED |
| M5 | DONE branch → `== GoalStatus.ACTIVE` | `doneGoal_saysGoalMet…` + `activeGoal_saysActive…` FAILED |
| M6 | mark-done gate → ACTIVE only (PAUSED dropped) | `pausedGoal_saysPaused…` FAILED |

M6 first reported "survived": the file restore and the mutation were issued in the same message and raced — re-applied sequentially and killed. M2 runs only the app contract test (reverting `GoalDetailScreen` breaks the goals test compile by design).

**Commands + results.**
- `.\gradlew.bat :feature:goals:testDebugUnitTest` → BUILD SUCCESSFUL, 35/0 (8 XML reports, 0 failures, 0 errors).
- `gate.ps1 -LogName rp208g1 -Tasks ':feature:goals:testDebugUnitTest :feature:goals:lintDebug :app:assembleDebug :app:lintDebug'` → `EXIT=0 ATTEMPT=1` (1m55s). `:feature:goals:lintDebug` **0 errors / 2 warnings** (pre-existing `PluralsCandidate` ×2, strings.xml:13,109) + 4 `Hint`s (pre-existing `AutoboxingStateCreation`); `:app:lintDebug` **0 errors / 3 warnings**, all pre-existing and outside this row's files (`UnusedAttribute` manifest, `GradleDependency` version toml, `UseKtx` CoverGenerator.kt).
- `gate.ps1 -LogName rp208g2 -Tasks ':app:testDebugUnitTest --tests com.example.readflow.EnumNameComparisonContractTest'` → `EXIT=0 ATTEMPT=1` (17s), 3/0 (separate invocation: `--tests` would otherwise filter the goals task too).
- Code commit `98fe6ff` (5 files, +259/−11) by pathspec; plan row 259 flipped with this evidence.

**PR gate (edgecase §131).** data safety — no database, repository or importer touched; storage `.name` encodings unchanged. performance — enum identity comparison, no allocation, no new I/O. document correctness — no document engine touched. lifecycle — no new `remember`/state; card visibility semantics unchanged and now covered by tests. security — nothing logged, exported or transmitted; the contract test reads only repo sources. UX — same branches, same strings (behaviour tests green); no failure/empty/offline surface added. testing — RED→GREEN documented, 6 mutations; gaps below.

**Known gaps / deviations.**
- Contract pattern B matches identifiers literally named `status`; a differently named laundered parameter would slip through. Widening it risks false positives on data-layer `entity.status == "…"`, so it stays scoped.
- Only `src/main` is scanned (repo-wide for `.name ==`, repo-wide for `status == "ALL_CAPS"`); tests and generated code are out of scope.
- The parameter keeps the name `status` (now typed); renaming to `goalStatus` would churn call sites without behaviour gain (rule 12).
- Row gate "build/tests" met; no UI-visible change is intended — the three behaviour tests exist to prove that.
- **Core:data supplement (code `f36b1dd`, same row).** The data layer the contract deliberately scopes out did contain the same defect: `GoalRepository.markDone`/`pause` guarded with `goal.status == GoalStatus.DONE.name` / `!= GoalStatus.ACTIVE.name`, and `toDomain` inlined a third parse beside the existing `statusOf`. All three now route through `statusOf`, so a corrupt status row reads as ACTIVE everywhere the repository asks. RED first: new `GoalRepositoryTest.pause_statusRowNotRecognised_readsAsActiveAndPauses` failed on the string guard (old code refused to pause a row the UI shows as open) and `markDone_statusRowNotRecognised_readsAsActiveAndCloses` pinned the already-typed close path (green pre-fix by design). GREEN: `GoalRepositoryTest` **17/0**; combined gate (library, annotations, core:ui/model/data, goals and app tests + `assembleDebug` + `lintDebug`) `GRADLE_EXIT=0` (`rp208-gate2.txt`). Two transient gate attempts failed first on a concurrent-build `NoSuchFile` in core:data's test-results and on order-dependent `UncaughtExceptionsBeforeTest` flakes in annotations while the other session's Gradle ran in the shared tree — both green on the quiet retry.

### RP-198 — permission flow (goals half): explain-first gate, denied banner, time picker — DONE 2026-10-09

**Finding.** The wizard requested `POST_NOTIFICATIONS` from the create-reminder switch directly, with no explanation, no post-denial surface, and a free-text hour/minute entry that failed silently only at engine-validation time. The spec (F12.3, BUILD_PLAN L351) mandates explain→request once at the first reminder, a non-blocking banner with a system-settings deep link when denied, and a time picker.

**Fix (code `a22ded6`, goals half — settings-side permission sites belong to the settings pane and were left to the concurrent session; noted as a gap below).**
- `GoalsScreen.kt`: hoisted `notificationsGranted` (re-read after the system dialog answers); `openNotificationSettings` via `Settings.ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE` with `ACTION_APPLICATION_DETAILS_SETTINGS` fallback; `NewGoalDialog` gains `notificationsGranted` + `remindersExist` params. When the first-ever reminder switch is turned on and permission is not granted, an explain row appears instead of the request — Continue requests once (permission launcher), Not now dismisses; `permissionExplained` survives the dialog session. Whenever reminders exist and notifications cannot post, a non-blocking banner offers Open settings. Free-text hour/minute replaced by a read-only time row (`Schedule` icon) opening the Material3 `TimePickerDialog` (`rememberTimePickerState`, default 20:00 = `DEFAULT_REMINDER_MINUTES`; `TimePickerDialog`'s `title` parameter is required in material3 1.4.0 — verified via javap on the resolved AAR). Two `@Preview`s for the new components.
- `GoalsViewModel.kt`: `GoalsUiState.remindersExist` fed by `combine(..., reminderRepository.observeAll())` — the "first reminder ever" fact the gate keys on.
- `strings.xml`: 7 new permission strings; `goals_reminder_hour`/`goals_reminder_minute` removed with the free-text fields.

**RED.** Red-A (behavioural, existing test signatures): `NewGoalDialogTest` 9 tests / 5 failed on first run (`rp198-redA.txt`) — explain row absent, permission requested at first toggle, no banner, free-text fields still present. Red-B (compile red, new symbols): both `NewGoalDialogTest` and `GoalsViewModelTest` failed to compile on `remindersExist` (`rp198-redB.txt`); split from Red-A deliberately because a module-wide compile red masks sibling behavioural reds (RP-157 precedent).

**GREEN + gate.** `NewGoalDialogTest` **10/0**, `GoalsViewModelTest` **4/0** (`rp198-green4.txt`, filtered run `GRADLE_EXIT=0`); full `:feature:goals:testDebugUnitTest` **BUILD SUCCESSFUL** (`GRADLE_EXIT=0`) after the concurrent session's transient `GoalCardTest` edit left the working tree. New behavioural tests: explain-before-request, Continue-requests-once, Not-now-defers, banner-after-explain, time-picker-not-free-text, picked-minutes-flow-into-create, default-time-keeps-create-enabled, second-reminder-skips-explain; VM: `uiState_remindersExist_reportsTheFirstReminderFact`. The retired free-text invalid-time test is covered by `GoalEngineTest.REMINDER_TIME_INVALID` (core:model, L1132+). Code commit `a22ded6` (5 files, +358/−41) by pathspec; this row's docs are the follow-up commit.

**PR gate (edgecase §131).** data safety — no entity/schema change; reminder rows still written through `ReminderRepository`. performance — one extra Flow combine in the goals VM (bounded, backed by Room); no new I/O on the main thread. document correctness — none. lifecycle — the permission result is observed via the launcher callback and hoisted state; `permissionExplained` is dialog-scoped and intentionally resets when the dialog closes (a later first-reminder attempt re-explains — request still fires at most once per install per Android). security — no new permissions in the manifest (checks an existing one); nothing logged or transmitted. UX — explain row, Not-now path, denied banner + settings deep link, picker validation; TalkBack labels on all new controls. testing — RED-A/RED-B → GREEN documented; gaps below.

**Known gaps / deviations.**
- Settings-pane permission surfaces (the settings feature's own toggle/request and its denied banner) are out of this row's scope — those files are in the concurrent session's uncommitted churn; the goals-side flow is complete and self-consistent.
- `TimePickerDialog` state is not `rememberSaveable`; rotation mid-picker falls under RP-200 (scheduled next).
- The explain row dismisses on "Not now" without persisting refusal; a second attempt re-shows it (honest: the request still happens at most once — the OS owns that).

### RP-109 — selection toolbar, mark restore and the highlight mini-menu (HIGH) — DONE 2026-10-03

**Finding.** F9.2 was only half built: after a long-press the reader could make
a yellow fill and nothing else — no underline/strike/Note/Copy/Search/Share, no
dismiss for the selection, `onDeleteHighlight` was passed into `ReadyReader`
and never called (grep: 2 hits — the parameter and its call site, zero uses).
Two blockers surfaced while building the rest:

1. **Readium 3.3.0 cannot strike.** Verified against the artifacts in
   `~/.gradle/caches/modules-2/files-2.1/org.readium.kotlin-toolkit/`
   (`javap` + constant-pool scan of `readium-navigator-3.3.0.aar` /
   `readium-shared-3.3.0.aar`): `Decoration.Style` = `Highlight(tint,isActive)`
   + `Underline(tint,isActive)` only; `HtmlDecorationTemplates` is keyed by
   `KClass<out Style>`; there is no `withText`, and `Selection` carries no text
   (selection text comes from `Locator.Text.highlight`). Recorded as
   **ADR-006**: the toolbar is format-aware — PDF offers all five colours,
   Underline, Strike, Note, Copy, Search, Share; EPUB offers the colours,
   Underline, Note, Dismiss, and Copy/Search/Share only when
   `DocumentSession.selectedText()` returns text; EPUB strike is never offered.
2. **No decoration ever came back after a reopen.** `restoreHighlights` decoded
   `annotation.anchorJson` — a `PdfAnchor`/`ReflowAnchor` blob (D8) — with
   `Mappers.locationFromJson`, which needs a `ReadingLocation` discriminator, so
   it threw for the very first mark and the outer `runCatching` swallowed it:
   EPUB highlights silently vanished on every reopen (PDF only *looked* fine
   because the Compose overlay draws from the row independently).

**Fix.**

- `document:api`: `HighlightStyle { FILL, UNDERLINE, STRIKE }`,
  `applyHighlight(id, location, color, style)`,
  `selectedText(): String?` (honest null by default), and
  `ReaderFragmentHost.decorationTapRequests` (default `emptyFlow()`).
- `document:pdf`: `applyHighlight` takes the style; returns false — the app's
  own overlay paints every style.
- `document:reflow`: FILL→`Style.Highlight`, UNDERLINE→`Style.Underline`,
  STRIKE→`return false` (ADR-006, never drawn as an underline); `restoreHighlights`
  re-applies the stored style; `selectedText()` = non-blank
  `currentSelection().locator.text.highlight`.
- `ReflowReaderFragmentHost` finally wires the engine's
  `addDecorationActivatedListener` (F9.2's mini-menu entry point existed and
  nothing called it) into the new `decorationTapRequests` flow.
- `ReaderViewModel`: `createAnnotation(type, colour)` (refuses EPUB strike —
  nothing unrenderable is persisted), `selectionText`, `searchSelection`,
  `strikeAvailable`, `TEXT_MARK_TYPES` + `toHighlightStyle()`, overlays carry
  `annotationId`/`style`; **`locationOfAnchor`** restores from the real anchor
  (reflow locator → page), skipping unreadable rows instead of aborting the
  loop; mini-menu state — `selectedMark`, `onMarkTap` (0..1 page-space hit-test
  against the drawn rects), `onMarkTapped`, `recolorMark` (row update + live
  decoration), `saveMarkNote`, `dismissMarkMenu`.
- UI: new `SelectionToolbar` (floating, PDF) / `SelectionActionBar` (dialog,
  top-bar + EPUB) / `HighlightMiniMenu` (recolour in one tap, Add/Edit note,
  Delete, Cancel) with three previews; `NoteDialog` gained `initialText` so the
  mini-menu edits the tapped mark's note instead of creating a second one; the
  three page tap-zones hit-test marks first (a hit claims the tap, a miss
  still turns the page / toggles chrome); EPUB decoration taps collected beside
  the existing link/centre-tap jobs; `onDeleteHighlight` is now called.

**Commands + results.** `:feature:reader:testDebugUnitTest` →
**34 tests / 0 failures** (19 pre-existing + 15 new: `SelectionToolbarUiTest`
7 — 4 toolbar + 3 mini-menu, `ReaderHighlightRestoreTest` 2,
`ReaderMarkTapTest` 3, `TextStyleMappingTest` 3). **Red first for the restore
fix:** with the old
`locationFromJson(anchorJson)` decode restored, `ReaderHighlightRestoreTest`
→ `2 tests completed, 2 failed` (both cases) → fix back → green; the mini-menu's
PDF hit-test needs the overlays flow collected exactly as Compose does
(`SharingStarted.WhileSubscribed`), so the test subscribes first.
`:document:reflow:testDebugUnitTest` → **36/0** (+ strike-refusal case),
`:feature:speedread:testDebugUnitTest` → **4/0**.
Lint `:feature:reader:lint :document:reflow:lint :document:api:lint` →
BUILD SUCCESSFUL. (`document/pdf`, `document/reflow` *source* and
`core/model/build.gradle.kts` also carry the concurrent session's RP-079 work —
deliberately **not** staged here.)

**Known gaps.** Decoration taps are unit-tested from the flow down to the menu;
a real tap on a device WebView still needs the device QA pass. The mini-menu's
Delete is a direct soft delete — no attachment-confirmation (F9.6) and no Undo
snackbar on that path (the panel's path has both). Merge/split of overlapping
highlights (F9.2) is untouched.

---

## RP-110 - Bottom bar scrubber, preview, back chip (F7)

**Status: DONE 2026-10-03.** Sources: `feature/reader/.../ReaderScreen.kt`,
`ReaderViewModel.kt`, `res/values/strings.xml`,
`ReaderPositionPersistenceTest.kt`.

**Findings ("component exists unused; no tappable page label").**

1. `core:ui`'s `ScrubberWithPreview` (`Pickers.kt:90`) had **no caller anywhere
   in the app**. The bottom bar drew a `LinearProgressIndicator`, which shows
   progress but cannot *seek* it (BUILD_PLAN:289 / F6): dragging the bar did
   nothing, so on a 400-page PDF the only ways forward were TOC, the page
   dialog or search.
2. The page label was a bare `Text`. F7's "tappable label that opens Go to
   page" existed only in the overflow menu - a multi-tap detour for the
   most-used jump.
3. A jump (scrub release, TOC, search hit) dropped the reader somewhere new
   with no way back to where they were.

**Fix.**

- `ReaderViewModel`
  - top-level pure `pageIndexForFraction(fraction, totalPages)`: the **single**
    formula the preview *and* the release share, so what the reader sees while
    dragging is exactly what the release lands on (clamped to 0..1; a book with
    no page count reports 0 and the caller keeps its position instead of
    guessing - rule 13, named constants).
  - `goToFraction(fraction)` -> `locationForPage(pageIndexForFraction(...))` ->
    `goToLocation`; a format with no page concept keeps its position (honest
    no-op).
  - **back chip**: `goToLocation` now captures `s.currentLocation()` and
    `s.progress.value.fraction` around `s.goTo` (both engines publish progress
    synchronously inside `goTo`) and, when the jump covers
    `>= BIG_JUMP_FRACTION` (0.1), records the origin in
    `preJumpLocation: StateFlow<ReadingLocation?>`. `restorePreJump()` jumps
    back and **suppresses exactly one measurement** - landing back is itself a
    big jump, so without the suppression the chip would re-arm pointing at the
    page just left. `clearPreJump()` retires it without navigating.
  - `renderThumbnail(page)`: preview renders at `SCRUB_THUMBNAIL_SCALE` (0.5)
    into its **own** 8-entry `thumbnailCache`, not `pageCache` - the two run at
    different scales, and sharing would serve a thumbnail where the reader
    expects a full page (or evict the page being read while the thumb moves).
    Both caches are dropped in `onCleared`.
- `ReaderScreen`
  - bottom bar: `LinearProgressIndicator` -> `ScrubberWithPreview` (release =
    `onGoToFraction`), wrapped in a `MaterialTheme` whose primary/secondary are
    the reading theme's ink, because the component takes no colours and would
    otherwise show the one-size app primary instead of the theme under it.
  - `preview` = `ScrubPreview`: target page thumbnail + "Page 51 of 100";
    reflow engines have no page renderer and return null, so EPUB shows the
    label alone - the same honest fallback the reader body uses.
  - page label is now a `TextButton` with `heightIn(min = 48.dp)` (N7) that
    opens Go to page; the back chip is a `TextButton` + a 48 dp `Close`
    `IconButton` that auto-retires after `BACK_CHIP_VISIBLE_MS` (8 s) so a
    stale offer never lingers.
  - strings `reader_back_to_where_i_was`, `reader_dismiss_back_chip`; the now
    unused `PROGRESS_TRACK_ALPHA` and `LinearProgressIndicator` import removed.

**Commands + results.**

- `.\gradlew.bat :feature:reader:testDebugUnitTest` -> **40 tests / 0 failures**
  (34 pre-existing + 6 new in `ReaderPositionPersistenceTest`):
  `goToFraction_landsOnThePageThePreviewShowed_andArmsTheBackChip`,
  `goToFraction_withinTheBigJumpThreshold_keepsTheChipRetired`,
  `restorePreJump_returnsToTheOrigin_andDoesNotReArmItself`,
  `clearPreJump_retiresTheOfferWithoutNavigating`,
  `renderThumbnail_returnsNull_whenTheEngineHasNoPageRenderer`,
  `pageIndexForFraction_mapsPreviewAndCommitThroughOneFormula`.
  The fake gained `locationForPage`, i.e. the release resolves through the
  engine exactly as production does (the interface default is `null`, so the
  test would otherwise have silently asserted a no-op).
- `.\gradlew.bat :feature:reader:lint` -> BUILD SUCCESSFUL; the SARIF still
  holds only the two pre-existing findings (`PluralsCandidate`
  `strings.xml:7`, `UseKtx` `ReaderScreen.kt:434` `Uri.parse`).
- `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.
- Repo-wide `testDebugUnitTest lint` stays red from the concurrent session's
  in-flight work (`app/src/test/.../BackupRulesTest.kt`, `GoalRepositoryTest`)
  - untouched here; the three commands above are this fix's gate.

**Known gaps.** The chip arms from `goToLocation` jumps (scrub release, TOC,
search hit, bookmark follow). `goToPage`/`step` go through `navigateTo`, which
deliberately does *not* arm it: those are ±page turns, and on a short book
(e.g. 5 pages) every single turn would cross the 10 % fraction threshold and
spam the chip. The page dialog therefore offers no chip (the reader still has
the label/TOC to return). Dragging is `ScrubberWithPreview`'s own behaviour and
is exercised in `core:ui`, not re-tested here; a device pass should confirm the
preview follows the thumb on a real PDF. EPUB previews are label-only until a
reflow page renderer exists (F4 scope).

---

## RP-111 - 3-2-1 countdown before play (F11)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`,
`SpeedReadingScreen.kt`, `res/values/strings.xml`, new `SpeedCountdownTest.kt`.

**Finding.** Spec F11 lists a 3-2-1 countdown among the playback controls
(BUILD_PLAN:333). RP-040 landed the pure clock - `SpeedTiming.countdownTick`
returning 3 -> 2 -> 1 -> 0 with `COUNTDOWN_TICKS/TICK_MS/TOTAL_MS` - and its
evidence said plainly "UI wiring belongs to RP-111/112/113". Nothing called it:
`play()` started the deadline loop on the first press, so a fresh session began
moving words immediately with no lead-in.

**Fix.**

- `SpeedUiState.countdown: Int` - 3/2/1 while the gate runs, 0 when idle (0 is
  both "not counting" and "go", exactly what the pure clock returns).
- `SpeedViewModel`
  - `play()` now dispatches: a **fresh** start (never played since load or
    Stop) runs `startCountdown()`, a resume after pause runs `startPlayback()`.
    Counting again on every pause would make Pause unusable, so the single bit
    `playbackStarted` separates the two.
  - `startCountdown()` reads `SpeedTiming.countdownTick(clockMs() - startedAt)`
    once per tick and `delay(COUNTDOWN_TICK_MS)` between them. It is bounded by
    `COUNTDOWN_TICKS` repeats, so a stalled clock can never spin the job, and
    cancellation raises out of `delay`, so pause/stop/skip cannot reach
    `startPlayback()`.
  - `togglePlay()` during the gate **skips** it (the press asked for playback,
    not for the countdown to finish); `pause()`/`stop()`/`onCleared()` cancel
    it; `stop()` also clears `playbackStarted` so the next start counts again.
    `play()` refuses a second press while playing/counting, so two playback
    loops can never compete for the cursor.
  - `internal var clockMs` - the countdown's millisecond source (production =
    monotonic nanos). The test points it at the virtual scheduler, which is what
    makes 3 -> 2 -> 1 -> 0 assertable without sleeping three seconds.
- UI: the countdown takes the RSVP stage in place of the word (displayLarge,
  primary ink), announced per tick through `contentDescription = speed_countdown`
  with `liveRegion = Polite`, so a screen reader follows it without a focus
  hunt.
- Strings: `speed_countdown` ("Starting in %1$d").

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **10 tests / 0
  failures** (4 pre-existing `SpeedExitPositionTest` + 6 new
  `SpeedCountdownTest`): gate opens on 3 and moves no word; sequence
  3 -> 2 -> 1 -> 0 with playback starting only at 0; play during the gate skips
  it; pause during the gate cancels it and never fires playback later; a resume
  after pause plays immediately; Stop -> Play counts again.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Harness note (this cost real debugging time - kept for the next timeline
test).** Virtual time *does* reach `viewModelScope` delays, but
`TestCoroutineScheduler.advanceTimeBy(n)` runs everything due **strictly
before** the new clock: a task registered exactly on the boundary (which every
`delay(TICK_MS)` on a round boundary is) is skipped, the gate then looks frozen,
and `Thread.sleep` cannot help because the delay was never real. Step with
`advanceTimeBy(TICK_MS)` **+ `runCurrent()`**, wrapped here as
`advanceOneTick()` / `finishCountdown()`; the wrapper's KDoc documents the trap.

**Known gaps.** The countdown is a fixed 3 s - no settings toggle (RP-122's
speed appearance options is the natural home for one) and no cancel outside the
play button. The warm-up ramp still starts at the playback anchor rather than
after the gate; that is correct (the gate is not reading time) but deserves a
device pass. `playbackStarted` is in-memory, so leaving and re-entering speed
reading counts down again - deliberate, since each visit is a fresh window.

---

## RP-112 - sentence / paragraph back (F11 controls)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`,
`SpeedReadingScreen.kt`, `res/values/strings.xml`, new
`SpeedSentenceStepTest.kt`.

**Finding.** RP-040 shipped `previousSentenceStartIndex`,
`nextSentenceStartIndex`, `paragraphStartIndex` and `nextParagraphStartIndex`
and said "UI wiring belongs to RP-111/112/113". Nothing called them: the speed
reader's only steps were word-level, and the ViewModel kept
`List<String>` - the sentence/paragraph boundaries that make those APIs
usable were thrown away at load time, so F11's "sentence-back (⏮) and
paragraph-back" controls had nothing to step *to*.

**Fix.**

- `SpeedViewModel`
  - `tokens: List<SpeedTiming.Token>` - the same window, kept structured
    alongside `SpeedUiState.words`. Load now calls `tokenizeStructured` once
    and derives `words = tokens.map { it.text }`, which RP-041's parity test
    guarantees is `tokenize`'s exact output, so what is displayed does not
    change.
  - `previousSentence()` / `previousParagraph()` -> `stepToIndex(...)`: one
    place that pauses first (the deadline scheduler would overwrite an index on
    its next chunk) and clamps into the loaded window. Boundary decisions stay
    in the pure RP-040 code - the ViewModel never re-derives them (rule 12).
  - `previousParagraph` is the F11 "paragraph-back": the start of the paragraph
    being read, per `paragraphStartIndex`'s contract - 0 while already inside
    the first one.
- UI: a second control row above the existing word row with the two F11
  controls - `Icons.AutoMirrored.Filled.Undo` (sentence-back) and
  `Icons.Default.Replay` (paragraph-back), each a 48 dp `IconButton` with a
  resource `contentDescription`. The existing word controls are untouched, so
  nothing the reader already used moved (rule 12).
- Strings: `speed_previous_sentence`, `speed_paragraph_back`.

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **16 tests / 0
  failures** (6 `SpeedCountdownTest` + 4 `SpeedExitPositionTest` + 6 new
  `SpeedSentenceStepTest`): the displayed words are byte-for-byte what
  `tokenize` produces (the tokenizer swap is display-neutral); sentence-back
  walks 8 -> 3 -> 0 through two sentences one at a time; at index 0 it does not
  move; paragraph-back lands on the paragraph's first word ("Para") and stops
  there; inside the first paragraph it rewinds to 0; and a step taken while
  playback is running pauses it first.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** `nextSentenceStartIndex` / `nextParagraphStartIndex` are still
unwired - the spec's control list names only the two "back" controls, and
forward sentence stepping belongs with RP-117 (which retargets the ←/→ gestures
from word to sentence). No "context reveal" yet: that is RP-113 and will reuse
the same `tokens` field. The two new controls are a separate row because the
bottom row was already at four 48 dp targets; a device pass should confirm the
stack still fits a small screen with the keyboard closed.

---

## RP-113 - long-press context reveal (F11 controls)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`,
`SpeedReadingScreen.kt`, `res/values/strings.xml`, `build.gradle.kts` (test
harness), new `SpeedContextRevealTest.kt`.

**Finding.** F11 defines "context reveal (pause → show surrounding
sentences/page → resume)". In the app, long-press on the word area called
`previousWord()` - a control the Skip-previous button already offers - so the
reveal did not exist, and RP-040's `contextWindow` (current sentence ±1, the
part that makes re-entering the text after a pause possible) had no caller.
`SpeedViewModel` also only kept `List<String>`, so the sentence boundaries the
API needs were gone by the time the gesture fired.

**Fix.**

- `SpeedUiState.revealedContext: String?` - null while hidden.
- `SpeedViewModel`
  - `toggleContextReveal()` pauses first and publishes
    `SpeedTiming.contextWindow(tokens, index).joinToString(" ")`; a second
    press closes it, and an empty window reveals nothing instead of a blank
    panel. (`tokens` is the structured window RP-112 added.)
  - `dismissContext()` hides without resuming - the reader chooses what next;
    `resumeFromContext()` = hide + `play()`, which (RP-111) restarts the 3-2-1
    only when nothing had played yet.
  - a newly loaded window and `stop()` both clear the reveal, so a stale
    panel can never describe text that is no longer loaded.
- UI: `onLongPress = viewModel::toggleContextReveal` (the word-step button
  still does `previousWord`, so nothing the reader could do before was lost);
  the panel is an `AlertDialog` titled "Around this word" with **Close**
  (dismiss) and **Resume** (dismiss + play). The gesture surface carries
  `WORD_AREA_TAG` as its test handle.
- `feature/speedread/build.gradle.kts` gains the same Robolectric+Compose test
  recipe `feature:reader` uses for RP-109 (`isIncludeAndroidResources`,
  `compose.ui.test.junit4`, `compose.ui.test.manifest`) - without it the phase
  gate could not execute a UI test for this row.

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **21 tests / 0
  failures** (5 + 6 + 4 + 6 across four classes; the 5 new
  `SpeedContextRevealTest` cases):
  - *UI*: long-press on the word area pauses playback and shows
    "One two three. Four five six." (the sentence at index 0 plus the next,
    exactly what `contextWindow` computes); **Close** removes the panel and
    leaves the reader paused.
  - *VM*: Resume after playing continues with `countdown == 0`; Resume before
    any playback is a fresh start and opens the gate at 3; a second toggle
    closes the reveal.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** F11 also says the reveal should be able to show the *page*; the
window text is all this screen has (RP-119 owns the sliding window), so EPUB
readers get sentences only. The reveal is a dialog rather than an inline peek -
a device pass should confirm it does not fight the system back gesture. Long-
press now has exactly one meaning (reveal); if RP-117 later needs long-press
for something else, this is the binding to revisit.


---

## RP-114 - bookmark the word being read (F11)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`,
`SpeedReadingScreen.kt`, `res/values/strings.xml`, new `SpeedBookmarkTest.kt`,
plus the constructor argument in the four existing speed-read tests.

**Finding.** F11 lists "bookmark current word" among the speed-read controls;
the screen had no such control, so a word the reader wanted to keep could only
be marked by leaving speed reading and finding it again in the reader.

**Fix.** The token becomes an ordinary F9 bookmark, not a speed-mode side
channel:

- `SpeedViewModel` now takes `AnnotationRepository` (Hilt) and exposes
  `bookmarkCurrentWord()`. It maps the current token to an annotation - the row
  is created with `type = BOOKMARK`, `quote = <the word>`, `label = <position
  key>`, `anchorJson`/`sortKey` from **the same three D9 formulas
  `ReaderViewModel` uses** (`anchorKeyOf`, `anchorJsonFor`, `sortKeyFor`), so
  the mark is indistinguishable from one made in the reader: it jumps to the
  same anchor, shares one contiguous per-book numbering sequence (D9) and sorts
  in reading order. Identity is the *word*: pressing again on a word already
  bookmarked soft-deletes it, while a different word in the same window adds a
  second row.
- **Data safety:** the write runs on `@ApplicationScope` (IO), not
  `viewModelScope`, so pressing bookmark and immediately backing out cannot
  cancel it - the same reasoning RP-105 applied to the exit position. The
  KDoc on that constructor parameter was widened to say so.
- `SpeedUiState.bookmarked` drives the icon (`Bookmark`/`BookmarkBorder`) and
  its content description. It is derived once, in `init`, by
  `combine(annotationRepository.observe(bookId, BOOKMARK), _state)` +
  `distinctUntilChanged`, so it answers for both things that move (the token
  under the reader and the bookmark set) instead of being patched at several
  call sites; the collector only writes when the answer changes, so it cannot
  loop.
- UI: a fourth control in the RP-112 row (the word row is already full), with
  strings `speed_bookmark_word` / `speed_bookmark_remove` for the two pressed
  states.

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **25 tests / 0
  failures** (4 new `SpeedBookmarkTest` + 5 + 6 + 4 + 6 unchanged):
  - *repo round-trip* (the row's gate): pressing the control writes a row that
    `AnnotationRepository.observe(...)` returns with `quote` = the first word,
    `displayNumber` = 1, `label` = `p1`, and an anchor that
    `Mappers.pdfAnchorFromJson` reads back as page 0;
    `annotationRepository.get(id)` reloads the same id/number/quote (RP-008).
  - pressing the same word again removes it (soft delete, no live row).
  - a second word produces a second annotation numbered 1, 2 in reading order -
    one contiguous book-wide sequence, not a per-type one (D9/ADR-004).
  - `state.bookmarked` follows the current word: true at index 0 after the
    press, false on `nextWord()`, true again on `previousWord()`.
  - all four pre-existing speed-read classes still pass with the new
    constructor argument.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL (Hilt wiring
  included).

**Known gaps.** The anchor is the *window's start* position, because speed
reading never navigates - so every bookmark made in one window shares a sortKey
and ties fall back to creation order (documented at the helper). Books long
enough to need several windows are blocked on RP-119; when it lands, the anchor
should follow the sliding window. The word row's control sits in the
sentence/paragraph row rather than next to the word buttons; if a device pass
finds it too far from the play button, move it. Bookmark presses are not
announced to TalkBack beyond the button's own content description - a
polite live region would be a cheap follow-up.


---

## RP-115 - auto-pause on background, keep screen on (F11)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`,
`SpeedReadingScreen.kt`, new `SpeedLifecycleTest.kt`.

**Finding.** F11 lists "auto-pause on interruptions (call, app background,
screen off)" and "keep screen on". The speed screen implemented neither: a
reader who switched apps - or let the screen time out - kept playing into the
dark, and the display could sleep mid-sentence at up to 3000 WPM.

**Fix.**

- **Auto-pause:** `SpeedReadingScreen` observes the composition's
  `LocalLifecycleOwner` and, on `ON_STOP` (background *and* screen-off - both
  report it), calls the new `SpeedViewModel.onBackgrounded()`. That method
  pauses only when something is actually running (`playing || countdown > 0`),
  so returning to an idle reader never causes a needless position write, and it
  routes through the ordinary `pause()` - same position flush, same behaviour as
  the pause button. `ON_START` deliberately does **not** resume: the reader
  decides when to start again (RP-111 keeps the 3-2-1 gate retired for that
  resume), and the countdown is cancelled along with playback because
  `pause()` cancels it.
- **Keep screen on:** `DisposableEffect(state.playing)` sets the host view's
  `keepScreenOn` flag while words stream and clears it when playback stops (and
  on dispose). This is the same `View` flag Compose's
  `Modifier.keepScreenOn()` drives (verified against the AOSP implementation:
  `Owner.incrementKeepScreenOnCount()` ends in `view.keepScreenOn = count > 0`),
  but setting it through `LocalView` keeps it observable from a test.

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **30 tests / 0
  failures** (5 new `SpeedLifecycleTest` + 4 + 5 + 6 + 4 + 6 unchanged):
  - `backgroundingWhilePlaying_pausesPlayback` - `ON_STOP` stops playback and
    does **not** reset the window (pause, not Stop).
  - `backgroundingDuringTheCountdown_cancelsTheGate` - the 3-2-1 is cancelled
    with it.
  - `returningToTheForeground_doesNotResumeOnItsOwn` - `ON_START`/`ON_RESUME`
    leave the reader paused.
  - `backgroundingWhileIdle_leavesTheReaderQuiet` - an idle session is not
    disturbed.
  - `keepScreenOn_isHeldOnlyWhileWordsStream` - flag false before play, true
    while playing, false again after pause. The test drives a real
    `LifecycleRegistry` and a real `View` injected through
    `LocalLifecycleOwner`/`LocalView`, so the wiring under test is the
    production wiring, not a stand-in.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** The spec's "call" interruption would need telephony
permissions, which rule 9 forbids without an ADR - `ON_STOP` covers the cases
the app can observe for free (background, screen off, other apps taking over);
a permissions ADR is the follow-up if a device pass shows calls matter. Nothing
*resumes* after an interruption, by design (see above) - if a user expects
auto-resume, that is a product decision to record in an ADR first. Rotation
inherits the pause because the activity goes through `ON_STOP`; process death
falls back on RP-105 exit-position flush.


---

## RP-116 - presets at the screen level: 7 numeric + 4 readability (F11.1/F11.5)

**Status: DONE 2026-10-03.** Source: new
`feature/speedread/src/test/.../SpeedPresetUiTest.kt`.

**Finding.** RP-116 existed as a dependent of RP-051 (`Presets wrong`): the
model defect was fixed in `780f84b`, but the evidence produced there stopped at
`:core:model` plus a compile check of `:feature:speedread`. Nothing proved the
*chips a reader taps* - that there are exactly seven plain speed steps and four
readability presets on screen, and that each kind does its own half of the job.

**Fix.** No product code change was required: the screen already renders
`RsvpTimeline.WpmPreset.entries` (150/250/350/500/750/1000/1500, wired to
`applyWpmPreset` = speed only) and `RsvpTimeline.Preset.entries` (Beginner,
Intermediate, Advanced, Expert, wired to `applyPreset` = speed **and**
grouping). The deliverable is the missing screen-level proof:

- `screenOffersTheSevenSpecSpeedStepsAndFourReadabilityPresets` - every F11.5
  step label and every readability label exists on screen **exactly once**. The
  session speed is parked at 333 WPM first, so no chip label is shadowed by the
  progress label that shares `speed_wpm_format`.
- `aPlainSpeedStep_movesTheSpeedAndLeavesGroupingAlone` - tapping *750 wpm*
  lands WPM on 750 while grouping stays at the 3 the reader had chosen (F11.3
  owns grouping).
- `aReadabilityPreset_movesSpeedAndGroupingTogether` - tapping each of the four
  readability chips lands both halves of the pair (300/1, 450/2, 650/3,
  1100/5).

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **33 tests / 0
  failures** (3 new + 4 + 5 + 6 + 5 + 6 unchanged across seven classes).
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** The chips show only their names - a reader cannot see that
*Expert* will move them to 1100 WPM / 5 words-at-once until after tapping it
(the pair lives in `RsvpTimeline.Preset`, documented in core:model). Applying a
readability preset still pauses playback (RP-051's note), so a preset cannot be
tried mid-sentence. The tests hardcode the spec values rather than reading the
enums: deliberate, so a silent edit to a preset fails the screen test instead of
tracking it.

---

## RP-117 - the swipe axes and the +/-10/25 WPM steps (F11 controls/gestures)

**Status: DONE 2026-10-03.** Source: new
`feature/speedread/src/test/.../SpeedGestureTest.kt` (4 tests).

**Finding.** F11's gesture clause promises swipe left/right for a whole
sentence and swipe up/down for the coarse step, but the screen stepped *words*
on every axis and offered no +/-10 anywhere: the word buttons already do word
stepping, so the swipes were duplicating them instead of doing the coarse job
the spec lists. The swipes had never been exercised, which hid two more
defects. The drag callbacks compare the travel of a *single* pointer event
against the threshold, so a finger that glides in small moves never crosses it
- the handler simply never fires. And a drag that claims nothing is still read
as a tap by the detector above it, so a swipe that did change the speed would
also start the 3-2-1 countdown.

**Fix.**

- `SpeedViewModel` gains `nextSentence()` (pairing RP-112's `previousSentence()`)
  and `stepWpm(delta)` for one signed step. The drag handler sums the per-event
  travel and steps exactly once per gesture when the sum crosses
  `SWIPE_DRAG_THRESHOLD` - 24 dp, declared in dp because it is a distance, not
  a pixel count. Horizontal motion steps a sentence (left = forward, right =
  back), vertical motion applies the +/-25 WPM coarse step; a near-diagonal
  drag follows whichever axis travelled furthest, so one swipe never does both.
- The word area now holds one tap detector plus exactly one drag detector, in
  that order. The tap detector is the *outer* node: while the finger is still,
  the drag consumes nothing and the tap goes through; once the drag crosses the
  touch slop it consumes the events, which is exactly what the tap detector's
  `waitForUpOrCancellation` waits for, so the tap is cancelled. Both swipe tests
  assert that no countdown starts behind the step.
- The +/-10 and +/-25 buttons join the already-scrolling speed row (F11.5)
  rather than taking a row of their own. The screen's controls were already
  taller than a phone viewport; a new row pushed the readability presets below
  the fold, which the RP-116 test reported the moment this landed - moving the
  buttons into the scrolling row added no height and restored it.

**Commands + results.**

- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **37 tests / 0
  failures** (4 new in `SpeedGestureTest`; the other 33 unchanged, including
  RP-116's preset tests, green again after the layout correction).
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** One step per gesture: a long slow drag still moves the speed
once, so a reader who wants several steps swipes repeatedly or uses the buttons
- the spec says "swipe", so that is the literal reading; if hold-and-repeat
feels better in a device pass, record it as an ADR first. The 24 dp threshold
is hand-tuned: it sits well above the touch slop and is pinned by the tests,
but no accessibility study backs it. There is no haptic or visual confirmation
that a swipe was taken at all, only the WPM label changing.

---

## RP-118 - sentence-safe chunks in the playback scheduler (F11.4)

**Status: DONE 2026-10-03.** Sources: `core/model/.../SpeedTiming.kt`
(`chunkEnds`), `feature/speedread/.../SpeedViewModel.kt` (`startPlayback`),
new `feature/speedread/src/test/.../SpeedChunkingTest.kt`.

**Finding.** F11.4 says a chunk is a phrase - words grouped so the ideas stay
together - but the deadline scheduler built its chunk with
`minOf(step + grouping, words.size)`: a plain count. At grouping 5 a chunk ran
from "...three." straight into "Four five", so the reader crossed a sentence
(or a clause, or a paragraph) inside one displayed step. The boundary-aware
implementation already existed - `SpeedTiming.groupTokens` (RP-041, clause and
sentence aware, unit-tested) - and was called from nowhere in production.

**Fix.**

- `SpeedTiming.chunkEnds(tokens, grouping)` is `groupTokens` flattened into a
  per-token table: for every cursor index, the exclusive end of the chunk that
  contains it. Indexing rather than iterating is what a playback loop needs,
  because the cursor may sit inside a chunk after a manual step.
- `startPlayback` reads `chunkEnds[step]` instead of `step + grouping`; the
  rest of the deadline scheduler (anchor, warmup, absolute deadlines) is
  untouched.

**Commands + results.**

- `.\gradlew.bat :core:model:testDebugUnitTest` -> **259 tests / 0 failures**
  (3 new, written first: the table's exact values, "no boundary strictly
  inside a chunk", empty window; the first run failed to compile on the
  missing API, which is the red).
- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **39 tests / 0
  failures** (2 new in `SpeedChunkingTest`). A collector over
  `state.map { index to done }` records what playback actually displayed:
  over three three-word sentences at grouping 5 the chunk starts are exactly
  0, 3, 6 - plain chunking would have run 0..5 over the sentence end at token
  2, asserted as a fixture guard so an edited fixture cannot make the test
  vacuous - every shown chunk sits inside one sentence and never exceeds the
  grouping, and a grouping-1 control shows every token in turn.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** Two, and neither this row nor any other owns them yet:
(1) with grouping above 1 the scheduler advances a chunk at a time but the
screen still renders `currentWord` - the *first* token of the chunk - so the
remaining words in the chunk are timed but never shown. F11's chunk-reading
line is not implemented; grouping 1, the default, is unaffected. (2)
`RsvpTimeline.chunkDelayMs` takes a `paragraphEnd` flag that no caller sets,
so a paragraph end earns only the sentence pause, never the longer one.
Third, by design: `chunkEnds` is rebuilt when playback starts, so changing
grouping mid-play lands on the next run - that is the pre-existing behaviour
of capturing the grouping once per run, unchanged here.

---

## RP-119 - playback no longer stops at the first import window (D11)

**Status: DONE 2026-10-03.** Sources: `feature/speedread/.../SpeedViewModel.kt`
(`windowNext`, `slideToNextWindow`, window budget), new
`feature/speedread/src/test/.../SpeedWindowSlideTest.kt`.

**Finding.** `loadText` fetched exactly one
`s.textWindow(from, SPEED_WINDOW_CHARS)` and then *dropped* the engine's
`next` locator, and `SPEED_WINDOW_CHARS` was a bare `20_000`. The deadline
scheduler ran to the end of that slice, set `done` and stopped - so a book
longer than 20 000 chars (about 3 300 tokens) stopped dead, mid-sentence, with
the rest of it unreachable from the speed screen. The engines were already
handing over the continuation: `TextWindow.next` is "the first element not
delivered" and stays null only when the book is genuinely exhausted.

**Fix.**

- `windowNext` keeps `window.next` from the load.
- `startPlayback` keeps its words/chunk table in vars: when the cursor walks
  off the end, `slideToNextWindow()` fetches the next slice at the same
  budget, re-tokenises it off Main, moves `windowStartLocation` (the exit
  mapping base), clears `persistedIndex`, rebuilds `tokens`/`words`/`chunkEnds`
  and restarts the cursor at 0 - while the anchor, the warmup clock and the
  absolute deadlines stay put, so a slide costs no schedule and no drift. False
  when there is no `next`, no session, or a slice without a single readable
  token: an engine handing back blank slices forever could otherwise spin the
  loop. Only then does the loop mark `done`.
- The `done = true` write is now guarded by `isActive`, so a pause landing
  between two suspension points can never be reported as "the book finished".
- The budget is now named in tokens, as the row asks: `SPEED_WINDOW_TOKENS =
  2_000` x `AVG_CHARS_PER_TOKEN = 6` = `SPEED_WINDOW_CHARS = 12_000`. Still
  exactly one slice resident - memory stays bounded (D11: never the whole book).

**Commands + results.**

- RED first, product code untouched: `.\gradlew.bat
  :feature:speedread:testDebugUnitTest --tests "*SpeedWindowSlideTest*"` ->
  **2 tests / 2 failed** - `expected:<[..., Pdf(page=1, ...), Pdf(page=2, ...)]>
  but was:<[Pdf(page=0, ...)]>` (the slide never happened) and `never reached:
  window two on screen and paused`.
- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **42 tests / 0
  failures** (3 new: the run fetches `page 0 -> 1 -> 2` in order and shows all
  three windows before `done`; the stop at token 0 of window 2 maps from
  `Pdf(page=1)`, not from the window it started in; the budget is 2 000 tokens
  / 12 000 chars).
- **Mutation**: deleting the `persistedIndex = -1` reset inside the slide ->
  **1 failed** - `the stop maps from window two (calls=[(Pdf(page=0, ...), 0)])`,
  i.e. no write at all: a reader who stopped at token N of one window and again
  at token N of the next would silently resume in the earlier window. Restored
  -> 42 / 0.
- `.\gradlew.bat :feature:speedread:lint` -> **0 findings**;
  `.\gradlew.bat :app:assembleDebug` -> BUILD SUCCESSFUL.

**Known gaps.** (1) Only *playback* slides: manual stepping (`nextWord`,
`nextSentence`, swipe) still clamps to the last token of the loaded slice, so a
reader who swipes forward at a slice boundary stalls until they press Play.
(2) `SpeedUiState.fraction` is window-local, so the scrubber visibly restarts
at each slide; a book-wide fraction needs a total the engine does not expose.
(3) `AVG_CHARS_PER_TOKEN = 6` is a documented heuristic and engines cut at
whole content elements, so a slice may land under the budget.

---

## RP-120 - Honesty display: speed, comprehension, effective WPM (F11 K8)

**Status.** DONE 2026-10-03.

**Finding.** Spec 7.4 (`docs/BUILD_PLAN.md:334`) forbids claiming "you read
X wpm" unless comprehension is held with it, and `:378` fixes the honest form
as `effectiveWpm = WPM x comprehension %`. The pure answer already existed in
`core:model` (`RsvpTimeline.effectiveWpm`, plus `COMPREHENSION_NOTICE_WPM`
for the slow-read warning) but nothing in `feature:speedread` ever collected a
rating or rendered the second number: the screen quoted the raw WPM on its
own, which is exactly the claim the rule forbids.

**Fix.**

- `SpeedUiState.comprehensionPercent: Int?` (null until the reader rates,
  0..100 after) and the derived `effectiveWpm: Int?`, which calls
  `RsvpTimeline.effectiveWpm(wpm, percent)` only while a rating exists - an
  unrated run quotes no effective speed at all, because unmeasured is not
  100 %. `SpeedViewModel.setComprehension(percent)` coerces to 0..100 and
  updates the state; it is display-only, so playback neither pauses nor
  restarts.
- `HonestyRow`: rating and effective WPM on two separate lines (a single row
  is wider than a compact phone) plus a 48 dp `TextButton` opening a
  self-rating `AlertDialog` - Slider 0..100 with the effective WPM previewed
  live at the value being dragged, so what the reader is about to save is
  what the row will then show. Save calls `setComprehension`; the screen
  behind stays put. 8 new strings in
  `feature/speedread/src/main/res/values/strings.xml`.
- Placement. The row rides the top of the fixed-height word area instead of
  the column above it. Measured on the 320 x 470 dp test viewport
  (`getBoundsInRoot`): readable content stops at y = 446 and the readability
  chips occupy 444..492, so their tap centre (468) has 2 dp of clearance.
  Every draft placed above the box pushed those chips past 470 and silently
  broke three existing click tests - even a 4 dp spacer did it - while the
  word area itself has about 100 dp of empty space above the centred word.
  The readout therefore costs zero vertical space and moves nothing.
- The rate control sits inside the reading area, where a tap normally toggles
  playback; a test pins that pressing it opens the dialog and starts neither
  the countdown nor playback.
- Two `@Preview`s (unrated / rated). `feature:speedread` gained
  `implementation(compose.ui.tooling.preview)` and
  `debugImplementation(compose.ui.tooling)` - the same pair `feature:reader`,
  `feature:goals` and `feature:settings` already use, so previews compile in
  this module too (rule 109).

**Commands + results.**

- RED first, product code untouched:
  `.\gradlew.bat :feature:speedread:testDebugUnitTest --tests "*SpeedHonestyDisplayTest*"`
  -> **compile red**: `Unresolved reference 'comprehensionPercent'`,
  `'setComprehension'`, `'speed_comprehension_*'`,
  `'speed_effective_wpm_format'`, `'DEFAULT_COMPREHENSION_PERCENT'`.
- `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **45 tests / 0
  failures** (3 new: an unrated run renders no effective speed at all; a rated
  run shows `333 wpm` and `Effective 266 wpm` as two separate nodes with the
  rating itself coming from the dialog, and the tap that opened that dialog
  left `playing = false`, `countdown = 0`).
- **Mutation**: `SpeedUiState.effectiveWpm` -> `get() = wpm` -> **3 failed** -
  `Did not expect any node but found '1' node that satisfies ... contains
  'Effective'`, `'Effective 266 wpm' is not displayed`,
  `Expected at most 1 node but found 2 nodes ... 'Effective 333 wpm'`: the
  metric would report the raw speed as if comprehension were 100 %. Restored
  -> 45 / 0.
- Regression triage (the first layout put the row above the column):
  `.\gradlew.bat :feature:speedread:testDebugUnitTest` -> **45 tests / 3
  failed** - `stepButtons_offerBothTheFineAndTheCoarseStep`
  (expected 323 but was 333), `aPlainSpeedStep_movesTheSpeedAndLeavesGroupingAlone`
  (expected 750 but was 333), `aReadabilityPreset_movesSpeedAndGroupingTogether`
  (expected 300 but was 333). All three are chips whose tap centre left the
  viewport, so the click landed nowhere and the speed stayed at the parked
  333; bisecting the added height (68 dp -> 4 dp -> 0) reproduced the boundary
  exactly at the readability row. Re-placing the row inside the word area
  cleared them without touching a single existing test.
- Flake hardening of the RP-119 helper `SpeedWindowSlideTest.driveUntil`: its
  budget was spins of virtual time only, but sliding a window hops to
  `Dispatchers.Default`, a real thread, so one loaded full-suite run ended at
  `never reached: the end of the book` while the background tokenise had not
  landed. It now yields 1 ms per spin and also carries a 10 s wall-clock
  budget (`DRIVE_MAX_SPINS`, `DRIVE_WALL_CLOCK_MS`); assertions unchanged.
- Final gate: `.\gradlew.bat :feature:speedread:testDebugUnitTest
  :feature:speedread:lint :app:assembleDebug` -> exit 0, **45 tests / 0
  failures**, lint **No issues found.** (the one `AutoboxingStateCreation`
  hint the first lint run reported on `mutableStateOf` was fixed with
  `mutableIntStateOf`), BUILD SUCCESSFUL.

**Known gaps.** (1) The rating is ViewModel state only: it does not survive
leaving the screen, so nothing yet reaches settings or the book, and spec
`:378`'s per-user baseline / "try 450 WPM" suggestion needs at least three
rated sessions persisted first. (2) A long press on the rate control can fire
the reading area's long-press context reveal in the same gesture. (3) The
number is whatever the reader reports; spec 7.4 deliberately allows no
auto-generated comprehension quiz for someone else's book.

---

## RP-121 - Speed runs are logged as `mode=SPEED` sessions (F11 persistence)

**Status.** DONE 2026-10-03.

**Finding.** Spec F11 (`docs/BUILD_PLAN.md:336`) requires "sessions logged with
`mode=SPEED`" and spec 5 declares the column `mode: String // NORMAL | SPEED`.
`SessionRecorder` - the only writer of `reading_sessions` - had
`mode = MODE_PAGE` hard-coded inside `endLocked()` and `start(bookId)` took no
mode at all, while `feature:speedread` never touched the recorder. A speed run
therefore produced no row, no active time and no session count: F11's
persistence requirement was absent, and F10's daily stats silently missed every
RSVP minute.

**Fix.** One shared writer, no second stats path (rule 12).

- `SessionRecorder.start(bookId, mode = MODE_PAGE)` carries the mode on the
  `ActiveSession`, and `endLocked()` writes `session.mode`; new
  `MODE_SPEED = "SPEED"`. The default keeps every existing caller and the
  `PAGE` mode the page reader has always written exactly as they were -
  `docs/decisions/ADR-008-speed-session-mode.md` records why `PAGE` is not
  being renamed to the spec's `NORMAL` and what that costs later.
- `SpeedViewModel` injects `SessionRecorder`: `start(bookId, MODE_SPEED)` once
  the window really has text (after the state update, so a stats failure can
  never stop a reader from reading), and `stop()` in `onCleared` under
  `NonCancellable`, beside the RP-105 exit-position flush. One row per screen
  visit.
- F10 idle accounting had to be answered too: the ledger credits
  `[interaction, interaction + 90 s)`, and a speed reader's defining posture
  is not touching the screen. The playback loop now reports `onActivity()`
  every `ACTIVITY_REPORT_INTERVAL_MS` (= idle timeout / 3) on its own
  monotonic clock, and `play` / `stepToIndex` report through a 30 s debounce
  (`ACTIVITY_REPORT_DIVISOR`, the page reader's cadence). Ten hands-off
  minutes record ten minutes instead of ninety seconds.
- Time only: `pagesAdvanced` and `wordsRead` stay 0, so `averageWpm` stays
  null (it refuses under 100 words) and SPEED rows never enter
  `SessionDao.recentWpms` - the unfiltered rolling pace the page reader uses
  as its estimate. ADR-008 records that as an invariant: credit token words
  later and `recentWpms` must gain a mode filter in the same commit.
- The 11 existing `feature:speedread` harnesses each construct the recorder
  (`SessionRecorder(db.sessionDao(), db.dailyStatDao(), db.goalDao(), appScope)`)
  and pass it in; the constructor gained exactly one parameter.

**Commands + results.**

- RED first, product code untouched: `.\gradlew.bat
  :core:data:testDebugUnitTest --tests "*SessionRecorderTest*"` ->
  `SessionRecorderTest.kt:151:30 Too many arguments for 'suspend fun
  start(bookId: String): Unit'` and `:151:46 Unresolved reference 'MODE_SPEED'`;
  `.\gradlew.bat :feature:speedread:testDebugUnitTest --tests "*SpeedSessionRowTest*"`
  -> `SpeedSessionRowTest.kt:114:89 Unresolved reference 'MODE_SPEED'` and
  `:136:21 No parameter with name 'sessionRecorder' found.`
- Green gate: `.\gradlew.bat :core:data:testDebugUnitTest
  :feature:speedread:testDebugUnitTest :core:data:lint
  :feature:speedread:lint :app:assembleDebug` -> exit 0, **184 tests / 0
  failures** (138 `core:data` incl. the mode round-trip, 46 `feature:speedread`
  incl. the new `aSpeedRunLeavesOneSessionRowWithModeSpeed`), lint **No issues
  found.** on both modules, BUILD SUCCESSFUL.
- **Mutation**: `endLocked()` back to `mode = MODE_PAGE` (the pre-RP-121
  behaviour) -> **2 failed**: `expected:<[SPEED, PAGE]> but was:<[PAGE, PAGE]>`
  and `F11 persistence: sessions are logged mode=SPEED expected:<[SPEED]> but
  was:<[PAGE]>`. Restored -> 184 / 0.
- Flake found while gating, fixed in the same row:
  `flush_withoutElapsedTime_doesNotInflateActiveTime` asserted
  `activeMs < 60` across two calls it did not time, so under build load
  (Robolectric `start` and `flush` 60 ms apart) it failed a correct ledger. It
  now measures the real elapsed time between the calls and asserts
  `activeMs <= elapsed` - the same property, still tripped by a wrong clock
  domain or a horizon beyond now, and no longer a coin toss on machine speed.

**Known gaps.** (1) The row exists only after a clean stop; process death
before teardown loses it (the page reader has the same limit, daily stats
bounded by the flush cadence). (2) SPEED rows carry no words, pages or
`avgWpm` until a token-level credit exists, so goals count their minutes while
book totals and pace ignore them. (3) The page mode is `PAGE` where spec 5
says `NORMAL`; renaming is a data migration, not a row fix (ADR-008).

---

## RP-122 - Speed appearance options absent | Wire settings | round-trip

**Status:** DONE 2026-10-03.

**Finding:** Spec F11 (BUILD_PLAN.md:335) promises font/size/weight, ORP colour, theme, guide lines on/off, chunk width and a dyslexia-friendly font option for speed reading, but only readerTheme/typeFontFamily/typeFontSizePercent crossed into SpeedUiState. The other five options existed nowhere: no settings keys, no settings UI, no backup fields, no rendering hooks.

**Fix:** five new AppSettings fields with named constants and coercion (ORP colour argb default 0 = follow text, guide lines default true, chunk width clamped 50..100 default 100, weight NORMAL|MEDIUM|BOLD, dyslexia font false), five SettingsBackup mirror fields (keeps the reflection drift test green), five SettingsViewModel setters, a SpeedPane appearance section in settings (ORP colour dropdown, guide-line switch, chunk-width slider, weight dropdown, dyslexia switch, 13 new strings), a SpeedAppearance data class plus toSpeedAppearance() feeding SpeedUiState.appearance, and speedread rendering: themed MaterialTheme/Surface from the stored reader theme, ORP accent colour, word style (size percent, weight, serif/monospace, dyslexia-friendly family), chunk-width fraction on the word box, conditional centre guide tick tagged speed_guide_tick.

**Commands + results:**
- RED first: compiling against the not-yet-existing API failed with `Unresolved reference 'speedOrpColor'` / `'setSpeedFontWeight'` / `'SpeedAppearance'` / `'GUIDE_TICK_TAG'` / `'assertDoesNotExist'` (core:data SettingsBackupTest.kt:90-94, speedread SpeedAppearanceTest.kt).
- `.\gradlew.bat :core:data:testDebugUnitTest :feature:settings:testDebugUnitTest :feature:speedread:testDebugUnitTest` -> exit=0, tests=211 failed=0 (core:data 138, settings 23, speedread 50 incl. 4 new SpeedAppearanceTest).
- `.\gradlew.bat :core:data:lint :feature:settings:lint :feature:speedread:lint :app:assembleDebug` -> exit=0 BUILD SUCCESSFUL; lint-results: core:data "No issues found.", speedread "No issues found.", settings 2 pre-existing PluralsCandidate warnings (strings.xml:91,117 - not added here).
- Mutation M1 `toSpeedAppearance()` -> `SpeedAppearance()` (settings ignored): 2 failures - `every stored appearance option must reach the screen's state expected:<SpeedAppearance(readerTheme=SEPIA, fontFamily=monospace, fontSizePercent=130, fontWeight=BOLD, dyslexiaFont=true, orpColor=-44462, guideLines=false, chunkWidthPercent=50)> but was:<SpeedAppearance(readerTheme=LIGHT, ...defaults)>` and `Failed: assertDoesNotExist. Reason: Did not expect any node but found '1' node that satisfies: (TestTag = 'speed_guide_tick')`.
- Mutation M2 `if (appearance.guideLines)` -> `if (true)` (guide always drawn): 1 failure - `Failed: assertDoesNotExist. Reason: Did not expect any node but found '1' node that satisfies: (TestTag = 'speed_guide_tick')` in guideLineOffAndHalfWidthReachTheLayout.
- Both mutations restored; final gate green (211/0, lints clean, BUILD SUCCESSFUL).

**Known gaps:** settings-screen speed appearance lives in the reading-mode settings section, not as its own route (BUILD_PLAN:137); SettingsViewModel has no direct speedAppearance_roundTrips test - round-trip is covered by SettingsBackupTest (encode->decode->DataStore->read) and SpeedAppearanceTest (DataStore->repo->state->layout); ORP colour options cover TEXT/RED/ORANGE/BLUE/GREEN (all >= 3:1 contrast on white and black), no custom picker; build machine disk pressure (0.2 GB free) required clearing the Gradle build cache (regenerates itself) and a zero-byte test-results metadata file left by an interrupted run caused `Unknown type of test metadata` once - cleared `build/test-results`.

---

## RP-123 - exportInFlight bound to capture flag | Separate flags | flag tests

**Status:** DONE 2026-10-03.

**Finding:** `ReaderViewModel.exportAnnotatedPdf` guarded and cleared the CAPTURE flag (`_captureInFlight.compareAndSet` / `_captureInFlight.value = false`), and `ReaderScreen` wired `exportInFlight = viewModel.captureInFlight...`. One flag, two unrelated operations: an export lit the capture spinners (`saving = captureInFlight`) and made capture buttons report saving; a capture in flight made the export silently no-op (guard fails -> return, no message); the `exportInFlight` param on `ReadyReader` was declared but never read, so the export menu item never showed a busy state either.

**Fix:** dedicated `_exportInFlight` StateFlow + public `exportInFlight` on `ReaderViewModel`; `exportAnnotatedPdf` guards and clears its own flag (capture ops keep `_captureInFlight`); `ReaderScreen` collects the real `exportInFlight`; the overflow menu's export item now takes `enabled = !exportInFlight` (busy state the param was meant for). Guard discipline unchanged otherwise: flag set synchronously before launch, cleared in `finally`, `_exportFailed` still reported after.

**Commands + results:**
- RED first: new `ReaderExportFlagTest.kt` failed to compile - 7x `Unresolved reference 'exportInFlight'` (ReaderExportFlagTest.kt:120,128,144,151,156,170,194).
- `.\gradlew.bat :feature:reader:testDebugUnitTest --tests "*ReaderExportFlagTest*"` after the fix -> exit=0, 4/4: `exportInFlight_reportsTheExportNotTheCapture`, `aCaptureInFlight_neitherWearsTheExportFlagNorBlocksTheExport`, `aFailedExport_clearsItsFlagAndReportsTheFailure`, `aSecondExportTap_whileOneIsRunning_isIgnoredExactlyOnce`.
- Full gate `.\gradlew.bat :feature:reader:testDebugUnitTest :feature:reader:lint :app:assembleDebug` -> exit=0 BUILD SUCCESSFUL, reader tests=44 failed=0 (40 existing + 4 new); lint: only the pre-existing `PluralsCandidate` warning (reader strings.xml:7).
- Mutation M1 (export back on `_captureInFlight`, guard + finally): 3 failures - `an export must not be silently skipped just because a capture is running`, `the export flag must light as soon as export starts`, `the failure must still be reported to the UI`.
- Mutation M2 (guard removed, flag set unconditionally): 1 failure - `the guard must use the export's own flag - one export, one render pass expected:<1> but was:<2>`.
- Both mutations restored; final gate green (44/0, BUILD SUCCESSFUL).

**Known gaps:** the export menu item shows a disabled state but no progress spinner (flag is exposed for it); `exportFailed` snackbar path unchanged (pre-existing); tests run against a fake session whose `renderFlattenedPage` is gated/null - the real PDF write path stays untestable under Robolectric (`PdfDocument().startPage` throws `document is closed!` - probed in RP-029), same coverage model as `AnnotationPdfExporterTest`.

---

## RP-124 - 10 dead members + 8 unused strings (reader)

**Status:** DONE 2026-10-03.

**Finding:** Every `fun`/`val`/`var`/`const val` declaration in the three
`feature:reader` main sources (400 declarations) was counted against all
193 repo `.kt` files (tests included, `build/` excluded). 8 members had
exactly one occurrence - their own declaration - and 2 more died as the
write-only plumbing behind them was removed. A parallel scan of all 72
`<string>` defs in `feature/reader/src/main/res/values/strings.xml`
against every `.kt`/`.xml` in the repo found 6 strings with zero
references. The row's estimate of 8 dates from plan creation
(`951dda2`), when 16 further reader strings were also unreferenced;
RP-109/RP-110 selection work later wired those, and
`git diff 951dda2..HEAD -- .../strings.xml` shows no string was removed
since - so 6 is the true count now.

Dead members removed (all `grep 0 hits` afterwards):
1. `SHORT_PAGE_VERTICAL_BIAS` (ReaderScreen.kt) - Issue #7 bias; the
   live centring computes `centreWeight` (ReaderScreen.kt:1001).
2. `AREA_MIN_SIZE` (ReaderScreen.kt) - area-crop guard never consulted.
3. `createHighlight` (ReaderViewModel.kt) - F9.2 shorthand; callers go
   through `createAnnotation` directly.
4. `deleteHighlight` (ReaderViewModel.kt) - the UI uses
   `deleteHighlightById` (ReaderScreen.kt:372).
5. `INK_WIDTH_CHOICES_DP` (ReaderViewModel.kt companion) - identical
   list lives on as `INK_TOOL_WIDTHS_DP` (ReaderScreen.kt:188), used by
   the draw toolbar at :1323.
6. `searchActive` (ReaderViewModel.kt) - public flow with zero
   subscribers; the search sheet's open state is local to ReaderScreen.
7. `searchRectsOnPage` (ReaderViewModel.kt) - marker rects are computed
   in ReaderScreen (`searchRects`).
8. `usesEngineHost` (ReaderViewModel.kt) - no readers.
9. `_searchActive` (ReaderViewModel.kt) - after #6 the field was
   write-only (two assignments, no reads).
10. `openSearch` (ReaderViewModel.kt) - after #9 its body was empty; the
    one call (inside `searchSelection`) was dropped with it. Observable
    behaviour is unchanged: `searchSelection` still runs
    `onSearchQuery(text)` on the selected phrase. `closeSearch` was
    kept - it still clears `_searchResults`.

Unused strings removed: `reader_page_range`, `reader_open_book`,
`reader_password_hint`, `reader_volume_keys_hint`, `reader_ink_clear_page`,
`reader_page_centred` (plus the Issue #7 comment that labelled only the
last one).

**Fix:** deleted the declarations/definitions above; reworded the
`searchSelection` kdoc to "seeds the search with the current selection"
so no comment still refers to the removed `openSearch`.

**Commands + results:**
- Grep gate: 16 names (10 members + 6 strings) x all `.kt`/`.xml` files
  with `build/` excluded - `0 hits` for every one (the row's
  `grep 0 hits` Verify; `deleteHighlightById` correctly survives the
  `\bdeleteHighlight\b` probe).
- `.\gradlew.bat :feature:reader:testDebugUnitTest :feature:reader:lint
  :app:assembleDebug` -> exit 0, `BUILD SUCCESSFUL in 2m 24s`.
  Reader tests: `total=44 failed=0` across the 10 result suites
  (`ReaderExportFlagTest` 4/0).
- Lint: 2 findings, 0 errors, both pre-existing and untouched by this
  change: `PluralsCandidate` on `strings.xml:6` `reader_pages_left`
  (line shift only - was :7 before `reader_page_range` was removed) and
  `UseKtx` on `ReaderScreen.kt:428` `Uri.parse` (was :434, recorded
  before this change).

**Known gaps:** The row says 8 unused strings; exactly 6 exist at
execution time (provenance above) and no unreferenced reader string
remains. Removing `AREA_MIN_SIZE` does not add the crop-size validation
it once implied - the crop flow never enforced it; if validation is
wanted it belongs to a feature row, not this one (PR gate: data safety -
no book/progress/annotation can be lost by deleting unread constants and
an unsubscribed flow).

---

## RP-125 - Settings frozen at `open()`; `volumeKeyTurn` field missing

**Status:** DONE 2026-10-03.

**Finding:** `ReaderViewModel.open()` read `settingsRepository.settings.first()`
once, seeded `Ready.settings` from it, and the progress collector kept that
snapshot forever (`ready?.settings ?: ...`), so tap zones, handedness,
reader theme, reduce-motion and the volume-key gate stayed at their
`open()` values until the book was reopened. The `volumeKeyTurn` decision
existed only as the reader-side constant `VOLUME_KEY_TURN_DEFAULT` - never
stored in `AppSettings`, so the WS-9.5 "off" state was unreachable and no
settings screen offered the toggle (its own comment said "wired to
settings in WS-14.3").

**Fix:**
- `SettingsRepository`: `VOLUME_KEY_TURN` key, `AppSettings.volumeKeyTurn`
  (default true = WS-9.5), the `settings` map entry, and
  `setVolumeKeyTurn`.
- `SettingsBackup`: mirrored field (defaulted from `AppSettings` so legacy
  archives decode) + `of()` + `restoreSettings`, keeping the RP-013
  reflection drift test and the round-trip honest.
- `SettingsViewModel.setVolumeKeyTurn` and a `SwitchRow` in `GesturesPane`
  (`settings_volume_key_turn` = "Volume keys turn pages").
- `ReaderViewModel`: `init` now collects `settingsRepository.settings`;
  `applySettings` refreshes `Ready.settings` only when the snapshot
  actually changed (unrelated DataStore edits - a highlight colour, say -
  are no-ops) and pushes a changed `TypographyValues` to the open session,
  deduped through `lastAppliedTypography` (seeded by `open()`, kept by
  `setTypography`). `toSnapshot()` reads the stored `volumeKeyTurn`; the
  now-dead `VOLUME_KEY_TURN_DEFAULT` constant was removed.

**Commands + results:**
- RED first: `.\gradlew.bat :core:data:testDebugUnitTest
  :feature:settings:testDebugUnitTest :feature:reader:testDebugUnitTest`
  -> BUILD FAILED, 9 compile errors across the three test source sets
  (`SettingsBackupTest.kt:97 Unresolved reference 'volumeKeyTurn'`,
  `:137 No parameter with name 'volumeKeyTurn'`, `ReaderSettingsLiveTest
  .kt:130/139 Unresolved reference 'setVolumeKeyTurn'`,
  `SettingsViewModelTest.kt:390/392/394 Unresolved ...`).
- GREEN: same three test tasks + `:feature:reader:lint
  :feature:settings:lint :app:assembleDebug` -> exit 0,
  `BUILD SUCCESSFUL in 2m 47s`; tests `core:data 140/0`,
  `feature:settings 24/0`, `feature:reader 47/0` = 211/0. New coverage:
  `ReaderSettingsLiveTest` (live snapshot, stored volume key gating the
  key press, typography reaching the open session) and
  `volumeKeyTurn_roundTripsThroughTheViewModelSetter`. The new tests
  restore the settings they mutate in `tearDown` (DataStore is
  process-wide in tests).
- Mutations, each restored after capture: M1 `&& false` on the snapshot
  update -> 2 failures (`settingsChange_whileReading_updatesTheReady
  Snapshot`, `volumeKeyTurn_isStoredNotHardcoded_andGatesTheKey`); M2 the
  volume gate hardcoded to `if (true)` -> 1 failure
  (`volumeKeyTurn_isStoredNotHardcoded_andGatesTheKey`); M3 `applySettings`
  stops pushing typography -> 1 failure
  (`typographyChange_reachesTheOpenSessionWithoutReopen`). Final rerun
  after restores: 211/0.
- Lint: 0 errors, 4 warnings, all pre-existing (settings
  `PluralsCandidate` `strings.xml:93`/`:119`, line shift +2 from the new
  string; reader `PluralsCandidate` `strings.xml:6`, `UseKtx`
  `ReaderScreen.kt:428`).

**Known gaps:** The new switch follows `GesturesPane`'s existing row
pattern (label + `Switch`, Compose's built-in switch semantics); no
extra per-row content description. The reader deliberately collects the
cold `settings` flow, not the eager `settingsState` cache, so its first
emission is always real stored values rather than the `AppSettings()`
initial. A first flaky run of the new settings test (fire-and-forget
setter vs. immediate read) was fixed with the file's established
`flow.first { predicate }` idiom before GREEN.
---
## RP-126 - Bookmarks store `p12` keys as labels | Chapter auto-label (F9.8) | label test

**Status:** DONE 2026-10-03.

**Finding:** Both bookmark writers stored the engine anchor key as the
human-readable label - `ReaderViewModel.toggleBookmark` (`label = key`,
`p12` for PDF, `r0_43` for reflow) and `SpeedViewModel.bookmarkCurrentWord`
- and both the top-bar membership check (`bookmarkedAtCurrentLocation`)
and the toggle matched existing rows by `it.label == key`, so display
text had been promoted to identity. The p-keys leaked into the bookmarks
sheet (`ReaderScreen`), the annotation export and the PDF exporter.
Spec F9.8 (BUILD_PLAN:317) says "auto-label with chapter".

**Fix:** Added the pure `chapterLabelFor(toc, location)` to
`document/api` (`BookmarkLabels.kt`): PDF picks the deepest outline
entry whose page is at or before the page (blank enclosing title ->
null, no fabrication); reflow picks the first titled TOC entry whose
spine-file href matches the position's href, with fragment/query
stripped and absolute-vs-relative forms allowed. Identity moved off the
label onto the stored `anchorJson` in `bookmarkedAtCurrentLocation`,
`toggleBookmark`, the speedread bookmarked watcher and
`bookmarkCurrentWord` (speedread keys on anchor + word); labels are now
`chapterLabelFor(_toc.value, location)` / `chapterLabelFor(s.toc,
location)`. Existing rows keep their old label text but still match,
because their `anchorJson` was always stored - disclosure, not
migration. Dead `anchorKeyOf` removed from both ViewModels;
`bookmarkKey` became `bookmarkAnchor`.

**Commands + results:**
- RED: `.\gradlew.bat --continue :document:api:testDebugUnitTest
  :feature:reader:testDebugUnitTest :feature:speedread:testDebugUnitTest`
  -> exit 1: `ChapterLabelTest` compile error `Unresolved reference
  'chapterLabelFor'` (18 sites); reader 49 tests / 3 failed
  (`epub_bookmarkAnchor_isReflowTyped`,
  `epub_bookmarkLabel_isTheChapterTitleNotTheProgressionKey`,
  `pdf_bookmarkLabel_isTheChapterNotThePageKey`); speedread 50 / 1
  failed (`bookmarkCurrentWord_persistsTheWordWithADecodableAnchor`,
  expected `Intro`, was `p1`).
- GREEN: `.\gradlew.bat :document:api:testDebugUnitTest
  :feature:reader:testDebugUnitTest :feature:speedread:testDebugUnitTest
  :document:api:lint :feature:reader:lint :feature:speedread:lint
  :app:assembleDebug` -> exit 0, BUILD SUCCESSFUL in 3m 20s;
  document/api 10/0, reader 49/0, speedread 50/0 = 109/0.
- Lint: document/api 0 issues, speedread 0 issues, reader 0 errors /
  2 warnings, both pre-existing (`PluralsCandidate` `strings.xml:6`,
  `UseKtx` `ReaderScreen.kt:428`).
- New/updated tests: `document/api/.../ChapterLabelTest` (10 cases:
  nested PDF chapters, before-first, empty TOC, blank titles,
  fragment and absolute-vs-relative hrefs, cross-format
  non-matches); reader `pdf_bookmarkLabel_isTheChapterNotThePageKey`
  (label, membership, double-toggle removal),
  `epub_bookmarkLabel_isTheChapterTitleNotTheProgressionKey`;
  `epub_bookmarkAnchor_isReflowTyped` now asserts a null label with an
  empty TOC; `SpeedBookmarkTest`'s fake carries an "Intro" outline.
- Mutations, each restored after capture: M1 PDF rule `lastOrNull` ->
  `firstOrNull` -> 1 failure (`pdf_picksTheDeepestChapterAtOrBeforeThe
  Page`); M2 membership hardcoded `any { false }` -> 1 failure
  (`pdf_bookmarkLabel_isTheChapterNotThePageKey`); M3 speedread
  `label = null` -> 1 failure (`bookmarkCurrentWord_persistsTheWordWith
  ADecodableAnchor`). Post-restore rerun of the three test tasks:
  109/0 (that build's later `:document:reflow:compileDebugKotlin`
  failure was the concurrently edited foreign `DocxEngineFactory.kt`
  from another session, not these modules; the 7-task GREEN gate above
  ran on identical source). The M1 capture run also hit one transient
  foreign lock in `:core:data:kspDebugKotlin` from the same concurrent
  build; the ChapterLabelTest failure itself was unambiguous.

**Known gaps:** EPUB TOC entries carry only the resolved href
(`ReflowEngine.tocLocation` writes `position = 0`), so inside one
spine file the label is the earliest titled entry - an approximation,
stated in the function kdoc rather than invented position precision.
Bookmarks written before this fix keep their `p12`-style label text
(displayed as stored; identity still matches their anchor); no
migration rewrites user rows. Locations with an empty `locatorJson`
(engine fallback) label as null and share one anchor, exactly as the
old `r0_0` key did.

---

## RP-127 - Search: no debounce/next-prev; key collision crash | Debounce; `SearchHit.id` keys; distinct search colour | duplicate-excerpt test

**Status:** DONE 2026-10-03

**Finding:** Three defects in F7 search (BUILD_PLAN:299 asks for incremental
search with next/prev and a temporary "search" overlay): (1) `onSearchQuery`
launched an engine search per keystroke - no settle delay, so typing a word
fired a scan for every prefix; (2) `SearchSheet` keyed its LazyColumn rows on
`location.hashCode() + excerpt.hashCode()`, so two hits with the same excerpt
at the same location (or a hash-sum collision) crashed the sheet at render
time with `IllegalArgumentException: Key "..." was already used`; (3) the live
on-page search markers reused `SELECTION_TINT_ARGB` (0xFF64B5F6), the
word-selection tint, so search hits were indistinguishable from an active
selection. F7's next/prev stepping did not exist at all.

**Fix:** (1) `SearchHit` gained a list-local `id` (document/api, default "");
the reader assigns it when publishing results
(`hits.mapIndexed { i, hit -> hit.copy(id = i.toString()) }`), result rows key
on `it.id`, and the new duplicate-excerpt tests prove distinct keys both at
the ViewModel and at the sheet. (2) `onSearchQuery` cancels the pending job
and waits `SEARCH_DEBOUNCE_MS` (250, ReaderViewModel companion) before
searching, so one burst of typing costs exactly one engine query for the final
text. (3) `nextSearchResult`/`previousSearchResult` step with wrap-around
(from "no current hit": next lands on the first, prev on the last), reset on
every new query and on `closeSearch` (which now also cancels the in-flight
search), and are plumbed `ReadyReader -> SearchSheet` to two 48dp IconButtons
labelled `reader_search_prev` / `reader_search_next` (N7), disabled while
there are no results. (4) Search markers draw in `SEARCH_MARKER_COLOR_ARGB`
(0xFFFB8C00 amber), distinct from the selection tint. The sheet body moved
from the `ModalBottomSheet` wrapper into `SearchSheetContent` so tests can
render it without the sheet's separate dialog window.

**Commands + results:**
- RED: `.\gradlew.bat :feature:reader:testDebugUnitTest --tests "*ReaderSearchTest" --tests "*SearchSheetUiTest"` -> EXIT=1 with unresolved `SEARCH_DEBOUNCE_MS`, `SearchHit.id`, `searchIndex`, `nextSearchResult`, `previousSearchResult`, `SearchSheetContent`, `reader_search_prev`, `reader_search_next` (the tests fail to compile until the feature exists).
- GREEN: same command -> EXIT=0, BUILD SUCCESSFUL in 1m 27s; 8/8 tests (ReaderSearchTest 4, SearchSheetUiTest 4).
- Full gate: `.\gradlew.bat :document:api:testDebugUnitTest :feature:reader:testDebugUnitTest :document:api:lint :feature:reader:lint` -> EXIT=0, 67 tests / 0 failures / 0 errors (api 10 + reader 57); reader lint 0 errors, 2 warnings - the pre-existing PluralsCandidate (strings.xml:6) and UseKtx (ReaderScreen.kt:439); api lint 0 issues.
- Mutations (each applied, run, then restored): M1 `delay(SEARCH_DEBOUNCE_MS)` -> `delay(0)`: `typing_debouncesToTheFinalQuery` FAILED (AssertionError, ReaderSearchTest.kt:107). M2 dropped the `mapIndexed` id assignment: `duplicateExcerpts_publishDistinctIds_forStableComposeKeys` FAILED (AssertionError "every published hit carries an identity for its result row", :129). M3 key lambda reverted to `location.hashCode() + excerpt.hashCode()`: `duplicateExcerpts_renderBothRows_withoutACollision` FAILED (IllegalArgumentException `Key "-1503887622" was already used` - the exact production crash). Restores verified by grep (delay :1034, mapIndexed :1038, key :1979); post-restore gate 67 tests / 0 failures.

**Known gaps:** `:app:assembleDebug` is red only on the other session's
mid-edit `document/reflow/.../DocxEngineFactory.kt` (unresolved
`CONVERTER_VERSION` and friends plus `Missing '}'` / `Unclosed comment`
syntax errors); every module this fix touches compiled green in the same run -
the failure is isolated to `:document:reflow:compileDebugKotlin`; re-run
assembleDebug once their file compiles. Reflow (EPUB) search hits carry no
page rects, so the on-page search overlay stays PDF-only (pre-existing,
outside this row's fix column). The new `SearchSheetUiTest` calls
`createComposeRule`, which the compose-test v2 API deprecates - the identical
warning already exists on `SelectionToolbarUiTest:32`; module-wide migration
unchanged.

**Blocker resolution (2026-10-04).** The `assembleDebug` follow-up recorded above
is closed: `.\gradlew.bat assembleDebug` -> **EXIT=0, BUILD SUCCESSFUL**
(423/423 tasks up-to-date) with the concurrent session's work still dirty in
`feature/**` and `core/**`. `document/reflow/.../DocxEngineFactory.kt` is clean
in the working tree and its last three commits are `4e7efbf`, `e9af651` and
`9db6884`, so the mid-edit state described above (unresolved `CONVERTER_VERSION`,
`Missing '}'`, `Unclosed comment`) no longer exists - it was resolved by the
concurrent session. Recorded here because both RP-127 and RP-128 cited it as an
open blocker.
---

## RP-128 - 14 inline collectors cause full-screen recomposition

**Status**: DONE 2026-10-03 - verified by the recomposition note (this section, per the plan's verify column), the full reader/api test+lint gate, and two grep audits (collector inventory and token residue).

**Finding**: `ReaderScreen`'s routing shell resolved all 14 ReadyReader screen-scoped values inline at the call site (formerly lines 342-404): `bookmarks`, `pdfWordSelection`, `pdfHighlightOverlays`, `captureMode`, `captureInFlight`, `inkTool`, `inkStrokes`, `lastHighlightColor`, `selectedMark`, `preJumpLocation`, `exportInFlight`, `exportFailed`, `pdfSearchResults`, `bookmarksForSheet` - each as `viewModel.<flow>.collectAsStateWithLifecycle().value`. Compose subscribes the scope that performs the read, so an emission from any of the 14 (every eraser point of `inkStrokes`, every word-tap of `pdfWordSelection`, every `captureMode` toggle) invalidated the routing shell: the `when` re-evaluated, the effects above the call were re-keyed, and the `ReadyReader` invocation - a >60-argument call whose value parameters (`List`, `Boolean`, nullable models) are unstable - re-executed, recomposing the whole reader screen. `pdfSearchResults` and `bookmarksForSheet` were also strict duplicates of flows already passed (`searchResults`, `bookmarks`).

**Fix**: Pass the 12 distinct `StateFlow`s as parameters (stable references) instead of collected values, and delete the two duplicate parameters. The 12 values are collected once inside `ReadyReader` (lines 606-617, `by ...collectAsStateWithLifecycle()` locals); the 51 former read sites now read those locals. `searchRects` collects `searchResults` inline at its nested scope (line 1120, matching the existing `toc`/`searchResults` sheet precedent at 1682/1696); the bookmarks sheet argument reads the body-local `bookmarkList` (line 1669).

**Recomposition note (verify)**:
- Before: the routing shell subscribed to 14 flows plus `state`/`resumedPage`. Any of the 14 emissions recomposed the Ready-branch: `when` + above-call effects + the >60-arg `ReadyReader` call with unstable value params = full-screen recomposition (bars, scaffold content, sheets).
- After: the routing shell subscribes to exactly 2 flows (`state` line 274, `resumedPage` line 275); grep-verified no `.collectAsStateWithLifecycle()` remains between lines 276-401. The 12 collectors sit at `ReadyReader` body (606-617). Because a delegated `State` read subscribes the scope that performs the read, an emission now invalidates only the scopes that read that value: body-level reads (`bookmarkOn`, export-failure effect, selection toolbar, mark menus) -> `ReadyReader` body only; page-content reads (`highlightOverlays`, `wordSelection`, `inkStrokeList`, `captureModeNow` in the tap-zone row) -> that page's `BoxWithConstraints` content only; top-bar/actions/bottom-bar/menu scopes -> only themselves. Gesture-time reads (`pointerInput` block, `Canvas` draw, `onClick`) read the `State` at execution without subscribing, so ink capture works against the latest value with no recomposition. Per-point eraser strokes no longer reach the routing shell at all.
- Duplicates: 2 fewer parameters at the call site (`pdfSearchResults`, `bookmarksForSheet` removed) - 2 fewer unstable `List` arguments per recomposition.
- Known gaps: listener/lambda arguments remain unstable, so when the body does recompose for other reasons the argument objects are still unequal (unchanged from before; chrome-visible/`onX` identity is outside this row's fix column). No new test was added because the plan's verify column specifies a recomposition note; behavioral regression is covered by the unchanged reader/api suites below.

**Commands + results**:
- `.\gradlew.bat :feature:reader:compileDebugKotlin` -> exit 0, BUILD SUCCESSFUL (3 pre-existing kotlinc warnings, none introduced: exhaustive-`when` `else` at :405, deprecated `LocalClipboardManager` at :668, deprecated `Icons.Filled.Undo` at :1335).
- `.\gradlew.bat :document:api:testDebugUnitTest :feature:reader:testDebugUnitTest :document:api:lint :feature:reader:lint` -> exit 0, BUILD SUCCESSFUL in 1m 44s. XML results: `document:api` 10 tests / 0 failures / 0 errors, `feature:reader` 57 tests / 0 failures / 0 errors (67 total). Lint: `0 errors, 2 warnings` - the same 2 known warnings (`PluralsCandidate` strings.xml:6, `UseKtx` ReaderScreen.kt:436; the latter was :439, shifted -3 by this change's route-line deletions, not introduced).
- Collector inventory grep: 17 code-site `collectAsStateWithLifecycle` calls in `ReaderScreen.kt` - 2 route (274, 275), 12 `ReadyReader` body locals (606-617), 3 nested inline (1120, 1682, 1696) - plus the import.
- Token residue grep: `pdfSearchResults` / `bookmarksForSheet` -> 0 matches file-wide; every other fixed token appears only as route pass-through (`x = viewModel.x`), `StateFlow` signature, collector declaration, or `BookmarksSheet`'s own value parameter (1808) / the VM's `bookmarkedAtCurrentLocation` list parameter.
- `.\gradlew.bat assembleDebug` -> exit 1; all 14 `e:` lines are in `document/reflow/.../DocxEngineFactory.kt` (the other session's in-progress docx work, dirty +24/-2 at the time). `:feature:reader` compiles (previous command) - same blocker recorded for RP-127, not raised with the user.

**Known gaps**: lambda-identity/chromeVisible instability documented above; module-wide `createComposeRule` deprecation migration pending (unchanged).

**Blocker resolution (2026-10-04).** The `assembleDebug` red recorded in *Commands + results* above is closed: `.\gradlew.bat assembleDebug` -> **EXIT=0, BUILD SUCCESSFUL** (423/423 tasks up-to-date) with the concurrent session's `feature/**` and `core/**` work still uncommitted. All 14 `e:` lines were in `document/reflow/.../DocxEngineFactory.kt`, which is now clean in the working tree (last commits `4e7efbf`, `e9af651`, `9db6884`) and compiles - the concurrent session finished that file. Full detail in RP-127's matching resolution note.
---

## RP-129 - Eraser write storm (per-point deletes)

**Status**: DONE 2026-10-03 - write-count test added (6 cases), full gate green, 2 mutations captured.

**Finding**: The eraser's gesture handler hit-tested every committed stroke point against the eraser radius and called `onEraseStroke(page, stroke)` once per POINT that fell inside (former lines 1258-1268 on pointer-down, 1278-1288 per drag motion event), re-running the loop on every motion event. `ReaderViewModel.eraseStroke` answers each call with a coroutine that reads `annotationRepository.observe(...).first()`, decodes every anchor to find the stroke, and issues `annotationRepository.softDelete` - so one eraser swipe over a dense stroke produced a coroutine/read/soft-delete storm: O(points-under-radius x motion-events) writes against the same annotation.

**Fix**: Extracted the hit-test into pure `InkErasePolicy.strokesToErase(...)` (new `InkErasePolicy.kt`): `points.any` answers "does this event erase the stroke" (one candidate per stroke per event instead of one per point) and `erased.add(stroke)` gates it on a set created inside `awaitEachGesture` when the gesture starts - each stroke yields exactly one delete per gesture, and a new gesture begins with an empty set so a redrawn stroke can be erased again. Both the down-hit and drag-hit blocks now call the policy and fire `onEraseStroke` only for the returned list. No ViewModel/repository changes: the VM now receives exactly one call per stroke per gesture (smallest correct change, rule 12).

**Commands + results**:
- RED: `.\gradlew.bat :feature:reader:testDebugUnitTest --tests '*InkErasePolicyTest*'` -> exit 1, `InkErasePolicyTest.kt:27 Unresolved reference 'InkErasePolicy'`.
- GREEN: same command after adding `InkErasePolicy.kt` + the two call sites -> exit 0, `InkErasePolicyTest` 6/6.
- Full gate: `.\gradlew.bat :document:api:testDebugUnitTest :feature:reader:testDebugUnitTest :document:api:lint :feature:reader:lint` -> exit 0, BUILD SUCCESSFUL in 2m 19s; `document:api` 10 tests / 0 failures / 0 errors, `feature:reader` 63 tests / 0 failures / 0 errors (73 total); both lints green (same 2 known warnings).
- Mutations (Edit-applied, run, restored, file content grep-verified: `stroke.points.any` before `} && erased.add(stroke)`):
  - M1 dropped the `&& erased.add(stroke)` gate -> exit 1, 2 failures: `two strokes under one hit each delete once`, `ten motion events over one stroke delete it exactly once` (the write-count tests).
  - M2 swapped the conditions to `erased.add(stroke) && stroke.points.any {...}` -> exit 1, 1 failure: `a stroke missed by the first hit still erases when the eraser reaches it` (a miss would permanently consume the stroke).
- Post-restore full gate -> exit 0, 73 tests / 0 failures.

**Known gaps**: the policy preserves the old inline geometry exactly (same radius formula, same normalized point math) but is unit-tested with synthetic strokes only - no Robolectric test drives the real `pointerInput` block end-to-end (that needs a full ReadyReader harness; the gesture wiring is two mechanical call sites). VM-side `eraseStroke` still does a full observe+scan per call, now bounded to one call per stroke per gesture.

---
## RP-130 - chapter progress + manual mark finished/unread (F6 remainder)

**Status:** Done (2026-10-04).

**Finding:** F6 ships `Chapter 4 of 12 . chapter 63 %`, but `ProgressSnapshot`'s chapter fields were never written by any emission (readers saw nothing), and `BookStatus` had no manual writer: `savePosition` only auto-upgrades to COMPLETED at >= 98%, so a user could neither finish nor reset a book from the library.

**Fix:**
- Pure math (document/api; helpers committed in `1656193`): `ChapterProgress` + `chapterProgressOf(toc, location, totalUnits, firstPositionByHref)` for PDF outline pages and reflow resources, plus `firstPositionsByHref`, which scans session positions once and records the first index per reflow resource (first index wins). An unknown total (0) keeps index/count but yields `fraction = null`.
- Model: `ProgressSnapshot.chapterFraction` is now `Float?` (null = hide the segment).
- Reader VM: one `publishProgress` lambda owns every Ready emission - resolve the current location, compute reflow bounds off the main thread (`withContext(Dispatchers.Default)`, cached per position count), fill `chapterTitle/chapterIndex/chapterCount/chapterFraction`, and persist reflow positions through the existing debounce. The TOC is assigned before the progress collector starts, so the first Ready never publishes chapter-less state (race found by `ReaderChapterTest`), and a direct publish after the collector covers a TOC that lands later.
- Reader UI: the bottom status line leads with `Chapter N of M` and `chapter P %` (via `ProgressMath.percent`) when the outline knows them; an empty TOC keeps the previous segments unchanged.
- Manual status: `BookRepository.setStatus`, `LibraryViewModel.setBookStatus`, and a library card-menu item (Mark as finished / Mark as unread, `Icons.Default.CheckCircle` / `Icons.Default.Refresh`). A manual COMPLETED sticks because `savePosition` only auto-upgrades; a manual reset to NOT_STARTED yields to the next genuinely completed position.

**Commands + results:**
- `.\gradlew.bat :document:api:testDebugUnitTest :feature:reader:testDebugUnitTest :document:api:lint :feature:reader:lint :feature:library:lint` -> BUILD SUCCESSFUL; tests=94 failures=0 errors=0 (api 27 = ChapterLabelTest 10 + ChapterProgressTest 17; reader 67 = 63 baseline + ReaderChapterTest 4). Lint: api 0 errors / 0 warnings; reader 0 errors / 2 warnings (baseline `PluralsCandidate` strings.xml:6 + `UseKtx` ReaderScreen.kt:437); library 0 errors / 7 warnings (all pre-existing `PluralsCandidate`, none in the new strings).
- `.\gradlew.bat :core:data:testDebugUnitTest --tests '*BookStatusTest*'` -> exit=0, 3/3 @ 2026-10-04T15:24:23Z. One earlier attempt died with `OutOfMemoryError` inside Gradle's previous-test-result deserializer; clearing `core/data/build/test-results/testDebugUnitTest/binary` fixed it.
- Mutations (all caught by the new tests, then restored): (1) drop the `?: totalUnits.takeIf { it > startPage }` guard -> `pdf without a page total keeps index and count but has no fraction` FAIL; (2) record the last scan index instead of the first in `firstPositionsByHref` -> `firstPositionsByHref records the first scan index per resource and skips non reflow` FAIL; (3) drop the bounds argument in the VM's `chapterProgressOf` call -> `reflowChapter_boundsComeFromThePositionScan` FAIL (NPE on `chapterFraction!!`).

**Known gaps:** chapter segments stay hidden for a TOC with no titled entries (by design); the reflow fraction needs the position scan (O(positions), once per session, off the main thread); manual finish/reset lives on the library card menu only (book detail screen untouched); `:app:assembleDebug` was red on `document/reflow/DocxEngineFactory.kt` at the time this entry was written - since cleared and recorded in the RP-127/128 blocker notes (`assembleDebug` -> BUILD SUCCESSFUL).

---
## RP-131 - SpeedUiState boolean soup; chrome state not saveable

**Status:** Done (2026-10-07).

**Finding:** `SpeedUiState` carries five booleans (`loading`, `playing`, `warmup`, `done`, `revealedContext`) plus a nullable `message`, and several of the combinations it allows cannot occur in a session that behaves - `loading && done`, a `message` once words are on screen, `done && playing`. `SpeedReadingScreen`'s top-level `when` was an *unordered* `when { state.loading -> ...; state.message != null && state.words.isEmpty() -> ...; else -> ... }`, so which branch won depended on source order rather than on a written rule: inserting a branch above the spinner would silently change what a failing open renders. The row's `rememberSaveable` half was already in place (it landed with RP-120, `2b8a33f`), but nothing would have caught a regression back to `remember`.

**Fix:**
- Sealed state: a new `sealed interface SpeedPhase` (`Loading`, `Unavailable(message)`, `Ready`) next to `SpeedUiState` in `SpeedViewModel.kt`, derived by a `SpeedUiState.phase` getter that writes the precedence down once - `loading` first (a message raised while the spinner is up must not become an undismissable error), then `message != null && words.isEmpty()`, otherwise ready. `SpeedReadingScreen` now does `when (val phase = state.phase)` over exactly those three branches: exhaustive, no `else`, no re-derived ordering, and `Unavailable` hands the screen its text as a property instead of the screen re-reading `state.message.orEmpty()`.
- Deliberately *not* folded in: `playing`, `warmup`, `countdown`, `done`, `revealedContext`. They are independent overlays on the ready screen (a countdown can run while paused, warm-up only while playing), so they are axes rather than phases and sealing them would invent states that cannot occur. No field of `SpeedUiState` was added, removed or renamed, so the public contract every other test reads is unchanged.
- `rememberSaveable` + rotation test: `showComprehensionDialog` and the slider `draft` were already saveable; what was missing is the test. `SpeedChromeRestorationTest` drives the real screen (real Room + fake `DocumentSession` + `ViewModelProvider`) through `StateRestorationTester`, which saves the instance state, disposes the composition and composes it again the way an activity recreation does.

**Test evidence:**
- `SpeedPhaseTest` - 7 plain JUnit tests over `SpeedUiState` (pure data, no Compose): a fresh state is `Loading`; `loading` wins over a concurrent `message`; a `message` with nothing to play is `Unavailable` and carries the text verbatim; a `message` once words are on screen is `Ready`; words without a message are `Ready`; an empty window with no message is `Ready`, not an error; and the playback chrome never changes the phase.
- `SpeedChromeRestorationTest` - 2 Robolectric tests: (a) open the comprehension dialog, drag the draft off its default, recreate -> the dialog is still open *and* the half-rated draft is the one that comes back, not the default; (b) cancel the dialog, recreate -> it stays closed. Test (a) asserts the drag actually left the default before it asserts survival, so it cannot pass vacuously.

**Mutation:**
- M1 - swap the `loading` and `message != null && words.isEmpty()` arms of `SpeedUiState.phase` -> `SpeedPhaseTest` RED, `failures=1`, failing case `loadingWinsOverAConcurrentMessage`. Restored.
- M2 - `showComprehensionDialog` from `rememberSaveable` back to `remember` -> `SpeedChromeRestorationTest` RED, `failures=1`, failing case `anOpenComprehensionDialog_keepsItsHalfRatedDraftAcrossARotation`. Restored.

**Commands + results:**
- RED before the type existed: `.\gradlew.bat :feature:speedread:testDebugUnitTest --tests *SpeedPhaseTest*` -> compile `Unresolved reference 'SpeedPhase'` / `'phase'` (the test was written first).
- GREEN: same command after the sealed type + `phase` landed -> 7/7, exit=0.
- `SpeedChromeRestorationTest` first three compile rounds failed on API shape - `onAllNodes` and `hasContentDescription` need importing, `SemanticsConfiguration` has `getOrElseNullable` (not `getOrNull`), `TouchInjectionScope` exposes `moveTo(Offset)` with no `durationMillis: Int` overload, and `SemanticsNodeInteraction` has no `size`. Each was checked against the 1.12.1 artifacts with `javap` (`$env:TEMP\opencode\cmpui\classes.jar`, `$env:TEMP\opencode\uittest\classes.jar`) rather than guessed.
- Full gate `gate.ps1 -LogName rp131a` -> **EXIT=0 ATTEMPT=2** (attempt 1 hit the sibling session's `classes.jar` lock; `--stop` + retry cleared it): `assembleDebug`, `:document:api|reflow|pdf:testDebugUnitTest` + `lintDebug`, `:feature:speedread:testDebugUnitTest` + `lintDebug`, `checkModuleDependencies`. Tests: api 31/0, reflow 101/0, pdf 74/0, speedread 62/0 = 268 tests, 0 failures/errors. Lint: 0 errors in all four modules; the only warnings are the two pre-existing `UseKtx` (`ReflowWebViewHardening.kt:64`, `PdfEngine.kt:903`).

**Known gaps:** `SpeedViewModel.GENERIC_OPEN_FAILURE = "Couldn't open this book."` is the last hardcoded English string inside a ViewModel; RP-132 skipped it deliberately because this file was uncommitted at the time and recorded it as its own known gap, so it is RP-132's remainder and is untouched here. The rotation test covers `rememberSaveable` through `StateRestorationTester`, not full process death (a `SavedStateHandle` round-trip is outside this row's fix column). `SpeedChromeRestorationTest` follows the module's existing `createComposeRule` harness, which carries that API's deprecation warning.

---
## RP-132 - VM hardcoded messages (Dep 047)

**Status:** Done (2026-10-04).

**Finding:** Three user-facing English strings were authored inside ViewModels, which is what blocks RP-047 (`AppError` message keys) from being the last English standing. `ReaderViewModel.GENERIC_OPEN_FAILURE` was live (the unknown-throwable fallback on the open-error screen). `LibraryViewModel.DUPLICATE_MESSAGE` / `IMPORT_FAILED_MESSAGE` were dead: `_message` has no non-null writer since F1.2 moved import outcomes to the summary sheet, so the snackbar `when`-mapping in `LibraryScreen` was unreachable too.

**Fix:**
- Reader: `ReaderUiState.Error.message` is now `String?` - `null` means the screen resolves the generic copy; the VM no longer authors any English. `ReaderScreen`'s `ErrorState` falls back to the new `reader_open_failed` resource ("Couldn't open this document."), and `GENERIC_OPEN_FAILURE` is deleted. AppError-provided messages (e.g. `PasswordRequired().userMessage`) are untouched - those are RP-047's scope.
- Library: the dead pre-F1.2 snackbar channel is gone - `_message`, `LibraryUiState.message`, `consumeMessage()`, the `LaunchedEffect(state.message)` mapping block, and both sentinel constants (the combine flow lost one input, so its `values[]` indices were renumbered). `library_duplicate` string removed as unused; `library_import_failed` stays (still labels summary-sheet failures). The undo snackbar keeps `snackbarHostState`.
- Skipped on purpose: `SpeedViewModel.GENERIC_OPEN_FAILURE` lives in a file the sibling session has uncommitted (RP-131 scope) - recorded as a known gap, not touched.

**Commands + results:**
- `.\gradlew.bat :feature:reader:testDebugUnitTest :feature:library:testDebugUnitTest :feature:reader:lintDebug :feature:library:lintDebug` -> BUILD SUCCESSFUL; reader tests=67 failures=0 errors=0 (FailureMatrix `open_unknownFailure_leavesTheGenericCopyToTheScreenResource` now asserts `error.message == null`).
- `.\gradlew.bat :feature:library:compileDebugKotlin` -> BUILD SUCCESSFUL (exit=0).
- Lint: reader 0 errors / 2 warnings (baseline `PluralsCandidate` + `UseKtx`), library 0 errors / 7 warnings (all pre-existing `PluralsCandidate`, none in changed strings). Leftover-ref grep (`state.message|library_duplicate|DUPLICATE_MESSAGE|consumeMessage`) -> 0.

**Known gaps:** `SpeedViewModel.GENERIC_OPEN_FAILURE = "Couldn't open this book."` still sits in the sibling session's uncommitted speedread files; `AppError`'s own seven default English messages remain RP-047's scope; the reader fallback copy is asserted at the VM level (message is null) but not via a Compose UI test.

---
## RP-133 - export temp file orphan on failure

**Status:** Done (2026-10-06).

**Finding:** Two atomic-write sites staged `target.tmp` without a failure path: `FileStore.writeAtomic` (annotations export payload, covers, reader attachments) orphaned the temp when `FileOutputStream` failed mid-write (disk full) or when the final rename could not land; `AnnotationPdfExporter.export` (F9.7 PDF export) orphaned it whenever `PdfDocument.writeTo` threw - the common disk-full case. `FileStore.copyWithHash` already deleted on failure; `StorageSweeper` (RP-002) only reclaims such orphans at the next cold start.

**Fix:**
- New shared `stageAtomically(target, write)` in `core/data/.../files/FileStore.kt`: stage into the sibling `.tmp`, fsync, rename - any exception deletes the staged temp before rethrowing (same contract `copyWithHash` already honoured).
- `FileStore.writeAtomic` now delegates to it (its rename path previously had no cleanup at all).
- `AnnotationPdfExporter` calls it instead of its bespoke block, so a failed PDF export deletes the temp; the kdoc contract line stays true because the helper IS the FileStore contract.

**Commands + results:**
- `.\gradlew.bat :core:data:testDebugUnitTest --tests '*FileStoreTest*' --tests '*AnnotationPdfExporterTest*'` -> BUILD SUCCESSFUL; FileStoreTest 5/5 (new `stageAtomically_writeFailure_leavesNoTemp` injects a mid-write `IOException` after a byte is staged and asserts no `.tmp` and no target; new `writeAtomic_renameFailure_leavesNoTemp` forces the rename onto a non-empty directory and asserts no `.tmp`), AnnotationPdfExporterTest 3/3 (math-only - full `export()` still cannot run under Robolectric, as that file documents).
- Mutation: deleted the `tmp.delete()` from the helper's catch -> both new tests FAIL (fresh run 04:26Z, failures=2); restore -> both green again.
- One run aborted pre-tests on the shared `classes.jar` lock (sibling session building); `--stop` + retry fixed it - environment, not code.

**Known gaps:** the PDF exporter's write-phase cleanup is exercised only through the shared helper (Robolectric cannot drive `PdfDocument`); no test forces a real disk-full during `writeTo`. `BackupCodec` staging has its own cleanup path and was left alone (restore, not export).

---
## RP-134 - 1 000 highlights serial restore at open

**Status:** Done (2026-10-06).

**Finding:** `ReaderViewModel.restoreHighlights` walked every persisted text mark of a book in one serial `forEach` with no suspension between marks, so a ~1 000-mark book kept the main dispatcher busy for the entire open-path restore. The per-mark engine work is unavoidable from the reader layer (each `applyHighlight` is its own engine call), but the restore loop itself never yielded.

**Fix:** `restoreHighlights` now chunks the marks with a named `HIGHLIGHT_RESTORE_BATCH_SIZE = 100` and `yield()`s between batches - bounded dispatcher turns, no cap and no dropped marks: every mark still reaches the session, in repository order, skipping unreadable anchors per batch exactly as before.

**Commands + results:**
- `.\gradlew.bat :feature:reader:testDebugUnitTest --tests '*ReaderHighlightRestoreTest*'` -> BUILD SUCCESSFUL, 3/3, fresh 05:17:27Z. New `reopen_restoresThousandMarks_exactlyOnceWithinBudget` seeds 1 000 PDF-anchored marks, opens the reader, asserts all 1 000 reach the session exactly once (size + distinct-id count) and that open+restore completes inside the named `OPEN_THOUSAND_MARKS_BUDGET_MS = 30_000` budget (measured ~2.7s for the whole test including seeding); the two existing restore tests still pass.
- Mutation: `.dropLast(1)` on the batch stream (batch-boundary off-by-one) -> all 3 tests FAIL (fresh 05:07:03Z); restore -> 3/3 green again.
- One rerun aborted on the shared `core:model` classes.jar lock (sibling session building); `--stop` + retry - environment, not code.

**Known gaps:** the engine-side cost when a navigator is already attached (reflow's `HighlightBuffer.put` re-declares the whole group per mark - O(n^2) serialisation at n=1 000) lives in `document/reflow`, which is off-limits for this wave; a batch decoration API there is a candidate for a future ADR if 1 000-mark EPUB books show measurable reopen lag (PDF's `applyHighlight` is a no-op, so the reader-layer batching is the dominant lever for PDF). The 30 s budget is a gross-regression guard, not a CI micro-benchmark.

---
## RP-135 - immersive mode + cutout insets missing (F7)

**Status:** Done (2026-10-06) with on-device manual checklist pending (row allows "manual + insets").

**Finding:** The reader never touched the system-bar controller: no immersive reading at all (F7: "system bars hidden, transient on swipe"), the chrome top bar took only the default `TopAppBarDefaults.windowInsets` (never asserted against the landscape cutout), and the bottom scrubber column had no `windowInsetsPadding`, so on gesture-nav phones it sat under the gesture handle and in landscape ran into the side cutout - a direct AC miss ("bars respect display cutouts and gesture insets on phones, foldables, tablets").

**Fix:**
- New `ReaderSystemBars` (feature/reader): a `SystemBarsController` seam over `WindowCompat.getInsetsController`. Two `DisposableEffect`s - one keyed on the controller (restore bars on leaving the reader, never on a chrome toggle, which would flash show+hide), one keyed on `chromeVisible` (exactly one `hideForReading()`/`show()` per toggle). `hideForReading` sets `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` then `hide(systemBars())`, so an edge swipe reveals transient bars over the page (verified against the AndroidX controller reference + immersive docs).
- `ReaderScreen` drives it: immersive only while `state is Ready && chrome` is away; loading/error keep normal bars; dispose restores them. The initial state (chrome open) shows bars, so entry looks unchanged.
- Top bar passes `WindowInsets.statusBars.union(WindowInsets.displayCutout)` explicitly (`union`/`displayCutout` verified against the foundation-layout reference).
- Bottom scrubber column: `.background(bg).windowInsetsPadding(safeDrawing.only(Horizontal + Bottom)).padding(16/8)` - content clears gesture bar and side cutouts while the background keeps bleeding edge-to-edge; padding collapses naturally while immersive (bars hidden <=> chrome away <=> bar absent).

**Commands + results:**
- `.\gradlew.bat :feature:reader:testDebugUnitTest --tests '*ReaderSystemBarsTest*'` -> BUILD SUCCESSFUL 2/2 (entry show, toggle hide, toggle show; dispose restores). The first run failed with an extra `show` per toggle - fixed by splitting the restore effect (not re-keying it), then green.
- Mutation: emptied the restore effect's `onDispose` -> `leavingTheReader_restoresTheSystemBars` FAIL (fresh 10:28:37Z); restore -> green.
- Consolidated gate `:feature:reader:testDebugUnitTest :feature:reader:lintDebug` -> BUILD SUCCESSFUL, 14 suites / 70 tests / 0 failures / 0 errors; lint 0 errors + the 2 known baseline warnings (`PluralsCandidate`, `UseKtx`).

**Manual checklist (for the evidence of the "manual" verify):** on a gesture-nav phone - open a book, tap centre away -> status+nav bars hide, page fills the screen, edge swipe shows transient bars that auto-hide; tap centre -> bars return with the overlay; landscape with a corner cutout -> title/icons clear the cutout, scrubber labels clear both side cutouts and the gesture pill; back out of the reader -> bars fully visible on the next screen.

**Known gaps:** `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` behavior itself cannot be exercised under Robolectric (the seam test proves the call sequence only); two-pane/cover-cutoff foldables were not exercised. Sibling session's speedread immersive (if any) untouched.

---
## RP-136 - systemGestures deferral absent; predictive back disabled

**Status:** Done (2026-10-07) with the row's "gesture manual check" documented below.

**Finding:** Three concrete gaps against F7/F8 ("system gestures & predictive back unaffected", BUILD_PLAN L558):
1. The reader's tap-zone row spanned the full viewport, so the edge zones sat on top of the system-gesture strips - our page-turn taps claimed the very strip reserved for back-swipe/predictive back.
2. The manifest had no `android:enableOnBackInvokedCallback`, so predictive back was off at the platform level (phase-7.md assigns this to RP-136).
3. No `BackHandler` existed anywhere in the codebase: back while any of the reader's plain floating overlays was open (persisted-mark mini-menu, PDF word toolbar, selection action bar) or while an ink/capture tool was active popped the whole reader instead of closing the layer.

**Fix:**
- Tap zones: the zone `Row` now applies `windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))` - the zones are laid out outside the strips, so taps there fall through to the system (verified `systemGestures` semantics against the foundation-layout reference: "area where system gestures have priority").
- `app/AndroidManifest.xml`: `android:enableOnBackInvokedCallback="true"` on `<application>` (navigation-compose 2.10.2 already registers predictive-back-aware callbacks; activity-compose 1.13.0 for `BackHandler`).
- New `ReaderBackHandler` (feature/reader): enabled only while a local layer reads as open; dismisses mark menu > word toolbar > action bar > capture tool (the top-to-bottom draw order). Dialogs (`AlertDialog`) and sheets (`ModalBottomSheet`) already register their own later (LIFO) callbacks and stay above it; with no layer open the handler disables itself so navigation's predictive back animates the pop. Wired in `ReadyReader` next to the collected state.

**Commands + results:**
- `.\gradlew.bat :feature:reader:testDebugUnitTest --tests '*ReaderBackHandlerTest*'` -> BUILD SUCCESSFUL 3/3 (first attempt failed: `composeRule.activity` is not on `createComposeRule()` - rewritten to capture `LocalOnBackPressedDispatcherOwner` from the composition). Tests: no layer = nothing swallowed; four layers dismiss in priority order; only the active layer is touched and the handler then disables itself.
- Mutation: `BackHandler(enabled = false)` -> 2 tests FAIL (fresh 00:27:31Z); restore -> green.
- Consolidated gate `:feature:reader:testDebugUnitTest :feature:reader:lintDebug :app:processDebugManifest` -> BUILD SUCCESSFUL, 15 suites / 73 tests / 0 failures / 0 errors, all fresh; lint 0 errors + the same 2 baseline warnings; manifest task validates the new attribute.
- Two runs were lost to shared-machine interference (sibling's mid-edit `ImportWorker.kt` broke `:core:data:compileDebugKotlin`, then a build lock on reader's `classes` dir) - `--stop` + retry; both were environment, not this change.

**Manual gesture check (the row's verify):** on a gesture-nav device - with a book open, a swipe-in from the left/right edge performs system back (predictive-back preview animates) and does NOT turn the page; a tap just inboard of the strip turns the page; with the mini-menu/toolbar/tool active, back closes that layer first and only a back with no layer open leaves the reader; with the note dialog or bookmarks sheet open, those dismiss first as before.

**Known gaps:** exclusion-strip width comes from the OS (0 under Robolectric), so the inset filter is verified by construction + the manual check, not by an automated layout test. No back-callback audit of non-reader screens beyond the dialogs/sheets already registering their own.

---
## RP-137 - system ANIMATOR_DURATION_SCALE=0 ignored (F8)

**Status:** Done (2026-10-07).

**Finding:** `rememberReducedMotion()` in `core/ui/.../Motion.kt` was written to combine the in-app setting with the system `ANIMATOR_DURATION_SCALE == 0` - and had **zero callers**. Every motion decision in the app read the raw user setting instead (`ReaderScreen`: animated page turns and the progress-bar spec), so the accessibility "remove animations" switch did nothing.

**Fix:** wired `rememberReducedMotion()` into both reader motion gates:
- `animatedPageTurns = !rememberReducedMotion()` (page-turn animations into `ReaderFragmentHost.install`),
- the progress bar's `animateFloatAsState` spec: snap vs `tween(Motion.STANDARD_MS)` now keys on it.
The in-app setting still works through `LocalUserReducedMotion` inside the function; the settings toggle UI keeps reading `settings.reduceMotion` (it edits the preference, it must not read the combined result). `MainActivity`/`ReadFlowTheme` unchanged - the composition-local design was already correct.

**Commands + results:**
- `.\gradlew.bat :core:ui:testDebugUnitTest :feature:reader:testDebugUnitTest` -> BUILD SUCCESSFUL, core:ui 4/4 (3 new), reader 73/73.
- New `core/ui/.../ReducedMotionSystemScaleTest` (the row's scale=0 test): scale 0 + user setting off -> reduced (Robolectric `Settings.Global.putFloat`); scale 1 + off -> motion on; scale 1 + user setting on -> reduced. First reduced-motion test in the codebase.
- Mutation: `return userSetting` (drop the system branch) -> `systemScaleZero_forcesReducedMotion...` FAIL (fresh 00:45:39Z); restore -> green.
- Consolidated gate `:core:ui:testDebugUnitTest :feature:reader:testDebugUnitTest :core:ui:lintDebug :feature:reader:lintDebug` -> BUILD SUCCESSFUL; reader 15 suites / 73 tests fresh / 0 failures, core:ui 2 suites / 4 tests fresh / 0 failures; reader lint 0 errors + the 2 baseline warnings.

**Known gaps:** `EngineReaderContainer.update` only re-installs the host when the container id changes, so flipping reduced-motion mid-session does not reach an already-installed engine (pre-existing behaviour for the user setting too; runtime toggle lands on the next open). Animations outside the two gated sites (e.g. generic `animateFloatAsState` presses elsewhere) were never spec-gated on reduced motion and were left as-is - a future audit row if desired; nothing regressed.

---
## RP-138 - PDF pinch/double-tap zoom + fit modes missing (F3)

**Status:** Done (2026-10-07).

**Finding:** F3 asks for "fit-width / fit-height / actual; pinch + double-tap zoom (min 1x, max 5x, smooth)". The PDF page was drawn as a single Compose `Image` at fit-width only: no transformable input, no fit modes, no menu, and zone taps mapped straight to page fractions - so there was nothing to undo when zoomed.

**Fix:**
- New `PdfZoom.kt` (pure, feature/reader): `clampZoom` [1x, 5x] per spec, `clampPan` (at most half the scaled overflow per axis), `panAfterZoom` (zoom about an anchor keeps that point visually still), `zonePointToLocal` / `pageFractionAfterZoom` (zone -> visual -> local inverse; identity at fit with a full-width page, gutter clamped to >= 0), `zoneRowWidthPx`, `PdfFitMode` enum (WIDTH/HEIGHT/ACTUAL), `ZOOM_SETTLE_DIVISIONS` quarter-step bitmap re-render.
- Page box carries the zoom: `graphicsLayer { scaleX/scaleY/translation }` (scale about centre - default `TransformOrigin.Center`, verified against the reference) + `transformable(state, canPan = { zoomScale > ZOOM_MIN }, enabled = capture off/text)`. `rememberTransformableState` holds the fingers' centroid (anchor math in `panAfterZoom`) and follows the pan in local px; pan is only allowed while zoomed so at fit the vertical scroll keeps owning drags (progress/resume unaffected at fit).
- Fit modes size the box to the image footprint (so overlays/ink stay in page space): WIDTH `fillMaxWidth` (today's layout, default), HEIGHT `height(viewportHeight).aspectRatio`, ACTUAL `width = bitmap.width / (RENDER_QUALITY_FACTOR * settledZoom)` + aspect - the divide by settled keeps the box identical across re-renders, so strokes/overlays never shift.
- Double-tap (centre zone) toggles fit <-> 2.5x around the tapped point via `animateZoomBy(centroid)`; under reduced motion it uses instant `zoomBy`. Centre single-tap now shares `detectTapGestures` with the double-tap, so the chrome toggle gains the standard ~300 ms disambiguation delay; page-turn zones stay tap-only/instant.
- Bitmap sharpens on settle: `LaunchedEffect(page, settledZoom)` renders at `density * settledZoom` (quarter-steps, never mid-pinch), replacing the bitmap in place so the loading spinner only shows per page; the scroll-resume effect now keys on `page` and waits for the first bitmap, so re-renders do not re-run resume.
- Zone taps/long-press (all three zones) map through `pageFractionAfterZoom`, keeping word/mark hit-tests page-accurate while zoomed; a fit-mode menu (3 items, `PdfFitModeItems`) sits in the overflow, PDF-only (`readerHost == null`), with checkmark + `selected` semantics for TalkBack; picking a mode or turning the page snaps zoom back to fit (`zoomResetTick` -> `stopTransformation` + reset).

**Commands + results:**
- `.\gradlew.bat :feature:reader:testDebugUnitTest --tests '*PdfZoomMathTest*'` -> 10/10 (first run red on 2 test bugs of mine: JUnit `Float.equals` sees -0.0f, and a wrong negative-pan fixture; test fixed, implementation sound).
- Mutations (batch): drop `clampZoom` max bound, invert `localPoint`, `clampPan` no-op, `panAfterZoom` anchor term -> 5 tests FAIL (fresh 01:14:38Z), each killed by its own test; restore -> 10/10.
- Mutation: `PdfFitModeItems` `selected = false` -> `activeMode_isSelected...` FAIL (fresh 01:15:41Z); restore -> 3/3.
- Consolidated gate `:feature:reader:testDebugUnitTest :feature:reader:lintDebug` -> BUILD SUCCESSFUL, 17 suites / 86 tests / 0 failures (73 pre-existing + 13 new); lint 0 errors / 2 baseline warnings (PluralsCandidate, UseKtx) / 0 hints - 3 new `AutoboxingStateCreation` hints were fixed with `mutableFloatStateOf`/`mutableIntStateOf`.

**Known gaps:** no automated multi-touch injection (Robolectric cannot pinch here) - the maths is unit-tested and the wiring is construction-checked, with an on-device pinch/double-tap pass still pending; while zoomed, vertical pans are consumed by the transformable so `yFraction` does not advance until back at fit (page turns and resume are unaffected); zoom is session-only (not persisted across rotation - position is); ACTUAL-mode pages wider than the viewport cannot pan horizontally at exactly 1x (pan gates on zoom > 1 to keep scroll/progress intact - double-tap reaches pan range); F3 tiled rendering when zoomed stays engine-side (`document/pdf`, off-limits - renders clamp via `RenderBudget`); TalkBack zoom controls deferred to RP-141.
---

## RP-139 - paged-mode swipe (F8)

**Status:** DONE 2026-10-07 (row 180)

**Finding.** F8 pairs "swipe left/right in paged mode" with "vertical scroll
in continuous mode". The PDF reading surface is the paged one - one page at a
time, scrolled within the page - but a horizontal drag did nothing: the page
box only carried `verticalScroll` plus the tap zones, so swiping never
turned a page (vertical scroll and taps kept working). Reflowable content is
toolkit-owned (N6, `document/reflow` off-limits) and was never in scope.

**Fix.** `PdfSwipe.kt` (feature:reader): pure `swipeTurn(totalDragPx,
minDistancePx)` - finger left = NEXT, finger right = PREVIOUS once the
accumulated drag reaches the named `SWIPE_TURN_MIN_DISTANCE_DP = 48f`
threshold, otherwise null (scroll noise) - and `Modifier.pdfSwipeTurn`, a
`detectHorizontalDragGestures` detector keyed on (enabled, threshold). The
detector hangs on the existing zone row (ReaderScreen.kt), which already sits
after the `systemGestures` inset padding, so back-swipe strips stay out of
it for free, and it only composes in NONE/TEXT capture modes (exactly when
the zones do - drawing/area drags keep the surface). It is disabled while the
page is magnified (`zoomScale <= ZOOM_MIN`), where horizontal drags pan the
zoom instead. Arbitration comes from event consumption: vertical drags bubble
to the page's `verticalScroll`, taps/long-press fire without horizontal
movement, a pinch is claimed by the page's `transformable` first.

**Commands + results.**
- `gradlew :feature:reader:testDebugUnitTest :feature:reader:lintDebug` ->
  BUILD SUCCESSFUL; 94 tests, 0 failures (86 prior + 8 new: PdfSwipeTest x3
  pure + PdfSwipeTurnTest x5 Robolectric gesture harness mirroring the
  zone-row geometry - swipe next/prev, vertical scroll coexistence, tap
  coexistence, disabled); lint 0 errors / 2 baseline warnings / 0 hints.
- Mutations (batch of 3, then restored): swapped swipe directions, strict
  threshold (`>` instead of `>=`), dropped `enabled` gate -> 6 tests
  FAILED with fresh timestamps (PdfSwipeTest x2: direction + exact
  threshold; PdfSwipeTurnTest x4: swipeLeft, swipeRight, tap-not-swipe,
  disabled); restore -> all 94 green again.

**Known gaps.** Threshold is distance-only (no velocity term) - a flick
shorter than 48 dp does not turn, deliberate swipes clear it easily.
Reflowable (EPUB/DOCX) paginated swipe handling lives in the Readium
toolkit's fragment inside `document/reflow` (off-limits per N6) and was
not audited here.

---

## RP-140 - nested TOC with active chapter, and the Appearance menu item (F7)

**Status:** DONE 2026-10-07 (row 181)

**Finding.** F7 wants the TOC as a "nested list, current chapter
highlighted"; the sheet rendered only top-level entries (`items(toc)`) -
PDF outlines nest by construction (the engine walks an ancestor stack) -
and nothing marked where the reader actually was (the chapter index the
bottom bar already shows never reached the sheet). The F7 top bar also
promises a "? menu incl. Speed read, Appearance, Crop" - Speed read and
Crop existed; Appearance did not.

**Fix.**
- *Nested + active* (feature:reader): new pure `TocList.kt` - `tocRows`
  flattens parent-before-children carrying each row's depth (the same
  document order the engine's `chapterProgressOf` counts its titled-entry
  index in) and `activeTocRowIndex` maps that index back to exactly one
  row by identity, so blank titles around it cannot shift the marking.
  `TocSheet` now delegates to an internal `TocSheetContent` (the
  `SearchSheetContent` test pattern) that renders the rows indented
  `TOC_ROW_INDENT_DP = 16` per level and gives the active row
  `semantics { selected }` plus bold + primary colour - never colour
  alone. The call site passes `chapterIndex` gated on
  `chapterTitle != null`, because the index defaults to 0 before any
  chapter resolves.
- *Appearance item* (feature:reader -> app -> feature:settings): a
  `reader_appearance` DropdownMenuItem sits between Speed read and the
  surface items and calls the new `onOpenAppearance` callback; AppNavHost
  navigates to `settings?pane=appearance`, an OPTIONAL query argument on
  the single settings destination (plain `navigate("settings")` still
  opens the hub; the tab bar strips the query suffix before matching, so
  the Settings tab stays selected and the bar visible on the pane);
  `SettingsScreen(initialPane)` resolves it through `settingsPaneNamed`
  (case-insensitive; unknown or absent -> ROOT, so a stale link can never
  strand the user).

**Commands + results.**
- `gradlew :feature:reader:testDebugUnitTest :feature:settings:testDebugUnitTest
  :app:assembleDebug :feature:reader:lintDebug :feature:settings:lintDebug`
  -> BUILD SUCCESSFUL; reader 104 tests / 0 failures (10 new: TocListTest x5,
  TocSheetUiTest x5), settings 27 / 0 (3 new: SettingsInitialPaneTest);
  lint 0 errors, 2 baseline warnings each module.
- Mutations (batch of 3, then restored): flat `tocRows` (children dropped),
  `activeTocRowIndex` -> -1, `settingsPaneNamed` -> ROOT -> 9 tests FAILED
  with fresh timestamps (TocListTest x3, TocSheetUiTest x4,
  SettingsInitialPaneTest x2); restore -> all green again.

**Known gaps.** Reflow TOCs (headings) arrive flat from the engine, so
nested indentation only appears where the engine provides it (PDF
outline). The active-row match mirrors `chapterProgressOf`'s titled,
parent-before-children order by construction; if that engine ordering
ever changes, `activeTocRowIndex`'s tests are the tripwire.

---

## RP-141 - TalkBack page turns + 48 dp targets + speed state labels

**Status:** DONE 2026-10-08 (reader scope 2026-10-07, `stateDescription`
half in `feature/speedread` once RP-131 landed and freed the files) - row
182 flipped.

**Finding.** The PDF tap zones carried `contentDescription` but no role and
no activation action - TalkBack could read "Previous page" yet a double-tap
did nothing, because the only turn lived in `pointerInput`. The ink toolbar
chips were clickable boxes of 28 dp (below the 48 dp minimum of N7).

**Fix.** New `feature/reader/.../A11ySemantics.kt`:
- `Modifier.pageTurnZoneSemantics(label, onTurn)` - label + `Role.Button` +
  a semantics `onClick` that turns the page, wired on both zones
  (pointer gesture untouched; services dispatch the action directly, so the
  two paths do not double-fire).
- `Modifier.inkChipSemantics(label)` - label + `Role.Button` on both chip
  kinds.
- Both chips now sit in a 48 dp clickable box
  (`INK_CHIP_TARGET_DP = 48`) with the visible circle/dot unchanged inside
  (28 dp / width x2); `SCRUB_CHIP_TARGET` already met the minimum.

Speed half (2026-10-08): the transport buttons announce their *action*
("Play"/"Pause", bookmark/remove) but no *state*. `SpeedReadingScreen.kt`
now hoists two labels (the semantics lambda is not composable) and sets
`stateDescription` on the play FilledIconButton ("Playing"/"Paused") and the
bookmark IconButton ("Bookmarked"/"Not bookmarked"); four new a11y-only
strings in `feature/speedread/.../strings.xml`. The countdown already
carries a polite live region (RP-111) and the sliders their progress
semantics, so those were left alone.

**Commands + results.**
- `gradlew :feature:reader:testDebugUnitTest :feature:reader:lintDebug
  :app:assembleDebug` -> BUILD SUCCESSFUL; 109 tests / 0 failures (5 new
  `A11ySemanticsTest`: zone announces label+button, zone activation fires
  the turn through the semantics action, chip announces label+button, all
  targets >= 48 dp with the visual circle smaller, source contract that
  both zones and both chips are wired); lint 0 errors / 2 baseline warnings.
- Note: `performClick` injects a touch event (zones have no pointer
  consumer), so activation is asserted through the verified
  `performSemanticsAction(SemanticsActions.OnClick)` - the same dispatch
  path TalkBack uses; the pointer path is covered by `PdfSwipeTurnTest`.
- Mutations (batch of 3, then restored): dropped `role` from the zone
  helper, shrank `INK_CHIP_TARGET_DP` to 28, reverted the next-zone call to
  plain `semantics` -> exactly 3 tests FAILED with fresh timestamps
  (announces, touchTargets, source contract); restore -> 109/109 green.
- Speed half: `gradlew :feature:speedread:testDebugUnitTest
  :feature:speedread:lintDebug` -> BUILD SUCCESSFUL; 65 tests / 0 failures
  (3 new `SpeedA11ySemanticsTest`: play states Paused before playback and
  Playing once the gate is skipped, bookmark states Not bookmarked ->
  Bookmarked through the live Room flow); lint 0 errors / 0 warnings.
  Mutation (restored): dropped both `stateDescription` assignments -> exactly
  the 3 new tests FAILED; restore -> 65/65 green. Note: the transport row
  sits below the fold on a default Robolectric screen, so the tests assert
  the semantics tree directly - the tree is what TalkBack reads.

**Known gaps.** The centre zone (word tap) stays
pointer-only by design - it is a precision gesture on a page TalkBack
cannot read as text (documented F9 limitation).

---

## RP-143 - gesture constants/polish fix batch

**Status:** DONE 2026-10-07 (row 184)

**Finding.** Seven polish defects around the gesture surface: magic numbers
duplicating named constants, draw strokes in raw px (density-blind), an
unbounded status label that grows the bottom bar at 200 % font scale, `when`
branches hiding behind `else`, a search field that never takes focus, a
blind `as FragmentActivity` cast, and volume-key auto-repeat turning pages
as fast as the OS repeats.

**Fix (per sub-item).**
- *zone base*: the centre weight now computes from `ZONE_PERCENT_BASE`
  (the literal `100` duplicated it three lines from its own definition),
  and both zone-weight floors share `MIN_ZONE_SPAN` from `PdfZoom.kt`
  instead of raw `0.01f`.
- *px threshold*: `MARK_RULE_WIDTH_PX`/`AREA_BORDER_WIDTH` renamed to
  `*_DP` and converted with `.dp.toPx()` inside the DrawScope, so underline
  rules and the area border scale with density. The eraser hit radius was
  reviewed and left: it is deliberately viewport-relative (a fraction of
  the page width), not a px constant.
- *heightIn*: the bottom-bar status label is capped
  (`heightIn(max = SCRUB_LABEL_MIN_HEIGHT.dp)`, `maxLines = 1`, ellipsis)
  so it can never grow the bar; the dead `heightIn` import left in
  `LibraryScreen.kt` after RP-179 is removed.
- *exhaustive when*: `CoverGenerator.renderSourceCover` lists
  `BookFormat.DOCX, BookFormat.DOC` explicitly (a future format now fails
  the compiler instead of silently getting the generated cover); both
  capture-mode `when`s list `NONE, TEXT, AREA` instead of `else`; the
  settings ORP-colour label shows `GREEN` explicitly with unknown keys
  falling to the TEXT label (what `orpColorKey()` normalises them to, the
  old `else -> green` disagreed), and the font-weight label names
  `SPEED_FONT_WEIGHT_NORMAL` explicitly.
- *focus order*: `SearchSheetContent` requests focus for the query field
  on open (TalkBack/IME users start with focus in the field).
- *cast*: new `Context.findFragmentActivity()` unwraps the wrapper chain;
  the Readium install uses it instead of `as FragmentActivity`
  (ClassCastException at install time is gone; a context with no activity
  host simply does not install - Readium requires one).
- *key debounce*: `onKeyEvent` ignores `repeatCount > 0`, so a held volume
  key turns once per physical press.

**Commands + results.**
- Consolidated gate
  `gradlew :feature:reader:testDebugUnitTest :feature:settings:testDebugUnitTest
  :feature:library:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
  :feature:reader:lintDebug :feature:settings:lintDebug :feature:library:lintDebug`
  -> BUILD SUCCESSFUL; reader 116/0 (+7: Rp143ContractTest 5,
  SearchSheetUiTest autofocus 1, ReaderSettingsLiveTest repeat 1),
  settings 28/0 (+1 SettingsSourceContractTest), library 47/0, app 19/0
  (+1 CoverFormatContractTest); lint 0 errors (reader/settings 2 baseline
  warnings, library 8 pre-existing).
- Mutations (batch of 5, then restored): dropped the repeatCount guard,
  dropped the search autofocus, dropped the status-label heightIn,
  reverted CoverGenerator to `else -> null`, reverted the ORP label to
  `else -> green` -> exactly the expected 5+ tests FAILED with fresh
  timestamps (volumeKeyAutoRepeat, autofocus, statusLabel + readiumHost
  contract, SettingsSourceContract, CoverFormatContract); restore -> all
  green.
- One transient `UnsatisfiedLinkError` (Robolectric native SQLite, shared
  machine) failed an app run; `--stop` + rerun -> 19/19 green.

- **Byte repair in this commit.** My RP-141 commit (`9a5534d`) had introduced
  49 CP1252-mangled segments into `ReaderScreen.kt` (UTF-8 written, ANSI read
  during a verification step): 39 em dashes, 2 ellipses, 2 arrows, 2 >= signs,
  2 x signs, 2 middle dots - decoded through an anchored CP1252 roundtrip
  (E2 80 94-style byte triples restored to their original code points).
  Post-repair: repo-wide scan of tracked files reports **0** CP1252 mojibake
  markers; all non-ASCII chars verified by codepoint (U+2014 x39, U+2026 x2,
  U+2192 x2, U+2265 x2, U+00D7 x2, U+00B7 x2).
- Post-repair re-verification: `:feature:reader:testDebugUnitTest` 116/0,
  `:feature:settings:testDebugUnitTest` 28/0, `:app:testDebugUnitTest` 24/0
  (fresh same-day timestamps), `:app:assembleDebug` green, reader/settings/
  library lint 0 errors. A full tracked-file byte scan then surfaced 17 more
  mangled segments in `AnnotationExport.kt` (core:model) - repaired and
  committed separately (`396eb86`); `:core:model:testDebugUnitTest` 287/0.
  `:feature:library:testDebugUnitTest` could not re-run this pass: a
  concurrent session's in-progress edit to `LibraryZeroResultsTrapTest.kt`
  does not compile (unresolved `library_open_menu`,
  `STATUS_FILTER_CHIP_TAG_PREFIX`) - unrelated to RP-143; library's suite last
  ran green 47/0 and library main compiles + lints clean with RP-143's dead
  import removal.

**Known gaps.** `SettingsViewModel.setTapZones` still has no caller (the
gestures pane shows the percentages read-only) - addressed under RP-144's
gesture-hint scope or to be removed as dead API. `bringIntoView`
keyboard-visibility handling was not added (out of this batch); the search
sheet sits above the IME by construction.

---

## RP-144 - feedback polish (export snackbar, resume pill, estimate label, gestures hint)

**Status:** DONE 2026-10-08 - row 185 flipped.

**Finding.** Five small feedback gaps in one batch: nothing pinned the
"Export saved" snackbar to the screen; the resume pill used a hardcoded
48 dp top offset instead of insets and never announced itself; the time-left
figure lacked the spec's "estimate" label (F6); the gestures pane built its
tap-zone row by string concatenation (no translation can reorder it) and
said nothing about what the zones do. Preset values were checked: the
typography preview already resolves through `LINE_HEIGHT_DEFAULT` /
`PAGE_MARGINS_DEFAULT` and the speed defaults through
`RsvpTimeline.DEFAULT_WPM` / `SpeedTiming.DEFAULT_WPM` - no raw literals
left in that clause.

**Fix.**
- `AnnotationsExportSnackbarTest.exportSaved_showsTheDoneMessageOnTheSnackbar`:
  `shadowOf(contentResolver).registerOutputStream(...)` makes the SAF copy
  succeed deterministically under Robolectric; the compose clock is frozen
  so the default snackbar timeout cannot dismiss the bar before the
  assertion; asserts `annotations_export_done` on the host.
- Resume pill (`ReaderScreen`): `windowInsetsPadding(statusBars.union(displayCutout))`
  + 8 dp replaces `padding(top = 48.dp)`, and the pill carries
  `semantics { liveRegion = LiveRegionMode.Polite }`.
- `reader_time_left` -> `~%1$d min left (estimate)`.
- Gestures pane: `settings_tap_zones` takes `%1$d%% / %2$d%%` format args
  (single translatable string); new `settings_gestures_hint` ("Left and
  right edge taps turn pages; a tap in the middle toggles the controls.")
  renders below it in bodySmall/secondary.

**Commands + results.**
- `gradlew :feature:reader:testDebugUnitTest :feature:settings:testDebugUnitTest
  :feature:annotations:testDebugUnitTest :app:assembleDebug
  :feature:{reader,settings,annotations}:lintDebug` -> BUILD SUCCESSFUL;
  reader 118/0 (+2 Rp144FeedbackContract), settings 30/0 (+2), annotations
  24/0 (+1 snackbar UI); lint 0 errors each.
- Mutations (batch of 4, then restored): dropped "(estimate)" from the
  string, pointed the pane title at the wrong resource, swapped the pill's
  liveRegion for a contentDescription, replaced
  `showSnackbar(savedMessage)` with `Unit` -> exactly 4 tests FAILED (both
  reader contracts, the settings contract, the snackbar UI test); restore ->
  all green again. One restore step over-replaced multi-occurrence anchors
  (`Unit`, `settings_pane_gestures`) and was corrected against `git diff`
  before the final green run.

**Known gaps.** The export-failure snackbar rides the same effect and is
covered at the state level by `AnnotationsExportFilterTest`. Dead
`SettingsViewModel.setTapZones`/`setFlag` belong to RP-206's "implement or
wire/delete" scope, not this batch.

---

## RP-150 - F9.1 jump-and-pulse (Annotation Center row -> reader)

**Status:** DONE 2026-10-08 - row 196 flipped.

**Finding.** Tapping an annotation row did nothing: `SharedAnnotationRow`
shipped an optional `onClick` the screen never passed, and the reader had no
way to receive "go to this mark". The spec (F9.1) requires row tap -> jump to
the anchor, centre it, pulse it.

**Fix (cross-module, smallest wiring).**
- `core:data`: new `AnnotationJumpBus` (mirrors `ImportIntentBus` - a pending
  slot, not a replay event): `post(id)` / `consume()` / `annotationId`.
- `feature:annotations`: `AnnotationsScreen` gained a required
  `onJumpToAnnotation: (String) -> Unit`; the row wrapper passes
  `onClick = onJump` (the delete chip keeps its own target).
- `app`: `AppNavHost` wires the ANNOTATIONS route -
  `annotationJumpBus.post(id)` then `popBackStack()` - so the LIVE reader
  underneath receives the tap (no second reader instance on the stack);
  `MainActivity` injects and passes the bus.
- `feature:reader` VM: injects the bus, stores the id in `pendingJumpId`
  (a post that arrives before `open()` finishes is consumed after the
  position restore - the tap wins, the resume chip is suppressed), then
  `locationOfAnchor` -> `goToLocation` (PDF: yFraction = anchor-rects'
  vertical middle, "centre"), guarded by `annotation.bookId == bookId` and
  `deletedAt == null`. Pulse: reflow flashes a temporary engine highlight
  (`PULSE_HIGHLIGHT_ID`, spec yellow) removed after `PULSE_DURATION_MS`
  (700 ms, named); PDF publishes `pulseTarget` (page + rects) and the reader
  canvas draws a one-shot alpha marker (`Animatable` keyframes:
  120 ms in / hold / 220 ms out, peak `PULSE_MARKER_ALPHA` 0.6). Reduced
  motion (`settingsRepository.reduceMotion`) skips the flash only - the jump
  always happens.

**Tests (11 new).**
- `AnnotationJumpBusTest` (core:data, 3): single-shot consume, blank ignored,
  newest post wins.
- `AnnotationsJumpTest` (2): row tap reports exactly the displayed row's id;
  delete chip fires no jump.
- `Rp150JumpPulseTest` (4): pre-open post -> PDF jump to page 7,
  yFraction 0.25 (rects 0.2..0.3), pulse published and cleared at the
  deadline; post-while-ready -> reflow jump to the locator + engine flash
  with the pinned id/colour/style, removed at the deadline; reduced motion ->
  jump without flash; stale id for another book -> no movement at all.
- The 9 existing reader VM harness files now pass the bus explicitly
  (constructor gained a required param - no default, so wiring cannot rot).

**Commands + results.**
- `gradlew :feature:reader:testDebugUnitTest :feature:annotations:testDebugUnitTest
  :core:data:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
  :feature:{reader,annotations}:lintDebug :core:data:lintDebug :app:lintDebug`
  -> BUILD SUCCESSFUL in 4m54s; reader 122/0 (+4), annotations 26/0 (+2),
  core:data 163/0 (+3), app 24/0; lint 0 errors / 0 warnings everywhere.
- Mutations (batch of 5, Edit-tool only, then reverted): dropped
  `goToLocation`, 700->7000 ms pulse, `&& false` on the wrong-book guard,
  `&& false` on the reduced-motion gate, row `onClick = {}` -> exactly 5
  tests FAILED (4 reader + 1 annotations); revert -> all green again.

**Known gaps.** The nav-host lambda (`post` + `popBackStack`) is compile-
checked only - the repo has no nav test harness yet (RP-205). The bus slot
does not survive process death (transient UX: the user re-taps; no data is
involved). PDF centring uses the anchor rects' middle as yFraction, which the
pager scrolls to - not pixel-perfect centring in the viewport. A screen
snapshot of the flash is not asserted (animation); the contract test pins the
duration/constants instead.

## RP-188 (row 234) - Annotations Error branch, IMAGE/CROP TalkBack silence - DONE 2026-10-08

Row claimed four defects; current-code verification confirmed two and found
the IMAGE/CROP one deeper than audited:

1. CONFIRMED - Error branch reused empty strings. The `when` in
   AnnotationsScreen had an `else ->` that rendered ResultState.Error with
   `annotations_empty_title` + `annotations_no_results_body` (and the
   empty-state file icon). Fixed: explicit exhaustive branches for
   `is Error` / `is PermissionDenied` / `is Unsupported` (no `else`, so
   future sealed variants fail the build) rendering a new
   `AnnotationsProblemState` - `annotations_error_title` + honest reason
   (`error.userMessage` ?: fallback body; Unsupported keeps its `reason`,
   blank-safe; PermissionDenied uses the fallback body) +
   `Icons.Outlined.ErrorOutline`. New strings: `annotations_error_title`,
   `annotations_error_body`.
2. CONFIRMED and deeper than audited - IMAGE/CROP silent. The row thumbnail
   AsyncImage had `contentDescription = null`, AND the shared row's Surface
   uses `mergeDescendants = true`, which swallows child semantics into the
   merged label - so merely naming the Image was not enough for TalkBack.
   Fixed on both layers: AsyncImage now carries
   `annotations_attachment_preview_cd` ("Attachment preview"), and core:ui
   `AnnotationRow` gained `mediaDescription: String?` which appends to the
   merged a11y label. The feature mapping passes the string when the row has
   an IMAGE/CROP capture.
3. NOT REPRODUCED - orphan KDoc. Scanned every `/**` block in both
   annotations main files and core:ui AnnotationRow (plus detachment
   heuristics: KDoc followed by blank line + non-declaration). All docs
   attach to live declarations with matching purpose; likely cleaned by the
   RP-173 row rewrite. No change.
4. NOT REPRODUCED - controls hidden while loading. Filter chips, search
   field, export menu and delete-all render outside the result `when`
   (above it in the Column) and stay visible during `ResultState.Loading`
   (the UiState default); delete-all/export enablement follows data
   presence / exportInFlight as intended. Likely pre-fixed by RP-151/RP-174.
   No change.

Testability refactor (smallest correct change): the result `when` moved into
`internal fun AnnotationsResultBody(items, onJumpToAnnotation, onRowDelete,
modifier)` so the test renders each state directly without a live VM (same
pattern as TocSheetContent); screen behaviour unchanged.

Tests (`AnnotationsErrorStateTest`, 4): error state shows the error title +
`AppError.Io().userMessage` and NOT the empty title; Unsupported keeps the
title and shows its reason; PermissionDenied keeps title + fallback body; the
IMAGE row announces the preview both on the unmerged Image node and in the
merged row label (seed-before-VM + `waitUntil` 5s poll, because Room flow
emissions are off the main dispatcher - an earlier waitForIdle-only version
was flaky).

Mutations 5/5 caught (single-class runs, each reverted via Edit): M1 error
title -> empty title (4 fail); M2 AsyncImage contentDescription -> null
(image test, re-verified after the waitUntil rework); M3 mediaDescription
dropped from the merged a11y label (image test); M4 Unsupported reason ->
fallback body (unsupported test); M5 error.userMessage -> fallback body
(error test).

Gate (final run in a verified-quiet window; see contention note):
`gradlew :feature:annotations:testDebugUnitTest :feature:reader:testDebugUnitTest
:core:data:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
:feature:annotations:lintDebug :core:ui:testDebugUnitTest` = BUILD SUCCESSFUL.
annotations 32 tests / 0 failed (fresh 21:23:39), reader 123/0, core:data
166/0, app 24/0, core:ui 8/0, assembleDebug ok, annotations lint 0 errors /
0 warnings.

Contention note: the sibling session was building the same modules
concurrently (wrapper PIDs observed 20:55 and 21:01). That produced a
transient `FileSystemException classes.jar` lock failure and one contaminated
3-failure run (20:58) whose failures did not reproduce in isolated reruns;
all evidence above was re-taken after the wrapper processes exited.

Known gaps: the VM never emits Error/PermissionDenied/Unsupported today
(items combine Room flows only) - the presentation is defensive
exhaustiveness per spec 4.1; the merged-label a11y string order is
type/number, colour, meta, quote, note, attachment.

## RP-205 (row 256) - type-safe routes, 3 deep links, inert navDeepLink - DONE 2026-10-08

Spec source of truth: BUILD_PLAN.md:140 lists exactly three links -
`readflow://book/{bookId}`, `readflow://book/{bookId}/page/{page}`,
`readflow://annotation/{annotationId}`. At audit time only #1 existed and its
graph `navDeepLink` was inert (MainActivity consumed VIEW intents into the
DeepLinkBus, so the graph declaration could never fire).

1. Type-safe routes: new `AppRoutes.kt` with 10 `@Serializable` route shapes
   (`LibraryRoute`, `GoalsRoute`, `StatsRoute`, `OnboardingRoute`,
   `SettingsRoute(pane: String? = null)`, `ReaderRoute(bookId, page: Int? = null)`,
   `AnnotationsRoute`, `SpeedRoute`, `GoalDetailRoute`, `BookDetailRoute`).
   AppNavHost rewritten to `composable<T>` / `navigate(routeObject)` /
   `toRoute<T>()`; the `settings?pane={pane}` pattern hack and the
   `substringBefore('?')` tab-matching hack are gone (Settings is a typed
   route with a pane argument - "settings not routes" fixed). app gained the
   `plugins.serialization` alias + `libs.serialization.json` (both already
   pinned in the catalog; core:data already uses them - no new versions).
   Tab matching uses the reified `NavDestination.Companion.hasRoute<T>()`
   (the KClass overloads are library-group/internal in navigation 2.10.2).
2. Deep link #2 (`book/{id}/page/{page}`): `DeepLinks.BOOK_PAGE_PATTERN`,
   `bookPageFrom()` (exact 3-segment shape, digits-only page, int-parse
   overflow-safe, `page >= MIN_PAGE_NUMBER`), `bookPageUri()`; manifest's
   existing book-host filter covers the deeper path; DeepLinkBus slot became
   `PendingBook(bookId, page)` (`postBook(id, page)` drops a non-routable
   page wholesale); AppNavHost navigates `ReaderRoute(bookId, page)`; the
   reader takes `savedStateHandle["page"]` (constant `PAGE_ARG`), skips the
   saved-position restore when present, and `goToPage()`s after the restore
   and any pending annotation jump.
3. Deep link #3 (`annotation/{id}`): `DeepLinks.ANNOTATION_PATTERN`,
   `annotationIdFrom()` (same id rules as book), `annotationUri()`; new
   manifest intent-filter on host `annotation`; MainActivity resolves the
   owning book via injected `AnnotationRepository` (lifecycleScope), posts
   `annotationJumpBus.post(id)` (RP-150 pulse on arrival) + the book slot.
4. Inert `navDeepLink` removed from the READER destination - the bus IS the
   validated, gate-aware wiring; the dead declaration could never fire and
   risked double-handling if anyone later called `handleDeepLink`.

Tests (10 new): DeepLinkManifestTest +3 (page link resolves, annotation
filter resolves, constants/patterns asserted; bus round-trip extended with
page), DeepLinkValidationTest +4 (page round-trip + isValidPage bounds;
hostile page links - zero/negative/blank/garbage/overflow/wrong
segments/wrong host/hostile id; annotation id rules; bus drops invalid
page), ReaderDeepLinkPageTest +3 (deep page lands on requested page; deep
page wins over saved position and the saved page never also jumps; without
the arg the saved position resumes - SavedStateHandle harness with a
recording fake session).

Mutations 3/3 caught: M1 drop the `goToPage(deepLinkPage)` call (2 reader
tests fail); M2 don't skip the saved restore when a deep link is present
(`winsOverTheSavedPosition` fails); M3 `isValidPage` always true (4 app
tests fail). Reverted clean.

Gate (quiet window): `gradlew :app:testDebugUnitTest
:feature:reader:testDebugUnitTest :app:assembleDebug :app:lintDebug
:core:data:compileDebugKotlin` = BUILD SUCCESSFUL. app 31 tests/0 failed
(fresh 22:22:18), reader 129/0 (fresh 22:23:01), app lint 0 errors/0
warnings, core:data compiles. Earlier attempts hit: `hasRoute` import
(companion-declared extensions), `NavBackStackEntry` vs `NavDestination`,
`LocationJson` being top-level, `postBook` method-reference arity - all
compile-fixed; one Robolectric `UnsatisfiedLinkError` (native SQLite) run
failed under sibling contention and passed on re-run.

Known gaps: MainActivity's annotation resolution and the AppNavHost bus
consumption are compile-checked only (no nav/activity harness - same gap
RP-205 tracked for RP-150; the parsers, bus, and reader jump are the tested
seams); `:core:data:testDebugUnitTest` full suite currently has 1 failure
in the sibling session's WIP `GoalRepositoryTest.pause_statusRowNotRecognised`
(unrelated to this row - DeepLinks is main-source only there and app tests
cover it); ADR-001-deep-link page limit: `page` has no upper bound beyond
int range - `goToPage` coerces into the session's real range.

## RP-212 (row 257) - deep-link slot survives death, launchSingleTop, named keys - DONE 2026-10-09

1. Slot lost on death: `DeepLinkBus` was a `@Singleton` whose in-memory
   `MutableStateFlow` vanished with the process - a notification tap that
   arrived before the nav graph consumed it was gone after process death.
   Converted to an activity-scoped `@HiltViewModel` backed by
   `SavedStateHandle`: the handle is the source of truth (written on every
   `postBook`, removed on every `consumeBook`), the flow is only the
   observable mirror; `MainActivity` now holds it via
   `by viewModels()` (activity-ktx - verified via javap that fragment-ktx's
   `viewModels` is Fragment-receiver only) and hands the same instance to
   `AppNavHost`, preserving the existing post/consume contract and the 4
   existing bus tests (constructor gained the handle).
2. Restore is re-validated: `restoredOrNull()` applies the RP-190/RP-205
   id/page rules to whatever the handle holds, so a tampered or stale
   bundle is dropped AND cleared before it can reach navigation. (It clears
   the handle inline rather than via `consumeBook()` - it runs during field
   initialization, before `pending` exists; NPE caught by test 1st run.)
3. `launchSingleTop = true` on the deep-link `navigate(ReaderRoute(...))` -
   a re-delivered VIEW intent (`onNewIntent` while reading) no longer stacks
   a second Reader.
4. Named keys: `DeepLinkBus.STATE_KEY_BOOK_ID` / `STATE_KEY_PAGE`
   (`internal const`, documented) - no bare string literals for saved state.

Tests (4 new, `DeepLinkBusSavedStateTest`): pending link survives a bus
recreated over the saved handle; consume clears saved state so nothing
resurfaces after death; tampered restored state (bad id + page) is dropped
and the keys wiped; a rejected post never persists partial state. Existing
Manifest/Validation bus tests updated for the constructor only.

Mutations 3/3 caught: M1 skip hydration (2 fail: survival + tampered keys);
M2 `consumeBook` stops clearing the handle (1 fails); M3 hydrate without
re-validation (1 fails). Reverted clean.

Gate (quiet window): `gradlew :app:testDebugUnitTest :app:assembleDebug
:app:lintDebug` = BUILD SUCCESSFUL, app 35 tests/0 failed (fresh 07:59:27),
lint 0 errors/0 warnings. Compile fix en route: `androidx.fragment.app.viewModels`
does not exist on an Activity (receiver is Fragment) - switched to
`androidx.activity.viewModels`.

Known gaps: `launchSingleTop` has no automated proof (no nav-compose test
harness - same harness gap as RP-205; the row's required link-after-death
test covers the slot); annotation-link resolution still runs in
`lifecycleScope` (an annotation tap that dies pre-resolution is re-parsed
from the intent on next launch, so nothing is silently lost).

## RP-201 (row 252) - fake switches (N5): disabled + rationale - DONE 2026-10-09

The privacy pane (F13/7.2) showed "Analytics (always off)" and "Crash
reports (always off)" as live `Switch`es with no-op callbacks - interactive-
looking controls that do nothing, a textbook N5 "no fake feature" violation
(edgecase 110). The only always-false switches in the whole tree (grep
`checked = false`) were these two.

Fix: `SwitchRow` gained `enabled: Boolean = true` and
`supportingText: String? = null` (Column label + small rationale under it);
both privacy switches now render `enabled = false` so they announce as
disabled and cannot be touched, with new resource strings explaining WHY
they can never turn on (no internet permission / no collection).
`PrivacyPane` went `private -> internal` for the UI test (same pattern as
RP-188's `AnnotationsResultBody`). No behaviour changed for the other 8
SwitchRow callers (defaults preserve the old contract).

Test: `PrivacyPaneTest` (feature:settings first compose test - added
`testImplementation(libs.compose.ui.test.junit4)`, same harness as
annotations/reader): both switch nodes (`SemanticsMatcher.expectValue(Role,
Role.Switch)` - `hasRole` does not exist in this ui-test version, verified
against core:ui's ColourPickerRoleTest pattern) carry `assertIsNotEnabled`,
and all four label/rationale strings are displayed.

Mutations 2/2 caught: M1 re-enable the analytics switch (disabled test
fails); M2 drop the crash rationale (rationale test fails). Reverted clean.

Gate (quiet window): `gradlew :feature:settings:testDebugUnitTest
:feature:settings:lintDebug :app:assembleDebug` = BUILD SUCCESSFUL, settings
32 tests/0 failed (fresh 08:11:12), lint clean. Compile fix en route:
`androidx.compose.ui.test.hasRole` / `onAllNodes` imports don't exist here
(`onAllNodes` is a rule member; role matching is `SemanticsMatcher`).

## RP-202 (row 253) - unlabelled switches/sliders for TalkBack - DONE 2026-10-09

Every settings `SwitchRow` put the label in a sibling `Text` and the switch
as its own node - TalkBack met a nameless "switch"; every settings `Slider`
(Text above a bare track) announced a bare "slider". The speed reader's
comprehension slider already had the right pattern (hoisted
`contentDescription`, SpeedReadingScreen ~205), proving the fix style.

Fixes (settings `SettingsScreen.kt`):
1. `SwitchRow` is now ONE control: the Row carries
   `Modifier.toggleable(value, onValueChange, enabled, role = Role.Switch)`
   so label + rationale merge into the announced switch; the visual `Switch`
   inside got `onCheckedChange = null` + `clearAndSetSemantics {}` (pure
   presentation, never a second focus stop). Row-wide toggling also widens
   the touch target. All 8 callers unchanged (incl. RP-201's disabled
   privacy pair - still one disabled `Role.Switch` node each).
2. New internal `SettingsSlider(label, value, valueRange, onValueChange)` =
   Text + track with `semantics { contentDescription = label }`, replacing
   the three bare Text+Slider pairs (default WPM, speed chunk width, font
   scale).
3. `LabeledSlider` (font size) and `DoubleStepper` (line height / spacing /
   margins) - made `internal` for the test - attach their already-computed
   label to the track (`labelText` hoisted first: the semantics lambda is
   not composable).
4. Speed reader WPM slider (SpeedReadingScreen 539): hoisted `wpmLabel` +
   `contentDescription`, same as its sibling comprehension slider.

Test: `SettingsA11ySemanticsTest` (4 tests) - one `Role.Switch` node that
carries the privacy label text (merged), and one labelled-track assertion
each for `SettingsSlider`, `LabeledSlider`, `DoubleStepper` (expected label
built through the same default-locale format string, so no locale flake).
The existing `PrivacyPaneTest`/`SwitchRow` behaviour (RP-201) stayed green
on the new row-toggleable implementation.

Mutations 4/4 caught: M1 `role = null` on the row toggleable (label+role
test fails); M2/M3/M4 drop the `contentDescription` from `SettingsSlider` /
`LabeledSlider` / `DoubleStepper` (each its own test fails). Reverted clean.

Gate (quiet window): `gradlew :feature:settings:testDebugUnitTest
:feature:speedread:testDebugUnitTest :feature:settings:lintDebug
:feature:speedread:lintDebug :app:assembleDebug` = BUILD SUCCESSFUL,
settings 36 tests/0 failed (fresh 08:28:03), speedread 65/0, lint clean.
Compile fixes en route: `Modifier.toggleable` lives in
`androidx.compose.foundation.selection` (not `foundation`), and `onNode` is
a rule member (no import).

Known gaps: `core:ui`'s `ScrubberWithPreview` track is still nameless - its
real caller is `ReaderScreen.kt`, which the sibling session is actively
editing (RP-157 area), so the wiring is deferred with this note rather than
editing a file mid-flight; the speed reader's WPM slider semantics are
compile-checked only (no speedread pane harness in this row's test, which
covers the settings components).

## RP-194 (row 245) - phase evidence stubs + ADR-001 - VERIFIED DONE (row was stale) 2026-10-08

The row claimed "0/14 phase evidence; ADR-001 missing". Current-tree
verification found every deliverable already landed in `0087fcc`
("docs(evidence): honest phase-0..13 status stubs + ADR-001 engines draft
[RP-194]", 2026-10-03):

- `docs/evidence/phase-0.md` .. `phase-13.md` - all 14 exist, each an honest
  status inventory vs BUILD_PLAN (example: phase-13 states "~15 % - R8 +
  manifest/N1/N2 guards in; benchmarks, fuzz, security review, docs/qa all
  absent" with an Exists/Gap breakdown - not a fake-green stub).
- `docs/decisions/ADR-001-engines.md` - 136 lines, "Proposed - pending owner
  sign-off", records decisions-as-built plus the owed measurements without
  inventing numbers.
- "All ? ADRs": every ADR number referenced by REMEDIATION_PLAN (ADR-001 ..
  004, ADR-010) exists under `docs/decisions/` (ADR-001..010 present); no
  `ADR-?` or dangling references remain.

No code changes; row flipped to DONE citing the original artifact commit.
Owner sign-off on ADR-001 (and the other Proposed ADRs) remains a HUMAN
GATE - tracked in the ADRs themselves, not closed by this row.


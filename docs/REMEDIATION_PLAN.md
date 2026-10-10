# ReadFlow Remediation Plan — 212 Fix Phases

> Source: full production audit (6 module audits, ≈212 findings). Raw findings (≈226) were
> de-duplicated across audits (14 overlaps: `ON_TRACK` threshold, `everyNDays`, target-met skip,
> D9 ADR, WebView hardening, GeneratedCover overflow, …) and bundled findings split — this
> register holds **exactly 212 phases**, one issue per phase.
>
> Status legend: `TODO` → `IN_PROGRESS` → `DONE` (evidence in `docs/evidence/remediation.md`).

## Execution contract (every phase)

1. **Order is dependency-safe** — waves A→F run in sequence; intra-wave phases are independent unless a *Dep* is listed.
2. **Per-phase loop:** inspect affected module → write/adjust test first for pure logic (AGENTS rule 7) → smallest correct edit (rule 12: preserve public contracts, no rewrites) → `./gradlew assembleDebug testDebugUnitTest lint` → fix warnings introduced → conventional commit `fix(Fx.y): … [spec-ID]` → evidence line.
3. **Line numbers are as-audited** — re-locate by symbol name; they shift as earlier phases land.
4. **⚖ = owner decision** before execution (changes user-visible behavior or spec text).
5. **Nothing is deleted** except grep-verified dead code listed in the phase.
6. A wave cannot start until the previous wave's `testDebugUnitTest` is green and committed.

**Cross-wave dependencies:** 028←037 · 047←089/132 · 051←116 · 033←193 · 021/048←199 · 002←088 · 178 needs 004's `androidTest` setup.

---

## WAVE A — `core:data` (RP-001…030) — data safety first

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-001 | BLOCKER | `SessionRecorder.kt` clock mix (`nanoTime` → ledger built from `currentTimeMillis`) | One clock domain everywhere; add `SessionRecorderTest` asserting `activeMs>0` | new unit test + full data tests | DONE |
| RP-002 | HIGH | `BookImporter.kt` sniff/insert failure orphans; no sweeper | try/finally delete target; startup orphan sweeper (`*.tmp`, unreferenced `books/*`) | kill-mid-import test (F1.2 AC) | DONE |
| RP-003 | HIGH | `BookImporter.kt` size cap + free-space gated on `size != null` | Enforce `maxBytes` incrementally in `FileStore.copyWithHash`; unconditional free-space check | cap + no-SIZE-provider tests | DONE |
| RP-004 | HIGH | `core/data/build.gradle.kts` + `MigrationTest.kt` non-compiling, v1→v2 only | Add `androidTestImplementation` + runner; tests 1→4, 2→3, 3→4; CI `assembleAndroidTest` | `:core:data:assembleAndroidTest` | DONE |
| RP-005 | HIGH | `ReminderWorker` title/body/visibility/Read-now ≠ F12.4 | "Reading time", `pages A → B (≈min)`, `VISIBILITY_PRIVATE`, Read-now deep link | notification test | DONE |
| RP-006 | HIGH | `ReminderWorker` no skip-if-target-met; no "Goal updates" channel | Skip when met; add low-priority channel | worker skip/fires tests | DONE |
| RP-007 | HIGH | `RECEIVE_BOOT_COMPLETED` never declared; TIME/TIMEZONE delivery unverified | Declare permission (ADR-002 addendum); verify broadcast delivery | receiver test + manifest grep | DONE |
| RP-008 | HIGH | `AnnotationRepository` numbers filtered subsets; `get()` returns 0 | Number unfiltered list then filter; never emit 0 | repo tests (filter/search/one) | DONE |
| RP-009 | HIGH | `BackupManager` MERGE silently drops sha256-collision books | Reconcile by `sha256` (reuse local id); count actual changes | `BackupManagerTest` collision | DONE |
| RP-010 | HIGH | `BackupManager` preview extracts media into live dir; sweep-all export | Stage in temp dir; clean on dismiss; export only referenced media | overwrite/cancel tests | DONE |
| RP-011 | MED | REPLACE restore purges rows but not files | Delete purged rows' files/covers/converted/media | restore-replace file test | DONE |
| RP-012 | MED | Restore never re-arms reminders | Call `ReminderChainRepairer.rescheduleAll()` after restore | restore test | DONE |
| RP-013 | MED | `SettingsBackup` carries 11/30 settings | Serialize all fields; drift-failing round-trip test | round-trip test | DONE |
| RP-014 | MED | `BackupPreview` holds full DB JSON twice in UiState | Keep staged file path | preview test | DONE |
| RP-015 | MED | `removeBookCompletely` unguarded `File.delete`, no `@Transaction` | Canonical app-private guard + transaction | guard test | DONE |
| RP-016 | MED | `CollectionDao.delete` leaves `collection_books` orphans | Delete junction rows | DAO test | DONE |
| RP-017 | MED | `fallbackToDestructiveMigrationOnDowngrade()` wipes on downgrade | Refuse-to-open + message | downgrade test | DONE |
| RP-018 | MED | `IndexScheduler` drops `requestIndexing` while RUNNING | Loop/APPEND until no PENDING | scheduler test | DONE |
| RP-019 | MED | `ImportWorker` no cancel; swallows `CancellationException` | Real cancel path; rethrow CE | worker cancel test | DONE |
| RP-020 | MED | `GoalRepository` goal+reminder multi-write without transaction | `@Transaction` | failure-injection test | DONE |
| RP-021 | MED | `everyNDays` stored but never consumed | Scheduling consumes it | engine+worker tests | DONE |
| RP-022 | MED ⚖ | D10 deviation: WorkManager vs AlarmManager undocumented; `preciseTime` dead | ADR addendum; wire or delete `preciseTime` | ADR present | DONE |
| RP-023 | LOW | 8 dead members (`formatOf`, `countBefore`, `BookRepository.delete`, `deleteQuietly`, `longListToJson`, `enabledOnce`, `lastNanos`, unused `BookDao.count`) | Remove (grep-verified first) | build + tests | DONE |
| RP-024 | LOW | No `deletedAt` indices; `observeAll` loads `locationJson` everywhere | Add indices; project columns | plan-query check | DONE |
| RP-025 | LOW | `FileStore` `init { mkdirs() }` runs on main at injection | Lazy/IO init | init test | DONE |
| RP-026 | LOW | Receivers: bare scope, no catch | `SupervisorJob` + catch | throw-injection test | DONE |
| RP-027 | LOW | `markFired` set even when nothing posted | Only when posted | permission-denied test | DONE |
| RP-028 | LOW Dep 037 | `ReminderScheduler` uses DST-unsafe `minutesUntilNext` | Switch to `nextOccurrenceAfter` | DST test | DONE `38e7ce6` (delay is DST-safe and clock-read once; no WM-level test) |
| RP-029 | LOW | `AnnotationPdfExporter.ensureRoom` may clip tall images | Clamp to content box | exporter test | DONE |
| RP-030 | LOW | 4 lint warnings (`UsableSpace`, `UseKtx` ×3) | Fix | `lintDebug` clean | DONE |

## WAVE B — `core:model` (RP-031…065) — pure logic, test-first

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-031 | BLOCKER | `GoalEngine.qualifies` fixed 10-min threshold | `threshold = min(goalMinutes ?: 5, 5)` | counterexample test (7 min vs 10-goal) | DONE `08a2aeb` |
| RP-032 | BLOCKER | `currentStreak` ignores reading-day mask | Add `daysMask`; unselected days skipped | weekday-mask test (10 not 0) | DONE `1074b24` |
| RP-033 | BLOCKER | No `longestStreak` anywhere | Implement (+ wire in RP-193) | streak suite (month/DST/midnight) | DONE `e66e76d` (wired by RP-193) |
| RP-034 | BLOCKER | `ON_TRACK` unreachable (`threshold 0`), plan-exact = AHEAD | Threshold = one day's target; `AHEAD(+n)/ON_TRACK/BEHIND(−n)` | four-state tests | DONE `6ab9384` |
| RP-035 | BLOCKER | §6.1 delay formula wrong; two engines disagree | Single multiplicative engine; delegate/delete other | spec-value tests (576 ms case) | DONE `dfca8f6` |
| RP-036 | HIGH | "today counts only if unmet" comment-only | `todayTargetMet` input | already-met AC test | DONE `d9cccd4` |
| RP-037 | HIGH | `minutesUntilNext` DST-unsafe (production path) | DST-safe via `nextOccurrenceAfter`; injectable clock | DST tests; feeds 028 | DONE `38e7ce6` |
| RP-038 | HIGH | `rollingWpm` = 10 *lowest*, not last 10 | Slice chronological tail before median | 12-session counterexample | DONE `ebcac9b` |
| RP-039 | HIGH | `orpIndex` wrong buckets (+ test asserts wrong value) | Spec bucket table; fix test | all-bucket table test | DONE `e1a29c4` |
| RP-040 | HIGH | F11 timeline controls absent | countdown, sentence/paragraph-step, context-window APIs | timeline tests | DONE `07d5fe0` |
| RP-041 | HIGH | Tokenizer: ASCII whitespace, no abbreviations, clause dead, Token fields missing | Unicode whitespace, abbreviation/decimal exclusion, clause live, `sentenceIndex`+`locatorOrOffset` | NBSP/`Mr.`/`3.14` tests | DONE `6f94a28` |
| RP-042 | HIGH | `calculation` not pause-aware (ADR-003 intent) | Pause inputs as in `pace` | paused-goal counterexample | DONE `bfed43c` |
| RP-043 | MED | 366-day guards truncate *results* | Bound iterations, not results | >366-day test | DONE `cd4c67f` |
| RP-044 | MED | `RenderBudget.MIN_SCALE` breaches `MAX_PAGE_PIXELS` | Clamp pixels after floor; fix test | poster 20 000² test | DONE `6bb1911` |
| RP-045 | MED ⚖ | D9 global vs per-type numbering, no ADR | ADR-004 + spec erratum | ADR; numbering tests green | DONE `bf11f50` |
| RP-046 | MED | HTML export missing; JSON lacks `pageLabel`/`displayNumber` | HTML exporter; round-trip fields | 4-format round-trip | DONE `f63f24f` |
| RP-047 | MED | `AppError` hardcoded English (Dep RP-132/089) | Message keys + args | compile + sweep | TODO |
| RP-048 | MED | `everyNDays` evaluation helper | Pure helper | engine tests | DONE `eae6436` |
| RP-049 | MED | today-met + `lastFiredAt`-today guards | `shouldFire(reminder, today)` | max-one-per-day tests | DONE `5780226` |
| RP-050 | MED ⚖ | `PauseLevel` setting never applied | Apply in playback or delete dead API | playback tests | DONE `3e61eef` |
| RP-051 | MED | Presets wrong (4×WPM, no grouping) | `(wpm, wordsPerChunk)` pairs; 150…1500 + 4 readability | preset tests | DONE `780f84b` |
| RP-052 | MED | `UniquePages` credits without forward entry | Require forward entry + ≥3 s | both-direction cases | DONE `39b74e3` |
| RP-053 | MED | `core:model` unused Android deps | Drop `coroutines-android`/`annotation`; evaluate kotlin-jvm | build + dependency check | DONE `f99b2bc` |
| RP-054 | MED | KDoc spec-ID mislabels (7 files) | Correct citations | grep review | DONE `ac66150` + `31aace2` |
| RP-055 | LOW | `dailyMinutes` truncation / fabricated 1 min | Ceil; honest unknown totals | boundary test | DONE `694dbb2` |
| RP-056 | LOW | Magic `× 2L` finished-window | Name/document or derive | test | DONE `c6296c4` |
| RP-057 | LOW ⚖ | `diff == 0` due-now skipped | Decide + test | reminder tests | DONE `1238761` |
| RP-058 | LOW ⚖ | Last-page `1.0`; 41 % vs spec 42 % example | ADR/erratum | ProgressMath tests | DONE `ADR-010` |
| RP-059 | LOW | `LibraryFilter` placeholder `labelKey`s; `Selection` facets | Real keys; query/collection facets | filter tests | DONE `40a85f8` |
| RP-060 | LOW | `deadlineMs` O(n²), unused | Prefix sums or delete | build | DONE `9d31cad` |
| RP-061 | LOW | `Collection` name shadowing | Rename | build | DONE `e70579e` |
| RP-062 | LOW | `Goal.dailyMinutes` nullability contract | Document/fix | build | DONE `64e5d30` |
| RP-063 | LOW | 90-s idle timeout not configurable | Named + configurable | ledger tests | DONE `e2a312f` |
| RP-064 | LOW | `StatsEngine.goalMet` page semantics ambiguous | Unique-vs-advanced contract | stats tests | DONE `071fa4c` |
| RP-065 | LOW | `ReadingPace` vs `ProgressMath` zero-WPM semantics differ | Unify | both suites | DONE `95dc57a` |

## WAVE C — `document/*` (RP-066…102)

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-066 | BLOCKER | `PdfEngine` reflection `mFd` non-existent; fallback unreachable | Own `ParcelFileDescriptor` for outline; independent try/catch for `gotoLinkToc` | `open().toc.isNotEmpty()` fixture | DONE `59ce69d` |
| RP-067 | BLOCKER | PDF password unreachable (`SecurityException`→Io; PreV branch rejects) | Map `SecurityException`→`PasswordRequired`/`WrongPassword`; use `PdfRendererPreV(pfd, LoadParams)`; delete false message | no-pw/wrong/right fixtures | DONE `7cdad06` |
| RP-068 | HIGH | Word off-by-one (`substring(first,last)`) | `last+1`; rect edge fix | `wordAt` tests | DONE `79cc41b` |
| RP-069 | HIGH | DOCX conversion bypasses ZIP caps → OOM | Bounded read + char budget on real path; wire/delete `extract()` | zip-bomb → typed error | DONE `bdabd09` |
| RP-070 | HIGH | `nav.xhtml` no `<a href>`/ids → TOC empty | Heading ids + href links; raw heading text | nav parse + Readium TOC test | DONE `e73529e` |
| RP-071 | HIGH | Highlight restore races navigator attach | Buffer + apply on attach; call `restoreHighlights`; wire listener | both attach orders | DONE `e0a6c2c` |
| RP-072 | HIGH | DOCX double-escaping cells/headings | Single escape; unicode fixtures | `&`/`<` tests | DONE `2d538e7` |
| RP-073 | HIGH | Zero-page PDF `coerceIn(0,-1)` crash | `pageCount<=0` → `AppError.Corrupt` from `open()`; wrap callers | zero-page fixture | DONE `bdf6456` |
| RP-074 | MED | `pageTextCache` unsynchronised | Dedicated lock | concurrency test | DONE `06a52ea` |
| RP-075 | MED | Link fallback opens every page | Bounded window + cache | large-book note | DONE `d1c08d4` |
| RP-076 | MED | Outline parser memory spike + fragile detection | Caps; catalog-scoped `/Outlines` | malformed fixtures | DONE `2c301a0` |
| RP-077 | MED | TOC flattened; progress resets after TOC jump | `children` + correct progress | nested-TOC fixture | DONE `6af260f` |
| RP-078 | MED | `textWindow` boundary dup/tail-skip | Correct `next` semantics both engines | window-continuity tests | DONE `6f890cf` |
| RP-079 | MED | Final token lacks location; trailing-newline token mismatch | Align `tokenPageLocations` + tokenizer | `locationAfterTokens` tests | DONE `bc94698` |
| RP-080 | MED | Reflow fragment never uninstalled → leak | `uninstall()` on dispose; safe commit | 100× open/close note | DONE `6e1f0e4` |
| RP-081 | MED | Static `pendingSession` leak | Clear on failure/close | close test | DONE `e37d4a8` |
| RP-082 | MED | WebView hardening absent (N1/§7.2) | `blockNetworkLoads=true` + `shouldInterceptRequest` deny-list | interceptor test | DONE `4042ec6` |
| RP-083 | MED | EPUB password/DRM → "damaged"; `userMessage`/`cause` mixup | Typed mapping; fix AppError args | EPUB error fixtures | DONE `1496173` |
| RP-084 | MED | DOCX images silently dropped | `w:drawing`/`w:pict` → EPUB media | image fixture | DONE `cb83058` |
| RP-085 | MED | Missing `styles.xml`/footnotes/sub-sup/section breaks | Implement per D5 | fixture corpus | DONE `1fd62ca` |
| RP-086 | MED | Conversion has no progress (F5 AC) | Progress emission + timing evidence | manual record | DONE `4e7efbf` |
| RP-087 | MED ⚖ | Unused `androidx.pdf` deps; **ADR-001 missing** | Remove or justify; write ADR-001 | dep check + ADR | DONE `3cc1e2e` |
| RP-088 | MED | DOCX fixed temp name race + orphan | Unique name; sweeper hook (002) | concurrent-open test | DONE `3cedb61` |
| RP-089 | MED | Engine user-facing strings hardcoded (Dep 047) | Resources | sweep | DONE `e9af651` |
| RP-090 | MED | ZIP cap tests exercise dead path | Re-target at production path | fail-before/pass-after | DONE `bdabd09` |
| RP-091 | LOW | Dead `getPfd`/`pfdOf` | Remove | build | DONE `59ce69d` |
| RP-092 | LOW | Unused `ARG_BOOK_ID` | Use or remove | build | DONE `33fde49` |
| RP-093 | LOW | `ARG_CONTAINER_ID` elvis bug | `containsKey` default | missing-arg test | DONE `8c8b02b` |
| RP-094 | LOW | Search excerpt offset misalignment | Align with rendered text | excerpt test | DONE `acf6541` |
| RP-095 | LOW | Block bounds fallback first-line-only | Fix + test | fixture test | DONE `acf6541` |
| RP-096 | LOW | `applyHighlight=false` undocumented | KDoc contract | docs | DONE `dca1253` |
| RP-097 | LOW | Search swallows iterator failure | Propagate | failure test | DONE `f9feb05` |
| RP-098 | LOW | `urn:uuid` from `title.hashCode`; hardcoded `dcterms:modified` | `book.id`; real timestamp | packaging test | DONE `9db6884` |
| RP-099 | LOW | `close()` doesn't detach fragment/WebView | Detach on close | close test | DONE `f9feb05` |
| RP-100 | LOW | Renderer leak if session ctor throws | Close on throw | ctor-throw test | DONE `3db134c` |
| RP-101 | LOW | Triple pfd ownership | Single owner | review | DONE `3db134c` |
| RP-102 | LOW ⚖ | `PdfRendererPreV` availability + `search:List` vs `Flow` | ADR notes | ADR | DONE `0087fcc` |

## WAVE D — `feature:reader` + `feature:speedread` (RP-103…144)

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-103 | BLOCKER | No forced flush on `ON_PAUSE`/`ON_STOP` (D14) | `LifecycleEventObserver` flush | stop ⇒ immediate write test | DONE 2026-10-02 |
| RP-104 | BLOCKER | Flush cancellable; `onCleared` doesn't flush | `NonCancellable` flush in `onCleared()` | back-nav persistence test | DONE 2026-10-02 |
| RP-105 | HIGH | Speed exit-position not wired end-to-end | Flush on back/stop; reader re-reads on resume; entry race fix | ±1 sentence integration test | DONE 2026-10-02 |
| RP-106 | HIGH | `furthestPage` can regress; 0/1-based mix | Max vs **stored** value; single page base | repo + reopen tests | DONE 2026-10-02 |
| RP-107 | HIGH | No exception handlers on VM launches | `CoroutineExceptionHandler`/typed results | failure-matrix test | DONE 2026-10-02 |
| RP-108 | HIGH | PDF-only `goToPage`/bookmarks/volume on reflow | Format-neutral navigation | EPUB vs PDF matrix | DONE 2026-10-02 |
| RP-109 | HIGH | Selection toolbar lacks underline/strike/Note/Copy/Search/Share; `onDeleteHighlight` dead | Complete toolbar + mini-menu + selection dismiss | UI tests | DONE 2026-10-03 |
| RP-110 | HIGH | Bottom-bar scrubber missing (component exists unused) | Wire `ScrubberWithPreview` + preview/commit/back-chip + tappable label | scrub-commit test | DONE 2026-10-03 |
| RP-111 | MED | No 3-2-1 countdown | Countdown before play | timeline/UI test | DONE 2026-10-03 |
| RP-112 | MED | No sentence/paragraph back | Wire RP-040 APIs | step tests | DONE 2026-10-03 |
| RP-113 | MED | Long-press mapped to previousWord, not context reveal | Context reveal | UI test | DONE 2026-10-03 |
| RP-114 | MED | No bookmark-current-word | Map token→annotation | repo round-trip | DONE 2026-10-03 |
| RP-115 | MED | No auto-pause/background; no keep-screen-on | Lifecycle pause + keepScreenOn | lifecycle test | DONE 2026-10-03 |
| RP-116 | MED ⚖ | Presets wrong (Dep 051) | 7 numeric + 4 readability with grouping | UI state test | DONE 2026-10-03 |
| RP-117 | MED | No ±10 step; ←/→ = word not sentence | Controls fix | gesture tests | DONE 2026-10-03 |
| RP-118 | MED | Chunks straddle sentences (`groupTokens` unused) | Sentence-safe grouping | straddle test | DONE 2026-10-03 |
| RP-119 | MED | Playback stops at 20 000-char window | Sliding ~2 000-token window | long-book test | DONE 2026-10-03 |
| RP-120 | MED | Comprehension/effective WPM not shown | Honesty display (RP-… `effectiveWpm`) | display test | DONE 2026-10-03 |
| RP-121 | MED | No `mode=SPEED` sessions | Inject `SessionRecorder` | session row test | DONE 2026-10-03 |
| RP-122 | MED | Speed appearance options absent | Wire settings | round-trip | DONE 2026-10-03 |
| RP-123 | MED | `exportInFlight` bound to capture flag | Separate flags | flag tests | DONE 2026-10-03 |
| RP-124 | MED | 10 dead members + 8 unused strings (reader) | Remove (grep-verified) | grep 0 hits | DONE 2026-10-03 |
| RP-125 | MED | Settings frozen at `open()`; `volumeKeyTurn` field missing | Live settings collection; add field | settings-change test | DONE 2026-10-03 |
| RP-126 | MED | Bookmarks store `p12` keys as labels | Chapter auto-label (F9.8) | label test | DONE 2026-10-03 |
| RP-127 | MED | Search: no debounce/next-prev; key collision crash | Debounce; `SearchHit.id` keys; distinct search colour | duplicate-excerpt test | DONE 2026-10-03 |
| RP-128 | MED | 14 inline collectors → full-screen recomposition | Hoist to VM; stable params | recomposition note | DONE 2026-10-03 |
| RP-129 | MED | Eraser write storm (per-point deletes) | One delete per stroke per gesture | write-count test | DONE 2026-10-03 |
| RP-130 | MED | Chapter progress/COMPLETED/mark-finished missing | Implement F6 remainder | tests | DONE 2026-10-04 |
| RP-131 | MED | `SpeedUiState` boolean soup; chrome state not saveable | Sealed state; `rememberSaveable` | rotation test | DONE 2026-10-07 |
| RP-132 | MED | VM hardcoded messages (Dep 047) | Resources | sweep | DONE 2026-10-04 |
| RP-133 | MED | Export temp file orphan on failure | Delete on failure | failure test | DONE 2026-10-06 |
| RP-134 | MED | 1 000 highlights serial restore at open | Batch/limit | timed open test | DONE 2026-10-06 |
| RP-135 | MED | Immersive mode + cutout insets missing | Implement F7 | manual + insets | DONE 2026-10-06 |
| RP-136 | MED | `systemGestures` deferral absent; predictive back disabled | Insets filter; manifest + `BackHandler` | gesture manual check | DONE 2026-10-07 |
| RP-137 | MED | System `ANIMATOR_DURATION_SCALE=0` ignored | Wire `rememberReducedMotion()` | scale=0 test | DONE 2026-10-07 |
| RP-138 | MED | PDF pinch/double-tap zoom + fit modes missing | Implement F3 zoom | zoom test | DONE 2026-10-07 |
| RP-139 | MED | Paged-mode swipe missing | Swipe page turn | gesture test | DONE 2026-10-07 |
| RP-140 | MED | TOC flat/no active; ⋮ lacks "Appearance" | Nested TOC + active chapter + menu item | TOC test | DONE 2026-10-07 |
| RP-141 | MED | TalkBack can't turn PDF pages; targets <48 dp; speed semantics | Roles/labels, `stateDescription`, 48 dp | a11y tests | DONE 2026-10-08 |
| RP-142 | MED | Speed default location format-blind; entry race | Format-correct default; ordered entry | EPUB speed test | DONE 2026-10-02 |
| RP-143 | LOW | Gesture constants/polish (zone base, px threshold, `heightIn`, exhaustive `when`, focus order, cast, key debounce) | Fix batch | unit/UI tests | DONE 2026-10-07 |
| RP-144 | LOW | Feedback polish (export snackbar, resume toast, "estimate" label, preset values, gesture hint) | Fix batch | string/UI checks | DONE 2026-10-08 |

## WAVE E — `feature:library`, `feature:annotations`, `core:ui`, covers (RP-145…188)

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-145 | BLOCKER | `BookDetailViewModel` `combine(emptyList())` never emits → eternal spinner | `ids.ifEmpty { flowOf(emptyList()) }` | VM test with 0 collections | DONE `30115ac` |
| RP-146 | BLOCKER | Search/filters vanish on zero results (trap) | Hoist search+`FilterRow` above `when`; clear action on `NO_RESULTS` | zero-results test | DONE `b4204da` |
| RP-147 | HIGH | Annotation undo snackbar 4 s, spec 10 s | Use `showUndoSnackbar` (10 s) | duration test | DONE `a2d8074` |
| RP-148 | HIGH | Annotation search drops type filter | Apply filter in search | filter+query test | DONE `08779ad` |
| RP-149 | HIGH | Annotation export ignores tab filter | Use active filter | export test | DONE `5eb3037` |
| RP-150 | HIGH | F9.1 jump-and-pulse not wired | Row `onClick` → anchor; reader centre + pulse | integration test | DONE 2026-10-08 |
| RP-151 | HIGH | F9.1 tabs/rows incomplete (no Images/Crops, no colour/date/page/date) | Tabs + metadata + filters + date sort | VM facet tests | DONE `3212aef` |
| RP-152 | HIGH | Annotation Center is separate route, not sheet/side pane | Modal sheet phone / pane ≥600 dp | adaptive test | DONE `45ad10e` |
| RP-153 | HIGH | Format filter hard-wired off (`activeFormats = emptySet()`) | Surface in state + visible chip | filter test | DONE `6b6f40e` |
| RP-154 | HIGH | "Continue reading" section absent | Horizontal recency section | VM section test | DONE `f378b3c` |
| RP-155 | HIGH | Multi-select lacks add-to-collection; bulk unfavourite | Implement | bulk tests | DONE `edc4d8d` |
| RP-156 | HIGH | F9.6: no delete-all confirm; no attachments prompt | Implement | confirm-flow tests | DONE `e235c2a` |
| RP-157 | HIGH | F9.3 draft loss (remember, close-before-write, no retry, no `update()`) | `rememberSaveable` + autosave + save-then-close + Retry + `update()` | rotation + failure tests | DONE `e0a2aa4` |
| RP-158 | HIGH | Library DB errors swallowed as "No books yet" | `.catch { emit(Error) }` + retry | DB-failure test | DONE `e0b8519` |
| RP-159 | HIGH | Cover regenerate deletes old cover first | Render-then-swap | failure keeps old test | DONE `ed1c33b` |
| RP-160 | HIGH | Rapid deletes clobber single-slot undo | Multi-slot/keyed undo | two-delete test | DONE `3ada2ef` |
| RP-161 | HIGH | Missing book id = endless spinner | Sealed not-found state | bad-id test | DONE `4c2925f` |
| RP-162 | HIGH | `GeneratedCover` `hashCode().absoluteValue` overflow | `floorMod` + contrast tests | `Int.MIN_VALUE` test | DONE `30f24c4` |
| RP-163 | MED | Cover PNG 480×720 q90 ≠ WebP ~360×540 q80 | Spec format | file test | DONE `8b829ce` |
| RP-164 | MED | No shimmer/skeleton (F1.5/F2) | Implement | preview + UI test | DONE `f2cdeae` |
| RP-165 | MED | No progress bar on cards (F1.5) | Wire `ProgressBarWithLabel` | card test | DONE `6f2b833` |
| RP-166 | MED | Cover `contentDescription=null` | "Cover of {title}" + row semantics | a11y test | DONE `e56b53e` |
| RP-167 | MED | Touch targets 20 dp / 32 dp chip | 48 dp containers | size test | DONE `25e9733` |
| RP-168 | MED | ProgressMath/date in composition; no search debounce | Move to VM; 300 ms debounce | perf + debounce | DONE `d5907f5` |
| RP-169 | MED | Sort not locale-aware | `Collator` + SQL aware | accent-sort test | DONE `4d370f8` |
| RP-170 | MED | Empty reason wrong under collection filter | Honour `collectionFilterId` | collection-empty test | DONE `413f1df` |
| RP-171 | MED | Import summary messages dead; English sentinels | Wire `_message`; resources | duplicate-import UI | DONE `83014a5` |
| RP-172 | MED | No collection create/rename/delete UI (VM APIs dead) | Build UI | lifecycle test | DONE `cbff42d` |
| RP-173 | MED | Shared `core:ui` components unused; duplicates shipped | Adopt shared; delete dupes | build + previews | DONE `01a30d7` |
| RP-174 | MED | Missing loading states (import/regenerate/export) | States for every async op | UI state tests | DONE `c4e04e4` |
| RP-175 | MED | `HeatMap` crashes on empty input | Guard | empty-days test | DONE `e5de109` |
| RP-176 | MED | Enum-derived labels (type/theme/colour) hardcoded | Resources | sweep | DONE `307b4af` |
| RP-177 | MED | Zero previews in feature modules | `@Preview` for every component | preview compile | DONE `3e4b0da` |
| RP-178 | MED Dep 004 | N3 AC hash test absent | Instrumented hash+existence test | `androidTest` | DONE `a510727` |
| RP-179 | MED | List covers may decode at source size | Bounded `.size(...)` | memory note | DONE `f42ea19` |
| RP-180 | MED | `annotations` gradle: unused `:document:api`; missing `activity-compose` | Fix deps | dependency check | DONE `1278207` |
| RP-181 | MED | Selection edge cases (stale ids, empty undo, sequential bulk) | Fix | selection tests | DONE `57ad726` |
| RP-182 | MED | Library card time-left uses hardcoded 230 WPM | Rolling-WPM inject | value test | DONE `7e92e43` |
| RP-183 | LOW | ktlint: dup/unused imports, mojibake, glued braces | Fix | lint clean | DONE `2c1799a` |
| RP-184 | LOW | 7 unused string resources | Remove | lint | DONE `94a5b6d` |
| RP-185 | LOW | ⋮ label mismatch; `FilterRow` omits `NOT_STARTED` | Fix | UI test | DONE `6ca5154` |
| RP-186 | LOW | `EmptyState` double-read; pickers no `Role` | Fix + previews | TalkBack | DONE `f28d871` |
| RP-187 | LOW | Ellipsis strips trailing period; export failures swallow cause | Fix + staged cleanup | export failure test | DONE `429b9d2` |
| RP-188 | LOW | Annotations Error branch reuses empty strings; IMAGE/CROP silent; orphan KDoc; controls hidden while loading | Fix | UI test | DONE 2026-10-08 |

## WAVE F — `feature:goals`, `feature:settings`, `app`, CI, docs (RP-189…212)

| # | Sev | Target | Fix | Verify | Status |
|---|---|---|---|---|---|
| RP-189 | HIGH | Goal edit wipes `targetDate` (even mask-only edits) | Preserve when unchanged; pass `targetDays` only if edited | edit-contract test | DONE `b13c8b6` |
| RP-190 | HIGH | Deep-link id unvalidated → nav crash (`%2F` hostile ids) | Validate + `Uri.encode` both directions | hostile-id no-crash test | DONE `d28098b` |
| RP-191 | HIGH | Auto Backup includes book files/caches | DB+settings only; exclude books/converted/thumbnails | rules assertion test | DONE `33be964` + `d9d04dc` |
| RP-192 | HIGH | N1 guard runs debug manifest only; no N2 code test | `assembleRelease` + release guard + N2 search test | CI run | DONE `982e3e7` (local release gate green; CI executes on push) |
| RP-193 | HIGH | F10 dashboard shell | today/week/month/all-time, words, per-book, longest streak (033), heat-map, bar chart | engine + UI tests | DONE `c5e08b2` (+ `c18cb8a` `995d8bc` `8f53aba`) |
| RP-194 | HIGH ⚖ | 0/14 phase evidence; **ADR-001 missing** | Create evidence stubs (honest status) + ADR-001 + all ⚖ ADRs | file inventory | DONE `0087fcc` (verified 2026-10-08) |
| RP-195 | MED | Calc card missing dates/calendar-days/neutral copy | Add fields + strings | VM + screenshot | DONE `5528d60` |
| RP-196 | MED | Start date not editable (F12.1) | Editable field | wizard test | DONE `67121e2` |
| RP-197 | MED | Goals never auto-complete on book finish | Wire + summary sheet | finish-flow test | DONE `3c23440` |
| RP-198 | MED | Permission flow: every toggle, no explain, no wizard banner, free-text time | Explain→first-reminder only; banner; time picker | permission test | DONE `a22ded6` |
| RP-199 | MED Dep 006/021/048 | One reminder/goal; no every-N-days UI; channel created 3× | Multiple + UI + single creation point | CRUD tests | TODO |
| RP-200 | MED | Settings pane + goal wizard lost on rotation | `rememberSaveable`/VM-held | rotation tests | TODO |
| RP-201 | MED | Fake switches (N5) | Disabled + rationale | UI test | DONE 2026-10-09 |
| RP-202 | MED | Unlabelled switches/sliders for TalkBack | `toggleable(role)` + labels | a11y test | DONE 2026-10-09 |
| RP-203 | MED | Single-letter day chips; hardcoded contentDescriptions | Full names + resources | a11y test | DONE `67121e2` |
| RP-204 | MED | Goal UiStates not sealed; Stats reuses Goals VM | Sealed + dedicated `StatsViewModel` | state tests | DONE `d918654` |
| RP-205 | MED | Nav: string routes, settings not routes, 1/3 deep links, inert `navDeepLink` | Type-safe routes; 3 links; wire deep link | nav tests | DONE 2026-10-08 |
| RP-206 | MED | F13 gaps: no diagnostics; incomplete panes; dead `setTapZones`/`setFlag` | Implement or wire/delete | pane checklist | TODO |
| RP-207 | MED | Wizard accepts mask=0, invalid reminder, past dates | Guards | validation tests | DONE `67121e2` |
| RP-208 | LOW | Enum `.name ==` comparisons | Typed | build/tests | DONE `98fe6ff` |
| RP-209 | LOW | Goals/settings hardcoded strings & locale formatting | Resources + formatting | string lint | TODO |
| RP-210 | LOW | No previews in goals/settings | `@Preview` | preview compile | TODO |
| RP-211 | LOW | Indexer swallows `CancellationException`; coverage clamp wrong | Rethrow + correct clamp | indexer test | DONE `7402e69` |
| RP-212 | LOW | DeepLinkBus slot lost on death; no `launchSingleTop`; bare constants | SavedStateHandle + singleTop + named constants | link-after-death test | DONE 2026-10-09 |

---

## Wave gates

| Wave | Phases | Gate to next wave |
|---|---|---|
| A `core:data` | 001–030 | data unit tests + migration tests green |
| B `core:model` | 031–065 | pure-logic suites green (all new spec-value tests pass) |
| C `document` | 066–102 | fixture-corpus open tests green |
| D `reader` | 103–144 | persistence + exit-position tests green |
| E `library` | 145–188 | VM tests + N3 hash test green |
| F `shell` | 189–212 | CI (incl. release guard) green; evidence files written |

After RP-194 all ⚖ ADRs exist; after RP-212 re-run the spec §10 checklist.

# ReadFlow — Production Plan (v2.0, rebaselined 2026-09-29)
**Scope:** everything between the current tree and a signed, production-grade APK.
**Method:** every item below was **re-verified in the working tree on 2026-09-29** (files opened, greps run). The v1.0 register (I-01…I-27) is retired; items verified fixed are listed in §0 for the record, and only genuinely open work appears in the waves. No speculation.

**Ground rules (AGENTS.md):** one fix at a time → `./gradlew assembleDebug testDebugUnitTest lint` → commit with spec IDs. No stubs, no `TODO()`, no magic numbers, no API rewrites, a11y on every interactive element, strings in resources, never touch user files outside app-private storage.

---

## 0. Verified current state (2026-09-29 rebaseline — evidence)

**Green / working (verified in tree):**
- Multi-module Gradle 9.6 / AGP 9.4.1 / Kotlin 2.2.10; `assembleDebug` + `testDebugUnitTest` (198/198) + `lint` all green; working tree committed clean at `d52d1e2`.
- PDF issues #1–#10 from the user audit — all fixed and gate-verified (toolbar overflow, bookmarks sheet, ext-13 text APIs API 31+, stylus palm rejection, anchor-persisted ink + annotated-PDF export, TEXT/DRAW/ERASER modes, page centring, on-page search markers, TOC action-dest parsing, unified numbered annotation list). Commit `19e3466`.
- Data layer: Room schema v2 + DAO suite + migration harness, purge worker, numbering, F6 math.
- Import: copy+hash+magic-byte sniff, `ImportWorker` (WorkManager, verified present).
- Engines: `PdfEngine` (ext-13 dual renderer, TOC action-dests), `ReflowEngineFactory` (EPUB via Readium: search `ReflowEngine.kt:176`, textWindow `:199`, ReflowReaderFragment host), `DocxEngineFactory` (converter incl. `EpubPackager.kt`).
- Reader chrome: overlay tap zones from settings + left-handed swap (`ReaderScreen.kt:814–815`), `ScrubberWithPreview` component, search/TOC/bookmarks sheets, password-unlock wired (`onUnlock = viewModel::open(password)`), page centring.
- Annotations: creation, numbering, Annotation Center, PDF summary exporter, item/book exports.
- Goals: wizard with `readingDaysMask` (F12.1), `GoalEngine` pure tests.
- Reminders: `ReminderWorker` posts via `NotificationCompat` (`:107–120`), `ReminderActionReceiver` + `ReminderRescheduleReceiver` present; ADR-002 covers POST_NOTIFICATIONS.
- Stats: `SessionRecorder` writes words (`addWords = words` `:184`) and evaluates `goalMet` (`:215/:224`).
- Speed read: WPM 50–3000 (`SpeedTiming.kt:12` comment says fixed), tokenize on `Dispatchers.Default` (`SpeedViewModel.kt:96`), session closed in `onCleared()` (`:237–242`).
- Hygiene: no `hs_err`/`replay`/`hprof` files in tree; `.gitignore` covers them.
- CI: `.github/workflows/ci.yml` — build+test+lint, `checkModuleDependencies`, `check-manifest.sh`, licence report.

**Red / missing (verified absent today) — becomes the wave work below:**
- Idle auto-pause (90 s) — no IDLE constant/timer in ReaderViewModel/SessionRecorder; active time still counts wall-clock.
- Rolling WPM — only `ReadingPace.minutesLeft()` exists; no median-of-last-10 provider; `~N min left` label not fed by real WPM.
- Goal edit/pause/extend/done — `GoalsViewModel`/`GoalRepository` have no such methods; wizard lacks finish-by-date mode.
- Book detail screen — no `BookDetail` route in nav graph; remove flow lacks notes-choice/undo.
- Covers — `GeneratedCover.kt` exists but is unused (not referenced by library or indexer).
- Settings — single flat screen (no 9-screen IA, no typography keys in SettingsRepository, no backup/restore UI despite `BackupCodec`/`BackupManager` existing unexposed, no onboarding, no licences).
- Fixtures — `fixtures/` dir absent; N10 graceful-failure corpus missing.
- Instrumented/device QA — no emulator on this machine; all gesture/runtime claims need a device matrix pass (I-26).
- Deep links — `readflow://book/{id}` intent filters absent (needed by reminders).

---

## 1. Execution waves (strict order, commit after each numbered step)

### Wave A — Stats correctness & reader feedback (smallest closed loop, all pure logic first)
| # | Task | Verify | Spec |
|---|------|--------|------|
| A.1 | Idle auto-pause: 90 s timer in reader (named constant `IDLE_PAUSE_MS`), pause session active-time accumulation, resume on interaction; configurable in settings key `sessionIdlePauseMs` | StatsEngine/SessionRecorder unit tests + VM test | F10 |
| A.2 | Words-read estimate: words-per-page from existing indexer (`BookIndexer`), pages-delta × wpp into `SessionRecorder.addWords` | SessionRecorder unit test | F6, F10 |
| A.3 | Rolling WPM provider: median of last 10 completed sessions (pure `ReadingPace` function + repo query), default 230; feed `minutesLeft` → reader `~N min left` label | pure tests + VM test | F6 |
| A.4 | Reader shows `~N min left` from A.3; reduced-motion-aware progress animation | preview + manual | F6, F8 |

### Wave B — Goals completion (F12.2)
| # | Task | Verify | Spec |
|---|------|---|------|
| B.1 | `GoalRepository` update ops: pause/resume, extend, mark-done, edit (target/days/mask) | repo + DAO tests | F12.2 |
| B.2 | Finish-by-date mode + reading-day chips (masks user-selectable) in wizard; `GoalEngine` pure functions for date→mask math | GoalEngine tests | F12.1 |
| B.3 | Goal detail screen: days since, pages since, days left, pages/day, ahead/behind; edit/pause/extend/done actions; completion sheet | VM tests + previews | F12.2 |
| B.4 | Completion summary sheet (stats at done) | preview | F12.2 |

### Wave C — Library completion (F1.6, F2)
| # | Task | Longest-press → Book detail route (`BookDetail`) with metadata, progress, collections, favourite, regenerate-thumbnail, remove flow w/ notes-choice + undo (uses existing purge/soft-delete) | F1.6 |
|---|------|--------|------|
| C.1 | Long-press → Book detail route (`BookDetail`) with metadata, progress, collections, favourite, regenerate-thumbnail, remove flow w/ notes-choice + undo (uses existing purge/soft-delete) | VM tests | F1.6 |
| C.2 | Wire `GeneratedCover` into library/import flow: typographic deterministic cover for DOCX/DOC (colour from title hash), regenerate action; EPUB cover extraction (from publication) | unit + manual | F2 |
| C.3 | Collections + favourites CRUD + filter chips on library grid | DAO tests | F1.4 |

### Wave D — Settings completion (F13)
| # | Task | Verify | Spec |
|---|------|--------|------|
| D.1 | Split Settings IA into 9 sub-screens (Reading/Gestures/Speed/Annotations/Notifications/Privacy/Storage/Accessibility/About) | navigation test | F13 |
| D.2 | Typography settings (family/size/line-height/spacing/margins/justify/hyphenation) + live preview + per-book override; wire to Readium prefs (F4.5 hook already exists in engine) | previews + VM | F13, F4 |
| D.3 | Expose Backup/restore via `BackupCodec`/`BackupManager` (already built & tested): Settings → Storage screen, SAF create/open, integrity hash shown, merge/replace preview | round-trip test exists; add UI VM tests | F13 |
| D.4 | Welcome + skippable onboarding (3–4 screens), licences screen from `docs/licenses/` | manual + string audit | F13 |

### Wave E — Reminders polish & deep links (F12.3–F12.5)
| # | Task | Verify | Spec |
|---|---|--------|------|
| E.1 | `readflow://book/{id}` deep links: nav-graph deep link + manifest intent filter | manual + Robolectric intent test | F12.4 |
| E.2 | POST_NOTIFICATIONS contextual request + denied banner + settings deep link; Test reminder button | manual + VM | F12.3 |
| E.3 | Reminder-health UI in settings (next reminder, missed count, permission state) | preview | F12.5 |

### Wave F — Fixture corpus & graceful failure (N10, MP-16.2)
| # | Task | Verify | Spec |
|---|---|--------|------|
| F.1 | Build fixture corpus under `fixtures/`: small/large/scanned/encrypted/corrupt/linearized PDF; EPUB2/3/RTL/fixed/broken-OPF/zip-bomb; DOCX headings/tables/footnotes; DOC; zero-byte; mislabelled + expected-outcome table | files + table | MP-16.2 |
| F.2 | Engine-level fixture tests: every engine × malformed fixture → typed `AppError`, no crash, no data loss | parameterized unit tests | N10 |
| F.3 | Crash/kill-point sessions: import/annotate/backup/crop/index → orphan sweep verified | test sessions doc | WS-15.3 |

### Wave G — Hardening & perf (WS-15)
| # | Task | Verify | Spec |
|---|---|--------|------|
| G.1 | UI stress: 100-page rapid swipe, rotation spam, double-tap nav guards | manual sessions doc | WS-15.4 |
| G.2 | Security review: exported flags audit, FileProvider paths, ZIP/XML/HTML fuzz against converter, R8 rules, no secrets | checklist doc | §7.3 |
| G.3 | Perf budgets: cold start ≤1.5 s, page turn ≤16 ms median/32 ms p95, heap ≤25 % memoryClass, 2000-page PDF strategy | macrobenchmark session | §7.4 |
| G.4 | Full a11y audit → `docs/qa/accessibility-audit.md` (TalkBack all screens, 200 % font, 48 dp, colour-independent indicators) | checklist | N7 |

### Wave H — Device QA & release (HUMAN GATE at end)
| # | Task | Verify | Spec |
|---|---|--------|------|
| H.1 | **Device QA pass (the PDF-audit ❓ items)**: API 29 (render-only PDF), API 33 (ext-13 text/ink/highlights), API 35 (platform text+password) — gestures, ink, export, search markers, TOC, bookmarks | manual matrix, results in `docs/qa/` | N4, MP-14 |
| H.2 | Golden E2E manual script: import → read each format → annotate → crop → export → backup → wipe → restore → speed → goal → remind → skip → stats | script + results | MP-16.3 |
| H.3 | §10 audit checklist + PR-gate answers (rule 15) per feature | checklist doc | MP-16.4 |
| H.4 | Signing: owner keystore (outside VCS), signed AAB + APKs, SHA-256 checksums, RELEASE_NOTES, USER_GUIDE, store privacy text | artifacts | MP-16.5 |
| H.5 | **Owner final approval** (HUMAN GATE) | sign-off | R1 |

---

## 2. Definition of Done for this plan
- Every feature shipped has: automated tests where feasible + AC demonstrated (spec §9.3) + a11y semantics + strings in resources.
- N1–N10 verified: manifest guard green (N1/N2), source-hash test (N3), kill/restore test (N4), no stubs (N5), engine interfaces (N6), a11y audit (N7), honest quiet notifications (N8), private storage (N9), graceful-failure fixture tests (N10).
- CI green on every wave; `docs/evidence/` updated per wave; conventional commits referencing spec IDs.
- Known gaps documented in `docs/evidence/final-gaps.md` rather than silently dropped.

## 3. Immediate next actions
1. **Wave A** (stats correctness — pure-logic first, then wiring).
2. Then B → C → D → E → F → G → H in order; each wave committed per step.
3. Waves F–H are where hardware/emulator becomes mandatory; plan the device matrix early.

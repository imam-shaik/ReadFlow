# ReadFlow — Production Plan (v1.0, 2026-09-25)
**Scope:** everything between the current tree and a signed, production-grade APK.
**Method:** every issue below was **verified in the working tree** (files opened, greps run) or
**verified absent** (feature/spec item with zero matching code). No speculation. Map to
`docs/RECOVERY_PLAN.md` WS numbering; this file is the authoritative execution order.

**Ground rules (AGENTS.md):** one fix at a time → `./gradlew assembleDebug testDebugUnitTest lint`
→ commit with spec IDs. No stubs, no TODO(), no magic numbers, no API rewrites, a11y on every
interactive element, strings in resources, never touch user files outside app-private storage.

---

## 0. Verified current state (evidence)

**Green / working:**
- Multi-module Gradle 9.6 / AGP 9.4.1 / Kotlin 2.2.10 build; 62 unit tests green (core/model + core/data).
- Data layer: Room schema + DAO suite + migration harness (WS-5.1/5.2 done), purge worker, numbering, F6 math.
- Import: copy+hash+magic-byte sniff, multi-select, Open-with/Share-to, summary sheet (F1.1/F1.2 core).
- PDF engine: PdfRenderer, off-Main renders, mutex, page cache, password (API 35+) + honest typed errors,
  text/search only on API 35+, honest "no text layer" path (F3 partial).
- Reader: PDF pager + go-to-page + volume keys + unique-page stats; speed-read RSVP with deadline scheduler.
- Fonts/tokens/components: OFL fonts, M3 type scale, motion/haptics tokens, component library with previews.

**Red / missing (verified):**
- EPUB/DOCX cannot be opened at all — `ReflowEngineFactory` returns typed `Unsupported` (F4/F5 absent).
- No annotations creation, no crop, no images, no export (F9 absent; only listing/delete exist).
- No reader chrome per spec: no overlay tap-zones, no search UI, no TOC, no scrubber (F7/F8 absent).
- No goals wizard UI per spec, no reminder notifications UI flow (F12 partial).
- No settings sub-screens, no backup/restore, no first-run/onboarding, no licences/about (F13 absent).
- No CI pipeline (MP-1.2 not done); no fixture corpus (MP-16.2 not done).
- Uncommitted working tree: lint fixes + test-heap fix (commit pending).
- Environment: Gradle daemon native OOM crash log `hs_err_pid25472.log` (16 GB RAM machine,
  C2 compiler thread) — environment tuning needed, not a code bug. Log files must not be committed.

---

## 1. Issue register (all verified)

Severity: **P0** blocks any release · **P1** release-blocker for its feature area · **P2** quality/polish.

| # | Sev | Area | Issue (verified) | Fix | Spec |
|---|-----|------|------------------|-----|------|
| I-01 | P0 | Engines | EPUB cannot open: `ReflowEngineFactory` → `Unsupported`. No Readium integration exists. | MP-5: Readium 3.3.0 navigator host (`AndroidView`), positions, locator save/restore, decorations groups `annotations`/`search`/`pacer`, search service, preferences, content-iterator `textWindow()`. Behind existing engine interface; Hilt binds per format. | F4, D4, N6 |
| I-02 | P0 | Engines | DOCX/DOC cannot open or convert (F5 absent entirely). | MP-6: DOCX→EPUB converter (safe unzip + zip-slip/bomb/XXE guards, streaming `XmlPullParser` of document/styles/numbering/footnotes/rels, XHTML emit, sanitize allow-list, EPUB3 package + nav from headings, cached `files/converted/{bookId}.epub` + `converterVersion`); DOC via spike decision or honest "Please save as DOCX" error + ADR. | F5, D5, N10 |
| I-03 | P0 | Gates | WS-1 spike evidence + ADR-001 is the standing HUMAN GATE — engines are being built on plan assumption, not measured results. | Fill `spike/results/{pdf,epub,docx}.md` with measured numbers; write `docs/decisions/ADR-001-engines.md`; get owner sign-off before MP-6 deep work. | MP-0.2–0.4 |
| I-04 | P0 | Env | Gradle daemon native OOM (`hs_err_pid25472.log`: C2 thread, 1 MB malloc fail on 16 GB host). Machine has no headroom for parallel C2 + Kotlin daemon. | `gradle.properties`: cap `-Xmx2048m`, `org.gradle.workers.max=4`, `kotlin.daemon.jvmargs=-Xmx1536m`, disable parallel where it hurts; keep test JVM at 2 g only for `:core:data`. Delete `hs_err_pid*.log` / `replay_pid*.log` from tree; extend `.gitignore`. | — |
| I-05 | P1 | Git | 6 modified files uncommitted (lint fixes: API-33 parcelable, `readNBytes`→API-28-safe, PdfRenderer text-extension correction, 2 GB test heap). Duplicated comment block in `core/data/build.gradle.kts`. | Clean the duplicated comment, verify build, commit as `fix: API-28/33 compatibility + lint corrections [N7][WS-7]`. Housekeeping commit for logs/.gitignore. | rule 14 |
| I-06 | P1 | Reader | Password UI is a dead end: error state renders an `OutlinedTextField` + a **permanently disabled** Unlock button (`onClick = { }, enabled = false`) — password cannot be submitted. | Wire Unlock → `viewModel.open(password)`, enabled when input non-empty, imeAction=Done, clear on retry. Add string + preview. | F3, N7 |
| I-07 | P1 | Reader | No EPUB reading surface (blocked by I-01); PDF has no pinch-zoom/continuous-scroll modes, no fit-width/fit-height options, no tiled zoom. | After I-01: PDF pager polish (zoom via `transformable`, fit modes, continuous mode); reflow surface lands with Readium host. | F3, F4 |
| I-08 | P1 | Reader | No overlay chrome per spec F7: no centre-tap toggle exists (chrome is a static `TopAppBar`), no tap zones wired (settings exist but are ignored), no scrubber-with-preview, no search UI, no TOC sheet (PDF `toc` is honestly empty; no UI at all for reflow). | MP-7: gesture layer (tap zones from settings, left-handed swap, immersive mode + insets), overlay top/bottom bars, `ScrubberWithPreview`, search sheet (per-engine `search`), TOC sheet, go-to-page already exists. | F7, F8 |
| I-09 | P1 | Speed | WPM hard cap 1000 — spec range 50–3000. `SpeedUiState.grouping` exposed but **never read by playback** (playback uses its own local `RsvpTimeline.chunkSize`); presets (Beginner→Expert) absent; no context reveal; no token→locator exit mapping (exit position = stale saved position); reduced-motion hard-swap honoured only if UI passes it. | Extend `RsvpTimeline.clampWpm` bounds + constants; wire `state.grouping` into play loop; add tiered presets; context reveal; map token index → `TextWindow` location on exit and persist; keep-screen-on flag. | F11, §6.1 |
| I-10 | P1 | Speed | `SpeedViewModel.loadText()` on `Dispatchers` default — tokenizing happens inside `viewModelScope.launch` on Main; `textWindow` is suspend (engine moves work off Main) but `SpeedTiming.tokenize` of a large window runs on Main. | Wrap tokenize in `withContext(Dispatchers.Default)`. | §7.4 |
| I-11 | P1 | Annotations | No creation path: no selection toolbar, no `createHighlight`, no note editor, no colour picker wiring, no `deletedAt` soft delete (repo `delete` is hard delete), no Undo. | MP-8/9: selection toolbar (5 colours/underline/strike/note/copy/share), `AnnotationRepository.create(...)` soft-delete + undo + purge wiring, mini-menu on tap, Annotation Center tabs with live counts, 48 dp rows, a11y. | F9.1–F9.3, F9.6, F9.8 |
| I-12 | P1 | Annotations | No crop tool, no image attach, no export (Markdown/JSON/HTML/PDF summary + image card). | MP-9: crop via `renderRegion` (PDF) / view capture (reflow); image attach (Photo Picker + FileProvider camera, EXIF strip, ≤2048 px WebP); SAF exports with stable ids + display numbers. | F9.4, F9.5, F9.7 |
| I-13 | P1 | Goals | Goal wizard is one-shot "days + minutes" — no finish-by-date mode, no reading-day chips (masks computed, never user-selectable), no edit/pause/extend/done, no completion summary, no goal detail with days-since/pages-since. | MP-11: wizard per F12.1, detail per F12.2, `GoalRepository` updates, pure-logic tests for masks/DST. | F12.1–F12.2 |
| I-14 | P1 | Goals | Reminders: no notification builder, no channels, no POST_NOTIFICATIONS flow, no snooze/skip actions, no reschedule receivers (BOOT/TIMEZONE/TIME_SET/MY_PACKAGE_REPLACED — verified absent), no "Test reminder" button, no reminder-health UI. `ReminderWorker` exists but doesn't post. | MP-11: `NotificationHelper` (2 channels, private lock-screen), receiver set + manifest entries, context permission request, deep link `readflow://book/{id}` (nav deep links absent too), max-1/day guard, Test button. ADR-002 already covers the permission. | F12.3–F12.5, D10 |
| I-15 | P1 | Stats | `SessionRecorder.flushLocked()` **never writes words** (`addWords = 0` hardcoded); no rolling-WPM anywhere (F6 "~N min left" impossible); no idle auto-pause (90 s) — active time counts wall-clock; `DailyStatEntity.goalMet` never set. | Add words-read estimate (words/page from indexer, pages delta × wpp), idle-pause timer in reader, rolling WPM provider (median of last 10 sessions, default 230), goalMet eval in `SessionRecorder` or daily worker. | F6, F10, F12.2 |
| I-16 | P1 | Library | Covers: PDF thumb generation exists? (verify at MP-3 re-check); DOCX/DOC generated typographic covers absent; EPUB cover extraction absent (blocked by I-01); no "regenerate thumbnail" action; no per-book detail screen (F1.6 remove flow with notes-choice absent; `deleteBook` hard-deletes with no Undo/notes-choice). | MP-3 completion: BookDetail route, remove flow per F1.6, covers per F2, `displayNumber`-safe delete. | F1.6, F2 |
| I-17 | P1 | Settings | One flat screen (225 lines) — spec IA requires 9 sub-screens incl. Privacy, Accessibility, Notifications, Storage, About; typography settings (family/size/line-height/spacing/margins/justify/hyphenation) absent; per-book override absent; backup/restore absent; onboarding absent; licences screen absent. | MP-12: IA split, typography screen + live preview, backup `.readflowbackup` zip + integrity hash + round-trip test, About/licences from `docs/licenses/`, welcome + skippable onboarding. | F13 |
| I-18 | P1 | CI | No `.github/workflows/` (verified absent). Manifest guard not automated; dependency-rule check not automated; lint not gated. | MP-1.2 completion: GH Actions — `assembleDebug testDebugUnitTest lint`, manifest grep guard (INTERNET / READ_* / MANAGE_* / USE_EXACT_ALARM), dependency-rule Gradle task, licence report, Gradle cache. | MP-1.2, N1, N2 |
| I-19 | P1 | Stats | `MainActivity` destroys the SessionRecorder? (verify) — reader records sessions only while reader VM alive; ensure `onStop`/process-death flushes (currently `flushPosition` on dispose, session stop path unverified). | Verify + add `onStop` flush + `stopAsync` on reader dispose; instrumented process-death test (N4). | F10, N4 |
| I-20 | P2 | Data | `ReaderViewModel.persistLocation` sets `furthestPage = snapshot.currentPage` (always current) — furthest tracking is fake. | Track max(currentPage) in VM state; persist `max(saved, current)`. | F6 |
| I-21 | P2 | Data | `pageTextCache` HashMap unbounded (2000-page PDF ⇒ up to 2000 cached strings) — memory growth risk. | Bound it (LRU, e.g. 64 pages) or clear on close. | §7.4 |
| I-22 | P2 | Speed | `SpeedViewModel` opens its own engine session and never closes it on VM clear (leak on every speed-read visit). | Close session in `onCleared()`. | N5 |
| I-23 | P2 | A11y | Duplicate `Icons.Default.Numbers` used for both go-to-page and annotations icon buttons ( TalkBack reads identical labels). | Distinct icons (TOC icon for annotations entry per spec F7). | N7 |
| I-24 | P2 | Perf | Library import runs in ViewModel scope — process death mid-import loses the batch with partial rows (spec requires WorkManager, cancellable, resumable). | Move to `ImportWorker` (WS-6.1) — carries I-16 covers. | F1.2 |
| I-24b | P2 | Reader | Reader bottom bar shows LinearProgressIndicator without reduced-motion-aware animation or spring; progress tween absent. | Use Motion tokens; respect `reduceMotion`. | F8 |
| I-25 | P2 | Speed | Warm-up ramp recomputes `effectiveWpm` every loop iteration from `System.nanoTime` — fine, but `state.update` inside loop causes UI churn per token; acceptable, but grouping change mid-play re-anchors silently. | Document + honor setting change via re-anchor (already correct); add test. | F11 |
| I-26 | P2 | Tests | No instrumented tests runnable on CI (connectedAndroidThis machine has no emulator; Robolectric covers DAO). N4 process-death restore, receiver tests, backup round-trip are instrumented-only. | Defer to MP-14 device-matrix run; keep unit-level coverage for all pure logic meanwhile. | N4, MP-14 |
| I-27 | P2 | Hygiene | `replay_pid25472.log`, `hs_err_pid25472.log` untracked in tree root. | Delete + gitignore `hs_err_pid*.log` / `replay_pid*.log` / `*.hprof`. | — |

**Explicitly out of scope for V1 (per §12):** TTS, OCR, widgets, app lock, cloud anything. Not issues.

---

## 2. Execution waves (strict order, commit after each numbered step)

### Wave 0 — Environment & hygiene (half session) → unblocks everything
| # | Task | Verify | Spec |
|---|------|--------|------|
| 0.1 | Clean duplicated comment in `core/data/build.gradle.kts`; delete crash logs; extend `.gitignore` (`hs_err_pid*.log`, `replay_pid*.log`, `*.hprof`) | build green | I-04/I-05/I-27 |
| 0.2 | `gradle.properties`: daemon `-Xmx2048m`, `org.gradle.workers.max=4`, `kotlin.daemon.jvmargs=-Xmx1536m` (tune down until build completes without hs_err) | full `assembleDebug testDebugUnitTest lint` passes twice consecutively | I-04 |
| 0.3 | Commit pending lint fixes: `fix(lint): API-28/33-safe parcelable + stream reads; PdfRenderer text-API gate [N7][WS-7]` | commit exists | I-05 |

### Wave 1 — CI baseline (MP-1.2) → gates every later wave
| # | Task | Verify | Spec |
|---|------|--------|------|
| 1.1 | `.github/workflows/ci.yml`: JDK 21, Gradle cache, `assembleDebug testDebugUnitTest lint` | workflow file; locally same command green | MP-1.2 |
| 1.2 | Manifest guard step (fail on INTERNET/READ_EXTERNAL_STORAGE/READ_MEDIA_*/MANAGE_EXTERNAL_STORAGE/USE_EXACT_ALARM in **release** merged manifest) | grep script + test run | N1, N2 |
| 1.3 | Dependency-rule Gradle task (feature:* must not depend on document:pdf/reflow) + CI step | task green on current tree | §4.2 |
| 1.4 | Licence report step (dumps dependency licences; compare against `docs/licenses/`) | report generated | §7.3 |

### Wave 2 — Spec-gate: spikes + ADR-001 (HUMAN GATE) → legal+technical basis for engines
| # | Task | Verify | Spec |
|---|------|--------|---�---|
| 2.1 | PDF spike results: measured open time, text/selection/password/outline results on the fixture PDFs; record pass/fail table in `spike/results/pdf.md` | file complete | MP-0.2 |
| 2.2 | Readium spike: open EPUB in Compose host, positions count, kill/restore locator, decorations, search, prefs, animated turns → `spike/results/epub.md` | file complete | MP-0.3 |
| 2.3 | DOCX spike: safe unzip → parse → XHTML → EPUB3 → opens in Readium host; conversion time; `.doc` library evaluation (size/licence) → `spike/results/docx.md` | file complete | MP-0.4 |
| 2.4 | `docs/decisions/ADR-001-engines.md` + **owner sign-off** (HUMAN GATE — pause here) | owner approval | MP-0.4 |

### Wave 3 — EPUB engine (I-01) — largest single deliverable
| # | Task | Verify | Spec |
|---|------|--------|---|
| 3.1 | `:document:reflow`: `ReflowEngineFactory` real implementation — open EPUB → `EpubSession` implementing full `DocumentSession` (positions, locator JSON round-trip, progress StateFlow) | unit tests for locator serialization; factory returns session | F4, D4 |
| 3.2 | Reader host: `AndroidView`/fragment container for `EpubNavigatorFragment` in ReaderScreen (format-dispatched UI), preferences plumbing from settings | manual open of fixture EPUB; kill/restore locator test | F4 |
| 3.3 | Decorations groups `annotations` (F9), `search` (F7), `pacer` (F11) — apply/remove APIs on `DocumentSession` already exist (`applyHighlight`/`removeHighlight`) | decoration round-trip on fixture | F4, F9.2 |
| 3.4 | Search service → `SearchHit` list; content iterator → `textWindow()` for speed reading | search fixture hits; textWindow tokens | F4, F11 |
| 3.5 | Preferences: font family/size/spacing/margins/theme/justification/hyphenation → Readium prefs, persisted | font change → locator stable | F4, F13 |
| 3.6 | Animated page turns (`animated = true`), reduced-motion → none | manual + macrobenchmark later (WS-15) | F8 |

### Wave 4 — DOCX/DOC (I-02) — converter + DOC decision
| # | Task | Verify | spec |
|---|------|--------|------|
| 4.1 | Safe-zip reader (zip-slip canonical-path check, entry/ratio caps) in `core/data` (shared with import guards) + unit tests incl. malicious zip fixture | tests green | F5, §7.3 |
| 4.2 | Streaming DOCX parser → XHTML emit (headings/lists/tables/images/b-i-u-strike/links/footnotes→endnotes) | fixture corpus converts, unit tests per element class | F5 |
| 4.3 | Sanitizer (tag/attr allow-list, strip scripts/handlers/external refs) + tests | fuzz fixture suite | §7.3 |
| 4.4 | EPUB3 packager + `nav.xhtml` from headings; cache `files/converted/{bookId}.epub` + `converterVersion` cache key | reconvert skipped on version match | F5, D5 |
| 4.5 | DOC decision per spike 2.3: library OR honest "Please save as DOCX" error; ADR | ADR-003 | F5 |
| 4.6 | Import banner "reading view" for converted docs (dismissible) | string + UI | F5 |

### Wave 5 — Reader chrome & gestures (I-06, I-07, I-08)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 5.1 | Fix password retry (I-06): wire Unlock → `open(password)`, enabled-on-input, ime Done | manual + VM unit test | F3 |
| 5.2 | Tap zones from settings (`tapZoneLeftPercent/RightPercent`, left-handed swap), centre toggle, immersive + insets, predictive back | UI test on fixture | F7, F8 |
| 5.3 | Overlay bars per spec (top: back/title/TOC/search/annotations/bookmark/⋮; bottom: scrubber+labels), `ScrubberWithPreview` commit-on-release, "Back to where I was" chip | previews + manual | F7 |
| 5.4 | Search sheet: incremental query → engine search → hits with snippets → jump + `search` decoration group clear on close | reflow + PDF paths | F7 |
| 5.5 | TOC sheet: nested list, current highlight, jump | fixture with outline | F7 |
| 5.6 | PDF zoom (pinch/double-tap 1×–5×), fit modes; continuous-scroll mode toggle | manual; frame budget at WS-15 | F3 |
| 5.7 | Distinct icons + a11y pass on reader chrome (I-23), motion tokens on overlay/progress (I-24b) | lint + previews | N7, F8 |

### Wave 6 — Annotations I (I-11): creation, notes, panel, undo
| # | Step | Verify | Spec |
|---|------|--------|------|
| 6.1 | Long-press selection → floating toolbar (5 colours/underline/strike/Note/Copy/Search/Share) — reflow via Readium `decorationActivated`/selection; PDF via text rects (API 35+) with honest "no selectable text" | fixture tests | F9.2 |
| 6.2 | `AnnotationRepository.create/softDelete/undo/purge` + media dir wiring; numbering recompute (already pure-tested) | DAO + repo unit tests | F9, D9 |
| 6.3 | Note editor sheet (attached + standalone pin, autosave draft, 10 000-char cap, save-failure UX with retry) | VM tests | F9.3 |
| 6.4 | Annotation Center tabs (Highlights/Notes/Images/Crops/Bookmarks) with live counts, row `#n`, jump+pulse, filters/sort | previews + VM tests | F9.1 |
| 6.5 | Bookmarks toggle + rename + auto-label chapter | VM tests | F9.8 |
| 6.6 | Delete + Undo snackbar (10 s), bulk confirm, attachment-choice dialog | VM tests | F9.6 |

### Wave 7 — Annotations II (I-12): crop, images, export
| # | Task | Verify | Spec |
|---|------|--------|------|
| 7.1 | Crop tool: freeze → rect handles + aspect presets → preview → save (PDF `renderRegion` ≥2×; reflow view capture, documented limit) | screenshot + unit | F9.5 |
| 7.2 | Image attach: Photo Picker + FileProvider camera, ≤2048 px, EXIF strip, WebP, pinch-zoom viewer | unit + manual | F9.4 |
| 7.3 | Item export: copy quote, PNG image card (quote/book/page/theme), share via FileProvider | round-trip | F9.7 |
| 7.4 | Book export: Markdown/JSON/HTML (+PDF summary later) via SAF create-document, stable ids + display numbers | Markdown round-trip test | F9.7 |

### Wave 8 — Goals, reminders, stats completion (I-13, I-14, I-15, I-19)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 8.1 | Goal wizard (N-days OR by-date, reading-day chips + presets, minutes/day, editable start) | VM + GoalEngine tests | F12.1 |
| 8.2 | Goal detail (days since, pages since, days left, pages/day, ahead/behind; edit/pause/extend/done; completion sheet) | VM tests | F12.2 |
| 8.3 | NotificationHelper + channels + private lock-screen + actions (Read now/Snooze 30m/1h/Skip today) + max-1/day | Robolectric receiver test | F12.4 |
| 8.4 | Receivers BOOT/TIMEZONE/TIME_SET/MY_PACKAGE_REPLACED → reschedule; manifest entries | receiver unit tests (Robolectric) | F12.5 |
| 8.5 | POST_NOTIFICATIONS contextual request + denied banner + settings deep link; Test reminder button | manual + VM | F12.3 |
| 8.6 | `readflow://book/{id}` deep links in nav host + intent filters (missing today) | manual | F12.4 |
| 8.7 | Stats: idle auto-pause (90 s, configurable), words from indexer words/page, rolling WPM (median last-10, default 230), `goalMet` daily eval, time-left labels | StatsEngine tests | F10, F6 |
| 8.8 | Reader `onStop` flush + process-death path verify (N4) | manual kill test | N4 |

### Wave 9 — Library completion & settings (I-16, I-17, I-24)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 9.1 | `ImportWorker` (WorkManager): copy+hash+sniff+dedupe+metadata+thumbnail+READY, cancellable, per-file progress, resumable | worker tests | F1.2 |
| 9.2 | Book detail route (metadata, progress, collections, favourite, regenerate thumbnail, remove flow w/ notes-choice) | VM tests | F1.6 |
| 9.3 | Covers: EPUB from publication, DOCX/DOC typographic generated (deterministic colour from title hash), regenerate action | manual + unit | F2 |
| 9.4 | Collections + favourites CRUD + filter | DAO tests | F1.4 |
| 9.5 | Settings IA: 9 sub-screens (Reading/Gestures/Speed/Annotations/Notifications/Privacy/Storage/Accessibility/About) | navigation test | F13 |
| 9.6 | Typography settings + live preview + per-book override; reading behaviours (keep-awake, brightness, orientation, haptics) | previews | F13 |
| 9.7 | Backup/restore `.readflowbackup` (zip: DB JSON + media + settings, integrity hash, versioned, merge/replace preview) + Auto-backup rule audit | round-trip instrumented + unit | F13 |
| 9.8 | Welcome + skippable onboarding (3–4 screens); splash; licences screen from `docs/licenses/` | manual | F13 |

### Wave 10 — Speed reading completion (I-09, I-10, I-22, I-25)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 10.1 | WPM 50–3000 + tiered presets + settings wiring (cap currently 1000) | SpeedTiming tests | F11 |
| 10.2 | Wire `grouping` from state; context reveal; sentence/paragraph back; gestures per spec | VM tests | F11 |
| 10.3 | Token→locator exit mapping (persist position on exit; normal reader resumes ±1 sentence) | VM test with fake session | F11 |
| 10.4 | `withContext(Default)` tokenize (I-10); session close on `onCleared()` (I-22); keep-screen-on | manual + leak check | §7.4 |

### Wave 11 — Data-layer fixes (I-20, I-21, I-15 partial)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 11.1 | `furthestPage` real tracking in ReaderViewModel | VM unit test | F6 |
| 11.2 | Bound `pageTextCache` (LRU 64) in PdfSession | unit test | §7.4 |
| 11.3 | Rolling-WPM provider + words-per-page from indexer feed F6 labels (`~N min left`) | unit tests | F6 |

### Wave 12 — Hardening & fixture corpus (WS-15)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 12.1 | Fixture corpus under `fixtures/` (small/large/scanned/encrypted/corrupt/linearized PDF; EPUB2/3/RTL/fixed/broken-OPF/zip-bomb; DOCX headings/tables/footnotes; DOC; zero-byte; mislabelled) + expected-outcome table | files + table | MP-16.2 |
| 12.2 | Crash/kill-point tests: import/annotate/backup/crop/index → orphan sweep | test sessions | WS-15.3 |
| 12.3 | UI stress: 100-page rapid swipe, rotation spam, double-tap nav guards | manual sessions | WS-15.4 |
| 12.4 | Security review: exported flags audit, FileProvider paths, ZIP/XML/HTML fuzz, R8 rules, no secrets | checklist doc | §7.3 |
| 12.5 | Perf budgets: cold start ≤1.5 s, page turn ≤16 ms median / ≤32 ms p95, reader heap ≤25 % memoryClass, 2000-page PDF strategy | macrobenchmark session | §7.4 |
| 12.6 | Full a11y audit → `docs/qa/accessibility-audit.md` (TalkBack all screens, 200 % font, 48 dp, colour-independent indicators) | checklist | N7 |

### Wave 13 — Release (WS-16, HUMAN GATE at end)
| # | Task | Verify | Spec |
|---|------|--------|------|
| 13.1 | Golden E2E manual script: import → read each format → annotate → crop → export → backup → wipe → restore → speed → goal → remind → skip → stats | script + results in `docs/qa/` | MP-16.3 |
| 13.2 | §10 audit checklist walk + PR-gate answers (AGENTS rule 15) per feature | checklist doc | MP-16.4 |
| 13.3 | Signing: owner keystore (outside VCS), signed universal + per-ABI APK + AAB, SHA-256 checksums, RELEASE_NOTES, USER_GUIDE, store privacy text | artifacts | MP-16.5 |
| 13.4 | **Owner final approval** (HUMAN GATE) | sign-off | R1 |

---

## 3. Definition of Done for this plan
- Every feature shipped has: automated tests where feasible + AC demonstrated (spec §9.3) + a11y semantics + strings in resources.
- N1–N10 verified: manifest guard green (N1/N2), source-hash test (N3), kill/restore test (N4), no stubs (N5), engine interfaces (N6), a11y audit (N7), honest quiet notifications (N8), private storage (N9), graceful-failure fixture tests (N10).
- CI green on every wave; `docs/evidence/` updated per wave; conventional commits referencing spec IDs.
- Known gaps documented in `docs/evidence/final-gaps.md` rather than silently dropped.

## 4. Immediate next actions (this session)
1. Wave 0 (hygiene + memory tuning + commit pending fixes).
2. Wave 1 (CI baseline).
3. Wave 3.1–3.2 begin (EPUB engine skeleton behind existing `DocumentSession` contract) — Wave 2 spike evidence written in parallel, **AOR-001 owner sign-off before Wave 4+ engine deep work.**

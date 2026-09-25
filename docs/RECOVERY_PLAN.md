# ReadFlow — Production Recovery Plan
**Generated:** 2026-09-25 · Source: full audit of implementation vs `docs/BUILD_PLAN.md` + 4 blueprints
**Goal:** take the current ~Phase-2 skeleton to a signed, production-grade release APK.

## Ground rules (from AGENTS.md)
- Fix issues **one by one**, smallest-correct-change, never rewrite working architecture (rule 12).
- No magic numbers — named, documented constants (rule 13). No stubs, no TODO() (rule 5).
- Every step: implement → `./gradlew assembleDebug testDebugUnitTest lint` → tests → **commit** (rule 14).
- Non-negotiables N1–N10 are inviolable. Engine work is gated by Phase-0 spikes → ADR-001 (HUMAN GATE).
- Every interactive element: a11y semantics, 48 dp targets, strings in resources (rule 8).

## Status legend
☐ not started · ◐ in progress · ☑ done · ⛔ blocked / needs human

---

## WS-0 — Unblock the environment ☑
| # | Step | Evidence |
|---|---|---|
| 0.1 | Free ≥ 10 GB disk (Gradle 9.6 zip ~700 MB; full build several GB). Clean `~/.gradle/wrapper` partials + old builds. | `df -h` shows free space |
| 0.2 | `git add -A && git commit` snapshot of the 127 uncommitted files (chore: baseline skeleton) | first commit exists |
| 0.3 | Run `./gradlew assembleDebug testDebugUnitTest` → record green/red baseline in `docs/evidence/recovery-baseline.md` | evidence file |

**Exit:** builds run on this machine. Everything below depends on this.

---

## WS-1 — Phase 0 backfill: engine spikes → ADR-001 ⛔ [HUMAN GATE at 1.4]
| # | Step | Spec |
|---|---|---|
| 1.1 | **PDF spike** (in `spike/`): PdfRenderer vs AndroidX PDF 1.0.0-beta01 — page bitmap at scale/region, text extraction (or confirm absent), selection bounds, outline, password, 500-page open time, 16 KB page size. Record to `spike/results/pdf.md` | MP-0.2 |
| 1.2 | **Readium spike**: open EPUB in Compose host, positions count, decorations apply/remove, search, preferences, kill/restore locator, content iterator text, animated page turns. Record to `spike/results/epub.md` | MP-0.3 |
| 1.3 | **DOCX spike**: safe unzip + streaming parse → XHTML → EPUB3 → opens in Readium. Measure conversion. Evaluate legacy `.doc` library (size/SDK/licence). Record to `spike/results/docx.md` | MP-0.4 |
| 1.4 | Write `docs/decisions/ADR-001-engines.md` with measured results. **Owner signs off.** | GATE |

**Exit:** engine choices proven, not assumed. MP-1.1 evidence must be closed first (reboot → launch spike app).

---

## WS-2 — Typography & bundled fonts (blocking premium UI everywhere) ☑ ☑
| # | Step |
|---|---|
| 2.1 | Bundle OFL fonts (Literata, Inter; optional Atkinson Hyperlegible) in `core/ui/src/main/res/font/`; record licences in `docs/licenses/` |
| 2.2 | Extend `Typography.kt` with full M3 type scale wired to the bundled fonts; `Theme.kt` consumes it |
| 2.3 | Unit-test nothing here (visual) — verify via build + preview compile |

**Depends on:** WS-0. No new permissions/dependencies beyond font resources.

---

## WS-3 — Design system completion (spec §7.1) ◐ (tokens + components ☑; hero-screen adoption pending)
| # | Step |
|---|---|
| 3.1 | `Motion.kt` in `core/ui`: fast 120 ms / standard 250 ms / emphasized 400 ms tokens; spring configs (0.8/Medium sheets, 0.6/MediumLow feedback); `rememberReducedMotion()` reading Settings + `ANIMATOR_DURATION_SCALE == 0` |
| 3.2 | `Haptics.kt`: CONFIRM / REJECT / TICK helpers, gated by settings |
| 3.3 | Component library in `core/ui/components/`: `BookCard`, `ProgressBarWithLabel`, `Chip`, `AnnotationRow`, `ColourPicker`, `ScrubberWithPreview`, `GoalRing`, `StatCard`, `HeatMap`, `EmptyState` (exists), `ConfirmDialog`, `UndoSnackbar` — each with @Preview and a11y semantics |
| 3.4 | Reader theme palettes (7 themes from F13) contrast-checked ≥ 4.5:1 — extend existing `ReaderTheme` |

**Depends on:** WS-2. **Exit:** components compile with previews; hero screens (Library/Reader/Annotations) use them.

---

## WS-4 — Engine layer: make documents actually open (spec F3–F5, §4.3)
Per ADR-001 outcomes; sequence below assumes AndroidX PDF passes + Readium passes.
| # | Step |
|---|---|
| 4.1 | `:document:pdf`: promote spike code. Page text extraction + outline → `toc` + typed password flow (`PasswordRequired` → UI prompt → retry with password). Keep `PdfRenderer` fallback behind feature flag `PDF_NEW_ENGINE` (default off) |
| 4.2 | PDF search + `textWindow()` (speed-reading text) from the text layer; "No selectable text — scanned document" honest message when absent (edgecase §111) |
| 4.3 | LRU bitmap cache sized from `ActivityManager.memoryClass`; lazy render current ±2 pages; render strictly on `Dispatchers.IO`/default (fixes current Main-thread violation) |
| 4.4 | `:document:reflow`: Readium 3.3.0 host behind `ReflowEngineFactory` — open publication, positions, locator serialize/restore, decorations groups `annotations`/`search`/`pacer`, search service, preferences, content iterator `textWindow()` |
| 4.5 | DOCX→EPUB converter (`:document:reflow`): safe unzip (zip-slip/bomb/XXE guards — MP-3.3 code shared), streaming `XmlPullParser` of document/styles/numbering/footnotes/rels, XHTML mapping (headings/lists/tables/images/b/i/u/strike/links/footnotes→endnotes), sanitise, EPUB3 package + nav from headings, cached `files/converted/{bookId}.epub` with `converterVersion` |
| 4.6 | Legacy `.doc` per ADR-001 (library or honest "Please save as DOCX" error) |
| 4.7 | Word-count indexing worker (`totalWords`, `indexState` PENDING→READY with %) |

**Depends on:** WS-1 gate. **Exit:** open PDF/EPUB/DOCX programmatically with typed errors; converter fixture tests green.

---

## WS-5 — Data layer hardening (spec §5) ◐ (5.1, 5.3–5.5 ☑; 5.2 migration harness pending)
| # | Step |
|---|---|
| 5.1 | DAO tests (in-memory Room): books/positions/annotations/sessions/goals/reminders/daily-stats/collections CRUD + flows |
| 5.2 | Migration test harness (schema v1 exported; helper ready for v2) |
| 5.3 | `AnnotationPurgeWorker` (soft-delete > 24 h purge + media cleanup) + WorkManager scheduling on cold start |
| 5.4 | Numbering stress test: 1 000 deletes/inserts keep 1..N contiguous |
| 5.5 | `displayNumber` recompute on delete/undo is covered by flow (verify ordering by `sortKey, createdAt`) |

**Depends on:** WS-0. **Exit:** `testDebugUnitTest` green including new tests.

---

## WS-6 — Import & library production-grade (F1, F2)
| # | Step |
|---|---|
| 6.1 | Move import into `ImportWorker` (WorkManager): free-space check → copy+hash → magic-byte sniff (`%PDF-`, ZIP/`mimetype`/`[Content_Types].xml`, OLE2) → dedupe → metadata (title/author/pages/language via engines) → thumbnail → `READY`. Cancellable; per-file progress; summary sheet "3 added, 1 duplicate, 1 failed: why" |
| 6.2 | Multi-select picker (`OpenMultipleDocuments`) + "Open with" (`ACTION_VIEW`) and "Share to" (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`) intent filters → same queue. Content sniff validates mislabelled MIME |
| 6.3 | Background full-text indexing worker with inline "Indexing… 82 %" — never blocks library display |
| 6.4 | Library UI: Continue-reading section; grid/list toggle; sort (recent/title/author/progress/added); filters (status/format/favourites); multi-select (favourite/remove); skeleton page-counts until indexed |
| 6.5 | Book cards show `n / N pages · 42 % · 147 left · ~2 h 18 m` (F6 math, time-left from rolling WPM default 230) |
| 6.6 | Book detail screen: metadata, progress, collections, favourite, regenerate thumbnail, remove flow with "original file not affected" + notes-choice, N3 hash test |
| 6.7 | Collections + favourites (CRUD, filter) |
| 6.8 | EPUB cover from publication; DOCX/DOC generated typographic cover (deterministic colour from title hash, contrast-checked, 2–3-line fit) |

**Depends on:** WS-4, WS-5. **Exit:** F1/F2 ACs incl. mixed 20-file import without UI block; thumbnails ≤ 3 s.

---

## WS-7 — Reader production-grade: PDF (F3, F6-PDF)
| # | Step |
|---|---|
| 7.1 | Continuous scroll + paged modes; fit-width/fit-height/actual; pinch + double-tap zoom (1×–≥5×); tiled render when zoomed; rotation preserves position |
| 7.2 | TOC sheet from outline (jump + current highlight); internal links; password prompt UI with retry |
| 7.3 | Position restore: debounced writes (~1 s) + flush on `onPause/onStop` (D14); process-death restore test |
| 7.4 | F6 formulas unit tests (first/last page, 1-page book, zero-length, missing totals) — pure `ProgressMath` |

**Depends on:** WS-4. **Exit:** 500-page open < 1 s warm; scroll budget recorded in `docs/qa/`.

---

## WS-8 — Reader production-grade: EPUB/DOCX (F4, F6-reflow)
| # | Step |
|---|---|
| 8.1 | Compose host (AndroidView) — paginated + scroll, RTL, fixed-layout |
| 8.2 | Preferences UI: font/size/spacing/margins/theme/justification/hyphenation → Readium prefs, persisted per user |
| 8.3 | Animated page turns (Readium 3.2+ `animated = true`), reduced-motion → none |
| 8.4 | External links → confirm dialog → system browser (app has no INTERNET) |
| 8.5 | Chapter progress `Chapter 4 of 12 · chapter 63 % · book 42 %`; `~N min left` |
| 8.6 | Dismissible "reading view" banner for converted docs (F5) |

**Depends on:** WS-4. **Exit:** font change → kill → reopen same locator; highlights survive font-size changes.

---

## WS-9 — Reader chrome & gestures (F7, F8)
| # | Step |
|---|---|
| 9.1 | Overlay chrome: tap centre toggles; top bar (back/title/TOC/search/annotations/bookmark/⋮ Speed·Appearance·Crop); bottom scrubber + page label + % + pages left + chapter % |
| 9.2 | Scrub preview (PDF thumb / reflow label), commit on release; "Back to where I was" chip after big jumps |
| 9.3 | In-book search UI: incremental, snippets + page labels, next/prev, `search` decoration group cleared on close |
| 9.4 | Go-to-page dialog (tap progress label), range-validated |
| 9.5 | Gestures: configurable tap zones from settings (apply existing `tapZoneLeftPercent/rightPercent`, `leftHanded` — currently ignored), volume-key turn, swipe, long-press selection, system-gestures inset exclusion, predictive back |
| 9.6 | Immersive mode + edge-to-edge insets + cutouts; thumb-reach layout |
| 9.7 | Motion: shared-element cover→reader; page-turn slide+fade (PDF); overlay/progress animation via Motion tokens; reduced-motion honoured |

**Depends on:** WS-3, WS-7, WS-8. **Exit:** overlay never blocks selection; insets OK; reduced-motion UI test green.

---

## WS-10 — Annotations I: creation + panel (F9.1–F9.3, F9.6, F9.8)
| # | Step |
|---|---|
| 10.1 | Long-press text selection → floating toolbar: 5 colours, underline, strike, Note, Copy, Search, Share |
| 10.2 | PDF highlight = `PdfAnchor(page, normalized line rects, quote)`; reflow = Locator + quote prefix/suffix; decorations group `annotations` |
| 10.3 | Highlight tap → mini-menu (colour/note/delete); overlap allowed; re-anchor logic + detached state |
| 10.4 | Notes: attached + standalone pin; autosave draft; 10 000-char cap; save-failure UX "Couldn't save… draft preserved" + Retry |
| 10.5 | Bookmarks: top-bar toggle, auto-label chapter, rename, jump, tab |
| 10.6 | Annotation Center panel: bottom sheet (phone) / side pane (≥600 dp); tabs Highlights·Notes·Images·Crops·Bookmarks + live counts; row `#n` + colour dot + icon + quote/thumb + page/chapter + date; tap → jump + centre + pulse; filters colour/date; sort; LazyColumn keyed by id |
| 10.7 | Delete + Undo (10 s snackbar), bulk delete confirm, attachment-delete choice; purge after 24 h |

**Depends on:** WS-9. **Exit:** 1 000-annotation open < 300 ms; numbering contiguous after deletes; undo restores.

---

## WS-11 — Annotations II: images, crop, export (F9.4, F9.5, F9.7)
| # | Step |
|---|---|
| 11.1 | Image attach: camera via `TakePicture` + FileProvider (no CAMERA permission), gallery via Photo Picker; downscale ≤ 2048 px; strip EXIF; WebP under `annotations/{bookId}/`; pinch-zoom viewer |
| 11.2 | Crop tool: freeze view → draggable/resizable rect (free/1:1/4:3/16:9) → live preview → save; PDF re-render ≥2× density via `renderRegion` + `PdfAnchor` (re-croppable); reflow WebView capture (documented limit) |
| 11.3 | Item export: copy quote, PNG image card (quote/book/page/theme), share crop/image via FileProvider |
| 11.4 | Book export: Markdown/JSON/HTML/PDF summary via SAF create-document; stable ids + display numbers; round-trip test; N3 hash re-check |

**Depends on:** WS-10. **Exit:** F9 ACs complete; round-trip test green.

---

## WS-12 — Speed reading production-grade (F11, §6.1)
| # | Step |
|---|---|
| 12.1 | Rewrite timing core (pure Kotlin, test-first): tokenizer with sentence/paragraph/clause detection + lazy windows; ORP index rule; delay formula (base × long-word × punct × number × ramp, clamp 30–2500 ms); **elapsed-realtime deadline scheduler — remove `delay()` accumulation** (drift < 5 %/5 min) |
| 12.2 | WPM range 50–3000 (currently capped 1000); tiered presets Beginner/Intermediate/Advanced/Expert |
| 12.3 | RSVP UI: ORP letter emphasised on fixed centre guide; grouping 1/2/3/5; hard token swap under reduced-motion |
| 12.4 | Modes: dynamic chunking (2–4 words/clause), guided pacer on real page (decorations `pacer` / PDF rects), bolded anchors/cruise, auto-scroll pacer |
| 12.5 | Controls: play/pause, sentence/paragraph back, context reveal, bookmark word, 3-2-1 countdown, warm-up ramp 70 %→100 % over ~30 s, auto-pause on interruption, keep-screen-on |
| 12.6 | Gestures: tap play/pause, swipe ↑↓ ±25 WPM, ←→ sentence, long-press context, double-tap restart |
| 12.7 | Training: bundled original passages + comprehension questions (baseline test), Schulte tables/peripheral drills, progress charts |
| 12.8 | Honesty: `effectiveWpm = wpm × comprehension %`; self-rated comprehension + recall prompt; notice above ~900 WPM |
| 12.9 | Exit maps token → locator; normal reader resumes ±1 sentence; sessions logged `mode=SPEED`; 60-min soak test (heap ±10 %, drift < 5 %) |

**Depends on:** WS-4 (`textWindow` real), WS-9. **Exit:** timing tests + soak green.

---

## WS-13 — Goals, reminders, stats (F10, F12)
| # | Step |
|---|---|
| 13.1 | Goal engine alignment: finish-in-N-days OR finish-by-date; reading-day masks (presets every day/weekdays/weekends/custom); `dailyTarget = ceil(remaining / readingDaysLeft)`; minutes/day; ON_TRACK/AHEAD(n)/BEHIND(n)/DONE; **days since start**; **pages read since start**; live recalc |
| 13.2 | Goal wizard UI (per book from reader + Goals tab): book, N-days/by-date, day chips, optional minutes/day, editable start |
| 13.3 | Goal detail: start, target, days since, pages since, days left (calendar + reading days), pages/day today, ahead/behind; edit/pause/extend/mark done; completion summary sheet |
| 13.4 | Reminders: time picker + day chips + every-N-days; multiple reminders; snooze 30 m/1 h + Skip-today actions; deep link `readflow://book/{id}` → saved location (never home screen); private lock-screen copy; max one per reminder/day |
| 13.5 | Reliability: receivers BOOT_COMPLETED / MY_PACKAGE_REPLACED / TIMEZONE_CHANGED / TIME_SET → reschedule; contextual POST_NOTIFICATIONS on first reminder; denied → banner + settings deep link; reminder-health screen; "Test reminder" button |
| 13.6 | Stats: today/week/month/all-time; per-book stats; streak rules (reading day = ≥ min(goal minutes, 5 min) or ≥ 5 unique pages; unselected days neither extend nor break; rest-day tokens); heat-map; weekly bars |
| 13.7 | Session tracking: auto-pause 90 s idle + background; unique-page counting (displayed ≥ 3 s + forward navigation) — **replace `uniquePagesRead = pagesTotal`**; DST edge tests |

**Depends on:** WS-7/WS-8 (progress), WS-5. **Exit:** GoalEngine/Streak ACs; instrumented receiver test with injectable clock.

---

## WS-14 — Settings, a11y, backup, polish (F13)
| # | Step |
|---|---|
| 14.1 | Settings IA: 9 sub-screens (Reading · Gestures · Speed Reading · Annotations · Notifications · Privacy · Storage · Accessibility · About) — replace single scroll |
| 14.2 | Typography settings (family/size/line-height/spacing/margins/justify/hyphenation/column width) + per-book override + live preview |
| 14.3 | Reading behaviours: keep-awake, in-reader brightness (window only), orientation lock, tap zones, volume keys, haptics, animation level |
| 14.4 | Privacy screen (local-only statement, analytics off, crash off); Accessibility screen (text size, high contrast, reduced motion, larger controls, reader spacing) |
| 14.5 | Backup/restore: `.readflowbackup` zip (DB JSON + media + settings; integrity hash; versioned; merge/replace preview); Auto Backup rules include DB/settings, exclude books/caches; round-trip test |
| 14.6 | About: licences screen from `docs/licenses/`; privacy statement; diagnostics screen + Export diagnostics |
| 14.7 | First-run welcome + 3–4-screen skippable onboarding; system splash; file-missing relink UX |
| 14.8 | Full a11y audit: TalkBack every screen, 200 % font, ≥48 dp, colour-independent indicators, keyboard (arrows/Ctrl+F), reduced motion → `docs/qa/accessibility-audit.md` |
| 14.9 | String extraction sweep (no hardcoded UI strings), RTL check, locale-aware formats |

**Depends on:** WS-9..13 UIs. **Exit:** backup→wipe→restore green; a11y report complete.

---

## WS-15 — Hardening (Phase 13)
| # | Step |
|---|---|
| 15.1 | Baseline profiles + macrobenchmarks (startup ≤ 1.5 s, page turn median ≤ 16 ms / p95 ≤ 32 ms) → `docs/qa/` |
| 15.2 | LeakCanary 100 open/close cycles; reader heap ≤ 25 % memoryClass; 2 000-page PDF strategy |
| 15.3 | Crash/power-loss kill-point tests (import/annotate/backup/crop/index); orphan sweeper; storage-full paths |
| 15.4 | UI stress: 100-page rapid swipe, rotation spam, panel spam, worker races; double-tap nav guards |
| 15.5 | Security review: manifest guards, exported flags, FileProvider paths, ZIP/XML/HTML fuzz corpus, R8 rules audit, no secrets, dependency licence+vuln scan |
| 15.6 | APK size: universal ≤ 45 MB, per-ABI ≤ 30 MB; battery sample 1 h ≤ 4 % |

**Depends on:** feature-complete. **Exit:** budgets met or ADR-justified.

---

## WS-16 — CI & release (Phase 14) [HUMAN GATE at 16.4]
| # | Step |
|---|---|
| 16.1 | GitHub Actions: assembleDebug + unit tests + lint + detekt/ktlint; **manifest guard** (fail on INTERNET / READ_EXTERNAL_STORAGE / READ_MEDIA_* / MANAGE_EXTERNAL_STORAGE / USE_EXACT_ALARM); dependency-rule check; licence report; Gradle cache |
| 16.2 | Fixture corpus (`fixtures/`): small/large/scanned/encrypted/corrupt/linearized PDFs; EPUB2/3/RTL/fixed/broken-OPF/zip-bomb; DOCX headings/tables/footnotes/tracked-changes; legacy DOC; zero-byte; mislabelled — each with expected outcome |
| 16.3 | Golden E2E: import → read each format → annotate → crop → export → backup → wipe → restore → speed → goal → remind → skip → stats. Managed devices API 28/34/36 + 16 KB image |
| 16.4 | §10 audit checklist walked with evidence links; PR-gate answers (AGENTS rule 15) per feature |
| 16.5 | Signing: owner keystore outside VCS; signed universal + per-ABI APKs + AAB; SHA-256 checksums; `RELEASE_NOTES.md`; store assets; privacy text; `docs/USER_GUIDE.md`; **owner final approval** |

**Depends on:** WS-15. **Exit:** signed artifacts delivered.

---

## Icon & premium visual pass (folded into WS-3 + WS-14)
- Adaptive launcher icon: foreground vector + monochrome layer (spec §8.4 assets; current `ic_launcher.xml` reviewed at WS-3).
- Material Symbols outlined 24 dp everywhere; no mixed icon families.
- Premium details at WS-14.9: consistent corner radii 8/12/20/28, elevation tokens, ripple/press states, empty/error/loading states on every screen.

## Execution order (respecting dependencies)
```
WS-0 → WS-2 → WS-3 → (WS-1 gate ∥ WS-5) → WS-4 → WS-6 → WS-7 → WS-8 → WS-9
     → WS-10 → WS-11 → WS-12 → WS-13 → WS-14 → WS-15 → WS-16
```
Each WS is executed as micro-phase MPs per `docs/MICRO_PHASES.md`; mark ☑ here + evidence in `docs/evidence/` after every step.

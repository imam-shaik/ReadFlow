# ReadFlow — Micro-Phase Implementation Breakdown
### Fine-grained task list derived from `docs/BUILD_PLAN.md` §9.2 (v1.2)

> **How to use:** Each **MP** (micro-phase) is one agent session / PR-sized unit.
> Rule: finish MP → green build + tests → commit with spec IDs → next MP.
> Master phases 0–14 map to groups of MPs below. Human gates marked **[GATE]**.
> Do not start an MP until all its **Depends on** MPs are done.

---

## Legend
| Symbol | Meaning |
|--------|---------|
| **MP-0.x** | Phase 0 — Engine spike |
| **MP-1.x** | Phase 1 — Bootstrap & design system |
| **MP-2.x** | Phase 2 — Data layer |
| **MP-3.x** | Phase 3 — Import & library |
| **MP-4.x** | Phase 4 — PDF reader |
| **MP-5.x** | Phase 5 — EPUB reader |
| **MP-6.x** | Phase 6 — DOCX/DOC |
| **MP-7.x** | Phase 7 — Reader chrome & gestures |
| **MP-8.x** | Phase 8 — Annotations I |
| **MP-9.x** | Phase 9 — Annotations II |
| **MP-10.x** | Phase 10 — Speed reading |
| **MP-11.x** | Phase 11 — Goals, reminders, stats |
| **MP-12.x** | Phase 12 — Settings, a11y, backup |
| **MP-13.x** | Phase 13 — Hardening |
| **MP-14.x** | Phase 14 — QA & release |

Status legend: `☐` not started · `◐` in progress · `☑` done · `⛔` blocked/waiting gate

---

## Phase 0 — Engine spike **[GATE after MP-0.4]**

### MP-0.1 — Spike project scaffold
- **Goal:** Throwaway Android project under `spike/` that compiles and runs on API 28 emulator.
- **Tasks:**
  - [ ] `spike/settings.gradle.kts` + `build.gradle.kts` (AGP, Kotlin pinned)
  - [ ] Empty MainActivity, launches
  - [ ] Add test PDF/EPUB/DOCX fixtures under `spike/fixtures/`
  - [ ] Script to install fixtures via `adb push` (no storage permission in spike)
- **Depends on:** —
- **Exit:** `./gradlew :spike:assembleDebug` green; app opens on API 28.

### MP-0.2 — PDF engine spike (D3)
- **Goal:** Prove AndroidX PDF 1.0.0-beta01 meets F3 requirements.
- **Tasks:**
  - [ ] Add `pdf-viewer-fragment` / `pdf-compose` (pin exact version from Maven)
  - [ ] Open 500-page fixture; record open time (cold/warm)
  - [ ] Render page bitmap at arbitrary scale + region (for crop)
  - [ ] Text selection + **selection bounds** coordinates
  - [ ] Extract page text (for search + speed reading)
  - [ ] Outline/TOC listing
  - [ ] Password-protected PDF prompt flow
  - [ ] Scanned/image-only PDF → confirm "no selectable text" path
  - [ ] 16 KB page-size check if any native lib present
  - [ ] Log results → `spike/results/pdf.md`
- **Depends on:** MP-0.1
- **Exit:** Pass/fail table filled; fallback PDFium candidate noted if fail.

### MP-0.3 — Readium EPUB spike (D4)
- **Goal:** Prove Readium Kotlin 3.3.0 meets F4 requirements.
- **Tasks:**
  - [ ] Add Readium libs (pin 3.3.0)
  - [ ] Open EPUB in Compose host (`AndroidView` / fragment container)
  - [ ] Count `positions`; jump to locator; kill process → restore locator
  - [ ] Apply/remove highlight decorations (group + id)
  - [ ] Search service hits
  - [ ] Preferences: font size change → locator stable
  - [ ] Content iterator text window (for speed reading)
  - [ ] Animated page turn (`animated = true`) frame check
  - [ ] Log → `spike/results/epub.md`
- **Depends on:** MP-0.1
- **Exit:** Pass/fail table filled.

### MP-0.4 — DOCX→EPUB converter spike (D5) + ADR-001 **[GATE]**
- **Goal:** Convert fixture DOCX → EPUB → open in Readium; decide DOC path.
- **Tasks:**
  - [ ] Unzip DOCX safely (zip-slip + bomb guards prototype)
  - [ ] Parse `document.xml`, `styles.xml`, `numbering.xml`, media (streaming)
  - [ ] Emit XHTML: headings, lists, tables, images, bold/italic, footnotes
  - [ ] Package EPUB3 + `nav.xhtml` from headings
  - [ ] Open result in Readium host from MP-0.3
  - [ ] Measure conversion time (target: 300-page DOCX < 5 s mid-range)
  - [ ] Evaluate legacy `.doc` library options (size ≤ +8 MB/ABI, API 28, licence)
  - [ ] Write `docs/decisions/ADR-001-engines.md` with all three spike results
- **Depends on:** MP-0.2, MP-0.3
- **Exit:** ADR-001 written; **owner signs off** before Phase 1.

---

## Phase 1 — Bootstrap & design system **[GATE after MP-1.6]**

### MP-1.1 — Repo & Gradle skeleton
- **Goal:** Multi-module Android project that builds.
- **Tasks:**
  - [ ] Root `settings.gradle.kts` including all modules from §4.2
  - [ ] `gradle/libs.versions.toml` — pin AGP, Kotlin, KSP, Compose BOM, Room, Hilt, WorkManager, DataStore, Navigation, Coil, Readium, AndroidX PDF (from ADR-001)
  - [ ] Convention plugins (`build-logic/`): `android.application`, `android.library`, `kotlin.library`, `compose`, `hilt`, `room`
  - [ ] Empty `:app` + empty leaf modules (`:core:model`, `:core:data`, `:core:ui`, `:document:api`, …) each compiling
  - [ ] Dependency-rule Gradle task: `feature:*` must not depend on `document:pdf|reflow`
  - [ ] `.gitignore` (Android + local.properties)
- **Depends on:** Phase 0 gate passed
- **Exit:** `./gradlew assembleDebug` green on empty shell.

### MP-1.2 — CI pipeline baseline
- **Goal:** Every PR runs build + tests + guards.
- **Tasks:**
  - [ ] GitHub Actions (or equiv): `assembleDebug`, unit tests, lint, ktlint/detekt
  - [ ] **Manifest guard** step: fail if release manifest has `INTERNET`, `READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`, `USE_EXACT_ALARM`
  - [ ] Dependency-rule check step
  - [ ] Licence report step (stub OK until deps settle)
  - [ ] Cache Gradle
- **Depends on:** MP-1.1
- **Exit:** PR run green on empty project.

### MP-1.3 — App shell, Hilt, navigation routes
- **Goal:** App launches to empty Library placeholder; type-safe nav graph exists.
- **Tasks:**
  - [ ] Hilt in `:app` + `@AndroidEntryPoint` MainActivity
  - [ ] Navigation Compose host with all routes from §4.1 (stubs for screens)
  - [ ] Bottom nav: Library · Goals · Stats · Settings
  - [ ] Deep-link intent filters: `readflow://…` (handlers stubbed)
  - [ ] `ResultState<T>` sealed interface in `:core:ui` (or `:core:model`)
  - [ ] Empty `AppError` typed-error hierarchy
- **Depends on:** MP-1.1
- **Exit:** Manual: tap each bottom-nav tab → empty placeholder screen.

### MP-1.4 — Design tokens & themes (F13 partial, §7.1)
- **Goal:** 7 themes + type scale + spacing/radii/motion tokens compile and switch at runtime.
- **Tasks:**
  - [ ] Color roles per theme: Light, Dark, Sepia, AMOLED, Paper, High-contrast, Auto
  - [ ] Type scale (UI Inter; reading Literata — bundle fonts, licences in `docs/licenses/`)
  - [ ] Spacing 4-dp grid, corner radii, elevation
  - [ ] `Motion` object: fast/standard/emphasized, springs; reads `reduceMotion`
  - [ ] Haptic pattern constants (`CONFIRM`, `REJECT`, `TICK`)
  - [ ] Theme switcher (temporary debug toggle) + Compose previews for each theme
- **Depends on:** MP-1.3
- **Exit:** Previews show all 7 themes; contrast spot-check body ≥ 4.5:1.

### MP-1.5 — Core component library
- **Goal:** Spec §7.1 components with previews + screenshot tests.
- **Tasks:**
  - [ ] `BookCard`, `ProgressBarWithLabel`, `Chip`, `AnnotationRow`, `ColourPicker`
  - [ ] `ScrubberWithPreview`, `GoalRing`, `StatCard`, `HeatMap`, `EmptyState`
  - [ ] `ConfirmDialog`, `UndoSnackbar`
  - [ ] Roborazzi/Paparazzi screenshot tests for each
  - [ ] A11y semantics on every interactive component (contentDescription, role, 48 dp)
- **Depends on:** MP-1.4
- **Exit:** Previews + screenshot tests green; a11y lint clean.

### MP-1.6 — Signature screen mockups **[GATE]**
- **Goal:** Owner approves hero designs before feature UI.
- **Tasks:**
  - [ ] Compose mockups (no real data): Library, Reader+overlay, Annotation Center, Speed reader, Goal wizard, Stats, Settings
  - [ ] Light + dark × phone + tablet variants → `docs/design/`
  - [ ] Export screenshots for review
- **Depends on:** MP-1.5
- **Exit:** **Owner approves tokens + 3 hero screens** (Library, Reader, Annotation Center).

---

## Phase 2 — Data layer

### MP-2.1 — Room schema v1 + entities
- **Goal:** All §5 entities compile; schema exported.
- **Tasks:**
  - [ ] `BookEntity`, `ReadingPositionEntity`, `AnnotationEntity`, `SessionEntity`, `GoalEntity`, `ReminderEntity`, `DailyStatEntity`, collections, `collection_books`
  - [ ] Type converters (JSON for anchors/locations via kotlinx.serialization)
  - [ ] Indices per §5 (incl. unique `sha256`)
  - [ ] `schemaVersion` 1; export schemas dir
  - [ ] Room + KSP wired in `:core:data`
- **Depends on:** MP-1.1
- **Exit:** `assembleDebug` green; schema JSON exported.

### MP-2.2 — DAOs + repository interfaces
- **Goal:** Full CRUD/queries for all entities.
- **Tasks:**
  - [ ] `BookDao`, `PositionDao`, `AnnotationDao`, `SessionDao`, `GoalDao`, `ReminderDao`, `DailyStatDao`, `CollectionDao`
  - [ ] Flows for library list, annotation tabs (with counts), positions
  - [ ] Repository interfaces in `:core:model` or thin `:core:data` API
  - [ ] DAO instrumented tests (in-memory Room)
- **Depends on:** MP-2.1
- **Exit:** DAO tests green.

### MP-2.3 — Annotation numbering (D9) — pure logic
- **Goal:** Contiguous **per-book (one sequence across all types)** display numbers, repository-computed *(erratum 2026-10-02, ADR-004: was "per-type")*.
- **Tasks:**
  - [ ] Pure Kotlin `computeDisplayNumbers(list): Map<id, Int>` (sort by `sortKey, createdAt`; filter `deletedAt == null`)
  - [ ] Unit tests: empty, single type, mixed types, delete middle, insert before existing, ties
  - [ ] Wire into AnnotationRepository
- **Depends on:** MP-2.2
- **Exit:** Numbering unit tests green (incl. delete/insert cases).

### MP-2.4 — App-private file store + atomic writes (D6)
- **Goal:** Safe copy/hash/delete under `files/books`, `thumbnails`, `annotations`, `converted`.
- **Tasks:**
  - [ ] `FileStore` with atomic write (temp → fsync → rename)
  - [ ] SHA-256 streaming hasher
  - [ ] Directory layout + orphan sweeper stub
  - [ ] Unit tests: atomicity (simulate crash mid-write), hash correctness
- **Depends on:** MP-1.1
- **Exit:** File store tests green.

### MP-2.5 — DataStore settings repository
- **Goal:** Typed settings (theme, font, tap zones, reduce motion, flags…).
- **Tasks:**
  - [ ] `SettingsRepository` (DataStore): theme, typography, reader prefs, feature flags (`PDF_NEW_ENGINE`, etc. default off), reminder defaults
  - [ ] Unit tests for defaults + migration
- **Depends on:** MP-1.3
- **Exit:** Settings round-trip tests green.

### MP-2.6 — Soft-delete + purge worker
- **Goal:** Annotations soft-delete now; purge after 24 h cold start.
- **Tasks:**
  - [ ] `deletedAt` set on delete; queries filter it
  - [ ] WorkManager `AnnotationPurgeWorker` (deletes rows + media files > 24 h)
  - [ ] Tests: purge only old soft-deleted; media removed
- **Depends on:** MP-2.2, MP-2.4
- **Exit:** Purge tests green.

### MP-2.7 — Migration test harness
- **Goal:** Ready for future schema bumps from day one.
- **Tasks:**
  - [ ] Migration test helper (export v1 → test helper)
  - [ ] Document process in `docs/`
- **Depends on:** MP-2.1
- **Exit:** Harness runs (trivial pass on v1).

---

## Phase 3 — Import, library, thumbnails

### MP-3.1 — SAF import entry points (F1.1)
- **Goal:** Picker + Open-with + Share-to all reach a single import queue.
- **Tasks:**
  - [ ] `ACTION_OPEN_DOCUMENT` multi-select (MIME list + `octet-stream`)
  - [ ] Intent filters: `ACTION_VIEW` / `ACTION_SEND` / `ACTION_SEND_MULTIPLE`
  - [ ] Persistable URI permissions for the session
  - [ ] Route all to `ImportManager.enqueue(uris)`
- **Depends on:** MP-2.4, MP-1.3
- **Exit:** Pick 3 files → enqueue logged (UI can be fake).

### MP-3.2 — Import worker pipeline (F1.2 core)
- **Goal:** Cancellable, resumable stream-copy + hash + sniff + duplicate check.
- **Tasks:**
  - [ ] `ImportWorker` (WorkManager): free-space check → copy+hash → magic-byte sniff (`%PDF-`, ZIP/`mimetype`, OLE2) → SHA-256 duplicate → insert `BookEntity` `PENDING`
  - [ ] Progress via `setProgress` (per-file %)
  - [ ] Cancellation mid-copy → no orphan file, no half-row (test)
  - [ ] Summary result: added / duplicate / failed(+reason)
  - [ ] Unit tests for sniff + dedupe logic
- **Depends on:** MP-3.1, MP-2.1, MP-2.4
- **Exit:** Worker tests green; kill-mid-import leaves clean state.

### MP-3.3 — Safety guard rails (F1.3, §7.3)
- **Goal:** ZIP-bomb, zip-slip, XXE, max-size protections.
- **Tasks:**
  - [ ] Safe unzip: canonical path check, max entries, max uncompressed size/ratio
  - [ ] XML parser factory with external entities disabled
  - [ ] Max file size setting (default 1 GB) → typed error
  - [ ] Unit tests with malicious fixtures (path traversal, huge ratio)
- **Depends on:** MP-3.2
- **Exit:** Security fixture tests green.

### MP-3.4 — Metadata extraction + status READY
- **Goal:** After copy, engine reads title/author/pages/language → `READY`.
- **Tasks:**
  - [ ] PDF: page count, title/author from metadata (thin call into `:document:api`)
  - [ ] EPUB: Readium publication metadata (via `:document:reflow` spike code promoted)
  - [ ] DOCX:暂 stub (filled in Phase 6) — title from filename
  - [ ] Update `BookEntity`; emit progress
  - [ ] Background **indexing worker** stub: sets `indexState` PENDING→READY with % progress UI hook
- **Depends on:** MP-3.2, MP-0.2/0.3 interfaces
- **Exit:** Import a PDF+EPUB → rows `READY` with page counts.

### MP-3.5 — Thumbnail generation (F2)
- **Goal:** Every book gets a WebP thumbnail ≤ 3 s typical.
- **Tasks:**
  - [ ] PDF: render page 1 ~360×540 → WebP q80 → `thumbnails/{id}.webp`
  - [ ] EPUB: OPF cover or generated cover
  - [ ] Generated cover: deterministic hue from title hash, contrast-safe text, 2–3 lines
  - [ ] `ThumbnailWorker` queue; shimmer placeholder in UI
  - [ ] Coil memory+disk cache; decode at card size
  - [ ] Regenerate action (book detail)
- **Depends on:** MP-3.4, MP-2.4
- **Exit:** Import corpus → all have thumbs; process-death keeps thumbs.

### MP-3.6 — Library UI (F1.4–F1.5)
- **Goal:** Production Library screen with real data.
- **Tasks:**
  - [ ] Sections: Continue reading (horizontal, recency) + All books
  - [ ] Grid/list toggle; sort (recent/title/author/progress/added)
  - [ ] Filters: status, format, collection, favourites
  - [ ] Search title/author; multi-select (collection, favourite, remove)
  - [ ] `BookCard` with `n / N pages · % · left` (skeleton until indexed)
  - [ ] Empty state explains import
  - [ ] `ResultState` sealed handling on screen
  - [ ] Import progress banner + summary sheet ("3 added, 1 dup, 1 failed")
  - [ ] UI tests: empty, loading, populated, multi-select
- **Depends on:** MP-3.2, MP-3.5, MP-1.5, MP-2.2
- **Exit:** F1.4/F1.5 ACs demonstrated; 20-file mixed import never blocks UI.

### MP-3.7 — Book detail + remove flow (F1.6)
- **Goal:** Detail screen; remove never touches original (N3).
- **Tasks:**
  - [ ] Book detail: cover, metadata, progress, collections, favourite, regenerate thumb, delete
  - [ ] Remove dialog: "original not affected" + choose keep/remove notes archive
  - [ ] Delete app copy, cache, thumb, position, sessions, annotations (after undo window)
  - [ ] **N3 test:** hash+existence of source URI unchanged after annotate+remove
- **Depends on:** MP-3.6, MP-2.6
- **Exit:** N3 instrumented test green.

### MP-3.8 — Collections & favourites
- **Goal:** Organise library.
- **Tasks:**
  - [ ] CRUD collections; add/remove books
  - [ ] Favourite toggle
  - [ ] Filter by collection/favourite in Library
  - [ ] Tests
- **Depends on:** MP-3.6
- **Exit:** Collection flows tested.

---

## Phase 4 — PDF reader

### MP-4.1 — `PdfEngine` interface + AndroidX impl (from spike)
- **Goal:** Production wrapper around chosen PDF engine.
- **Tasks:**
  - [ ] Promote spike code into `:document:pdf`
  - [ ] Implement `DocumentEngineFactory` / `DocumentSession` subset for PDF
  - [ ] Typed errors: `Corrupt`, `PasswordRequired`, `WrongPassword`, `Unsupported`, `Drm`, `TooLarge`, `Io`
  - [ ] Hilt binding in `:app`
  - [ ] Unit tests for error mapping
- **Depends on:** MP-0.2, MP-1.1, MP-4 depends on ADR
- **Exit:** Can open session programmatically; errors typed.

### MP-4.2 — PDF viewer: modes, zoom, cache
- **Goal:** Readable PDF UI meeting F3.
- **Tasks:**
  - [ ] Continuous scroll + single-page paged modes
  - [ ] Fit-width / fit-height / actual; pinch + double-tap zoom (1×–≥5×)
  - [ ] Lazy render current ±2; LRU bitmap cache from `memoryClass`
  - [ ] Tiled rendering when zoomed; large pages downscaled
  - [ ] Rotation preserves position
  - [ ] Optional invert filter (default off)
- **Depends on:** MP-4.1
- **Exit:** F3 ACs: 500-page open < 1 s warm; scroll budget met (record benchmark).

### MP-4.3 — PDF TOC, links, password, selection
- **Goal:** Navigation + input features.
- **Tasks:**
  - [ ] Outline → TOC sheet; jump
  - [ ] Internal link taps
  - [ ] Password prompt UI → retry/fail typed errors
  - [ ] Long-press text selection + selection bounds
  - [ ] **No silent fallback:** image-only PDF → "No selectable text" message
- **Depends on:** MP-4.2
- **Exit:** Password + scanned-PDF manual tests pass.

### MP-4.4 — PDF progress publication (F6-PDF)
- **Goal:** Page/percent/fraction flow to Library + reader chrome. *(erratum 2026-10-04, ADR-010: percent = **pages fully read ÷ total**, so the top of page 107/254 reads **41 %**, not the 42 % printed in the F6 examples; arrival at the last page reads **100 %** by the issue #7 contract instead of waiting for a scroll to the bottom.)*
- **Tasks:**
  - [ ] `ProgressSnapshot` from engine
  - [ ] Debounced position writes (~1 s) + flush onPause/onStop (D14)
  - [ ] Update `ReadingPositionEntity` + `BookEntity.totalPages`
  - [ ] Process-death restore test (PDF)
- **Depends on:** MP-4.2, MP-2.2
- **Exit:** Kill → reopen same page/y; unit tests for F6 formulas (PDF row).

---

## Phase 5 — EPUB reader

### MP-5.1 — `ReflowEngine` + Readium session
- **Goal:** Production Readium host behind interface.
- **Tasks:**
  - [ ] `:document:reflow` wraps Readium 3.3.0
  - [ ] Open publication, positions, locator serialize/restore
  - [ ] Decorations API (groups: `annotations`, `search`, later `pacer`)
  - [ ] Search service → `Flow<SearchHit>`
  - [ ] Content iterator `textWindow()` for speed reading
  - [ ] Preferences apply + persist
- **Depends on:** MP-0.3, MP-1.1
- **Exit:** Session tests: open/positions/search/prefs/restore.

### MP-5.2 — EPUB reader UI
- **Goal:** Paginated + scroll reading with chrome hooks.
- **Tasks:**
  - [ ] Compose host (`AndroidView`)
  - [ ] Paginated + scroll modes; RTL; fixed-layout support
  - [ ] Font/size/spacing/margins/theme preferences UI (maps to Readium)
  - [ ] Animated page turns (Readium 3.2+ `animated=true`); respect reduced-motion
  - [ ] Footnote popups where supported; image tap-zoom
  - [ ] External links → confirm dialog → system browser (app has no INTERNET)
- **Depends on:** MP-5.1, MP-1.5
- **Exit:** F4 AC: font change → kill → reopen same locator; highlights survive.

### MP-5.3 — EPUB TOC + progress (F6-reflow)
- **Goal:** TOC + positions-based progress + chapter progress.
- **Tasks:**
  - [ ] TOC nested list, current chapter highlight, jump+animate
  - [ ] `ProgressSnapshot` from positions / totalProgression
  - [ ] Chapter progress label (`Chapter 4 of 12 · chapter 63 % · book 42 %`)
  - [ ] `~N min left` from rolling WPM (default 230, session median)
  - [ ] Process-death restore (EPUB)
- **Depends on:** MP-5.2, MP-4.4 (shared F6 math)
- **Exit:** F6 ACs for reflow; process-death test green.

### MP-5.4 — Word-count indexing worker
- **Goal:** `totalWords` for time-left + speed reading stats.
- **Tasks:**
  - [ ] Worker walks content iterator once → `totalWords`, `indexState=READY`
  - [ ] UI inline progress "Indexing… n %" (non-blocking)
  - [ ] Large-book: never block library (metadata+thumb first)
- **Depends on:** MP-5.1, MP-3.4
- **Exit:** Index updates card live; kill mid-index recovers.

---

## Phase 6 — DOCX / DOC

### MP-6.1 — DOCX parser (safe unzip + XML)
- **Goal:** Stream DOCX parts without OOM.
- **Tasks:**
  - [ ] Reuse MP-3.3 safe unzip
  - [ ] XmlPullParser: `document.xml`, `styles.xml`, `numbering.xml`, `footnotes.xml`, `_rels`
  - [ ] Media extraction to temp
  - [ ] Unit tests on fixture corpus
- **Depends on:** MP-0.4, MP-3.3
- **Exit:** Parse fixtures without exception.

### MP-6.2 — DOCX → XHTML semantic mapping
- **Goal:** Reading-grade HTML.
- **Tasks:**
  - [ ] Styles → headings, lists, tables, images, b/i/u/strike/sub/sup, links, footnotes→endnotes, page breaks→sections
  - [ ] Sanitize: no scripts/external URLs; data/local images only
  - [ ] Golden-file tests
- **Depends on:** MP-6.1
- **Exit:** Golden XHTML matches expected for each fixture.

### MP-6.3 — EPUB3 packaging + cache (F5)
- **Goal:** `files/converted/{bookId}.epub` with versioning.
- **Tasks:**
  - [ ] Package XHTML + nav from headings + cover (image or typographic)
  - [ ] Store `converterVersion`; regenerate only if version changes
  - [ ] Progress callback + off-main-thread
  - [ ] Performance: 300-page DOCX < 5 s mid-range (measure)
- **Depends on:** MP-6.2, MP-5.1
- **Exit:** Converted EPUB opens in reader; timing recorded.

### MP-6.4 — DOCX/DOC in library + banner + DOC decision
- **Goal:** Full F5 UX.
- **Tasks:**
  - [ ] Import detects DOCX → convert pipeline → `readablePath` = converted cache
  - [ ] Dismissible banner: "reading view; layout may differ"
  - [ ] Legacy DOC: spike result from ADR-001 → implement OR friendly "save as DOCX" error
  - [ ] Fixture corpus AC: TOC/images/tables/highlights/search/progress/speed all work as EPUB
- **Depends on:** MP-6.3, MP-3.6, MP-5.x
- **Exit:** F5 ACs on full fixture corpus; DOC ADR executed.

---

## Phase 7 — Reader chrome & gestures

### MP-7.1 — Reader overlay chrome (F7)
- **Goal:** Top/bottom bars, scrubber, immersive.
- **Tasks:**
  - [ ] Tap centre toggles overlay
  - [ ] Top: back, title, TOC, search, Annotations, bookmark, ⋮ (Speed, Appearance, Crop)
  - [ ] Bottom: scrubber + page label + % + pages left + chapter %
  - [ ] Scrub preview (PDF thumb or reflow label); commit on release
  - [ ] "Back to where I was" chip after big jumps
  - [ ] Immersive mode + edge-to-edge insets + display cutouts
  - [ ] Thumb-reach layout (one-handed)
- **Depends on:** MP-4.4, MP-5.3, MP-1.5
- **Exit:** Overlay never blocks selection; insets OK on phone/foldable.

### MP-7.2 — In-book search UI (F7)
- **Goal:** Incremental search with overlay highlights.
- **Tasks:**
  - [ ] Search bar + result list (snippet + page label)
  - [ ] Next/prev; jump
  - [ ] Temporary highlight group `search` (clear on close)
  - [ ] Works PDF + EPUB + DOCX
- **Depends on:** MP-4.3, MP-5.1, MP-6.4
- **Exit:** Search ACs per format.

### MP-7.3 — Go-to-page dialog
- **Goal:** Tap progress label → numeric jump.
- **Tasks:**
  - [ ] Dialog validates range; jumps; updates furthest if forward
  - [ ] Reflow: map page# → position index (document limitation in help text)
- **Depends on:** MP-7.1
- **Exit:** Dialog tests green.

### MP-7.4 — Gestures: tap zones, swipes, zoom (F8)
- **Goal:** Production gesture set without breaking system gestures.
- **Tasks:**
  - [ ] Tap zones 25/50/25 configurable + left-handed swap + volume-key turn (setting)
  - [ ] Swipe L/R paged; vertical scroll continuous
  - [ ] Long-press → selection
  - [ ] Pinch/double-tap (PDF/images)
  - [ ] Drags starting in `WindowInsets.systemGestures` ignored
  - [ ] Predictive back enabled
  - [ ] Gesture settings screen (partial — full IA in Phase 12)
- **Depends on:** MP-7.1
- **Exit:** System back/home always win; F8 gesture tests.

### MP-7.5 — Motion integration (F8)
- **Goal:** Signature animations only where specified.
- **Tasks:**
  - [ ] Shared-element book cover → reader
  - [ ] EPUB native animated turns; PDF slide+fade default / none option
  - [ ] Overlay show/hide; progress tween; annotation pulse + counter bump
  - [ ] Sheets spring; list delete/undo; goal ring fill
  - [ ] Reduced-motion (`Settings` + `ANIMATOR_DURATION_SCALE`) → fades/none
  - [ ] Macrobenchmark: page turn median ≤ 16 ms, p95 ≤ 32 ms
- **Depends on:** MP-7.1, MP-1.4
- **Exit:** Benchmarks recorded; reduced-motion UI test green.

### MP-7.6 — Adaptive layout: two-page, multi-window (§7.6)
- **Goal:** API 36 adaptive requirements.
- **Tasks:**
  - [ ] Window size classes; library column adapt
  - [ ] Landscape ≥600 dp two-page spread (PDF + paginated EPUB)
  - [ ] Annotation Center side pane ≥600 dp (prep for Phase 8)
  - [ ] Multi-window / fold posture smoke tests
- **Depends on:** MP-7.1
- **Exit:** Tablet/foldable emulator checks pass.

---

## Phase 8 — Annotations I (highlights, notes, bookmarks, panel)

### MP-8.1 — Annotation data layer wiring (F9 + D8/D9)
- **Goal:** Repositories + numbering live; ready for UI.
- **Tasks:**
  - [ ] `AnnotationRepository` CRUD + soft delete + tabs/counts queries
  - [ ] Anchor types: `PdfAnchor`, `ReflowAnchor` serialize
  - [ ] Display numbers (MP-2.3) exposed to UI
  - [ ] 1000-annotation query perf test (< 300 ms open)
- **Depends on:** MP-2.3, MP-2.6
- **Exit:** Repo tests green.

### MP-8.2 — Annotation Center panel UI (F9.1)
- **Goal:** Per-book panel with tabs and jump-and-pulse.
- **Tasks:**
  - [ ] Modal bottom sheet (phone) / side pane (≥600 dp)
  - [ ] Tabs: Highlights · Notes · Images · Crops · Bookmarks + live counts
  - [ ] Row: `#n`, colour dot + icon (colour-independent), quote/thumb, page/chapter, note preview, date
  - [ ] Tap → jump + centre + pulse
  - [ ] Filters colour/date; search; sort reading-order/date
  - [ ] LazyColumn keys by id; 1000-row smooth
- **Depends on:** MP-8.1, MP-7.1, MP-7.6
- **Exit:** F9.1 ACs; 1000-annotation perf test.

### MP-8.3 — PDF highlight creation (F9.2 PDF)
- **Goal:** Select → toolbar → coloured highlights as normalized rects.
- **Tasks:**
  - [ ] Floating toolbar after selection: 5 colours, underline, strike, Note, Copy, Search, Share
  - [ ] Instant create + animation + counter bump
  - [ ] Store `PdfAnchor(page, rects, quote)` per line-box
  - [ ] Overlap allowed; merge/split on edit
  - [ ] Tap highlight → mini-menu (colour, note, delete)
  - [ ] Render decorations from anchors on open
- **Depends on:** MP-4.3, MP-8.1
- **Exit:** Highlight round-trip + process-death test (PDF).

### MP-8.4 — Reflow highlight creation (F9.2 EPUB/DOCX)
- **Goal:** Readium decorations group `annotations`.
- **Tasks:**
  - [ ] Selection → same toolbar
  - [ ] Locator range + quote prefix/suffix for re-anchor
  - [ ] Apply/remove decorations; survive font-size change
  - [ ] Re-anchor logic: locator miss → quote search → detached state
- **Depends on:** MP-5.1, MP-8.1
- **Exit:** Highlight survives font change; re-anchor unit tests.

### MP-8.5 — Notes (F9.3)
- **Goal:** Attached + standalone notes with draft safety.
- **Tasks:**
  - [ ] Note on highlight; standalone pin at location (margin icon)
  - [ ] Markdown-lite (optional); autosave draft; max 10 000 chars
  - [ ] Save-failure UX: "Couldn't save… draft preserved" + Retry
  - [ ] Notes tab rows
- **Depends on:** MP-8.3/8.4, MP-8.2
- **Exit:** F9.3 ACs; draft-recovery test.

### MP-8.6 — Bookmarks (F9.8)
- **Goal:** Toggle + list + rename.
- **Tasks:**
  - [ ] Top-bar toggle creates bookmark annotation
  - [ ] Auto-label chapter; rename; jump; tab row
- **Depends on:** MP-8.2, MP-7.1
- **Exit:** Bookmark flows tested.

### MP-8.7 — Delete + Undo (F9.6)
- **Goal:** Safe delete everywhere.
- **Tasks:**
  - [ ] Swipe/⋮ → Delete → animate out → Snackbar "Deleted · Undo" (10 s)
  - [ ] Soft delete; purge worker already (MP-2.6)
  - [ ] Bulk delete confirms
  - [ ] Highlight with note/image → "delete attachments?" default all
  - [ ] Undo restores number + media
- **Depends on:** MP-8.2, MP-2.6
- **Exit:** F9.6 ACs; number stability after delete/insert unit tests.

---

## Phase 9 — Annotations II (images, crop, export)

### MP-9.1 — Image attach (F9.4)
- **Goal:** Camera/gallery → stored WebP, no permissions.
- **Tasks:**
  - [ ] `TakePicture` + FileProvider (no CAMERA permission)
  - [ ] Photo Picker gallery (no storage permission)
  - [ ] Downscale ≤ 2048 px; strip EXIF; WebP → `annotations/{bookId}/{id}.webp`
  - [ ] Attach to any annotation; viewer pinch-zoom
  - [ ] Images tab
- **Depends on:** MP-8.1, MP-8.5
- **Exit:** F9.4 ACs; EXIF stripped test.

### MP-9.2 — Crop tool (F9.5)
- **Goal:** Freeze → rectangle → save to Crops tab.
- **Tasks:**
  - [ ] Freeze view; draggable/resizable rect; aspect presets free/1:1/4:3/16:9
  - [ ] Live preview; Save/Cancel
  - [ ] PDF: re-render region ≥2× density; store `PdfAnchor` (re-croppable)
  - [ ] Reflow: WebView/view capture (documented resolution limit)
  - [ ] Optional caption; Crops tab numbered row
- **Depends on:** MP-4.1 (renderRegion), MP-8.2, MP-7.1
- **Exit:** F9.5 ACs; PDF crop sharpness check.

### MP-9.3 — Export: item-level (F9.7 partial)
- **Goal:** Copy quote; share image card; share crop/image.
- **Tasks:**
  - [ ] Copy quote
  - [ ] Render PNG image card (quote, book, page, theme-aware) → share sheet
  - [ ] Share crop/image file via FileProvider
- **Depends on:** MP-8.x, MP-9.1/9.2
- **Exit:** Share intents work; screenshot of card reviewed.

### MP-9.4 — Export: book-level formats (F9.7)
- **Goal:** Markdown, JSON, HTML, PDF summary via SAF.
- **Tasks:**
  - [ ] Export all annotations: MD / JSON / HTML / PDF summary
  - [ ] SAF `ACTION_CREATE_DOCUMENT` + share sheet
  - [ ] Stable ids + display numbers in exports
  - [ ] Round-trip test: export MD numbers match panel
  - [ ] Originals unchanged (N3 hash re-check after export)
- **Depends on:** MP-9.3, MP-8.1
- **Exit:** F9.7 ACs; round-trip + N3 tests green.

---

## Phase 10 — Speed reading

### MP-10.1 — Tokenizer + ORP + timing (pure Kotlin) §6.1
- **Goal:** Test-first speed engine core.
- **Tasks:**
  - [ ] `Tokenizer`: Unicode whitespace, punctuation, sentence/paragraph/clause, locator per token
  - [ ] Lazy windows (~2000 tokens); never whole book
  - [ ] ORP index function
  - [ ] Delay formula: base × long-word × punct × number × ramp; clamp 30–2500 ms
  - [ ] Elapsed-realtime deadline scheduler (no `delay()` drift)
  - [ ] Exhaustive unit tests (table of expected delays)
- **Depends on:** — (pure; can parallel after MP-1.1)
- **Exit:** Timing tests green; drift design documented.

### MP-10.2 — `TextSource` adapters
- **Goal:** Feed tokenizer from PDF/EPUB/DOCX.
- **Tasks:**
  - [ ] Adapter: `DocumentSession.textWindow()` → tokens with locators
  - [ ] PDF text layer; Readium content iterator for reflow
  - [ ] Unit tests with mocks
- **Depends on:** MP-10.1, MP-4.1, MP-5.1, MP-6.4
- **Exit:** Tokens + locators from each format in tests.

### MP-10.3 — Speed reader UI: RSVP + ORP (mode 1)
- **Goal:** Production RSVP screen.
- **Tasks:**
  - [ ] Entry from reader ⋮ → Speed read at current location
  - [ ] Fixed centre guide; ORP letter emphasised
  - [ ] Grouping 1/2/3/5 word presets (Beginner→Expert WPM tiers)
  - [ ] Punctuation-aware timing; long-word compensation
  - [ ] Hard token swap under reduced-motion
  - [ ] WPM 50–3000; presets; ±10/±25; play/pause; sentence/paragraph back
  - [ ] 3-2-1 countdown; warm-up ramp 70%→100% over ~30 s
  - [ ] Gestures: tap play/pause, swipe WPM/sentence, long-press context, double-tap restart
  - [ ] Auto-pause: call, background, screen off; keep-screen-on
- **Depends on:** MP-10.2, MP-1.4, MP-7.1
- **Exit:** RSVP runs; controls ACs.

### MP-10.4 — Modes 2–5: chunking, pacer, bold, auto-scroll
- **Goal:** Full production mode set.
- **Tasks:**
  - [ ] Dynamic chunking (2–4 words / clause phrases; true WPM honest)
  - [ ] Guided pacer/focus bars on real page (reflow decorations `pacer`; PDF text rects)
  - [ ] Bolded anchors / cruise mode
  - [ ] Auto-scroll pacer
  - [ ] Context reveal (pause → surrounding sentences → resume)
- **Depends on:** MP-10.3, MP-5.1, MP-4.2
- **Exit:** Each mode usable; position sync works.

### MP-10.5 — Training + drills + honesty metrics
- **Goal:** Offline training with comprehension.
- **Tasks:**
  - [ ] Bundled original passages + comprehension questions (baseline)
  - [ ] RSVP ramp, chunking, Schulte/peripheral drills
  - [ ] Progress charts
  - [ ] `effectiveWpm = wpm × comprehension%`; no "read perfectly" copy
  - [ ] Suggestion "Try 450 WPM" only after ≥3 sessions ≥80% comprehension
  - [ ] Notice above ~900 WPM re: comprehension drop
  - [ ] Self-rated comprehension + recall prompt for user's books (no auto quiz)
- **Depends on:** MP-10.3, MP-1.4
- **Exit:** Training ACs; honesty copy review.

### MP-10.6 — Speed appearance + persistence + soak
- **Goal:** Settings, sync with reader, reliability.
- **Tasks:**
  - [ ] Font/size/weight, ORP colour, theme, guide lines, chunk width, dyslexia font option
  - [ ] Exit maps token → locator; normal reader resumes ±1 sentence
  - [ ] Sessions logged `mode=SPEED`
  - [ ] Stats integration (words, WPM)
  - [ ] **60-min soak @ 900 WPM:** heap ±10 %, tick drift < 5 % / 5 min
- **Depends on:** MP-10.4, MP-11.4 (stats), MP-12.x settings
- **Exit:** Soak test green; exit-position AC.

---

## Phase 11 — Goals, reminders, stats

### MP-11.1 — `GoalEngine` pure Kotlin (F12.2)
- **Goal:** All math unit-tested first.
- **Tasks:**
  - [ ] `readingDaysLeft` with day mask + "today counts if unmet"
  - [ ] `remaining`, `dailyTarget`, `dailyMinutes`
  - [ ] Status ON_TRACK / AHEAD(n) / BEHIND(n) / DONE
  - [ ] Days since start; pages since start
  - [ ] Tests: week boundaries, DST, masks, 1-day goal, already-met today, ahead/behind
- **Depends on:** — (parallel-safe)
- **Exit:** GoalEngine tests green.

### MP-11.2 — Goal wizard UI (F12.1)
- **Goal:** Per-book goal creation/edit.
- **Tasks:**
  - [ ] Finish in N days OR by date
  - [ ] Reading-day chips (presets: every day / weekdays / weekends / custom)
  - [ ] Optional minutes/day; start date editable
  - [ ] Goal detail: start, target, days since, pages since, days left, pages/day, ahead/behind, live recalc
  - [ ] Edit / pause / extend / mark done; finish → summary sheet
- **Depends on:** MP-11.1, MP-1.5, MP-2.2
- **Exit:** F12.1/2 ACs on device.

### MP-11.3 — Reminder scheduling (F12.3, D10)
- **Goal:** Reliable inexact reminders.
- **Tasks:**
  - [ ] Time picker + day chips / every-N-days; multiple reminders
  - [ ] Per-goal or global "Read now"
  - [ ] `POST_NOTIFICATIONS` requested only on first reminder creation; denied → banner + settings deep link
  - [ ] Channels: Reading reminders (default), Goal updates (low)
  - [ ] AlarmManager inexact (`setAndAllowWhileIdle` / `setWindow` ≥10 min)
  - [ ] Optional precise toggle → `SCHEDULE_EXACT_ALARM` only if `canScheduleExactAlarms()`
  - [ ] On fire: skip if target met or `skipDate`; schedule next DST-safe via `java.time`
  - [ ] Receivers: BOOT_COMPLETED, MY_PACKAGE_REPLACED, TIMEZONE_CHANGED, TIME_SET → reschedule all
  - [ ] Reminder health screen (OEM battery guidance) + Test reminder button
- **Depends on:** MP-11.1, MP-2.2, MP-1.3
- **Exit:** Instrumented receiver test with injectable clock; Doze/reboot matrix filled.

### MP-11.4 — Notifications content (F12.4)
- **Goal:** Honest, private, actionable notifications.
- **Tasks:**
  - [ ] Title "Reading time"; body `Book · pages A → B today (≈min)`
  - [ ] Lock screen private (public copy no book title)
  - [ ] Actions: Read now (deep link to **saved location**), Snooze 30m/1h, Skip today
  - [ ] Max one per reminder per day; no guilt copy
  - [ ] Settings "Turn off"
- **Depends on:** MP-11.3, MP-1.3 deep links, MP-4.4/5.3 positions
- **Exit:** Notification ACs + deep-link opens correct page.

### MP-11.5 — Session tracking engine (F10 partial)
- **Goal:** Accurate sessions + unique pages.
- **Tasks:**
  - [ ] Foreground + screen-on session; auto-pause 90 s idle (configurable) + on background
  - [ ] Page "read": displayed ≥ 3 s + forward navigation (anti flip-through)
  - [ ] Unique pages per book; words; mode NORMAL|SPEED
  - [ ] `SessionEntity` + `DailyStatEntity` writes off main thread
  - [ ] Local date + zone stored; DST/travel tests
- **Depends on:** MP-4.4, MP-5.3, MP-2.2
- **Exit:** Session unit tests (midnight, timezone, flip-through).

### MP-11.6 — Stats engine + streaks (F10)
- **Goal:** Streak rules correct.
- **Tasks:**
  - [ ] Streak: reading day = ≥ min(goal minutes, 5 min) OR ≥ 5 unique pages
  - [ ] Unselected days neither extend nor break streak
  - [ ] Optional rest-day tokens
  - [ ] Current/longest streak; aggregation today/week/month/all-time
  - [ ] Edge-case tests: midnight, TZ change, skipped days, month boundary
- **Depends on:** MP-11.5, MP-11.1 (day masks)
- **Exit:** Streak tests green.

### MP-11.7 — Stats dashboard UI
- **Goal:** Premium stats screens.
- **Tasks:**
  - [ ] Today/week/month/all-time cards (time, pages, words)
  - [ ] Per-book stats (progress, pages, words, time, avg speed, sessions)
  - [ ] Streak display; calendar heat-map; weekly bar chart (custom composables, offline)
  - [ ] Bottom-nav Stats destination
- **Depends on:** MP-11.6, MP-1.5, MP-1.3
- **Exit:** F10 ACs demonstrated.

---

## Phase 12 — Settings, a11y, i18n, backup

### MP-12.1 — Settings IA shell (F13)
- **Goal:** Proper IA, not one long list.
- **Tasks:**
  - [ ] Sub-screens: Reading · Gestures · Speed Reading · Annotations · Notifications · Privacy · Storage · Accessibility · About
  - [ ] Deep-linkable routes (already in nav graph)
- **Depends on:** MP-1.3, MP-1.5
- **Exit:** All sub-screens navigable (content may be partial).

### MP-12.2 — Reader settings content
- **Goal:** Typography, themes, reading behaviours.
- **Tasks:**
  - [ ] Themes (7) + live preview; typography (family, size, line height, spacing, margins, justify, hyphenation, column width)
  - [ ] Per-book override
  - [ ] Keep-awake, in-reader brightness (window only), orientation lock, tap zones, volume key, haptics, animation level
  - [ ] Library default sort/view
- **Depends on:** MP-12.1, MP-1.4, MP-2.5, MP-7.4
- **Exit:** Settings persist + apply live in reader.

### MP-12.3 — Gestures / Speed / Annotations / Notifications / Storage settings
- **Goal:** Complete remaining sub-screens.
- **Tasks:**
  - [ ] Gestures: tap zone config, left-handed, volume, predictive-back note
  - [ ] Speed: default WPM, punctuation pause strength, ORP colour, chunk width, dyslexia font
  - [ ] Annotations: default highlight colour, export prefs
  - [ ] Notifications: reminder list entry, channels, permission status
  - [ ] Storage: cache size, clear cache, export/import backup entry, diagnostics entry
- **Depends on:** MP-12.1, MP-10.6, MP-11.3, MP-9.4
- **Exit:** Each control wired + tested.

### MP-12.4 — Privacy + Accessibility settings screens
- **Goal:** Explicit screens from Design/edgecase.
- **Tasks:**
  - [ ] Privacy: local-only statement, analytics off, crash reports off, "content never shared"
  - [ ] Accessibility: text size, high contrast, reduced motion, larger controls, SR optimization, reader spacing
  - [ ] These settings actually drive theme/motion/a11y scaling
- **Depends on:** MP-12.1, MP-1.4, MP-1.5
- **Exit:** Toggles visibly change app behaviour.

### MP-12.5 — Backup / restore (F13)
- **Goal:** `.readflowbackup` round-trip.
- **Tasks:**
  - [ ] Export: zip = DB JSON + annotation media + settings [+ optional book files with size shown]
  - [ ] Import: merge/replace with preview; integrity hash; versioned
  - [ ] Auto Backup rules: include DB/settings, exclude books/caches
  - [ ] **AC:** backup → wipe → restore green (tests)
- **Depends on:** MP-2.x, MP-9.x media, MP-12.1
- **Exit:** Round-trip test green.

### MP-12.6 — About, licences, diagnostics
- **Goal:** Compliance + debuggability.
- **Tasks:**
  - [ ] Licences screen from `docs/licenses/` (Readium, fonts, etc.)
  - [ ] Privacy statement ("no data leaves your device")
  - [ ] Developer diagnostics screen (debug + export path in release)
  - [ ] Export diagnostics: local ring-buffer file via SAF
  - [ ] No raw exceptions / no private content in logs
- **Depends on:** MP-1.4 (fonts/licences), MP-12.1, D18 logging
- **Exit:** Licences match inventory; diagnostics file opens.

### MP-12.7 — First-run, onboarding, splash, file-missing
- **Goal:** Polish entry + recovery UX.
- **Tasks:**
  - [ ] Splash: system splash → logo, short
  - [ ] First-run: "Welcome to ReadFlow. Your private reading space." + Import first doc
  - [ ] Optional 3–4-screen onboarding (library/reading/goals/done), skippable
  - [ ] File-missing relink/remove UX (Design §112) — wired for any future link-mode + SAF restore
  - [ ] App icon final assets
- **Depends on:** MP-12.1, MP-3.6, MP-1.5
- **Exit:** Fresh install walk-through recorded.

### MP-12.8 — Full accessibility audit + fixes
- **Goal:** §7.5 pass.
- **Tasks:**
  - [ ] TalkBack pass every screen; purpose-based labels
  - [ ] 200 % font no critical truncation
  - [ ] ≥48 dp targets; contrast automated checks
  - [ ] Colour-independent highlight indicators
  - [ ] Keyboard: arrows page turn, Ctrl+F search; focus order
  - [ ] Reduced-motion respected globally
  - [ ] CI a11y checks in UI tests
  - [ ] Write `docs/qa/accessibility-audit.md`
- **Depends on:** MP-12.2–7, MP-7.x, MP-8.x, MP-10.x, MP-11.7
- **Exit:** Audit doc complete; fixes landed.

### MP-12.9 — i18n readiness + string extraction
- **Goal:** D17: all strings in resources, RTL-safe.
- **Tasks:**
  - [ ] Hardcoded-string sweep → `strings.xml`
  - [ ] RTL layout check (`forceRTL`)
  - [ ] Locale-aware number/date formatting
- **Depends on:** MP-12.x UI complete enough
- **Exit:** Lint `HardcodedText` clean; RTL smoke OK.

---

## Phase 13 — Hardening

### MP-13.1 — Baseline profiles + macrobenchmarks
- **Goal:** Hit §7.4 budgets.
- **Tasks:**
  - [ ] Baseline profile module (startup, library scroll, page turn, open book)
  - [ ] Macrobenchmarks recorded into `docs/qa/`
  - [ ] Startup ≤ 1.5 s cold interactive; page turn frame budgets
- **Depends on:** Phases 1–12 feature-complete
- **Exit:** Budgets met or ADR-justified variance.

### MP-13.2 — Memory, leaks, large-book
- **Goal:** Stability under load.
- **Tasks:**
  - [ ] LeakCanary debug run: 100 open/close cycles clean
  - [ ] Reader heap ≤ 25 % memoryClass; LRU bounds verified
  - [ ] 2000-page PDF strategy confirmed (no full render/index block)
  - [ ] Low-end emulator pass
- **Depends on:** MP-13.1
- **Exit:** No leaks; memory budget recorded.

### MP-13.3 — Crash-recovery + power-loss tests
- **Goal:** edgecase §115–116.
- **Tasks:**
  - [ ] Kill during: import, annotate, backup, crop, migration, index
  - [ ] Process death mid-operation → restart → no corrupt partial state
  - [ ] Orphan-file sweeper verified
  - [ ] Storage-full + cache-corruption paths (§67–68)
- **Depends on:** Phases 2–9
- **Exit:** All kill-points tested green.

### MP-13.4 — UI stress + concurrency
- **Goal:** edgecase §114, §71–77.
- **Tasks:**
  - [ ] Rapid: swipe 100 pages, zoom, search, switch books, rotate, background/resume, annotation panel spam
  - [ ] Worker races (import + index + thumbnail + purge together)
  - [ ] Nav races / double-tap guards
  - [ ] DB under concurrent writes
- **Depends on:** Feature-complete
- **Exit:** Stress script/tests green; no ANR/crash.

### MP-13.5 — Security review + fuzz
- **Goal:** §7.3 sign-off.
- **Tasks:**
  - [ ] Verify manifest guards, exported flags, FileProvider paths, allowBackup rules
  - [ ] ZIP/XML/HTML sanitisation fuzz with malicious corpus
  - [ ] Intent-filter inputs validated by content sniff
  - [ ] R8 rules audit; no secrets in VCS
  - [ ] Dependency licence + vulnerability scan
  - [ ] 16 KB page-size verification if native libs
- **Depends on:** MP-3.3, MP-6.x, MP-1.2
- **Exit:** Security checklist signed; fuzz corpus pass.

### MP-13.6 — Data-integrity, numbering, export, N3 sweep
- **Goal:** Final data safety net.
- **Tasks:**
  - [ ] Orphan cleanup tests (§75–77)
  - [ ] Annotation numbering stress (1000 deletes/inserts)
  - [ ] Export round-trip again after all features
  - [ ] N3: originals unchanged after full annotate/crop/export/remove flows
  - [ ] Backup→wipe→restore again
  - [ ] Feature flags all default-off verified; no fake UI buttons
- **Depends on:** MP-9.4, MP-12.5, MP-8.x
- **Exit:** Integrity suite green.

### MP-13.7 — APK size + R8 + battery
- **Goal:** Release-shaped artifacts.
- **Tasks:**
  - [ ] Universal ≤ 45 MB, per-ABI ≤ 30 MB
  - [ ] R8 + resource shrinking on; rules minimal and documented
  - [ ] 1 h reading battery sample recorded
  - [ ] Import throughput ≥ 60 MB/s reference (UI never blocked)
- **Depends on:** MP-13.1
- **Exit:** Size/battery numbers in `docs/qa/`.

---

## Phase 14 — QA & release **[GATE]**

### MP-14.1 — Fixture corpus + golden E2E
- **Goal:** §8.2 corpus all green on device matrix.
- **Tasks:**
  - [ ] Gradle Managed Devices: API 28, 34, 36; one 16 KB page image
  - [ ] Golden E2E: import → read each format → annotate → speed → goal → remind → backup → restore → remove
  - [ ] Malformed corpus (corrupt, DRM, huge, password, zip-bomb) → graceful N10 messages
  - [ ] Manual device matrix fill-in (`docs/qa/manual-tests.md`)
- **Depends on:** MP-13.x
- **Exit:** All automated green; manual matrix complete.

### MP-14.2 — §10 audit with evidence links
- **Goal:** Full checklist checked.
- **Tasks:**
  - [ ] Walk every §10 checkbox; link test/report/PR
  - [ ] AGENTS.md rule 15 PR-gate answers for every shipped feature
  - [ ] Licence inventory matches in-app screen
  - [ ] Diagnostics + flags-off verification
- **Depends on:** MP-14.1
- **Exit:** §10 fully checked; zero unchecked boxes without ADR.

### MP-14.3 — Release artifacts + store prep **[GATE]**
- **Goal:** Ship.
- **Tasks:**
  - [ ] Owner supplies keystore (outside VCS)
  - [ ] Signed universal + per-ABI APKs + AAB; checksums
  - [ ] Release notes; store assets; privacy text/Data Safety if Play
  - [ ] `docs/USER_GUIDE.md`
  - [ ] Re-check Play target-SDK deadline (K10) before upload
  - [ ] **Owner final approval**
- **Depends on:** MP-14.2
- **Exit:** Artifacts delivered; owner signs release.

---

## Dependency graph (high level)

```
Phase0 ──► Phase1 ──► Phase2 ──► Phase3 ──► Phase4 ──► Phase7 ──► Phase8 ──► Phase9
              │                    │           │           │           │
              │                    └───────────┴──► Phase5 ─┘           │
              │                                    │                   │
              │                                    └──► Phase6 ────────┤
              │                                                       │
              ├──► MP-10.1 (parallel pure) ──► Phase10 ◄──────────────┤
              │                        Phase11 ◄── Phase4/5 progress  │
              └──► Phase12 (settings/a11y/backup) ◄── Phase8–11 UIs    │
                                    │                                  │
                                    ▼                                  │
                              Phase13 (hardening) ◄────────────────────┘
                                    │
                                    ▼
                              Phase14 (QA/release) [GATE]
```

**Parallelizable early:** MP-10.1 (pure timing), MP-11.1 (pure GoalEngine) can start during Phase 1–3.

---

## Counts
| Master phase | Micro-phases | Human gates |
|---|---|---|
| 0 Engine spike | 4 | after MP-0.4 |
| 1 Bootstrap/design | 6 | after MP-1.6 |
| 2 Data layer | 7 | — |
| 3 Import/library | 8 | — |
| 4 PDF reader | 4 | — |
| 5 EPUB reader | 4 | — |
| 6 DOCX/DOC | 4 | — |
| 7 Chrome/gestures | 6 | — |
| 8 Annotations I | 7 | — |
| 9 Annotations II | 4 | — |
| 10 Speed reading | 6 | — |
| 11 Goals/reminders/stats | 7 | — |
| 12 Settings/a11y/backup | 9 | — |
| 13 Hardening | 7 | — |
| 14 QA/release | 3 | after MP-14.3 |
| **Total** | **86 MPs** | **3 gates** |

---

## How to run an MP (agent prompt stub)

```
Read AGENTS.md and docs/BUILD_PLAN.md and docs/MICRO_PHASES.md.
Execute MP-{X.Y}: {title}.
Tasks: (paste checklist).
Depends on: {IDs} — verify they are ☑.
Before coding: list files/modules touched + tests to write.
Implement; build + test continuously.
Finish: update this file ☑, write docs/evidence/mp-{X.Y}.md
(what built, commands+results, AC checklist, gaps, risks).
Do not start any other MP. Answer AGENTS.md rule 15 PR gate.
```

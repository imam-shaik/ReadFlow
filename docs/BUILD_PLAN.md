# ReadFlow — Build Plan for an AI Coding Agent
### Fully offline Android reader: PDF · EPUB · DOCX/DOC · highlights · notes · vector authoring · crop · speed reading · goals & reminders

> Document status: v1.2, written 24 Sep 2026 (research-verified; full four-blueprint cross-check in §15). "ReadFlow" and `com.example.readflow` are **placeholders** — the owner can rename (see §13).
> Sources: the owner's blueprints (`Design.txt`, `detail imp.txt`, `edgecase check…`, `imp engineering.txt`) as base; audited, corrected and made executable. **Verified live versions (Sep 2026):** Readium Kotlin Toolkit **3.3.0** (BSD-3, 3 Jun 2026; 3.2.0 added animated EPUB page turns); AndroidX PDF **1.0.0-beta01** (26 Aug 2026; `pdf-viewer-fragment`, `pdf-core`, `pdf-ink`, `pdf-ocr-play-services`, `pdf-compose`); Compose Animation **1.12.0** stable. Where this document disagrees with the blueprints, this document wins (list in §0.3).

---

## 0. How to use this document

### 0.1 For the human owner
1. Save **this file** as `docs/BUILD_PLAN.md` in the new repo and the `AGENTS.md` block from §9.1 as `AGENTS.md` in the repo root, then give the agent both.
2. Run the phases in §9 **in order**. Do not skip Phase 0. Approve at the marked **HUMAN GATES**.
3. After each phase, check the phase's exit gate. Do not let the agent start the next phase while a gate is red.

### 0.2 For the AI agent
- This file is the specification. Every requirement has an ID (`N#` non-negotiable, `D#` decision, `F#` feature, `R#` owner request). Reference IDs in commits and PRs.
- **Never guess library versions or APIs.** Look up current stable versions (Google Maven, Maven Central, official docs) and pin them in `gradle/libs.versions.toml`. Several libraries here move fast (AndroidX PDF is beta as of Aug 2026; AGP is on 9.x).
- If something here conflicts with reality (an API no longer exists, a licence blocks use), stop, write a short `docs/decisions/ADR-xxx.md`, choose the safest alternative that still satisfies the non-negotiables, and continue. Ask the human only at HUMAN GATES.

### 0.3 What was changed versus the two uploaded blueprints
| Uploaded blueprint said | This plan does | Why |
|---|---|---|
| Optional cloud AI / RAG / sync layers | **Removed from V1**; only on-device features later (§12) | Owner requirement R17: completely offline |
| "Use a mature EPUB engine" (unspecified) | **Readium Kotlin Toolkit** (BSD-3), pinned after Phase 0 | Locators, highlights (decorations), search, preferences are already solved |
| DOC/DOCX "isolated engine" (unspecified) | **DOCX → normalized EPUB conversion**, then same reader as EPUB (D5) | Android has no Word renderer; this reuses highlights/search/progress |
| "Page 107 of 254" for reflowable books | Use Readium **positions** as stable pages (D7) | Positions do not change with font size |
| Exact alarms suggested for reminders | **Inexact by default**, optional exact toggle (D10) | Play/Android policy on exact alarms |
| PDF via AndroidX PDF "evaluate" | Phase-0 spike with pass/fail criteria (D3) | Library is beta; must not build on an unproven assumption |
| Manifest permissions unspecified | **No `INTERNET`, no storage permissions**, enforced by CI (N1, N2) | Provable offline + privacy; no Play storage-permission review |
| 20+ tiny modules | ~13 modules (§4) | Fewer moving parts for an agent; merge further if builds get slow |

---

## 1. Product summary

A premium, fully offline Android reading app. The user **imports** the books they want (PDF, EPUB, DOCX, DOC). Only imported books appear in the library. Each book has a reading experience with page/percent progress, a per-book **Annotation Center** (numbered highlights, notes, vector drawings, shapes, typed text, images, stickers, crops, bookmarks), a modern speed-reading mode, and reading goals with day-selectable reminders. Writing and annotation tools are capability-aware: PDF supports full page-space authoring; EPUB/DOCX use stable locator-attached objects rather than drifting free-floating overlays.

### 1.1 Non-negotiables
| ID | Rule | Enforcement |
|---|---|---|
| N1 | **Fully offline.** Release manifest has **no** `android.permission.INTERNET`. No analytics, no crash-reporting SDK, no ads, no cloud. WebView network loads blocked. | CI step greps the merged release manifest; WebView `blockNetworkLoads` + `shouldInterceptRequest` deny non-local |
| N2 | **Never scan storage.** No `READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`. Books enter only through the system file picker (SAF), "Open with", or "Share to". | Manifest check + code search test |
| N3 | **Never modify or delete the user's original files.** Annotations live in the app database (sidecar). Exports create new files. | Unit/instrumented test: source file hash unchanged after annotate/delete/remove |
| N4 | **Exact position restore**: closing/killing the app and reopening returns to the same location. | Instrumented test with process death |
| N5 | Every feature marked done has automated tests **and** its acceptance criteria demonstrated. No stubs, no `TODO()` in shipped paths. | CI + Definition of Done (§9.3) |
| N6 | Document engines sit behind interfaces; UI never touches a PDF/EPUB library directly. | Module dependency rules (§4.2) |
| N7 | Accessibility from day one: TalkBack, font scale up to 200 %, ≥48 dp targets, reduced-motion respected, colour-independent highlight indicators. | Compose a11y tests + manual checklist |
| N8 | Notifications are honest and quiet: user-chosen days/times only, snooze/skip/disable always available, no guilt copy, no annotation text on lock screen. | Review + test |
| N9 | Data is private: app-private storage, no sharing except explicit user action (export/share). Backups are user-initiated files. | Security review (Phase 13) |
| N10 | Corrupt, huge, password-protected or DRM-protected files fail **gracefully** with a clear message, never crash. | Fixture corpus tests (§8.2) |

---

## 2. Owner requests → where they are satisfied (traceability)

| ID | Owner request (paraphrased) | Spec | Phase |
|---|---|---|---|
| R1 | Android APK for book reading | §8.4 (APK + AAB) | 14 |
| R2 | PDF, EPUB, DOC formats as industry standard | F3–F5, D3–D5 | 4–6 |
| R3 | Only load books the user added, not every file in storage | F1, N2 | 3 |
| R4 | Show thumbnails properly | F2 | 3 |
| R5 | Show how many pages in each book | F6 (page model), D7 | 3–6 |
| R6 | Progress bar: % completed, pages read, pages left | F6 | 3–7 |
| R7 | Per-book panel storing highlights, numbered 1, 2, … | F9 | 8 |
| R8 | Add text (notes) | F9.3 | 8 |
| R9 | Add / export image in the panel | F9.4, F9.7 | 9 |
| R10 | Area-crop tool that saves into the panel | F9.5 | 9 |
| R11 | Proper delete support | F9.6, F1.6 | 8–9 |
| R12 | Professional modern speed reading | F11 | 10 |
| R13 | Gesture page change, animations | F8 | 7 |
| R14 | Choose Kotlin or Flutter | D1 | 1 |
| R15 | Premium UI/UX | §7.1 design system, F8 | 1, 7, 12 |
| R16 | Reminders: choose days, number of days to finish, days since start | F12 | 11 |
| R17 | Fully offline | N1 | all |
| R18 | Production-grade, audited, nothing missed | §10 audit, §9 gates | 13–14 |
| R19 | Research current best practice | §3 (decisions cite current platform facts) | 0 |
| R20 | Detailed plan for an AI agent | this document | — |
| R21 | Integrate Noteshelf-style writing/annotation behavior while preserving ReadFlow's engines and data | F14, F15, D19–D21, ADR-013–015 | 15–19 |

Features **added by the audit** (not requested, but expected in a professional reader): in-book search, table of contents, bookmarks, themes & typography, collections/favourites, reading statistics & streaks, backup/restore, annotation export, tablet/foldable layouts, password-protected PDFs, tap-zone customisation, keep-awake/brightness, crash recovery. The later owner request for Noteshelf-style authoring promotes offline vector objects, typed text/media, Markdown paste, and offline recognition into F14/F15. Still deferred: text-to-speech, widgets, app lock (§12).

---

## 3. Locked technical decisions

| ID | Decision | Rationale / notes |
|---|---|---|
| D1 | **Native Kotlin + Jetpack Compose + Material 3.** Not Flutter. | Hard parts are document rendering, selection coordinates, WebView-hosted EPUB, alarms and gestures — all native-first. Readium's Kotlin toolkit and AndroidX PDF are native. |
| D2 | `minSdk 28`, `targetSdk 36`, `compileSdk` = whatever the newest AndroidX libs require (may be 37). AGP 9.x, Kotlin, KSP, version catalog. | Google Play requires new apps/updates to target API 36 from 31 Aug 2026 (extension to 1 Nov 2026 exists). AndroidX PDF backports to minSdk 28. Targeting 36 enforces edge-to-edge and adaptive layouts on ≥600 dp screens — design for that from day one. Verify current values before Phase 1. |
| D3 | **PDF engine:** primary candidate `androidx.pdf` **1.0.0-beta01** (26 Aug 2026; artifacts: `pdf-viewer-fragment`, `pdf-core`, `pdf-ink`, `pdf-ocr-play-services`, `pdf-compose`; minSdk 28; some APIs still `@ExperimentalPdfApi`). Wrapped in our own `PdfEngine` interface. **Phase 0 spike decides**; fallback is a maintained PDFium-based library (16 KB-page-size compliant, permissive licence). Avoid AGPL engines (e.g. MuPDF) unless owner accepts AGPL. | We need: page bitmaps at arbitrary scale/region, text + selection bounds, page text for search & speed reading, outline/TOC, password support. Unproven until the spike passes (§9 Phase 0). |
| D4 | **EPUB engine:** Readium Kotlin Toolkit **3.3.0** (pin; 3.2.0+ ships **animated EPUB page turns** via `animated = true` / `DirectionalNavigationAdapter(animatedTransition = true)`). Use Publication/Locator model, `positions`, decorations (highlights/search overlays), search service, content iterator, EPUB preferences. Hosted in Compose via `AndroidView`/fragment container. | Reuses proven EPUB2/3, RTL, fixed-layout, locator and highlight handling instead of writing a renderer. BSD-3. |
| D5 | **DOCX:** in-app converter `DOCX → normalized EPUB (cached in app storage) → Readium`. **Legacy DOC:** best-effort text/paragraph/image extraction through the same pipeline; clearly labelled "simplified view". Do **not** embed LibreOffice/heavy office SDKs in V1 (APK size, licences). | Gives DOCX highlights, search, progress, speed-reading text and TOC for free. Fidelity is "reading-grade", not print-layout (tables/lists/images/headings/footnotes yes; text boxes, complex floats, headers/footers no). Apache POI/docx4j are heavy on Android — evaluate only for `.doc` in the Phase 6 spike, and only if size/compat pass. |
| D6 | **Import copies the file into app-private storage** (default), keyed by SHA-256; duplicate detection by hash. Advanced setting "link instead of copy" is **out of V1**. | SAF URIs can be revoked/moved; DOCX needs a converted cache; guarantees offline reliability. "Remove from library" never touches the original the user picked. |
| D7 | **Pages for reflowable books = Readium "positions"** (stable, independent of font size). PDF pages = real pages. UI label is "Page x of N" for both; help text explains reflowable pages. | Satisfies R5/R6 without fake numbers that change when the user changes text size. |
| D8 | **Annotations are a sidecar database**, never written into the PDF/EPUB. PDF anchors use page + normalized rects (0..1) + quote text; reflow anchors use the Readium Locator (JSON) + quote prefix/suffix for re-anchoring. | Satisfies N3; survives zoom/rotation/devices. |
| D9 | **Annotation numbering:** every annotation of a book shares **ONE contiguous per-book display number in reading order (1..N, contiguous)** — a highlight, a note and a bookmark made in that order are #1, #2 and #3 everywhere; the sequence is never partitioned by type. A stable internal `id` never changes and is used in exports. *(**Erratum 2026-10-02, ADR-004:** this row originally read "each annotation type has …", i.e. a per-type sequence. The user contract (issue #5, "unified numbered annotation list") and every shipped view/export/test use one book-wide sequence, so the per-type wording was wrong — ADR-004 makes global permanent. Owner may still flip to "creation order, never reused" — see §13.)* | Users expect "1, 2, 3" without gaps after deletes **and the same number wherever a book's annotations are listed**. |
| D10 | **Reminders:** `AlarmManager` inexact (`setAndAllowWhileIdle`/`setWindow`, min window 10 min) + receiver that re-schedules; **no** `USE_EXACT_ALARM` (that permission is for alarm/calendar-type apps). Optional "precise time" toggle uses `SCHEDULE_EXACT_ALARM` only when the user opts in and `canScheduleExactAlarms()` is true. `POST_NOTIFICATIONS` requested contextually. Re-schedule on boot, time/timezone change, app update. | Follows Android guidance to prefer inexact alarms; avoids policy risk. |
| D11 | **Speed-reading engine is pure Kotlin** (no Android deps) and fed by a `TextSource` per format (Readium content iterator for EPUB/DOCX, engine text for PDF). Tokenize lazily in windows, never the whole book. | Testable, fast, low memory. |
| D12 | **No AI/cloud in V1.** Any later AI must be on-device and opt-in. | R17. |
| D13 | Hilt (DI), Room + KSP, DataStore (settings), WorkManager (thumbnails, indexing, cache cleanup — **not** the reminder clock), Coil (images), Navigation Compose (type-safe routes), Coroutines/Flow. | Standard, well-supported stack. |
| D14 | Position writes: debounced (~1 s) while reading + forced flush on `onPause/onStop`. Progress DB writes never on the UI thread. | N4 + battery. |
| D15 | Distribution: signed **release APK** (universal + per-ABI splits) for sideloading and a signed **AAB** for Play. | R1. |
| D16 | Bundle offline fonts with permissive licences (e.g. Literata, Atkinson Hyperlegible, an OFL dyslexia-friendly face, Inter). Record each licence in `docs/licenses/`. | Offline typography. |
| D17 | English UI at V1, but **all strings in resources**, RTL-safe layouts, locale-aware number/date formatting. | Localisation-ready. |
| D18 | Logging: local ring buffer + "Export diagnostics" file. No remote logging. | N1. |
| D19 | **Generic authoring objects remain an app-private sidecar.** Room v7 adds a nullable, versioned object payload; `AnnotationType.OBJECT` groups independently selectable strokes/shapes/text/media while counting once in D9 numbering. Legacy `PdfAnchor.ink` remains readable through a non-destructive adapter (ADR-013). | Extends F9 without changing its public contracts or risking original files (N3). |
| D20 | **Annotation capabilities are engine-owned.** PDF objects use normalized page space; EPUB/DOCX objects are locator-attached and must not persist unstable floating coordinates. The reader palette contains only actions the active engine can honor (ADR-014). | Keeps N6, prevents drift after reflow/conversion, and forbids fake controls (N5). |
| D21 | **Printed OCR and handwriting recognition are separate, bundled, fully offline capabilities.** No runtime model download, cloud request, or generative-AI scope. Dependency/model selection is an evidence-gated ADR (ADR-015). | Preserves N1/N9/D12 while making recognition honest and testable. |

---

## 4. Architecture

### 4.1 Layers
```
Compose UI ── UiState/Events ──> ViewModel ──> UseCases (pure Kotlin) ──> Repositories
                                                                 │
                       ┌─────────────────────────────────────────┼────────────────────────┐
                    Room / DataStore                        File store (app-private)   Document engines
                                                                                        (PDF | Reflow)
```
State flows down, events flow up (UDF). No business logic in Composables.

**Every screen's UiState is a sealed interface** covering all combinations (imp eng §80):
```kotlin
sealed interface ResultState<out T> {
    data object Loading : ResultState<Nothing>
    data class Success<T>(val data: T) : ResultState<T>
    data class Empty(val reason: EmptyReason) : ResultState<Nothing>
    data class Error(val error: AppError, val retryable: Boolean) : ResultState<Nothing>
    data class PermissionDenied(val permission: String) : ResultState<Nothing>
    data class Unsupported(val reason: String) : ResultState<Nothing>
}
```
Never scatter `isLoading/isError/isEmpty` booleans that can form impossible combinations (Design §134).

**Navigation routes** (type-safe, Navigation Compose — imp eng §81/§82):
```
library · book/{bookId} · reader/{bookId} · annotations/{bookId} · speed/{bookId}
goals · goal/{goalId} · statistics · settings · settings/reader · settings/appearance
settings/notifications · settings/privacy · settings/accessibility · settings/about
```
**Deep links** (custom scheme + https app-link ready): `readflow://book/{bookId}`, `readflow://book/{bookId}/page/{page}`, `readflow://annotation/{annotationId}`. Notification "Read now" opens `reader/{bookId}` at the saved location — never merely the home screen (imp eng §83, F12.4).

### 4.2 Modules and dependency rules
```
:app                      (nav host, Hilt root, manifest, receivers)
:core:model               (pure Kotlin: Book, ReadingLocation, Annotation, Goal…)
:core:data                (Room, DataStore, repositories, file store, workers)
:core:ui                  (design system: theme, tokens, motion, components)
:document:api             (PdfEngine / ReflowEngine / TextSource interfaces)
:document:pdf             (D3 implementation)
:document:reflow          (Readium integration + DOCX/DOC → EPUB converter)
:feature:library
:feature:reader           (reader chrome, gestures, annotation UI hosts)
:feature:annotations      (Annotation Center, crop, image, export)
:feature:speedread
:feature:goals            (goals, reminders, notifications, stats)
:feature:settings
```
Rules: `feature:*` may depend on `core:*` and `document:api` only — **never** on `document:pdf`/`document:reflow` directly (wired by Hilt in `:app`). `core:model` depends on nothing. Enforce with a dependency-rule Gradle check in CI.

### 4.3 Engine interfaces (contract, adapt names as needed)
```kotlin
sealed interface ReadingLocation {           // persisted as JSON in Room
    data class Pdf(val page: Int, val yFraction: Float = 0f) : ReadingLocation
    data class Reflow(val locatorJson: String, val position: Int, val totalProgression: Float) : ReadingLocation
}

data class ProgressSnapshot(
    val currentPage: Int, val totalPages: Int,        // PDF pages or Readium positions
    val fraction: Float,                              // 0..1, current location
    val chapterTitle: String?
) { val pagesLeft get() = (totalPages - currentPage).coerceAtLeast(0)
    val percent get() = (fraction * 100).toInt() }

interface DocumentSession : AutoCloseable {
    val toc: List<TocItem>
    suspend fun search(query: String): Flow<SearchHit>
    suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow  // speed reading & TTS-ready
    suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap? // crop (PDF); reflow uses view capture
    val progress: StateFlow<ProgressSnapshot>
}
interface DocumentEngineFactory { suspend fun open(book: Book, password: String? = null): Result<DocumentSession> }
```
Errors are typed: `Corrupt`, `PasswordRequired`, `WrongPassword`, `Unsupported`, `Drm`, `TooLarge`, `Io`.

---

## 5. Data model (Room) — contract for Phase 2

All timestamps are epoch millis (UTC) **plus** a stored local date string (`yyyy-MM-dd`) and zone id where "day" semantics matter (stats, goals). IDs are UUID strings. Add `schemaVersion` exports and **migration tests from v1** on day one.

```kotlin
@Entity(tableName = "books", indices = [Index("sha256", unique = true)])
data class BookEntity(
    @PrimaryKey val id: String,
    val title: String, val author: String?, val format: String,       // PDF | EPUB | DOCX | DOC
    val sha256: String, val sizeBytes: Long,
    val storedPath: String,               // app-private copy (original file never referenced after import)
    val readablePath: String?,            // DOCX/DOC: converted EPUB cache
    val coverPath: String?,               // thumbnails/{id}.webp
    val totalPages: Int?,                 // PDF pages or Readium positions; null until indexed
    val totalWords: Int?,                 // null until indexed
    val status: String,                   // NOT_STARTED | READING | PAUSED | COMPLETED | ARCHIVED
    val favorite: Boolean, val importedAt: Long, val lastOpenedAt: Long?,
    val languageTag: String?, val indexState: String                  // PENDING | READY | FAILED
)

@Entity(tableName = "reading_position")   // 1 row per book
data class ReadingPositionEntity(
    @PrimaryKey val bookId: String, val locationJson: String,
    val currentPage: Int, val fraction: Float, val furthestPage: Int, val updatedAt: Long
)

@Entity(tableName = "annotations", indices = [Index("bookId","type","sortKey")])
data class AnnotationEntity(
    @PrimaryKey val id: String, val bookId: String,
    val type: String,          // HIGHLIGHT | UNDERLINE | STRIKE | NOTE | IMAGE | CROP | BOOKMARK | OBJECT
    val anchorJson: String,    // PdfAnchor | ReflowAnchor (see below)
    val sortKey: Double,       // reading-order key: pdf page + y; reflow totalProgression — drives display number (D9)
    val quote: String?, val noteText: String?, val color: Int?,
    val mediaPath: String?,    // images/crops: annotations/{bookId}/{id}.webp
    val label: String?,        // chapter / bookmark name
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long?,   // soft delete for Undo
    val objectPayloadJson: String? = null, // v7: versioned typed authoring group; NULL for legacy rows
)

data class PdfAnchor(val page: Int, val rects: List<NormRect>, val quote: String?)          // rects in 0..1 page space
data class ReflowAnchor(val locatorJson: String, val quotePrefix: String?, val quote: String?, val quoteSuffix: String?)
data class NormRect(val l: Float, val t: Float, val r: Float, val b: Float)

@Entity(tableName = "reading_sessions", indices = [Index("bookId"), Index("localDate")])
data class SessionEntity(@PrimaryKey val id: String, val bookId: String, val startedAt: Long, val activeMs: Long,
    val pagesAdvanced: Int, val uniquePagesRead: Int, val wordsRead: Int, val mode: String, // NORMAL | SPEED
    val localDate: String, val zoneId: String, val avgWpm: Int?)

@Entity(tableName = "goals") data class GoalEntity(@PrimaryKey val id: String, val bookId: String, val startDate: String,
    val targetDate: String?, val targetDays: Int?, val readingDaysMask: Int /* Mon=1<<0 … Sun=1<<6 */,
    val startPage: Int, val minutesPerDay: Int?, val status: String /* ACTIVE|PAUSED|DONE|CANCELLED */, val createdAt: Long)

@Entity(tableName = "reminders") data class ReminderEntity(@PrimaryKey val id: String, val goalId: String?, val bookId: String?,
    val timeMinutesOfDay: Int, val daysMask: Int, val everyNDays: Int?, val enabled: Boolean, val preciseTime: Boolean,
    val snoozedUntil: Long?, val skipDate: String?, val lastFiredAt: Long?)

@Entity(tableName = "daily_stats", primaryKeys = ["localDate"]) data class DailyStatEntity(val localDate: String,
    val activeMs: Long, val pages: Int, val words: Int, val sessions: Int, val goalMet: Boolean)

// also: collections, collection_books, bookmarks (as annotations), settings live in DataStore (not Room)
```
**Display number (D9):** conceptually `ROW_NUMBER() OVER (ORDER BY sortKey, createdAt)` over non-deleted annotations of a book — **no `PARTITION BY type`** (*erratum 2026-10-02, ADR-004*: one book-wide sequence, not one per type; the query as originally written showed a NOTE at global #3 as #2 in a notes-only view). Window functions need SQLite ≥ 3.25, which API 28 devices do not have, so **compute numbers in the repository** (sort by `sortKey, createdAt`, then index — number the UNFILTERED list first, then filter or search) — same result on every API level. Cover with a unit test including deletes and inserts before existing items.

**Re-anchoring (reflow):** if a Locator no longer resolves (rare: converted-DOCX regeneration), search the book for `quotePrefix+quote+quoteSuffix`, then `quote`; if not found mark the annotation "detached" (kept, shown with a warning, still exportable).

**Generic authoring payload (D19 / ADR-013):** Room v7 adds nullable `objectPayloadJson`. It is a versioned envelope of typed objects (stroke, shape, typed text, image, sticker), stable object ids, explicit transforms, and deterministic z-order. One `OBJECT` row is one displayable authoring group and therefore receives one D9 number; individual objects remain independently selectable. The v6 → v7 migration is additive and does not rewrite legacy `PdfAnchor.ink`. Unknown newer payload versions are preserved read-only and exported raw, never decoded as another type. PDF geometry is normalized page space; EPUB/DOCX objects are locator-attached per D20 and never persist unstable floating coordinates.

---

## 6. Feature specifications

Each feature lists behaviour, edge cases and **acceptance criteria (AC)**. The agent must turn each AC into an automated test where feasible, otherwise a documented manual test in `docs/qa/manual-tests.md`.

### F1 Import & library (R3, R11)
**F1.1 Import sources:** "+" button → system picker (`ACTION_OPEN_DOCUMENT`, multi-select, MIME types `application/pdf`, `application/epub+zip`, `application/vnd.openxmlformats-officedocument.wordprocessingml.document`, `application/msword`; also accept `application/octet-stream` and verify by content sniffing, because file managers often mislabel EPUB). Also intent filters for "Open with" and "Share to" (`ACTION_VIEW`, `ACTION_SEND`, `ACTION_SEND_MULTIPLE`) — each **imports that single file** only.
**F1.2 Pipeline (WorkManager, cancellable, resumable):** stream-copy to `files/books/{id}` while hashing → sniff format (magic bytes: `%PDF-`, ZIP + `mimetype`/`[Content_Types].xml`, OLE2 header for DOC) → duplicate check by SHA-256 (offer "Open existing") → open with engine to read metadata (title, author, page/position count, language) → generate thumbnail (F2) → status `READY`. Show per-file progress and a summary sheet ("3 added, 1 duplicate, 1 failed: why"). **Library is immediately usable**; full-text index runs in a background worker with inline progress ("Indexing… 82 %") — never block library display (imp eng §78–79).
**F1.3 Guard rails:** free-space check before copy; ZIP-bomb limits (max entries, max uncompressed ratio/size) and zip-slip protection for EPUB/DOCX; XML parsers with external entities disabled; max file size configurable (default 1 GB) with clear error.
**F1.4 Library screen:** sections "Continue reading" (horizontal, most-recent first) and "All books". Grid/list toggle, sort (recent, title, author, progress, added), filters (status, format, collection, favourites), search by title/author, multi-select (add to collection, favourite, remove). Empty state explains import. Pull-to-refresh not needed (no scanning).
**F1.5 Book card:** cover, title, format chip, progress bar, `107 / 254 pages · 42 % · 147 left`. Not-yet-indexed books show a skeleton for page counts then update live.
**F1.6 Remove:** dialog: "Remove from ReadFlow. Your original file is not affected." Options: *Remove book and its notes* / *Remove book, keep notes archive (export first)*. Deleting removes the app-private copy, cache, thumbnail, position, sessions, annotations (after Undo window). **AC:** original picked file's hash and existence unchanged.
**AC:** importing 20 mixed files never blocks the UI; killing the app mid-import leaves no orphan files or half-rows (test); duplicates detected; wrong-extension EPUB imports correctly.

### F2 Thumbnails & metadata (R4)
- PDF: render page 1 at ~360×540 → WebP (quality ~80) → `thumbnails/{id}.webp`.
- EPUB: cover from the publication (OPF cover/`cover-image`); if none, generated cover.
- DOCX/DOC: generated typographic cover (title, author, format colour, subtle pattern). Never use a generic file icon.
- Generated cover: deterministic colour from title hash, contrast-checked text, 2–3 line title fit.
- Placeholder shimmer while generating; Coil disk+memory cache; regenerate action in book detail.
**AC:** every imported book has a thumbnail within 3 s (typical 20 MB PDF on mid-range device); thumbnails survive process death; memory: thumbnails decoded at card size, never full size.

### F3 PDF reading (R2) — behind `PdfEngine`
Continuous scroll and single-page paged modes; fit-width / fit-height / actual; pinch + double-tap zoom (min 1×, max ≥5×, smooth); lazy render of current ±2 pages with an LRU bitmap cache sized from `ActivityManager.memoryClass`; tiled rendering when zoomed; text selection via long-press; internal links; outline → TOC; password prompt; large page sizes (posters) down-scaled; rotation preserves position; dark-mode "invert" filter as optional setting (default off, images preserved when possible). **Large-book strategy (2 000-page PDF):** metadata + thumbnail immediately, page 1 on open, nearby pages lazily, text index and OCR progressively — never render/store all pages, never block library display (imp eng §77–78). **No silent fallback:** if selection/text extraction is unavailable for a given PDF, tell the user ("No selectable text — this is a scanned document"), never pretend it succeeded (edgecase §111).
**AC:** 500-page, 80 MB PDF opens to first page < 1 s (warm) and scrolls without dropped-frame spikes > 32 ms (benchmark); memory stays under budget (§7.4); scanned (image-only) PDF opens and reads, selection shows "No selectable text — OCR is not enabled yet" until F15 passes its offline-model gate.

### F4 EPUB reading (R2)
Readium navigator: paginated + scroll, EPUB 2/3, fixed-layout, RTL, TOC, internal/external links (external links shown in a confirm dialog and opened in the system browser — the app itself has no network), embedded fonts, footnote popups where the toolkit supports them, image tap-to-zoom. Preferences (font, size, spacing, margins, theme, justification, hyphenation) map to Readium preferences and persist per user (and optionally per book).
**AC:** open, paginate, change font size, close, kill, reopen → same locator; highlight decorations render and survive font-size changes; search highlights appear and clear.

### F5 DOCX / DOC reading (R2)
- **Converter (`:document:reflow`)**: unzip DOCX (safe), parse `word/document.xml`, `styles.xml`, `numbering.xml`, `footnotes.xml`, `_rels`, media with `XmlPullParser`/streaming; produce XHTML (paragraph/run styles → semantic HTML: headings from `Heading n`/outline level, lists, tables, images, bold/italic/underline/strike/sub/sup, hyperlinks, footnotes as endnotes, page breaks → section breaks) → package as EPUB3 with generated `nav.xhtml` from headings and cover from first image/typographic cover → cache under `files/converted/{bookId}.epub` (regenerate only if converter version changes; store `converterVersion`).
- Sanitize everything (no scripts, no external URLs, data/local images only).
- **DOC (legacy)**: best-effort via a library evaluated in the Phase 6 spike (must not bloat APK > +8 MB per ABI, must run on API 28+, licence-compatible); if it fails the spike, show a friendly "Please save as DOCX" import error instead of shipping a broken reader, and record the decision in an ADR.
- Header banner (dismissible) for converted documents: "Word documents are shown in reading view; page layout may differ from the original."
**AC:** fixture corpus (§8.2) converts without exceptions; headings become TOC; images/tables render; highlights, search, progress and speed reading work exactly as EPUB; conversion of a 300-page DOCX < 5 s on a mid-range device and runs off the main thread with progress.

### F6 Page model, progress, position restore (R5, R6, N4)
| Format | Page / total | Fraction | Extra labels |
|---|---|---|---|
| PDF | real page index / page count | (page-1 + yFraction) / count | chapter from outline |
| EPUB / DOCX / DOC | Readium position / total positions (D7) | `totalProgression` | chapter title, `~N min left` |

Display everywhere consistently: `Page 107 of 254 · 42 % · 147 pages left · ~2 h 18 m left`. Time left = words left ÷ user's rolling reading speed (median of last 10 sessions; default 230 wpm; label "estimate"). Animate the bar smoothly (spring/tween 250 ms, respect reduced motion). Mark **COMPLETED** at ≥ 98 % or last page reached; allow manual "Mark as finished / unread". Store both *current* and *furthest* positions (percentage uses current; stats use unique pages). **Chapter progress (EPUB/DOCX):** also show `Chapter 4 of 12 · chapter 63 % · book 42 %` — never pretend every reflowable book has fixed pages (detail §70). **Never hardcode page counts or reading speed** (edgecase §126–127): totals come from engine metadata/positions; WPM is configurable and session-derived.
**AC:** unit tests for every formula (first page, last page, 1-page book, zero-length, missing totals); process-death restore test for each format.

### F7 Reader chrome, search, TOC (R15)
Tap centre toggles overlay: **top bar** (back, title, TOC, search, Annotations panel, bookmark toggle, ⋮ menu incl. Speed read, Appearance, Crop) and **bottom bar** (scrubber with page label + %, pages left, chapter progress). Scrubbing shows a thumbnail preview (PDF) or chapter/page label (reflow) and commits on release; a "Back to where I was" chip appears after big jumps. Immersive (system bars hidden, transient on swipe) with edge-to-edge insets handled. Search: incremental, result list with snippets and page labels, next/prev, temporary highlight overlay group "search". TOC: nested list, current chapter highlighted, jump + animate. Tap-to-jump on the progress label opens "Go to page" dialog (detail §69). Primary controls stay within one-handed thumb reach (Design §92).
**AC:** overlay never blocks selection; bars respect display cutouts and gesture insets on phones, foldables, tablets.

### F8 Gestures & animation (R13)
- **Tap zones** (default 25 % / 50 % / 25 %, configurable, left-handed swap): prev / toggle controls / next. **Swipe** left/right in paged mode; vertical scroll in continuous mode. **Long-press** starts selection. **Pinch/double-tap** zoom (PDF, images). Optional volume-key page turn (setting). Drags that start inside `WindowInsets.systemGestures` are ignored so the system back/home gestures always win; support **predictive back**.
- **Motion tokens** (`:core:ui`): `fast 120 ms`, `standard 250 ms`, `emphasized 400 ms`; springs `dampingRatio 0.8 / stiffness Medium` for sheets, `0.6 / MediumLow` for playful feedback; easing standard/emphasized-decelerate. Central `Motion` object; animations read `Settings.reduceMotion` (also system `ANIMATOR_DURATION_SCALE == 0`) and degrade to fades/none. Compose Animation **1.12.0** APIs: `AnimatedVisibility`, `AnimatedContent`, `animate*AsState`, `Animatable`, `updateTransition`, shared-element (`SharedTransitionLayout`), predictive back.
- **Where to animate:** book cover → reader (shared-element transition), page turn — **EPUB: Readium 3.2.0+ native animated page turns** (`animated=true`); PDF: slide+fade default / *none* / page-curl only if frame budget met, overlay show/hide, progress bar/percentage tween, annotation creation pulse + counter bump, bottom sheets (spring), list item delete/undo, streak/goal ring fill, speed-reading play/pause, crop-handle drag feedback.
- **Where not to animate:** every page in continuous scroll, paragraph-level effects, body text.
**AC:** macrobenchmark: page turn median ≤ 16 ms/frame, p95 ≤ 32 ms on the reference device; reduced-motion setting removes all non-essential motion (UI test).

### F9 Annotation Center (R7–R11) — the per-book panel
**F9.1 Panel:** Reader top-bar button opens the **Annotation Center** for that book (modal bottom sheet on phones, side pane on ≥600 dp). Tabs with live counts: **Highlights · Notes · Images · Crops · Bookmarks**. Each row: number badge `#n`, colour dot + icon (colour-independent), quote/thumbnail, page/chapter label, note preview, date. Tap → reader jumps to the anchor, centres it and pulses. Filters by colour/date; free-text search inside annotations; sort by reading order (default)/date.
**F9.2 Highlights:** long-press → select → floating toolbar: 5 colours (yellow, blue, green, purple, red), underline, strikethrough, **Note**, Copy, Search, Share. Creation is instant, animated, and increments the counter. Overlapping highlights allowed; merge/split on edit. PDF: store normalized rects per line-box; reflow: Locator range via Readium decorations (group `"annotations"`, id = annotation id). Highlight taps open a mini-menu (change colour, add/edit note, delete).
**F9.3 Notes (text):** (a) note attached to a highlight; (b) standalone note pinned at a location (margin pin icon). Markdown-lite (bold/italic/list) optional; autosave draft; max 10 000 chars. **Annotation save failure UX:** if persistence fails, show "Couldn't save this note. Your draft is preserved." with Retry — never silently discard user writing (Design §114).
**F9.4 Images:** attach to any annotation: camera (`TakePicture` via FileProvider — no CAMERA permission needed), gallery (Photo Picker — no storage permission). Downscale to ≤2048 px, strip EXIF (privacy), store WebP under `annotations/{bookId}/`. Viewer with pinch-zoom.
**F9.5 Area crop:** toolbar "Crop" → freeze current view → draggable/resizable rectangle (handles, aspect presets: free/1:1/4:3/16:9), live preview, Save/Cancel. PDF: re-render the region from the PDF at ≥2× screen density (sharp) and store `PdfAnchor(page, rect)` so the crop can be re-cropped later. Reflow: capture the WebView region bitmap (documented limitation: resolution = screen). Optional caption/note. Saved item appears in **Crops** with number.
**F9.6 Delete & Undo (R11):** swipe or ⋮ → Delete → item animates out → Snackbar "Deleted · **Undo**" (10 s) → soft delete (`deletedAt`), physical purge + media file cleanup on next cold start after 24 h. "Delete all in tab" needs confirmation. Deleting a highlight that has a note/image asks whether to delete attachments (default: delete all, Undo covers mistakes).
**F9.7 Export:** per item: copy quote, share as **image card** (rendered PNG with quote, book title, page — styled, respects theme), share crop/image. Per book: export all annotations as **Markdown**, **JSON**, **HTML**, and **PDF summary**; via SAF "Create document" or share sheet. Contains stable ids and display numbers. *(Owner wording "export image" is interpreted as image-card/crop export **and** attach-image; confirm in §13.)*
**F9.8 Bookmarks:** toggle in top bar; rename; list in the tab; jump; auto-label with chapter.
**AC:** creating 1 000 highlights on one book keeps the list smooth (LazyColumn, keys by id) and open time < 300 ms; numbers stay contiguous after deletes/inserts (unit test); undo restores number and media; all data survives process death; N3 hash test passes; exported Markdown round-trips numbers.

### F10 Statistics & streaks
Session = foreground reading with screen on; auto-pause after 90 s without interaction (configurable) and on app background. A page counts as "read" when displayed ≥ 3 s and reached by forward navigation (prevents flip-through inflation); track **unique pages** per book. Dashboard: today/week/month/all-time (time, pages, words), per-book stats (progress, pages, words, time, avg speed, sessions), streak (current/longest), calendar heat-map, weekly bar chart (`chart` composables custom-drawn, no network). **Streak rule:** a *reading day* = ≥ the smaller of (goal minutes, 5 min) or ≥ 5 unique pages; if the user has reading-day selection, **unselected days neither extend nor break** the streak; optional "rest day" tokens. Local-date bucketing uses the session's stored zone; handle DST and travel (test).
**AC:** unit tests for streak edge cases (midnight sessions, timezone change, skipped unselected days, month boundaries).

### F11 Speed reading (R12) — see §6.1 for algorithms
Entry: reader ⋮ → **Speed read** starts at the current location (or selection); exit returns to the normal reader at the *word* where you stopped.
**Modes** (2026 production set — RSVP+ORP, dynamic chunking, guided pacer, peripheral drills)
1. **RSVP (focal word):** one token at a fixed screen position with **ORP** (optimal recognition point) letter emphasised on a fixed vertical guide at screen centre; grouping 1/2/3/5 words or phrase (presets: Beginner 1 word 200–350 WPM, Intermediate 2 words 350–500, Advanced 3 words 500–1000, Expert 5 words 1000+); punctuation-aware timing; long-word compensation; hard token swap (no flashing) for reduced-motion.
2. **Chunk reading / dynamic chunking:** 2–4-word chunks or clause-level phrases at a steady pace in a comfortable line width; chunk size flexes around target WPM while keeping true WPM honest (words grouped so ideas stay together).
3. **Guided pacer ("meta-guiding" / focus bars) in the real page:** a moving highlight/underline or focus bar advances through the text in the normal reader at a set WPM (EPUB/DOCX via decorations group `"pacer"`; PDF via text rects). Keeps layout context — the mode most people can sustain longest; reduces regressions.
4. **Bolded anchors / cruise mode (optional):** key words bolded in-place while auto-scrolling — second reading mode for context-preserving speed.
5. **Auto-scroll pacer** (continuous scroll) — optional.
6. **Peripheral / eye-span drills (training):** Schulte-table number-grid exercises, warm-up games, chunking drills — bundled offline, original passages with comprehension questions.
**Controls:** WPM 50–3000 (presets 150/250/350/500/750/1000/1500), ±10/±25 steps, play/pause, sentence-back (⏮) and paragraph-back, **context reveal** (pause → show surrounding sentences/page → resume), bookmark current word, 3-2-1 countdown, warm-up ramp (starts at 70 % of target, reaches target over ~30 s), auto-pause on interruptions (call, app background, screen off, headphones unplug not needed), keep screen on. Gestures: tap = play/pause, swipe ↑/↓ = ±25 WPM, swipe ←/→ = sentence back/forward, long-press = context reveal, double-tap = restart sentence.
**Training (offline, bundled original passages):** baseline test (timed read of a bundled passage + comprehension questions), drills (RSVP ramp, chunking, peripheral/eye-span), progress charts. **Honesty rule:** show *speed* and *comprehension* separately and as **effective WPM = WPM × comprehension %**; never claim "you read X wpm perfectly". For the user's own books (no AI offline) offer optional self-rated comprehension and a "recall prompt" only — no auto-generated quizzes. Show a gentle notice above ~900 WPM that comprehension typically drops at very high RSVP speeds.
**Appearance:** font/size/weight, ORP colour, theme, guide lines on/off, chunk width, dyslexia-friendly font option, reduced-motion friendly (no flashing transitions between tokens; hard swap).
**Persistence:** progress maps token → locator/page so the normal reader and progress bars stay in sync; sessions logged with `mode=SPEED`.
**AC:** timing engine unit-tested against expected delays; 60-minute soak test at 900 WPM shows no memory growth (heap stable ±10 %) and no dropped ticks (> 5 % drift over 5 min is a fail); exit position within ±1 sentence of where you stopped.

### F12 Goals, reminders, notifications (R16)
**F12.1 Goal wizard** (per book): choose *Finish in N days* **or** *Finish by date*; choose **reading days** (Mon–Sun checkboxes; presets: every day / weekdays / weekends); optional minutes/day target; start = today (editable).
**F12.2 Calculation (pure Kotlin `GoalEngine`, unit-tested):**
```
readingDaysLeft = count of dates d in [max(today, start), targetDate] where weekday(d) ∈ selectedDays
                  (today counts only if today's target is not yet met)
remaining      = totalPages − currentPage
dailyTarget    = ceil(remaining / max(1, readingDaysLeft))       // pages
dailyMinutes   = dailyTarget × minutesPerPage  (from rolling pace; default from 250 words/page ÷ 230 wpm)
status         = ON_TRACK | AHEAD(n pages) | BEHIND(n pages) | DONE   // vs linear plan over reading days
```
Show: *start date, target date, **days since you started**, pages read since start, days left (calendar + reading days), pages/day today, ahead/behind*. Recalculate live as progress changes; when behind, show the **new daily target** in neutral language ("13 pages/day keeps you on track"). Goal can be edited, paused, extended, or marked done. Finishing the book completes the goal with a summary sheet.
**F12.3 Reminders:** time picker + day chips (or every N days); multiple reminders allowed; per-goal or global "Read now". Permission flow: explain → request `POST_NOTIFICATIONS` (Android 13+) only when the first reminder is created; if denied, show a non-blocking banner with a deep link to system settings. Channels: **Reading reminders** (default importance), **Goal updates** (low). Scheduling per D10; on fire: skip if today's target already met or `skipDate == today`; post notification; schedule next occurrence via `java.time` in the current zone (DST-safe).
**F12.4 Notification content:** title "Reading time", body `Atomic Habits · pages 107 → 118 today (≈22 min)`; lock-screen visibility **private** (public version has no book title); actions **Read now** (deep link to the book at the saved location), **Snooze 30 min / 1 h**, **Skip today**; "Turn off" in settings. No streak-shaming copy; max one reminder notification per reminder per day.
**F12.5 Reliability:** re-schedule all alarms on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIMEZONE_CHANGED`, `TIME_SET`; a first-run "Reminder health" screen explains OEM battery managers and links to the app's battery settings; an in-app "Test reminder" button.
**AC:** unit tests for GoalEngine (week boundaries, DST, selected-day masks, already-met today, behind/ahead, 1-day goals); instrumented test invokes the alarm receiver directly with an injectable clock and asserts the posted notification, skip/snooze behaviour and next-alarm scheduling; manual device-matrix test for Doze and reboot.

### F13 Settings, themes, typography, backup (R15)
Themes: Light, Dark, Sepia, AMOLED black, Paper, High-contrast, Auto (system) — each contrast-checked ≥ 4.5:1 body text. Typography: font family, size (sp), line height, letter/word spacing, paragraph spacing, margins, justification, hyphenation, column width; live preview; per-book override. Reading: keep-awake, in-reader brightness slider (window brightness only), orientation lock, tap-zone config, volume-key turn, haptics, animation level. Library: default sort/view. **Settings IA (detail §64):** Reading · Gestures · Speed Reading · Annotations · Notifications · Privacy · Storage · Accessibility — each a sub-screen, not one long list. **Privacy screen:** local-only mode statement, analytics (always off), crash reports (always off), "document content never shared without permission". **Accessibility settings:** text size, high contrast, reduced motion, larger controls, screen-reader optimization, reader spacing (Design §76). **Backup/restore:** "Export backup" → single `.readflowbackup` (zip: DB export JSON + annotation media + settings [+ optionally book files, size shown]); "Import backup" merges/replaces with a preview; integrity hash; versioned. Android Auto Backup rules: include DB/settings, exclude book files/caches. About: licences screen listing all OSS licences (required by Readium/others), privacy statement ("no data leaves your device"). **File-missing UX:** if the original is unavailable (only relevant if link-mode ever ships, or SAF restore): "This document is no longer accessible. Your notes and reading history are still saved." with Relink / Remove actions (Design §112). **First-run experience:** short welcome — "Welcome to ReadFlow. Your private reading space." + Import your first document; optional 3–4-screen onboarding (library / reading / goals / done) with Skip; never a long tutorial (Design §116–117). **Splash:** system splash → logo, short, no long animated intro (Design §122). **Developer diagnostics screen** (debug builds + "Export diagnostics" in release): engine status, DB size/migration version, storage free space, cache size, index state, notification next-alarm time (edgecase §106). **AC:** backup → wipe → restore reproduces library, positions, annotations (numbers/anchors) exactly (instrumented test).

### F14 Vector writing and professional annotation authoring (R21)
> Behavioral scope was mapped by clean-room analysis of the installed Noteshelf APK (`docs/evidence/noteshelf-clean-room-2026-12-14.md`). No proprietary code, branding, artwork, or assets are reused. The decisions are ADR-013 (objects), ADR-014 (engine capabilities), and ADR-015 (recognition).

**F14.1 Versioned object model and sidecar persistence:** `AnnotationType.OBJECT` owns a typed, versioned envelope of strokes, shapes, typed text, images, and stickers. Each object has a stable id, explicit transform, and deterministic z-order; one row is one authoring group and receives one D9 display number. Geometry, hit testing, bounds, ordering, and legacy-ink adaptation are pure Kotlin and test-first. Room v7 adds an additive nullable payload column; legacy `PdfAnchor.ink` remains readable and is never rewritten by migration. Unknown newer payload versions stay preserved and read-only (ADR-013).

**F14.2 Pen, highlighter, and eraser:** vector strokes persist as points plus named style properties. Independent pen families cover ball, pencil, calligraphy/fountain, and felt/marker; highlighters cover flat and round behavior. Color, width, opacity, and pressure are configurable with named presets; devices without pressure fall back to speed/width heuristics without changing the stored format. Eraser modes are partial-segment erase, whole-stroke erase, and tool-family-only erase (for example pencil-only). A partial erase preserves the un-erased stroke and is undoable. Undo/redo is an ordered editing-session stack with redo invalidation after a new branch; persisted annotations are never rewritten by undo history.

**F14.3 Selection and transforms:** tap selects the topmost object; long-press/drag opens a contextual handle bar. Freeform and rectangular lasso select strokes, shapes, text, images, and stickers, with multi-select. Selected objects support move, resize from corners/edges, rotate, delete, duplicate, copy/paste, bring-to-front, and send-to-back. Hit testing and bounds are deterministic; z-order ties break by stable object id. Every transform is reversible and survives process death.

**F14.4 Shapes, typed text, images, and stickers:** built-in geometric shapes (line, arrow, rectangle, rounded rectangle, ellipse, triangle) have editable fill/stroke, bounds, and transform. Typed text supports plain text plus a constrained Markdown-lite subset, font family/size/weight/italic, color, alignment, and background; it remains editable after creation. Images come from the system Photo Picker or camera intent without storage/camera permissions, are EXIF-stripped/downscaled into app-private media, and have a recoverable missing-media state. Stickers are a bundled, redistributable local set; remote sticker catalogs are out of scope.

**F14.5 Format-safe anchoring (D20):** PDF supports the complete page-space object workflow in normalized page coordinates. EPUB and DOCX support locator-attached typed text/media and existing text decorations; they never persist unstable free-floating x/y overlays. A locator that no longer resolves is kept, marked detached, shown with a warning, and remains exportable. DOCX re-anchoring accounts for converter regeneration. The reader palette is derived from truthful engine capabilities and contains no dead/fake controls.

**F14.6 Professional authoring palette:** the bottom palette is compact, thumb-reachable, and grouped by Pen/Highlighter/Eraser/Text/Shape/Insert/Lasso/Undo/Redo. Tool options open a compact bottom sheet with color, width, opacity, and family-specific controls. The active tool and recent settings persist locally. Every interactive control has a purpose-based accessibility label, ≥48 dp target, selected/disabled state semantics, and a preview; dark/light and compact/expanded layouts are checked.

**F14.7 Annotation Center organization:** the existing numbered center remains the source of truth and adds a folder-style hierarchy without changing D9: built-in sections for Highlights, Notes, Drawings, Objects, and Media, plus user folders that may contain annotation-row ids. Folders support create/rename/delete/move and an Undo window; deleting a folder never deletes its annotations. Search, color/type/date filters, jump-and-pulse, item actions (copy/share/edit/color/delete), and export remain available. Unsupported payload versions appear read-only with an explanation.

**F14.8 Clipboard and export:** “Insert from Clipboard” parses a pure Markdown-lite subset (headings, bold, italic, inline code, fenced/indented code, unordered/ordered lists, block quotes, and links) into editable typed text/objects. Unsafe or unknown syntax falls back to escaped plain text rather than executable markup. Exports include object groups, folder paths, stable ids/display numbers, and an object summary. Annotated PDF/PNG exports create new files and never modify the source (N3). Raw unsupported payload is preserved in JSON export.

**AC:** vector ink survives process death/zoom/rotation and exports without source-file changes; partial erase retains the rest of a stroke; undo/redo restores create, erase, transform, order, and delete operations; lasso selects mixed object types deterministically; PDF typed text/shapes/images/stickers persist and restore; EPUB/DOCX locator objects re-anchor or become detached without floating coordinates; clipboard Markdown round-trips and unknown syntax becomes plain text; one authoring group has one contiguous D9 number; folder move/delete is recoverable; malformed/newer payload never crashes and is preserved raw; the authoring palette contains only capabilities the active engine supports.

### F15 Offline printed OCR and handwriting recognition (R21)
Printed OCR and handwriting recognition are separate local capabilities (ADR-015). Printed OCR recognizes a scanned PDF page or imported image into selectable/searchable text; handwriting recognition converts strokes into an editable text draft while retaining the original ink. Both are fully bundled/offline: no runtime model download, cloud request, telemetry, or generative rewrite. A follow-up dependency/model ADR must record exact versions, licences/checksums, transitive dependencies, APK-size delta, API-28 compatibility, offline proof, memory/latency budgets, and fixture accuracy before any dependency is added. Results are user-confirmed, low confidence is visible/editable, original page/ink is retained, and document content never enters diagnostics. The controls remain hidden/off until their independent phase gate passes.

**AC:** printed and handwritten fixture suites meet documented accuracy thresholds; airplane-mode/device-without-GMS tests pass; no network request or content-bearing log occurs; unsupported devices fail gracefully; OCR text can be selected/copied/searched; handwriting becomes editable text without deleting strokes; originals remain recoverable.

---

### 6.1 Speed-reading algorithms (reference implementation targets)

**Tokenizer:** split on Unicode whitespace; keep punctuation attached; detect sentence ends (`. ! ? …` not after known abbreviations/initials/decimals), paragraph ends, and clause marks (`, ; : — )`). Each token carries `(text, sentenceIndex, paragraphEnd, locatorOrOffset)`. Lazily tokenise ~2 000 tokens ahead/behind; never hold the whole book.

**ORP index:** `len ≤1→0; 2–5→1; 6–9→2; 10–13→3; else 4` (0-based, applied to the letters excluding leading punctuation). Render so the ORP letter sits on a fixed vertical guide at screen centre.

**Delay per token/chunk** (`base = 60000 / wpm × wordsInChunk`, ms):
```
delay = base
        × (1 + 0.04 × max(0, longestWordLen − 7))    // long-word compensation, capped ×1.6
        × punctuationFactor                          // , ; : ×1.4   . ! ? … ×2.0   paragraph end ×2.8   quote/paren ×1.15
        × numberFactor (digits/URLs ×1.5)
        × rampFactor (warm-up 1/0.7 → 1 over 30 s)
delay = clamp(delay, 30 ms, 2500 ms)
```
Timer is driven by **elapsed-realtime deadlines** (not `delay()` accumulation) to avoid drift; jump the display, not the clock, if a frame is late. Expose factors as settings ("Punctuation pauses: Off/Light/Normal/Strong").

**Comprehension metrics:** `effectiveWpm = wpm × comprehension`; baseline stored per user; suggestions ("Try 450 WPM") only after ≥3 sessions with comprehension ≥ 80 %.

---

## 7. Cross-cutting requirements

### 7.1 Design system (`:core:ui`) — "premium" made concrete
- **Look:** calm, editorial, book-first. Material 3 components restyled through tokens; Material You dynamic colour optional (off by default so reader themes stay consistent).
- **Tokens** (single source of truth): colour roles per theme (§F13), type scale (UI: Inter; reading: Literata default), spacing 4-dp grid, corner radii (8/12/20/28), elevation, motion (§F8), icon set (Material Symbols, outlined, 24 dp), haptic patterns (`CONFIRM`, `REJECT`, `TICK` — only where useful; setting to disable).
- **Signature screens** (design each with light + dark, phone + tablet, in `docs/design/`): Library, Book detail, Reader + overlay, Annotation Center, Crop, Speed reader, Goal wizard, Stats, Settings, Import summary, Empty/Error states.
- **Component library:** BookCard, ProgressBarWithLabel, Chip, AnnotationRow, ColourPicker, ScrubberWithPreview, GoalRing, StatCard, HeatMap, EmptyState, ConfirmDialog, UndoSnackbar. Each with previews and screenshot tests (Roborazzi/Paparazzi).
- **HUMAN GATE (Phase 1):** owner approves the design tokens + 3 hero screens before feature UI work proceeds.

### 7.2 Offline & privacy
No `INTERNET` permission (N1). WebView (Readium) configured: file/content access off except app-controlled asset loader, JavaScript only for bundled scripts, `blockNetworkLoads = true`, `shouldInterceptRequest` rejects anything not `appassets`/local. Privacy screen states plainly what is stored where. Backup files are user-created and user-stored. No advertising ID, no device identifiers.

### 7.3 Security hardening
Safe ZIP extraction (canonical-path check, entry/size/ratio caps); XML XXE-disabled parsers; sanitise converted HTML (allow-list tags/attrs, strip scripts/handlers/external refs); intent-filter inputs treated as untrusted (validate MIME by content); FileProvider paths minimal; `android:allowBackup` controlled by explicit rules; no exported components except launcher/intent-filters/receivers that need it (verify `exported` flags); R8 on; no secrets in repo; signing keys outside VCS; dependency licence + vulnerability scan in CI. **Dependency evaluation rule (edgecase §108):** before adding any library, evaluate licence, maintenance, security history, Android compatibility, APK size, transitive deps, performance, API stability, offline behaviour — no "random GitHub dependency". Record every dependency + licence in `docs/licenses/`. **Feature flags (edgecase §107):** risky/incremental features behind local DataStore flags (no network): `PDF_NEW_ENGINE`, `EPUB_NEW_LAYOUT`, `OCR`, `HANDWRITING_RECOGNITION`, `SPEED_ADAPTIVE`, `TWO_PAGE_MODE` — default off until ACs pass; unfinished features never ship as live UI buttons (edgecase §110 "No Fake Features", enforced by N5). **Logging:** ring buffer only; never log document content, quotes, notes, or file paths outside app-private storage (edgecase §90).

### 7.4 Performance budgets (measure on the reference devices, §8.3)
| Metric | Budget |
|---|---|
| Cold start to library interactive | ≤ 1.5 s (with baseline profile) |
| Open an already-imported PDF (500 pages) to first page | ≤ 1 s warm, ≤ 2 s cold |
| Page turn frame time | median ≤ 16 ms, p95 ≤ 32 ms |
| Library with 500 books scroll | no jank > 32 ms; images decoded at card size |
| Reader heap | ≤ 25 % of `memoryClass`; bitmap cache LRU-bounded; no leaks across 100 open/close cycles (LeakCanary in debug) |
| Import throughput | UI never blocked; copy+hash ≥ 60 MB/s on reference SSD-class storage |
| APK size | universal ≤ 45 MB, per-ABI ≤ 30 MB (no office SDK) |
| Battery | 1 h of reading ≤ 4 % on reference device (screen-on baseline excluded) |
| Speed reader tick drift | < 5 % over 5 min |
| App cold start (detail §81) | < 2 s target on reference mid-range |
| Library scroll | 60 FPS target |
| Book import / thumbnail / index | non-blocking UI; background generation only |
| Database | no main-thread queries (enforced by Room + lint) |

Benchmarks are targets, not guarantees — measure across low/mid/high-end and record in `docs/qa/` (detail §81). Add **Baseline Profiles** + **Macrobenchmark** modules (startup, library scroll, page turn, open book).

### 7.5 Accessibility
TalkBack labels/roles/state for every control; reading order sane; annotation rows announce "Highlight 3, yellow, page 24, {quote}"; content descriptions on cover images ("Cover of {title}"); dynamic type to 200 % without truncation of critical info; ≥48 dp touch targets (24 dp visual icon in a 48 dp container — Design §108); contrast checks in tests; colour-independent highlight markers (icon/underline style); focus order and hardware-keyboard support (arrow keys page turn, Ctrl+F search); reduced-motion; screen-reader-friendly reader (Readium exposes text to TalkBack; verify per format). Purpose-based labels ("Continue reading Atomic Habits", never "Button"/"Icon" — Design §107). Non-colour state indicators (icon + text + shape — Design §109). Accessibility automated checks in CI UI tests, not a final QA checkbox (Design §139). Provide an accessibility audit document in Phase 12.

### 7.6 Adaptive layouts (required when targeting API 36)
Window-size classes: compact (phone), medium, expanded (tablet/foldable). Library grid columns adapt; reader shows **two-page spread** in landscape ≥600 dp (PDF and paginated EPUB where supported); Annotation Center becomes a side pane; support multi-window, resizable, fold posture; never lock orientation without a user setting. Test on phone, foldable, and tablet emulators.

### 7.7 Errors & recovery
Every failure has a screen/sheet with cause + action (e.g. "This PDF is password-protected — Enter password", "This EPUB is DRM-protected — ReadFlow can't open protected books", "File is damaged — Remove / Try again"). Crash recovery: WAL Room, atomic file writes (write temp → fsync → rename), position flush on lifecycle events, "resume where you left off" toast after process death, orphan-file sweeper. Local ring-buffer logs + **Export diagnostics**. **Never show raw exceptions** to users — map every internal failure to a human message (edgecase §105); microcopy rules: "We couldn't open this document.", "Added to your library." (Design §104). **Offline UX:** subtle "Offline" status only — no giant red banner; core reading continues (Design §111). **Loading UX:** every async operation shows a visual state (Importing / Generating cover / Indexing / Saving annotation / Loading chapter / Preparing speed reader) — never freeze the UI (Design §110).

---

## 8. Build, test, release

### 8.1 Build & CI (GitHub Actions or equivalent)
Gradle Kotlin DSL + version catalog + convention plugins; R8 + resource shrinking; ABI splits. **Every PR:** `assembleDebug`, unit tests, lint, ktlint/detekt (or Spotless), dependency-rule check, **manifest guard** (fail if merged release manifest contains `INTERNET`, `READ_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`, `USE_EXACT_ALARM`), Room schema diff + migration tests, screenshot tests, licence report. **Nightly:** instrumented tests on Gradle Managed Devices (API 28, 34, 36; **one 16 KB page-size image**), macrobenchmarks, LeakCanary run. **Native libraries (if the PDF fallback needs them) must be 16 KB-aligned** — Play requires 16 KB support for apps with native code targeting Android 15+.

### 8.2 Test strategy & fixture corpus
Pyramid: pure-Kotlin unit tests (GoalEngine, ProgressMath, StreakEngine, SpeedTiming, Tokenizer, AnnotationNumbering, ZipSafety, DocxConverter) → Room/DAO tests → Compose UI tests → instrumented end-to-end flows → macrobenchmarks → manual device matrix.
**Fixtures (`fixtures/`, agent generates or sources only public-domain/CC0 files and records provenance):** small/large/scanned/encrypted/corrupt/linearized PDFs; PDFs with outline, links, rotated pages, huge pages, RTL, CJK; EPUB2, EPUB3, fixed-layout, RTL, with/without cover, broken OPF, zip-slip, zip-bomb; DOCX with headings/lists/tables/images/footnotes/tracked-changes/text boxes/very long paragraphs; legacy DOC; zero-byte and mislabelled files. Each fixture has an expected-outcome entry (`opens | error:<type>`).
**Golden E2E flows:** import → thumbnail → open → read → kill → reopen (position) → highlight → note → image → crop → delete → undo → export → backup → wipe → restore → speed read → set goal → fire reminder → skip → stats/streak update.

### 8.3 Reference devices
Low-end (2–3 GB RAM, Android 9–10), mid-range (4–6 GB, Android 13–14), current flagship (Android 16), one tablet/foldable emulator, one 16 KB-page emulator. Track results in `docs/qa/device-matrix.md`.

### 8.4 Release engineering (R1)
Signed release **APK** (universal + `arm64-v8a`, `armeabi-v7a`, `x86_64` splits) for sideloading and signed **AAB** for Play; `versionCode/versionName` scheme; keystore stored outside the repo with documented backup procedure; `SHA-256` checksums + `RELEASE_NOTES.md`; Play-ready assets (icon, adaptive icon + monochrome, feature graphic, screenshots, Data Safety = "no data collected/shared", privacy policy text saying nothing leaves the device). **HUMAN GATE:** signing key creation and store submission are done by the owner.

---

## 9. AI-agent execution plan

### 9.1 `AGENTS.md` (put this in the repo root)
```markdown
# AGENTS.md — ReadFlow
You are building ReadFlow per `docs/BUILD_PLAN.md` (the spec). Follow it exactly.

## Working rules
1. Work phase by phase. Do not start phase N+1 until phase N's exit gate is green and evidence is in `docs/evidence/phase-N.md`.
2. Small commits, conventional messages, reference spec IDs (e.g. `feat(F9.6): undo delete [N3]`).
3. NEVER invent library versions/APIs. Look them up; pin in `gradle/libs.versions.toml`. Read the official docs/source for Readium, AndroidX PDF, Room, WorkManager, Compose before using them.
4. Non-negotiables N1–N10 are inviolable. If a task seems to require breaking one, stop and write an ADR.
5. Definition of Done (spec §9.3) applies to every feature. No stubs, no `TODO()`, no commented-out code, no unused dependencies.
6. Build after every meaningful change (`./gradlew assembleDebug testDebugUnitTest lint`). Fix warnings you introduce.
7. Pure logic (GoalEngine, Progress, Streak, SpeedTiming, Tokenizer, Numbering) is written test-first in pure Kotlin modules.
8. UI: state hoisting, immutable UiState, one ViewModel per screen, previews for every component, strings in resources, a11y semantics on every interactive element.
9. Never touch or delete user files outside app-private storage. Never add permissions without an ADR.
10. Record uncertainties/decisions in `docs/decisions/ADR-nnn.md`. Ask the human only at HUMAN GATES.
11. At the end of each phase output: what was built, how verified (commands + results), known gaps, next-phase readiness.
12. **Never rewrite working architecture to make the current task easier.** Before modifying code: inspect existing architecture → identify affected modules → identify existing interfaces → preserve public contracts → smallest correct change → run relevant tests → full tests before completion. Never silently remove functionality; never replace a working document engine without explicit approval; never add a dependency without explaining why (imp eng §109).
13. **No magic numbers** — every constant is a named, documented config value (edgecase §123). No hardcoded device dimensions, dates, page counts, or reading speeds (edgecase §124–127).
14. **Git:** `main` / `develop` / `feature/*` / `fix/*`; conventional commits referencing spec IDs; commit after every completed milestone — never accumulate 200 uncommitted changes (imp eng §110).
15. **PR gate — answer before every PR (edgecase §131):** data safety (can this lose a book/progress/annotations/modify originals/orphan data?), performance (main-thread I/O? unbounded memory? excess recomposition/writes?), document correctness (PDF/EPUB/DOC/DOCX + malformed input?), lifecycle (process death/rotation/background/reboot?), security (untrusted docs? archive escape? private content logged or sent anywhere?), UX (failure/empty/offline/permission-denied/reversible?), testing (what test proves this? what edge case is missing?). If any answer is unknown, the work is NOT finished.
```

### 9.2 Phases (each = one agent run; give the agent the phase text + `AGENTS.md`)

**Phase 0 — Engine spike & decisions (HUMAN GATE)**
Goal: prove the three risky engines before building on them. Build a throw-away `spike/` app.
Tasks & pass/fail criteria:
| Spike | Must demonstrate | Fail → action |
|---|---|---|
| PDF (D3) | page bitmap at arbitrary scale + region; text selection & **selection bounds**; page text for search/speed-reading; outline; password prompt; 500-page open time; runs with 16 KB page size; API 28 device | Try PDFium-based fallback; if none passes, ADR + owner decision |
| Readium (D4) | open EPUB in Compose host; `positions` count; apply/remove decorations; search; preferences; kill/restore locator; content iterator text | Choose alternative or wrap WebView engine; ADR |
| DOCX (D5) | convert 5 fixture DOCX → EPUB → open in Readium; headings→TOC; images; tables; time; DOC library evaluation (size, API 28, licence) | Ship DOCX-only + "save as DOCX" for DOC; ADR |
Exit gate: `docs/decisions/ADR-001-engines.md` with measured results; owner signs off.

**Phase 1 — Bootstrap & design system (HUMAN GATE on design)**
Repo, Gradle catalog, modules & dependency rule (§4.2), Hilt, navigation shell (bottom nav: Library · Goals · Stats · Settings), theme + tokens + motion (§7.1), component previews, CI with manifest guard, baseline lint/format, `docs/` skeleton. **Exit:** app launches to empty Library with themes switching; CI green; owner approves hero-screen designs.

**Phase 2 — Data layer**
Room schema (§5) + migrations tests, DataStore settings, repositories, app-private file store (atomic writes), numbering query/tests, soft-delete + purge worker. **Exit:** DAO/migration tests green; numbering unit tests green.

**Phase 3 — Import, library, thumbnails (F1, F2)**
SAF import pipeline (WorkManager), hashing/dedupe, sniffing, safety limits, metadata, thumbnail generator (PDF/EPUB/generated), library UI (grid/list/sort/filter/search/multi-select), book detail, remove flow, "Open with/Share to". **Exit:** F1/F2 ACs pass; N2/N3 tests pass; mixed-batch import test.

**Phase 4 — PDF reader (F3, F6-PDF)**
`PdfEngine` impl per ADR-001, viewer with modes/zoom/cache, TOC, password, restore, progress publication, total pages indexed. **Exit:** F3 ACs + benchmark baselines recorded.

**Phase 5 — EPUB reader (F4, F6-reflow)**
Readium host, positions, preferences+themes, TOC, restore, progress, word-count indexing worker. **Exit:** F4 ACs.

**Phase 6 — DOCX/DOC (F5)**
Converter (streaming, sanitised), nav generation, cover, caching/versioning, banner, DOC decision per ADR. **Exit:** F5 ACs on the full fixture corpus.

**Phase 7 — Reader chrome & gestures (F7, F8)**
Overlay, scrubber+preview, chapter/search UIs, tap zones, swipes, insets/system-gesture handling, predictive back, shared-element open, page-turn animations (slide/fade/none; curl only per F8), immersive mode, adaptive/two-page layouts. **Exit:** macrobenchmarks meet §7.4; reduced-motion test green.

**Phase 8 — Annotations I (F9.1–F9.3, F9.6, F9.8)**
Highlights (PDF rects + Readium decorations), notes, bookmarks, Annotation Center tabs/counts/numbering/jump-and-pulse, delete+Undo+purge. **Exit:** F9 ACs (those sections); 1 000-annotation performance test.

**Phase 9 — Annotations II (F9.4, F9.5, F9.7)**
Camera/gallery attach (no permissions), EXIF strip/downscale, crop tool (PDF re-render, reflow capture), image-card + Markdown/JSON/HTML/PDF export. **Exit:** F9 ACs complete; N3 test; export round-trip test.

**Phase 10 — Speed reading (F11)**
Pure-Kotlin tokenizer/timing/ORP + `TextSource` adapters, four modes, controls/gestures, training with bundled original passages + comprehension, stats integration, position sync. **Exit:** F11 ACs incl. 60-min soak.

**Phase 11 — Goals, reminders, stats (F10, F12)**
GoalEngine, goal wizard, reminder scheduler (D10) + receivers + notification channels/actions/deep links, reminder health screen, stats engine + dashboard + streaks. **Exit:** F10/F12 ACs; manual Doze/reboot matrix filled in.

**Phase 12 — Settings, a11y, i18n readiness, backup (F13, §7.5)**
All settings, per-book overrides, licences screen, backup/restore, accessibility audit + fixes, string extraction/RTL check. **Exit:** F13 AC (backup→wipe→restore) green; a11y report.

**Phase 13 — Hardening**
Baseline profiles, macrobenchmarks, leak hunt, memory budgets, security review (§7.3), fuzz/fixture expansion, crash-recovery tests (kill during import/annotate/backup/crop/OCR/migration — edgecase §115), power-loss simulation (process killed mid-operation → restart, no corrupt partial state — §116), UI stress (rapid swipe 100 pages / zoom / search / switch books / rotate / background / resume / annotation panel — §114), data-integrity and orphan-cleanup tests (§75–77), storage-full and cache-corruption paths (§67–68), 16 KB page-size verification, R8 rules audit, APK size audit. **Exit:** all §7.4 budgets met or ADR-justified.

**Phase 14 — QA & release (HUMAN GATE)**
Run the golden E2E flows on the device matrix, fix, produce signed APKs/AAB (owner supplies keystore), release notes, store assets, privacy text, `docs/USER_GUIDE.md`, final §10 audit with evidence links. **Exit:** §10 fully checked.

#### Post-V1 annotation-authoring track (R21)

Phases 15–19 are an additive extension. They preserve the Phases 0–14 gates and existing ReadFlow behavior; they do not reopen or weaken completed work. Phase 15 may start on an isolated integration branch only after a clean baseline proves `assembleDebug testDebugUnitTest lint` green. Evidence for each phase is written to `docs/evidence/phase-{15..19}.md` before the next phase begins.

**Phase 15 — Versioned object foundation (F14.1, D19, ADR-013)**
Pure-Kotlin object envelope and variants; transform math, hit testing, bounds, deterministic z-order, legacy-ink adapter; Room v7 additive migration and repository contracts; backup format/version handling; nested-media lifecycle and migration tests; capability contract scaffolding. **Exit:** model tests prove version round-trip/unknown-version preservation/legacy equivalence; v6→v7 migration and backup round-trip are green; no existing annotation contract regresses; evidence recorded.

**Phase 16 — PDF authoring vertical slice (F14.2–F14.4, F14.6, D20)**
Capability-driven reader palette; persistent pen/highlighter strokes; partial/whole/tool-family erase; bounded undo/redo; selection and transforms; lasso; shapes; typed text; images/stickers; PDF create/select/move/scale/rotate/order/persist/restore/export. **Exit:** full PDF object lifecycle survives process death; partial erase and undo/redo pass; no dead capabilities; original PDF hash unchanged; PDF export creates a new file; evidence recorded.

**Phase 17 — EPUB/DOCX locator authoring (F14.5, D20)**
Locator-attached typed text/media, text-decoration integration, converter-aware re-anchoring, detached state, capability-aware reflow palette. **Exit:** no reflow floating coordinates are persisted; locator objects re-anchor or become visible/exportable when detached; DOCX regeneration test passes; evidence recorded.

**Phase 18 — Annotation Center, Markdown paste, and exports (F14.7–F14.8)**
Folder-style Annotation Center hierarchy; user folders with recoverable move/delete; item actions; Markdown-lite clipboard parser with plain-text fallback; object-aware Markdown/JSON/HTML/PDF/PNG export and backup media coverage. **Exit:** D9 numbers remain contiguous across folders; folder operations are undoable; Markdown round-trip and hostile-input tests pass; unsupported payload is preserved raw; evidence recorded.

**Phase 19 — Offline recognition (F15, D21, ADR-015)**
Candidate evaluation and dependency/model ADR; bundled printed OCR and handwriting recognition implemented as separate capabilities; fixture accuracy, unsupported-device, privacy/offline, and user-confirmation tests; controls enabled only after their gates pass. **Exit:** approved ADR/licence evidence; no runtime model download/network request; both fixture suites meet thresholds; original content retained; evidence recorded.

### 9.3 Definition of Done (every feature)
1. Behaviour matches spec + ACs demonstrated (test or recorded manual step). 2. Unit/UI tests added; CI green. 3. Works after process death and rotation. 4. TalkBack + 200 % font checked. 5. Reduced motion respected. 6. Dark/light + tablet layout checked. 7. Empty/loading/error states designed. 8. No new permission/network access. 9. No jank regressions (benchmark where relevant). 10. Docs/ADR updated.

### 9.4 Per-phase prompt template (copy-paste)
```text
You are the implementation agent for ReadFlow. Read AGENTS.md and docs/BUILD_PLAN.md.
Execute PHASE {N}: {title}. Implement exactly the tasks listed for this phase and the referenced feature specs
({F-ids}), honouring N1–N10 and decisions {D-ids}. Look up current library versions/APIs; do not guess.
Before coding, list the files/modules you will touch and the tests you will write. Then implement, building and
testing continuously. Finish by writing docs/evidence/phase-{N}.md containing: what was built, commands run with
results, acceptance-criteria checklist (pass/fail with proof), known gaps, and risks for the next phase.
If a spec item is impossible as written, write an ADR with the safest compliant alternative and proceed.
Do not begin any other phase.
```

---

## 10. Full-feature audit checklist (cross-check before release)

**Library & import**
- [ ] Only user-picked/opened/shared files appear (no scan, no storage permissions) — N2
- [ ] PDF, EPUB, DOCX, DOC import; mislabelled MIME handled; duplicates detected
- [ ] Thumbnails: PDF page 1, EPUB cover, generated fallback; cached; regenerate
- [ ] Page counts shown for every book; live update after indexing
- [ ] Progress bar + % + `n / N pages` + pages left + time left on cards and in reader
- [ ] Sort/filter/search/collections/favourites/status; multi-select
- [ ] Remove never touches originals; keep-or-remove notes choice

**Reading**
- [ ] PDF: scroll/paged, zoom, cache, TOC, links, password, search, selection
- [ ] EPUB: paginated/scroll, TOC, links, fonts, RTL, fixed-layout, search
- [ ] DOCX (and best-effort DOC): TOC from headings, images, tables, footnotes, search
- [ ] Position restore after kill (all formats); "back to where I was"
- [ ] Themes (7), typography controls, brightness, keep-awake, orientation lock, two-page on tablets
- [ ] Gestures: tap zones (configurable), swipe, long-press, pinch, double-tap, volume keys; system gestures & predictive back unaffected

**Annotations**
- [ ] Highlights (5 colours + underline + strike), numbered contiguous, jump-and-pulse
- [ ] Notes (attached + pinned), autosave; Bookmarks
- [ ] Images (camera/gallery, EXIF stripped); Crop (PDF sharp re-render; reflow capture); crops appear in panel
- [ ] Delete + Undo everywhere; purge cleans media; bulk delete confirm
- [ ] Export: image cards, Markdown/JSON/HTML/PDF; originals unchanged (hash test)
- [ ] Vector authoring: persistent pen/highlighter strokes, partial erase, undo/redo, lasso, transforms, z-order, shapes, typed text, images/stickers (F14)
- [ ] Object groups keep one D9 number; folder moves/deletes are recoverable; unsupported payload versions stay preserved (F14.1/F14.7)
- [ ] Capability-aware palette: full PDF page-space authoring; stable locator-attached EPUB/DOCX objects; no dead controls or floating reflow coordinates (F14.5/F14.6)
- [ ] Markdown-lite clipboard paste round-trips and unknown syntax falls back to plain text (F14.8)
- [ ] Printed OCR and handwriting recognition are separate, bundled, fully offline, user-confirmed, and retain originals (F15)

**Speed reading**
- [ ] RSVP + ORP (fixed centre guide), dynamic chunking (1/2/3/5 words), guided pacer/focus bars, optional bolded-anchors/cruise, auto-scroll; 50–3000 WPM with tiered presets
- [ ] Punctuation/long-word timing; warm-up ramp; countdown; auto-pause on interruption; hard-swap (no flash) under reduced motion
- [ ] Context reveal, sentence-back, bookmark word; exit position accurate (±1 sentence)
- [ ] Training: bundled passages + comprehension, Schulte/peripheral drills, effective WPM = speed × comprehension; honest messaging (no "read perfectly" claims)
- [ ] Reduced-motion safe; 60-min soak test passed (heap ±10 %, tick drift < 5 %)

**Goals, reminders, stats**
- [ ] Goal: finish in N days / by date; selectable weekdays (every day / weekdays / weekends / custom); daily pages/minutes; ahead/behind; **days since you started**; **pages read since start**; live recalculation
- [ ] Reminders: multiple, day chips, every-N-days, snooze/skip/disable, deep link to saved location; private lock-screen content; no guilt copy
- [ ] Permission flow contextual (POST_NOTIFICATIONS on first reminder); reboot/timezone/app-update reschedule; reminder-health screen; test button; max one notification per reminder per day
- [ ] Stats: today/week/month/all-time, per-book, streak rules (unselected days neither break nor extend), heat-map; unique-page counting

**Platform & quality**
- [ ] No `INTERNET` in release manifest; WebView network blocked; licences screen
- [ ] Targets API 36; edge-to-edge OK; adaptive layouts; predictive back
- [ ] 16 KB page-size verified (if any native libs)
- [ ] Backup/restore round-trip; Auto Backup rules
- [ ] Accessibility audit passed (TalkBack, 200 % font, contrast, keyboard)
- [ ] Perf budgets met (§7.4); no leaks in 100 open/close cycles
- [ ] Security review done (§7.3); fixture corpus all pass; crash-recovery + power-loss + UI-stress tests pass
- [ ] Feature flags off-by-default until ACs pass; no fake/placeholder UI buttons
- [ ] Diagnostics screen + Export diagnostics work; no raw exceptions or private content in logs
- [ ] Dependency licence inventory complete; third-party licences screen matches
- [ ] Signed APK (universal + splits) + AAB; checksums; release notes; user guide
- [ ] Final PR-gate questions (AGENTS.md rule 15) answered for every shipped feature

---

## 11. Risk register
| # | Risk | Likelihood / impact | Mitigation |
|---|---|---|---|
| K1 | AndroidX PDF is beta/experimental; API churn or missing needs (selection bounds, tiling) | Med / High | Phase 0 spike; `PdfEngine` interface; PDFium fallback ready |
| K2 | Readium is Fragment/WebView-based; Compose integration quirks; API changes across 3.x | Med / Med | Isolate in `:document:reflow`; pin version; spike; integration tests |
| K3 | DOCX fidelity complaints (layout differs from Word) | High / Med | Banner + reading-view positioning; fixture corpus; iterate converter; be explicit in marketing |
| K4 | Legacy `.doc` support is heavy/unreliable | High / Low-Med | Decision gate in Phase 6; DOCX-first; friendly conversion guidance |
| K5 | OEM battery managers kill reminders | High / Med | Inexact alarms + reschedule triggers + health screen + user guidance; never promise exact timing |
| K6 | Annotation drift on reflow after converter changes | Low / High | Store quote+prefix/suffix; re-anchor; converter versioning; "detached" state |
| K7 | Memory pressure on low-end devices with big PDFs | Med / High | LRU cache from `memoryClass`, tile rendering, low-end test device, leak checks |
| K8 | Speed-reading claims misleading users | Med / Med | Effective-WPM metric, honest copy, no absolute claims |
| K9 | Scope creep (AI, sync, OCR) delaying the core release | High / High | Core V1 scope remains locked; OCR/recognition are a separately gated post-V1 track; sync/AI stay deferred |
| K10 | Play policy/target-SDK changes | Low / Med | Re-check deadlines before Phase 14; API 36 target from start |
| K11 | AI agent hallucinating APIs/versions | Med / Med | AGENTS.md rule 3; evidence files; compile-and-test loop |
| K12 | Generic object payload corrupts or loses existing annotations | Med / High | Additive Room v7; non-destructive legacy adapter; migration/backup tests; unknown versions preserved raw |
| K13 | Reflow objects drift after typography or DOCX converter changes | High / High | PDF-only page geometry; locator/quote attachment; detached state; converter-version re-anchor tests (D20) |
| K14 | Partial erase/transform/undo corrupts vector geometry | Med / High | Pure transform/hit-test/ordering functions; immutable source points; bounded command history; property/round-trip tests |
| K15 | Bundled recognition violates offline/size/API-floor constraints | Med / High | Separate capabilities; dependency/model ADR; offline proof; disabled flag until gate passes (ADR-015) |

---

## 12. Deferred (post-V1, still offline-first)
V1.1: **text-to-speech "Listen"** (Android offline TTS voices), home-screen widget (continue reading / streak), app lock (biometric), Quick Settings tile, app shortcuts, comic formats (CBZ), Markdown/TXT/RTF import, multiple goals dashboards. Printed OCR, handwriting recognition, PDF typed text/objects, and object-aware annotated exports are no longer deferred: they are specified by F14/F15 and gated by Phases 15–19.
Later: on-device AI helpers (summaries/Q&A) only if a small local model is acceptable and strictly opt-in; peer-to-peer or file-based sync; Wear OS reminders.
**Explicitly out of scope:** DRM (LCP/Adobe) decryption, cloud accounts, ads, analytics.

---

## 13. Open questions for the owner (defaults in brackets — agent proceeds with the default unless told otherwise)
1. **App name & package id** [ReadFlow / `com.example.readflow`].
2. **Annotation numbering** — contiguous in reading order [default] or creation order never reused?
3. **"Export image"** — interpreted as (a) attach photo/gallery image and (b) export crop / quote-card image [default]; tell us if you meant something else.
4. **minSdk** [28 = Android 9+; lowering to 26 is possible only if the PDF engine allows — AndroidX PDF requires 28].
5. **Distribution** — sideload APK only, or also Google Play (needs API 36, 16 KB, Data Safety, closed testing for new personal accounts)? [both artifacts built].
6. **Legacy `.doc` importance** [best-effort; DOCX is the priority].
7. **Audio notes in “all options”** [deferred until explicitly approved: recording requires `RECORD_AUDIO`, a new permission ADR, foreground-service/background behavior, and a local media lifecycle]. Cloud sync and generative AI remain excluded by N1/D12 unless the owner relaxes those decisions.

---

## 14. Owner-request cross-check (every item from the brief, verified against this plan)

| # | Your exact request | Covered in | Verification |
|---|---|---|---|
| 1 | APK for Android book reading | §8.4 Phase 14 | Signed universal + per-ABI APK + AAB |
| 2 | PDF, EPUB, DOC (industry standards) | F3, F4, F5; D3–D5 | Three engines behind `DocumentEngine`; DOC via DOCX converter + best-effort legacy |
| 3 | Don't load all files in storage — only imported | N2, F1.1–F1.2 | SAF picker only; CI greps for storage permissions; no scan code path |
| 4 | Show thumbnails properly | F2 | PDF page-1, EPUB cover, generated fallback; WebP; shimmer → Coil |
| 5 | Show how many pages in each document | F6, D7 | PDF real pages; EPUB/DOCX Readium positions; live after indexing |
| 6 | Progress bar: % completed, page, pages left, percentage | F6, F1.5 | `Page 107 of 254 · 42 % · 147 left · ~2 h 18 m` on cards + reader |
| 7 | Top panel per book storing highlights numbered 1, 2… | F9.1, D9 | Annotation Center, **one contiguous per-book sequence across types** (*erratum 2026-10-02, ADR-004*: was "per-type contiguous numbers"), jump-and-pulse |
| 8 | Add text (notes) to panel | F9.3 | Attached + pinned notes, autosave draft |
| 9 | Add/export image to panel | F9.4, F9.7 | Camera/gallery attach (no permissions), EXIF strip, image-card export |
| 10 | Area-crop option saved to panel | F9.5 | Freeze → rectangle → PDF re-render ≥2× / reflow capture → Crops tab |
| 11 | Proper delete support | F9.6 | Swipe/⋮ → soft delete → Undo snackbar 10 s → purge media +24 h |
| 12 | Professional modern 2026 speed reading | F11, §6.1 | RSVP+ORP, dynamic chunking, pacer/focus bars, drills, effective-WPM honesty |
| 13 | Gesture page change + animations, expert level | F7, F8 | Tap zones, swipes, pinch, predictive back; Readium animated turns; shared-element open; motion tokens |
| 14 | Choose Kotlin or Flutter (best) | D1 | **Kotlin + Compose + M3** — engines/gestures/alarms are native-first; Flutter rejected with rationale |
| 15 | Premium UI/UX | §7.1, Design.txt | Token-driven design system, 7 themes, signature screens, HUMAN GATE |
| 16 | Notifications: select days, weekends, days-to-complete, pages since start | F12.1–F12.5 | Goal wizard (finish-in-N/by-date, weekday chips), GoalEngine math, days-since-start + pages-since-start shown, reminder per day/time |
| 17 | Fully offline | N1, D12 | No INTERNET permission; CI manifest guard; WebView network blocked |
| 18 | Professional audit, cross-check every feature | §10, §9 gates | 50+ checklist items; phase exit gates; DoD per feature |
| 19 | Detailed plan, skip nothing | this document | Spec IDs (N/D/F/R), per-phase prompts, fixture corpus, ACs |
| 20 | Integrate Noteshelf-style writing/annotation behavior without replacing ReadFlow's engines | F14/F15, D19–D21, ADR-013–015 | Clean-room evidence; capability-aware PDF/EPUB/DOCX vertical slices; offline recognition gate |

**Nothing in your brief is uncovered.** OCR and handwriting recognition are now covered by the gated F15 track; TTS, widgets, sync, and generative AI remain listed in §12 and are explicitly outside the core release.

---

## 15. Four-blueprint section-by-section coverage proof

Legend: **✓V1** = implemented in V1 (spec ID cited) · **✓P1** = covered by the gated post-V1 annotation track (F14/F15, Phases 15–19) · **✓DEF** = explicitly deferred to §12 · **✓N/A** = deliberately excluded with reason (N1/D12/scope) · **✓§0.3** = plan intentionally overrides blueprint (list in §0.3)

### 15.1 `detail imp.txt` — all 88 sections
| § | Title | Coverage |
|---|---|---|
| 1 | Recommended technology choice | ✓V1 D1 (Kotlin+Compose, not Flutter) |
| 2 | NEVER scan all PDFs | ✓V1 N2, F1.1, CI manifest guard |
| 3 | Library is a real book library | ✓V1 F1.4 |
| 4 | Book thumbnail generation | ✓V1 F2 |
| 5 | Progress > percentage | ✓V1 F6 (pages, %, left, time-left) |
| 6 | Reading position | ✓V1 N4, D14 |
| 7 | Reader interface | ✓V1 F7 |
| 8 | Reader gestures | ✓V1 F8 |
| 9 | PDF engine | ✓V1 D3 + Phase 0 spike |
| 10 | EPUB engine | ✓V1 D4 (Readium 3.3.0) |
| 11 | DOC/DOCX support | ✓V1 D5 (DOCX→EPUB; DOC best-effort) |
| 12 | Annotation system | ✓V1 F9 |
| 13 | Number every annotation | ✓V1 D9, §5 numbering |
| 14 | Annotation data model | ✓V1 §5 AnnotationEntity |
| 15 | PDF highlight coordinates | ✓V1 D8, PdfAnchor normalized rects |
| 16 | Highlight workflow | ✓V1 F9.2 |
| 17 | Notes | ✓V1 F9.3 |
| 18 | Add image to annotation | ✓V1 F9.4 |
| 19 | Crop feature | ✓V1 F9.5 |
| 20 | Annotation panel | ✓V1 F9.1 |
| 21 | Delete support | ✓V1 F9.6 |
| 22 | Bookmarks | ✓V1 F9.8 |
| 23 | Search | ✓V1 F7 |
| 24 | Table of contents | ✓V1 F7 |
| 25 | Reading statistics | ✓V1 F10 |
| 26 | Reading goal system | ✓V1 F12.1–2 |
| 27 | "How many days from today?" | ✓V1 F12.2 (days since start, days left) |
| 28 | Reminder system | ✓V1 F12.3, D10 |
| 29 | Notification | ✓V1 F12.4–5 |
| 30 | Speed reading subsystem | ✓V1 F11, §6.1 |
| 31 | ORP / focal-point | ✓V1 F11.1, §6.1 ORP index |
| 32 | Variable word grouping | ✓V1 F11.1 (1/2/3/5 presets) |
| 33 | Speed controls | ✓V1 F11 controls |
| 34 | Smart speed | ✓V1 F11 (punctuation/long-word/ramp) |
| 35 | Speed-reading controls | ✓V1 F11 gestures |
| 36 | Preserve context | ✓V1 F11 context reveal / pacer mode |
| 37 | Speed-reading training | ✓V1 F11 training + Schulte drills |
| 38 | Don't claim impossible speeds | ✓V1 F11 honesty / effective-WPM |
| 39 | Themes | ✓V1 F13 (7 themes) |
| 40 | Typography | ✓V1 F13 |
| 41 | Dyslexia/accessibility | ✓V1 §7.5, F13 a11y settings |
| 42 | Animation system | ✓V1 F8 motion tokens |
| 43 | Don't overanimate reader | ✓V1 F8 "where not to animate" |
| 44 | Edge-to-edge | ✓V1 D2, F7 insets |
| 45 | Database design | ✓V1 §5 |
| 46 | Local file architecture | ✓V1 D6, F1.2 |
| 47 | Library state | ✓V1 §4.1 sealed UiState |
| 48 | Collections | ✓V1 F1.4 |
| 49 | Multi-book reading | ✓V1 F1.4 continue-reading |
| 50 | Home dashboard | ✓V1 F1.4 continue + F10 stats (bottom nav) |
| 51 | Import UX | ✓V1 F1.1–2 |
| 52 | Duplicate detection | ✓V1 F1.2 SHA-256 |
| 53 | Corrupted documents | ✓V1 N10, §7.7 |
| 54 | Huge PDF support | ✓V1 F3 large-book strategy, §7.4 |
| 55 | Scanned PDF / OCR | ✓V1 F3 (no-selection message); OCR ✓P1 F15 Phase 19 |
| 56 | AI features (non-mandatory) | ✓N/A D12 (no AI/cloud in V1; owner R17) |
| 57 | AI agent architecture | ✓N/A D12 |
| 58 | Example AI request | ✓N/A D12 |
| 59 | RAG architecture | ✓N/A D12 |
| 60 | AI privacy modes | ✓N/A D12 (would require network) |
| 61 | AI agent permissions | ✓N/A D12 |
| 62 | AI features roadmap | ✓DEF §12 on-device AI later |
| 63 | AI reading coach | ✓DEF §12 (later on-device) |
| 64 | Professional Settings IA | ✓V1 F13 settings IA added |
| 65 | Haptic feedback | ✓V1 §7.1 haptic patterns + disable |
| 66 | Landscape support | ✓V1 §7.6 |
| 67 | Foldables/tablets | ✓V1 §7.6 |
| 68 | Reader toolbar | ✓V1 F7 top/bottom bar |
| 69 | Bottom progress + go-to-page | ✓V1 F7, F6 |
| 70 | Chapter progress (EPUB) | ✓V1 F6 chapter progress added |
| 71 | Reading session model | ✓V1 §5 SessionEntity, F10 |
| 72 | Offline-first principle | ✓V1 N1 |
| 73 | Sync-ready IDs/timestamps | ✓V1 §5 UUID + createdAt/updatedAt/deletedAt (sync itself deferred) |
| 74 | Error handling (13 cases) | ✓V1 §7.7, typed errors §4.3 |
| 75 | Security | ✓V1 §7.3, N1–N3, N9 |
| 76 | APK architecture | ✓V1 §4.2 (same shape, fewer modules §0.3) |
| 77 | State management | ✓V1 §4.1 |
| 78 | Dependency boundaries | ✓V1 §4.3, N6 |
| 79 | Testing strategy | ✓V1 §8.2 |
| 80 | Document test suite | ✓V1 §8.2 fixture corpus |
| 81 | Performance targets | ✓V1 §7.4 (targets added) |
| 82 | Premium visual language | ✓V1 §7.1 |
| 83 | Product-level navigation | ✓V1 §4.1 routes, Phase 1 shell |
| 84 | MVP vs full production | ✓V1 §9.2 phases |
| 85 | Final feature map | ✓V1 F1–F13 |
| 86 | AI-agent milestone plan | ✓V1 §9 |
| 87 | DocumentEngine decision | ✓V1 N6, §4.3 |
| 88 | V1 production target | ✓V1 overall plan |

### 15.2 `imp engineering.txt` — all 113 sections
| § | Title | Coverage |
|---|---|---|
| 1–5 | Product / tech / architecture / structure / modularity | ✓V1 §1, D1, §4 |
| 6–10 | Domain models, format, status, location, progress | ✓V1 §5, F6 |
| 11–15 | Annotation architecture/location/rect/numbering/db | ✓V1 D8, D9, §5, F9 |
| 16–22 | Tables, Room, DAO, storage, import, worker, dedupe | ✓V1 §5, F1, Phase 2–3 |
| 23–27 | Engine abstraction, capability, PDF, render, OCR | ✓V1 §4.3, D3; OCR ✓P1 F15 Phase 19 |
| 28–30 | EPUB, DOC/DOCX, internal representation | ✓V1 D4, D5 |
| 31–34 | Reader UI/state/events/flow | ✓V1 F7, §4.1 |
| 35–37 | Library/filters/book detail | ✓V1 F1.4–5 |
| 38–42 | Annotation center/actions/image-crop/crop/undo | ✓V1 F9.1–6 |
| 43–50 | Search, speed arch/normalization/data/modes/punct/long-word/UI | ✓V1 F7, F11, §6.1 |
| 51–55 | Goal engine/calc/reminder model/schedule/notification UX | ✓V1 F12, D10 |
| 56–57 | Statistics + streak algorithm | ✓V1 F10 |
| 58–63 | Premium UX, motion tokens/principles, gestures, conflicts, a11y | ✓V1 §7.1, F8, §7.5 |
| 64–69 | AI arch/tools/permissions/RAG/answer/offline AI | ✓N/A D12 |
| 70–71 | Privacy + security rules | ✓V1 §7.2–3 |
| 72–77 | Offline cache, cache policy, crash recovery, DB writes, perf, memory | ✓V1 D14, §7.4, §7.7 |
| 78 | Large-book strategy | ✓V1 F3 (added explicit strategy) |
| 79 | Background indexing | ✓V1 F1.2 (added indexing progress) |
| 80 | Error state sealed interface | ✓V1 §4.1 ResultState (added) |
| 81 | App navigation routes | ✓V1 §4.1 route list (added) |
| 82 | Deep links | ✓V1 §4.1 readflow:// scheme (added) |
| 83 | Notification deep link | ✓V1 F12.4 |
| 84 | Share integration | ✓V1 F1.1 |
| 85–86 | Widgets / Wearable | ✓DEF §12 |
| 87 | Backup architecture | ✓V1 F13 |
| 88 | Annotation export | ✓V1 F9.7 |
| 89–107 | Agent 0–17 prompts (arch→release) | ✓V1 §9.2 phases (15 phases cover same ground) |
| 108 | Definition of Done | ✓V1 §9.3 |
| 109 | Critical AI-agent rule (no arch rewrite) | ✓V1 AGENTS.md rule 12 (added) |
| 110 | Git strategy | ✓V1 AGENTS.md rule 14 (added) |
| 111 | Version roadmap v0.1–v1.0 | ✓V1 §9.2 phases |
| 112 | What NOT in V1 | ✓V1 §12 |
| 113 | Final architecture + 3 locked decisions | ✓V1 §4, D1, D8, N6 |

### 15.3 `edgecase check carefully when implemntation.txt` — all 133 sections
| § | Title | Coverage |
|---|---|---|
| 1–6 | Import rules/edges/dedupe/original protection/remove/app-data | ✓V1 F1.1–6, N2–N3 |
| 7–14 | PDF edges/memory/rotation/zoom/selection/coords/OCR edges | ✓V1 F3, D8; OCR ✓P1 F15 Phase 19 |
| 15–19 | EPUB rules/edges/CSS/reflow/annotation edges | ✓V1 F4, K6 re-anchor |
| 20–22 | DOC/DOCX edges/pagination/unsupported | ✓V1 F5, banner, D5 |
| 23–27 | Position/progress/completion/session edges | ✓V1 F6, F10 |
| 28–34 | Numbering/highlight/overlap/notes/image/crop/delete edges | ✓V1 F9, D9 |
| 35–38 | Search/index/collections/favorites | ✓V1 F7, F1.4 |
| 39–45 | Goals/math/reminders/notifications/permission/timezone/dates | ✓V1 F12, F10 |
| 46–50 | Speed edges/WPM/position/interruptions/accuracy | ✓V1 F11, §6.1 |
| 51–54 | AI safety/context/tools/network | ✓N/A D12 |
| 55 | Offline mode | ✓V1 N1 |
| 56–60 | Migration/upgrade/process-death/rotation/multi-window | ✓V1 §5, DoD, §7.6 |
| 61–65 | Tablet/foldable/a11y/dark/theme-change | ✓V1 §7.5–6, F13 |
| 66–70 | Memory/storage-full/cache/temp/lifecycle | ✓V1 §7.4, §7.7 |
| 71–77 | Concurrency/rapid actions/nav races/worker races/DB/orphans | ✓V1 Phase 13, §7.7 |
| 78–83 | External file changes/hash/versioning/cancel/uninstall/backup | ✓V1 D6, F13, F1.2 cancel |
| 84–90 | Untrusted docs/links/malicious/zip-bomb/XML/web/logging | ✓V1 §7.3 |
| 91–94 | Analytics/crash/battery/network | ✓V1 N1 (all off / absent) |
| 95–98 | Large import/progress-during-import/thumbnail/metadata | ✓V1 F1.2, F2 |
| 99–100 | Unicode/RTL | ✓V1 D17, F4 RTL |
| 101–104 | (UI/density/etc. continued through §104) | ✓V1 §7.6, §8.3 |
| 105 | Error messages (no raw exceptions) | ✓V1 §7.7 (added) |
| 106 | Developer diagnostics screen | ✓V1 F13 diagnostics (added) |
| 107 | Feature flags | ✓V1 §7.3 flags (added) |
| 108 | Dependency evaluation rules | ✓V1 §7.3 dependency rule (added) |
| 109 | Licensing inventory | ✓V1 F13 licences, §8.1 licence report |
| 110 | No fake features | ✓V1 N5 + §7.3 (added) |
| 111 | No silent fallback | ✓V1 F3 (added) |
| 112 | Production test matrix | ✓V1 §8.3 |
| 113–116 | Stress/UI-stress/data-integrity/power-loss tests | ✓V1 Phase 13 (added) |
| 117–120 | Network-loss / AI hallucination/citation/privacy tests | ✓N/A D12 (AI off) |
| 121 | Agent coding boundary | ✓V1 AGENTS.md rules |
| 122 | Prohibited shortcuts | ✓V1 N1–N10 + AGENTS.md |
| 123 | No magic numbers | ✓V1 AGENTS.md rule 13 (added) |
| 124–127 | No hardcoded device/dates/pages/speed | ✓V1 AGENTS.md rule 13, F6, F12 |
| 128–129 | No destructive defaults; destructive-action UX | ✓V1 F1.6, F9.6 |
| 130 | Production DoD (17 steps) | ✓V1 §9.3 |
| 131 | Final PR gate checklist | ✓V1 AGENTS.md rule 15 (added) |
| 132 | 20 highest-priority non-negotiables | ✓V1 N1–N10 + §7.x (all map) |
| 133 | Final release gate by category | ✓V1 §10 audit |

### 15.4 `Design.txt` — all 146 sections
| § | Title | Coverage |
|---|---|---|
| 1–40 | Design system foundations (tokens/themes/type/shapes/brand) | ✓V1 §7.1, F13 |
| 41–55 | Reader chrome, annotation panel UX, crop UX, speed UI | ✓V1 F7, F9, F11 |
| 56–75 | Goals/stats/settings/notifications screens | ✓V1 F10, F12, F13 |
| 76 | Accessibility settings | ✓V1 F13 (added) |
| 77 | Privacy settings | ✓V1 F13 (added) |
| 78–82 | AI features/selection/response/privacy/failure UI | ✓N/A D12 |
| 83–85 | Motion design system/principles/reduced-motion | ✓V1 F8 |
| 86 | Ripple/press/focus/disabled/loading states | ✓V1 §7.1 component states |
| 87 | Haptics | ✓V1 §7.1 |
| 88–91 | Bottom sheets/dialogs/snackbars/toasts | ✓V1 F9.1/6, ConfirmDialog, UndoSnackbar |
| 92 | One-handed use | ✓V1 F7 thumb-reach (added) |
| 93–96 | Large-screen/foldable/landscape/tablet library | ✓V1 §7.6 |
| 97–98 | Component library + component states | ✓V1 §7.1 |
| 99–103 | Tokens/corner radius/shadows/cards/dividers | ✓V1 §7.1 |
| 104 | Microcopy rules | ✓V1 §7.7 (added) |
| 105 | Typographic hierarchy | ✓V1 §7.1 |
| 106–109 | A11y/labels/touch targets/contrast | ✓V1 §7.5 (expanded) |
| 110 | Loading experience (every async op) | ✓V1 §7.7 (added) |
| 111 | Offline UX (subtle, no red banner) | ✓V1 §7.7 (added) |
| 112 | File-missing UX (relink) | ✓V1 F13 (added) |
| 113 | Corrupted document UX | ✓V1 §7.7 |
| 114 | Annotation recovery (preserve draft) | ✓V1 F9.3 (added) |
| 115 | Crash recovery UX | ✓V1 §7.7 |
| 116–117 | First-run + onboarding (3–4 screens, skippable) | ✓V1 F13 (added) |
| 118–119 | Permission UX + import picker only | ✓V1 F12.3, N2 |
| 120–122 | Branding / app icon / splash | ✓V1 §8.4 assets; splash ✓V1 F13 (added) |
| 123–124 | Premium details / glass effects | ✓V1 §7.1 |
| 125–129 | Agent design role/rule/prohibitions/screen contract/review checklist | ✓V1 §7.1, §9 DoD |
| 130–133 | Design QA devices/states/reader QA/performance | ✓V1 §8.3, §9.3, §7.4 |
| 134 | Sealed UI state (no scattered booleans) | ✓V1 §4.1 (added) |
| 135 | Design/architecture separation | ✓V1 N6, §4.2 |
| 136–137 | Design system code structure + previews | ✓V1 §7.1 |
| 138–139 | UI testing + a11y testing | ✓V1 §8.2, §7.5 |
| 140–142 | UX/reading/premium principles | ✓V1 §7.1 look-and-feel |
| 143 | Agent implementation order | ✓V1 §9.2 phases |
| 144 | Design acceptance criteria | ✓V1 §9.3 |
| 145 | Final master design command | ✓V1 §7.1 + AGENTS.md (design rules) |
| 146 | Final design quality bar | ✓V1 §7.1, §10 |

### 15.5 Coverage summary
| Blueprint | Sections | ✓V1 | ✓P1 (F15 OCR) | ✓DEF (§12) | ✓N/A (D12/N1/scope, with reason) | Uncovered |
|---|---|---|---|---|---|---|
| `detail imp.txt` | 88 | 79 | 1 | 2 | 6 (AI/cloud) | **0** |
| `imp engineering.txt` | 113 | 104 | 1 | 1 | 7 (AI + widgets/wear) | **0** |
| `edgecase…txt` | 133 | 122 | 1 | 0 | 10 (AI tests / network features) | **0** |
| `Design.txt` | 146 | 136 | 0 | 0 | 10 (AI UI) | **0** |
| **Total** | **480** | **441** | **3** | **3** | **33** | **0** |

**All 480 blueprint sections are accounted for.** Items marked ✓N/A are excluded only because owner requirements N1 (fully offline) and R17/D12 (no AI/cloud in V1) forbid the network dependency they require — each is listed in §12 as a post-V1 candidate if the owner later relaxes offline-only.

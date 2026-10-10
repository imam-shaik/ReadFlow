# ADR-001: Document engine selection — PdfRenderer(+ext-13), Readium, custom DOCX→EPUB, honest DOC

## Status

**Proposed — owner review 2026-10-03: HOLD pending real spike results.**
RP-194 drafted this ADR; the owner declined sign-off and requires the engine
spikes (MP-0.2 PDF, MP-0.3 Readium, MP-0.4 DOCX) to actually run and write
`spike/results/{pdf,epub,docx}.md` before Phase 0's HUMAN GATE can close
(`BUILD_PLAN.md:480`, "measured results; owner signs off"). This ADR records
**decisions as built** plus an honest list of owed measurements — it does not
invent numbers and must not be marked Accepted until the spike evidence
exists and the owner re-reviews. (RP-087's dependency removal was decided
here as option 1 and has since been executed — see §5, `3cc1e2e`.)

## Context

Phase 0 required proving the three risky engines in the throw-away `spike/`
app before building on them (PDF → PDFium fallback if it fails; Readium →
WebView wrap if it fails; DOCX → DOCX-only + honest DOC error if it fails).

What actually happened:

- `spike/` was scaffolded (MP-0.1, `docs/evidence/mp-0.1.md`) but **no engine
  spike was ever executed** — the app has zero engine dependencies and
  `spike/results/` does not exist.
- The engines were instead selected and built directly during production
  work (RECOVERY WS-4/WS-7/WS-8), then hardened through REMEDIATION Wave C
  (RP-066…102). The "fail → action" branches were therefore never triggered
  by measurement, only by code review of what shipped.

## Decision

### 1. PDF: framework `PdfRenderer` + extension-13 `PdfRendererPreV` (D3)

`document/pdf` renders with `android.graphics.pdf.PdfRenderer` and uses the
S-extension-13 `android.graphics.pdf.PdfRendererPreV` surface for text
(page text, selection bounds, word boxes) on API 31–34 devices whose SDK
extension ≥ 13, and the platform's own APIs on API 35+. Capability gates
live in `PdfCapabilities.kt`; without ext-13 the text features degrade
gracefully instead of crashing.

Options:

1. **Framework PdfRenderer + ext-13 backport (chosen).** No native third-party
   code (APK size, no PDFium attack surface), passwords via `LoadParams` on
   capable devices, already hardened across RP-066…102 with 9 test classes.
2. PDFium-based fallback (Phase 0's fail-action) — rejected for now: the
   framework path covers render/selection/text where ext-13 exists. Revisit
   **if** the owed API-28 measurement shows text features unusable for the
   supported floor; that measurement is a tracked gap, not a claim.
3. `androidx.pdf` `PdfViewerFragment` as the viewer — rejected: ReadFlow owns
   the reader chrome (F7/F8), the fragment would fight it.

### 2. EPUB: Readium Kotlin 3.3.0 (D4)

Options:

1. **Readium 3.3.0 (chosen).** Ships positions, decorations (highlights),
   search, preferences, TOC — everything F4/F6-reflow needs; pinned with
   provenance in `gradle/libs.versions.toml`.
2. Readium 3.4.0 — not evaluated (catalog carries the note "evaluate in
   ADR-001"); recorded as an **owed follow-up**, not a silent omission.
3. Custom WebView wrap (Phase 0's fail-action) — rejected: would have to
   rebuild positions/decorations/search on top of JS.

Consequences: Readium's engine uses a WebView internally, so WebView
hardening is ours to do — `blockNetworkLoads` (N1/§7.2) remains open as
RP-082.

### 3. DOCX → EPUB: custom streaming converter (D5)

Options:

1. **In-repo converter (chosen):** `SafeZipReader` (zip-slip-safe) +
   `DocxConverter` (streaming, sanitised XML → XHTML) + `EpubPackager`,
   tested by `DocxConverterTest`.
2. Third-party/native converters — rejected: dependency weight, licence and
   offline-review cost outweigh benefit for one format.

### 4. Legacy DOC: honest "save as DOCX" error (D5 fail-action)

No viable on-device `.doc` renderer exists (`DocxEngineFactory.kt:25`
documents this as the D5/ADR-001 outcome): the app refuses DOC with an honest
message instead of silently corrupting. A formal library-size/licence
evaluation write-up was part of the Phase 0 spike and is **owed** (tracked in
`docs/evidence/phase-6.md`); the behavior stands regardless of its outcome
because no candidate library ships a renderer today.

### 5. RP-087: the declared `androidx.pdf` dependencies

`document/pdf/build.gradle.kts` declares `libs.pdf.viewer.fragment` and
`libs.pdf.core`, but **no source file imports any `androidx.pdf.*` class** —
the engine imports only `android.graphics.pdf.*` (framework) and
`androidx.annotation.*`. `android.graphics.pdf.PdfRendererPreV` comes from
compileSdk + the runtime SDK extension, not from those AARs.

Options:

1. **Remove both artifacts (recommended).** Definition of Done forbids unused
   dependencies; verification = green `assembleDebug` + `document:pdf` tests +
   `checkModuleDependencies` after removal. Runtime classpath loses only
   unreferenced library code.
2. Keep them until an on-device API 31–34 ext-13 run proves otherwise —
   zero-risk but leaves dead weight and violates the DoD rule until RP-087
   runs.

**Executed — RP-087 (`3cc1e2e`).** Option 1 taken: both artifacts, the
`androidxPdf` version and the two catalog aliases are gone.
`:document:pdf:dependencies --configuration debugRuntimeClasspath` now reports
**zero** `androidx.pdf` modules, and `checkModuleDependencies`, `assembleDebug`,
`:document:pdf:testDebugUnitTest` (59/59) and `:document:pdf:lintDebug` all
stay green. The one remaining mention in the tree is the historical note in
`PdfOutlineParser.kt` explaining why the outline parser is ours.

Recorded here so RP-087 executes *this* decision rather than re-deciding it.

### 6. RP-102 notes (LOW, as-built)

- **`PdfRendererPreV` availability:** API 35+ ships it; API 31–34 need SDK
  extension ≥ 13 (device-dependent). `PdfCapabilities` gates every use —
  documented in-code; no behavioral change decided here.
- **Engine search returns `List`, not `Flow`:** in-book search produces a
  bounded, fully-materialised result set per query; a `Flow` would only wrap
  an already-complete list. `List` (suspend) is accepted as-built; revisit if
  a query ever streams (e.g. huge-book incremental search).

## Consequences

- Accepted as-built: framework PDF (capability-gated), Readium 3.3.0, custom
  DOCX converter, honest DOC error, `List` search.
- **Owed measurements** (tracked in `docs/evidence/phase-0.md`,
  `phase-4.md`, `phase-5.md`, `phase-6.md`): 500-page open time, 16 KB
  page-size run, API 28 device run, Readium kill/restore + positions count,
  DOCX 5-fixture conversion timing, DOC library evaluation note, Readium
  3.4.0 evaluation.
- Owner sign-off closes Phase 0's HUMAN GATE; the owed measurements remain
  open items with named evidence files — signing this ADR does not mark them
  done.

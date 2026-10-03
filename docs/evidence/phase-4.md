# Phase 4 evidence — PDF reader (F3, F6-PDF)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 4 at `4cd5a09`. Landed through RECOVERY_PLAN WS-7 + REMEDIATION Wave C
> (RP-066…102) instead of a single phase-4 agent run.

## Phase demanded

`PdfEngine` impl per ADR-001, viewer with modes/zoom/cache, TOC, password,
restore, progress publication, total pages indexed. Exit: F3 ACs + recorded
benchmark baselines.

## Status: ~65 % — engine + tests solid; ADR-001 awaiting sign-off, no benchmark baselines, zoom/fit modes open

## Exists

- Engine: `document/pdf/.../{PdfEngine,PdfOutlineParser,PdfCapabilities}.kt` —
  dual renderer (framework `PdfRenderer` + extension-13 `PdfRendererPreV` for
  API 31–34), `renderRegion` (crop), `textWindow` (search/speed),
  `wordAt`/`wordRectsFor`, outline/TOC, password open, page text cache.
- UI: `feature/reader/.../{ReaderScreen,ReaderViewModel}.kt` — TOC/search/
  bookmark sheets, password unlock, position restore + `furthestPage` (RP-106).
- Declared deps: `libs.pdf.viewer.fragment`, `libs.pdf.core` (androidx.pdf —
  see RP-087/ADR-001 open item).
- Tests (`document/pdf/src/test/`): `PdfOutlineParserTest`, `PdfOutlineTocTest`,
  `PdfGotoTocTest`, `PdfPageCountTest`, `PdfPageTextCacheTest`,
  `PdfPasswordErrorTest`, `PdfTextWindowTest`, `PdfTokenLocationsTest`,
  `PdfWordBoxTest`.

## Missing / open

- ADR-001 sign-off (drafted by RP-194; BUILD_PLAN `480/492` gate open).
- No benchmark baselines recorded — `docs/qa/` does not exist; no 500-page
  open-time measurement anywhere.
- Zoom/fit modes (RP-138), paged swipe (RP-139), nested TOC + active chapter
  (RP-140), immersive/cutouts (RP-135).

## Evidence pointers

- `docs/evidence/audit-2026-09-28.md` (#4 PDF half page, #6 TOC, #7 last-page %,
  #8 word detection, #9 crop)
- `docs/evidence/remediation.md` §"Wave C — document/*" (RP-066…102)
- `docs/evidence/session-2026-09-26.md`

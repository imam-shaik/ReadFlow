# Phase 8 evidence — Annotations I (F9.1–F9.3, F9.6, F9.8)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 8 at `4cd5a09`. Landed through RECOVERY_PLAN WS-10 + REMEDIATION Waves
> B/C/E instead of a single phase-8 agent run.

## Phase demanded

Highlights (PDF rects + Readium decorations), notes, bookmarks, Annotation
Center tabs/counts/numbering/jump-and-pulse, delete+Undo+purge. Exit: F9 ACs
(those sections); 1 000-annotation performance test.

## Status: ~60 % — data layer and numbering strong; center-panel UX gaps open, selection toolbar in-flight, open-time perf unproven

## Exists

- Model/numbering: `core/model/.../{Annotation,AnnotationNumbering}.kt`
  (gapless global sequence, D9 → ADR-004).
- Data: `core/data/.../repository/AnnotationRepository.kt`,
  `AnnotationPurgeWorker.kt` (soft-delete + purge, undo window).
- UI: `feature/annotations/.../{AnnotationsScreen,AnnotationsViewModel}.kt`;
  `core/ui` components (`AnnotationRow`, `Dialogs`, colour picker,
  `UndoSnackbar` + 10 s helper in `Motion.kt`).
- In-flight (untracked at inventory time): `feature/reader/.../SelectionToolbar.kt`,
  `SelectionToolbarUiTest.kt`, `docs/decisions/ADR-006-selection-toolbar-capabilities.md`
  — the other session's Wave C work.
- Tests: `AnnotationNumberingTest` (incl. 1 000-item gapless stress),
  `AnnotationRepositoryTest`, `AnnotationExportTest`, `AnnotationPdfExporterTest`.

## Missing / open

- Annotation Center as sheet/side-pane (RP-152), jump-and-pulse (RP-150),
  tabs/rows/facets (RP-151), delete-all confirm + attachments prompt (RP-156),
  note draft-loss protections (RP-157), undo duration 4 s → 10 s (RP-147),
  bulk delete/multi-slot undo (RP-160); toolbar completion (RP-109, tracked by
  ADR-006).
- **Exit gap**: no 1 000-annotation *open-time* performance test (only the
  numbering stress test exists).

## Evidence pointers

- `docs/evidence/session-2026-09-26.md` (WS-10.1 highlights end-to-end, `4f7903a`)
- `docs/evidence/audit-2026-09-28.md` (#5 numbering, #8 word detection)
- `docs/evidence/remediation.md` Waves D/E
- `docs/decisions/ADR-006-selection-toolbar-capabilities.md` (in-flight)

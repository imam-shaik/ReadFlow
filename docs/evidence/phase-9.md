# Phase 9 evidence — Annotations II (F9.4, F9.5, F9.7)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 9 at `4cd5a09`. Landed through REMEDIATION (RP-046 export, RP-054 crop)
> + RECOVERY WS-11 instead of a single phase-9 agent run.

## Phase demanded

Camera/gallery attach (no permissions), EXIF strip/downscale, crop tool (PDF
render, reflow capture), image-card + Markdown/JSON/HTML/PDF export. Exit: F9
ACs complete; N3 test; export round-trip test.

## Status: ~70 % — crop and 4-format export verified in source; no crop test, no device round-trip, EXIF claims device-unverified

## Exists

- **Crop:** `feature/reader/.../ReaderScreen.kt` (Crop icon, min-crop
  constant, area-select layer) + `ReaderViewModel.kt` (PDF re-render at ≥2×
  density, flattened-ink crop, named scale/quality constants) + EPUB capture;
  `document/api/.../DocumentEngine.kt` `renderRegion` ("PDF crop; reflow
  engines return null").
- **Export:** `feature/annotations/.../AnnotationsViewModel.kt` — `exportPdf`,
  `exportMarkdown`, `exportJson`, `exportHtml` + private `ExportFormat` enum;
  `AnnotationsScreen.kt` wires a SAF `CreateDocument` picker.
- Image attach without permissions (Photo Picker, ≤2048 px, WebP re-encode
  strips EXIF) — per audit, device-unverified.
- Backup carries crops: `BackupCodec.kt` media + `BackupCodecTest`
  (`crop-b1-a1.png`).
- Tests: `AnnotationExportTest` (4-format round-trip, RP-046 `f63f24f`),
  `AnnotationPdfExporterTest`, `BackupCodecTest`.

## Missing / open

- Round-trip is pure-JVM only — no SAF/instrumented export test (exit only
  partly met); the N3 instrumented test remains RP-178.
- **No crop test at all** (nothing exercises the crop render paths).
- Open: `exportInFlight` coupling (RP-123), temp-file orphan on failure
  (RP-133), failure swallows cause (RP-187), export ignores tab filter (RP-149).
- EXIF strip / Photo Picker behavior marked "❓ without a device" in the audit.

## Evidence pointers

- `docs/evidence/audit-2026-09-28.md` (gap rows for F9.4/F9.7, limitation C2)
- `docs/evidence/remediation.md` §RP-046 (HTML export DONE)

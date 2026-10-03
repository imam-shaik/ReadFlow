# Phase 6 evidence — DOCX/DOC (F5)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 6 at `4cd5a09`. Landed through REMEDIATION Wave C (RP-069/070/072…)
> instead of a single phase-6 agent run.

## Phase demanded

Converter (streaming, sanitised), nav generation, cover, caching/versioning,
banner, DOC decision per ADR. Exit: F5 ACs on the **full fixture corpus**.

## Status: ~50 % — converter + honest DOC error in; fixture corpus absent, DOC evaluation undocumented, image/style support open

## Exists

- `document/reflow/.../docx/{DocxConverter,EpubPackager,SafeZipReader}.kt`,
  `document/reflow/.../DocxEngineFactory.kt`.
- Legacy DOC decision implemented as an honest error:
  `DocxEngineFactory.kt:25` — "Android has no viable on-device `.doc`
  renderer" → "save as DOCX" guidance (D5/ADR-001 outcome).
- Test: `DocxConverterTest` (Robolectric, fixtures constructed in-code as
  strings/zips; headings/TOC/tables/nav coverage).

## Missing / open

- **No `fixtures/` directory** at repo root — §8.2 corpus and PRODUCTION_PLAN
  F.1 unmet; "F5 ACs on the full fixture corpus" cannot be claimed.
- No recorded legacy-DOC library evaluation (the Phase 6 spike half) — folded
  into ADR-001's open items.
- Open: DOCX images dropped (RP-084), `styles.xml`/footnotes/sub-sup
  (RP-085), conversion progress (RP-086), temp-name race (RP-088).

## Evidence pointers

- `docs/evidence/audit-2026-09-28.md` (#14: "DOCX fixture tests; DOC honest error")
- `docs/evidence/remediation.md` (RP-069/070/072 DONE; RP-084…088 open)
- `docs/evidence/session-2026-09-28.md`

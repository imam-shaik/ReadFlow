# Phase 0 evidence — Engine spike & decisions (HUMAN GATE)

> Status stub created 2026-10-03 (RP-194). Honest inventory of what BUILD_PLAN
> §9.2 Phase 0 demanded vs what exists at `4cd5a09`. The work never ran as a
> single phase-0 agent run; it was started under `RECOVERY_PLAN` WS-1 /
> `MICRO_PHASES` MP-0.1 and stopped there. Phase 14 is out of scope for this
> inventory (HUMAN GATE, future).

## Phase demanded

Prove the three risky engines in a throw-away `spike/` app: PDF (D3: render,
selection bounds, page text, outline, password, 500-page open, 16 KB pages,
API 28 device), Readium EPUB (D4: open, positions, decorations, search,
preferences, kill/restore), DOCX (D5: 5 fixture DOCX → EPUB → open, headings,
images, tables, timing, DOC library evaluation). Exit gate:
`docs/decisions/ADR-001-engines.md` with **measured results**; owner signs off.

## Status: ~10 % — scaffold only; exit gate unmet (ADR-001 drafted, awaiting sign-off)

## Exists

- `spike/` — standalone Gradle build (`spike/settings.gradle.kts`, rootProject
  `ReadFlowSpike`), minSdk 28 / target 36.
- `spike/app/src/main/java/com/example/readflow/spike/MainActivity.kt` — 17-line
  placeholder activity (no dependencies block at all).
- Fixtures + generators: `spike/fixtures/sample.{pdf,epub,docx}`,
  `spike/scripts/make_fixtures.py`, `spike/scripts/push-fixtures.ps1`.
- Evidence: `docs/evidence/mp-0.1.md` (scaffold compiles; device launch paused
  on "pending reboot (WHPX enabled)"; Readium 3.3.0 pinned with a note to
  evaluate 3.4.0 in ADR-001).
- `docs/decisions/ADR-001-engines.md` — **drafted by RP-194, Status: Proposed,
  pending owner sign-off** (records decisions-as-built; see open items below).

## Missing / open

- No engine spike was ever executed: MP-0.2 (PDF), MP-0.3 (Readium), MP-0.4
  (DOCX→EPUB) have zero artifacts; the spike app pulls in no engine library.
- `spike/results/` absent — no `pdf.md` / `epub.md` / `docx.md` measurement
  files; no document in the repo records a single spike measurement.
- Consequently ADR-001's "measured results" clause is **not satisfied**; the
  draft ADR states this honestly instead of inventing numbers.
- Device steps never recorded: API 28 launch/screenshot, 500-page open time,
  16 KB page-size run, Readium kill/restore.
- Owner sign-off (BUILD_PLAN `480`) still pending — HUMAN GATE open.

## Evidence pointers

- `docs/evidence/mp-0.1.md`
- `docs/RECOVERY_PLAN.md` §WS-1 (Phase 0 backfill, HUMAN GATE at 1.4)
- `docs/MICRO_PHASES.md` MP-0.1…MP-0.4
- `docs/evidence/recovery-baseline.md` ("WS-1 … blocking HUMAN GATE")
- `docs/decisions/ADR-001-engines.md` (draft)

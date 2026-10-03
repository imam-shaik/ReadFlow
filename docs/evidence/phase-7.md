# Phase 7 evidence — Reader chrome & gestures (F7, F8)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 7 at `4cd5a09`. Landed through REMEDIATION Wave D (RP-103…144: 7 DONE,
> ~38 open) instead of a single phase-7 agent run.

## Phase demanded

Overlay, scrubber+preview, chapter/search UIs, tap zones, swipes, insets/
system-gesture handling, predictive back, shared-element open, page-turn
animations (slide/fade/none; curl only per F8), immersive mode, adaptive/
two-page layouts. Exit: macrobenchmarks meet §7.4; reduced-motion test green.

## Status: ~30 % — core chrome and tap zones in; scrubber, immersive, back, zoom, animations and the macrobenchmark module all absent

## Exists

- `feature/reader/.../ReaderScreen.kt` — overlay chrome, tap zones from
  settings (+ left-handed swap), search/TOC/bookmark sheets, area-select layer.
- `core/ui/.../components/ProgressComponents.kt` — `ScrubberWithPreview`
  component built (not yet wired).
- Motion: `core/ui/.../theme/Motion.kt` — tokens (120/250/400 ms),
  springs, `rememberReducedMotion()` / `LocalUserReducedMotion`.
- Tests: `ReaderPositionPersistenceTest`, `ReaderFailureMatrixTest`,
  `ReaderFormatNavigationTest` (+ in-flight `SelectionToolbarUiTest`).

## Missing / open

- Bottom scrubber + tappable progress label + go-to-page wiring (RP-110).
- Immersive mode / cutout insets (RP-135); predictive back +
  `enableOnBackInvokedCallback` (RP-136); `ANIMATOR_DURATION_SCALE=0` (RP-137).
- PDF pinch/double-tap zoom + fit modes (RP-138); paged swipe (RP-139).
- Shared-element open and page-turn animations: zero code hits.
- Adaptive/two-page/multi-window layouts.
- **Exit gate unreachable yet**: no macrobenchmark module exists (§7.4
  budgets unmeasurable); reduced-motion "test" exists only as component
  behavior, not an asserted test.

## Evidence pointers

- `docs/evidence/phase-A.md` §A.4 (motion-aware progress)
- `docs/evidence/remediation.md` §"Wave D" (RP-103…144)
- `docs/PRODUCTION_PLAN.md` §0 (partial chrome verified)

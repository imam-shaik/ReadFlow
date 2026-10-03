# Phase 10 evidence — Speed reading (F11)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 10 at `4cd5a09`. Landed through REMEDIATION Waves B/D (RP-035…041,
> RP-051) instead of a single phase-10 agent run.

## Phase demanded

Pure-Kotlin tokenizer/timing/ORP + `TextSource` adapters, four modes,
controls/gestures, training with bundled original passages + comprehension,
stats integration, position sync. Exit: F11 ACs incl. 60-min soak.

## Status: ~45 % — pure core strong, UI basics in; ~12 F11 ACs open, no training module, no soak

## Exists

- Pure core (`core/model`): `SpeedTiming` (punctuation/long-word factors,
  `PauseSetting` Off/Light/Normal/Strong per §6.1), `RsvpTimeline` (ORP,
  ramp, warm-up, chunk delays, presets), `ReadingPace`, `UniquePages`,
  `ActiveTimeLedger`; tokenizer (RP-041: ASCII whitespace, sentence/clause
  detection, token fields).
- UI: `feature/speedread/.../{SpeedReadingScreen,SpeedViewModel}.kt` — RSVP
  display, WPM slider 50–3000, grouping selector 1–5, comprehension notice.
- Text adapters via `DocumentEngine.textWindow()` (both engines; tests).
- Presets: 7 numeric (`WPM_150…WPM_1500`) + 4 readability
  (Beginner/Intermediate/Advanced/Expert), words-per-chunk carried (RP-051
  `780f84b`); spec WPM steps applied.
- Tests: `SpeedTimingTest`, `SpeedTimingStructuredTest`, `RsvpTimelineTest`,
  `ReadingPaceTest`, `UniquePagesTest`, `ActiveTimeLedgerTest`,
  `SpeedExitPositionTest`.

## Missing / open

- RP-111…RP-122 (all TODO): 3-2-1 countdown, sentence/paragraph back,
  context reveal, bookmark word, auto-pause/keep-screen-on, preset **UI
  grouping + state test** (RP-116, dep RP-051 done), ±10 step buttons,
  sentence-safe grouping, sliding window (20 000-char stop),
  comprehension/effective-WPM display, `mode=SPEED` sessions, appearance
  options.
- Dead `UiState.pauses` (`SpeedTiming.PauseLevel` never read) — RP-050 ⚖.
- Final-token location (RP-079); `UniquePages` forward-entry (RP-052).
- **Exit gaps:** no 60-min soak test (drift <5 %, heap ±10 %); no training
  passages / comprehension module / Schulte tables.

## Evidence pointers

- `docs/evidence/remediation.md` (RP-035/038/039/040/041/051 sections)
- `docs/evidence/phase-A.md` §A.3 (rolling WPM)
- `docs/evidence/audit-2026-09-28.md`

# ADR-011: Speed-reading pause control — wire spec §6.1 `PauseSetting`, drop the dead `PauseLevel` field

## Status

Accepted (2026-10-03, RP-194 owner decision). Numbered ADR-011 (the draft
was written as ADR-007/008/009 during RP-194, but the concurrent session had
already committed ADR-007 core-model shape, ADR-008 speed-session mode and
ADR-009 day-pages; the duplicate ADR-009 draft was dropped in favour of the
session's fuller ADR-010).

**Execution status:** playback half executed by RP-050 `3e61eef`
(`PauseSetting.from` parsing, `SpeedViewModel.pauseSetting` state,
`chunkDelayMs(chunk, wpm, pauseSetting)` wiring, dead
`SpeedUiState.pauses` field replaced, tests in
`SpeedPauseSettingTest`/`RsvpTimelineTest`). **Still owed: the
"Punctuation pauses" UI control** — nothing in `feature/settings` or
`feature/speedread` main source writes
`SettingsRepository.SPEED_PUNCTUATION` (only tests call the setter), so
users cannot change the strength; tracked under RP-050's row note.

## Context

Two pause APIs exist today:

1. `RsvpTimeline.PauseSetting { OFF, LIGHT, NORMAL, STRONG }` — the spec §6.1
   surface ("Punctuation pauses: Off/Light/Normal/Strong"), consumed by the
   chunk-delay math, but **always at its hardcoded default**; no UI control
   reads or writes it.
2. `SpeedTiming.PauseLevel { NONE, SHORT, NORMAL, LONG }` — an older
   parameterization carried in `SpeedViewModel.UiState.pauses`, **never read
   by any playback path** (RP-050: "setting never applied").

So the user has no pause control at all, the spec-mandated one is unwired,
and a dead field advertises one that does nothing.

Options:

1. **Wire `PauseSetting` end-to-end and delete the dead field (chosen).**
   Spec-faithful (§6.1 names the control explicitly), one API instead of two,
   dead state removed.
2. Delete the dead field only — rejected: leaves the §6.1 control
   unimplemented, a known spec deviation with no ADR justification.
3. Apply the old `PauseLevel` — rejected: duplicates a superseded API and
   deviates from the spec's wording and value set.

## Decision

- A **"Punctuation pauses" control (Off / Light / Normal / Strong)** is added
  to speed settings, persisted through the existing settings pipeline, and
  passed into the RSVP chunk-delay calculation (`RsvpTimeline`'s
  `pauseSetting` parameter) — no more hardcoded default.
- `SpeedViewModel.UiState.pauses` (`SpeedTiming.PauseLevel`) is **deleted**
  as dead state (grep-verified at execution time; any other unused
  `SpeedTiming.PauseLevel` surface is handled by RP-050's own dead-code sweep,
  rule 5).
- `SpeedTiming.PauseLevel` remains a core-model parameterization only where
  production code actually uses it after the sweep; tests that encode §6.1
  factor math keep their coverage.

## Consequences

- Users get the spec's pause control; Off/Light/Normal/Strong map through the
  existing `punctuationFactor` compression (LIGHT shares, STRONG gains).
- RP-050's playback half shipped in `3e61eef`; the UI control + its
  semantics/state test remain owed (Status above). Verify column: playback
  tests.
- Behavior change is user-visible but spec-mandated — no further owner gate.

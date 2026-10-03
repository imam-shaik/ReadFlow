# ADR-008: Speed runs are reading sessions, credited for time only

## Status
Accepted (2026-10-03, Wave D / RP-121). Revisit if a token-level word count
is ever credited, or if the page mode is renamed.

## Context
Spec F11 persistence (`docs/BUILD_PLAN.md:336`) requires "sessions logged with
`mode=SPEED`", and spec 5 declares the column `mode: String // NORMAL | SPEED`.
Three facts collided:

1. `SessionRecorder` (the only writer of `reading_sessions`) had one hard-coded
   mode, `MODE_PAGE = "PAGE"`, and `start(bookId)` took no mode at all.
2. `feature:speedread` never touched the recorder, so a speed run produced no
   row at all - no time, no session count, nothing.
3. F10's active-time ledger credits `[interaction, interaction + 90 s)` only.
   A speed reader's defining posture is *not touching the screen*: without
   explicit reports a ten-minute hands-off run would record 90 seconds.

Two more constraints framed the options:

- `SessionDao.recentWpms` selects recent `avgWpm` values with **no mode
  filter**; it feeds the page reader's rolling pace estimate. Speed rows with
  a credible `avgWpm` (300-2000 wpm is normal in RSVP, impossible in page
  reading) would poison that estimate.
- No query anywhere filters on `mode`, so a new value is safe for existing
  statistics, but any *future* query has to say what it means by mode.

Options considered:

1. **Give `SessionRecorder` a mode and reuse it (chosen).** One writer, one
   ledger, one daily-stats path; the speed screen starts/stops like the
   reader.
2. **Write speed rows from the speed module directly.** Duplicates the ledger,
   the daily-stats merge and the goal qualification in a second place.
3. **Do the full spec rename now** (`PAGE` -> `NORMAL`), credit words per
   token, and filter the rolling pace. Correct end state, but it rewrites the
   meaning of every existing row and expands one remediation row into a data
   migration; rule 12 forbids it without a measured defect.

## Decision
- `SessionRecorder.start(bookId, mode = MODE_PAGE)` stamps `mode` on the
  `ActiveSession` and therefore on the row written by `endLocked()`. A new
  `MODE_SPEED = "SPEED"` constant names speed runs; `MODE_PAGE = "PAGE"` is
  left exactly as it is (spec's `NORMAL` name is accepted debt, see
  Consequences).
- `SpeedViewModel` injects the recorder: `start(bookId, MODE_SPEED)` once the
  window really has text (after the state update, so a stats failure can never
  block reading), `stop()` in `onCleared` under `NonCancellable`, next to the
  RP-105 exit-position flush.
- **Playback is activity.** The loop reports `onActivity()` every
  `IDLE_TIMEOUT_MS / 3` (30 s) of its own monotonic clock, and taps
  (`play`, `stepToIndex`) report through the same debounce the page reader
  uses. Watching words fly is reading; the ledger must not call it idling.
- **Time only.** `pagesAdvanced`, `wordsRead` stay 0 and `avgWpm` stays null,
  because RSVP credits no page words and `averageWpm` refuses below 100 words.
  That is what keeps speed rows out of `recentWpms`, and it is now an
  invariant, not an accident.

## Consequences
- Speed minutes count toward daily active time, session counts and goals -
  correct per F10: an RSVP run is reading.
- One row per speed-screen visit; process death before teardown loses the
  row, exactly as it does for the page reader (flush cadence bounds daily
  stats, rows are written on stop).
- **Invariant:** while speed sessions credit no words, `recentWpms` stays
  clean. If token-level words are ever credited, `recentWpms` must gain a
  `mode` filter in the same commit, or the reader's pace estimate jumps.
- The `PAGE` vs spec `NORMAL` naming mismatch stays visible here rather than
  being silently renamed; renaming later needs a migration of existing rows.
- Any future query over `reading_sessions` must state which modes it means.

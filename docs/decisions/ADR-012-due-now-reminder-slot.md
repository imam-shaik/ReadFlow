# ADR-012: Due-now reminder slots fire within one minute (diff == 0)

## Status

Accepted (2026-10-03, RP-194 owner decision). Numbered ADR-012 (the draft
was written as ADR-008 during RP-194, but the concurrent session had already
committed ADR-008 speed-session mode). **Executed** by RP-057 `1238761`:
both `minutesUntilNext` and `minutesUntilNextEveryNDays` accept
`occurrence >= now` (`!occurrence.isBefore(now)`), the `maxOf(..., 1L)` floor
keeps the delay at ≥ 1 minute, KDoc documents the RP-057 contract on both
paths, and `ReminderEngineTest` pins exactly-now → 1 on both paths while
strictly-past still rolls forward (core:model 268/0 at execution).

## Context

`ReminderEngine.minutesUntilNext` only accepts occurrences **strictly after**
now (`occurrence.isAfter(now)`). A reminder whose slot lands exactly on the
current instant (`diff == 0`) therefore fails the check, the scan moves to the
next matching weekday, and a reminder the user set for "now" is silent for a
day. The same applies to a reschedule that lands on the exact firing minute.

Options:

1. **Fire within one minute (chosen):** treat `diff == 0` as due — accept
   `!occurrence.isBefore(now)` and keep the existing
   `maxOf(duration.toMinutes(), 1L)` floor, so an equal-time slot schedules
   with a 1-minute delay instead of rolling a day.
2. Keep strict-future — rejected: user-hostile (setting the current minute
   silently waits a day) and inconsistent with "due now means due".

## Decision

- An occurrence exactly equal to now is **due**: the scan accepts
  `occurrence >= now` and the returned delay is at least one minute
  (existing floor, unchanged).
- Same-day double-post protection is unchanged: `shouldFire`'s
  `lastFiredAt`-today guard (guard 5) still blocks a second notification for
  the same slot, so firing at `diff == 0` cannot notify twice.
- The behavior is encoded as a `ReminderEngineTest` case (exact-equality slot
  → 1-minute delay, never a next-weekday roll) — shipped with `1238761`.

## Consequences

- `minutesUntilNext` semantics: "minutes from now until the next firing time,
  where a slot at this very instant fires in 1 minute" — KDoc updated on both
  paths with `1238761` (the old "always positive — a passed time today rolls
  to the next matching weekday" sentence stays true for *passed* slots).
- DST/midnight boundaries unchanged: slots are compared as instants in the
  injected zone; only the equality case changes.

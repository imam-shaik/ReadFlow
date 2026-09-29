# ADR-003: Goal pause semantics (F12.2)

## Status
Accepted (2026-09-30, Wave B).

## Context
F12.2 requires pause/resume for reading goals. Pausing a goal raises a
semantic question: when reading resumes, what happens to the plan?

Options considered:
1. **Freeze-and-shift on resume (chosen).** The pause day and every calendar
   day until resume are recorded as `pausedDays`; the pace window is extended
   by exactly that many days, so the daily target is unchanged and the finish
   line moves out day-for-day.
2. Freeze only the pause day; the reader "owes" days missed while paused.
   Rejected: punishes the user for the exact situation pause exists for, and
   makes "behind pace" meaningless right after an approved break.
3. Reset the goal on resume (new start date). Rejected: destroys achieved-day
   credit and streak history (data loss by another name).

## Decision
- `goals.pausedAt` (epoch ms, null while active) marks an **active** pause.
- On resume, the span `[pausedOn … yesterday]` is folded into
  `goals.pausedDays` (settled history), and the goal returns to ACTIVE.
- Pace (`GoalEngine.pace`) subtracts `pausedDays` from elapsed days; while a
  pause is active the horizon freezes at `pausedOn − 1`.
- The effective finish line is `GoalEngine.pausedFinishDay(startDay,
  targetDays, pausedDays)` — start day + target days + every paused day.
- Reminder coupling: pause cancels the goal's WorkManager reminders and
  disables their rows; resume re-enables and reschedules them (F12.3: reminder
  days follow the goal). markDone/cancel silence reminders permanently.
- Coupling goes through the `GoalReminderScheduler` seam so repository logic
  stays unit-testable without WorkManager/Android.

## Consequences
- Migration v2→v3 adds two nullable/defaulted columns; no back-fill.
- Backups created on v2 restore cleanly: the JSON decoder fills
  `pausedAt = null`, `pausedDays = 0` via Kotlin defaults.
- Days actually read during a pause still count as achieved (honest stats);
  streaks still break across non-reading days (N8: no fake data).

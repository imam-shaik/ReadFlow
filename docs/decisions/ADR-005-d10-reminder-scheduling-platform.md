# ADR-005: Reminder scheduling platform — WorkManager over AlarmManager (D10 addendum)

## Status
Accepted (2026-10-02, Wave A / RP-022). Owner decision recorded this date.
Amends D10 of `docs/BUILD_PLAN.md`; the spec text is kept as written and this
ADR supersedes it for the *mechanism* only.

## Context
D10 specifies reminders on `AlarmManager` — inexact by default
(`setAndAllowWhileIdle` / `setWindow`, ≥ 10-minute window) with an optional
"precise time" toggle that uses `SCHEDULE_EXACT_ALARM` only on user opt-in and
`canScheduleExactAlarms()`. The shipped implementation instead schedules each
occurrence as unique one-time WorkManager work (`ReminderScheduler`,
`setInitialDelay`) that re-books itself after every fire, with
`ReminderRescheduleReceiver` re-arming on boot / time / timezone changes and
`ReminderChainRepairer` (E.3) repairing broken chains from the database.

Two questions were unresolved:

1. **Platform deviation** — WorkManager vs the spec's AlarmManager.
2. **`preciseTime` field** — present in `reminders` (schema v4), always
   written `false`, never read by any scheduling path. WorkManager has no
   exact-alarm API, so the field can never be honored on the current
   platform.

Options considered:

1. **Keep WorkManager, document the deviation (chosen).** WorkManager's
   inexactness matches D10's core intent — "inexact by default", no exact
   alarm permission, no Play policy risk (D10 explicitly avoids
   `USE_EXACT_ALARM`). It also gives persistence and reboot survival for
   free, which D10 had to schedule receivers for. Owner decision 2026-10-02.
2. **Migrate to AlarmManager per D10.** Spec-faithful and enables the exact
   toggle, but adds `SCHEDULE_EXACT_ALARM` permission UX,
   `canScheduleExactAlarms()` gating, OEM/Doze behavior differences (K5) and
   Play policy exposure — a large rework, rejected for now; may be revisited.
3. **Provisional ADR + reliability spike.** Deferred; E.3's health screen and
   repair path already mitigate the OEM-kill risk (K5) on the current
   platform.

For `preciseTime`:

1. **Keep as a reserved field (chosen).** Zero migration risk: no schema
   bump, no table rebuild (SQLite `DROP COLUMN` needs API 35+, so removal
   below that means a destructive table-rebuild migration for no behavior
   gain). Documented here and on the field itself.
2. Delete from schema (4→5) — rejected: destructive migration, data-safety
   risk, zero functional gain.
3. Delete from domain only — rejected: half-removed state is more confusing
   than a documented reserved field.

## Decision
- **WorkManager is the reminder scheduling platform.** D10's AlarmManager
  mechanism and its optional exact-alarm toggle are *not* implemented; the
  deviation is intentional and documented here.
- **Reminders are inexact.** A fire may land later than the requested
  `timeMinutesOfDay`, including beyond D10's 10-minute window under Doze or
  aggressive OEM killers. User-facing copy must never promise exact timing
  (K5 already forbids this).
- **`reminders.preciseTime` stays in schema v4 as a reserved field.** It is
  not read by any scheduling path. It may only become live behind a future
  AlarmManager migration (a new owner decision + ADR). Until then any code
  reading it for timing would be lying to the user.

## Consequences
- No `USE_EXACT_ALARM` / `SCHEDULE_EXACT_ALARM` permission, no
  `canScheduleExactAlarms()` flow — Play policy risk stays at zero for a
  reading app.
- Reboot/timezone re-arming: WorkManager persists queued work itself; the
  existing `ReminderRescheduleReceiver` covers TIME/TIMEZONE delivered
  changes; `ReminderChainRepairer` repairs from rows (E.3).
- The spec's "optional exact toggle" (F12.3/D10) is *deferred*, not deleted:
  it can only return with an AlarmManager migration decision.
- Future schema work must carry `preciseTime` along until that migration
  exists (backup/restore round-trips already include it).

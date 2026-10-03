# Phase 11 evidence — Goals, reminders, stats (F10, F12)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 11 at `4cd5a09`. Landed through RECOVERY WS-13 + REMEDIATION Waves
> B/E/F (incl. RP-189…193) instead of a single phase-11 agent run.

## Phase demanded

GoalEngine, goal wizard, reminder scheduler (D10) + receivers + notification
channels/actions/deep links, reminder health screen, stats engine + dashboard
+ streaks. Exit: F10/F12 ACs; manual Doze/reboot matrix filled in.

## Status: ~70 % — engines, receivers, deep links and dashboard in; Doze/reboot matrix and several ACs open

## Exists

- Pure: `core/model/.../{GoalEngine,StatsEngine,ReminderEngine}.kt`
  (windows/heat/streaks incl. RP-193; masks, every-N-days, quiet days).
- Data: `GoalRepository`, `ReminderRepository`, `ReminderScheduler`,
  `ReminderChainRepairer`, `ReminderHealthProvider`, `SessionRecorder`.
- Workers/receivers: `worker/{ReminderWorker,ReminderActionReceiver,ReminderRescheduleReceiver}.kt`;
  channels in `app/.../ReadFlowApplication.kt`.
- UI: `feature/goals/.../{GoalsScreen,GoalsViewModel,GoalDetailScreen,
  GoalDetailViewModel,StatsScreen,ReadingDaysPicker}.kt` — wizard, detail
  with edit/pause/extend (RP-189), stats dashboard with streak current/
  longest, today/week/month/all-time, per-book, heat map, bars (RP-193).
- Deep links: `app/.../DeepLinkBus.kt`, `core/data/.../DeepLinks.kt`
  (validated ids, RP-190), manifest BROWSABLE filters.
- ADRs: ADR-002 (post-notifications), ADR-003 (goal pause), ADR-005 (D10
  WorkManager deviation + `preciseTime` reserved).
- Tests (~14 classes): `GoalEngineTest`, `ReminderEngineTest`,
  `StatsEngineTest`, `GoalRepositoryTest`, `ReminderWorkerTest`,
  `ReminderRescheduleReceiverTest`, `ReminderActionReceiverTest`,
  `ReminderHealthProviderTest`, `GoalDetailViewModelTest`, `StatsContentTest`,
  `DeepLinkValidationTest`, `DeepLinkManifestTest`, ledger/pace tests.

## Missing / open

- **Manual Doze/reboot matrix never filled in** — `docs/qa/device-matrix.md`
  does not exist (`docs/qa/` absent entirely); receivers never executed on a
  device.
- Open ACs: goal auto-complete on finish (RP-197), permission
  explain/banner/time-picker flow (RP-198), multiple reminders + every-N-days
  UI (RP-199), rotation loss (RP-200), calc-card dates (RP-195), editable
  start date (RP-196), stats VM split (RP-204), wizard validation (RP-207).

## Evidence pointers

- `docs/evidence/phase-B.md` (Wave B goals, ADR-003)
- `docs/evidence/phase-E.md` (reminders + deep links F12.3–F12.5)
- `docs/evidence/remediation.md` Wave F (RP-189…193)
- `docs/evidence/audit-2026-09-28.md` (#12 goals spacing)

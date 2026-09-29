# Wave B — Goals completion (F12.2)

Commits: `dcdea63` (B.1 ops + engine + schema), `6f4a077` (B.2 wizard
finish-by-date), `fa4d2bf` (B.3 detail screen + B.4 completion sheet),
plus ADR-003.

## What was built

### B.1 — GoalRepository update ops [F12.2]
- `pause` / `resume` (ADR-003 semantics, reminder coupling via
  `GoalReminderScheduler` seam — WorkManager in production, fake in tests),
  `extend` (+N days, shifts dated targets too), `markDone`, `cancel`, `edit`
  (targets/days/mask; mask edits reschedule reminders per F12.3).
- Schema v2→v3: `goals.pausedAt` + `goals.pausedDays` (additive, SQL defaults),
  migration registered; `ReminderDao.forGoal` added.

### B.2 — Finish-by-date + reading-day chips [F12.1][F12.2]
- Wizard mode chips: "In days" (with derived finish-date preview) / "By date"
  (Material3 DatePicker); `GoalEngine.finishByDate` ↔ `targetDaysBetween`
  round-trip keeps both representations consistent; mode switching cannot leak
  a stale date target.
- `createGoal` accepts `targetDateIso` and derives `targetDays`.

### B.3 — Goal detail screen [F12.2]
- Route `goal/{goalId}` in AppNavHost; goal cards navigate to it.
- Calculation card: days since start, pages read since start, reading days
  left, pages/day, minutes/day, ahead/behind — all from pure
  `GoalEngine.calculation` fed by real book progress.
- Actions: pause/resume, extend (+7 days), edit dialog (targets + shared
  `ReadingDaysPicker`), mark-done with confirm dialog.

### B.4 — Completion sheet [F12.2]
- Snapshot (`daysTaken`, `pagesRead`, `pausedDays`) captured at the done
  transition from repository state (not UI state) and shown in a
  `ModalBottomSheet`; shown only once, dismissible.

## Verification
- Pure tests: 10 new GoalEngine tests (finish-by-date round-trip, pause-aware
  pace incl. frozen horizon, negative-pause clamps, reading-during-pause).
- Repo tests: 10 GoalRepositoryTest cases on in-memory Room + fake scheduler
  (idempotent pause, span crediting on resume, extend guards, edit semantics).
- VM tests: 4 GoalDetailViewModelTest cases on the real repository stack
  (calculation exposure, done-summary capture, pause/resume round trip,
  extend) — async actions awaited through Room flows, not raced.
- Full gates: `./gradlew assembleDebug testDebugUnitTest lint --max-workers=1`
  → BUILD SUCCESSFUL; **218 tests, 0 failures** (core/model 154, core/data 49,
  document/pdf 9, feature/goals 4); lint 0 errors.

## Known gaps / decisions
- Pause semantics = ADR-003 (freeze-and-shift); reminders for DONE/CANCELLED
  goals are silenced permanently.
- Extend is a fixed +7-day step in the UI (named `EXTEND_DAYS_STEP`); arbitrary
  values remain possible through the repository API.
- Detail "minutes/day" uses the same words-per-page fallback + default WPM as
  the reader (`SessionRecorder.WORDS_PER_PAGE_FALLBACK`,
  `ReadingPace.WPM_DEFAULT`) — will improve automatically as those mature.

## Next-phase readiness
Wave C (library completion) unblocked: BookDetail route, GeneratedCover wiring,
collections/favourites CRUD.

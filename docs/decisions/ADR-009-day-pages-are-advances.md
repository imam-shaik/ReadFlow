# ADR-009: The day bucket counts page advances, not unique pages

## Status
Accepted (2026-10-03, Wave B / RP-064). Revisit if `daily_stats` gains a
day-level unique-page measure — that is the only route to the spec's wording.

## Context
Spec F10 (`docs/BUILD_PLAN.md`) states the reading-day rule as "≥ the smaller
of (goal minutes, 5 min) **or** ≥ 5 **unique** pages", and explains the
unique-page rule's purpose: a page counts as read when it was displayed
≥ 3 s and reached by forward navigation, "(prevents flip-through inflation)".

Four facts collided:

1. `DailyStat.pages` is fed `pagesSinceFlush`, and `ReaderViewModel` calls
   `sessionRecorder.pageAdvanced()` on **every** navigation — forwards *and*
   backwards (only `uniqueTracker.onPageShown(..., forward)` is
   direction-aware). The bucket therefore counts navigations: revisiting a
   page counts again.
2. `StatsEngine.merge`'s page parameter was named `addPages`, and
   `goalMet = GoalEngine.qualifies(activeMs, pages, goalMinutes)` judged that
   number without ever saying which pages it meant — the "ambiguous page
   semantics" of RP-064.
3. Unique pages already exist, but only **per session**: `UniquePages`
   (RP-052) → `reportUniquePages` → `SessionEntity.uniquePagesRead`, written
   when the session ends and surfaced by `SessionDao.observeBookTotals`
   (`SUM(uniquePagesRead) AS pages`).
4. The reading-day verdict is *re-derived* at read time from `DailyStat.pages`
   in three places (`GoalsViewModel` for the goal list and for the dashboard
   streak, `GoalDetailViewModel` for the detail screen), so any fix that only
   changes the stored `goalMet` would leave streaks and pace on the old
   semantics.

## Options considered

1. **Document the advance-based contract (chosen).** Rename the parameter to
   `addAdvancedPages`, write the split down where it is computed, pin it with
   tests, record the deviation here.
2. **Feed `goalMet` a unique measure at flush time** —
   `SUM(uniquePagesRead)` for the day plus the live session's count. Fixes the
   *stored* verdict only: the three read-side paths re-derive from `pages`, so
   streaks and goal pace would keep judging advances. Half a fix, plus an
   aggregate query on every flush.
3. **Store a day-level unique measure (`daily_stats.uniquePages`)** — the only
   complete fix: write-side folding per day, read-side replacement in all
   three `qualifies` call sites, a Room migration with backfill for existing
   days, and a `MigrationTest`. Correct end state, but it is data-layer work
   (schema, data safety, historical rows) inside a Wave B row whose gate is
   "stats tests"; rule 12 forbids expanding a contract row into a migration
   without a measured defect.

## Decision
- `StatsEngine.merge(addAdvancedPages: Int)` — the day bucket counts **page
  advances**, and `DailyStat.pages` keeps its schema/domain name.
- `goalMet` judges that same count; `GoalEngine.qualifies(pages)` documents
  what callers are expected to pass.
- Unique-page accounting stays session-level (`SessionEntity.uniquePagesRead`)
  and per-book (`observeBookTotals`); it is deliberately *not* folded into the
  day bucket.
- This ADR is the deviation record: F10's "≥ 5 unique pages" reading-day rule
  is not enforced at day level today.

## Consequences
- Navigating across five pages reaches the day's page bar even though no page
  was displayed for 3 s — the exact inflation F10's wording guards against.
  `merge_pagesAreAdvances_andGoalMetJudgesThatCount` pins it so nobody can
  mistake the current behaviour for spec conformance.
- Two "pages" meanings now coexist in the UI — advance-based day/week/month
  totals, unique-based per-book totals — and each is named at the place it is
  computed instead of hiding behind one word.
- `ReminderWorker`'s "goal already met today" skip and the goal-detail "today
  target met" flag read the stored verdict, so they inherit the advance-based
  approximation until the conformance row lands.
- **Conformance path:** add `daily_stats.uniquePages`, fold session uniques
  into it per day, switch the three read-side `qualifies(it.activeMs, it.pages)`
  call sites to it, migrate with backfill, and cover it with a
  `MigrationTest` — a data-layer row (Wave A) with its own evidence.

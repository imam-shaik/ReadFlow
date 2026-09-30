# Phase E — Reminders polish & deep links (F12.3–F12.5) — evidence

Date: 2026-09-30 · Branch: `master` · Plan: `docs/PRODUCTION_PLAN.md` v2.0 §1 Wave E

## What was built

### E.1 — `readflow://book/{id}` deep links (F12.4)
- `DeepLinks` (core/data): single source for scheme/host/pattern + `bookUri(id)`.
  The manifest filter carries a comment binding it to these constants; the drift
  risk is covered by a Robolectric test that resolves the **merged manifest**.
- Manifest: VIEW/DEFAULT/BROWSABLE intent filter, `scheme=readflow host=book`
  (no `autoVerify` — not a web link; exported-activity audit unchanged).
- `ReminderWorker`: notification content intent is now `ACTION_VIEW
  readflow://book/{bookId}` when the reminder has a book; plain launcher intent
  otherwise. singleTask + `onNewIntent` handling means a tap while running
  routes through `onNewIntent`, a cold start through `onCreate`.
- `DeepLinkBus` (app, mirrors `ImportIntentBus`): one-slot pending book id.
  `MainActivity` parses VIEW intents whose scheme+host match and posts the id.
- `AppNavHost`: READER composable gains `navDeepLink(uriPattern)` and a
  `LaunchedEffect` consumes a pending bus slot exactly once — gated on
  `onboardingDone` so a notification tap can never land behind the onboarding
  gate (it waits until the gate is passed, then navigates).

### E.2 — POST_NOTIFICATIONS polish (F12.3)
- Contextual request: the new Notifications pane offers "Allow notifications"
  (API 33+ runtime request; pre-33 shows the always-granted state honestly).
- Denied banner: when `notificationsGranted` is false the pane shows an
  error-coloured banner with a "Open system settings" button routing to
  `ACTION_APP_NOTIFICATION_SETTINGS` (EXTRA_APP_PACKAGE via DI-provided
  applicationId), falling back to the app-details screen on OEM builds that
  lack it. Both paths are `runCatching`-guarded.
- **Send test reminder**: `TestReminderNotifier` (core/data) posts a
  plainly-labelled ("Test reminder") notification on the SAME channel real
  reminders use, passing the same OS gating (permission + notifications
  enabled) and returning an honest `false` when the OS would suppress it —
  the pane reports POSTED vs SUPPRESSED accordingly, never pretending.
- The wizard's existing request flow (GoalsScreen) is unchanged.

### E.3 — Reminder-health UI (F12.5)
- `ReminderEngine.nextOccurrenceAfter(...)` (pure, test-first): the occurrence
  following a fire, for the fallback label when WorkManager holds no data.
- `ReminderHealthProvider` + `ReminderHealthSource` seam (core/data): combines
  `ReminderRepository.observeAll()` with per-reminder WorkManager work flows
  (`getWorkInfosForUniqueWorkFlow` → `WorkInfo.nextScheduleTimeMillis`, verified
  via javap against WorkManager 2.12.0). Emits `ReminderHealth(enabledCount,
  nextOccurrence, missedLastFire, notificationsGranted)`. The seam carries
  domain data (epoch millis) because `WorkInfo` cannot be faked.
- `missedLastFire` semantics: some reminder fired before (`lastFiredAt != null`)
  but no occurrence is enqueued — the worker's self-rescheduling chain broke
  (cleared app data, wiped work, boot gap).
- `ReminderChainRepairer`: re-books every enabled reminder through the same
  `GoalReminderScheduler` seam the creation flow uses (production binds the
  WorkManager scheduler), so repair == fresh schedule.
- Notifications pane rows: next reminder (formatted via injected `Clock`,
  `EEE dd.MM. HH:mm` named constant), active count, missed warning + "Repair
  schedule" action with a count snackbar, and the zero-reminders hint.
- `Clock` is now DI-provided (`AppModule`); `ReminderRepository.enabledOnce()`
  added for the repairer.

## How verified

- `./gradlew assembleDebug testDebugUnitTest lint --max-workers=1 --console=plain`
  → **BUILD SUCCESSFUL** (lint 0 errors; 1 pre-existing deprecation warning in :app).
- Tests: **277 unit tests, 0 failures** (Wave D closed at 257; +20):
  - `ReminderEngineTest` +4: `nextOccurrenceAfter` same-day slot, roll-to-next-day
    after the slot, weekday-mask skip, strictly-after semantics at the exact slot.
  - `ReminderHealthProviderTest` (new, 6): empty state, next-occurrence from the
    source, disabled reminders excluded, fired-but-nothing-enqueued → missed,
    earliest-across-reminders, repairer re-books only enabled through the seam
    (real Room + fakes, Robolectric sdk 34).
  - `DeepLinkManifestTest` (new, 4, in :app): **merged-manifest resolution** of
    `readflow://book/{id}` to MainActivity (`resolveActivity` MATCH_DEFAULT_ONLY),
    constants↔manifest shape parity, bus slot round-trip, URI shape. Required
    `testOptions.unitTests.isIncludeAndroidResources = true` in :app (Robolectric
    previously saw no manifest there).
  - `SettingsViewModelTest` +6 (23 total): test-fire POSTED/SUPPRESSED through a
    `TestReminderSender` fake, repair-count reporting, next-occurrence formatting
    against the fixed-clock zone, null formatting, settings-intent action.
- PR gate (rule 15): no new permissions (POST_NOTIFICATIONS already declared per
  ADR-002); deep links accept only our scheme+host and route to an exported
  activity that was already exported; test notifications carry no user content;
  health queries are reactive flows (no polling loops); repair reuses the
  existing scheduler (idempotent REPLACE policy); failure states are honest
  (SUPPRESSED, missed banner) rather than silent; strings in resources; a11y —
  banner uses colour AND text, buttons are labelled TextButtons.

## Known gaps

- "Next reminder" label when WorkManager HAS the job comes from
  `WorkInfo.nextScheduleTimeMillis`; the pure-math fallback
  (`nextOccurrenceAfter`) is used only when the pane shows no schedule — both
  paths tested, but their hand-off on a real device is a Wave H manual item.
- Deep-link navigation to a soft-deleted/purged book: the reader will fail to
  open it; the reader already surfaces typed errors (N10). An explicit
  "book gone" deep-link state is not built (recorded; low frequency).
- `ACTION_APP_NOTIFICATION_SETTINGS` fallback path (app details) is untested on
  OEM skins — device-matrix item for Wave H.
- Reminder-health combines one flow per enabled reminder (`combine`); fine for
  realistic reminder counts (<10) — revisit only if reminders ever scale.

## Next-phase readiness

Wave F (fixture corpus & graceful failure) can start: `fixtures/` corpus,
engine×malformed-input parameterized tests (N10), crash/kill-point sessions doc.
No code dependencies from Wave E remain open.

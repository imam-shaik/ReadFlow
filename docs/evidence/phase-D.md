# Phase D — Settings completion (F13) — evidence

Date: 2026-09-30 · Branch: `master` · Plan: `docs/PRODUCTION_PLAN.md` v2.0 §1 Wave D

## What was built

### D.1 — Settings IA (9+ named panes)
- `SettingsPane` enum: ROOT hub → APPEARANCE, TYPOGRAPHY, READING, GESTURES, SPEED,
  ANNOTATIONS, NOTIFICATIONS, PRIVACY, STORAGE, ACCESSIBILITY, ABOUT (+ LICENCES
  reached from About). Every pane has a resource-string title and a back affordance.
- New pane strings (`settings_pane_annotations`, `settings_pane_notifications`,
  `settings_pane_storage`, `settings_pane_typography`, `settings_pane_licences`) in
  `feature/settings/src/main/res/values/strings.xml`.

### D.2 — Typography (F4.5/F13)
- Single source of truth moved to the neutral engine payload:
  `TypographyValues.SUPPORTED_FONT_FAMILIES` (6 Readium-embedded families) and
  `FONT_SIZE_BASE_PERCENT` now live in `document/api/DocumentEngine.kt`;
  `ReflowEngine` consumes them (its private copies removed — no duplicate truth).
- `TypographyPane`: font-family dropdown (follow-the-book + 6 families), font-size
  slider (50–300 %, 5 % steps, commits on release, 100 % = unset), line-height and
  paragraph-spacing steppers (discrete steps), page-margins slider with −/+ nudge,
  justify and hyphenation switches, reset-to-publisher, live preview paragraph
  (size/line-height/alignment/margins react), and an honest "PDF pages stay as
  authored" note. Every range/step is a named constant (`TypographyRanges`).
- `SettingsViewModel.setTypeTypography(TypographyValues)` persists all seven keys
  through the existing `SettingsRepository` setters (JSON-encoded nullables).
- Reader wiring already in place from the pre-compilation work: `open()` applies
  stored typography on session creation, `setTypography` re-applies to the live
  session, `ReflowEngine` maps the payload onto Readium 3.3.0 `EpubPreferences`
  (verified via javap in the prior session), `buildInitialPreferences()` feeds
  `createFragmentFactory` so the first frame is already typeset.

### D.3 — Backup/restore UI (F13)
- `BackupGateway` seam in `feature/settings` (N6): the screen and tests see a 4-method
  interface; production binds `BackupManagerGateway` → `BackupManager` via
  `@Binds` in `SettingsBindings`. `BackupManager` itself is untouched.
- `StoragePane`: SAF `CreateDocument` export (name from
  `BackupManager.suggestedFileName()`), SAF `OpenDocument` import, progress rows,
  buttons disabled while work is in flight, merge/replace `AlertDialog` preview
  (createdAt/appVersion/books/annotations/mediaFiles) with the destructiveness of
  REPLACE stated in full, snackbar outcomes. Integrity hash remains enforced inside
  `BackupCodec.verify/extract` (double-stream verify → extract → atomic rename);
  the preview surfaces the manifest facts it certifies (counts + app version).
- `SettingsViewModel` backup state machine: `BackupUiState` (Idle/Exporting/
  Inspecting/ReadyToRestore/Restoring/Done/Error) with compareAndSet entry guards;
  typed failures map to string resources (`AppError.Corrupt` → corrupt,
  `Unsupported` → newer-version, `SaveFailed` → export-failed, `Io` → read-failed).

### D.4 — Onboarding + licences
- `OnboardingScreen` (feature/settings/feature/onboarding): 4 skippable pages
  (welcome / read-your-way / habit / control), HorizontalPager + LinearProgressIndicator,
  Skip and Get-started both write the same one-way flag (`OnboardingViewModel`).
- Gate: `AppNavHost(settings)` decides `startDestination` ONCE per composition
  (`rememberSaveable`) — onboarding → library via explicit `navigate(popUpTo inclusive)`
  on completion; no mid-flow graph rebuild. `MainActivity` passes the cached settings.
- Licences pane reads the three OFL texts from bundled assets
  (`feature/settings/src/main/assets/licenses/*.txt`, copied from `docs/licenses/`)
  on `Dispatchers.IO`, plus the software-licence summary string. The assets are
  tracked in VCS (verified `git check-ignore` — no ignore rule touches them), so
  the shipped OFL texts match `docs/licenses/` exactly.

## How verified

- `./gradlew assembleDebug testDebugUnitTest lint --max-workers=1 --console=plain`
  → **BUILD SUCCESSFUL in 6m 26s** (lint 0 errors; warnings unchanged, pre-existing
  Readium `ExperimentalReadiumApi` opt-ins in :document:reflow only).
- Tests: **257 unit tests, 0 failures** across 24 suites (was 228 at Wave C; +16
  new `SettingsViewModelTest`, +13 from Wave A/B/C suites not yet counted then).
  New module totals include:
  - `feature/settings` — first test suite in the module (17 tests): typography
    round-trips (7 keys, nulls = follow-the-book, fractional precision), font-set
    parity with the engine, backup state machine (export/inspect/restore success,
    typed errors, busy-guard, dismiss-without-restore, restore-without-preview
    no-op), onboarding flag, reader-theme round-trip.
  - Repository-level persistence verified against real DataStore under Robolectric
    (sdk 34), consistent with the repo's Room-on-Robolectric convention.
- Deep verification notes:
  - Settings screen a11y: every interactive element is a Material component with
    label text; switch rows pair label + control; sliders commit on release; the
    preview dialog's destructive action is colour- AND text-coded (not colour alone,
    N7). Rule 8: all new user-visible text is in strings.xml.
  - PR gate (rule 15): no new permissions; SAF only (user-chosen files, N9);
    backup I/O stays on Dispatchers.IO inside BackupManager; restore REPLACE runs
    in one Room transaction with a staged, hash-verified archive; no main-thread
    I/O added; licence asset reads are off-main.

## Known gaps

- On-device behaviour of the typography preview vs. Readium rendering is
  UNVERIFIED until the Wave H device matrix (no emulator on this machine) — same
  status as all Wave A runtime claims, recorded in final-gaps at release time.
- "Integrity hash shown" (plan D.3 wording): the manifest's SHA-256 is enforced
  by the codec but not displayed as a hex string in the dialog; preview shows the
  manifest facts (counts/version/date). Decision: display adds no user value and
  invites false assurance (unkeyed hash ≠ authentication, see BackupCodec kdoc) —
  revisit only if the owner wants it (ADR not needed; UX-recorded here).
- Notifications pane is intentionally a static honesty screen until Wave E lands
  E.2/E.3 (permission request, reminder-health rows) in that same pane.
- `BackupUiState.Error` keeps the failed operation's message until consumed by the
  snackbar dismiss; a second failure while the snackbar shows replaces it (Compose
  snackbar semantics, no queue) — acceptable, recorded.

## Next-phase readiness

Wave E (reminders polish & deep links) can start from a green tree:
E.1 `readflow://book/{id}` (nav deep link + manifest intent filter), E.2
POST_NOTIFICATIONS contextual request + denied banner + Test reminder button,
E.3 reminder-health rows in the now-existing Notifications pane.

# Phase 12 evidence — Settings, a11y, i18n readiness, backup (F13, §7.5)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 12 at `4cd5a09`. Landed through RECOVERY WS-14 + REMEDIATION Waves
> A/D/F instead of a single phase-12 agent run.

## Phase demanded

All settings, per-book overrides, licences screen, backup/restore,
accessibility audit + fixes, string extraction/RTL check. Exit: F13 AC
(backup→wipe→restore) green; a11y report.

## Status: ~55 % — settings + backup solid; the a11y report and RTL/i18n doc do not exist, sub-routes open

## Exists

- Settings: `feature/settings/.../SettingsScreen.kt` — 13 in-screen panes
  (Appearance, Typography, Reading, Gestures, Speed, Annotations,
  Notifications, Privacy, Storage, Accessibility, Licences, About) +
  `SettingsViewModel`; onboarding (`onboarding/{OnboardingScreen,OnboardingViewModel}.kt`).
- Backup/restore: `core/data/.../backup/{BackupCodec,BackupManager}.kt`
  (MERGE/REPLACE, sha256 reconciliation, staging, N3 guards — RP-009…015);
  Auto Backup whitelist scoped to DB+settings+annotations (RP-191);
  `BackupRulesTest` asserts wiring.
- Licences: `docs/licenses/{atkinsonhyperlegible-OFL,inter-OFL,literata-OFL}.txt`.
- Strings extracted to resources: 399 `<string>` entries across 8
  `strings.xml` (English-only `values/`).
- Tests: `BackupCodecTest`, `BackupManagerTest`, `SettingsBackupTest`,
  `SettingsViewModelTest`, `BackupRulesTest`.

## Missing / open

- **No accessibility audit report** — `docs/qa/accessibility-audit.md` and
  the whole `docs/qa/` directory are absent; every `a11y|TalkBack|RTL` hit in
  `docs/` is a requirement, never a finding. Code signals it would fail:
  `Role.` 0 uses, `stateDescription` 0 uses, 24× `contentDescription = null`
  in `feature/` (open: RP-141, RP-166, RP-186, RP-202, RP-203).
- **No i18n/RTL check doc**; no `values-*` locale dirs; string-sweep record
  absent.
- No §4.1 settings sub-routes (single `Routes.SETTINGS` composable; RP-205);
  diagnostics screen (RP-206).
- backup→wipe→restore never demonstrated on a device (unit tests only).

## Evidence pointers

- `docs/evidence/phase-D.md` (settings completion F13)
- `docs/evidence/phase-E.md` (reminders/deep links)
- `docs/evidence/remediation.md` (RP-191 …, Wave F RP-206/209/210)
- `docs/evidence/session-2026-09-25.md` (fonts/typography)

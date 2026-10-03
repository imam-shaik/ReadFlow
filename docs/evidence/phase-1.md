# Phase 1 evidence — Bootstrap & design system (HUMAN GATE on design)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 1 at `4cd5a09`. Landed through RECOVERY_PLAN WS-0/WS-2/WS-3 + REMEDIATION
> waves instead of a single phase-1 agent run.

## Phase demanded

Repo, Gradle catalog, 13 modules + dependency rule (§4.2), Hilt, navigation
shell (Library · Goals · Stats · Settings), theme + tokens + motion (§7.1),
component previews, CI with manifest guard, baseline lint/format, `docs/`
skeleton. Exit: app launches to empty Library, themes switch, CI green, owner
approves hero-screen designs.

## Status: ~75 % — modules/CI/design system in; no convention plugins, no format gate, no design sign-off record

## Exists

- `settings.gradle.kts` — all 13 §4.2 modules; `gradle/libs.versions.toml`
  pins every dependency with provenance comments; Gradle wrapper.
- Root `build.gradle.kts` — `checkModuleDependencies` task enforcing the §4.2
  dependency rule (also run in CI).
- CI (`.github/workflows/ci.yml`): build + test + lint, `:core:data:assembleAndroidTest`,
  `checkModuleDependencies`, `scripts/check-manifest.sh` for **debug and
  release**, licence-report upload.
- Design system: `core/ui/.../theme/{Theme,Typography,Fonts,Motion,StatusBarAppearance}.kt`,
  bundled fonts (literata ×2, inter, atkinson ×4), component library
  (`AnnotationRow`, `BookCard`, `Common`, `Dialogs`, `Pickers`, `ProgressComponents`).
- Nav shell: `app/.../AppNavHost.kt` with bottom nav + routes
  LIBRARY/BOOK_DETAIL/READER/ANNOTATIONS/SPEED/GOALS/GOAL_DETAIL/STATS/SETTINGS/ONBOARDING.
- Launcher icons, `docs/` skeleton (plans, decisions, evidence, licenses).
- App tests: `NonNegotiableSourceTest`, `DeepLinkManifestTest`,
  `DeepLinkValidationTest`, `BackupRulesTest`.

## Missing / open

- No convention plugins: `buildSrc/` and `build-logic/` both absent.
- No format gate: no ktlint/detekt/spotless, no `.editorconfig` (CI runs
  Android lint only; RP-183 still tracks formatting fixes).
- No screenshot tests (§8.1); previews present in only 10 files (RP-177,
  RP-210 open).
- Routes are string constants, not type-safe (RP-205 open).
- No nightly/GMD CI job, no licence-report *check* gate.
- No record of owner design sign-off (Phase 1's human-gate half).

## Evidence pointers

- `docs/evidence/session-2026-09-25.md` (WS-2 typography, WS-3 components)
- `docs/evidence/phase-D.md`, `docs/evidence/remediation.md` Wave F
- `docs/evidence/audit-2026-09-28.md` (#13 premium polish)

# Phase 13 evidence — Hardening

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 13 at `4cd5a09`. Landed — thinly — through REMEDIATION (N1/N2 guard
> RP-192, manifest guard in CI) + PRODUCTION_PLAN Wave G (not started) instead
> of a single phase-13 agent run.

## Phase demanded

Baseline profiles, macrobenchmarks, leak hunt, memory budgets, security
review (§7.3), fuzz/fixture expansion, crash-recovery tests (kill during
import/annotate/backup/crop/migration — edgecase §115), power-loss simulation
(§116), UI stress (§114), data-integrity/orphan tests (§75–77), storage-full
and cache-corruption paths (§67–68), 16 KB page-size verification, R8 rules
audit, APK size audit. Exit: all §7.4 budgets met or ADR-justified.

## Status: ~15 % — R8 + manifest/N1/N2 guards in; benchmarks, fuzz, security review, docs/qa all absent

## Exists

- R8 on: `app/build.gradle.kts` — `isMinifyEnabled = true`,
  `isShrinkResources = true`, `proguardFiles(default, "proguard-rules.pro")`;
  unsigned release APK builds (`assembleRelease` green, RP-192).
- `app/proguard-rules.pro` — 2 lines: a comment +
  `-keepattributes SourceFile,LineNumberTable` (no `-keep` rules at all).
- Security pieces: `scripts/check-manifest.sh` fail-closed for debug **and**
  release (CI-gated, RP-192), `NonNegotiableSourceTest` (N2 source scan),
  `DeepLinkManifestTest`, `DeepLinkValidationTest`, `BackupRulesTest`,
  zip-slip guards (`SafeZipReader`, `BackupCodecTest`), N3 path guards in
  `FileStore.deleteOwned` (RP-015) with guard tests.
- Not-yet-run release evidence: `assembleRelease` + release guard green
  locally; GitHub Actions executes on push.

## Missing / open

- No macrobenchmark module (`settings.gradle.kts` has none; zero greps for
  `macrobenchmark|baselineprofile|benchmark` in build files).
- No baseline-profile **source** (only R8-generated `.dm` artifacts); no
  `androidx.baselineprofile` plugin pinned.
- No LeakCanary, no fuzz tests (0 hits), no security-review document
  (PRODUCTION_PLAN G.2 not executed).
- `docs/qa/` absent: no §7.4 budget record, no device matrix, no 16 KB
  page-size verification notes, no leak-hunt log.
- R8 rules audit unperformed (no `-keep`s to audit, no shrinker mapping
  review recorded); no APK size audit, no ABI splits.
- No crash-recovery/power-loss kill-point tests (§115/§116), no UI-stress
  tests (§114), no storage-full/cache-corruption tests (§67–68); `fixtures/`
  corpus absent for expansion.

## Evidence pointers

- `docs/PRODUCTION_PLAN.md` §Wave G (G.1 UI stress, G.2 security review,
  G.3 perf budgets, G.4 a11y audit — all four open)
- `docs/RECOVERY_PLAN.md` §WS-15 (15.1…15.6, no status markers)
- `docs/MICRO_PHASES.md` MP-13.1…MP-13.7
- `docs/evidence/audit-2026-09-28.md` §"Production-gate checklist"
- `docs/evidence/remediation.md` §RP-192 (guards + release gate)

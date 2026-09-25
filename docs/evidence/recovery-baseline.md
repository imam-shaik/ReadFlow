# Recovery baseline — WS-0 evidence
**Date:** 2026-09-25 · Plan: `docs/RECOVERY_PLAN.md`

## WS-0.1 — Disk space
- Before: `C:` 401G/401G (**0 bytes free**) — the Gradle wrapper could not even extract; every build failed with "There is not enough space on the disk".
- Cause: stale Gradle wrapper distributions in `~/.gradle/wrapper/dists` (8.14-all, 8.14-bin, 9.3.1-all, 9.6.0-bin [corrupt partial], 9.7.1-bin). The project needs only 9.6.0.
- Action: removed the stale distributions (all re-downloadable caches). After: **6.8 GB free**.
- Note: 6.8 GB is workable but tight for AGP 9 + emulator images later — owner may want to free more.

## WS-0.2 — Baseline commit
- Branch `master` had **zero commits**; 128 files were uncommitted (loss risk).
- `git add -A` → commit `c4938a8` "chore: baseline snapshot — modular skeleton, data layer, stub engines (Phase 0-2 partial)".
- Also created `docs/RECOVERY_PLAN.md` (16 workstreams, step-by-step, traced to spec IDs) in the same state.

## WS-0.3 — Build/test baseline
Commands and results:

```
./gradlew assembleDebug testDebugUnitTest --no-daemon
→ BUILD SUCCESSFUL in 8m 58s (469 actionable tasks: 409 executed, 60 up-to-date)
```

Unit tests (JUnit XML from `core/model/build/test-results/testDebugUnitTest/`):
| Suite | Tests | Failures | Errors |
|---|---|---|---|
| GoalEngineTest | 5 | 0 | 0 |
| ReminderEngineTest | 6 | 0 | 0 |
| SpeedTimingTest | 6 | 0 | 0 |
| StatsEngineTest | 8 | 0 | 0 |
| **Total** | **25** | **0** | **0** |

## Environment fixes in the same pass
- `local.properties` pointed at non-existent `C:\Android\Sdk` → corrected to the installed SDK at
  `C:\Users\IMAM\AppData\Local\Android\Sdk` (detected via `ANDROID_HOME`; file is gitignored, machine-local).
- Earlier build warning "sdk.dir property ... Directory does not exist" — resolved by the above.

## Known-good baseline definition
From here on, every workstream in `docs/RECOVERY_PLAN.md` must leave the tree in at least this state:
`./gradlew assembleDebug testDebugUnitTest` green, 0 test failures, then commit (AGENTS rule 14).

## Next
- WS-2 (typography/fonts) and WS-3 (design system) — no engine gate needed.
- WS-1 (engine spikes → ADR-001) is the blocking HUMAN GATE for WS-4 (PDF text/EPUB/DOCX engines).

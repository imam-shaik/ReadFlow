# AGENTS.md — ReadFlow
You are building ReadFlow per `docs/BUILD_PLAN.md` (the spec). Follow it exactly.

## Working rules
1. Work phase by phase. Do not start phase N+1 until phase N's exit gate is green and evidence is in `docs/evidence/phase-N.md`.
2. Small commits, conventional messages, reference spec IDs (e.g. `feat(F9.6): undo delete [N3]`).
3. NEVER invent library versions/APIs. Look them up; pin in `gradle/libs.versions.toml`. Read the official docs/source for Readium, AndroidX PDF, Room, WorkManager, Compose before using them.
4. Non-negotiables N1–N10 are inviolable. If a task seems to require breaking one, stop and write an ADR.
5. Definition of Done (spec §9.3) applies to every feature. No stubs, no `TODO()`, no commented-out code, no unused dependencies.
6. Build after every meaningful change (`./gradlew assembleDebug testDebugUnitTest lint`). Fix warnings you introduce.
7. Pure logic (GoalEngine, Progress, Streak, SpeedTiming, Tokenizer, Numbering) is written test-first in pure Kotlin modules.
8. UI: state hoisting, immutable UiState, one ViewModel per screen, previews for every component, strings in resources, a11y semantics on every interactive element.
9. Never touch or delete user files outside app-private storage. Never add permissions without an ADR.
10. Record uncertainties/decisions in `docs/decisions/ADR-nnn.md`. Ask the human only at HUMAN GATES.
11. At the end of each phase output: what was built, how verified (commands + results), known gaps, next-phase readiness.
12. **Never rewrite working architecture to make the current task easier.** Before modifying code: inspect existing architecture → identify affected modules → identify existing interfaces → preserve public contracts → smallest correct change → run relevant tests → full tests before completion. Never silently remove functionality; never replace a working document engine without explicit approval; never add a dependency without explaining why (imp eng §109).
13. **No magic numbers** — every constant is a named, documented config value (edgecase §123). No hardcoded device dimensions, dates, page counts, or reading speeds (edgecase §124–127).
14. **Git:** `main` / `develop` / `feature/*` / `fix/*`; conventional commits referencing spec IDs; commit after every completed milestone — never accumulate 200 uncommitted changes (imp eng §110).
15. **PR gate — answer before every PR (edgecase §131):** data safety (can this lose a book/progress/annotations/modify originals/orphan data?), performance (main-thread I/O? unbounded memory? excess recomposition/writes?), document correctness (PDF/EPUB/DOC/DOCX + malformed input?), lifecycle (process death/rotation/background/reboot?), security (untrusted docs? archive escape? private content logged or sent anywhere?), UX (failure/empty/offline/permission-denied/reversible?), testing (what test proves this? what edge case is missing?). If any answer is unknown, the work is NOT finished.

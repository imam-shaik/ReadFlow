# Phase 5 evidence — EPUB reader (F4, F6-reflow)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 5 at `4cd5a09`. Landed through RECOVERY_PLAN WS-8 + REMEDIATION Wave C
> instead of a single phase-5 agent run.

## Phase demanded

Readium host, positions, preferences+themes, TOC, restore, progress,
word-count indexing worker. Exit: F4 ACs.

## Status: ~60 % — host, positions, indexing and tests in; no EPUB fixture corpus; WebView hardening (N1) and leak fixes open

## Exists

- Engine/host: `document/reflow/.../{ReflowEngine,ReflowReaderFragment,ReflowReaderFragmentHost}.kt`,
  `document/api/.../{DocumentEngine,ReaderFragmentHost}.kt`.
- Readium `3.3.0` pinned (`gradle/libs.versions.toml`, with an explicit note:
  "3.4.0 pending ADR-001 evaluation").
- Word-count indexing: `app/.../DocumentBookIndexer.kt` +
  `core/data/.../worker/{BookIndexer,BookIndexWorker,IndexScheduler}.kt`.
- Tests: `ReflowHighlightRestoreTest`, `ReflowTextWindowTest`, `ReflowTocTest`,
  `ReflowLocationAfterTokensTest`.

## Missing / open

- **No EPUB fixture corpus** — `document/reflow/src/test/` has no
  `resources/` (no broken-OPF/RTL/fixed-layout fixtures; §8.2 unmet).
- WebView hardening `blockNetworkLoads` (RP-082 — N1/§7.2 security item),
  fragment uninstall leak (RP-080), static `pendingSession` leak (RP-081),
  typed password/DRM errors (RP-083).
- No kill/restore-locator instrumented test; "font change → kill → reopen same
  locator" never device-verified.

## Evidence pointers

- `docs/evidence/audit-2026-09-28.md` (#14 EPUB/DOC verified code+tests)
- `docs/evidence/remediation.md` Wave C
- `docs/evidence/phase-D.md` (settings driving Readium preferences)

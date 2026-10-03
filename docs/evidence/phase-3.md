# Phase 3 evidence — Import, library, thumbnails (F1, F2)

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 3 at `4cd5a09`. Landed through RECOVERY_PLAN WS-6 + REMEDIATION Waves
> C/E instead of a single phase-3 agent run.

## Phase demanded

SAF import pipeline (WorkManager), hashing/dedupe, sniffing, safety limits,
metadata, thumbnail generator (PDF/EPUB/generated), library UI (grid/list/
sort/filter/search/multi-select), book detail, remove flow, "Open with/Share
to". Exit: F1/F2 ACs pass; N2/N3 tests pass; mixed-batch import test.

## Status: ~70 % — pipeline and UI in; several F1/F2 ACs and the N3 instrumented test still open (Wave E)

## Exists

- Import: `core/data/.../importer/{BookImporter,FileSniffer,ImportIntentBus}.kt`,
  `worker/{ImportWorker,IndexScheduler,BookIndexWorker,BookIndexer,BookCoverRegenerator}.kt`;
  size cap + free-space gate + orphan sweeper (RP-002/003 DONE).
- Covers/thumbnails: `app/.../CoverGenerator.kt`, `core/data/.../files/GeneratedCover.kt`,
  `app/.../DocumentBookIndexer.kt`.
- UI: `feature/library/.../{LibraryScreen,LibraryViewModel,BookDetailScreen,BookDetailViewModel}.kt`
  (77 strings).
- Manifest VIEW/SEND/SEND_MULTIPLE share filters.
- Tests: `BookImporterTest`, `FileSnifferTest`, `ImportWorkerTest`,
  `ImportWorkInfoTest`, `IndexSchedulerTest`, `StorageSweeperTest`,
  `FileStoreTest`, `DaoTest`, `BookRepositoryCollectionsTest`,
  `LibraryFilterTest`.

## Missing / open

- N3 instrumented hash test (RP-178; blocked on device/emulator + androidTest).
- Wave E AC gaps: continue-reading (RP-154), multi-select→collection (RP-155),
  skeletons (RP-164), progress bar on cards (RP-165), import summary (RP-171),
  collection CRUD UI (RP-172), search debounce (RP-168), previews (RP-177),
  cover format/spec (RP-163).
- No mixed-batch import test; "thumbnails ≤ 3 s" never device-verified.

## Evidence pointers

- `docs/evidence/audit-2026-09-28.md` (issues 1, 2, 3, 11)
- `docs/evidence/phase-C.md` (library completion)
- `docs/evidence/session-2026-09-25.md` (WS-6.1)
- `docs/evidence/remediation.md` Wave E (RP-145…188)

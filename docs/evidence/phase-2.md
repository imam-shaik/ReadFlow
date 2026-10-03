# Phase 2 evidence — Data layer

> Status stub created 2026-10-03 (RP-194). Honest inventory vs BUILD_PLAN §9.2
> Phase 2 at `4cd5a09`. Landed through RECOVERY_PLAN WS-5 + REMEDIATION Wave A
> (RP-001…030) instead of a single phase-2 agent run.

## Phase demanded

Room schema (§5) + migration tests, DataStore settings, repositories,
app-private file store (atomic writes), numbering query/tests, soft-delete +
purge worker. Exit: DAO/migration tests green; numbering unit tests green.

## Status: ~90 % — most complete phase; on-device migration run and schema-diff CI gate still missing

## Exists

- Room: `core/data/.../local/{ReadFlowDatabase,Entities,Daos}.kt`; exported
  schemas `core/data/schemas/.../ReadFlowDatabase/{1,2,3,4,5}.json`.
- DataStore: `SettingsRepository`, `SettingsBackup`.
- Repositories: `BookRepository`, `AnnotationRepository`, `GoalRepository`,
  `ReminderRepository`, `SessionRecorder`, `ReminderHealthProvider`,
  `ReminderChainRepairer`, `ReminderScheduler`.
- App-private atomic file store: `core/data/.../files/{FileStore,StorageSweeper,GeneratedCover}.kt`.
- Pure numbering: `core/model/.../AnnotationNumbering.kt`.
- Purge workers: `AnnotationPurgeWorker`, `BookPurgeWorker`.
- Unit tests: `DaoTest`, `DowngradeTest`, `FileStoreTest`, `StorageSweeperTest`,
  `AnnotationRepositoryTest`, `BookRepositoryCollectionsTest`,
  `GoalRepositoryTest`, `SessionRecorderTest`, `SettingsBackupTest`,
  `AppModuleTest`; pure `AnnotationNumberingTest`, `ProgressMathTest`.
- Instrumented: `core/data/src/androidTest/.../MigrationTest.kt` (the repo's
  only `androidTest` source set; compiles in CI, never executed on a device).

## Missing / open

- No schema-diff check in CI (§8.1 requires it; CI only compiles `assembleAndroidTest`).
- Migration tests never run on an emulator/device (RP-004 evidence says so
  honestly; RP-178's N3 instrumented hash test also blocked on this).
- Downgrade path is refuse-to-open (RP-017) — intentional, documented.

## Evidence pointers

- `docs/evidence/phase-A.md` (Wave A table, RP-001…030 all green)
- `docs/evidence/remediation.md` §"Wave A — core:data"
- `docs/evidence/session-2026-09-25.md` (WS-5)

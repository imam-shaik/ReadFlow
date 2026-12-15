# Phase 15 evidence — Versioned object foundation (F14.1, D19, ADR-013)

> Status: **COMPLETE** — the versioned object foundation passed its model,
> persistence, backup, migration, capability, Annotation Center, lint, and
> original-file integrity gates. This phase adds persistence and contracts
> only; it does not expose an unfinished authoring UI.
>
> Date: 2026-12-15
> Baseline: `master` at `6dc9b34`
> Phase commits: `30a1110` (pure model), `d1339b2` (Room, backup, and media
> persistence), `b64284a` (capability contract), `3cbbf2e` (Annotation Center
> mapping), `2f822de` (full migration chain), `6e2bd64` (truthful reflow
> capabilities), `b1cd73f` (write guards), and `cf9cdd5` (restore conflict
> preservation)
> Governing decisions: ADR-013, ADR-014
> Clean-room boundary: `docs/evidence/noteshelf-clean-room-2026-12-14.md`

## Phase demanded

BUILD_PLAN §9.2 requires the pure-Kotlin object envelope and variants,
transform maths, hit testing, bounds, deterministic z-order, a non-destructive
legacy-ink adapter, an additive Room v7 migration and repository contracts,
versioned backup handling, nested-media lifecycle and migration tests, and
capability-contract scaffolding.

Exit requires model tests for version round-trip, unknown-version preservation,
and legacy equivalence; a green v6 → v7 migration and backup round-trip; no
regression to an existing annotation contract; and recorded evidence.

## What was built

### Pure authoring model

- `AnnotationObjectEnvelope` is a numeric, versioned envelope with stable
  object ids and typed stroke, shape, typed-text, image, and sticker variants.
- Explicit transforms, pressure/opacity/style properties, partial segment
  erase state, bounds, hit testing, and deterministic z-order live in pure
  Kotlin (`core/model/.../annotation/`).
- Unknown newer schema versions are reported as unsupported rather than
  decoded as version 1. Malformed JSON is a recoverable invalid result.
- `LegacyInkAdapter` maps existing `PdfAnchor.ink` into the new in-memory
  representation without changing the anchor or rewriting the legacy row.
- The pure model and its test-first coverage are in commit `30a1110`.

### Room v7 and repository contracts

- `AnnotationType.OBJECT` identifies one authoring group and therefore one D9
  display number, regardless of the number of objects inside it.
- Room v7 adds nullable `annotations.objectPayloadJson`; `anchorJson` remains
  the document-location contract. `MIGRATION_6_7` is additive and registers
  `NULL` for pre-existing rows without changing legacy ink bytes.
- `AnnotationRepository` adds create/read/update object-group contracts and a
  read-through legacy adapter. The generic update path updates ordinary fields
  only and never writes the payload column; `updateObjectGroup` is the only
  replacement path and rejects a missing, unsupported, malformed, or oversized
  payload before writing.
- Object-payload replacement uses a compare-and-set DAO update. A restore that
  commits between the repository read and write makes the replacement fail
  instead of overwriting the newly restored payload with stale bytes.
- The domain model and JSON annotation export carry the raw payload verbatim,
  so a malformed or newer payload remains recoverable and exportable.

### Backup format v2

- The `.readflowbackup` format version is now 2. New manifests always state
  `version: 2`, so an older build refuses the archive instead of attempting
  to interpret it.
- Version 1 archives remain readable, including legacy manifests that omitted
  the `version` field. A present but invalid version is rejected.
- Version 2 supports nested, portable media paths while retaining the
  existing archive hash, entry/size caps, staging, and atomic-publish rules.
- Restore preserves unsupported payload text and does not rewrite legacy
  `PdfAnchor.ink`.

### Nested app-private media lifecycle

- New object media uses validated relative references beneath the app-private
  `annotations/` directory. References may be nested, but absolute paths,
  traversal, malformed segments, dotfiles, over-depth paths, and canonical
  escapes are rejected.
- Book removal, annotation purge, and backup replace are shared-reference
  aware: a file is removed only when no remaining supported annotation owns
  it. Unsafe paths are never deleted.
- A malformed, unsupported, oversized, or missing object payload has unknown
  media ownership because its layout may name any app-private media file.
  Purge and book removal therefore retain potentially owned media, and restore
  does not overwrite an existing media file while such a payload survives.
- Restore media publication is failure-atomic. Staged media is published
  inside the Room transaction and before the row writes: every file is copied
  to a sibling temporary file, fsynced, and moved over the live target with an
  atomic rename. The previous bytes stay in a sibling rollback copy until the
  transaction commits, so a failed copy, a failed row write, or a failed
  commit restores the exact previous bytes. A failed rollback keeps its copy
  on disk instead of deleting the only remaining copy of the old content.
- A same-id conflict that preserves the local object payload keeps the live
  media bytes that payload owns: the discarded incoming layout may still own
  any staged file, so restore does not replace an existing live file in that
  case. New files that do not exist yet are still published.
- The storage ceiling is checked twice: once on the incoming rows and once on
  the final conflict-resolved rows, before any purge or write. A preserved
  oversized local payload is therefore rejected before it can reach Room.
- Unsupported payload versions are never guessed at for media extraction;
  their raw payload is preserved, but references whose layout this build does
  not understand are not inferred.
- Supported payloads are capped at 512 KiB UTF-8. A recoverable oversized row
  may occupy up to 1 MiB, while a larger restored payload is rejected before
  the Room transaction because Android could not read it back through its
  CursorWindow. The limit is measured in UTF-8 bytes, and the boundary is
  covered with multibyte text.

### Capability and Annotation Center foundations

- `document:api` publishes an immutable `AnnotationCapabilities` contract.
  Every capability defaults to false, and existing `DocumentSession`
  implementations receive the deny-all default without source changes.
- Construction-time dependency invariants prevent a dependent authoring tool
  from being advertised without a coordinate surface that can honor it.
- The Annotation Center has an explicit `OBJECT` label, filter, and icon, and
  raw object payloads are included in JSON export.
- Missing, malformed, newer-schema, and oversized object payloads remain
  visible and exportable as clearly labelled read-only rows. The core codec
  owns the classification; the UI supplies accessible, distinct explanations
  and does not reinterpret or rewrite the raw payload.
- Payload classification is hoisted into immutable `AnnotationsUiState` and
  runs off the main thread. A legacy `IMAGE` row that carries an object
  payload is judged by that payload without hiding its independent capture
  preview.

## Review findings closed

The first green gate exposed four architecture/data-safety findings. The
closing change resolves each one rather than merely documenting it.

| Finding | Resolution | Exact proof |
|---|---|---|
| Unsupported object data could be written through an update path | The codec and both repository create/update paths reject every schema version other than version 1 before persistence; failed updates preserve payload, anchor, and timestamp. | `AnnotationObjectModelTest.encoding rejects every schema version other than version one`; `AnnotationRepositoryTest.updateObjectGroup_rejectsUnsupportedSchemaAndPreservesTheExistingRow`. |
| Media-path validation had drifted between payload and file ownership | `core:model` owns one canonical relative-reference validator; the data layer delegates to it for ownership, backup, and restore. | `AnnotationMediaReferenceTest`; `AnnotationMediaFilesTest`; the shared hostile-path corpus. |
| Backup restore could downgrade a local object payload | The same-id MERGE/REPLACE policy preserves unsupported/malformed local bytes and permits supported-to-supported replacement only. | `BackupManagerTest` same-id unsupported/malformed/absent cases plus the conflict matrix. |
| Unusable payloads were not surfaced safely in the Annotation Center | Any row carrying a payload is classified through the core codec; missing, malformed, unsupported, and oversized states have distinct visible and TalkBack explanations. Legacy capture previews remain independent. | `AnnotationsObjectPayloadReadOnlyTest`; `ObjectPayloadReadOnlyTest`; `AnnotationObjectModelTest.oversized raw payload is bounded and preserved without parsing`. |
| Unknown payload ownership was treated as permission to delete media | Ownership classification is conservative: malformed, unsupported, oversized, and missing object payloads block destructive media cleanup, and restore cannot overwrite existing media while such a payload survives. | `AnnotationMediaFilesTest.unreadable object payload has unknown media ownership`; `AnnotationPurgeWorkerTest.media owned by an unknown future payload survives purge`; `BookRepositoryAnnotationMediaTest.media owned by an unknown future payload survives book removal`; `BackupManagerTest.merge_sameId_unsupportedLocal_supportedIncoming_doesNotOverwriteLocalMedia`. |
| A missing `OBJECT` payload could still be replaced | The missing payload is read-only in both the Annotation Center and repository contract. The explicit legacy `IMAGE` ink adapter remains the compatibility path. | `AnnotationRepositoryTest.updateObjectGroup_rejectsMissingObjectPayload`; `AnnotationsObjectPayloadReadOnlyTest.missingPayload_isVisibleAsReadOnlyWithAMissingDataExplanation`. |
| A concurrent restore could race a payload read/write | Generic updates never write the payload column, and object replacement is a compare-and-set update against the validated payload and row type. | `AnnotationRepositoryTest.updateObjectGroup_compareAndSet_doesNotOverwriteConcurrentRestore`. |
| Capability dependencies were stricter than the written contract | ADR-014 now states that transforms and lasso selection additionally require object selection, matching the constructor invariant and tests. | `AnnotationCapabilitiesTest`; ADR-014 §3a. |
| Restore could replace media that a preserved local payload owns | A same-id conflict that keeps the local payload also keeps the live media bytes; the discarded incoming layout may own any staged file, so existing live files are not replaced. | `BackupManagerTest.merge_sameId_supportedLocal_malformedIncoming_doesNotOverwriteLocalMedia`. |
| Media publication was not failure-atomic with the database | Staged media is published inside the transaction (temporary file, fsync, atomic rename) with a rollback copy of the previous bytes; a failed copy or row write restores the previous bytes and the rows. | `RestoreMediaPublisherTest` (5 cases); `BackupManagerTest.restore_databaseFailure_rollsBackPublishedMedia`. |
| The restore size preflight ignored the final conflict-resolved rows | The ceiling is checked again on the final rows inside the transaction, before any purge or write, so a preserved oversized local payload is rejected. | `BackupManagerTest.merge_sameId_oversizedLocalPayload_isRejectedBeforeChangingRows`; `BackupManagerTest.replace_sameId_oversizedLocalPayload_isRejectedBeforePurgingRows`. |
| The payload byte limit was only proven with ASCII text | The UTF-8 boundary is now covered with multibyte text below, at, and above the supported and storage ceilings. | `AnnotationObjectModelTest.payload limit counts UTF-8 bytes and not characters`; `payload exactly at the UTF-8 byte limit is still parsed`; `storage limit counts UTF-8 bytes and not characters`. |
| The capture/read-only row test only proved that a semantics node existed | The row now points at a real PNG fixture in app-private storage, the fixture is asserted to be decodable, and the test observes the real Coil load result through an injected loader. | `AnnotationsErrorStateTest.legacyCaptureAndUnreadablePayload_areBothVisibleAndAccessible`. |
| Two ownership APIs had no caller | The dead `allObjectPayloads` DAO query and `remainingObjectPayloads` repository method were removed; the ownership-row query remains the single source of truth. | `AnnotationDao.allObjectOwnershipRows`; `AnnotationRepository.remainingMediaOwnershipRows`. |

The follow-up reviews also closed the update-path coverage, legacy-`IMAGE`
classification, main-thread JSON work, oversized-payload, all-non-v1 schema,
MERGE/REPLACE integration, impossible-capability, unknown-media-ownership,
missing-payload, compare-and-set, backup-size-preflight, restore-media
collision, failure-atomic publication, UTF-8 boundary, dead-API, and
capture-fixture gaps recorded above.

## Verification

### Commands and results

| Command | Result |
|---|---|
| `.\gradlew.bat --no-daemon assembleDebug testDebugUnitTest lint` on the clean pre-Phase-15 `master` baseline (`6dc9b34`) | **PASS** — 772 actionable tasks, 6m 26s. This established the green baseline required before starting Phase 15. |
| `.\gradlew.bat --no-daemon :core:model:testDebugUnitTest :core:data:testDebugUnitTest :feature:annotations:testDebugUnitTest :document:api:testDebugUnitTest` | **PASS** — 124 actionable tasks, 1m 9s. Model, Room/repository, backup/media, capability, and Annotation Center suites are green on the final tree. |
| `.\gradlew.bat --no-daemon :core:data:testDebugUnitTest --tests "com.example.readflow.data.repository.AnnotationRepositoryTest"` after the final payload-guard change | **PASS** — 52 actionable tasks, 1m 36s. |
| `.\gradlew.bat --no-daemon :core:data:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.example.readflow.data.local.MigrationTest"` | **PASS** — 7 tests, 0 failures/errors/skipped on device `6ae10d78` (Android 14), including the complete v1 → v7 chain. The v6 → v7 case proves the legacy row is preserved and `objectPayloadJson` is `NULL`. Report: `core/data/build/outputs/androidTest-results/connected/debug/TEST-23043RP34I - 14.xml`. |
| `adb -s 6ae10d78 install -r -t core\data\build\outputs\apk\androidTest\debug\data-debug-androidTest.apk` followed by `adb -s 6ae10d78 shell am instrument -w -r -e class com.example.readflow.data.n3.N3OriginalsUntouchedTest com.example.readflow.data.test/androidx.test.runner.AndroidJUnitRunner` | **PASS** — 2 tests, 0 failures. The original file's SHA-256 remains unchanged after import, annotation, export, annotation deletion, book removal, and duplicate re-import. |
| `.\gradlew.bat --no-daemon assembleDebug testDebugUnitTest lint` after all Phase 15 code changes | **PASS** — 772 actionable tasks, 1m 53s on the final incremental run; 1,141 unit tests across 13 modules, 0 failures, 0 errors, 0 skipped; lint completed with 0 errors. The app lint report contains 11 pre-existing warnings in unrelated manifest/dependency/cover-generator code. |
| `git diff --check` | **PASS** — no whitespace errors (CRLF line-endings from Windows are accepted). |

### Load-sensitive test observations

Two earlier aggregate attempts exposed unrelated, load-sensitive test races:

- `Rp150JumpPulseTest.reflowRowTapAfterReady_flashesTheLocator_thenStopsFlashing`
  missed its timing deadline once. The test passed when rerun alone.
- `AnnotationsErrorStateTest.unsupportedState_keepsTheErrorTitle_andShowsItsReason`
  observed a closed in-memory SQLite connection pool once during teardown. The
  test passed when rerun alone.

No reader or Annotation Center production behavior was changed for either
observation. The final aggregate gate above passed in one run after all Phase
15 changes, including the payload-ownership guard.

### Acceptance-criteria checklist

- [x] **Typed versioned envelope and all object variants round-trip.** Proven
      by `AnnotationObjectModelTest.supported envelope round trips every object
      variant`.
- [x] **Unknown newer versions are preserved, not decoded as version 1.**
      Proven by the unsupported-version model and repository tests; raw JSON is
      retained in the row and in JSON export.
- [x] **Malformed payload never crashes and remains recoverable/exportable.**
      Proven by model decode tests, repository read tests, the write guard, and
      `AnnotationExportTest.json_export_preserves_raw_object_payload_verbatim`.
- [x] **Legacy ink is equivalent and non-destructive.** Proven by the legacy
      adapter geometry test and
      `AnnotationRepositoryTest.legacyInk_isReadThroughAdapter_andCanReceiveNewPayloadWithoutAnchorRewrite`.
- [x] **Transforms, hit testing, bounds, partial erase, and ordering are pure
      and deterministic.** Proven by `AnnotationObjectModelTest` geometry,
      erased-segment, topmost-hit, and bring-to-front/send-to-back cases.
- [x] **Room v6 → v7 migration is additive.** Proven on-device by
      `migrate6To7_preservesLegacyAnnotation_andAddsNullObjectPayload`; the
      exported v7 schema is committed at
      `core/data/schemas/com.example.readflow.data.local.ReadFlowDatabase/7.json`.
- [x] **One authoring group has one D9 number.** Proven by
      `AnnotationRepositoryTest.objectGroup_isOneRowAndOneGlobalNumber_evenWithManyObjects`.
- [x] **Supported object payloads round-trip through backup; v1 remains
      readable; unsupported payload text survives restore.** Proven by
      `BackupCodecTest` and `BackupManagerTest`, including v1-without-version,
      nested media, stale-file replacement, and unsupported-payload cases.
- [x] **Nested media is portable and traversal-safe.** Proven by
      `AnnotationMediaFilesTest`, codec traversal/dotfile tests, shared-media
      book-removal tests, and purge-worker tests.
- [x] **Capability contract is truthful by default and rejects impossible
      dependencies.** Proven by `AnnotationCapabilitiesTest`: every capability
      defaults to false, the session default is deny-all, one opt-in does not
      enable unrelated capabilities, and a dependent tool cannot be enabled
      without its coordinate surface.
- [x] **Unusable object payloads are visible, accessible, and recoverable.**
      Proven by `AnnotationsObjectPayloadReadOnlyTest` and
      `ObjectPayloadReadOnlyTest` for missing, malformed, unsupported, and
      oversized payloads, including legacy `IMAGE` rows and independent capture
      previews.
- [x] **Existing annotation contracts do not regress.** Proven by the final
      aggregate build, unit, and lint gate and by the existing Annotation
      Center, reader, speed-reading, export, and N1/N2 source-scan suites.
- [x] **Phase 15 evidence is recorded.** This file.

## PR gate

### Data safety

- The change adds a sidecar column and app-private media; it never writes to
  the user's picked document. Original-file ownership and deletion guards are
  unchanged.
- The v6 → v7 migration is additive and does not rewrite legacy ink.
- Unsupported/malformed/oversized payload text is retained byte-for-byte. The
  generic update path never writes the payload column, and `updateObjectGroup`
  refuses missing or unusable data and uses a compare-and-set replacement.
- Backup restore remains hash-verified and transactional; media publication
  happens only after staged verification. A payload over the 1 MiB storage
  ceiling is rejected before the transaction and again on the final rows, and
  unknown ownership — or a same-id conflict that preserved the local payload —
  prevents staged media from overwriting an existing local file.
- Restore media publication is failure-atomic: a failed copy, a failed row
  write, or a failed commit restores the previous media bytes, so a row never
  points at unpublished or partially replaced media. A failed restore keeps
  the staged archive, so re-importing the same backup converges.
- Book/annotation cleanup is shared-reference aware and refuses paths outside
  app-private storage. Unknown object ownership blocks destructive media
  cleanup. Failure to delete leaves an orphan rather than losing a
  still-referenced or potentially owned file.

### Performance

- Geometry, ordering, validation, and adapter logic are pure and do not
  perform I/O or allocate unbounded work queues.
- No rendering loop, gesture listener, or authoring surface was added in this
  foundation phase.
- Annotation Center payload interpretation runs off the main thread. The codec
  rejects supported payloads over 512 KiB UTF-8 before parsing them, and
  restore rejects raw payloads over the 1 MiB CursorWindow-safe ceiling before
  mutating Room.
- Backup media remains streamed; nested paths do not materialize file bytes.
  Reference scans run only on explicit backup/purge/book-removal paths, not in
  the reader hot path.
- No new dependency, model download, or runtime network path was introduced.

### Document correctness

- The existing PDF/Readium/DOCX engines remain authoritative and unchanged;
  Phase 15 does not replace either engine.
- The object model uses normalized PDF page geometry. EPUB/DOCX locator
  attachment is specified in ADR-014 but intentionally not implemented before
  Phase 17.
- Legacy `PdfAnchor.ink` remains readable and is never silently converted.
- Malformed and foreign JSON is handled as data, not as an instruction or an
  executable payload.

### Lifecycle

- Object groups are persisted in Room, so a future authoring session can
  restore them after process death without relying on in-memory undo state.
- The v7 migration and backup replacement paths are transaction-scoped;
  file deletion occurs after the corresponding database commit. Restore media
  publication happens inside that transaction and rolls the previous bytes
  back when the transaction fails.
- Purge retains the existing 24-hour undo window and now removes nested
  object media only when no surviving row owns it.
- This phase introduces no transient Compose/ViewModel state, so it adds no
  new rotation or background/reboot state to restore.

### Security

- No permission, manifest component, dependency, or network capability was
  added. The diff contains no `INTERNET` permission and no new URL, logging,
  or `TODO()` use.
- Object-media references are relative, syntactically constrained, and
  canonical-path checked beneath the app-private annotations root. Backup
  archive names use the same validation and retain the existing size/hash
  guards.
- Unknown payload layouts are not guessed at, which avoids attaching files
  based on an unverified interpretation. Cleanup is conservative rather than
  destructive when ownership is unknown, and restore never overwrites an
  existing file while an unknown owner survives.
- Raw payload is exported as JSON data and is not logged or sent anywhere.

### UX

- No authoring control is exposed before an engine can honor it: the
  capability set denies everything by default, and no engine opts in during
  Phase 15.
- The Annotation Center maps the new group type to a labelled, colour-independent
  icon and filter without changing existing row numbering.
- Missing, malformed, and unsupported object payloads remain visible in the
  Annotation Center with distinct visible and TalkBack read-only explanations.
  Missing-media placeholders and object editing remain owned by the later
  vertical slices, so no dead authoring control is shipped.

### Testing

- Pure model, repository, backup codec/manager, media path/lifecycle, purge,
  capability, export, and Annotation Center type-label tests cover the new
  contracts and hostile inputs.
- The migration test ran against a real Android 14 device, not only a JVM
  substitute.
- The final gate ran 1,141 unit tests with no failure, error, or skipped test,
  then completed lint.
- Remaining product-level process-death, gesture, missing-media, and export
  rendering acceptance criteria belong to Phase 16 and are listed below rather
  than being claimed by this foundation phase.

## Known gaps and risks for the next phase

1. **No authoring UI yet.** Pen/highlighter/eraser input, partial-erase
   gestures, bounded undo/redo, lasso, transforms, shape/text/media insertion,
   object rendering, and PDF object export are Phase 16 work.
2. **No media import/write path yet.** Phase 15 validates, stores, backs up,
   and cleans relative references; the Photo Picker/camera import, EXIF
   stripping, downscaling, and sticker catalog are not implemented.
3. **Capability wiring is scaffolding only.** The contract now rejects
   impossible dependent combinations, but no PDF/Readium engine advertises an
   authoring capability yet, and the reader palette is not derived from the
   contract until Phase 16.
4. **Unknown-version media is deliberately conservative.** Raw payload is
   preserved, but media references in an unknown layout are not inferred and
   therefore are not guaranteed to be included in a backup until a future
   version-aware implementation can understand them. Local media that an
   unknown payload may own is retained by cleanup and is not overwritten by
   restore; the cost is a possible orphan rather than data loss.
5. **Missing-media placeholders and object editing remain deferred.** The
   unsupported/malformed payload explanation is now visible and accessible in
   the Annotation Center; media placeholders belong with the import and object
   rendering vertical slices.
6. **EPUB/DOCX authoring is not started.** No reflow floating coordinates are
   persisted in this phase; Phase 17 must use locator attachment and detached
   recovery.
7. **OCR, handwriting recognition, and audio remain excluded.** Printed OCR
   and handwriting recognition require the ADR-015 dependency/model gate in
   Phase 19. Audio still requires explicit owner approval and a permission
   ADR.
8. **Existing load-sensitive test races were observed but not reproduced in
   isolation.** They are documented above; no unrelated production behavior
   was altered to mask them.

## Next-phase readiness

Phase 15's exit gate is green and its evidence is recorded. The repository is
ready for **Phase 16 — PDF authoring vertical slice (F14.2–F14.4, F14.6,
D20)**. Phase 16 must keep the object payload and anchor contracts unchanged,
opt the PDF engine into only capabilities it implements, prove that the
original PDF hash is unchanged, and add the missing process-death, erase,
undo/redo, lasso, transform, and object-export acceptance evidence.

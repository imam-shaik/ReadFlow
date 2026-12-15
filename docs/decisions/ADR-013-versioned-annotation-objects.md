# ADR-013: Versioned generic annotation objects

## Status

Accepted (2026-12-14) for F14.1 / Phase 15; amended (2026-12-15) to define
the restore non-downgrade policy, canonical media-reference ownership, the
bounded payload-size policy, legacy `IMAGE` payload presentation, and
conservative cleanup when payload ownership is unknown; amended again
(2026-12-15, closing review) to define failure-atomic media publication and
the final-row restore size preflight.

## Amendment history

- **2026-12-15:** made the MERGE/REPLACE same-id payload conflict policy
  explicit; assigned the portable media-reference validator to `core:model`
  so payload and file ownership cannot drift; added a bounded raw-payload
  limit with a distinct read-only outcome; and required the Annotation Center
  to classify any row that actually carries an object payload, including a
  legacy `IMAGE` row, without hiding its independent capture preview.
- **2026-12-15 (closing review):** made object-payload replacement atomic
  with a compare-and-set write, refused edits to a missing `OBJECT` payload,
  and made purge/book-removal/restore retain media when a surviving payload's
  ownership cannot be determined.
- **2026-12-15 (closing review, restore safety):** made restore media
  publication failure-atomic (temporary file, fsync, atomic rename, and a
  rollback copy of the previous bytes) and made the size preflight run on the
  final conflict-resolved rows, not only on the incoming rows.

## Context

ReadFlow currently persists freehand PDF ink as `PdfAnchor.ink` on an
`AnnotationType.IMAGE` row. That representation has three limits:

1. it can describe only freehand strokes, not shapes, typed text, images, or
   stickers;
2. erasing one stroke soft-deletes the entire grouped drawing; and
3. it has no version or unknown-version preservation contract.

The requested authoring workflow also needs partial erase, per-object hit
testing and transforms, deterministic z-order, lasso selection, undo/redo,
and media lifecycle management. Those behaviors need a typed object model,
but the existing highlights, notes, crops, bookmarks, numbering, soft-delete,
and export contracts must keep working.

N3 requires annotations to remain an app-private sidecar. D9 requires one
contiguous display number per book across all annotation types, so individual
strokes must not flood the Annotation Center with separate numbers.

## Decision

### 1. One annotation row remains one displayable authoring group

Add `AnnotationType.OBJECT`. A row of this type owns a versioned object
envelope and counts once in D9 numbering, just like a highlight or note. The
envelope can contain one or more independently selectable objects. A typical
drawing session creates one group; a lasso operation may update objects in
one or more groups without changing their display numbers.

Existing annotation types and their row semantics are unchanged.

### 2. Add an additive Room v7 payload column

Add nullable `objectPayloadJson` to `annotations`; do not overload
`anchorJson`.

- `anchorJson` continues to identify the document location (`PdfAnchor` or
  `ReflowAnchor`).
- `objectPayloadJson` contains the typed authoring objects and their geometry.
- Existing rows receive `NULL`; no data is rewritten during migration.
- New authoring groups store the payload on `AnnotationType.OBJECT` rows. A
  legacy `AnnotationType.IMAGE` ink row may receive a new payload only through
  the explicit object-group update path, which retains its original ink anchor.

This is a v6 → v7 additive migration. Existing public repository contracts
remain source-compatible; object-specific methods are additive.

### 3. Use an explicit, versioned envelope

The pure model owns:

- a numeric `schemaVersion`;
- a list of typed object variants;
- stable per-object ids;
- deterministic z-order;
- a transform and geometry appropriate to the object kind.

Schema version 1 is the only version written by the first implementation.
The encoder rejects any other version, so a caller cannot persist a payload
that the current build would immediately treat as unsupported. Readers must
reject an unknown newer version as **unsupported**, not decode it as a
different type. The original JSON must be preserved so a future app can still
read it. Unknown versions remain exportable as raw payload and are shown
read-only with a clear message; an update or restore never deletes or
silently downgrades them. Ordinary soft-delete expiry may still remove the
row after the documented undo window.

### 3a. Bound raw payload parsing

`AnnotationObjectCodec.MAX_RAW_JSON_BYTES` is 512 Ki UTF-8 bytes (512 ×
1024). The decoder checks that limit before parsing JSON and returns a
distinct `TooLarge` result when it is exceeded. The encoder rejects an
envelope whose encoded form is larger than the same limit.

This supported-payload limit is below Android's default 2 MiB CursorWindow,
so a valid vector group remains readable through Room. A separate
`MAX_STORABLE_RAW_JSON_BYTES` ceiling of 1 MiB UTF-8 bytes permits a
recoverable `TooLarge` payload to remain in the database and be exported.
A restored raw payload above that storage ceiling is rejected before the
database transaction because it could be written but never read back through
Room; the source backup remains untouched for a newer build.

The byte bound prevents a restored hostile payload from causing an unbounded
JSON-tree allocation. Oversized payload text remains raw, recoverable,
exportable, and read-only; it is never truncated or rewritten. The limit is a
build-safety boundary, not a statement that every payload below it is cheap
to parse.

### 4. Keep legacy ink readable through an adapter

A read adapter converts legacy `PdfAnchor.ink` into the same in-memory stroke
representation used by new objects. It is non-destructive:

- legacy rows are not rewritten by the v7 migration;
- saving a newly edited legacy group writes the new payload while retaining
  the original anchor fields needed by existing code;
- exports can identify both legacy and new representations.

### 5. Media references are owned, not embedded

Image and sticker payloads store an app-private media reference, never raw
bytes and never a user URI. References are validated when the payload is
encoded: only a canonical relative path below the app-private annotations
root is accepted, so `content://`, absolute paths, traversal, dotfiles, and
malformed/deep paths cannot enter persisted “supported” data. Media lifecycle
rules own creation, backup, restore, soft-delete, purge, and orphan cleanup.
A missing media file yields a recoverable placeholder, not a crashed reader.

A malformed, unsupported, oversized, or missing object payload (including a
legacy `IMAGE` row that carries one) has unknown media ownership: its layout
may reference any app-private media file that this build cannot enumerate.
Destructive cleanup must treat that state as a reason to retain potentially
owned media, not as permission to delete it. Restore likewise must not
overwrite an existing media file while such a payload survives. Retaining an
orphan is safer than deleting unknown user content.

Object-payload replacement is a compare-and-set operation. The repository
validates the current payload and row type, then writes only if those values
are still current. The generic annotation update never writes the payload
column. A concurrent restore therefore cannot be overwritten by a stale
full-row copy. A missing `OBJECT` payload is read-only and cannot be replaced;
the legacy `IMAGE` ink adapter remains the explicit compatibility path for an
existing ink row.

### 6. Explicitly separate display numbering from object ids

The annotation row id is the stable export/numbering identity. Object ids are
stable only inside their group and are used for selection and transform
operations. Reordering objects never changes the row's D9 display number.

### 7. Restore cannot downgrade an object payload

A backup restore may merge or replace other annotation fields, but it must not
silently downgrade object data. For a same-id annotation conflict:

- a local unsupported or malformed payload is preserved byte-for-byte;
- a local supported payload is replaced only by another supported payload; an
  incoming absent, unsupported, or malformed payload cannot remove it;
- two supported payloads may use the incoming version; and
- an absent local payload may accept an incoming unsupported or malformed
  payload because no local payload is lost.

The same policy applies to MERGE and to same-id rows in REPLACE. Other
annotation fields still follow the selected restore mode.

### 7a. Restore media publication is failure-atomic

A restored row must never point at media that was not published, and a failed
restore must never leave a half-written or partially replaced file.

- Staged media is published INSIDE the Room transaction and before the row
  writes. Each file is copied to a sibling temporary file, fsynced, and then
  moved over the live target with an atomic rename.
- The previous bytes of a replaced file are kept in a sibling rollback copy
  until the transaction commits. A failed copy, a failed row write, or a
  failed commit restores those exact bytes; a commit drops them.
- If the rollback itself fails, the rollback copy stays on disk so the
  previous bytes remain recoverable instead of being deleted.
- A failed restore keeps the staged archive, so re-importing the same backup
  republishes the media and converges on the same state.
- The restore never writes outside the app-private annotations root.

### 7b. Restore keeps the media of a surviving local payload

When a same-id conflict preserves the local object payload, the discarded
incoming layout may still own any staged media file. Restore therefore keeps
every existing live media file in that case instead of replacing it, and it
applies the same rule while any surviving payload has unknown media
ownership. Publishing a new file that does not exist yet is still allowed.

### 7c. The size preflight runs on the final rows

A conflict-resolved row can keep a local payload that is larger than the
incoming one. The storage ceiling is therefore checked twice: once on the
incoming rows before the transaction, and once on the final
conflict-resolved rows before any purge or write. A row that cannot be read
back through Room never reaches the database.

## Consequences

- Existing code can ignore `objectPayloadJson` until the object path is used.
- The first authoring slice must not remove the legacy ink path; both paths
  are tested together.
- Room, backup format, and migration evidence must be updated together.
- A row/group boundary prevents hundreds of strokes from becoming hundreds of
  Annotation Center entries while still allowing per-stroke erase and
  selection.

## Alternatives considered

1. **Store every stroke as an `AnnotationType.OBJECT` row.** Rejected: it
   would violate the intended D9 panel experience and produce noisy display
   numbering. A group envelope preserves one row per authoring group.
2. **Put the payload into `anchorJson`.** Rejected: anchors are a public,
   format-specific location contract. Overloading them would make old readers
   mistake an object payload for a `PdfAnchor` or `ReflowAnchor`.
3. **Rewrite legacy ink into the new column during migration.** Rejected:
   migration must not transform user content. The adapter keeps the old data
   intact and makes behavior testable before any rewrite.
4. **Use an untyped JSON map.** Rejected: it would defer schema decisions to
   arbitrary callers and make malformed or incompatible data hard to detect.

## Verification

Phase 15 must prove:

- v6 → v7 migration preserves every existing annotation byte-for-byte in the
  legacy columns and adds `NULL` for the new column, and the complete v1 → v7
  migration chain preserves the same legacy rows and ink anchor;
- legacy ink and new envelopes render equivalent stroke geometry;
- unsupported schema versions are preserved and surfaced read-only;
- object groups count once in D9 numbering;
- malformed payload JSON never crashes a reader and can be exported raw;
- backup/restore round-trips supported payloads and preserves unsupported
  payload text;
- a same-id restore conflict never replaces local unsupported/malformed bytes
  with an older or malformed payload;
- the current encoder rejects every schema version other than version 1; and
- unsafe media references are rejected before a payload can be persisted as
  supported data, and the data layer uses the same canonical-reference
  validator for file ownership, backup, and restore;
- an oversized raw payload is classified distinctly, is not parsed, and keeps
  its exact text for recovery and export;
- purge and book removal retain media that a surviving unsupported, malformed,
  oversized, or missing payload may own, and a same-id restore does not
  overwrite that media;
- a same-id conflict that preserves a supported local payload keeps the live
  media bytes that payload owns;
- a failed media copy or a failed row write leaves both the database rows and
  the previous media bytes unchanged;
- the storage ceiling is enforced on the final conflict-resolved rows, so a
  preserved oversized local payload is rejected before any purge or write;
- a concurrent restore between an object-payload read and write is rejected by
  the compare-and-set guard; and
- any row carrying an object payload, including a legacy `IMAGE` row, is
  surfaced read-only when the payload is missing, malformed, unsupported, or
  oversized, while an independent legacy capture remains visible.

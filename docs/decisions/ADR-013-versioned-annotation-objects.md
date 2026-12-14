# ADR-013: Versioned generic annotation objects

## Status

Accepted (2026-12-14) for F14.1 / Phase 15.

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
- The payload is stored only for `AnnotationType.OBJECT` rows.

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
Readers must reject an unknown newer version as **unsupported**, not decode it
as a different type. The original JSON must be preserved so a future app can
still read it. Unknown versions remain exportable as raw payload and are shown
read-only with a clear message; they are never deleted or silently downgraded.

### 4. Keep legacy ink readable through an adapter

A read adapter converts legacy `PdfAnchor.ink` into the same in-memory stroke
representation used by new objects. It is non-destructive:

- legacy rows are not rewritten by the v7 migration;
- saving a newly edited legacy group writes the new payload while retaining
  the original anchor fields needed by existing code;
- exports can identify both legacy and new representations.

### 5. Media references are owned, not embedded

Image and sticker payloads store an app-private media reference, never raw
bytes and never a user URI. Media lifecycle rules own creation, backup,
restore, soft-delete, purge, and orphan cleanup. A missing media file yields
a recoverable placeholder, not a crashed reader.

### 6. Explicitly separate display numbering from object ids

The annotation row id is the stable export/numbering identity. Object ids are
stable only inside their group and are used for selection and transform
operations. Reordering objects never changes the row's D9 display number.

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
  legacy columns and adds `NULL` for the new column;
- legacy ink and new envelopes render equivalent stroke geometry;
- unsupported schema versions are preserved and surfaced read-only;
- object groups count once in D9 numbering;
- malformed payload JSON never crashes a reader and can be exported raw;
- backup/restore round-trips supported payloads and preserves unsupported
  payload text.

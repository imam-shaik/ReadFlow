# Wave C — Library completion (F1.6, F1.4, F2)

Commit: `7fbef15` — feat(library): undoable removal, book detail,
collections, cover regen.

## What was built

### C.1 — Book detail + remove flow with undo [F1.6]
- **Soft-delete foundation** (schema v3→v4): `books.deletedAt` (removal
  marker) + `books.purgeNotes` (the captured notes choice); both additive
  with SQL defaults. Library/search/pendingIndex/coverless queries exclude
  removed books — a removed book can never resurface or be re-indexed.
- `BookPurgeWorker` (unique, KEEP, cold start) hard-purges expired rows after
  the shared 24 h Undo window, honouring `purgeNotes` (annotations + media
  removed vs kept as archive). Originals untouched (N3).
- **Undo**: single and bulk removals show a snackbar with Undo; undo restores
  the exact row (notes, progress, history intact).
- **Bug fixed**: the row overflow-menu Delete item used to call the row's
  onClick — it opened the book instead of removing it. It now raises the same
  notes-choice dialog as bulk removal.
- **Restore-on-reimport**: importing a file whose hash matches a soft-deleted
  book restores it (`Imported`) instead of reporting an invisible duplicate.
- **BookDetail route** `book/{bookId}`: metadata (pages/words/added/last
  opened), progress bar, favourite toggle, Read action, remove-with-notes-
  choice + undo snackbar.

### C.2 — Covers [F2]
- `GeneratedCover` was already wired via `CoverGenerator` (DOCX/DOC
  typographic fallback, EPUB extraction, PDF page render) through the indexing
  pass; the missing piece was **regeneration**: new `BookCoverRegenerator`
  seam (core/data) bound to `CoverGenerator` (:app), `clearCover` +
  re-render exposed on BookDetail.

### C.3 — Collections [F1.4]
- Repository CRUD + membership flows; duplicate (case-insensitive) and blank
  names rejected; deleting a collection never deletes books.
- BookDetail: membership checkboxes + "New collection…" create-and-add.
- Library: collections filter menu (single collection or all books).

## Verification
- 3 new DAO tests (soft-delete/restore/expiry, hidden-from-search/indexing/
  covers, one-way marker), 7 new repository tests (collections CRUD +
  membership + duplicate/blank rejection, removal → restore → purge with
  notes choice, purge-before-window no-op, clearCover).
- Full gates: `./gradlew assembleDebug testDebugUnitTest lint --max-workers=1`
  → BUILD SUCCESSFUL; **228 tests, 0 failures**; lint 0 errors.

## Known gaps / UNVERIFIED (hardware)
- Snackbar Undo timing on device (SnackbarDuration.Long) — feel check in Wave H.
- Collections UI is checkbox + menu based; drag-to-reorder/sortKey editing is
  not exposed (schema supports it).
- v2/v3 backups restore with `deletedAt = null` / `purgeNotes = true` defaults
  (correct semantics: live books, default notes purge).

## Next-phase readiness
Wave D (settings) unblocked: 9-screen IA, typography keys, BackupCodec UI
exposure, onboarding, licences.

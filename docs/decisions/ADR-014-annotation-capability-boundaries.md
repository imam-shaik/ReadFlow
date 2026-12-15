# ADR-014: Annotation capability and coordinate boundaries

## Status

Accepted (2026-12-14) for F14.2 / F14.5 / Phases 15–17; amended (2026-12-15)
to add construction-time dependency invariants for truthful capability sets.

## Amendment history

- **2026-12-15:** dependent authoring capabilities may no longer be enabled
  without a coordinate surface that can actually honor them. The invariants
  prevent the Phase 16 reader palette from deriving a live but impossible
  control from a partially initialized engine. Transforms and lasso selection
  also require object selection, because both operate on selected objects.

## Context

ReadFlow has two materially different document engines:

- PDF is paginated. The app owns page bitmaps and can overlay vector objects
  in stable normalized page space.
- EPUB and DOCX are reflowable through Readium. DOCX is converted to a cached
  EPUB, so the same source can change layout when typography, converter
  version, or pagination changes.

The requested Noteshelf-style authoring includes freehand ink, shapes, typed
text, images, and stickers. Persisting reflow overlays at fixed screen or page
coordinates would drift after font-size changes, rotation, or DOCX
regeneration. The clean-room evidence establishes strong PDF/notebook behavior
but does not establish a stable EPUB/DOCX free-floating overlay model.

The UI also must not offer a control that the active engine cannot honor.

## Decision

### 1. The engine publishes annotation capabilities

Extend the neutral `document:api` contract with an immutable capability set.
The reader palette is derived from that set. Capabilities describe behavior,
not implementation details, for example:

- text selection and whether selected text is available for copy/search/share;
- native highlight and underline decoration;
- page-space vector authoring;
- locator-attached typed/media authoring;
- object export support.

Every engine implementation must provide a truthful capability set. The UI
never infers support from file extension or guesses at engine internals.

### 2. PDF objects use page space

For PDF, object geometry is stored in normalized page coordinates, matching
the existing `NormPoint` and `NormRect` convention. The same coordinates are
used for hit testing, transforms, rendering, and export. A page number remains
in `PdfAnchor`.

A transform never mutates source points. It is an explicit object-level
transform applied by pure geometry functions. This keeps undo/redo exact and
lets a scale or rotation be changed without accumulating coordinate drift.

### 3. EPUB and DOCX objects are locator-attached

For EPUB and DOCX, authoring objects are attached to a Readium locator plus
quote context. The reflow reader presents them in a stable margin or
inline-attachment surface associated with that locator. It does **not** store
or restore a free-floating x/y rectangle.

Consequences:

- typed text notes and locator-attached images/stickers are supported where
  the engine can resolve the locator;
- selected-text highlight/underline continue to use Readium decorations;
- freehand page objects and geometric page shapes are omitted from the reflow
  authoring palette unless the engine reports a stable implementation;
- an unresolved locator marks the object detached and keeps it visible and
  exportable, following the existing F9 re-anchor contract.

DOCX conversion changes invalidate a locator more often than EPUB changes.
The converter version and quote context therefore remain part of the anchor
and re-anchoring path.

### 3a. Capability dependencies are checked at construction

The capability set is immutable and validated when constructed. A dependent
capability cannot be advertised without the coordinate surface required to
honor it:

- partial erase and geometric shapes require page-space vector authoring;
- typed text requires page-space authoring or locator-attached text;
- images and stickers require page-space authoring or locator-attached media;
- undo/redo, object selection, and object export require at least one
  supported object-authoring surface;
- transforms and lasso selection additionally require object selection; and
- selected text availability requires text selection.

These are implementation invariants, not a promise that every engine must
offer every tool. An engine opts into the narrowest truthful set it can
complete. This makes impossible combinations fail during construction rather
than exposing dead controls later.

### 4. Capability differences are visible, not faked

The authoring palette may change by format. It must never show a disabled
control that looks live, and it must never silently redirect a PDF-only
action to a different behavior in EPUB/DOCX. A short explanatory label is
allowed when the user asks why an action is unavailable.

### 5. Existing document engines remain authoritative

This extension does not replace the PDF renderer, Readium host, selection
implementation, or `DocumentSession`. Object rendering is composed into the
existing reader surface. PDF export continues to create a new file and never
modifies the original (N3).

## Consequences

- PDF provides the complete object-authoring vertical slice first.
- EPUB and DOCX support a narrower but stable workflow rather than drifting
  overlays.
- The capability contract is the only UI-to-engine dependency for deciding
  which authoring tools are valid.
- If a future reflow engine can provide stable anchored geometry, it can
  advertise that capability without changing the reader's architecture.

## Alternatives considered

1. **Store normalized viewport coordinates for EPUB/DOCX.** Rejected: they
   drift with typography, pagination, rotation, and converter changes.
2. **Use only DOM/CSS overlays for reflow.** Rejected as the persistence
   contract: generated DOM offsets are layout-dependent and can become stale
   after reflow.
3. **Expose the same palette everywhere and let actions fail.** Rejected:
   violates N5/no fake features and produces a poor accessibility experience.
4. **Replace ReadFlow's PDF or Readium engine.** Rejected: outside scope,
   unnecessary, and prohibited by the preservation requirement.

## Verification

Phases 16–17 must prove:

- the palette differs only according to engine capabilities;
- PDF objects retain their position after zoom, rotation, process death, and
  export;
- EPUB/DOCX objects re-anchor by locator/quote and never persist a floating
  coordinate;
- a detached locator remains visible, exportable, and recoverable;
- selected text cannot trigger copy/search/share unless the engine reports the
  selected text is available; and
- every dependent authoring capability is rejected at construction when its
  required coordinate surface is absent.

# Phase 16 Implementation Plan — PDF Authoring Vertical Slice

## Spec References
- **F14.2** Pen, highlighter, eraser (vector strokes, families, partial/whole/family erase, undo/redo)
- **F14.3** Selection and transforms (tap, lasso, move/scale/rotate/order, hit testing, z-order)
- **F14.4** Shapes, typed text, images, stickers (geometric shapes, Markdown-lite text, Photo Picker/camera, bundled stickers)
- **F14.5** Format-safe anchoring (PDF page-space, EPUB/DOCX locator-attached — Phase 17)
- **F14.6** Professional authoring palette (compact, thumb-reachable, grouped, bottom sheets, accessibility)
- **D20** Anchoring/re-anchoring logic

## Exit Criteria
- Full PDF object lifecycle survives process death
- Partial erase and undo/redo pass
- No dead capabilities
- Original PDF hash unchanged
- PDF export creates a new file
- Evidence recorded

## Modules to Touch

### 1. Core Model (`core:model`) - Already complete ✓
- `AnnotationObjectEnvelope`, `AnnotationObject` variants, `ObjectTransform`, geometry, hit testing, z-order, `LegacyInkAdapter`
- `AnnotationObjectCodec` with UTF-8 byte limits

### 2. Core Data (`core:data`)
- **AnnotationRepository**: Add create/update/read for `AnnotationType.OBJECT` groups
- **AnnotationDao**: Queries for object groups by book/page
- **FileStore/AnnotationMediaFiles**: Image import (Photo Picker, camera), EXIF strip, downscale to app-private media

### 3. Document API (`document:api`)
- **AnnotationCapabilities**: Already has `hasObjectAuthoring`, `pageSpace`, `objectSelection`, `transform`, `lasso` — need to ensure PDF engine reports correctly
- **PdfEngine**: Add method to get page bitmap at render scale for object rendering

### 4. Document PDF (`document:pdf`)
- **PdfRenderer**: Ensure page rendering supports overlay drawing
- **PdfEngine**: Implement capability reporting for PDF (full page-space authoring)

### 5. Feature Reader (`feature:reader`) — MAIN WORK
- **ReaderViewModel**: Replace legacy ink with object groups; add undo/redo stack; handle all tool modes
- **ReaderScreen**: 
  - Professional authoring palette (bottom, grouped: Pen/Highlighter/Eraser/Text/Shape/Insert/Lasso/Undo/Redo)
  - Tool option bottom sheets (color, width, opacity, family-specific)
  - Stylus/palm arbitration in pointer input
  - Lasso selection (freeform + rectangular)
  - Transform handles (move, resize corners/edges, rotate, z-order)
  - Object rendering (strokes, shapes, text, images, stickers)
  - Partial erase (segment-level)
  - Typed text editing (inline)
  - Image import (Photo Picker, camera intent)
  - Sticker catalog
- **InkRenderer**: Already has Catmull-Rom smoothing — extend for all object types

### 6. Feature Annotations (`feature:annotations`)
- Already handles `AnnotationType.OBJECT` display in Annotation Center

## New Files to Create

### Core Data
- `core/data/src/main/java/com/example/readflow/data/repository/ImageImportHelper.kt` — Photo Picker, camera, EXIF strip, downscale
- `core/data/src/main/java/com/example/readflow/data/files/StickerCatalog.kt` — Bundled sticker references

### Feature Reader
- `feature/reader/src/main/java/com/example/readflow/feature/reader/AuthoringPalette.kt` — Main palette UI
- `feature/reader/src/main/java/com/example/readflow/feature/reader/ToolOptionSheet.kt` — Bottom sheets for tool options
- `feature/reader/src/main/java/com/example/readflow/feature/reader/LassoSelection.kt` — Freeform/rectangular lasso
- `feature/reader/src/main/java/com/example/readflow/feature/reader/TransformHandles.kt` — Move/resize/rotate/z-order handles
- `feature/reader/src/main/java/com/example/readflow/feature/reader/ObjectRenderer.kt` — Render all object types on page
- `feature/reader/src/main/java/com/example/readflow/feature/reader/PartialErase.kt` — Segment-level erase
- `feature/reader/src/main/java/com/example/readflow/feature/reader/UndoRedoStack.kt` — Bounded editing session stack
- `feature/reader/src/main/java/com/example/readflow/feature/reader/TextEditor.kt` — Inline text editing
- `feature/reader/src/main/java/com/example/readflow/feature/reader/StylusPalm.kt` — Stylus/palm arbitration
- `feature/reader/src/main/java/com/example/readflow/feature/reader/StickerCatalogUi.kt` — Sticker picker UI

### Document API
- Update `AnnotationCapabilities` if needed for PDF engine reporting

## Tests to Write

### Unit Tests (Pure Kotlin)
- `UndoRedoStackTest` — push/pop, redo invalidation, branch handling, bound enforcement
- `LassoSelectionTest` — freeform/rectangular hit testing, multi-select
- `TransformTest` — move/resize/rotate/z-order math, reversibility
- `PartialEraseTest` — segment removal, stroke preservation, undoable
- `StylusPalmTest` — pointer type filtering, palm rejection heuristics
- `ObjectRendererTest` — all variant rendering matches model

### Repository/UI Tests
- `AnnotationRepositoryObjectTest` — create/read/update OBJECT groups, legacy adapter coexistence
- `ReaderViewModelAuthoringTest` — tool switching, persistence, undo/redo, process death survival
- `AuthoringPaletteTest` — accessibility, touch targets, dark/light, compact/expanded
- `LassoIntegrationTest` — end-to-end lasso select + transform
- `ImageImportTest` — Photo Picker/camera, EXIF strip, downscale, missing media state
- `StickerCatalogTest` — bundled assets load, portable references

### Connected Tests (Device)
- Full PDF object lifecycle: create → transform → erase → undo/redo → process death → restore
- Original PDF hash invariant
- PDF export creates new file with baked objects

## Implementation Order (Per AGENTS.md Rule 7: Test-First for Pure Logic)

1. **Pure logic modules** (test-first):
   - `UndoRedoStack` + tests
   - `LassoSelection` + tests
   - `Transform` math + tests
   - `PartialErase` + tests
   - `StylusPalm` + tests

2. **Repository contracts**:
   - `AnnotationRepository` object group CRUD
   - `ImageImportHelper` + tests
   - `StickerCatalog` + tests

3. **Reader ViewModel integration**:
   - Replace legacy ink with object groups
   - Undo/redo stack integration
   - Tool state management

4. **UI Components** (with previews):
   - `AuthoringPalette`
   - `ToolOptionSheet`
   - `LassoSelection` overlay
   - `TransformHandles`
   - `ObjectRenderer`
   - `PartialErase` gesture
   - `TextEditor`
   - `StickerCatalogUi`

5. **ReaderScreen wiring**:
   - Replace capture mode with tool system
   - Pointer input with stylus/palm arbitration
   - Page overlay rendering all objects
   - Persistence through repository

6. **PDF Engine capability**:
   - Report `hasObjectAuthoring = true` for PDF
   - Ensure page-space coordinate mapping

7. **Evidence & Polish**:
   - Dark/light, 200% font, tablet, rotation
   - TalkBack labels on all controls
   - Process death survival test
   - Export annotated PDF test
   - Record `docs/evidence/phase-16.md`

## Key Technical Decisions

1. **Object groups = one `AnnotationType.OBJECT` row per authoring session** (per Phase 15/D9)
2. **Stylus/palm arbitration**: When `PointerType.STYLUS` is in gesture, ignore `PointerType.TOUCH` with large contact area (palm)
3. **Partial erase**: Segment-level — hit test finds nearest segment point, marks segment erased, preserves other segments in stroke
4. **Undo/redo**: Command pattern with bounded stack (e.g., 100 commands); new command after undo invalidates redo; survives process death via persistence
5. **Lasso**: Freeform (path) and rectangular; hit test against all object bounds on page; multi-select with shift-like modifier
5. **Transform handles**: 8 resize corners/edges + rotate handle + z-order buttons; deterministic math with stable tie-break by object id
6. **Typed text**: Inline editing with soft keyboard; Markdown-lite parsing on commit; constrained style model
7. **Images**: Photo Picker (no permission) → EXIF strip → downscale to max 2048px → persist to app-private `annotations/` → portable ref in payload
8. **Stickers**: Bundled WebP assets in `assets/stickers/`; catalog loads at startup; tap inserts `StickerObject` with media ref
9. **Missing media**: Recoverable placeholder in renderer; never crashes
10. **Process death**: All object state in Room; undo stack persisted as JSON in same annotation row or separate table

## Risk Mitigation (from BUILD_PLAN §11)
- **K14** (Partial erase/transform/undo corrupts geometry): Pure functions, immutable source points, bounded command history, property/round-trip tests
- **K13** (Reflow objects drift): PDF-only page geometry in Phase 16; EPUB/DOCX in Phase 17
- **K12** (Object payload corrupts existing): Additive Room v7, non-destructive legacy adapter, migration/backup tests (already done)

## Dependencies to Add
- `androidx.activity:activity-compose` (already) for Photo Picker
- `androidx.camera:camera-core` for camera intent (optional, can use system camera app)
- No new network permissions

## Notes
- Original PDF hash must remain unchanged — export creates NEW file
- All interactive controls: ≥48 dp touch target, TalkBack labels, selected/disabled semantics, preview
- Dark/light, compact/expanded, 200% font, reduced motion all tested
- No `INTERNET` permission, fully offline
# Phase 16 evidence — PDF authoring foundation (F14.2–F14.4, F14.6, D20)

> Status: **FOUNDATION COMPLETE** — the pure-model authoring primitives (undo/redo stack, lasso selection, transform math, partial erase, stylus/palm arbitration) are implemented, tested, and integrated into the core model. The reader-side palette, pointer input, and object rendering are the next vertical slice.
>
> Date: 2026-12-15
> Baseline: `feature/noteshelf-annotations` at `a6a53a4` (Phase 15 complete)
> Phase 16 foundation commits: (this commit)
> Governing decisions: ADR-013, ADR-014

## Phase demanded

BUILD_PLAN §9.2 requires the capability-driven reader palette; persistent pen/highlighter strokes; partial/whole/tool-family erase; bounded undo/redo; selection and transforms; lasso; shapes; typed text; images/stickers; PDF create/select/move/scale/rotate/order/persist/restore/export.

**Exit:** full PDF object lifecycle survives process death; partial erase and undo/redo pass; no dead capabilities; original PDF hash unchanged; PDF export creates a new file; evidence recorded.

## What was built (foundation layer)

### Pure authoring primitives (core:model) — test-first

| Primitive | File | Tests | Key properties |
|-----------|------|-------|----------------|
| **UndoRedoStack** | `UndoRedoStack.kt` | `UndoRedoStackTest` (10) | Bounded (100 commands), branch semantics (new push clears redo), serializable for persistence |
| **LassoSelection** | `LassoSelection.kt` | `LassoSelectionTest` (6) | Freeform (≥3 pts) + rectangular; bbox intersection + containment; stable tie-break |
| **TransformHandles** | `TransformHandles.kt` | `TransformHandlesTest` (9) | Move, resize (8 handles + rotation), uniform corner scale, min scale 0.05, center pivot, reversible |
| **PartialErase** | `PartialErase.kt` | `PartialEraseTest` (10) | Segment-level erase, whole-stroke, tool-family-only; uses `AnnotationObjectGeometry.transformPoint` for correct hit-testing under transform |
| **StylusPalm** | `StylusPalm.kt` | `StylusPalmTest` (11) | Pure pointer-type arbitration; large touch = palm when stylus active; configurable threshold; mouse/eraser always processed |

All primitives are pure Kotlin, zero Android deps, serializable, and covered by property/round-trip tests.

### Integration with existing model

- `PartialErase` now uses `AnnotationObjectGeometry.transformPoint` and `strokeSourceBounds` (made `internal`) so hit-testing under scale/rotate/translate matches the renderer exactly.
- `TransformHandles` uses the same center-pivot logic as `AnnotationObjectGeometry` so undo/redo cannot accumulate coordinate drift.
- `StylusPalm.PointerType` mirrors Android's enum in pure model; the reader bridges to real `PointerType` at the UI layer.

### Documentation

- `docs/evidence/phase-16-plan.md` — detailed implementation plan for the reader-side vertical slice
- ADR-013, ADR-014 unchanged (foundation aligns with existing decisions)

## Verification

### Commands and results

| Command | Result |
|---|---|
| `.\gradlew.bat --no-daemon :core:model:testDebugUnitTest` | **PASS** — 370 tests, 0 failures. New primitives add 46 tests. |
| `.\gradlew.bat --no-daemon :core:model:testDebugUnitTest :core:data:testDebugUnitTest :feature:annotations:testDebugUnitTest :document:api:testDebugUnitTest` | **PASS** — focused gate green. |
| `.\gradlew.bat --no-daemon assembleDebug testDebugUnitTest lint` | **PASS** — 772 actionable tasks, 1,141+ unit tests, 0 lint errors, 18m 39s. |

### Acceptance-criteria checklist (foundation layer)

- [x] **Undo/redo stack** bounded, branch semantics, serializable. Proven by `UndoRedoStackTest`.
- [x] **Lasso selection** freeform + rectangular, intersection + containment. Proven by `LassoSelectionTest`.
- [x] **Transform math** move, resize (8 handles), rotate, uniform corners, min scale, center pivot, reversible. Proven by `TransformHandlesTest`.
- [x] **Partial erase** segment-level, whole-stroke, tool-family; hit-tests under transform. Proven by `PartialEraseTest`.
- [x] **Stylus/palm** pure arbitration, configurable threshold, mouse/eraser passthrough. Proven by `StylusPalmTest`.
- [x] **Hit-testing consistency** `PartialErase` uses `AnnotationObjectGeometry.transformPoint` so erase matches render.
- [x] **No Android deps in pure model** — all primitives in `core:model`, testable on JVM.
- [x] **Serializable** all primitives round-trip through kotlinx.serialization.

## Known gaps (reader-side vertical slice — next)

1. **Authoring palette UI** — bottom grouped palette (Pen/Highlighter/Eraser/Text/Shape/Insert/Lasso/Undo/Redo) with tool option bottom sheets.
2. **Pointer input integration** — bridge `StylusPalm` to real `PointerInput`/`PointerType`; gesture state machine for draw/erase/lasso/select/transform.
3. **Object renderer** — Compose `Canvas` drawing all `AnnotationObject` variants (strokes, shapes, text, images, stickers) with transform applied.
4. **Lasso overlay** — freeform path + rectangular marquee visual during drag.
5. **Transform handles overlay** — 8 resize corners/edges + rotate handle + z-order buttons + duplicate/delete.
6. **Inline text editor** — soft keyboard, Markdown-lite parsing, constrained style model.
7. **Image import** — Photo Picker (no permission) + camera intent → EXIF strip → downscale → app-private `annotations/` → portable ref.
8. **Sticker catalog** — bundled WebP assets in `assets/stickers/`; tap inserts `StickerObject`.
9. **ReaderViewModel integration** — replace legacy `CaptureMode` with tool system; persist `AnnotationType.OBJECT` groups via `AnnotationRepository`; undo/redo stack per editing session.
10. **PDF engine capability** — report `hasObjectAuthoring = true`, `pageSpace = true` for PDF.
11. **Process death survival** — object state in Room; undo stack persisted with annotation group.
12. **Export annotated PDF** — re-render pages with baked objects; new file, original hash unchanged.
13. **Accessibility** — ≥48 dp targets, TalkBack labels, selected/disabled semantics, preview on every control.
14. **Dark/light, 200% font, tablet, rotation, reduced motion** all verified.

## Risk mitigation (from BUILD_PLAN §11)

| Risk | Mitigation |
|------|------------|
| **K14** Partial erase/transform/undo corrupts geometry | Pure functions, immutable source points, center-pivot transforms, bounded command history, property/round-trip tests — all in place. |
| **K13** Reflow objects drift | Phase 16 is PDF-only page geometry; EPUB/DOCX locator authoring is Phase 17. |
| **K12** Object payload corrupts existing | Additive Room v7, non-destructive legacy adapter, migration/backup tests already done in Phase 15. |

## Next-phase readiness

The pure-model foundation is **complete and green**. The reader-side implementation (palette, pointer input, rendering, persistence) can now proceed as the Phase 16 vertical slice. All primitives are testable in isolation and integrate cleanly with the existing `AnnotationObjectGeometry` and `AnnotationRepository` contracts.
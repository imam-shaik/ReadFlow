# Noteshelf 3 clean-room behavioral analysis

Date: 2026-12-14  
Scope: behavior mapping for ReadFlow's annotation-authoring extension  
Primary artifact: installed `com.fluidtouch.noteshelf3` APK, version `1.7.0` (`252`)

## Clean-room boundary

Noteshelf is used only as an observable product reference. This analysis records
capabilities and names visible in the shipped artifact; it does **not** copy
source, algorithms, branding, icons, artwork, sounds, fonts, or other assets.
ReadFlow's data structures, geometry, persistence, UI, and rendering are an
independent implementation in the existing `DocumentSession` architecture.

The APK was obtained read-only for analysis. No user document, notebook, or
device setting was modified. The proprietary APK and JADX output remain outside
the repository; this document records reproducible facts and hashes only.

## Artifact provenance

| Property | Observed value |
|---|---|
| Package | `com.fluidtouch.noteshelf3` |
| Version | `1.7.0` (`versionCode 252`) |
| SDK range | min 30, target 34, compile 34 |
| APK size | 149,512,917 bytes |
| APK SHA-256 | `4e8a3b20d5622d8438342f66b325107a8e204ee4c8af1302874b2e81e5e3eb36` |
| APK signature | Android APK Signature Scheme v3 verified |
| Signer certificate SHA-256 | `639c41ab40a6e8442aff9466c125c5c648b550d5c2fea3c713d4f38de8424a00` |

A separately downloaded public build (`5.5.7`, `versionCode 839`) was used only
as corroborating resource evidence; its base APK SHA-256 is
`b2baf7a45935e36d16ec616b7bb3541a422fb2b158ede1f277dd539be3fc1a9f`.
It is not the source of the class-member observations below.

## Method

1. Verified the installed package identity, manifest, signing certificate, and
   file digest locally.
2. Installed REA `7.1.0`, Node `22.23.4`, and `jadx-headless-mcp 0.8.0`.
   The JADX engine JAR SHA-256 is
   `4b9a01c23845c123c217840182d2b5f2c26a7ca20dec3d08810b310fc80a2372`.
3. Used REA's APK/package/class inventory and class-member views over the
   frozen artifact. The inventory contained 17,690 classes.
4. Cross-checked user-visible strings and resource arrays from the artifact.
5. Reduced the observations to product behavior. No decompiled implementation
   was translated into ReadFlow code.

This is static analysis. It proves that types, members, resources, and
relationships exist; it does not prove runtime quality, visual output, every
gesture path, or cross-format behavior.

## Observed behaviors and ReadFlow mapping

| Clean-room observation | Evidence | ReadFlow behavior to implement |
|---|---|---|
| Stroke, shape, text, image, sticker, and audio are distinct annotation concepts. | `FTStrokeV1`, `FTShapeAnnotation`, `FTTextAnnotationV1`, `FTImageAnnotationV1`, `FTStickerAnnotation`; separate audio helpers | Typed, versioned object variants. Audio is not included until its owner scope is resolved. |
| A stroke owns multiple segments and exposes only non-erased segments for rendering. | `FTStrokeV1.addSegment`, `getNonErasedSegmentList` | Persistent vector strokes with segment-level erase state; a partial erase never deletes the rest of the stroke. |
| Erase actions are recorded for undo and distinguish whole-stroke from partial behavior. | `FTAnnotationManager.erasedSegmentsAddToUndo`, `performErase` | Transactional partial-erase edits with undo/redo and persistence after process death. |
| Lasso selection has freeform and square modes and can target handwriting, photos, shapes, or text boxes. | `FTLassoMode.Freeform`, `FTLassoMode.Square`; `FTLassoPreferences` selection flags | Freeform and rectangular selection; selected objects can move, scale, rotate, reorder, copy, or delete. |
| Object ordering supports bring-to-front and send-to-back. | `FTAnnotationManager.annotationsBringToFront`, `annotationsSendToBack` | Deterministic per-page z-order with stable tie-breaking. |
| Annotation edits flow through an undo manager. | `FTAnnotationManager.currentUndoManager`, `addToUndoManager`, `updateAnnotationUndoInfo` | One bounded authoring undo/redo stack per editing session; persisted state is not silently rewritten. |
| Pens and highlighters have separate stroke/shape property sets. | `FTStrokeProperties`, `FTCurrentStrokeAttributes`, `FTShapeAttributes` | Separate pen and highlighter tools with color, width, opacity, and pen-family settings. |
| The pen rack exposes ball, fountain/calligraphy, felt, pencil, flat highlighter, and round highlighter concepts. | Resource strings `rack_ball_pen`, `rack_calligraphy_pen`, `rack_felt_pen`, `rack_pencil_pen`, `rack_flat_highlighter`, `rack_round_highlighter` | Independently designed tool families; no Noteshelf artwork or brush textures are reused. |
| The artifact has 4 eraser widths, 6 highlighter widths, and 8 pen widths in its size arrays. | `array/eraser_sizes`, `array/highlighter_sizes`, `array/pen_sizes` | Named, documented ReadFlow presets derived from usability needs; values need not match the reference. |
| Text boxes support styled text, font family/size/color/style, underline, clipboard copy, and fallback fonts. | `FTTextAnnotationV1`, `FTTextStyle` | Typed-text objects with a constrained local style model, editable after creation, and explicit fallback behavior. |
| Images expose bounds, lock state, transforms, OCR result storage, and rendering. | `FTImageAnnotationV1` | App-private imported media with bounds/transforms; EXIF stripping and lifecycle cleanup remain mandatory. |
| Shapes carry shape data, bounds, transform, and stroke width. | `FTShapeAnnotation` | Geometric shapes with editable bounds, transform, fill/stroke, and deterministic hit testing. |
| The add menu includes Photo, Camera, Stickers, Text Box, Shapes, and Insert from Clipboard. | Toolbar/add-menu resource strings and `FTToolbarTool` enum | Capability-driven authoring palette. Clipboard insertion uses a tested Markdown-lite parser with plain-text fallback. |
| The toolbar model supports tool sections, ordering, current/previous mode, and persisted tool lists. | `FTToolbarTool`, `FTToolbarPreferences` | Contextual, format-aware palette; no control is shown when the engine cannot honor it. |
| Handwriting recognition and image-text recognition are exposed as separate concepts. | `FTImageAnnotationV1.getImageTextRecognitionInfo`; `handwriting_recognition` resource | Separate offline capabilities: printed OCR and handwriting recognition must not be conflated. |
| Audio notes have recording, playback, rename, jump-to-page, speed, and share concepts. | Audio toolbar/resource strings and audio helper methods | Deferred pending an explicit owner decision on recording permission and inclusion in “all options”. |

## Evidence limits and unresolved product boundaries

- The reference behavior is strongest for PDF/notebook authoring. The static
  evidence does not establish stable free-floating overlays for EPUB or DOCX.
  ReadFlow therefore keeps PDF objects in page space and uses locator-attached
  objects for reflow formats (ADR-014).
- A visible **Insert from Clipboard** command does not prove full Markdown
  semantics. ReadFlow's Markdown-lite behavior is specified and tested
  independently.
- Resource names show capability, not implementation quality. ReadFlow's pen
  rendering, pressure handling, and text layout must satisfy its own tests.
- Cloud synchronization and generative AI conflict with N1/D12 and remain out
  of scope. Audio also requires `RECORD_AUDIO`, which needs a separate ADR and
  owner scope decision before it can be added.
- Printed OCR and handwriting recognition require a bundled, fully offline
  model. Dependency choice is gated by ADR-015; no UI appears before a selected
  implementation passes its phase gate.

## Repository references

- `docs/decisions/ADR-013-versioned-annotation-objects.md`
- `docs/decisions/ADR-014-annotation-capability-boundaries.md`
- `docs/decisions/ADR-015-offline-recognition-dependency-gate.md`
- `docs/BUILD_PLAN.md` F14/F15 and Phases 15–19

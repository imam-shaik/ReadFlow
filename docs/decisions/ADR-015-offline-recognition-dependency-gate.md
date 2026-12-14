# ADR-015: Offline printed OCR and handwriting-recognition dependency gate

## Status

Accepted (2026-12-14) for F15 / Phase 19. Dependency selection remains open.

## Context

The requested authoring workflow includes two different recognition jobs:

1. **Printed OCR:** extract text from a scanned PDF page or an imported image
   so the user can select/copy/search the recognized text.
2. **Handwriting recognition:** convert ink strokes into editable text.

They have different inputs, models, outputs, and acceptance criteria. Treating
them as one “AI text” feature would make privacy, failure, and testing
ambiguous.

ReadFlow is fully offline (N1) and has no cloud or generative-AI scope
(D12). A model that downloads on first use, requires Google Play Services, or
uploads content is therefore unacceptable. The product is also on the app's
supported API-28 floor, so a solution that depends only on a recent OEM or
Google service is not sufficient.

## Decision

### 1. Keep printed OCR and handwriting recognition separate

They have independent interfaces, feature flags, model assets, tests, and UI
entry points. A handwriting recognizer must not silently claim to perform
printed OCR, and OCR output must not be presented as handwriting recognition.

### 2. Every selected implementation must be bundled and fully offline

A candidate is eligible only if:

- all model/runtime assets needed for the promised behavior are in the APK or
  app-private managed storage;
- no request, telemetry, model download, or content upload occurs at runtime;
- it works on the supported API floor and the target device matrix;
- it can be disabled and excluded cleanly if the device cannot run it;
- the licence and model redistribution terms permit bundling.

The AndroidX PDF `pdf-ocr-play-services` artifact is not eligible merely by
name: any dependency on Play Services for model delivery must be proved absent
before selection. A cloud API is ineligible.

### 3. Dependency selection is a separate evidence gate

Before adding a library or model, record in a follow-up ADR:

- exact artifact and model version, source, licence, and checksum;
- transitive dependencies, APK-size delta, native ABI/page-size impact;
- maintenance and security history;
- offline proof from the resolved artifact and source;
- API-28 compatibility and memory/latency budgets;
- fixture accuracy and failure behavior.

The version is then pinned in `gradle/libs.versions.toml`. No guessed API or
version is allowed.

### 4. Recognition is assistive and user-confirmed

- Printed OCR produces selectable/searchable text only after a user-visible
  recognition action.
- Handwriting recognition produces an editable text draft; it never silently
  replaces or deletes the original strokes.
- Low-confidence output is marked and remains editable.
- The original page image/ink is retained when it is the source of the result.
- Recognition errors are local, recoverable, and never logged with document
  content.

### 5. No live UI before the phase gate is green

The `OCR` feature flag remains off by default. Printed-OCR and
handwriting-recognition controls are not shown until their independent phase
exit criteria pass (N5, §7.3 no fake features).

## Consequences

- Phase 19 cannot begin with an arbitrary ML dependency. It begins with
  candidate evaluation and an ADR.
- The app may ship larger because models are bundled; size deltas must be
  measured and accepted in the dependency ADR.
- Users on unsupported devices get an honest unavailable state rather than a
  crash or a network attempt.
- Recognition output is local data and follows the same sidecar, backup,
  export, and deletion rules as other annotations.

## Alternatives considered

1. **Use a Play-Services-downloaded OCR model.** Rejected: violates the
   offline guarantee on devices without the service and adds a runtime model
   dependency.
2. **Use a cloud OCR/handwriting API.** Rejected: violates N1, N9, and D12.
3. **Treat handwriting recognition as generative AI.** Rejected: recognition
   is a bounded local conversion and must remain auditable/offline.
4. **Ship an empty recognition button now.** Rejected: it is a fake feature
   under N5.

## Verification

Phase 19 must include:

- an approved dependency ADR and licence inventory entry;
- a network-denial test proving recognition and model initialization make no
  network requests;
- fixture tests for printed and handwritten samples with accuracy thresholds;
- API-28/unsupported-device fallback;
- user-confirmed insertion with original strokes/page content retained;
- privacy test proving document content is absent from diagnostics.

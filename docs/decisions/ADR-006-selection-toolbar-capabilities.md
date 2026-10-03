# ADR-006: Selection toolbar capabilities (F9.2 / RP-109)

## Status
Accepted (2026-10-02, Wave D).

## Context
F9.2 requires the text-selection toolbar to offer five highlight colours,
underline, strikethrough, Note, Copy, Search and Share, plus a floating toolbar
after selecting text, a mini-menu when a highlight is tapped, and a dismiss
affordance. ReadFlow renders two families with different engines:

- **PDF** — `PdfRenderer` draws pages into a bitmap the app owns and our Compose
  overlay paints the annotations; `PdfEngine.applyHighlight` deliberately
  returns `false` (the engine renders nothing). Any style can be drawn.
- **Reflowable (EPUB)** — Readium decorations through
  `org.readium.r2.navigator.Decoration.Style`.

Verified by inspecting the resolved artifacts in the Gradle cache
(`readium-navigator-3.3.0.aar`, `readium-shared-3.3.0.aar`; pinned to 3.3.0 per
D4, extracted and read with `javap`/constant-pool scan — not assumed):

1. `Decoration.Style` implementations are `Highlight(tint, isActive)` and
   `Underline(tint, isActive)` (plus the `Activable` / `Tinted` interfaces).
   **There is no strikethrough style.**
2. `HtmlDecorationTemplates` maps `KClass<out Style>` → template, so a strike
   could not be registered without inventing a new `Style` subtype that the
   navigator's rendering pipeline does not know about.
3. `EpubNavigatorFragment.currentSelection()` executes
   `readium.getCurrentSelection()` inside the WebView and returns
   `Selection(locator, rect)` — a class with **no text field**. No class in the
   navigator or shared jar references a `withText` builder, so whether
   `locator.text.highlight` carries the selected string depends on Readium's
   injected JS and cannot be guaranteed without a device run.

## Decision
1. **Toolbar capability is format-aware and decided by the engine**, not by a
   feature flag:
   - *PDF*: 5 colours, Underline, Strike, Note, Copy, Search, Share, Dismiss.
   - *EPUB*: 5 colours, Underline, Note, Dismiss, plus Copy/Search/Share
     **only while the engine reports selected text** via
     `DocumentSession.selectedText()` (null ⇒ the actions are not offered).
   - EPUB never offers Strike, because Readium cannot render one.
2. `document:api` gains `enum class HighlightStyle { FILL, UNDERLINE, STRIKE }`
   and `applyHighlight(id, location, color, style = FILL)`; the default keeps
   every existing caller and test source-compatible. No Readium type crosses
   the boundary (N6).
3. `ReflowEngine` maps FILL → `Decoration.Style.Highlight`, UNDERLINE →
   `Decoration.Style.Underline`, STRIKE → `false` (honest refusal). The toolbar
   never sends STRIKE to a reflow session.
4. The data model is untouched: `AnnotationType { HIGHLIGHT, UNDERLINE, STRIKE }`
   already exists (spec §216), so PDF strike persists, restores and exports
   exactly like a highlight.

## Consequences
- The EPUB toolbar is visibly shorter than the PDF one. It is honest about what
  the pinned engine can do and stays correct if Readium later gains a style (or
  a custom template) — only `ReflowEngine` would change.
- Copy/Search/Share on EPUB degrade to "not offered" instead of acting on text
  that may not exist; PDF always has selected words to act on.
- No dependency added, no engine replaced, no magic number introduced — only
  named constants in the reader theme (rules 12, 13).

## Alternatives considered
1. **Render EPUB strike as `Style.Underline` with the annotation colour** —
   rejected: the annotation is correctly typed `STRIKE` while the page shows an
   underline, which is a lie about the stored data.
2. **Custom `HtmlDecorationTemplate` producing `text-decoration: line-through`**
   — rejected for now: templates are keyed by `KClass<out Style>` and the
   pipeline only recognises the two shipped styles; getting there means deeper
   Readium surgery that cannot be verified without a device run.
3. **One identical toolbar for both formats, with Strike disabled on EPUB** —
   rejected in favour of omitting the action: a control that can never be used
   is noise for TalkBack users (N7) and reads as a stub (DoD).

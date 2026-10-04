# ADR-010: Progress percent = pages fully read ÷ total; the last page reads 100 %

## Status
Accepted (2026-10-04, Wave B / RP-058, owner decision: keep the code, record
the deviation). The spec erratum is filed in `docs/MICRO_PHASES.md` MP-4.4.

## Context
Spec F6 prints two examples that use `currentPage / totalPages`:

- `Page 107 of 254 → 42 % → 147 pages left` (reader chrome)
- `107 / 254 pages → 42 %` (book card)

The implementation answers **41 %** at the top of page 107, because
`ProgressMath.pdfFraction(pageIndex, yFraction, totalPages)` measures *pages
fully read + how far down this page we are*:

```
(106 + 0) / 254 = 41.7 % → truncate → 41 %
```

Second question: on the last page the scroll-based formula can never reach 1.0
(until the user scrolls to the very bottom), while the shipped contract
(issue #7) says **arrival** at the last page is completion — `pdfFraction`
returns `1f` for the final page regardless of scroll offset.

Both behaviours are already pinned by `ProgressMathTest`
(`pdf percent counts the current page from its top, not past it`,
`reaching the last page reports completion even at its top`,
`one page book is complete as soon as it is opened`).

## Options considered

1. **Follow the spec example literally** — `percent = currentPage / totalPages`
   → 42 % at page 107. Matches the printed example, but counts a page the user
   has only just opened as finished everywhere, and flips completion a page
   earlier (`≥ 98 %` is evaluated on the same fraction).
2. **Keep the formula, round instead of truncate** — 41.7 % → 42 % at the top
   of page 107. Matches the example too, but only for display: `isCompleted`
   must keep the exact `≥ 98 %` rule, so rounding and completion would read two
   different truths, and every other displayed percent shifts by rounding.
3. **Keep the code and record the deviation (chosen)** — one meaning for
   percent (pages fully read ÷ total), one meaning for completion (≥ 98 % of
   that, or the last page), and the spec example is corrected by erratum.

## Decision

- **percent = pages fully read ÷ total, truncated.** Top of page 107 of 254 →
  41 %; mid-page it advances with the scroll (`106.5/254`).
- **Arrival at the last page = 100 %** (issue #7): `pdfFraction` short-circuits
  to `1f` on the final page, so `isCompleted` fires on arrival, not on scroll.
  A one-page book is complete as soon as it opens.
- The F6 examples' `42 %` is an **erratum**, filed inline in
  `docs/MICRO_PHASES.md` MP-4.4 (same style as the RP-045/D9 erratum).
- `ProgressMathTest` keeps pinning both rules; no code change is part of
  RP-058.

## Consequences

- A user comparing the app to the spec's printed example sees 41 % where the
  doc says 42 % — the erratum is the answer to "why is it one point off?".
- `percent`, `pagesLeft` and `wordsLeft` stay mutually consistent: none of
  them counts the page you are currently reading as finished.
- If the owner later prefers the spec's literal example, the change is one
  commit (`round` instead of `truncate`, or `currentPage / totalPages`) plus
  the matching test edits — no data, schema or persistence impact.

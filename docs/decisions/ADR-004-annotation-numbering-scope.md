# ADR-004: Annotation display-number scope (D9)

## Status
Accepted (2026-10-02, Wave B — owner decision for RP-045).

## Context
`docs/BUILD_PLAN.md` D9 said *"each annotation type has a per-book display
number"* and the data-model paragraph spelled that out as
`ROW_NUMBER() OVER (PARTITION BY type ORDER BY sortKey, createdAt)`. The
shipped contract is the opposite: the user audit asked for a **unified
numbered annotation list** (issue #5), RP-008 (HIGH) enforces it, and
`AnnotationNumbering`, `AnnotationRepository`, the Annotation Center, search,
exports and ~20 tests all number one book-wide sequence.

The two readings differ visibly. Under per-type, a note created third shows
as `#1` in the notes tab and as `#1` again in exports next to a highlight
that is also `#1`; a number spoken aloud or printed on a quote card no longer
identifies anything. Under global, the same annotation carries the same
number in the full list, a type filter, search results, a single-item fetch
and every export — which is what the audit asked for and what every shipped
view already does.

The conflict was never recorded (ADR-004 was reserved for it), so the spec
text and the code disagreed.

## Options considered
1. **One sequence per book, across all types (chosen).** Matches issue #5
   and every shipped path; deleting any annotation renumbers the rest, so
   "1..N with no gaps" holds for the whole book.
2. **One sequence per type**, as D9 was written. Would require reworking the
   repository (it deliberately numbers the unfiltered list *before* it
   filters — RP-008), the pure numbering object, the Annotation Center, the
   exporters and roughly every numbering test, and would give up the
   "same number everywhere" invariant the audit asked for.
3. **Two schemes** (per-type in the list, global in exports). Rejected:
   two numbering rules to explain, test and keep in sync, and the two would
   still disagree in screenshots of the same book.

## Decision
- A book's annotations share **ONE contiguous display sequence `1..N`**
  ordered by `(sortKey, createdAt)` — reading order, not creation order —
  regardless of type. Ties break on `createdAt`; a stable sort keeps exact
  ties in input order, matching the SQL `ORDER BY` the DAO uses.
- Numbers are computed in Kotlin in the repository (SQLite window functions
  need ≥ 3.25, which API 28 devices lack), so the result is identical on
  every API level.
- Every view numbers the **unfiltered** list first and narrows afterwards:
  full list, type filter, search, single-item `get()` and exports all show
  the same number for the same annotation (RP-008).
- The internal `id` is never renumbered and is what exports key on.
- Deletes renumber (contiguous, no gaps); a soft-deleted target reports its
  would-be number from the live rows before it.
- `AnnotationType` only partitions *counts and filters*, never the sequence.

## Spec erratum
`docs/BUILD_PLAN.md` D9, the `ROW_NUMBER()` paragraph and acceptance item 7
now carry a dated erratum pointing here; `docs/MICRO_PHASES.md` MP-2.3 was
corrected too. Nothing in the code changed.

## Consequences
- `AnnotationNumberingTest` (`mixed types share one sequence in reading
  order`, `one thousand mixed annotations form one gapless sequence`) and
  `AnnotationRepositoryTest` (`observe_filteredViews_keepGlobalNumbers`,
  `search_keepsGlobalNumbers_andMatchesQuoteAndNote`,
  `get_returnsGlobalNumber_neverZero`, `create_assignsNextGlobalNumber_mixedTypes`)
  are the executable form of this decision — per-type behaviour would fail
  them.
- A future "numbers by type" UI feature must be a *view* over the same
  sequence (e.g. "#3 of 47" next to a filtered list), never a second
  numbering scheme.
- Open and untouched by this ADR: the ordering choice itself (reading order
  vs "creation order, never reused") still follows D9's default and remains
  an owner question — see `docs/BUILD_PLAN.md` §13 open questions.

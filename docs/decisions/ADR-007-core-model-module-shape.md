# ADR-007: `:core:model` stays an Android library (kotlin-jvm evaluated)

## Status
Accepted (2026-10-03, Wave B / RP-053). Revisit when the build is quiet.

## Context
RP-053 asks two things of `:core:model`: drop the Android dependencies it
does not use, and *evaluate* converting the module from `com.android.library`
to `kotlin("jvm")`.

The module is pure Kotlin — zero `android.*` imports, zero
`androidx.*` imports, zero `kotlinx.coroutines` references in main or test —
so on inspection only `kotlinx.serialization` (used by `Annotation`,
`PdfAnchor`, `ReadingLocation`) plus JUnit are real inputs.

Options considered:

1. **Convert to `kotlin("jvm")`.** Smallest artefact (jar, not AAR), no AGP
   task graph for a module that compiles no Android resources, and an
   honest statement that this is a JVM module.
2. **Stay on `com.android.library`, remove the unused dependencies
   (chosen).** The defect — undeclared, unused Android libraries riding on
   the project's pure core — is fixed either way; the conversion is a
   packaging improvement with no measured defect behind it.

## Decision
- `:core:model` keeps `com.android.library` for now.
- Its dependency block is now exactly:
  `api(libs.serialization.json)` + `testImplementation(libs.junit)`.
  `coroutines-android` (was `api`), `androidx.annotation` and
  `coroutines-test` were removed and verified absent from
  `debugRuntimeClasspath`.
- Conversion to `kotlin("jvm")` is **deferred**, for three recorded reasons:

  1. **Two Kotlin toolchains.** The root build states "AGP 9 built-in
     Kotlin: do NOT apply `org.jetbrains.kotlin.android` anywhere" and pins
     serialization/compose to AGP's Kotlin (2.2.10). Adding classic KGP
     `kotlin("jvm")` to a single module puts a second Kotlin Gradle plugin
     into a build that has deliberately stopped using one; the serialization
     plugin would then have to satisfy both.
  2. **Task-name contract.** The project gate, `docs/evidence`, and the
     concurrent Wave C session all address `:core:model:testDebugUnitTest`.
     A JVM module exposes `:core:model:test`. Changing that mid-wave would
     break every in-flight command for a non-functional gain.
  3. **No measured defect.** The AAR-vs-jar difference buys nothing the
     project can measure today (no size, latency or correctness issue was
     attributed to it), and rule 12 forbids restructuring working builds to
     make a remediation row easier.

## Consequences
- `:core:model` still ships as an AAR and still builds an Android variant
  graph; that is accepted debt, not an oversight.
- Anyone re-adding `kotlinx.coroutines` or `androidx.*` to `:core:model`
  must update this ADR in the same commit — the module's purity is now a
  documented contract.
- When this is revisited (quiet build, post-Wave-B): add
  `org.jetbrains.kotlin.jvm` at the exact KGP version AGP 9 embeds, verify
  `:app:assembleDebug` and every consumer, rename the
  `testDebugUnitTest` gate calls for this module, then re-run the full
  suite.

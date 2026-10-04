package com.example.readflow.document

/**
 * RP-086: how far a background DOCX→EPUB conversion has got.
 *
 * Spec F5's acceptance criterion is that the conversion **runs off the main
 * thread with progress** — it already runs on `Dispatchers.IO`, and this is the
 * progress half. Conversion is engine-internal (the reader never opens a DOCX),
 * so this enum is the whole surface: a monotonic stage plus the overall
 * [fraction] a progress bar can render directly.
 *
 * Pure Kotlin with no Android types, so the ordering contract is host-testable
 * (`ConversionStageTest`).
 *
 * Contract:
 *  - stages are emitted in **declaration order** and a pass never goes back;
 *  - a pass that dies mid-way simply stops emitting — the outcome is always
 *    `DocumentEngineFactory.open`'s `Result`, never this enum;
 *  - each [fraction] is where the pass stands **when that stage starts**, so
 *    the bar is non-decreasing; only [DONE] reaches `1f`.
 */
enum class ConversionStage(
    /**
     * Overall completion for a progress bar, always in `0f..1f`.
     *
     * The split is deliberate rather than uniform: opening the archive and
     * listing its parts are cheap header work, parsing the XML is the step
     * that scales with document size, and writing the EPUB is the step that
     * scales with what was parsed.
     */
    val fraction: Float,
) {
    /** Conversion requested; the archive is not open yet. */
    OPENING(0f),

    /** DOCX parts are being listed and streamed out of the archive. */
    READING(0.10f),

    /** XML is being turned into XHTML — the step that scales with file size. */
    CONVERTING(0.35f),

    /** The normalised EPUB is being written into the conversion cache. */
    WRITING(0.80f),

    /** The cached EPUB is in place and `renameTo` has published it. */
    DONE(1f),
}

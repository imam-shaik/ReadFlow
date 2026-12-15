package com.example.readflow.document

/**
 * F14.1 / ADR-014: immutable capabilities published by an open document engine.
 *
 * Every capability defaults to false. An engine must opt in only after it can
 * honour the behaviour end to end; the reader palette is derived from this
 * contract rather than guessed from a file extension. This prevents dead or
 * misleading authoring controls (N5).
 *
 * Page-space and locator-attached authoring are separate capabilities because
 * their coordinate contracts differ: PDF objects may use stable normalized page
 * geometry, while EPUB/DOCX objects must stay attached to a locator/quote.
 */
data class AnnotationCapabilities(
    /** The engine can report a current text selection. */
    val textSelection: Boolean = false,

    /** Selection text is available for copy, share, or selection search. */
    val selectedTextAvailable: Boolean = false,

    /** The engine itself can draw a native highlight decoration. */
    val nativeHighlight: Boolean = false,

    /** The engine itself can draw a native underline decoration. */
    val nativeUnderline: Boolean = false,

    /** Freehand strokes and shapes can be authored in normalized page space. */
    val pageSpaceVectorAuthoring: Boolean = false,

    /** A stroke segment can be erased without deleting the whole stroke. */
    val partialErase: Boolean = false,

    /** The authoring session supports bounded undo and redo. */
    val undoRedo: Boolean = false,

    /** Individual objects can be selected independently inside a group. */
    val objectSelection: Boolean = false,

    /** Selected objects support reversible move, resize, and rotation. */
    val objectTransforms: Boolean = false,

    /** Freeform and rectangular lasso selection is supported. */
    val lassoSelection: Boolean = false,

    /** Geometric shape authoring is supported. */
    val shapes: Boolean = false,

    /** Editable typed-text objects are supported. */
    val typedText: Boolean = false,

    /** App-private image objects are supported. */
    val images: Boolean = false,

    /** Bundled sticker objects are supported. */
    val stickers: Boolean = false,

    /** Typed text can be attached to a locator/quote instead of page coordinates. */
    val locatorAttachedText: Boolean = false,

    /** Images/stickers can be attached to a locator/quote instead of page coordinates. */
    val locatorAttachedMedia: Boolean = false,

    /** Authoring objects can be included in an export. */
    val objectExport: Boolean = false,
) {
    init {
        require(!selectedTextAvailable || textSelection) {
            "selected text cannot be available without text selection"
        }

        // A dependent tool is truthful only when its coordinate surface is
        // also advertised. PDF page-space authoring currently owns the full
        // normalized-page object workflow; reflow objects remain narrower and
        // locator-attached.
        val hasObjectAuthoring = pageSpaceVectorAuthoring ||
            locatorAttachedText ||
            locatorAttachedMedia
        require(!partialErase || pageSpaceVectorAuthoring) {
            "partial erase requires page-space vector authoring"
        }
        require(!shapes || pageSpaceVectorAuthoring) {
            "shapes require page-space vector authoring"
        }
        require(!typedText || pageSpaceVectorAuthoring || locatorAttachedText) {
            "typed text requires a supported text coordinate surface"
        }
        require(!images || pageSpaceVectorAuthoring || locatorAttachedMedia) {
            "images require a supported media coordinate surface"
        }
        require(!stickers || pageSpaceVectorAuthoring || locatorAttachedMedia) {
            "stickers require a supported media coordinate surface"
        }
        require(!undoRedo || hasObjectAuthoring) {
            "undo and redo require an object authoring surface"
        }
        require(!objectSelection || hasObjectAuthoring) {
            "object selection requires an object authoring surface"
        }
        require(!objectTransforms || (hasObjectAuthoring && objectSelection)) {
            "object transforms require object selection and an authoring surface"
        }
        require(!lassoSelection || (hasObjectAuthoring && objectSelection)) {
            "lasso selection requires object selection and an authoring surface"
        }
        require(!objectExport || hasObjectAuthoring) {
            "object export requires an object authoring surface"
        }
    }

    companion object {
        /** The safe capability set for an engine that has not opted in to anything. */
        val NONE: AnnotationCapabilities = AnnotationCapabilities()
    }
}

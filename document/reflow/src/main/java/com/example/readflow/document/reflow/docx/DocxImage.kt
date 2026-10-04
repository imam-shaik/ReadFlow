package com.example.readflow.document.reflow.docx

/**
 * RP-084: which embedded parts of a DOCX become an `<img>` in the converted
 * EPUB, and how they are described in the OPF manifest.
 *
 * A `w:drawing`/`w:pict`/`w:object` names its picture through
 * `word/_rels/document.xml.rels`. Only parts the reader's WebView can actually
 * paint are carried across: EMF and WMF ship with Word documents every day and
 * are invisible to a browser engine, so emitting them would trade a silent
 * omission for a silent blank placeholder (F5, N10).
 */
internal object DocxImage {

    /**
     * Lower-case extensions WebView draws natively. TIFF, EMF and WMF are
     * deliberately absent — no browser decodes them (rule 13: one named set).
     */
    val SUPPORTED_EXTENSIONS: Set<String> = setOf(
        "png", "jpg", "jpeg", "gif", "bmp", "svg", "webp",
    )

    /** OPF `media-type` per supported extension. */
    private val MEDIA_TYPES: Map<String, String> = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "webp" to "image/webp",
    )

    /** True when [path] (a package or package-relative entry name) is drawable. */
    fun isSupported(path: String): Boolean = extensionOf(path)?.let { it in SUPPORTED_EXTENSIONS } == true

    /** OPF `media-type` for [path]; unknown extensions stay generic. */
    fun mediaType(path: String): String =
        extensionOf(path)?.let { MEDIA_TYPES[it] } ?: DEFAULT_MEDIA_TYPE

    private fun extensionOf(path: String): String? {
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return null
        return name.substring(dot + 1).lowercase()
    }

    /** Fallback so a manifest item is never emitted without a media type. */
    const val DEFAULT_MEDIA_TYPE = "application/octet-stream"
}

package com.example.readflow.model.annotation

/**
 * Pure validation for portable annotation-media references.
 *
 * A supported reference is relative to the app-private annotations root. It
 * contains only bounded slash-separated segments made from ASCII letters,
 * digits, dot, underscore, and hyphen. Dot segments, dotfiles, URI/absolute
 * paths, traversal, malformed segments, and excess depth are rejected.
 */
object AnnotationMediaReference {
    /** Maximum portable reference length. */
    const val MAX_LENGTH: Int = 512

    /** Maximum number of slash-separated segments in one reference. */
    const val MAX_SEGMENTS: Int = 8

    private const val PATH_SEPARATOR = "/"
    private const val CONTENT_URI_PREFIX = "content://"
    private const val DOT_PREFIX = "."
    private const val DOT_SEGMENT = "."
    private const val PARENT_SEGMENT = ".."

    private val SEGMENT_PATTERN = Regex("[A-Za-z0-9._-]+")
    private val WINDOWS_ABSOLUTE_PATH_PATTERN = Regex("^[A-Za-z]:/")

    /**
     * Returns the canonical relative reference, or null when [value] is not a
     * safe portable reference.
     */
    fun normalize(value: String): String? {
        if (value.isBlank() || value.length > MAX_LENGTH) return null
        if (value.startsWith(PATH_SEPARATOR)) return null
        if (value.contains('\\')) return null
        if (value.startsWith(CONTENT_URI_PREFIX, ignoreCase = true)) return null
        if (WINDOWS_ABSOLUTE_PATH_PATTERN.containsMatchIn(value)) return null

        val segments = value.split(PATH_SEPARATOR)
        if (segments.isEmpty() || segments.size > MAX_SEGMENTS) return null
        if (segments.any { segment -> !isSafeSegment(segment) }) return null

        return segments.joinToString(PATH_SEPARATOR)
    }

    /** True only when [value] is already the canonical portable form. */
    fun isCanonical(value: String): Boolean = normalize(value) == value

    private fun isSafeSegment(segment: String): Boolean =
        segment.isNotBlank() &&
            segment != DOT_SEGMENT &&
            segment != PARENT_SEGMENT &&
            !segment.startsWith(DOT_PREFIX) &&
            SEGMENT_PATTERN.matches(segment)
}

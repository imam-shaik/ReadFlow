package com.example.readflow.data

import android.net.Uri
import androidx.core.net.toUri

/**
 * Deep-link surface (E.1, F12.4): notification taps land on the book the
 * reminder is about. Single source for the worker's content intent, the
 * nav-graph `navDeepLink` pattern, and the intent-bus routing in MainActivity.
 *
 * NOTE: the manifest intent-filter cannot reference these constants — keep
 * `android:scheme`/`android:host` in sync with [SCHEME]/[BOOK_HOST] (a mismatch
 * is caught by the Robolectric manifest test in :app).
 *
 * RP-190: ids ride as ONE path segment, in both directions —
 *  - outbound ([bookUri]) the id is [Uri.encoded] so a `/` can never split the
 *    path into a segment the `reader/{bookId}` route would not match;
 *  - inbound ([bookIdFrom]) the (already decoded) segment must be a plain
 *    `[\w-]+` id, so hostile input such as `a%2Fb`, `a/b`, `..`, or a query
 *    injection is rejected before it reaches navigation (a mismatched route
 *    argument is a nav crash).
 */
object DeepLinks {
    const val SCHEME = "readflow"
    const val BOOK_HOST = "book"
    const val ANNOTATION_HOST = "annotation"

    /** Navigation pattern for `navDeepLink` (NavArgument `bookId`). */
    const val BOOK_PATTERN = "$SCHEME://$BOOK_HOST/{bookId}"

    /**
     * RP-205 (BUILD_PLAN 140): deep link #2 - open the reader on a specific
     * 1-based page instead of the saved location.
     */
    const val BOOK_PAGE_PATTERN = "$SCHEME://$BOOK_HOST/{bookId}/page/{page}"

    /** RP-205 (BUILD_PLAN 140): deep link #3 - land on an annotation's book. */
    const val ANNOTATION_PATTERN = "$SCHEME://$ANNOTATION_HOST/{annotationId}"

    /** Page numbers are 1-based; 0 and negatives are never a jump target. */
    const val MIN_PAGE_NUMBER = 1

    /**
     * RP-190: a book/annotation id is exactly one path segment of word
     * characters and dashes (our ids are UUIDs). Anything else — separators,
     * dots, percent-escapes, blank — is hostile and never routed.
     */
    private val ID_PATTERN = Regex("[A-Za-z0-9_-]+")

    /** RP-190: `true` when [id] is safe to place in a single route segment. */
    fun isValidId(id: String?): Boolean = id != null && ID_PATTERN.matches(id)

    /** RP-205: `true` when [page] is a routable 1-based page number. */
    fun isValidPage(page: Int): Boolean = page >= MIN_PAGE_NUMBER

    /**
     * RP-205 (BUILD_PLAN 140): a validated `readflow://book/{id}/page/{page}`
     * target. The path must be EXACTLY `{id}/page/{n}` — the page segment is
     * digits only, parses to an int, and passes [isValidPage]; overflow,
     * `0`, or a second path segment are hostile and return null.
     */
    data class BookPage(val bookId: String, val page: Int)

    fun bookPageFrom(uri: Uri?): BookPage? {
        if (uri == null) return null
        if (uri.scheme != SCHEME || uri.host != BOOK_HOST) return null
        val segments = uri.pathSegments
        if (segments.size != 3 || segments[1] != "page") return null
        val bookId = segments[0].takeIf(::isValidId) ?: return null
        val page = segments[2]
            .takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?.toIntOrNull()
            ?.takeIf(::isValidPage)
            ?: return null
        return BookPage(bookId, page)
    }

    /**
     * RP-205 (BUILD_PLAN 140): parse + validate `readflow://annotation/{id}` —
     * same single-segment id rules as [bookIdFrom]; the caller resolves the
     * owning book before navigating.
     */
    fun annotationIdFrom(uri: Uri?): String? {
        if (uri == null) return null
        if (uri.scheme != SCHEME || uri.host != ANNOTATION_HOST) return null
        if (uri.pathSegments.size != 1) return null
        return uri.lastPathSegment?.takeIf(::isValidId)
    }

    /**
     * RP-190: parse + validate a VIEW intent URI — returns the book id only
     * when scheme, host, and the decoded id segment all check out; `null`
     * means "not our link / hostile — ignore". The path must be EXACTLY one
     * segment (`readflow://book/a/b` has two and is not our shape), and that
     * segment must survive [isValidId] after decoding (`a%2Fb` does not).
     */
    fun bookIdFrom(uri: Uri?): String? {
        if (uri == null) return null
        if (uri.scheme != SCHEME || uri.host != BOOK_HOST) return null
        if (uri.pathSegments.size != 1) return null
        return uri.lastPathSegment?.takeIf(::isValidId)
    }

    /** RP-190: outbound URIs encode the id so it stays a single path segment. */
    fun bookUri(bookId: String) = "$SCHEME://$BOOK_HOST/${Uri.encode(bookId)}".toUri()

    /**
     * RP-205: outbound page link (tests + future notification "open at page").
     * The page rides as a plain number — no encoding needed — and the id is
     * encoded exactly like [bookUri].
     */
    fun bookPageUri(bookId: String, page: Int) =
        "$SCHEME://$BOOK_HOST/${Uri.encode(bookId)}/page/$page".toUri()

    /** RP-205: outbound annotation link (tests + future notification use). */
    fun annotationUri(annotationId: String) =
        "$SCHEME://$ANNOTATION_HOST/${Uri.encode(annotationId)}".toUri()
}

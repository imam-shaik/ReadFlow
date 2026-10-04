package com.example.readflow.document

import com.example.readflow.model.ReadingLocation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * F9.8 (RP-126): the chapter auto-label for a bookmark created at [location] -
 * the TOC entry the position sits in, or null when the document has no TOC,
 * the title is blank, or the position is before the first entry. Never an
 * engine anchor key: identity lives in the stored anchor, this label only
 * names where the bookmark is.
 *
 * PDF: the deepest outline entry whose page is at or before the page - a
 * blank enclosing title yields null rather than an ancestor's or sibling's
 * name (no fabricated labels). Reflow: the first titled entry pointing at the
 * same spine file, fragments ignored. EPUB TOC entries carry no positions
 * (only the resolved href), so inside one file the earliest titled entry
 * names it - an approximation documented here rather than invented precision.
 */
fun chapterLabelFor(toc: List<TocItem>, location: ReadingLocation): String? {
    val flat = flattenToc(toc)
    return when (location) {
        is ReadingLocation.Pdf -> flat
            .lastOrNull { entry ->
                val page = (entry.location as? ReadingLocation.Pdf)?.page
                page != null && page in 0..location.page
            }
            ?.title
            ?.takeIf { it.isNotBlank() }

        is ReadingLocation.Reflow -> {
            val here = hrefPath(location.locatorJson) ?: return null
            flat.firstOrNull { entry ->
                val path = (entry.location as? ReadingLocation.Reflow)
                    ?.let { hrefPath(it.locatorJson) }
                entry.title.isNotBlank() && path != null && sameResource(path, here)
            }?.title
        }
    }
}

/** Parent before children, so "deepest"/"first" follow document order. */
private fun flattenToc(items: List<TocItem>): List<TocItem> = buildList {
    for (item in items) {
        add(item)
        addAll(flattenToc(item.children))
    }
}

/**
 * The resource path of a locator JSON's `href`: fragment and query stripped,
 * scheme dropped so an absolute URL and its relative form compare equal.
 * Null when the JSON carries no usable href.
 */
private fun hrefPath(locatorJson: String): String? {
    val href = runCatching {
        Json.parseToJsonElement(locatorJson).jsonObject["href"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()
    val path = href
        ?.substringBefore('#')
        ?.substringBefore('?')
        ?.substringAfter("://")
        ?.removePrefix("./")
        ?.trimEnd('/')
    return path?.takeIf { it.isNotEmpty() }
}

/** True when both paths name the same file, absolute vs relative allowed. */
private fun sameResource(a: String, b: String): Boolean =
    a == b || a.endsWith("/$b") || b.endsWith("/$a")

/**
 * F6 chapter progress (RP-130): the chapter a position sits in, how many
 * titled chapters the document has, and how far through that chapter it is.
 * [chapterProgressOf] returns null when the TOC has no titled entry covering
 * the position: the reader hides the chapter row instead of inventing one.
 * [fraction] is null when the chapter start cannot be resolved — the reader
 * then shows `Chapter 4 of 12` without a percentage rather than a guess.
 */
data class ChapterProgress(
    /** Titled heading of the chapter (never blank — blank titles excluded). */
    val title: String,
    /** 0-based index among titled entries, document order. */
    val index: Int,
    /** Number of titled entries in the flattened TOC. */
    val count: Int,
    /** 0..1 through this chapter; null when no boundary is known. */
    val fraction: Float?,
)

/**
 * Chapter progress at [location] over [toc] (F6: `Chapter 4 of 12 · chapter
 * 63 %`). [totalUnits] is the PDF page count or the reflow position count
 * (0 = unknown, which ends the last chapter only when a next entry does not).
 * [firstPositionByHref] supplies reflow chapter starts (see
 * [firstPositionsByHref]); it is ignored for PDF, whose outline carries pages.
 *
 * Matching mirrors [chapterLabelFor]: PDF takes the deepest titled outline
 * entry at or before the page; reflow takes the first titled entry pointing
 * at the current spine resource (fragments/queries ignored). A chapter runs
 * until the next titled entry in document order, else until [totalUnits].
 */
fun chapterProgressOf(
    toc: List<TocItem>,
    location: ReadingLocation,
    totalUnits: Int,
    firstPositionByHref: Map<String, Int> = emptyMap(),
): ChapterProgress? {
    val titled = flattenToc(toc).filter { it.title.isNotBlank() }
    if (titled.isEmpty()) return null
    return when (location) {
        is ReadingLocation.Pdf -> {
            val start = titled.lastOrNull { entry ->
                val page = (entry.location as? ReadingLocation.Pdf)?.page
                page != null && page <= location.page
            } ?: return null
            val index = titled.indexOf(start)
            val startPage = (start.location as ReadingLocation.Pdf).page
            val endPage = titled.getOrNull(index + 1)
                ?.let { (it.location as? ReadingLocation.Pdf)?.page }
                ?.takeIf { it > startPage }
                // Same guard the reflow branch uses: an unknown total (0) is
                // "no page count", not a chapter that ends on its first page —
                // otherwise (current - start) / (0 - startPage) reports a
                // fraction the book cannot justify, and a total equal to
                // startPage would divide by zero.
                ?: totalUnits.takeIf { it > startPage }
            val fraction = endPage?.let { end ->
                val current = location.page + location.yFraction
                ((current - startPage) / (end - startPage)).coerceIn(0f, 1f)
            }
            ChapterProgress(title = start.title, index = index, count = titled.size, fraction = fraction)
        }

        is ReadingLocation.Reflow -> {
            val here = hrefPath(location.locatorJson) ?: return null
            val start = titled.firstOrNull { entry ->
                val path = (entry.location as? ReadingLocation.Reflow)
                    ?.let { hrefPath(it.locatorJson) }
                path != null && sameResource(path, here)
            } ?: return null
            val index = titled.indexOf(start)
            val startUnit = firstPositionOf(start, firstPositionByHref)
            val fraction = startUnit?.let { from ->
                val endUnit = titled.getOrNull(index + 1)
                    ?.let { firstPositionOf(it, firstPositionByHref) }
                    ?.takeIf { it > from }
                    ?: totalUnits.takeIf { it > from }
                endUnit?.let { end ->
                    ((location.position - from).toFloat() / (end - from)).coerceIn(0f, 1f)
                }
            }
            ChapterProgress(title = start.title, index = index, count = titled.size, fraction = fraction)
        }
    }
}

/** The recorded first scan position of [entry]'s resource, tolerant of `./`, absolute, and fragment forms. */
private fun firstPositionOf(entry: TocItem, bounds: Map<String, Int>): Int? {
    val path = (entry.location as? ReadingLocation.Reflow)
        ?.let { hrefPath(it.locatorJson) }
        ?: return null
    return bounds[path] ?: bounds.entries.firstOrNull { sameResource(it.key, path) }?.value
}

/**
 * The first scan index whose locator points at each resource — the reflow
 * chapter starts [chapterProgressOf] reads. Pure over [locationAt] (the
 * session's `locationForPage`), so tests drive it with a fake position list;
 * a null position stops the scan. Index space is the same position space the
 * reader derives reflow pages from (D7).
 */
fun firstPositionsByHref(totalPositions: Int, locationAt: (Int) -> ReadingLocation?): Map<String, Int> {
    val starts = LinkedHashMap<String, Int>()
    for (index in 0 until totalPositions) {
        val location = locationAt(index) ?: break
        val path = (location as? ReadingLocation.Reflow)
            ?.let { hrefPath(it.locatorJson) }
            ?: continue
        // First index wins: later positions in the same resource are *not*
        // its chapter start, or every chapter after the first would begin
        // wherever the scan happened to see the resource again.
        if (path !in starts) starts[path] = index
    }
    return starts
}

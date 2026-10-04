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

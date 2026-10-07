package com.example.readflow.feature.reader

import com.example.readflow.document.TocItem

/**
 * RP-140 (F7): the TOC sheet's row model. The engine hands the sheet a tree
 * (PDF outlines nest by design); the sheet renders a flat list, so these
 * helpers flatten it parent-before-children - the same document order the
 * engine's chapter index ([com.example.readflow.document.chapterProgressOf])
 * counts in - while remembering each row's depth for indentation.
 */

/** One rendered TOC row: the entry plus its depth in the tree (0 = top). */
internal data class TocRow(val item: TocItem, val depth: Int)

/** Pre-order flatten: parent first, then its children, depths included. */
internal fun tocRows(items: List<TocItem>, depth: Int = 0): List<TocRow> =
    buildList {
        for (item in items) {
            add(TocRow(item, depth))
            addAll(tocRows(item.children, depth + 1))
        }
    }

/**
 * The row the engine's chapter index points at, or -1 when there is no
 * active chapter. The index counts titled entries only (blank titles are
 * never a chapter), so the lookup walks that same titled subsequence and
 * then finds the row by identity - blank entries around it cannot shift
 * the result.
 */
internal fun activeTocRowIndex(rows: List<TocRow>, chapterIndex: Int): Int {
    val active = rows
        .filter { it.item.title.isNotBlank() }
        .getOrNull(chapterIndex)
        ?.item
        ?: return -1
    return rows.indexOfFirst { it.item === active }
}

package com.example.readflow.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * F9.7 annotation export: Markdown (human), HTML (human, printable) and JSON
 * (machine round-trip), each carrying stable annotation ids, the book-wide
 * display number (D9 as amended by ADR-004) and a page label where the anchor
 * knows its page. Pure Kotlin, no Android imports — unit-testable (rule 7).
 *
 * Numbers are computed **here**, not read from [Annotation.displayNumber], so
 * an exporter can never emit `0` for a forgotten-to-number input: every format
 * runs the same `AnnotationNumbering` sequence the repository, the list UI and
 * the PDF summary already use.
 */
object AnnotationExport {

    /** Serializable export row — stable field names are the round-trip contract. */
    @Serializable
    data class Row(
        val id: String,
        val displayNumber: Int,
        val type: String,
        val sortKey: Double,
        val quote: String? = null,
        val note: String? = null,
        val label: String? = null,
        val pageLabel: String? = null,
        val createdAt: Long,
        /**
         * F14.1 / ADR-013: raw versioned authoring payload. The JSON export
         * carries it verbatim so malformed or newer payloads remain
         * recoverable instead of being silently discarded.
         */
        val objectPayloadJson: String? = null,
    )

    /**
     * Human page label for an export row: a PDF anchor's page index + 1 (the
     * same 1-based label `PdfEngine.search` reports), `null` for reflow
     * anchors — their `sortKey` is a 0..1 progression, which is not a page.
     * Never throws on foreign/legacy anchor JSON.
     */
    fun pageLabelFor(annotation: Annotation): String? =
        runCatching {
            val page = ANCHOR_JSON.decodeFromString<PdfAnchor>(annotation.anchorJson).page
            (page + PAGE_NUMBER_BASE).toString()
        }.getOrNull()

    fun rowsOf(
        items: List<Annotation>,
        pageLabelOf: (Annotation) -> String? = ::pageLabelFor,
    ): List<Row> {
        val numbers = AnnotationNumbering.numbers(
            items = items,
            sortKeyOf = { it.sortKey },
            createdAtOf = { it.createdAt },
        )
        return items.mapIndexed { index, item ->
            Row(
                id = item.id,
                displayNumber = numbers[index],
                type = item.type.name,
                sortKey = item.sortKey,
                quote = item.quote,
                note = item.noteText,
                label = item.label,
                pageLabel = pageLabelOf(item),
                objectPayloadJson = item.objectPayloadJson,
                createdAt = item.createdAt,
            )
        }
    }

    fun toJson(
        items: List<Annotation>,
        bookTitle: String,
        pageLabelOf: (Annotation) -> String? = ::pageLabelFor,
    ): String = Json.encodeToString(
        ExportPayload(
            book = bookTitle,
            annotations = rowsOf(items, pageLabelOf),
        ),
    )

    fun toMarkdown(
        items: List<Annotation>,
        bookTitle: String,
        pageLabelOf: (Annotation) -> String? = ::pageLabelFor,
    ): String = buildString {
        append("# ").append(bookTitle).append(" — annotations\n\n")
        append("_Exported from ReadFlow · ")
        append(items.size)
        append(" items · ids are stable_\n\n")
        rowsOf(items, pageLabelOf).forEach { row ->
            append("## ").append(row.displayNumber).append(". ")
            append(row.type.lowercase().replaceFirstChar(Char::uppercase))
            row.label?.let { label -> append(" · ").append(label) }
            row.pageLabel?.let { page -> append(" · p. ").append(page) }
            append('\n')
            row.quote?.takeIf { it.isNotBlank() }?.let { quote ->
                append("> ").append(quote.replace("\n", "\n> ")).append('\n')
            }
            row.note?.takeIf { it.isNotBlank() }?.let { note ->
                append('\n').append(note).append('\n')
            }
            append("\n_").append(row.id).append("_\n\n")
        }
    }

    /**
     * RP-046 (F9.7): standalone HTML summary. Every piece of user text goes
     * through [escapeHtml] — a quote or note containing `<script>` must leave
     * the app as data, not as markup someone's browser runs (spec §7.3).
     */
    fun toHtml(
        items: List<Annotation>,
        bookTitle: String,
        pageLabelOf: (Annotation) -> String? = ::pageLabelFor,
    ): String = buildString {
        append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        append("<title>").append(escapeHtml(bookTitle)).append(" — annotations</title>\n")
        append("<style>\n")
        append("body{font-family:system-ui,sans-serif;margin:2rem;color:#111}\n")
        append("h1{font-size:1.5rem}h2{font-size:1.05rem;margin-bottom:.2rem}\n")
        append(".meta,.id{color:#666;font-size:.85rem}\n")
        append("blockquote{margin:.3rem 0 .3rem 1rem;padding-left:.6rem;border-left:3px solid #ccc}\n")
        append(".annotation{margin:1.2rem 0}\n")
        append("</style>\n</head>\n<body>\n")
        append("<h1>").append(escapeHtml(bookTitle)).append(" — annotations</h1>\n")
        append("<p class=\"meta\">Exported from ReadFlow · ")
        append(items.size)
        append(" items · ids are stable</p>\n")
        rowsOf(items, pageLabelOf).forEach { row ->
            append("<section class=\"annotation\" data-id=\"")
            append(escapeHtml(row.id))
            append("\">\n<h2>")
            append(row.displayNumber).append(". ")
            append(escapeHtml(row.type.lowercase().replaceFirstChar(Char::uppercase)))
            row.label?.let { append(" · ").append(escapeHtml(it)) }
            row.pageLabel?.let { append(" · p. ").append(escapeHtml(it)) }
            append("</h2>\n")
            row.quote?.takeIf { it.isNotBlank() }?.let {
                append("<blockquote>").append(escapeHtml(it)).append("</blockquote>\n")
            }
            row.note?.takeIf { it.isNotBlank() }?.let {
                append("<p class=\"note\">").append(escapeHtml(it)).append("</p>\n")
            }
            append("<p class=\"id\">").append(escapeHtml(row.id)).append("</p>\n")
            append("</section>\n")
        }
        append("</body>\n</html>\n")
    }

    /** Round-trip: parse JSON back to rows (order and ids preserved). */
    fun fromJson(json: String): List<Row> =
        Json.decodeFromString<ExportPayload>(json).annotations

    /** Text-node/attribute escaping for the HTML exporter (spec §7.3). */
    fun escapeHtml(value: String): String = buildString(value.length) {
        value.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    /** First page number is 1 (rule 13: no magic numbers). */
    private const val PAGE_NUMBER_BASE = 1

    /** Anchor JSON is written with `ignoreUnknownKeys` by the data layer (Entities.Mappers). */
    private val ANCHOR_JSON = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class ExportPayload(
        val book: String,
        val annotations: List<Row>,
    )
}

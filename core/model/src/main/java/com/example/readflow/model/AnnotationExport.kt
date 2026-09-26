package com.example.readflow.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * F9.7 annotation export: Markdown (human) and JSON (machine round-trip) with
 * stable annotation ids and per-type display numbers (D9). Pure Kotlin, no
 * Android imports — unit-testable (rule 7).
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
    )

    fun rowsOf(items: List<Annotation>, pageLabelOf: (Annotation) -> String? = { null }): List<Row> =
        items.map { item ->
            Row(
                id = item.id,
                displayNumber = item.displayNumber,
                type = item.type.name,
                sortKey = item.sortKey,
                quote = item.quote,
                note = item.noteText,
                label = item.label,
                pageLabel = pageLabelOf(item),
                createdAt = item.createdAt,
            )
        }

    fun toJson(items: List<Annotation>, bookTitle: String): String {
        val payload = Json.encodeToString(
            ExportPayload(
                book = bookTitle,
                annotations = rowsOf(items),
            ),
        )
        return payload
    }

    fun toMarkdown(items: List<Annotation>, bookTitle: String): String = buildString {
        append("# ").append(bookTitle).append(" — annotations\n\n")
        append("_Exported from ReadFlow · ")
        append(items.size)
        append(" items · ids are stable_\n\n")
        items.forEach { item ->
            append("## ").append(item.displayNumber).append(". ")
            append(item.type.name.lowercase().replaceFirstChar(Char::uppercase))
            item.label?.let { label -> append(" · ").append(label) }
            append('\n')
            item.quote?.takeIf { it.isNotBlank() }?.let { quote ->
                append("> ").append(quote.replace("\n", "\n> ")).append('\n')
            }
            item.noteText?.takeIf { it.isNotBlank() }?.let { note ->
                append('\n').append(note).append('\n')
            }
            append("\n_").append(item.id).append("_\n\n")
        }
    }

    /** Round-trip: parse JSON back to rows (order and ids preserved). */
    fun fromJson(json: String): List<Row> =
        Json.decodeFromString<ExportPayload>(json).annotations

    @Serializable
    private data class ExportPayload(
        val book: String,
        val annotations: List<Row>,
    )
}

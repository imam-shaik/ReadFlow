package com.example.readflow.model

enum class BookFormat(val extension: String, val label: String) {
    PDF("pdf", "PDF"),
    EPUB("epub", "EPUB"),
    DOCX("docx", "DOCX"),
    DOC("doc", "DOC"),
}

enum class BookStatus { NOT_STARTED, READING, PAUSED, COMPLETED, ARCHIVED }

enum class IndexState { PENDING, READY, FAILED }

/** Library domain model (spec F1). [storedPath] is the app-private copy (D6). */
data class Book(
    val id: String,
    val title: String,
    val author: String?,
    val format: BookFormat,
    val sha256: String,
    val sizeBytes: Long,
    val storedPath: String,
    val readablePath: String?,
    val coverPath: String?,
    val totalPages: Int?,
    val totalWords: Int?,
    val status: BookStatus,
    val favorite: Boolean,
    val importedAt: Long,
    val lastOpenedAt: Long?,
    val languageTag: String?,
    val indexState: IndexState,
    val progress: ProgressSnapshot,
) {
    val pagesLeft: Int get() = progress.pagesLeft
    val percent: Int get() = progress.percent
}

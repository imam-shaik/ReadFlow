package com.example.readflow.document.reflow

import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat

/**
 * Reflow engine entry point (spec §4.3, D7): Readium-backed sessions for EPUB.
 * The Readium navigator integration lands in MP-7; until then opening honestly
 * reports the typed Unsupported error instead of faking a reader.
 */
class ReflowEngineFactory : DocumentEngineFactory {
    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        when (book.format) {
            BookFormat.EPUB ->
                Result.failure(AppError.Unsupported("EPUB books can't be opened yet in this build."))
            else -> Result.failure(AppError.Unsupported())
        }
}

package com.example.readflow.document

import android.graphics.Bitmap
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Table-of-contents entry (PDF outline or reflow heading). */
data class TocItem(
    val title: String,
    val location: ReadingLocation,
    val children: List<TocItem> = emptyList(),
)

data class SearchHit(
    val location: ReadingLocation,
    val excerpt: String,
    val pageLabel: String,
)

/** A window of plain text with positions — feeds speed reading and future TTS (D11). */
data class TextWindow(
    val text: String,
    val from: ReadingLocation,
    val next: ReadingLocation?,
    /** Per-token source locations (same count as whitespace-split tokens when available). */
    val tokenLocations: List<ReadingLocation> = emptyList(),
)

/**
 * An open document. Engines implement this behind interfaces; UI never touches a
 * PDF/EPUB library directly (N6). One session per open book; always close().
 */
interface DocumentSession : AutoCloseable {
    val bookId: String
    val toc: List<TocItem>
    val progress: StateFlow<ProgressSnapshot>

    /**
     * Engine-owned reader surface for toolkit-rendered formats (EPUB — F4/N6).
     * Null when the engine renders through [renderRegion] (PDF). `feature/reader`
     * embeds it in a plain container; no engine type crosses the boundary.
     */
    val readerFragmentHost: ReaderFragmentHost? get() = null

    fun currentLocation(): ReadingLocation
    suspend fun goTo(location: ReadingLocation)

    suspend fun search(query: String): List<SearchHit>

    /** Plain text for speed reading, starting at [from], up to [maxChars]. */
    suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow

    /**
     * Location after advancing [tokensRead] whitespace tokens from [from] — maps a
     * speed-reading stop position back to a reader position (F11 exit mapping).
     * Returns null when the engine cannot map tokens (caller keeps the saved position).
     */
    suspend fun locationAfterTokens(from: ReadingLocation, tokensRead: Int): ReadingLocation? = null

    /** Render a normalized page region (PDF crop); reflow engines return null (view capture used). */
    suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap?

    /**
     * Cover bitmap per F2 (PDF page 1 / EPUB publication cover); null when the
     * format has none — the caller generates a typographic fallback instead of
     * ever showing a generic file icon.
     */
    suspend fun coverBitmap(maxWidthPx: Int): Bitmap? = null

    /** Apply a highlight decoration for the active engine; returns engine-specific token. */
    suspend fun applyHighlight(id: String, location: ReadingLocation, color: Int): Boolean
    suspend fun removeHighlight(id: String)

    /**
     * F9.2: the current text selection as an anchor location (reflow engines
     * return the selection locator); null when nothing is selected or the
     * format cannot select text (scanned PDFs — honest null, edgecase §111).
     */
    suspend fun currentSelection(): ReadingLocation? = null

    /** Clears the active text selection, if the engine supports one. */
    fun clearSelection() = Unit
}

/**
 * Opens [book] into a [DocumentSession]. Implemented per format; bound by Hilt in :app.
 * [password] is null on first open; retry with a non-null password on WrongPassword.
 */
fun interface DocumentEngineFactory {
    suspend fun open(book: Book, password: String?): Result<DocumentSession>
}

/** Typed engine failures reuse AppError (spec §4.3). */
typealias EngineResult<T> = Result<T>
typealias EngineError = AppError

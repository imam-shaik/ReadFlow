package com.example.readflow.document

import android.graphics.Bitmap
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormPoint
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
    /**
     * Issue #8: glyph-accurate rects of the match in 0..1 page space — the
     * reader draws a live marker over every hit while search is open so results
     * are visible on the page itself, not only in the results sheet.
     */
    val rects: List<NormRect> = emptyList(),
    /** Character index of the match start inside the page text (hit ordering). */
    val textStartIndex: Int = 0,
    /**
     * RP-127 (F7): identity of the hit inside one published result list. The
     * reader assigns it when results are delivered; result rows key on it so
     * two identical excerpts at the same location stay distinct rows instead
     * of colliding as list keys (a runtime crash).
     */
    val id: String = "",
)

/**
 * Issue #8: a word hit under a tap on a rendered page — the word text, its own
 * 0..1 page-space rect, and the rect of the text line containing it (platform
 * bounds are line boxes). Engines whose formats render through
 * [DocumentSession.renderRegion] can fill this from text geometry; the PDF
 * engine derives it from the API 35+ page-text bounds.
 */
data class PdfTextHit(
    val word: String,
    val rect: NormRect,
    val lineRect: NormRect,
    /** Audit gap fix: every glyph-accurate rect of the hit (multi-line words). */
    val rects: List<NormRect> = listOf(rect),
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
     * F14.1 / ADR-014: truthful authoring capabilities for this open session.
     * The default denies every capability, so an engine that has not explicitly
     * implemented a behaviour cannot accidentally expose a dead palette action.
     */
    val annotationCapabilities: AnnotationCapabilities
        get() = AnnotationCapabilities.NONE

    /**
     * Engine-owned reader surface for toolkit-rendered formats (EPUB — F4/N6).
     * Null when the engine renders through [renderRegion] (PDF). `feature/reader`
     * embeds it in a plain container; no engine type crosses the boundary.
     */
    val readerFragmentHost: ReaderFragmentHost? get() = null

    fun currentLocation(): ReadingLocation
    suspend fun goTo(location: ReadingLocation)

    /**
     * RP-108 (F5): format-neutral page navigation — the location of the engine's
     * derived page [pageIndex] (0-based, matching `progress.currentPage - 1`),
     * or null when the format has no page concept (reflow engines with no
     * resolved positions). The caller keeps the current position on null rather
     * than guessing a page number of the wrong type.
     */
    fun locationForPage(pageIndex: Int): ReadingLocation? = null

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

    /**
     * Apply a text-marking decoration for the active engine; returns whether
     * the engine actually rendered it. RP-109 (F9.2): [style] selects fill,
     * underline or strike — reflow engines honour what Readium 3.3.0 can draw
     * (highlight, underline) and honestly return false otherwise (ADR-006);
     * PDF returns false too, because the app's own overlay draws every style.
     *
     * Contract (RP-096): `false` is a **successful** outcome, not a failure —
     * it means "the engine drew nothing, the caller's overlay owns the mark".
     * Callers must persist and redraw the decoration exactly the same way on
     * both results; nothing is rolled back on `false`, and no exception is
     * thrown for a style the engine cannot draw. The return value exists only
     * so a caller can tell "rendered by the toolkit" from "rendered by us".
     */
    suspend fun applyHighlight(
        id: String,
        location: ReadingLocation,
        color: Int,
        style: HighlightStyle = HighlightStyle.FILL,
    ): Boolean

    suspend fun removeHighlight(id: String)

    /**
     * F9.2: the current text selection as an anchor location (reflow engines
     * return the selection locator); null when nothing is selected or the
     * format cannot select text (scanned PDFs — honest null, edgecase §111).
     */
    suspend fun currentSelection(): ReadingLocation? = null

    /**
     * RP-109 (F9.2): the exact text of the current selection — what Copy,
     * Share and selection search operate on — or null when the engine cannot
     * report it (Readium's [org.readium.r2.navigator.Selection] carries only a
     * locator and a rect, so EPUB may honestly have nothing to act on: ADR-006).
     */
    suspend fun selectedText(): String? = null

    /**
     * Issue #8: the word under a tap on a rendered page, or null when the point
     * lands on no text or the format cannot map points to text (reflow renders
     * through the toolkit; scanned PDFs have no text layer — honest null).
     * [normX]/[normY] are 0..1 page-space coordinates.
     */
    suspend fun wordAt(page: Int, normX: Float, normY: Float): PdfTextHit? = null

    /**
     * Audit gap fix: the exact text matching [query] on [page] as a word hit —
     * the word text plus per-match glyph-accurate rects (platform search
     * bounds) — or null when the query is absent / unsupported. [occurrence]
     * selects which match of the query on the page is returned (0-based).
     */
    suspend fun wordRectsFor(page: Int, query: String, occurrence: Int = 0): PdfTextHit? = null

    /** Clears the active text selection, if the engine supports one. */
    fun clearSelection() = Unit

    /**
     * D.2 typography (F4 / F13): live reflow presentation changes. No-op default:
     * PDF renders pages as authored. Implementations map these neutral values to
     * their toolkit's preferences; a null value means "unset — follow the book".
     */
    fun applyTypography(values: TypographyValues) = Unit

    /**
     * Issue #9: draws freehand ink strokes permanently onto the rendered page
     * bitmap. `PdfRenderer` renders into an ARGB bitmap the app owns, so ink is
     * composited with the platform Canvas — the platform API cannot write PDF
     * annotation objects, and no third-party library is added for this (N6/D4).
     * Returns the bitmap with ink baked in, or null when the page cannot render.
     */
    suspend fun renderFlattenedPage(page: Int, scale: Float, ink: List<InkStroke>): Bitmap? =
        renderRegion(page, FULL_PAGE_RECT, scale)?.let { bitmap ->
            com.example.readflow.document.InkRenderer.drawInk(
                bitmap,
                ink,
            )
        }

    companion object {
        /** Full-page region constant shared by flatten/render callers. */
        val FULL_PAGE_RECT = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

/**
 * RP-109 (F9.2): how a selection is marked. Neutral across engines (N6): PDF
 * draws all three through the app's own overlay; reflow maps FILL/UNDERLINE to
 * Readium's `Decoration.Style` and refuses STRIKE (ADR-006).
 */
enum class HighlightStyle {
    /** Translucent colour block over the text (spec default). */
    FILL,

    /** Rule under the text. */
    UNDERLINE,

    /** Rule through the text. */
    STRIKE,
}

/**
 * D.2: neutral typography payload crossing the engine boundary (N6 — no Readium
 * types outside :document:reflow). Sizes are percent of the book default; the
 * spacing multipliers and booleans map 1:1 onto reflow preferences. `null`
 * fields stay unset (publisher styles win).
 */
data class TypographyValues(
    val fontFamily: String? = null,
    val fontSizePercent: Int? = null,
    val lineHeight: Double? = null,
    val paragraphSpacing: Double? = null,
    val pageMargins: Double? = null,
    val justify: Boolean? = null,
    val hyphenation: Boolean? = null,
) {
    companion object {
        /** D.2 font-family CSS names accepted across the settings boundary (Readium embedded set). Single source for the settings UI. */
        val SUPPORTED_FONT_FAMILIES = setOf(
            "sans-serif",
            "serif",
            "monospace",
            "OpenDyslexic",
            "AccessibleDfA",
            "iA Writer Duospace",
        )

        /** D.2: font-size preference is a percent of the book default (100 = book size). */
        const val FONT_SIZE_BASE_PERCENT = 100.0
    }
}

/**
 * Issue #9: composites freehand ink onto a rendered page bitmap — the shared
 * smoothing + pressure pipeline used by both the live ink canvas (preview) and
 * the flattened export/overlay path. Pure bitmap maths, unit-testable geometry.
 */
object InkRenderer {

    /** Draws [ink] onto [bitmap] in place and returns it for chaining. */
    fun drawInk(bitmap: Bitmap, ink: List<InkStroke>): Bitmap {
        if (ink.isEmpty()) return bitmap
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
        ink.forEach { stroke ->
            val smoothed = smooth(stroke.points)
            if (smoothed.size < 2) {
                // A tap leaves one point — draw a dot sized to the stroke.
                smoothed.firstOrNull()?.let { p ->
                    paint.style = android.graphics.Paint.Style.FILL
                    paint.color = stroke.colorArgb
                    canvas.drawCircle(
                        p.x * bitmap.width,
                        p.y * bitmap.height,
                        stroke.widthDp * bitmap.width / STROKE_WIDTH_DIVISOR / DOT_RADIUS_FACTOR,
                        paint,
                    )
                    paint.style = android.graphics.Paint.Style.STROKE
                }
                return@forEach
            }
            paint.color = stroke.colorArgb
            paint.strokeWidth = stroke.widthDp * bitmap.width / STROKE_WIDTH_DIVISOR
            val path = android.graphics.Path()
            path.moveTo(smoothed[0].x * bitmap.width, smoothed[0].y * bitmap.height)
            for (i in 1 until smoothed.size) {
                path.lineTo(smoothed[i].x * bitmap.width, smoothed[i].y * bitmap.height)
            }
            canvas.drawPath(path, paint)
        }
        return bitmap
    }

    /**
     * Catmull-Rom → Bézier smoothing of a raw pointer path: every interior
     * point becomes a curve segment through centripetal-ish midpoints, which
     * removes the angular “wireframe” look of raw polyline ink without moving
     * the path away from the input samples. Returns the sampled curve points.
     */
    fun smooth(points: List<NormPoint>, segmentsPerCurve: Int = SMOOTH_SEGMENTS): List<NormPoint> {
        if (points.size <= 2) return points
        val out = mutableListOf<NormPoint>()
        out.add(points.first())
        for (i in 0 until points.size - 1) {
            val p0 = points.getOrElse(i - 1) { points[i] }
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = points.getOrElse(i + 2) { points[i + 1] }
            for (s in 1..segmentsPerCurve) {
                val t = s.toFloat() / segmentsPerCurve
                out.add(catmullRom(p0, p1, p2, p3, t))
            }
        }
        return out
    }

    /** One Catmull-Rom evaluation — the standard 0.5-tension uniform spline. */
    private fun catmullRom(p0: NormPoint, p1: NormPoint, p2: NormPoint, p3: NormPoint, t: Float): NormPoint {
        val t2 = t * t
        val t3 = t2 * t
        return NormPoint(
            x = 0.5f * ((2 * p1.x) + (-p0.x + p2.x) * t +
                (2 * p0.x - 5 * p1.x + 4 * p2.x - p3.x) * t2 +
                (-p0.x + 3 * p1.x - 3 * p2.x + p3.x) * t3),
            y = 0.5f * ((2 * p1.y) + (-p0.y + p2.y) * t +
                (2 * p0.y - 5 * p1.y + 4 * p2.y - p3.y) * t2 +
                (-p0.y + 3 * p1.y - 3 * p2.y + p3.y) * t3),
        )
    }

    /** Curve samples between each pair of input points (smoothness vs. cost). */
    const val SMOOTH_SEGMENTS = 8

    /** Stroke widths are persisted in dips; 1 dip = 1/1000 of the page width here. */
    const val STROKE_WIDTH_DIVISOR = 1000f

    /** A single tap renders as a dot whose RADIUS is half the stroke width. */
    const val DOT_RADIUS_FACTOR = 2f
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

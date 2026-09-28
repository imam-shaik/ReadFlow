package com.example.readflow.document.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.PdfTextHit
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.RenderBudget
import java.io.File
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * PDF engine (spec §4.3 / §5.4, N6, WS-7): platform PdfRenderer-backed session.
 *
 * WS-7.3: every renderer call is serialised by [rendererMutex] on a background
 * dispatcher — `PdfRenderer` is not thread-safe and only one page may be open
 * at a time; the previous Main-thread render was a jank violation (§7.4).
 *
 * WS-7.2: passwords use the API 35+ `LoadParams` path (typed error below that);
 * text extraction + search use the API 35+ / SDK-ext-13 page text APIs; the
 * platform module exposes no document outline, so `toc` is honestly empty
 * rather than stubbed fake data (N7).
 *
 * Pages are not cached as bitmaps here: the reader composable owns a small
 * `androidx.compose.ui.util.LruCache`-style in-memory window (WS-7.3 UI cache);
 * this session streams renders so memory stays bounded for 500-page books.
 */
class PdfEngineFactory : DocumentEngineFactory {
    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(book.storedPath)
                if (!file.exists()) throw AppError.NotFound()
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = try {
                    openRenderer(pfd, password)
                } catch (e: SecurityException) {
                    pfd.close()
                    throw PdfCapabilities.passwordUnsupportedError()
                } catch (e: Exception) {
                    pfd.close()
                    throw AppError.Corrupt(cause = e)
                }
                // Issue #6: outline parsed once, off the main thread, while the
                // factory still runs on IO; the session hands it out as-is.
                val toc = readOutlineToc(pfd, renderer.pageCount)
                PdfSession(book.id, pfd, renderer, toc)
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is CancellationException -> throw e
                    else -> throw AppError.Io(cause = e)
                }
            }
        }

    private fun openRenderer(pfd: ParcelFileDescriptor, password: String?): PdfRenderer =
        if (password != null) {
            if (Build.VERSION.SDK_INT >= PdfCapabilities.PASSWORD_MIN_SDK) {
                PdfCapabilities.openRenderer(pfd, password)
                    ?: throw PdfCapabilities.passwordUnsupportedError()
            } else {
                // Platform cannot load password-protected PDFs — typed, honest (N7).
                pfd.close()
                throw PdfCapabilities.passwordUnsupportedError()
            }
        } else {
            PdfRenderer(pfd)
        }

    /**
     * Issue #6: best-effort outline → TOC from the raw file. `pread` keeps the
     * renderer's shared file offset untouched. Any surprise — file beyond the
     * read cap, unreadable bytes, malformed outline — degrades to an empty TOC
     * and the reader shows its honest empty state (N7: never fake entries).
     */
    private fun readOutlineToc(pfd: ParcelFileDescriptor, pageCount: Int): List<TocItem> =
        runCatching {
            if (pageCount <= 0) return@runCatching emptyList()
            val size = pfd.statSize
            if (size <= 0 || size > OUTLINE_READ_MAX_BYTES) return@runCatching emptyList()
            val bytes = ByteArray(size.toInt())
            android.system.Os.pread(pfd.fileDescriptor, bytes, 0, bytes.size, 0L)
            PdfOutlineParser.parse(bytes, pageCount).entries.map { entry ->
                TocItem(
                    title = entry.title,
                    location = ReadingLocation.Pdf(page = entry.pageIndex),
                )
            }
        }.getOrDefault(emptyList())

    private companion object {

        /** Outline parsing reads at most this many bytes (rule 13; 16 MB cap). */
        const val OUTLINE_READ_MAX_BYTES = 16 * 1024 * 1024
    }
}

internal class PdfSession(
    override val bookId: String,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    /** Issue #6: parsed once by the factory on IO; empty when none/unsupported. */
    override val toc: List<TocItem> = emptyList(),
) : DocumentSession {

    private val rendererMutex = Mutex()

    private val _progress = MutableStateFlow(ProgressSnapshot(0, renderer.pageCount, 0f))

    private var current: ReadingLocation.Pdf = ReadingLocation.Pdf(page = 0)

    /** Cached per-page text (WS-7.4 speed reading / search); filled lazily, guarded by mutex. */
    private val pageTextCache = object : LinkedHashMap<Int, String>(
        TEXT_CACHE_INITIAL_CAPACITY, TEXT_CACHE_LOAD_FACTOR, true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>): Boolean =
            size > TEXT_CACHE_MAX_ENTRIES
    }

    /** Set once a probe finds the document has no text layer at all (edgecase §111). */
    @Volatile
    private var textLayerAbsent: Boolean = false

    override val progress: StateFlow<ProgressSnapshot> = _progress.asStateFlow()

    override fun currentLocation(): ReadingLocation = current

    override suspend fun goTo(location: ReadingLocation) = withContext(Dispatchers.Default) {
        val pdf = location as? ReadingLocation.Pdf ?: return@withContext
        val page = pdf.page.coerceIn(0, renderer.pageCount - 1)
        // A different page always starts at its top — a carried-over scroll offset
        // would report progress inside a page the reader has not scrolled yet.
        val clamped = if (page != pdf.page) pdf.copy(page = page, yFraction = 0f) else pdf.copy(page = page)
        current = clamped
        publishProgress()
    }

    private fun extractPageText(pageIndex: Int): String? {
        if (!PdfCapabilities.supportsText()) return null
        renderer.openPage(pageIndex).use { page ->
            val contents = page.textContents
            val joined = contents.joinToString(separator = TEXT_BLOCK_SEPARATOR) { it.text }
            return joined.trim()
        }
    }

    /** Returns the page text or null when the platform/text layer cannot provide it. */
    private suspend fun pageText(pageIndex: Int): String? = rendererMutex.withLock {
        withContext(Dispatchers.IO) {
            pageTextCache[pageIndex] ?: extractPageText(pageIndex)?.also { cached ->
                pageTextCache[pageIndex] = cached
                if (pageIndex == 0 && cached.isEmpty()) textLayerAbsent = true
            }
        }
    }

    private fun searchPage(pageIndex: Int, query: String): List<SearchHit> {
        if (!PdfCapabilities.supportsText()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        renderer.openPage(pageIndex).use { page ->
            for (match in page.searchText(query)) {
                val text = pageTextCache.getOrPut(pageIndex) {
                    page.textContents.joinToString(TEXT_BLOCK_SEPARATOR) { it.text }
                }
                val start = match.textStartIndex.coerceIn(0, text.length)
                val end = (start + query.length + SEARCH_CONTEXT_CHARS).coerceAtMost(text.length)
                val begin = (start - SEARCH_CONTEXT_CHARS).coerceAtLeast(0)
                val excerpt = text.substring(begin, end).replace('\n', ' ').trim()
                hits += SearchHit(
                    location = ReadingLocation.Pdf(page = pageIndex),
                    excerpt = excerpt,
                    pageLabel = (pageIndex + 1).toString(),
                )
            }
        }
        return hits
    }

    override suspend fun search(query: String): List<SearchHit> {
        if (query.isBlank() || !PdfCapabilities.supportsText() || textLayerAbsent) return emptyList()
        return withContext(Dispatchers.IO) {
            val all = mutableListOf<SearchHit>()
            for (pageIndex in 0 until renderer.pageCount) {
                if (all.size >= SEARCH_MAX_HITS) break
                all += rendererMutex.withLock { searchPage(pageIndex, query) }
            }
            all.take(SEARCH_MAX_HITS)
        }
    }

    override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow {
        val startPage = (from as? ReadingLocation.Pdf)?.page ?: current.page
        if (textLayerAbsent) {
            return TextWindow(text = "", from = from, next = null)
        }
        val builder = StringBuilder()
        val pageStartOffsets = mutableListOf<Pair<Int, Int>>() // page -> char offset in builder
        var page = startPage.coerceIn(0, renderer.pageCount - 1)
        var next: ReadingLocation? = null
        while (page < renderer.pageCount && builder.length < maxChars) {
            val text = pageText(page)
            if (text == null) break // platform without text APIs — honest empty window
            if (builder.isNotEmpty() && text.isNotEmpty()) builder.append(TEXT_BLOCK_SEPARATOR)
            if (text.isNotEmpty()) pageStartOffsets += page to builder.length
            builder.append(text)
            page++
        }
        if (page < renderer.pageCount) next = ReadingLocation.Pdf(page = page)
        val windowText = builder.take(minOf(maxChars, builder.length)).toString()
        return TextWindow(
            text = windowText,
            from = from,
            next = next,
            tokenLocations = tokenPageLocations(windowText, pageStartOffsets),
        )
    }

    /**
     * F11 exit mapping: whitespace-token index → page. The window text is tokenized
     * with the same whitespace rule as `SpeedTiming.tokenize` and each token's start
     * offset is mapped to the page whose text contains it, so the normal reader
     * resumes within ±1 sentence of where speed reading stopped.
     */
    override suspend fun locationAfterTokens(from: ReadingLocation, tokensRead: Int): ReadingLocation? {
        if (textLayerAbsent || tokensRead < 0) return null
        var windowFrom: ReadingLocation = from
        var remaining = tokensRead
        var guard = 0
        while (guard < EXIT_WINDOW_MAX_PAGES) {
            guard++
            val window = textWindow(windowFrom, EXIT_WINDOW_CHARS)
            val tokens = window.tokenLocations
            if (tokens.isEmpty()) return null
            if (remaining < tokens.size) return tokens[remaining]
            val nextLocation = window.next ?: return tokens.last()
            remaining -= tokens.size
            windowFrom = nextLocation
        }
        return null
    }

    /** Page location per whitespace token, from the token's offset into the window. */
    private fun tokenPageLocations(
        windowText: String,
        pageStartOffsets: List<Pair<Int, Int>>,
    ): List<ReadingLocation> {
        if (windowText.isEmpty() || pageStartOffsets.isEmpty()) return emptyList()
        val locations = mutableListOf<ReadingLocation>()
        var pageCursor = 0
        val matchResults = TOKEN_SEPARATOR.findAll(windowText)
        var tokenStart = 0
        for (match in matchResults) {
            if (match.range.first > tokenStart) {
                while (
                    pageCursor + 1 < pageStartOffsets.size &&
                    pageStartOffsets[pageCursor + 1].second <= tokenStart
                ) {
                    pageCursor++
                }
                locations += ReadingLocation.Pdf(page = pageStartOffsets[pageCursor].first)
            }
            tokenStart = match.range.last + 1
        }
        if (tokenStart < windowText.length) {
            while (
                pageCursor + 1 < pageStartOffsets.size &&
                pageStartOffsets[pageCursor + 1].second <= tokenStart
            ) {
                pageCursor++
            }
            locations += ReadingLocation.Pdf(page = pageStartOffsets[pageCursor].first)
        }
        return locations
    }

    override suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap? =
        rendererMutex.withLock {
            withContext(Dispatchers.Default) {
                val target = page.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(target).use { pdfPage ->
                    // Audit fix (P2): a degenerate normalised rect (l or t == 1,
                    // e.g. an area selection collapsed to the page edge) put x/y at
                    // the page bounds and the width/height coerce crashed with
                    // IllegalArgumentException (1 into a 0-wide range). Anchoring
                    // x/y inside the page keeps every coerce range non-empty.
                    val x = (region.l.coerceIn(0f, 1f) * pdfPage.width).toInt()
                        .coerceIn(0, (pdfPage.width - 1).coerceAtLeast(0))
                    val y = (region.t.coerceIn(0f, 1f) * pdfPage.height).toInt()
                        .coerceIn(0, (pdfPage.height - 1).coerceAtLeast(0))
                    val w = ((region.r - region.l).coerceIn(0f, 1f) * pdfPage.width).toInt()
                        .coerceIn(1, pdfPage.width - x)
                    val h = ((region.b - region.t).coerceIn(0f, 1f) * pdfPage.height).toInt()
                        .coerceIn(1, pdfPage.height - y)
                    // WS-7.3: density-driven scales produced 70 MB page bitmaps —
                    // clamp into the pixel budget before allocating anything.
                    val outScale = RenderBudget.clampScale(w, h, scale)
                    val outW = (w * outScale).toInt().coerceAtLeast(1)
                    val outH = (h * outScale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    // `destClip` is a clip in BITMAP pixel bounds, not page coords —
                    // passing the page-unit region rect made the clip fall outside
                    // the bitmap and the platform rendered only the intersecting
                    // half (user issue #4). The transform already maps the page-unit
                    // region onto the full bitmap, so the clip is the whole bitmap.
                    val clip = android.graphics.Rect(0, 0, outW, outH)
                    val transform = android.graphics.Matrix().apply {
                        setScale(outW.toFloat() / w, outH.toFloat() / h)
                        postTranslate(-x * outW.toFloat() / w, -y * outH.toFloat() / h)
                    }
                    pdfPage.render(bitmap, clip, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }

    override suspend fun applyHighlight(id: String, location: ReadingLocation, color: Int): Boolean = false

    override suspend fun removeHighlight(id: String) = Unit

    /**
     * Issue #8: the word under a tap, with its 0..1 page-space rect, from the
     * API 35+ page-text bounds. Platform bounds are line boxes (one per '\n'
     * segment when counts line up — verified against the reference docs), so the
     * word rect inside a line is a proportional-character estimate; documented
     * approximation, not pixel-exact. Null below API 35 / without a text layer
     * (scanned PDFs) — the UI degrades honestly instead of inventing a hit.
     */
    override suspend fun wordAt(page: Int, normX: Float, normY: Float): PdfTextHit? =
        rendererMutex.withLock {
            withContext(Dispatchers.IO) {
                if (!PdfCapabilities.supportsText()) return@withContext null
                val target = page.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(target).use { pdfPage ->
                    val pageW = pdfPage.width.toFloat()
                    val pageH = pdfPage.height.toFloat()
                    val x = normX.coerceIn(0f, 1f) * pageW
                    val y = normY.coerceIn(0f, 1f) * pageH
                    for (content in pdfPage.textContents) {
                        val text = content.text
                        val bounds = content.bounds
                        if (text.isBlank() || bounds.isEmpty()) continue
                        val lines = text.split('\n')
                        val lineRects: List<Pair<String, android.graphics.RectF>> =
                            if (bounds.size == lines.size) {
                                lines.zip(bounds)
                            } else {
                                // Counts disagree (block-level bounds): fall back to
                                // treating the whole block as one line box.
                                listOf(text to bounds.first())
                            }
                        for ((lineText, rect) in lineRects) {
                            if (lineText.isBlank() || !rect.contains(x, y)) continue
                            val charWidth = rect.width() / lineText.length.coerceAtLeast(1)
                            val index = (((x - rect.left) / charWidth).toInt())
                                .coerceIn(0, lineText.length - 1)
                            val range = wordRangeAt(lineText, index) ?: continue
                            val wordRect = android.graphics.RectF(
                                rect.left + range.first * charWidth,
                                rect.top,
                                rect.left + range.last * charWidth,
                                rect.bottom,
                            )
                            return@withContext PdfTextHit(
                                word = lineText.substring(range.first, range.last),
                                rect = NormRect(
                                    l = (wordRect.left / pageW).coerceIn(0f, 1f),
                                    t = (wordRect.top / pageH).coerceIn(0f, 1f),
                                    r = (wordRect.right / pageW).coerceIn(0f, 1f),
                                    b = (wordRect.bottom / pageH).coerceIn(0f, 1f),
                                ),
                                lineRect = NormRect(
                                    l = (rect.left / pageW).coerceIn(0f, 1f),
                                    t = (rect.top / pageH).coerceIn(0f, 1f),
                                    r = (rect.right / pageW).coerceIn(0f, 1f),
                                    b = (rect.bottom / pageH).coerceIn(0f, 1f),
                                ),
                            )
                        }
                    }
                    null // tap landed on whitespace/margins — no word there
                }
            }
        }

    /** [start, end) char range of the word containing [index]; null on whitespace. */
    private fun wordRangeAt(text: String, index: Int): IntRange? {
        if (index !in text.indices) return null
        if (text[index].isWhitespace()) return null
        var start = index
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = index + 1
        while (end < text.length && !text[end].isWhitespace()) end++
        return start until end
    }

    /**
     * Audit gap fix: exact word rects via the platform's glyph-accurate search
     * bounds — replaces the proportional line-box estimate for anchoring
     * (wordAt's estimate remains as the coarse detection path).
     */
    override suspend fun wordRectsFor(page: Int, query: String): PdfTextHit? {
        if (!PdfCapabilities.supportsText() || query.isBlank()) return null
        return rendererMutex.withLock {
            withContext(Dispatchers.IO) {
                val target = page.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(target).use { pdfPage ->
                    val pageW = pdfPage.width.toFloat()
                    val pageH = pdfPage.height.toFloat()
                    val match = pdfPage.searchText(query).firstOrNull() ?: return@use null
                    val rects = match.bounds.map { bounds ->
                        NormRect(
                            l = (bounds.left / pageW).coerceIn(0f, 1f),
                            t = (bounds.top / pageH).coerceIn(0f, 1f),
                            r = (bounds.right / pageW).coerceIn(0f, 1f),
                            b = (bounds.bottom / pageH).coerceIn(0f, 1f),
                        )
                    }
                    if (rects.isEmpty()) return@use null
                    PdfTextHit(word = query, rect = rects.first(), lineRect = rects.first(), rects = rects)
                }
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }

    private fun publishProgress() {
        val page = current.page
        // F6/WS-7: pages read before this one + how far down this page we are.
        // Top of page 107/254 → 41 %, and the value advances while scrolling.
        _progress.value = ProgressSnapshot(
            currentPage = page + 1,
            totalPages = renderer.pageCount,
            fraction = ProgressMath.pdfFraction(
                pageIndex = page,
                yFraction = current.yFraction,
                totalPages = renderer.pageCount,
            ),
            yFraction = current.yFraction,
        )
    }

    init {
        publishProgress()
    }

    companion object {
        /** Separator inserted between extracted text blocks / pages. */
        const val TEXT_BLOCK_SEPARATOR = "\n"

        /** Context characters shown around each search hit (§7.1 snippets). */
        const val SEARCH_CONTEXT_CHARS = 40

        /** Hard cap on returned hits so a common word cannot stall the UI (§7.3). */
        const val SEARCH_MAX_HITS = 200

        /** Bounded page-text cache: a 2 000-page PDF must not cache every page's text (§7.4). */
        const val TEXT_CACHE_MAX_ENTRIES = 64
        const val TEXT_CACHE_INITIAL_CAPACITY = 16
        const val TEXT_CACHE_LOAD_FACTOR = 0.75f

        /** Whitespace split — MUST stay identical to SpeedTiming.tokenize (F11 alignment). */
        val TOKEN_SEPARATOR = Regex("\\s+")

        /** Window size for exit-mapping walks (matches the speed screen's window contract). */
        const val EXIT_WINDOW_CHARS = 20_000

        /** Exit-mapping walk guard: one window advances ≥ 1 page, so pageCount bounds it. */
        const val EXIT_WINDOW_MAX_PAGES = 4_000
    }
}

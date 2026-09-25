package com.example.readflow.document.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresExtension
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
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
                PdfSession(book.id, pfd, renderer)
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
}

internal class PdfSession(
    override val bookId: String,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : DocumentSession {

    private val rendererMutex = Mutex()

    private val _progress = MutableStateFlow(ProgressSnapshot(0, renderer.pageCount, 0f))

    private var current: ReadingLocation.Pdf = ReadingLocation.Pdf(page = 0)

    /** Cached per-page text (WS-7.4 speed reading / search); filled lazily, guarded by mutex. */
    private val pageTextCache = HashMap<Int, String>()

    /** Set once a probe finds the document has no text layer at all (edgecase §111). */
    @Volatile
    private var textLayerAbsent: Boolean = false

    override val toc: List<TocItem> = emptyList()

    override val progress: StateFlow<ProgressSnapshot> = _progress.asStateFlow()

    override fun currentLocation(): ReadingLocation = current

    override suspend fun goTo(location: ReadingLocation) = withContext(Dispatchers.Default) {
        val pdf = location as? ReadingLocation.Pdf ?: return@withContext
        val page = pdf.page.coerceIn(0, renderer.pageCount - 1)
        val clamped = pdf.copy(page = page)
        current = clamped
        publishProgress()
    }

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = PdfCapabilities.TEXT_EXTENSION_VERSION)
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

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = PdfCapabilities.TEXT_EXTENSION_VERSION)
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
        var page = startPage.coerceIn(0, renderer.pageCount - 1)
        var next: ReadingLocation? = null
        while (page < renderer.pageCount && builder.length < maxChars) {
            val text = pageText(page)
            if (text == null) break // platform without text APIs — honest empty window
            if (builder.isNotEmpty() && text.isNotEmpty()) builder.append(TEXT_BLOCK_SEPARATOR)
            builder.append(text)
            page++
        }
        if (page < renderer.pageCount) next = ReadingLocation.Pdf(page = page)
        val windowText = builder.take(minOf(maxChars, builder.length)).toString()
        return TextWindow(text = windowText, from = from, next = next)
    }

    override suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap? =
        rendererMutex.withLock {
            withContext(Dispatchers.Default) {
                val target = page.coerceIn(0, renderer.pageCount - 1)
                renderer.openPage(target).use { pdfPage ->
                    val x = (region.l.coerceIn(0f, 1f) * pdfPage.width).toInt()
                    val y = (region.t.coerceIn(0f, 1f) * pdfPage.height).toInt()
                    val w = ((region.r - region.l).coerceIn(0f, 1f) * pdfPage.width).toInt()
                        .coerceIn(1, pdfPage.width - x)
                    val h = ((region.b - region.t).coerceIn(0f, 1f) * pdfPage.height).toInt()
                        .coerceIn(1, pdfPage.height - y)
                    val outW = (w * scale).toInt().coerceAtLeast(1)
                    val outH = (h * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    val clip = android.graphics.Rect(x, y, x + w, y + h)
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

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }

    private fun publishProgress() {
        val page = current.page
        _progress.value = ProgressSnapshot(
            currentPage = page + 1,
            totalPages = renderer.pageCount,
            fraction = if (renderer.pageCount > 0) (page + 1f) / renderer.pageCount else 0f,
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
    }
}

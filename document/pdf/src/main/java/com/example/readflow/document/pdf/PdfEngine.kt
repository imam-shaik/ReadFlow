package com.example.readflow.document.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * PDF engine (spec §4.3 / §5.4, N6): PdfRenderer-backed session.
 * Passwords, outlines/TOC and text search are provided by the pdfium layer in MP-5;
 * this session reports those capabilities honestly via typed results.
 */
class PdfEngineFactory : DocumentEngineFactory {
    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(book.storedPath)
                if (!file.exists()) throw AppError.NotFound()
                if (password != null) {
                    // Typed, honest failure: PdfRenderer's public API only accepts
                    // LoadParams (API 33+); unlocked opening arrives with the pdfium
                    // engine (MP-5) which handles passwords uniformly across versions.
                    throw AppError.Unsupported("Password-protected PDFs open in a later build.")
                }
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = try {
                    PdfRenderer(pfd)
                } catch (e: SecurityException) {
                    pfd.close()
                    throw AppError.PasswordRequired()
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
}

internal class PdfSession(
    override val bookId: String,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : DocumentSession {

    private val _progress = MutableStateFlow(ProgressSnapshot(0, renderer.pageCount, 0f))

    private var current: ReadingLocation.Pdf = ReadingLocation.Pdf(page = 0)

    override val toc: List<TocItem> = emptyList()

    override val progress: StateFlow<ProgressSnapshot> = _progress.asStateFlow()

    override fun currentLocation(): ReadingLocation = current

    override suspend fun goTo(location: ReadingLocation) = withContext(Dispatchers.Main) {
        val pdf = location as? ReadingLocation.Pdf ?: return@withContext
        val page = pdf.page.coerceIn(0, renderer.pageCount - 1)
        val clamped = pdf.copy(page = page)
        current = clamped
        publishProgress()
    }

    override suspend fun search(query: String): List<SearchHit> {
        // Text extraction arrives with the pdfium TOC/search integration (MP-5.4).
        return emptyList()
    }

    override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow {
        // PDF text layer arrives with pdfium extraction (MP-5.4); speed reading of PDFs
        // surfaces an explicit "not available yet" state in the UI until then.
        return TextWindow(text = "", from = from, next = null)
    }

    override suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap? =
        withContext(Dispatchers.Main) {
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
}

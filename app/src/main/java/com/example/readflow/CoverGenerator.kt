package com.example.readflow

import android.graphics.Bitmap
import android.os.Build
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.files.GeneratedCover
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.NormRect
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * F2 thumbnails, best-effort per format: PDF renders page 1, EPUB extracts the
 * publication cover, DOCX/DOC (and any cover-less format) fall back to a
 * generated typographic cover — never a generic file icon. Spec F2
 * (BUILD_PLAN L267): WebP ~360x540 q80 at `thumbnails/{id}.webp`.
 *
 * Lives in :app because only this module may open documents (engines are bound
 * here); the indexing pass drives it, which is where `ImportWorker` promises
 * covers arrive. Failures are cosmetic: the existing cover (or coverlessness)
 * is preserved and the next pass retries, so a bad file can never fail
 * indexing.
 */
@Singleton
class CoverGenerator @Inject constructor(
    private val bookRepository: BookRepository,
    private val fileStore: FileStore,
    private val engineFactory: DocumentEngineFactory,
) : com.example.readflow.data.worker.BookCoverRegenerator {

    /** Renders and persists a thumbnail for [book] when it has none. Idempotent. */
    suspend fun generateIfMissing(book: Book) {
        if (book.coverPath != null) return
        withContext(Dispatchers.IO) {
            try {
                renderAndPersist(book)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Cosmetic: the book stays coverless and the next pass retries.
            }
        }
    }

    /**
     * F2 (Wave C): explicit regeneration — render-then-swap (RP-159). The
     * stored cover (DB row and thumbnail file) is only replaced once the new
     * bytes are written atomically in the same slot, so a failed render keeps
     * the cover the user already sees instead of destroying it first.
     */
    override suspend fun regenerateFor(bookId: String) {
        val book = bookRepository.get(bookId) ?: return
        withContext(Dispatchers.IO) {
            try {
                renderAndPersist(book)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Cosmetic: the existing cover is kept and the next pass retries.
            }
        }
    }

    private suspend fun renderAndPersist(book: Book) {
        val previousCover = book.coverPath
        val rendered = renderSourceCover(book)
        val cover = rendered ?: GeneratedCover.render(
            title = book.title,
            author = book.author,
            width = COVER_WIDTH_PX,
            height = COVER_HEIGHT_PX,
        )
        try {
            val bytes = ByteArrayOutputStream().use { out ->
                cover.compress(webpFormat(), COVER_WEBP_QUALITY, out)
                out.toByteArray()
            }
            val target = fileStore.thumbnailsDir.resolve("${book.id}.$COVER_EXTENSION")
            fileStore.writeAtomic(target, bytes)
            bookRepository.setCover(book.id, target.absolutePath)
            // RP-163: the legacy PNG slot is superseded only now that the
            // WebP bytes are in place — render-then-swap holds across the
            // format migration, and a failure never orphans or loses either.
            val legacy = fileStore.thumbnailsDir.resolve("${book.id}.$LEGACY_COVER_EXTENSION")
            if (previousCover == legacy.absolutePath) fileStore.deleteOwned(legacy.absolutePath)
        } finally {
            cover.recycle()
        }
    }

    /**
     * Spec F2: WebP quality ~80. `WEBP_LOSSY` since API 30; the deprecated
     * alias before it (minSdk 28), mirroring the F9.4 image-attach encoder.
     */
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

    /** Format-aware source cover, or null when the format has none (→ generated). */
    private suspend fun renderSourceCover(book: Book): Bitmap? = when (book.format) {
        BookFormat.PDF -> {
            val opened = engineFactory.open(book, password = null).getOrNull() ?: return null
            try {
                opened.renderRegion(0, FULL_PAGE, COVER_RENDER_SCALE)?.let { scaleDown(it) }
            } finally {
                opened.close()
            }
        }

        BookFormat.EPUB -> {
            val opened = engineFactory.open(book, password = null).getOrNull() ?: return null
            try {
                opened.coverBitmap(COVER_WIDTH_PX)
            } finally {
                opened.close()
            }
        }

        // RP-143: explicit - the reflow conversions have no source bitmap to
        // render (they fall back to the generated cover), and a future format
        // must fail the compiler here instead of landing in a silent else.
        BookFormat.DOCX, BookFormat.DOC -> null
    }

    /** Bounded-width scale helper for the PDF path; recycles the source when it scales. */
    private fun scaleDown(page: Bitmap): Bitmap {
        if (page.width <= COVER_WIDTH_PX) return page
        val height = (page.height * COVER_WIDTH_PX.toFloat() / page.width).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(page, COVER_WIDTH_PX, height, true)
        page.recycle()
        return scaled
    }

    private companion object {
        /** Cover geometry (rule 13: named constants, no magic numbers).
         *  Spec F2/BUILD_PLAN L267: ~360x540 WebP. */
        const val COVER_WIDTH_PX = 360
        const val COVER_HEIGHT_PX = 540
        const val COVER_RENDER_SCALE = 1f
        /** Spec F2: thumbnail WebP quality ~80. */
        const val COVER_WEBP_QUALITY = 80
        /** Spec F2: thumbnails live at `thumbnails/{id}.webp`. */
        const val COVER_EXTENSION = "webp"
        /** The pre-RP-163 single slot, removed only after the WebP lands. */
        const val LEGACY_COVER_EXTENSION = "png"

        val FULL_PAGE = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}

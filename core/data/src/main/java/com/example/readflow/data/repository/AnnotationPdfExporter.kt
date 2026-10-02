package com.example.readflow.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.example.readflow.model.Annotation
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * F9.7 (issue #5): renders the book's annotations as a paginated PDF via the
 * platform `android.graphics.pdf.PdfDocument` — no new dependency, and the
 * result opens anywhere. Text layout is a measured line-wrapping canvas pass;
 * numbers follow the global display sequence, identical to the in-app list.
 *
 * Output is staged atomically (temp file → fsync → rename, FileStore contract)
 * in app-private storage and handed to SAF sharing by the caller. Rendering
 * runs off the main thread.
 */
@Singleton
class AnnotationPdfExporter @Inject constructor() {

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    /**
     * Renders [items] (in display order, numbers taken from [Annotation.displayNumber])
     * for [bookTitle] into [target]. Returns the written file.
     * Throws [java.io.IOException] when the document cannot be written.
     */
    suspend fun export(
        items: List<Annotation>,
        bookTitle: String,
        target: File,
    ): File = withContext(ioDispatcher) {
        val doc = PdfDocument()
        try {
            var pageNumber = FIRST_PAGE_NUMBER
            var page: PdfDocument.Page? = null
            var canvas: Canvas? = null
            var cursorY = PAGE_TOP_PADDING

            fun beginPage() {
                val info = PdfDocument.PageInfo
                    .Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber)
                    .create()
                page = doc.startPage(info)
                canvas = page!!.canvas
                cursorY = PAGE_TOP_PADDING
            }

            fun endPage() {
                page?.let { doc.finishPage(it) }
                page = null
                canvas = null
                pageNumber++
            }

            fun ensureRoom(required: Float) {
                if (canvas == null || cursorY + required > PAGE_HEIGHT - PAGE_BOTTOM_PADDING) {
                    endPage()
                    beginPage()
                }
            }

            fun draw(text: String, paint: Paint, lineSpacing: Float, indent: Float = 0f) {
                val bodyWidth = PAGE_WIDTH - PAGE_SIDE_PADDING * 2 - indent
                wrapText(text, paint, bodyWidth).forEach { line ->
                    ensureRoom(lineSpacing)
                    canvas!!.drawText(line, PAGE_SIDE_PADDING + indent, cursorY, paint)
                    cursorY += lineSpacing
                }
            }

            beginPage()
            draw(bookTitle, titlePaint(), TITLE_LINE_SPACING)
            draw(extractedLine(items), subtitlePaint(), SUBTITLE_LINE_SPACING)
            cursorY += SECTION_GAP

            if (items.isEmpty()) {
                draw(EMPTY_DOCUMENT_TEXT, bodyPaint(), BODY_LINE_SPACING)
            } else {
                items.forEach { annotation ->
                    // Number + type header, e.g. "3. Highlight".
                    val header = buildString {
                        append(annotation.displayNumber)
                        append(HEADER_SEPARATOR)
                        append(annotation.type.name.lowercase().replaceFirstChar(Char::uppercase))
                        annotation.label?.let { append(HEADER_SEPARATOR).append(it) }
                    }
                    ensureRoom(BODY_LINE_SPACING)
                    headerPaint().apply {
                        // Annotation colour (if the user picked one) carries into the export.
                        annotation.color?.let { color = it }
                        canvas!!.drawText(header, PAGE_SIDE_PADDING, cursorY, this)
                    }
                    cursorY += BODY_LINE_SPACING

                    annotation.quote?.takeIf { it.isNotBlank() }?.let { quote ->
                        draw(quote, quotePaint(), QUOTE_LINE_SPACING, indent = QUOTE_INDENT)
                    }
                    annotation.noteText?.takeIf { it.isNotBlank() }?.let { note ->
                        draw(note, bodyPaint(), BODY_LINE_SPACING)
                    }
                    // Audit gap fix: drawings and area screenshots are part of the
                    // annotation record — the export embeds them (fit to page width,
                    // aspect kept) instead of silently dropping the visual.
                    annotation.mediaPath?.let { path ->
                        val bitmap = decodeBounded(path)
                        if (bitmap != null) {
                            // RP-029: contain-fit the content box — a capture
                            // taller than the page is scaled down (aspect kept)
                            // instead of being drawn past the bottom padding
                            // where `ensureRoom` cannot help (it already began
                            // a fresh page, and the rect still overflowed).
                            val (drawWidth, drawHeight) = imageFitSize(
                                srcWidth = bitmap.width,
                                srcHeight = bitmap.height,
                                maxWidth = PAGE_WIDTH - PAGE_SIDE_PADDING * 2,
                                maxHeight = PAGE_HEIGHT - PAGE_TOP_PADDING - PAGE_BOTTOM_PADDING,
                            )
                            ensureRoom(drawHeight)
                            canvas!!.drawBitmap(
                                bitmap,
                                null,
                                android.graphics.RectF(
                                    PAGE_SIDE_PADDING,
                                    cursorY,
                                    PAGE_SIDE_PADDING + drawWidth,
                                    cursorY + drawHeight,
                                ),
                                null,
                            )
                            cursorY += drawHeight + SECTION_GAP
                            bitmap.recycle()
                        }
                    }
                    cursorY += SECTION_GAP
                }
            }
            endPage()

            val tmp = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                doc.writeTo(out)
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException("Couldn't finalise ${target.name}")
            }
            target
        } finally {
            doc.close()
        }
    }

    /** Subtitle line: count marker, mirroring the Markdown/JSON export headers. */
    private fun extractedLine(items: List<Annotation>): String =
        "${items.size} annotations · exported from ReadFlow"

    /**
     * Decodes an annotation image bounded to the page width — a huge capture is
     * downsampled at decode time (inSampleSize), never loaded at full size.
     */
    private fun decodeBounded(path: String): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PAGE_WIDTH) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun titlePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = TITLE_TEXT_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun subtitlePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = SUBTITLE_TEXT_SIZE
    }

    private fun headerPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HEADER_COLOR_DEFAULT
        textSize = HEADER_TEXT_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun bodyPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = BODY_TEXT_SIZE
    }

    private fun quotePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = BODY_TEXT_SIZE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
    }

    companion object {
        // A4 at 72 dpi (PdfDocument page units are points).
        const val PAGE_WIDTH = 595
        const val PAGE_HEIGHT = 842
        const val PAGE_SIDE_PADDING = 56f
        const val PAGE_TOP_PADDING = 64f
        const val PAGE_BOTTOM_PADDING = 56f

        const val FIRST_PAGE_NUMBER = 1
        const val TITLE_TEXT_SIZE = 22f
        const val SUBTITLE_TEXT_SIZE = 11f
        const val HEADER_TEXT_SIZE = 13f
        const val BODY_TEXT_SIZE = 12f
        const val TITLE_LINE_SPACING = 28f
        const val SUBTITLE_LINE_SPACING = 15f
        const val BODY_LINE_SPACING = 17f
        const val QUOTE_LINE_SPACING = 16f
        const val SECTION_GAP = 10f
        const val QUOTE_INDENT = 18f
        const val HEADER_SEPARATOR = ". "
        const val HEADER_COLOR_DEFAULT = Color.BLACK
        const val EMPTY_DOCUMENT_TEXT = "No annotations in this book yet."
    }
}

/**
 * RP-029: contain-fit — scales (srcWidth, srcHeight) into the
 * (maxWidth, maxHeight) box keeping the aspect ratio. Never returns a size
 * larger than the box, so a drawn rect cannot overflow the content area.
 */
internal fun imageFitSize(
    srcWidth: Int,
    srcHeight: Int,
    maxWidth: Float,
    maxHeight: Float,
): Pair<Float, Float> {
    require(srcWidth > 0 && srcHeight > 0) { "source must be non-empty" }
    val scale = minOf(maxWidth / srcWidth, maxHeight / srcHeight)
    return (srcWidth * scale) to (srcHeight * scale)
}

/** Greedy word wrap; a single word longer than the line is hard-split (URLs, hashes). */
private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
    val lines = mutableListOf<String>()
    text.split('\n').forEach { paragraph ->
        var current = StringBuilder()
        paragraph.split(' ').forEach { word ->
            val candidate = if (current.isEmpty()) word else current.toString() + " " + word
            when {
                paint.measureText(candidate) <= maxWidth -> current = StringBuilder(candidate)
                current.isEmpty() -> {
                    // Single over-long word: hard-split it.
                    var chunk = StringBuilder()
                    word.forEach { ch ->
                        if (chunk.isNotEmpty() && paint.measureText(chunk.toString() + ch) > maxWidth) {
                            lines.add(chunk.toString())
                            chunk = StringBuilder(ch.toString())
                        } else {
                            chunk.append(ch)
                        }
                    }
                    current = chunk
                }
                else -> {
                    lines.add(current.toString())
                    current = StringBuilder(word)
                }
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
    }
    return lines
}

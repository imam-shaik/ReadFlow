package com.example.readflow.data.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap

/**
 * Generated typographic cover (spec F2): deterministic colour derived from the
 * title hash, contrast-checked text (≥ 4.5:1 body-text rule applied to the
 * palette pair), 2–3-line title fit. Never a generic file icon.
 */
object GeneratedCover {

    /** Palette pairs (background, text) chosen for ≥ 4.5:1 contrast (§7.5). */
    private val PALETTES = arrayOf(
        0xFF1E3A5F.toInt() to 0xFFF5F1E8.toInt(), // deep navy / warm paper
        0xFF4A2C2A.toInt() to 0xFFF5EFE6.toInt(), // dark umber / cream
        0xFF2D4A3E.toInt() to 0xFFEFF5EF.toInt(), // forest / mist
        0xFF3B3B58.toInt() to 0xFFF2F0FA.toInt(), // indigo grey / lavender white
        0xFF5C3D2E.toInt() to 0xFFF9F3EA.toInt(), // chestnut / linen
        0xFF37474F.toInt() to 0xFFECEFF1.toInt(), // slate / cool white
    )

    /**
     * RP-162: title hash → palette slot. `floorMod`, never
     * `absoluteValue % size` — `Int.MIN_VALUE.absoluteValue` is still
     * negative, which used to hand [render] a negative index (crash).
     */
    internal fun paletteIndex(hash: Int): Int = Math.floorMod(hash, PALETTES.size)

    /** The pairs themselves, for the §7.5 ≥ 4.5:1 contrast tests. */
    internal fun palettes(): List<Pair<Int, Int>> = PALETTES.toList()

    /**
     * Renders a [width]×[height] cover: deterministic background for [title],
     * title wrapped over up to [MAX_TITLE_LINES] lines, optional author line.
     */
    fun render(title: String, author: String?, width: Int, height: Int): Bitmap {
        val palette = PALETTES[paletteIndex(title.hashCode())]
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = Paint().apply { color = palette.first }
        canvas.drawRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), background)

        val text = palette.second
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = text
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = text
            typeface = Typeface.SANS_SERIF
            textAlign = Paint.Align.CENTER
            alpha = 220
        }

        // Fit: start large, shrink until the wrapped title fits the allowed band.
        val margin = width * MARGIN_FRACTION
        val maxTextWidth = width - margin * TWO_F
        val bandTop = height * TITLE_BAND_TOP_FRACTION
        var titleSize = height * TITLE_START_SIZE_FRACTION
        var lines: List<String>
        do {
            titleSize *= TITLE_SHRINK_STEP
            titlePaint.textSize = titleSize
            lines = wrap(title, titlePaint, maxTextWidth, MAX_TITLE_LINES)
        } while (lines.size > MAX_TITLE_LINES && titleSize > height * MIN_SIZE_FRACTION)

        val lineHeight = titleSize * LINE_HEIGHT_FACTOR
        val blockHeight = lines.size * lineHeight
        var y = bandTop + (height * TITLE_BAND_HEIGHT_FRACTION - blockHeight) / TWO_F + titleSize
        lines.forEach { line ->
            canvas.drawText(line, width / TWO_F, y, titlePaint)
            y += lineHeight
        }

        author?.takeIf { it.isNotBlank() }?.let { name ->
            authorPaint.textSize = titleSize * AUTHOR_SIZE_FACTOR
            canvas.drawText(
                name,
                width / TWO_F,
                height * AUTHOR_BASELINE_FRACTION,
                authorPaint,
            )
        }
        return bitmap
    }

    /** Greedy word-wrap into at most [maxLines] (last line may carry an ellipsis). */
    private fun wrap(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val words = text.split(WhitespaceRegex).filter { it.isNotBlank() }
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            val candidate = if (current.isEmpty()) word else current.toString() + " " + word
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) lines += current.toString()
                current = StringBuilder(word)
                if (lines.size == maxLines) break
            }
        }
        if (current.isNotEmpty() && lines.size < maxLines) lines += current.toString()
        return ellipsised(lines, text, maxLines)
    }

    /**
     * RP-187: the truncation half of [wrap], split out so the cut line can be
     * pinned by plain-JVM tests (no text-shaping engine behind a Paint).
     */
    internal fun ellipsised(lines: List<String>, text: String, maxLines: Int): List<String> {
        val words = text.split(WhitespaceRegex).filter { it.isNotBlank() }
        if (lines.size == maxLines && lines.last().length < text.length && words.joinToString(" ") != lines.joinToString(" ")) {
            return lines.dropLast(1) + (lines.last().trimEnd() + ELLIPSIS)
        }
        return lines
    }

    private val WhitespaceRegex = Regex("\\s+")
    const val ELLIPSIS = "…"
    const val TWO_F = 2f

    // Named fractions of the canvas size (rule 13) — tuned for the spec's
    // 360×540 covers (RP-163); aspect-neutral by construction.
    const val MARGIN_FRACTION = 0.12f
    const val TITLE_BAND_TOP_FRACTION = 0.30f
    const val TITLE_BAND_HEIGHT_FRACTION = 0.34f
    const val TITLE_START_SIZE_FRACTION = 0.16f
    const val TITLE_SHRINK_STEP = 0.92f
    const val MIN_SIZE_FRACTION = 0.05f
    const val LINE_HEIGHT_FACTOR = 1.15f
    const val AUTHOR_SIZE_FACTOR = 0.5f
    const val AUTHOR_BASELINE_FRACTION = 0.78f
    const val MAX_TITLE_LINES = 3}

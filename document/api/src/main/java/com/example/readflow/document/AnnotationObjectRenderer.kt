package com.example.readflow.document

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.readflow.model.NormPoint
import com.example.readflow.model.NormRect
import com.example.readflow.model.annotation.AnnotationObject
import com.example.readflow.model.annotation.AnnotationObjectGeometry
import com.example.readflow.model.annotation.AnnotationObjectMetrics
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import com.example.readflow.model.annotation.ShapeKind
import com.example.readflow.model.annotation.ShapeObject
import com.example.readflow.model.annotation.StickerObject
import com.example.readflow.model.annotation.StrokeFamily
import com.example.readflow.model.annotation.StrokeObject
import com.example.readflow.model.annotation.TextAlignment
import com.example.readflow.model.annotation.TextObject
import com.example.readflow.model.annotation.centerX
import com.example.readflow.model.annotation.centerY
import com.example.readflow.model.annotation.height
import com.example.readflow.model.annotation.width
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Paints authoring objects onto an Android canvas (F14.2–F14.4).
 *
 * ONE renderer serves both the live reader overlay and the annotated-PDF
 * export, so an object looks identical on screen and in the exported file.
 *
 * Every point is mapped through
 * [AnnotationObjectGeometry.transformPoint] — the same pure function the hit
 * test uses — so what the user can select is exactly what is painted.
 */
object AnnotationObjectRenderer {

    /** Resolves an object media reference to a bitmap; null when it is missing. */
    fun interface MediaResolver {
        /** The bitmap for [mediaRef], or null when the media cannot be read. */
        fun resolve(mediaRef: String): Bitmap?
    }

    /** What one draw pass produced. */
    data class Result(
        /** Number of objects that were painted. */
        val drawnObjects: Int,
        /** Media references whose bitmap could not be read. */
        val missingMediaRefs: Set<String>,
    )

    /** Samples used to approximate a rounded rectangle outline. */
    private const val ROUNDED_CORNER_SAMPLES: Int = 8

    /** Samples used to approximate an ellipse outline. */
    private const val ELLIPSE_SAMPLES: Int = 64

    /** Smallest fraction of the stroke width a zero-pressure sample keeps. */
    private const val MIN_PRESSURE_WIDTH_FACTOR: Float = 0.5f

    /** Stroke ends for the highlighter families. */
    private fun capFor(family: StrokeFamily): Paint.Cap = when (family) {
        StrokeFamily.FLAT_HIGHLIGHTER -> Paint.Cap.SQUARE
        else -> Paint.Cap.ROUND
    }

    /**
     * Paints [objects] onto [canvas].
     *
     * The page box is [pageWidthPx] × [pageHeightPx]; object coordinates are
     * normalized page coordinates (0..1 per axis).
     */
    fun draw(
        canvas: Canvas,
        objects: List<AnnotationObject>,
        pageWidthPx: Float,
        pageHeightPx: Float,
        mediaResolver: MediaResolver = MediaResolver { null },
    ): Result {
        if (objects.isEmpty() || pageWidthPx <= 0f || pageHeightPx <= 0f) {
            return Result(drawnObjects = 0, missingMediaRefs = emptySet())
        }
        val missing = mutableSetOf<String>()
        var drawn = 0
        AnnotationObjectGeometry.orderedForPainting(objects).forEach { annotationObject ->
            val painted = when (annotationObject) {
                is StrokeObject -> drawStroke(canvas, annotationObject, pageWidthPx, pageHeightPx)
                is ShapeObject -> drawShape(canvas, annotationObject, pageWidthPx, pageHeightPx)
                is TextObject -> drawText(canvas, annotationObject, pageWidthPx, pageHeightPx)
                is ImageObject -> drawMedia(
                    canvas = canvas,
                    bounds = annotationObject.bounds,
                    transform = annotationObject.transform,
                    mediaRef = annotationObject.mediaRef,
                    opacity = annotationObject.opacity,
                    pageWidthPx = pageWidthPx,
                    pageHeightPx = pageHeightPx,
                    mediaResolver = mediaResolver,
                    missing = missing,
                )

                is StickerObject -> drawMedia(
                    canvas = canvas,
                    bounds = annotationObject.bounds,
                    transform = annotationObject.transform,
                    mediaRef = annotationObject.mediaRef,
                    opacity = annotationObject.opacity,
                    pageWidthPx = pageWidthPx,
                    pageHeightPx = pageHeightPx,
                    mediaResolver = mediaResolver,
                    missing = missing,
                )
            }
            if (painted) drawn++
        }
        return Result(drawnObjects = drawn, missingMediaRefs = missing)
    }

    /** Paints one stroke, honouring the erased segments and the pressure. */
    private fun drawStroke(
        canvas: Canvas,
        stroke: StrokeObject,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): Boolean {
        val reference = AnnotationObjectGeometry.transformReferenceBounds(stroke) ?: return false
        val baseWidth = AnnotationObjectMetrics.strokeWidthFraction(stroke.style.widthDp) * pageWidthPx *
            AnnotationObjectMetrics.averageScale(stroke.transform)
        if (baseWidth <= 0f) return false
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = capFor(stroke.style.family)
            strokeJoin = Paint.Join.ROUND
            color = withOpacity(stroke.style.colorArgb, stroke.style.opacity)
        }
        var painted = false
        stroke.segments.forEach { segment ->
            if (segment.id in stroke.erasedSegmentIds) return@forEach
            val visible = segment.points.filterNot { it.pressure <= 0f }
            if (visible.isEmpty()) return@forEach
            val averagePressure = visible.map { it.pressure }.average().toFloat()
            paint.strokeWidth = baseWidth * pressureFactor(averagePressure)
            val path = Path()
            visible.forEachIndexed { index, point ->
                val transformed = AnnotationObjectGeometry.transformPoint(
                    point = NormPoint(point.x, point.y),
                    sourceBounds = reference,
                    transform = stroke.transform,
                )
                val x = transformed.x * pageWidthPx
                val y = transformed.y * pageHeightPx
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (visible.size == 1) {
                val transformed = AnnotationObjectGeometry.transformPoint(
                    point = NormPoint(visible.first().x, visible.first().y),
                    sourceBounds = reference,
                    transform = stroke.transform,
                )
                paint.style = Paint.Style.FILL
                canvas.drawCircle(
                    transformed.x * pageWidthPx,
                    transformed.y * pageHeightPx,
                    paint.strokeWidth / 2f,
                    paint,
                )
                paint.style = Paint.Style.STROKE
            } else {
                canvas.drawPath(path, paint)
            }
            painted = true
        }
        return painted
    }

    /** Width factor for a segment's average pressure. */
    private fun pressureFactor(averagePressure: Float): Float =
        MIN_PRESSURE_WIDTH_FACTOR + (1f - MIN_PRESSURE_WIDTH_FACTOR) * averagePressure.coerceIn(0f, 1f)

    /** Paints one geometric shape. */
    private fun drawShape(
        canvas: Canvas,
        shape: ShapeObject,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): Boolean {
        val reference = AnnotationObjectGeometry.transformReferenceBounds(shape) ?: return false
        val outline = outlineOf(shape.kind, shape.bounds)
        if (outline.isEmpty()) return false
        val path = Path()
        outline.forEachIndexed { index, point ->
            val transformed = AnnotationObjectGeometry.transformPoint(
                point = point,
                sourceBounds = reference,
                transform = shape.transform,
            )
            val x = transformed.x * pageWidthPx
            val y = transformed.y * pageHeightPx
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val closed = shape.kind != ShapeKind.LINE && shape.kind != ShapeKind.ARROW
        if (closed) path.close()
        val shapeStyle = shape.style
        val width = AnnotationObjectMetrics.strokeWidthFraction(shapeStyle.strokeWidthDp) * pageWidthPx *
            AnnotationObjectMetrics.averageScale(shape.transform)
        val fillColor = shapeStyle.fillColorArgb
        if (fillColor != null && closed) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = withOpacity(fillColor, shapeStyle.opacity)
            }
            canvas.drawPath(path, fill)
        }
        if (width > 0f) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = withOpacity(shapeStyle.strokeColorArgb, shapeStyle.opacity)
            }
            canvas.drawPath(path, stroke)
        }
        // An arrow head is drawn separately so it keeps the shape's stroke style.
        if (shape.kind == ShapeKind.ARROW) {
            val head = arrowHead(shape.bounds)
            if (head != null) {
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = width
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    color = withOpacity(shapeStyle.strokeColorArgb, shapeStyle.opacity)
                }
                head.forEach { segment ->
                    val pathSegment = Path()
                    segment.forEachIndexed { index, point ->
                        val transformed = AnnotationObjectGeometry.transformPoint(
                            point = point,
                            sourceBounds = reference,
                            transform = shape.transform,
                        )
                        val x = transformed.x * pageWidthPx
                        val y = transformed.y * pageHeightPx
                        if (index == 0) pathSegment.moveTo(x, y) else pathSegment.lineTo(x, y)
                    }
                    canvas.drawPath(pathSegment, stroke)
                }
            }
        }
        return true
    }

    /** The sampled outline of a shape in normalized source coordinates. */
    private fun outlineOf(kind: ShapeKind, bounds: NormRect): List<NormPoint> = when (kind) {
        ShapeKind.LINE -> listOf(
            NormPoint(bounds.l, bounds.t),
            NormPoint(bounds.r, bounds.b),
        )

        ShapeKind.ARROW -> listOf(
            NormPoint(bounds.l, bounds.centerY()),
            NormPoint(bounds.r, bounds.centerY()),
        )

        ShapeKind.RECTANGLE -> listOf(
            NormPoint(bounds.l, bounds.t),
            NormPoint(bounds.r, bounds.t),
            NormPoint(bounds.r, bounds.b),
            NormPoint(bounds.l, bounds.b),
        )

        ShapeKind.ROUNDED_RECTANGLE -> roundedRectangleOutline(bounds)

        ShapeKind.ELLIPSE -> ellipseOutline(bounds)

        ShapeKind.TRIANGLE -> listOf(
            NormPoint(bounds.centerX(), bounds.t),
            NormPoint(bounds.r, bounds.b),
            NormPoint(bounds.l, bounds.b),
        )
    }

    /** The two head strokes of an arrow, or null when the shape has no room. */
    private fun arrowHead(bounds: NormRect): List<List<NormPoint>>? {
        val size = minOf(bounds.width(), bounds.height())
        if (size <= 0f) return null
        val headSize = size / 3f
        val tip = NormPoint(bounds.r, bounds.centerY())
        return listOf(
            listOf(NormPoint(bounds.r - headSize, bounds.centerY() - headSize), tip),
            listOf(NormPoint(bounds.r - headSize, bounds.centerY() + headSize), tip),
        )
    }

    /** A rounded rectangle approximated with sampled corner arcs. */
    private fun roundedRectangleOutline(bounds: NormRect): List<NormPoint> {
        val radius = minOf(bounds.width(), bounds.height()) / 6f
        val points = mutableListOf<NormPoint>()
        val corners = listOf(
            Triple(NormPoint(bounds.r - radius, bounds.t + radius), -Math.PI / 2.0, 0.0),
            Triple(NormPoint(bounds.r - radius, bounds.b - radius), 0.0, Math.PI / 2.0),
            Triple(NormPoint(bounds.l + radius, bounds.b - radius), Math.PI / 2.0, Math.PI),
            Triple(NormPoint(bounds.l + radius, bounds.t + radius), Math.PI, 3 * Math.PI / 2.0),
        )
        corners.forEach { (center, startAngle, endAngle) ->
            for (step in 0..ROUNDED_CORNER_SAMPLES) {
                val angle = startAngle + (endAngle - startAngle) * step / ROUNDED_CORNER_SAMPLES
                points += NormPoint(
                    x = center.x + (radius * cos(angle)).toFloat(),
                    y = center.y + (radius * sin(angle)).toFloat(),
                )
            }
        }
        return points
    }

    /** An ellipse approximated with sampled points. */
    private fun ellipseOutline(bounds: NormRect): List<NormPoint> {
        val radiusX = bounds.width() / 2f
        val radiusY = bounds.height() / 2f
        return (0 until ELLIPSE_SAMPLES).map { step ->
            val angle = 2.0 * Math.PI * step / ELLIPSE_SAMPLES
            NormPoint(
                x = bounds.centerX() + (radiusX * cos(angle)).toFloat(),
                y = bounds.centerY() + (radiusY * sin(angle)).toFloat(),
            )
        }
    }

    /** Paints one typed-text object. */
    private fun drawText(
        canvas: Canvas,
        text: TextObject,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): Boolean {
        if (text.text.isEmpty()) return false
        val reference = AnnotationObjectGeometry.transformReferenceBounds(text) ?: return false
        val corners = listOf(
            NormPoint(text.bounds.l, text.bounds.t),
            NormPoint(text.bounds.r, text.bounds.t),
            NormPoint(text.bounds.r, text.bounds.b),
            NormPoint(text.bounds.l, text.bounds.b),
        ).map { point ->
            AnnotationObjectGeometry.transformPoint(point, reference, text.transform)
        }
        val left = corners.minOf { it.x } * pageWidthPx
        val top = corners.minOf { it.y } * pageHeightPx
        val right = corners.maxOf { it.x } * pageWidthPx
        val bottom = corners.maxOf { it.y } * pageHeightPx
        val width = (right - left).coerceAtLeast(1f)
        val height = (bottom - top).coerceAtLeast(1f)
        val textStyle = text.style
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withOpacity(textStyle.colorArgb, 1f)
            textSize = AnnotationObjectMetrics.textSizeFraction(textStyle.fontSizeSp) * pageWidthPx *
                AnnotationObjectMetrics.averageScale(text.transform)
            typeface = typefaceFor(textStyle.bold, textStyle.italic)
        }
        val layout = StaticLayout.Builder
            .obtain(text.text, 0, text.text.length, textPaint, width.toInt().coerceAtLeast(1))
            .setAlignment(
                when (textStyle.alignment) {
                    TextAlignment.START -> Layout.Alignment.ALIGN_NORMAL
                    TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                    TextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
                },
            )
            .build()
        val backgroundColor = textStyle.backgroundColorArgb
        if (backgroundColor != null) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = withOpacity(backgroundColor, 1f)
            }
            canvas.drawRect(left, top, right, top + layout.height.toFloat(), fill)
        }
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        // The stored bounds are authoritative for selection; the glyphs may be
        // shorter than the box, which is why the height is not enforced here.
        if (height <= 0f) return false
        return true
    }

    /** The typeface for a text style. */
    private fun typefaceFor(bold: Boolean, italic: Boolean): android.graphics.Typeface {
        var style = android.graphics.Typeface.NORMAL
        if (bold && italic) style = android.graphics.Typeface.BOLD_ITALIC
        else if (bold) style = android.graphics.Typeface.BOLD
        else if (italic) style = android.graphics.Typeface.ITALIC
        return android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, style)
    }

    /** Paints one image or sticker object. */
    private fun drawMedia(
        canvas: Canvas,
        bounds: NormRect,
        transform: ObjectTransform,
        mediaRef: String,
        opacity: Float,
        pageWidthPx: Float,
        pageHeightPx: Float,
        mediaResolver: MediaResolver,
        missing: MutableSet<String>,
    ): Boolean {
        val reference = bounds
        val corners = listOf(
            NormPoint(bounds.l, bounds.t),
            NormPoint(bounds.r, bounds.t),
            NormPoint(bounds.r, bounds.b),
            NormPoint(bounds.l, bounds.b),
        ).map { point ->
            AnnotationObjectGeometry.transformPoint(point, reference, transform)
        }
        val bitmap = mediaResolver.resolve(mediaRef)
        if (bitmap == null) {
            missing += mediaRef
            drawMissingMediaPlaceholder(canvas, corners, pageWidthPx, pageHeightPx)
            return false
        }
        val source = Rect(0, 0, bitmap.width, bitmap.height)
        val destination = FloatArray(8)
        corners.forEachIndexed { index, point ->
            destination[index * 2] = point.x * pageWidthPx
            destination[index * 2 + 1] = point.y * pageHeightPx
        }
        val matrix = Matrix().apply {
            setPolyToPoly(SOURCE_RECT_POINTS, 0, destination, 0, 4)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (opacity.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        canvas.save()
        canvas.concat(matrix)
        canvas.drawBitmap(bitmap, source, RectF(0f, 0f, source.width().toFloat(), source.height().toFloat()), paint)
        canvas.restore()
        return true
    }

    /** The source-rect corners used by the media affine mapping. */
    private val SOURCE_RECT_POINTS = floatArrayOf(
        0f, 0f,
        1f, 0f,
        1f, 1f,
        0f, 1f,
    )

    /** A recoverable placeholder for media that cannot be read. */
    private fun drawMissingMediaPlaceholder(
        canvas: Canvas,
        corners: List<NormPoint>,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ) {
        val left = corners.minOf { it.x } * pageWidthPx
        val top = corners.minOf { it.y } * pageHeightPx
        val right = corners.maxOf { it.x } * pageWidthPx
        val bottom = corners.maxOf { it.y } * pageHeightPx
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(48, 128, 128, 128)
        }
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(160, 128, 128, 128)
        }
        canvas.drawRect(left, top, right, bottom, fill)
        canvas.drawRect(left, top, right, bottom, border)
    }

    /** Applies an opacity multiplier to an ARGB colour. */
    private fun withOpacity(argb: Int, opacity: Float): Int {
        val alpha = (Color.alpha(argb) * opacity.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(argb), Color.green(argb), Color.blue(argb))
    }
}

package com.example.readflow.document

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.example.readflow.model.NormRect
import com.example.readflow.model.annotation.AnnotationObject
import com.example.readflow.model.annotation.ImageObject
import com.example.readflow.model.annotation.ObjectTransform
import com.example.readflow.model.annotation.ShapeKind
import com.example.readflow.model.annotation.ShapeObject
import com.example.readflow.model.annotation.ShapeStyle
import com.example.readflow.model.annotation.StrokeFamily
import com.example.readflow.model.annotation.StrokeObject
import com.example.readflow.model.annotation.StrokePoint
import com.example.readflow.model.annotation.StrokeSegment
import com.example.readflow.model.annotation.StrokeStyle
import com.example.readflow.model.annotation.TextAlignment
import com.example.readflow.model.annotation.TextObject
import com.example.readflow.model.annotation.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * F14.2–F14.4: the shared object renderer paints strokes, shapes, text, and
 * media the same way on screen and in the exported PDF.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnnotationObjectRendererTest {

    private val pageWidth = 1000f
    private val pageHeight = 1400f

    /** The stroke runs from (100,140) to (500,700); its midpoint is (300,420). */
    private val strokeMidpointX = 300
    private val strokeMidpointY = 420

    private fun canvas(): Pair<Canvas, Bitmap> {
        val bitmap = Bitmap.createBitmap(1000, 1400, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        return Canvas(bitmap) to bitmap
    }

    private fun stroke(
        id: String = "stroke",
        color: Int = Color.RED,
        erased: Set<String> = emptySet(),
        segments: List<StrokeSegment> = listOf(
            StrokeSegment(
                id = "$id-seg0",
                points = listOf(StrokePoint(0.1f, 0.1f), StrokePoint(0.5f, 0.5f)),
            ),
        ),
    ): StrokeObject = StrokeObject(
        id = id,
        transform = ObjectTransform.IDENTITY,
        zIndex = 0,
        style = StrokeStyle(
            family = StrokeFamily.BALL,
            widthDp = 20f,
            colorArgb = color,
            opacity = 1f,
            pressureSensitive = false,
        ),
        segments = segments,
        erasedSegmentIds = erased,
    )

    @Test
    fun `a stroke paints pixels in its colour`() {
        val (canvas, bitmap) = canvas()

        val result = AnnotationObjectRenderer.draw(canvas, listOf(stroke()), pageWidth, pageHeight)

        assertEquals(1, result.drawnObjects)
        val pixel = bitmap.getPixel(strokeMidpointX, strokeMidpointY)
        assertEquals("stroke red channel", Color.red(Color.RED), Color.red(pixel))
        assertEquals("stroke green channel", Color.green(Color.RED), Color.green(pixel))
    }

    @Test
    fun `an erased segment is not painted`() {
        val (canvas, bitmap) = canvas()
        val erased = stroke(erased = setOf("stroke-seg0"))

        AnnotationObjectRenderer.draw(canvas, listOf(erased), pageWidth, pageHeight)

        val pixel = bitmap.getPixel(strokeMidpointX, strokeMidpointY)
        assertEquals("erased stroke leaves the page untouched", 255, Color.red(pixel))
        assertEquals("erased stroke leaves the page untouched", 255, Color.green(pixel))
    }

    @Test
    fun `a shape paints its fill`() {
        val (canvas, bitmap) = canvas()
        val shape = ShapeObject(
            id = "shape",
            transform = ObjectTransform.IDENTITY,
            zIndex = 0,
            kind = ShapeKind.RECTANGLE,
            bounds = NormRect(0.2f, 0.2f, 0.6f, 0.6f),
            style = ShapeStyle(
                strokeColorArgb = Color.BLACK,
                fillColorArgb = Color.BLUE,
                strokeWidthDp = 4f,
                opacity = 1f,
            ),
        )

        val result = AnnotationObjectRenderer.draw(canvas, listOf(shape), pageWidth, pageHeight)

        assertEquals(1, result.drawnObjects)
        val pixel = bitmap.getPixel(400, 400)
        assertEquals("shape fill blue channel", Color.blue(Color.BLUE), Color.blue(pixel))
        assertEquals("shape fill red channel", Color.red(Color.BLUE), Color.red(pixel))
    }

    @Test
    fun `text paints glyphs`() {
        val (canvas, bitmap) = canvas()
        val text = TextObject(
            id = "text",
            transform = ObjectTransform.IDENTITY,
            zIndex = 0,
            bounds = NormRect(0.1f, 0.1f, 0.9f, 0.3f),
            text = "Hello",
            style = TextStyle(
                colorArgb = Color.BLACK,
                fontSizeSp = 40f,
                fontFamily = null,
                bold = false,
                italic = false,
                backgroundColorArgb = null,
                alignment = TextAlignment.START,
            ),
        )

        val result = AnnotationObjectRenderer.draw(canvas, listOf(text), pageWidth, pageHeight)

        assertEquals(1, result.drawnObjects)
        var darkPixels = 0
        for (x in 100..900 step 4) {
            for (y in 140..420 step 4) {
                if (Color.red(bitmap.getPixel(x, y)) < 100) darkPixels++
            }
        }
        assertTrue("glyphs painted", darkPixels > 0)
    }

    @Test
    fun `missing media is reported and replaced by a placeholder`() {
        val (canvas, bitmap) = canvas()
        val image = ImageObject(
            id = "image",
            transform = ObjectTransform.IDENTITY,
            zIndex = 0,
            bounds = NormRect(0.2f, 0.2f, 0.6f, 0.6f),
            mediaRef = "imports/missing.webp",
            opacity = 1f,
        )

        val result = AnnotationObjectRenderer.draw(canvas, listOf(image), pageWidth, pageHeight)

        assertTrue("missing media reported", "imports/missing.webp" in result.missingMediaRefs)
        assertEquals("the object itself is not painted", 0, result.drawnObjects)
        val pixel = bitmap.getPixel(400, 400)
        assertTrue("placeholder is drawn", Color.alpha(pixel) > 0)
    }

    @Test
    fun `resolvable media is painted`() {
        val (canvas, bitmap) = canvas()
        val media = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val image = ImageObject(
            id = "image",
            transform = ObjectTransform.IDENTITY,
            zIndex = 0,
            bounds = NormRect(0.2f, 0.2f, 0.6f, 0.6f),
            mediaRef = "imports/present.webp",
            opacity = 1f,
        )

        val result = AnnotationObjectRenderer.draw(
            canvas = canvas,
            objects = listOf(image),
            pageWidthPx = pageWidth,
            pageHeightPx = pageHeight,
            mediaResolver = { media },
        )

        assertEquals(1, result.drawnObjects)
        assertTrue(result.missingMediaRefs.isEmpty())
        val pixel = bitmap.getPixel(400, 560)
        assertEquals("media green channel", Color.green(Color.GREEN), Color.green(pixel))
    }

    @Test
    fun `objects are painted in z-order`() {
        val (canvas, bitmap) = canvas()
        val bottom = stroke(id = "bottom", color = Color.RED).copy(zIndex = 0)
        val top = stroke(id = "top", color = Color.BLUE).copy(zIndex = 1)

        AnnotationObjectRenderer.draw(canvas, listOf(bottom, top), pageWidth, pageHeight)

        val pixel = bitmap.getPixel(strokeMidpointX, strokeMidpointY)
        assertEquals("the topmost object wins", Color.blue(Color.BLUE), Color.blue(pixel))
        assertEquals("the topmost object wins", Color.red(Color.BLUE), Color.red(pixel))
    }

    @Test
    fun `an empty object list paints nothing`() {
        val (canvas, bitmap) = canvas()

        val result = AnnotationObjectRenderer.draw(canvas, emptyList<AnnotationObject>(), pageWidth, pageHeight)

        assertEquals(0, result.drawnObjects)
        assertEquals(255, Color.red(bitmap.getPixel(10, 10)))
    }
}

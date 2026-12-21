package com.noteit.app

import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageContentSerializerTest {

    @Test
    fun roundTripsAllElementTypes() {
        val original = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "st1",
                    toolType = ToolType.FOUNTAIN,
                    colorArgb = 0xFF2563EB,
                    strokeWidth = 4.5f,
                    opacity = 0.9f,
                    pressureSensitivity = 0.7f,
                    smoothing = 0.5f,
                    points = listOf(
                        StrokePoint(10f, 20f, 0.4f, 100L),
                        StrokePoint(30f, 45f, 0.8f, 116L)
                    )
                )
            ),
            shapes = listOf(
                CanvasShape(
                    id = "sh1",
                    shapeType = ShapeType.ARROW,
                    startX = 0f,
                    startY = 0f,
                    endX = 120f,
                    endY = 80f,
                    strokeColorArgb = 0xFFDC2626,
                    fillColorArgb = null,
                    strokeWidth = 3f,
                    dashed = true
                )
            ),
            textBoxes = listOf(
                CanvasTextBox(
                    id = "tb1",
                    x = 50f,
                    y = 60f,
                    width = 400f,
                    text = "Hello NoteIt!",
                    fontSizeSp = 24f,
                    colorArgb = 0xFF1E293B,
                    backgroundColorArgb = 0x80FEF08A,
                    isBold = true
                )
            ),
            images = listOf(
                CanvasImage(
                    id = "img1",
                    fileName = "diagram.png",
                    x = 100f,
                    y = 200f,
                    width = 300f,
                    height = 200f,
                    rotationDeg = 15f,
                    opacity = 0.95f
                )
            )
        )

        val encoded = PageContentSerializer.encode(original)
        val decoded = PageContentSerializer.decode(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun decodesInvalidOrEmptyJsonSafely() {
        assertTrue(PageContentSerializer.decode("").isEmpty)
        assertTrue(PageContentSerializer.decode("{broken").isEmpty)
    }
}

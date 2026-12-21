package com.noteit.app

import com.noteit.app.ink.ShapeRecognizer
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ShapeRecognizerTest {

    @Test
    fun recognizesStraightLine() {
        val pts = (0..20).map { i ->
            StrokePoint(100f + i * 15f, 200f + i * 4f, 0.5f, i * 10L)
        }
        val recognized = ShapeRecognizer.recognize(pts)
        assertNotNull(recognized)
        assertEquals(ShapeType.LINE, recognized!!.shapeType)
    }

    @Test
    fun recognizesCircle() {
        val pts = (0..40).map { i ->
            val angle = (i.toDouble() / 40.0) * 2.0 * PI
            StrokePoint(
                x = 300f + (cos(angle) * 120.0).toFloat(),
                y = 300f + (sin(angle) * 120.0).toFloat(),
                pressure = 0.5f,
                timestampMs = i * 10L
            )
        }
        val recognized = ShapeRecognizer.recognize(pts)
        assertNotNull(recognized)
        assertEquals(ShapeType.OVAL, recognized!!.shapeType)
    }

    @Test
    fun recognizesRectangle() {
        val pts = mutableListOf<StrokePoint>()
        fun addEdge(x1: Float, y1: Float, x2: Float, y2: Float) {
            for (i in 0 until 10) {
                val t = i / 10f
                pts.add(StrokePoint(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, 0.5f, pts.size * 10L))
            }
        }
        addEdge(100f, 100f, 340f, 100f)
        addEdge(340f, 100f, 340f, 260f)
        addEdge(340f, 260f, 100f, 260f)
        addEdge(100f, 260f, 100f, 100f)
        pts.add(StrokePoint(100f, 100f, 0.5f, pts.size * 10L))

        val recognized = ShapeRecognizer.recognize(pts)
        assertNotNull(recognized)
        assertEquals(ShapeType.RECTANGLE, recognized!!.shapeType)
    }

    @Test
    fun rejectsRandomSquiggle() {
        val pts = (0..20).map { i ->
            StrokePoint(
                x = 100f + i * 18f,
                y = 200f + (if (i % 2 == 0) 90f else -90f),
                pressure = 0.5f,
                timestampMs = i * 10L
            )
        }
        assertNull(ShapeRecognizer.recognize(pts))
    }
}

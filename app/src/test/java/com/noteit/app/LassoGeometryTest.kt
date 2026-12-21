package com.noteit.app

import com.noteit.app.ink.LassoGeometry
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LassoGeometryTest {

    @Test
    fun pointInPolygonRayCastingWorks() {
        val square = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
        assertTrue(LassoGeometry.isPointInPolygon(50f, 50f, square))
        assertFalse(LassoGeometry.isPointInPolygon(150f, 50f, square))
    }

    @Test
    fun findSelectedIdsSelectsOnlyEnclosedElements() {
        val insideStroke = InkStroke(
            id = "s-in",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(20f, 20f), StrokePoint(40f, 40f))
        )
        val outsideStroke = InkStroke(
            id = "s-out",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(300f, 300f), StrokePoint(350f, 350f))
        )
        val content = PageContent(strokes = listOf(insideStroke, outsideStroke))
        val lasso = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)

        val sel = LassoGeometry.findSelectedIds(content, lasso)
        assertEquals(setOf("s-in"), sel.strokeIds)
    }

    @Test
    fun partialEraserSplitsStrokeIntoTwoSubStrokes() {
        val line = InkStroke(
            id = "line-1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = (0..10).map { i -> StrokePoint(i * 20f, 100f, 0.5f, i * 10L) }
        )
        // Erase the middle around x = 100, y = 100
        val parts = LassoGeometry.eraseStrokePartially(line, 100f, 100f, radius = 25f)
        assertEquals(2, parts.size)
        assertTrue(parts[0].points.last().x < 100f)
        assertTrue(parts[1].points.first().x > 100f)
    }

    @Test
    fun transformSelectionMovesAndRecolors() {
        val stroke = InkStroke(
            id = "s1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(10f, 20f), StrokePoint(30f, 40f))
        )
        val content = PageContent(strokes = listOf(stroke))
        val sel = LassoGeometry.findSelectedIds(content, listOf(0f to 0f, 50f to 0f, 50f to 50f, 0f to 50f))

        val moved = LassoGeometry.transformSelection(
            content = content,
            selection = sel,
            dx = 100f,
            dy = 50f,
            recolorArgb = 0xFFDC2626
        )
        val updated = moved.strokes.first()
        assertEquals(110f, updated.points[0].x, 0.01f)
        assertEquals(70f, updated.points[0].y, 0.01f)
        assertEquals(0xFFDC2626L, updated.colorArgb)
    }
}

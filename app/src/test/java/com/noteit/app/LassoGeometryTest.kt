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

    @Test
    fun fitCapturedImageBoundsPreservesAspectAndClampsToPage() {
        val pageW = 1200f
        val pageH = 1600f

        // Oversized landscape capture scales down preserving 2:1 aspect ratio and stays <= 75% width
        val big = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 2000f,
            srcHeightPt = 1000f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            centerNormX = 0.5f,
            centerNormY = 0.5f
        )
        assertEquals(pageW * 0.75f, big.width, 0.5f)
        assertEquals(big.width / 2f, big.height, 0.5f)
        assertTrue(big.left >= 24f && big.right <= pageW - 24f)

        // Tiny capture upscales gently while keeping aspect ratio
        val tiny = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 40f,
            srcHeightPt = 80f,
            pageWidthPt = pageW,
            pageHeightPt = pageH
        )
        assertTrue(tiny.width >= 120f && tiny.height >= 120f)
        assertEquals(0.5f, tiny.width / tiny.height, 0.02f)

        // Drop near edge clamps cleanly inside page margins
        val edge = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 400f,
            srcHeightPt = 300f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            centerNormX = 0.99f,
            centerNormY = 0.01f
        )
        assertEquals(pageW - 400f - 24f, edge.left, 0.5f)
        assertEquals(24f, edge.top, 0.5f)
    }
}

package com.noteit.app

import android.graphics.Canvas
import android.graphics.Path
import com.noteit.app.ink.InkBrushFactory
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.ink.StrokeCanvasRenderer.DryInkRenderStrategy
import com.noteit.app.model.InkStroke
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InkOutlineRenderTest {

    @Test
    fun extractOutlinePaths_returnsAllNonEmptyPathsAcrossGroups() {
        val p0 = Path()
        val p2 = Path()
        val result = InkStrokeBridge.extractOutlinePaths(
            renderGroupCount = 3,
            outlineCountForGroup = { group -> if (group == 1) 0 else 2 },
            extractGroupPath = { group ->
                when (group) {
                    0 -> p0
                    2 -> p2
                    else -> error("Should skip group with outlineCount == 0")
                }
            },
            isPathEmpty = { false }
        )

        assertEquals(2, result.size)
        assertSame(p0, result[0])
        assertSame(p2, result[1])
    }

    @Test
    fun extractOutlinePaths_skipsEmptyPathsAndSurvivesExceptions() {
        val emptyPath = Path()
        val validPath = Path()
        val result = InkStrokeBridge.extractOutlinePaths(
            renderGroupCount = 4,
            outlineCountForGroup = { group ->
                if (group == 0) throw IllegalStateException("outline count boom")
                1
            },
            extractGroupPath = { group ->
                when (group) {
                    1 -> throw RuntimeException("extract boom")
                    2 -> emptyPath
                    3 -> validPath
                    else -> null
                }
            },
            isPathEmpty = { it === emptyPath }
        )

        assertEquals(1, result.size)
        assertSame(validPath, result[0])
    }

    @Test
    fun extractOutlinePaths_returnsEmptyForNonPositiveGroupCount() {
        assertTrue(
            InkStrokeBridge.extractOutlinePaths(
                renderGroupCount = 0,
                outlineCountForGroup = { error("not called") },
                extractGroupPath = { error("not called") }
            ).isEmpty()
        )
        assertTrue(
            InkStrokeBridge.extractOutlinePaths(
                renderGroupCount = -2,
                outlineCountForGroup = { error("not called") },
                extractGroupPath = { error("not called") }
            ).isEmpty()
        )
    }

    @Test
    fun resolveDryInkRenderStrategy_prefersOutlinePathThenFallbackThenCanvasRenderer() {
        // Always OUTLINE_PATH when outline paths exist.
        assertEquals(
            DryInkRenderStrategy.OUTLINE_PATH,
            StrokeCanvasRenderer.resolveDryInkRenderStrategy(
                hasOutlinePaths = true,
                hasFallbackPoints = false,
                hasCanvasStrokeRenderer = false
            )
        )
        assertEquals(
            DryInkRenderStrategy.OUTLINE_PATH,
            StrokeCanvasRenderer.resolveDryInkRenderStrategy(
                hasOutlinePaths = true,
                hasFallbackPoints = true,
                hasCanvasStrokeRenderer = true
            )
        )

        // Never falls back to CanvasStrokeRenderer (drawMesh) when Kotlin fallback points exist.
        assertEquals(
            DryInkRenderStrategy.FALLBACK_GEOMETRY,
            StrokeCanvasRenderer.resolveDryInkRenderStrategy(
                hasOutlinePaths = false,
                hasFallbackPoints = true,
                hasCanvasStrokeRenderer = true
            )
        )

        // Only uses CanvasStrokeRenderer when there are neither outline paths nor fallback points.
        assertEquals(
            DryInkRenderStrategy.CANVAS_STROKE_RENDERER,
            StrokeCanvasRenderer.resolveDryInkRenderStrategy(
                hasOutlinePaths = false,
                hasFallbackPoints = false,
                hasCanvasStrokeRenderer = true
            )
        )

        // Defaults safely to FALLBACK_GEOMETRY when nothing is available.
        assertEquals(
            DryInkRenderStrategy.FALLBACK_GEOMETRY,
            StrokeCanvasRenderer.resolveDryInkRenderStrategy(
                hasOutlinePaths = false,
                hasFallbackPoints = false,
                hasCanvasStrokeRenderer = false
            )
        )
    }

    @Test
    fun drawStrokeWithInkRendererOnJvm_andEffectiveColorComputation_doNotThrow() {
        val color = InkBrushFactory.computeEffectiveColorInt(0xFF1E293B, 0.5f, ToolType.FOUNTAIN)
        assertEquals(0x7F1E293B, color)

        val pencilColor = InkBrushFactory.computeEffectiveColorInt(0xFF1E293B, 1.0f, ToolType.PENCIL)
        assertEquals((255 * 0.86f).toInt(), (pencilColor ushr 24) and 0xFF)

        val stroke = InkStroke(
            id = "jvm-dry-stroke",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF1E293B,
            strokeWidth = 4f,
            opacity = 1f,
            points = listOf(StrokePoint(0f, 0f, 0.5f, 0L), StrokePoint(20f, 10f, 0.6f, 16L))
        )
        StrokeCanvasRenderer.drawStroke(
            canvas = Canvas(),
            stroke = stroke,
            isDarkPaper = false,
            useInkRenderer = true
        )
    }
}

package com.noteit.app

import android.app.Application
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Xfermode
import com.noteit.app.ink.InkBrushFactory
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.ink.StrokeCanvasRenderer.DryInkRenderStrategy
import com.noteit.app.model.InkStroke
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class InkOutlineRenderTest {

    private data class RecordedCall(
        val kind: String,
        val color: Int,
        val style: Paint.Style?,
        val strokeWidth: Float,
        val xfermode: Xfermode?
    )

    private class RecordingCanvas : Canvas() {
        val calls = mutableListOf<RecordedCall>()

        override fun drawPath(path: Path, paint: Paint) {
            calls.add(RecordedCall("path", paint.color, paint.style, paint.strokeWidth, paint.xfermode))
        }

        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
            calls.add(RecordedCall("circle", paint.color, paint.style, paint.strokeWidth, paint.xfermode))
        }
    }

    @Before
    fun clearCaches() {
        StrokeCanvasRenderer.clearStrokeCache()
    }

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
    fun drawStroke_emitsExpectedGeometryColorStyleAndBlendModes() {
        val color = InkBrushFactory.computeEffectiveColorInt(0xFF1E293B, 0.5f, ToolType.FOUNTAIN)
        assertEquals(0x7F1E293B, color)

        val pencilColor = InkBrushFactory.computeEffectiveColorInt(0xFF1E293B, 1.0f, ToolType.PENCIL)
        assertEquals((255 * 0.86f).toInt(), (pencilColor ushr 24) and 0xFF)

        // Multi-point fountain stroke draws filled ribbon path + 2 end-cap circles.
        val fountainCanvas = RecordingCanvas()
        val fountainStroke = InkStroke(
            id = "rec-fountain",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF1E293B,
            strokeWidth = 4f,
            opacity = 1f,
            points = listOf(
                StrokePoint(0f, 0f, 0.5f, 0L),
                StrokePoint(20f, 10f, 0.6f, 16L),
                StrokePoint(40f, 20f, 0.5f, 32L)
            )
        )
        StrokeCanvasRenderer.drawStroke(
            canvas = fountainCanvas,
            stroke = fountainStroke,
            isDarkPaper = false,
            useInkRenderer = false
        )
        assertEquals(1, fountainCanvas.calls.count { it.kind == "path" })
        assertEquals(2, fountainCanvas.calls.count { it.kind == "circle" })
        val pathCall = fountainCanvas.calls.first { it.kind == "path" }
        assertEquals(Paint.Style.FILL, pathCall.style)
        assertEquals(0xFF1E293B.toInt(), pathCall.color)

        // Single-point dot stroke draws 1 circle and no path.
        val dotCanvas = RecordingCanvas()
        val dotStroke = InkStroke(
            id = "rec-dot",
            toolType = ToolType.BALLPOINT,
            colorArgb = 0xFF2563EB,
            strokeWidth = 6f,
            opacity = 1f,
            points = listOf(StrokePoint(10f, 15f, 0.5f, 0L))
        )
        StrokeCanvasRenderer.drawStroke(dotCanvas, dotStroke, isDarkPaper = false, useInkRenderer = false)
        assertEquals(0, dotCanvas.calls.count { it.kind == "path" })
        assertEquals(1, dotCanvas.calls.count { it.kind == "circle" })

        // Highlighter uses STROKE style, stroke width, and MULTIPLY xfermode only on light paper.
        val hlStroke = InkStroke(
            id = "rec-hl",
            toolType = ToolType.HIGHLIGHTER,
            colorArgb = 0xFFFDE047,
            strokeWidth = 24f,
            opacity = 0.42f,
            points = listOf(StrokePoint(0f, 0f, 0.5f, 0L), StrokePoint(50f, 0f, 0.5f, 16L))
        )
        val lightHlCanvas = RecordingCanvas()
        StrokeCanvasRenderer.drawStroke(lightHlCanvas, hlStroke, isDarkPaper = false, useInkRenderer = false)
        val lightHlCall = lightHlCanvas.calls.single()
        assertEquals("path", lightHlCall.kind)
        assertEquals(Paint.Style.STROKE, lightHlCall.style)
        assertEquals(24f, lightHlCall.strokeWidth, 0.001f)
        assertNotNull(lightHlCall.xfermode)

        val darkHlCanvas = RecordingCanvas()
        StrokeCanvasRenderer.drawStroke(darkHlCanvas, hlStroke, isDarkPaper = true, useInkRenderer = false)
        val darkHlCall = darkHlCanvas.calls.single()
        assertEquals("path", darkHlCall.kind)
        assertEquals(Paint.Style.STROKE, darkHlCall.style)
        assertNull(darkHlCall.xfermode)

        // Pencil stroke scales alpha by 0.86.
        val pencilCanvas = RecordingCanvas()
        val pencilStroke = InkStroke(
            id = "rec-pencil",
            toolType = ToolType.PENCIL,
            colorArgb = 0xFF1E293B,
            strokeWidth = 3f,
            opacity = 1f,
            points = listOf(StrokePoint(0f, 0f, 0.5f, 0L), StrokePoint(30f, 15f, 0.5f, 16L))
        )
        StrokeCanvasRenderer.drawStroke(pencilCanvas, pencilStroke, isDarkPaper = false, useInkRenderer = false)
        assertTrue(pencilCanvas.calls.isNotEmpty())
        val pencilAlpha = (pencilCanvas.calls.first().color ushr 24) and 0xFF
        assertEquals((255 * 0.86f).toInt(), pencilAlpha)

        // Empty stroke produces no draw calls.
        val emptyCanvas = RecordingCanvas()
        val emptyStroke = InkStroke(
            id = "rec-empty",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF1E293B,
            strokeWidth = 4f,
            opacity = 1f,
            points = emptyList()
        )
        StrokeCanvasRenderer.drawStroke(emptyCanvas, emptyStroke, isDarkPaper = false, useInkRenderer = false)
        assertTrue(emptyCanvas.calls.isEmpty())
    }
}

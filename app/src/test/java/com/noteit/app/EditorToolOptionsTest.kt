package com.noteit.app

import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.model.EraserMode
import com.noteit.app.model.InkStroke
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.ui.editor.EditorTools
import com.noteit.app.ui.editor.SecondaryTools
import com.noteit.app.ui.editor.quickWidths
import com.noteit.app.ui.editor.toolWidth
import com.noteit.app.ui.editor.withToolWidth
import org.junit.Assert.*
import org.junit.Test

class EditorToolOptionsTest {
    @Test fun secondaryPanesExposeOnlyBallpointAndStreamlinedToolbar() {
        assertEquals(ToolType.BALLPOINT, SecondaryTools.pen)
        assertEquals(listOf(ToolType.BALLPOINT), SecondaryTools.inkPens)
        assertEquals(
            listOf(
                ToolType.BALLPOINT, ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO,
                ToolType.CAPTURE, ToolType.SHAPE, ToolType.IMAGE
            ),
            SecondaryTools.toolbar
        )
        val removedTools = listOf(
            ToolType.FOUNTAIN, ToolType.FOUNTAIN_SOFT, ToolType.PENCIL, ToolType.BRUSH,
            ToolType.CHANGE_STYLE, ToolType.BLOCK
        )
        (removedTools + listOf(ToolType.HAND, ToolType.TEXT)).forEach { excluded ->
            assertFalse("$excluded should be excluded from secondary toolbar", excluded in SecondaryTools.toolbar)
        }
        removedTools.forEach { excluded ->
            assertFalse("$excluded should be excluded from primary tools", excluded in ToolbarConfig.PRIMARY_ALLOWED_TOOLS)
            assertFalse("$excluded should be excluded from secondary tools", excluded in ToolbarConfig.SECONDARY_ALLOWED_TOOLS)
        }
        assertEquals(ToolType.BALLPOINT, CanvasToolConfig().toolType)
        assertEquals(setOf(ToolType.BALLPOINT, ToolType.HIGHLIGHTER), EditorTools.allowedPresetTools)
        assertTrue(ToolbarConfig().normalizedOrder().containsAll(ToolType.entries.filter { it.isInkPen }))
    }

    @Test fun secondaryPresetsAllowOnlyBallpointAndHighlighter() {
        for (tool in ToolType.entries) {
            val expected = tool.takeIf { it == ToolType.BALLPOINT || it == ToolType.HIGHLIGHTER }
            assertEquals(expected, SecondaryTools.presetTool(tool.name))
        }
        assertNull(SecondaryTools.presetTool("unknown"))
    }

    @Test fun eraserWidthsAreDiametersAndDoNotChangeInkSettings() {
        for (mode in EraserMode.entries) {
            val eraser = CanvasToolConfig(toolType = ToolType.ERASER, eraserMode = mode,
                strokeWidth = 7.5f, eraseHighlighterOnly = true)
            assertEquals(30f, eraser.toolWidth, 0f)
            assertEquals(15f, eraser.eraserRadius, 0f)
            assertEquals(eraser.toolWidth, quickWidths(ToolType.ERASER)[1], 0f)
            for (width in quickWidths(ToolType.ERASER) + listOf(4f, 35f, 140f)) {
                val updated = eraser.withToolWidth(width)
                assertEquals(eraser.copy(eraserRadius = width / 2), updated)
                assertEquals(width, updated.toolWidth, 0f)
                val pen = updated.copy(toolType = ToolType.BALLPOINT)
                assertEquals(7.5f, pen.toolWidth, 0f)
                assertEquals(pen.copy(strokeWidth = 5f), pen.withToolWidth(5f))
            }
        }
        assertEquals(listOf(18f, 28f, 42f), quickWidths(ToolType.HIGHLIGHTER))
        assertEquals(listOf(2.5f, 5f, 9.5f), quickWidths(ToolType.BALLPOINT))
    }

    @Test fun largerEraserReachesFartherAndClearsWiderPartialGap() {
        val ink = InkStroke("stroke", ToolType.BALLPOINT, 0xff000000, 2f,
            points = (0..200).map { StrokePoint(it.toFloat(), 100f) })
        val eraser = CanvasToolConfig(toolType = ToolType.ERASER)
        val widths = quickWidths(ToolType.ERASER)
        val small = eraser.withToolWidth(widths.first()).eraserRadius
        val large = eraser.withToolWidth(widths.last()).eraserRadius
        assertFalse(LassoGeometry.hitTestStroke(ink, 100f, 120f, small))
        assertTrue(LassoGeometry.hitTestStroke(ink, 100f, 120f, large))
        fun remaining(radius: Float) = LassoGeometry.eraseStrokePartially(ink, 100f, 100f, radius)
            .sumOf { it.points.size }
        assertTrue(remaining(large) < remaining(small))
    }
}

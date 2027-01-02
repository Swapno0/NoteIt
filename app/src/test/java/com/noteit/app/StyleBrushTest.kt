package com.noteit.app

import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.EraserSegment
import com.noteit.app.ink.StyleBrush
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarItem
import com.noteit.app.ui.editor.NotebookUiSession
import com.noteit.app.ui.editor.NotebookUiSessionCodec
import org.junit.Assert.*
import org.junit.Test

class StyleBrushTest {
    private val config = CanvasToolConfig(
        toolType = ToolType.CHANGE_STYLE, stylePen = ToolType.BRUSH,
        colorArgb = 0xFFAABBCC, strokeWidth = 8f, opacity = 0.7f
    )
    private val stroke = InkStroke(
        id = "ink", toolType = ToolType.BALLPOINT, colorArgb = 0xFF222222, strokeWidth = 3f,
        points = listOf(StrokePoint(0f, 50f, 0.3f), StrokePoint(200f, 50f, 0.9f)),
        inkInputBatchBase64 = "inputs", inkMeshBase64 = "old mesh"
    )
    private val sweep = listOf(EraserSegment(100f, 0f, 100f, 100f))

    @Test fun fastSweepRestylesOnlyCrossingHandwritingAndIsReversible() {
        val highlight = stroke.copy(id = "highlight", toolType = ToolType.HIGHLIGHTER)
        val dot = stroke.copy(id = "dot", points = listOf(StrokePoint(150f, 20f)))
        val page = PageContent(strokes = listOf(stroke, highlight, dot))
        val brush = StyleBrush(config)
        val changed = brush.apply(page, sweep)
        val ink = changed.strokes.first()
        assertEquals(stroke.copy(
            toolType = config.stylePen, colorArgb = config.colorArgb, strokeWidth = 8f,
            opacity = config.opacity, inkMeshBase64 = null
        ), ink)
        assertSame(stroke.points, ink.points)
        assertSame(highlight, changed.strokes[1])
        assertSame(dot, changed.strokes[2])
        assertSame(changed, brush.apply(changed, sweep))
        val last = brush.apply(changed, listOf(EraserSegment(151f, 23f, 151f, 23f)))
        assertEquals(config.colorArgb, last.strokes[2].colorArgb)
        val history = UndoRedoManager()
        history.recordTransition(page, last)
        assertEquals(page, history.undo(last))
        assertEquals(last, history.redo(page))
    }

    @Test fun missesAndEmptySweepsAreNoOps() {
        val page = PageContent(strokes = listOf(stroke))
        val brush = StyleBrush(config)
        assertSame(page, brush.apply(page, emptyList()))
        assertSame(page, brush.apply(page, listOf(EraserSegment(20f, 80f, 120f, 80f))))
        assertSame(page, brush.apply(page, listOf(EraserSegment(250f, 50f, 300f, 50f))))
    }

    @Test fun styleAndRemovedPensAreHiddenFromUiAndLegacySessionsFallBackToBallpoint() {
        val tool = ToolbarItem.CHANGE_STYLE
        assertFalse(tool in ToolbarConfig.PRIMARY_ALLOWED_ITEMS)
        assertFalse(tool in ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        assertFalse(tool in ToolbarConfig.secondaryDefault().visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS))

        val saved = NotebookUiSessionCodec.withToolConfig(NotebookUiSession(), config)
        assertEquals(config, NotebookUiSessionCodec.applyToToolConfig(CanvasToolConfig(), saved))

        listOf(
            ToolType.FOUNTAIN,
            ToolType.FOUNTAIN_SOFT,
            ToolType.BRUSH,
            ToolType.PENCIL,
            ToolType.CHANGE_STYLE,
            ToolType.BLOCK
        ).forEach { removed ->
            val legacy = NotebookUiSession(toolType = removed.name)
            val resolved = NotebookUiSessionCodec.applyToToolConfig(
                base = CanvasToolConfig(),
                saved = legacy,
                allowedTools = ToolbarConfig.PRIMARY_ALLOWED_TOOLS,
                fallbackTool = ToolType.BALLPOINT
            )
            assertEquals("Legacy session for $removed should fall back to BALLPOINT", ToolType.BALLPOINT, resolved.toolType)
        }
    }
}

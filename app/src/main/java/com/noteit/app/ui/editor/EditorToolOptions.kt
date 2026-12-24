package com.noteit.app.ui.editor

import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.DEFAULT_ERASER_WIDTH_PT
import com.noteit.app.model.ToolType

internal object SecondaryTools {
    val pen = ToolType.BALLPOINT
    val toolbar = listOf(
        pen, ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO, ToolType.CAPTURE,
        ToolType.SHAPE, ToolType.TEXT, ToolType.BLOCK, ToolType.IMAGE, ToolType.HAND
    )

    fun presetTool(name: String): ToolType? =
        toolbar.firstOrNull { it.isDrawingTool && it.name == name }
}

// The canvas erases with a radius. All toolbar controls display the full width in page points.
internal val eraserWidthRange = 4f..140f

internal val CanvasToolConfig.toolWidth: Float
    get() = if (toolType == ToolType.ERASER) eraserRadius * 2f else strokeWidth

internal fun CanvasToolConfig.withToolWidth(width: Float): CanvasToolConfig =
    if (toolType == ToolType.ERASER) copy(eraserRadius = width.coerceIn(eraserWidthRange) / 2f)
    else copy(strokeWidth = width)

internal fun quickWidths(tool: ToolType): List<Float> = when (tool) {
    ToolType.ERASER -> listOf(12f, DEFAULT_ERASER_WIDTH_PT, 100f)
    ToolType.HIGHLIGHTER -> listOf(18f, 28f, 42f)
    else -> listOf(2.5f, 5f, 9.5f)
}

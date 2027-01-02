package com.noteit.app.ui.editor

import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.DEFAULT_ERASER_WIDTH_PT
import com.noteit.app.model.ToolType

internal object EditorTools {
    val allowedPresetTools = setOf(ToolType.BALLPOINT, ToolType.HIGHLIGHTER)

    fun presetTool(name: String): ToolType? =
        runCatching { ToolType.valueOf(name) }.getOrNull()?.takeIf { it in allowedPresetTools }
}

internal object SecondaryTools {
    val pen = ToolType.BALLPOINT
    val inkPens = listOf(ToolType.BALLPOINT)
    val allowedPresetTools = EditorTools.allowedPresetTools
    val toolbar = listOf(
        pen, ToolType.HIGHLIGHTER, ToolType.ERASER, ToolType.LASSO, ToolType.CAPTURE,
        ToolType.SHAPE, ToolType.IMAGE
    )

    fun presetTool(name: String): ToolType? = EditorTools.presetTool(name)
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

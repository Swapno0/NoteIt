package com.noteit.app.ui.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.ToolType

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FloatingPenToolbar(
    modifier: Modifier = Modifier,
    isVertical: Boolean,
    isFloating: Boolean,
    toolConfig: CanvasToolConfig,
    presets: List<PenPresetEntity>,
    onSelectTool: (ToolType) -> Unit,
    onApplyPreset: (PenPresetEntity) -> Unit,
    onSavePreset: () -> Unit,
    onDeletePreset: (String) -> Unit,
    onSelectColor: (Long) -> Unit,
    onSelectThickness: (Float) -> Unit,
    onPickImage: () -> Unit,
    onDragDelta: (dx: Float, dy: Float) -> Unit = { _, _ -> }
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        shadowElevation = if (isFloating) 8.dp else 2.dp,
        tonalElevation = 2.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        val toolItems = listOf(
            ToolType.FOUNTAIN to Icons.Default.Create,
            ToolType.BALLPOINT to Icons.Default.Edit,
            ToolType.BRUSH to Icons.Default.Brush,
            ToolType.HIGHLIGHTER to Icons.Default.AutoFixHigh,
            ToolType.ERASER to Icons.Default.CleaningServices,
            ToolType.LASSO to Icons.Default.Gesture,
            ToolType.SHAPE to Icons.Default.Category,
            ToolType.TEXT to Icons.Default.TextFields,
            ToolType.BLOCK to Icons.Default.DashboardCustomize,
            ToolType.IMAGE to Icons.Default.Image,
            ToolType.LASER to Icons.Default.RadioButtonChecked,
            ToolType.HAND to Icons.Default.PanTool
        )

        val quickThicknesses = if (toolConfig.toolType == ToolType.HIGHLIGHTER) {
            listOf(18f, 28f, 42f)
        } else {
            listOf(2.5f, 5f, 9.5f)
        }

        if (isVertical) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isFloating) {
                    DragHandle(onDragDelta)
                }
                toolItems.forEach { (tool, icon) ->
                    ToolbarIconButton(
                        icon = icon,
                        label = tool.displayName,
                        selected = toolConfig.toolType == tool,
                        tintColor = if (tool.isDrawingTool && toolConfig.toolType == tool) {
                            Color(toolConfig.colorArgb.toInt())
                        } else null,
                        onClick = { if (tool == ToolType.IMAGE) onPickImage() else onSelectTool(tool) }
                    )
                }
                HorizontalDivider(modifier = Modifier.width(28.dp).padding(vertical = 4.dp))
                presets.forEach { preset ->
                    PresetDot(preset = preset, onClick = { onApplyPreset(preset) }, onLongClick = { onDeletePreset(preset.id) })
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onSavePreset() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Save preset", modifier = Modifier.size(16.dp))
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isFloating) {
                    DragHandle(onDragDelta)
                }

                // Core tools
                toolItems.forEach { (tool, icon) ->
                    ToolbarIconButton(
                        icon = icon,
                        label = tool.displayName,
                        selected = toolConfig.toolType == tool,
                        tintColor = if (tool.isDrawingTool && toolConfig.toolType == tool) {
                            Color(toolConfig.colorArgb.toInt())
                        } else null,
                        onClick = { if (tool == ToolType.IMAGE) onPickImage() else onSelectTool(tool) }
                    )
                }

                VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                // Quick ink colors
                val colors = if (toolConfig.toolType == ToolType.HIGHLIGHTER) {
                    InkColorPalette.highlighterColors.take(4)
                } else {
                    InkColorPalette.quickColors
                }
                colors.forEach { argb ->
                    val selected = toolConfig.colorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(argb.toInt()))
                            .border(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.16f),
                                shape = CircleShape
                            )
                            .clickable { onSelectColor(argb) }
                    )
                }

                VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                // Quick thickness dots
                quickThicknesses.forEachIndexed { idx, w ->
                    val dotDp = (6 + idx * 4).dp
                    val selected = kotlin.math.abs(toolConfig.strokeWidth - w) < 1.2f
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { onSelectThickness(w) },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(dotDp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
                        )
                    }
                }

                VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                // Saved favorite pen presets
                presets.forEach { preset ->
                    PresetDot(
                        preset = preset,
                        onClick = { onApplyPreset(preset) },
                        onLongClick = { onDeletePreset(preset.id) }
                    )
                }

                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onSavePreset() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Save favorite pen", modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(2.dp))
            }
        }
    }
}

@Composable
private fun DragHandle(onDragDelta: (Float, Float) -> Unit) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(MaterialTheme.shapes.small)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDragDelta(dragAmount.x, dragAmount.y)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.DragIndicator,
            contentDescription = "Drag toolbar",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ToolbarIconButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    tintColor: Color?,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tintColor ?: if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetDot(
    preset: PenPresetEntity,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val isHighlighter = preset.toolType == ToolType.HIGHLIGHTER.name
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(if (isHighlighter) RoundedCornerShape(7.dp) else CircleShape)
            .background(Color(preset.colorArgb.toInt()))
            .border(
                width = 1.5.dp,
                color = Color.White,
                shape = if (isHighlighter) RoundedCornerShape(7.dp) else CircleShape
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(if (preset.strokeWidth > 10f) 10.dp else 5.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.85f))
        )
    }
}

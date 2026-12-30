package com.noteit.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatPaint
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarItem
import com.noteit.app.ui.components.ConfirmDeleteDialog
import kotlin.math.abs

internal fun toolIconFor(tool: ToolType): ImageVector = when (tool) {
    ToolType.FOUNTAIN -> Icons.Default.Create
    ToolType.FOUNTAIN_SOFT -> Icons.Default.Draw
    ToolType.BALLPOINT -> Icons.Default.Edit
    ToolType.BRUSH -> Icons.Default.Brush
    ToolType.PENCIL -> Icons.Default.BorderColor
    ToolType.HIGHLIGHTER -> Icons.Default.AutoFixHigh
    ToolType.ERASER -> Icons.Default.CleaningServices
    ToolType.CHANGE_STYLE -> Icons.Default.FormatPaint
    ToolType.LASSO -> Icons.Default.Gesture
    ToolType.CAPTURE -> Icons.Default.Crop
    ToolType.SHAPE -> Icons.Default.Category
    ToolType.TEXT -> Icons.Default.TextFields
    ToolType.BLOCK -> Icons.Default.DashboardCustomize
    ToolType.IMAGE -> Icons.Default.Image
    ToolType.LASER -> Icons.Default.RadioButtonChecked
    ToolType.HAND -> Icons.Default.PanTool
}

internal fun toolbarItemIconFor(item: ToolbarItem): ImageVector = when (item) {
    ToolbarItem.UNDO -> Icons.AutoMirrored.Filled.Undo
    ToolbarItem.REDO -> Icons.AutoMirrored.Filled.Redo
    ToolbarItem.NOTION_BLOCKS -> Icons.Default.AutoAwesome
    else -> toolIconFor(item.toolType ?: ToolType.FOUNTAIN)
}

private val FountainNibShape: Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(w * 0.50f, h * 0.03f)
    cubicTo(w * 0.72f, h * 0.24f, w * 0.96f, h * 0.48f, w * 0.94f, h * 0.70f)
    cubicTo(w * 0.92f, h * 0.90f, w * 0.74f, h * 0.98f, w * 0.50f, h * 0.98f)
    cubicTo(w * 0.26f, h * 0.98f, w * 0.08f, h * 0.90f, w * 0.06f, h * 0.70f)
    cubicTo(w * 0.04f, h * 0.48f, w * 0.28f, h * 0.24f, w * 0.50f, h * 0.03f)
    close()
}

private val FountainSoftDomeShape: Shape = RoundedCornerShape(
    topStart = 15.dp,
    topEnd = 15.dp,
    bottomStart = 6.dp,
    bottomEnd = 6.dp
)

private val BrushLeafShape: Shape = RoundedCornerShape(
    topStart = 15.dp,
    topEnd = 3.dp,
    bottomStart = 3.dp,
    bottomEnd = 15.dp
)

private val PencilHexShape: Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(w * 0.50f, h * 0.03f)
    lineTo(w * 0.94f, h * 0.27f)
    lineTo(w * 0.94f, h * 0.73f)
    lineTo(w * 0.50f, h * 0.97f)
    lineTo(w * 0.06f, h * 0.73f)
    lineTo(w * 0.06f, h * 0.27f)
    close()
}

private val HighlighterChiselShape: Shape = RoundedCornerShape(6.dp)

@Composable
fun FloatingPenToolbar(
    modifier: Modifier = Modifier,
    isVertical: Boolean,
    isFloating: Boolean,
    toolConfig: CanvasToolConfig,
    toolbarConfig: ToolbarConfig,
    presets: List<PenPresetEntity>,
    onSelectTool: (ToolType) -> Unit,
    onApplyPreset: (PenPresetEntity) -> Unit,
    onSavePreset: () -> Unit,
    onDeletePreset: (String) -> Unit,
    onReorderPresets: (List<String>) -> Unit,
    onCustomizeToolbar: () -> Unit,
    onOpenPalette: () -> Unit,
    onAlignHandwriting: () -> Unit,
    savedColors: List<Long>,
    onSelectColor: (Long) -> Unit,
    onSelectThickness: (Float) -> Unit,
    onPickImage: () -> Unit,
    hasClipboard: Boolean = false,
    onPasteClipboard: () -> Unit = {},
    canUndo: Boolean = false,
    canRedo: Boolean = false,
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
    onOpenBlocks: () -> Unit = {},
    onDragDelta: (dx: Float, dy: Float) -> Unit = { _, _ -> }
) {
    var livePresets by remember { mutableStateOf(presets) }
    var draggingPresetId by remember { mutableStateOf<String?>(null) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var dragMovedSlots by remember { mutableStateOf(false) }
    var totalDragDistancePx by remember { mutableFloatStateOf(0f) }
    var actionDialogPreset by remember { mutableStateOf<PenPresetEntity?>(null) }
    var confirmDeletePreset by remember { mutableStateOf<PenPresetEntity?>(null) }

    LaunchedEffect(presets, draggingPresetId) {
        if (draggingPresetId == null) {
            livePresets = presets
        }
    }

    val latestPresets by rememberUpdatedState(presets)
    val latestOnReorder by rememberUpdatedState(onReorderPresets)
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val presetStepPx = with(density) { 35.dp.toPx() } // 30.dp badge + ~5.dp spacing

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        shadowElevation = if (isFloating) 8.dp else 2.dp,
        tonalElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        val visibleItems = toolbarConfig.visibleItems()

        val isPresetActive: (PenPresetEntity) -> Boolean = { preset ->
            preset.toolType == toolConfig.toolType.name &&
                preset.colorArgb == toolConfig.colorArgb &&
                abs(preset.strokeWidth - toolConfig.strokeWidth) < 0.4f
        }

        val onPresetDragModifier: (PenPresetEntity) -> Modifier = { preset ->
            Modifier.pointerInput(preset.id, isVertical, presetStepPx) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        draggingPresetId = preset.id
                        dragOffsetPx = 0f
                        dragMovedSlots = false
                        totalDragDistancePx = 0f
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val axisDelta = if (isVertical) dragAmount.y else dragAmount.x
                        dragOffsetPx += axisDelta
                        totalDragDistancePx += abs(axisDelta)

                        val currentIndex = livePresets.indexOfFirst { it.id == preset.id }
                        if (currentIndex != -1) {
                            if (dragOffsetPx > presetStepPx * 0.6f && currentIndex < livePresets.lastIndex) {
                                val nextList = livePresets.toMutableList()
                                val item = nextList.removeAt(currentIndex)
                                nextList.add(currentIndex + 1, item)
                                livePresets = nextList
                                dragOffsetPx -= presetStepPx
                                dragMovedSlots = true
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else if (dragOffsetPx < -presetStepPx * 0.6f && currentIndex > 0) {
                                val nextList = livePresets.toMutableList()
                                val item = nextList.removeAt(currentIndex)
                                nextList.add(currentIndex - 1, item)
                                livePresets = nextList
                                dragOffsetPx += presetStepPx
                                dragMovedSlots = true
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                    onDragEnd = {
                        val finishedId = draggingPresetId
                        val moved = dragMovedSlots
                        val totalDist = totalDragDistancePx
                        val finalOrder = livePresets.map { it.id }

                        draggingPresetId = null
                        dragOffsetPx = 0f
                        dragMovedSlots = false
                        totalDragDistancePx = 0f

                        if (moved) {
                            latestOnReorder(finalOrder)
                        } else if (finishedId == preset.id && totalDist < presetStepPx * 0.45f) {
                            actionDialogPreset = latestPresets.firstOrNull { it.id == preset.id } ?: preset
                        }
                    },
                    onDragCancel = {
                        draggingPresetId = null
                        dragOffsetPx = 0f
                        dragMovedSlots = false
                        totalDragDistancePx = 0f
                        livePresets = latestPresets
                    }
                )
            }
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
                if (toolbarConfig.showColorPalette) {
                    InkPaletteButton(toolConfig.colorArgb, onOpenPalette)
                }
                if (toolbarConfig.showHandwritingAlignment) AlignInkButton(onAlignHandwriting)
                visibleItems.forEach { item ->
                    when (item) {
                        ToolbarItem.UNDO -> ToolbarIconButton(
                            icon = Icons.AutoMirrored.Filled.Undo,
                            label = "Undo",
                            selected = false,
                            tintColor = null,
                            enabled = canUndo,
                            onClick = onUndo
                        )
                        ToolbarItem.REDO -> ToolbarIconButton(
                            icon = Icons.AutoMirrored.Filled.Redo,
                            label = "Redo",
                            selected = false,
                            tintColor = null,
                            enabled = canRedo,
                            onClick = onRedo
                        )
                        ToolbarItem.NOTION_BLOCKS -> ToolbarIconButton(
                            icon = Icons.Default.AutoAwesome,
                            label = "Blocks & Notion Templates",
                            selected = toolConfig.toolType == ToolType.BLOCK,
                            tintColor = if (toolConfig.toolType == ToolType.BLOCK) MaterialTheme.colorScheme.primary else null,
                            onClick = onOpenBlocks
                        )
                        else -> {
                            val tool = item.toolType ?: return@forEach
                            ToolbarIconButton(
                                icon = toolIconFor(tool),
                                label = tool.displayName,
                                selected = toolConfig.toolType == tool,
                                tintColor = if (tool.isDrawingTool && toolConfig.toolType == tool) {
                                    Color(toolConfig.colorArgb.toInt())
                                } else null,
                                onClick = { if (tool == ToolType.IMAGE) onPickImage() else onSelectTool(tool) }
                            )
                        }
                    }
                }
                if (hasClipboard) {
                    ToolbarIconButton(
                        icon = Icons.Default.ContentPaste,
                        label = "Paste",
                        selected = true,
                        tintColor = MaterialTheme.colorScheme.primary,
                        onClick = onPasteClipboard
                    )
                }
                if (toolbarConfig.showQuickColors && savedColors.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.width(28.dp).padding(vertical = 4.dp))
                    InkSwatches(savedColors, toolConfig.colorArgb, 24.dp, onSelectColor)
                }
                if (toolbarConfig.showQuickThicknesses && toolConfig.toolType == ToolType.ERASER) {
                    HorizontalDivider(modifier = Modifier.width(28.dp).padding(vertical = 4.dp))
                    QuickWidthButtons(toolConfig, onSelect = onSelectThickness)
                }
                if (toolbarConfig.showSavedPresets) {
                    HorizontalDivider(modifier = Modifier.width(28.dp).padding(vertical = 4.dp))
                    livePresets.forEach { preset ->
                        key(preset.id) {
                            val isDragging = draggingPresetId == preset.id
                            PresetBadge(
                                preset = preset,
                                isActive = isPresetActive(preset),
                                isDragging = isDragging,
                                modifier = Modifier
                                    .zIndex(if (isDragging) 10f else 0f)
                                    .graphicsLayer {
                                        if (isDragging) {
                                            scaleX = 1.18f
                                            scaleY = 1.18f
                                            translationY = dragOffsetPx
                                        }
                                    }
                                    .then(onPresetDragModifier(preset))
                                    .clickable(enabled = draggingPresetId == null) { onApplyPreset(preset) }
                            )
                        }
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
                HorizontalDivider(modifier = Modifier.width(28.dp).padding(vertical = 4.dp))
                CustomizeToolbarButton(onCustomizeToolbar)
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

                // Core tools & reorderable actions
                if (toolbarConfig.showColorPalette) {
                    InkPaletteButton(toolConfig.colorArgb, onOpenPalette)
                }
                if (toolbarConfig.showHandwritingAlignment) AlignInkButton(onAlignHandwriting)
                visibleItems.forEach { item ->
                    when (item) {
                        ToolbarItem.UNDO -> ToolbarIconButton(
                            icon = Icons.AutoMirrored.Filled.Undo,
                            label = "Undo",
                            selected = false,
                            tintColor = null,
                            enabled = canUndo,
                            onClick = onUndo
                        )
                        ToolbarItem.REDO -> ToolbarIconButton(
                            icon = Icons.AutoMirrored.Filled.Redo,
                            label = "Redo",
                            selected = false,
                            tintColor = null,
                            enabled = canRedo,
                            onClick = onRedo
                        )
                        ToolbarItem.NOTION_BLOCKS -> ToolbarIconButton(
                            icon = Icons.Default.AutoAwesome,
                            label = "Blocks & Notion Templates",
                            selected = toolConfig.toolType == ToolType.BLOCK,
                            tintColor = if (toolConfig.toolType == ToolType.BLOCK) MaterialTheme.colorScheme.primary else null,
                            onClick = onOpenBlocks
                        )
                        else -> {
                            val tool = item.toolType ?: return@forEach
                            ToolbarIconButton(
                                icon = toolIconFor(tool),
                                label = tool.displayName,
                                selected = toolConfig.toolType == tool,
                                tintColor = if (tool.isDrawingTool && toolConfig.toolType == tool) {
                                    Color(toolConfig.colorArgb.toInt())
                                } else null,
                                onClick = { if (tool == ToolType.IMAGE) onPickImage() else onSelectTool(tool) }
                            )
                        }
                    }
                }

                if (hasClipboard) {
                    ToolbarIconButton(
                        icon = Icons.Default.ContentPaste,
                        label = "Paste",
                        selected = true,
                        tintColor = MaterialTheme.colorScheme.primary,
                        onClick = onPasteClipboard
                    )
                }

                if (toolbarConfig.showQuickColors) {
                    VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                    val colors = InkColorPalette.quickSwatches(toolConfig.toolType, savedColors)
                    InkSwatches(colors, toolConfig.colorArgb, 24.dp, onSelectColor)
                }

                if (toolbarConfig.showQuickThicknesses) {
                    VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                    QuickWidthButtons(toolConfig, onSelect = onSelectThickness)
                }

                if (toolbarConfig.showSavedPresets) {
                    VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))

                    livePresets.forEach { preset ->
                        key(preset.id) {
                            val isDragging = draggingPresetId == preset.id
                            PresetBadge(
                                preset = preset,
                                isActive = isPresetActive(preset),
                                isDragging = isDragging,
                                modifier = Modifier
                                    .zIndex(if (isDragging) 10f else 0f)
                                    .graphicsLayer {
                                        if (isDragging) {
                                            scaleX = 1.18f
                                            scaleY = 1.18f
                                            translationX = dragOffsetPx
                                        }
                                    }
                                    .then(onPresetDragModifier(preset))
                                    .clickable(enabled = draggingPresetId == null) { onApplyPreset(preset) }
                            )
                        }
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
                }

                VerticalDivider(modifier = Modifier.height(26.dp).padding(horizontal = 4.dp))
                CustomizeToolbarButton(onCustomizeToolbar)
                Spacer(Modifier.width(2.dp))
            }
        }
    }

    actionDialogPreset?.let { target ->
        val ordered = presets
        val idx = ordered.indexOfFirst { it.id == target.id }
        val toolLabel = runCatching { ToolType.valueOf(target.toolType).displayName }.getOrDefault(target.label)
        AlertDialog(
            onDismissRequest = { actionDialogPreset = null },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PresetBadge(preset = target, isActive = true)
                    Column {
                        Text(target.label.ifBlank { toolLabel }, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "$toolLabel • ${"%.1f".format(target.strokeWidth)} pt",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Tip: Press, hold, and drag a saved pen directly on the toolbar to reorder it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = idx > 0,
                            onClick = {
                                if (idx > 0) {
                                    val ids = ordered.map { it.id }.toMutableList()
                                    val moved = ids.removeAt(idx)
                                    ids.add(idx - 1, moved)
                                    onReorderPresets(ids)
                                }
                                actionDialogPreset = null
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Earlier")
                        }
                        OutlinedButton(
                            enabled = idx in 0 until ordered.lastIndex,
                            onClick = {
                                if (idx in 0 until ordered.lastIndex) {
                                    val ids = ordered.map { it.id }.toMutableList()
                                    val moved = ids.removeAt(idx)
                                    ids.add(idx + 1, moved)
                                    onReorderPresets(ids)
                                }
                                actionDialogPreset = null
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Later")
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                    OutlinedButton(
                        onClick = { confirmDeletePreset = target },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Remove Saved Pen")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionDialogPreset = null }) { Text("Close") }
            }
        )
    }

    confirmDeletePreset?.let { target ->
        ConfirmDeleteDialog(
            title = "Delete Pen Preset?",
            message = "Remove saved pen \"${target.label}\"?",
            confirmLabel = "Remove",
            onConfirm = {
                onDeletePreset(target.id)
                confirmDeletePreset = null
                actionDialogPreset = null
            },
            onDismiss = { confirmDeletePreset = null }
        )
    }
}

@Composable
private fun CustomizeToolbarButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.Tune,
            contentDescription = "Customize toolbar",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun DragHandle(onDragDelta: (Float, Float) -> Unit) {
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(MaterialTheme.shapes.small)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    latestOnDragDelta(dragAmount.x, dragAmount.y)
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
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val contentTint = tintColor ?: if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) contentTint else contentTint.copy(alpha = 0.35f),
            modifier = Modifier.size(20.dp)
        )
    }
}

private fun contrastingInkColor(bgArgb: Long): Color {
    val c = bgArgb.toInt()
    val r = (c shr 16) and 0xFF
    val g = (c shr 8) and 0xFF
    val b = c and 0xFF
    val luminance = 0.299 * r + 0.587 * g + 0.114 * b
    return if (luminance > 175.0) Color(0xFF0F172A) else Color.White
}

@Composable
internal fun PresetBadge(
    preset: PenPresetEntity,
    isActive: Boolean = false,
    isDragging: Boolean = false,
    modifier: Modifier = Modifier
) {
    val tool = runCatching { ToolType.valueOf(preset.toolType) }.getOrDefault(ToolType.BALLPOINT)
    val bgColor = Color(preset.colorArgb.toInt())
    val innerColor = contrastingInkColor(preset.colorArgb)
    val shape = when (tool) {
        ToolType.FOUNTAIN -> FountainNibShape
        ToolType.FOUNTAIN_SOFT -> FountainSoftDomeShape
        ToolType.BALLPOINT -> CircleShape
        ToolType.BRUSH -> BrushLeafShape
        ToolType.PENCIL -> PencilHexShape
        ToolType.HIGHLIGHTER -> HighlighterChiselShape
        else -> CircleShape
    }
    val borderColor = when {
        isDragging -> MaterialTheme.colorScheme.primary
        isActive -> MaterialTheme.colorScheme.primary
        else -> Color.White.copy(alpha = 0.92f)
    }
    val borderWidth = if (isActive || isDragging) 2.2.dp else 1.5.dp

    Box(
        modifier = modifier
            .size(30.dp)
            .clip(shape)
            .background(bgColor)
            .border(width = borderWidth, color = borderColor, shape = shape),
        contentAlignment = Alignment.Center
    ) {
        when (tool) {
            ToolType.FOUNTAIN -> {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width * 0.5f
                    drawLine(
                        color = innerColor.copy(alpha = 0.92f),
                        start = Offset(cx, size.height * 0.16f),
                        end = Offset(cx, size.height * 0.56f),
                        strokeWidth = 2.2f,
                        cap = StrokeCap.Round
                    )
                    drawCircle(
                        color = innerColor.copy(alpha = 0.92f),
                        radius = size.minDimension * 0.11f,
                        center = Offset(cx, size.height * 0.62f)
                    )
                }
            }
            ToolType.FOUNTAIN_SOFT -> {
                Text(
                    text = "2",
                    color = innerColor.copy(alpha = 0.95f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
            ToolType.BALLPOINT -> {
                val dotSize = when {
                    preset.strokeWidth >= 8f -> 9.dp
                    preset.strokeWidth >= 4.5f -> 6.dp
                    else -> 4.dp
                }
                Box(
                    modifier = Modifier
                        .size(dotSize)
                        .clip(CircleShape)
                        .background(innerColor.copy(alpha = 0.9f))
                )
            }
            ToolType.BRUSH -> {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    drawLine(
                        color = innerColor.copy(alpha = 0.92f),
                        start = Offset(size.width * 0.28f, size.height * 0.72f),
                        end = Offset(size.width * 0.72f, size.height * 0.28f),
                        strokeWidth = 3.2f,
                        cap = StrokeCap.Round
                    )
                }
            }
            ToolType.PENCIL -> {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(innerColor.copy(alpha = 0.85f))
                )
            }
            ToolType.HIGHLIGHTER -> {
                androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                    drawLine(
                        color = innerColor.copy(alpha = 0.9f),
                        start = Offset(size.width * 0.24f, size.height * 0.62f),
                        end = Offset(size.width * 0.76f, size.height * 0.38f),
                        strokeWidth = 4.6f,
                        cap = StrokeCap.Butt
                    )
                }
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(innerColor.copy(alpha = 0.85f))
                )
            }
        }
    }
}

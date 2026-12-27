package com.noteit.app.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.model.ToolbarItem
import com.noteit.app.ui.components.ConfirmDeleteDialog
import kotlinx.coroutines.delay

@Composable
fun ToolbarCustomizationDialog(
    toolbarConfig: ToolbarConfig,
    toolbarDock: ToolbarDockPosition = ToolbarDockPosition.FLOATING,
    title: String = "Customize Toolbar",
    showDockPosition: Boolean = true,
    allowedItems: Set<ToolbarItem>? = null,
    showQuickColorsOption: Boolean = true,
    showQuickThicknessesOption: Boolean = true,
    presets: List<PenPresetEntity> = emptyList(),
    onUpdateConfig: (ToolbarConfig) -> Unit,
    onResetConfig: () -> Unit,
    onUpdateDock: ((ToolbarDockPosition) -> Unit)? = null,
    onReorderPresets: ((List<String>) -> Unit)? = null,
    onDeletePreset: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val orderedItems = toolbarConfig.normalizedItems(allowedItems)
    val hiddenItems = toolbarConfig.effectiveHiddenItems()
    val visibleCount = orderedItems.count { it !in hiddenItems }
    var confirmDeletePreset by remember { mutableStateOf<PenPresetEntity?>(null) }

    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val handleHitWidthPx = with(density) { 44.dp.toPx() }
    val trailingControlsWidthPx = with(density) { 128.dp.toPx() }
    val autoScrollEdgePx = with(density) { 56.dp.toPx() }
    val maxAutoScrollStepPx = with(density) { 18.dp.toPx() }

    var localItems by remember { mutableStateOf(orderedItems) }
    var draggingItem by remember { mutableStateOf<ToolbarItem?>(null) }
    var grabOffsetInRow by remember { mutableFloatStateOf(0f) }
    var fingerYInList by remember { mutableFloatStateOf(0f) }
    val rowBounds = remember { mutableStateMapOf<ToolbarItem, Pair<Float, Float>>() }
    var listCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var viewportCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val latestOrderedItems by rememberUpdatedState(orderedItems)
    val latestToolbarConfig by rememberUpdatedState(toolbarConfig)
    val latestOnUpdateConfig by rememberUpdatedState(onUpdateConfig)

    LaunchedEffect(orderedItems, draggingItem) {
        if (draggingItem == null) {
            localItems = orderedItems
        }
    }

    fun trySwapDraggedItem() {
        val active = draggingItem ?: return
        var swaps = 0
        while (swaps < localItems.size) {
            val activeIdx = localItems.indexOf(active)
            val activeBounds = rowBounds[active] ?: return
            if (activeIdx == -1) return
            val draggedCenterY = (fingerYInList - grabOffsetInRow) + activeBounds.second / 2f

            val nextItem = localItems.getOrNull(activeIdx + 1)
            val nextBounds = nextItem?.let { rowBounds[it] }
            if (nextItem != null && nextBounds != null && draggedCenterY > nextBounds.first + nextBounds.second / 2f) {
                val mutable = localItems.toMutableList()
                mutable[activeIdx] = nextItem
                mutable[activeIdx + 1] = active
                localItems = mutable
                rowBounds[active] = nextBounds.first to activeBounds.second
                rowBounds[nextItem] = activeBounds.first to nextBounds.second
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                swaps++
                continue
            }

            val prevItem = localItems.getOrNull(activeIdx - 1)
            val prevBounds = prevItem?.let { rowBounds[it] }
            if (prevItem != null && prevBounds != null && draggedCenterY < prevBounds.first + prevBounds.second / 2f) {
                val mutable = localItems.toMutableList()
                mutable[activeIdx] = prevItem
                mutable[activeIdx - 1] = active
                localItems = mutable
                rowBounds[active] = prevBounds.first to activeBounds.second
                rowBounds[prevItem] = activeBounds.first to prevBounds.second
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                swaps++
                continue
            }
            break
        }
    }

    LaunchedEffect(draggingItem) {
        if (draggingItem == null) return@LaunchedEffect
        while (draggingItem != null) {
            val vp = viewportCoords
            val list = listCoords
            if (vp != null && list != null && vp.isAttached && list.isAttached) {
                val vpHeight = vp.size.height.toFloat()
                val fingerYInViewport = vp.localPositionOf(list, Offset.Zero).y + fingerYInList
                val delta = when {
                    fingerYInViewport > vpHeight - autoScrollEdgePx && scrollState.canScrollForward -> {
                        val intensity = ((fingerYInViewport - (vpHeight - autoScrollEdgePx)) / autoScrollEdgePx)
                            .coerceIn(0f, 1f)
                        maxAutoScrollStepPx * intensity
                    }
                    fingerYInViewport < autoScrollEdgePx && scrollState.canScrollBackward -> {
                        val intensity = ((autoScrollEdgePx - fingerYInViewport) / autoScrollEdgePx)
                            .coerceIn(0f, 1f)
                        -maxAutoScrollStepPx * intensity
                    }
                    else -> 0f
                }
                if (delta != 0f) {
                    val consumed = scrollState.scrollBy(delta)
                    if (consumed != 0f) {
                        fingerYInList += consumed
                        trySwapDraggedItem()
                    }
                }
            }
            delay(16L)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Box(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .onGloballyPositioned { viewportCoords = it }
            ) {
                Column(
                    modifier = Modifier.verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                // 1. Dock Position
                if (showDockPosition && onUpdateDock != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Toolbar Position",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            ToolbarDockPosition.entries.forEach { dock ->
                                FilterChip(
                                    selected = toolbarDock == dock,
                                    onClick = { onUpdateDock(dock) },
                                    label = { Text(dock.displayName) }
                                )
                            }
                        }
                    }

                    HorizontalDivider()
                }

                // 2. Toolbar Sections
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Toolbar Sections",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    ToggleRow(
                        title = "Color palette",
                        checked = toolbarConfig.showColorPalette,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showColorPalette = it)) }
                    )
                    ToggleRow(
                        title = "Align handwriting",
                        checked = toolbarConfig.showHandwritingAlignment,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showHandwritingAlignment = it)) }
                    )
                    if (showQuickColorsOption) {
                        ToggleRow(
                            title = "Quick colors",
                            checked = toolbarConfig.showQuickColors,
                            onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showQuickColors = it)) }
                        )
                    }
                    if (showQuickThicknessesOption) {
                        ToggleRow(
                            title = "Quick thicknesses",
                            checked = toolbarConfig.showQuickThicknesses,
                            onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showQuickThicknesses = it)) }
                        )
                    }
                    ToggleRow(
                        title = "Saved pen presets",
                        checked = toolbarConfig.showSavedPresets,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showSavedPresets = it)) }
                    )
                }

                HorizontalDivider()

                // 3. Tools & Actions Show/Hide & Reorder
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Tools & Actions (Show / Hide & Reorder)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Drag the handle or press and hold a tool to reorder.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { listCoords = it }
                            .pointerInput(allowedItems) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val hitEntry = rowBounds.entries.firstOrNull { (item, bounds) ->
                                        item in localItems &&
                                            down.position.y >= bounds.first &&
                                            down.position.y <= bounds.first + bounds.second
                                    } ?: return@awaitEachGesture
                                    val hitItem = hitEntry.key
                                    val (rowTop, rowHeight) = hitEntry.value

                                    val startChange = when {
                                        down.position.x <= handleHitWidthPx -> {
                                            awaitTouchSlopOrCancellation(down.id) { change, _ ->
                                                change.consume()
                                            }
                                        }
                                        down.position.x < (size.width - trailingControlsWidthPx)
                                            .coerceAtLeast(handleHitWidthPx) -> {
                                            awaitLongPressOrCancellation(down.id)
                                        }
                                        else -> null
                                    } ?: return@awaitEachGesture

                                    draggingItem = hitItem
                                    grabOffsetInRow = (down.position.y - rowTop).coerceIn(0f, rowHeight)
                                    fingerYInList = startChange.position.y
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    trySwapDraggedItem()

                                    var finishedNormally = false
                                    try {
                                        finishedNormally = drag(startChange.id) { change ->
                                            change.consume()
                                            fingerYInList = change.position.y
                                            trySwapDraggedItem()
                                        }
                                    } finally {
                                        val finalOrder = localItems
                                        draggingItem = null
                                        if (finishedNormally && finalOrder != latestOrderedItems) {
                                            latestOnUpdateConfig(
                                                latestToolbarConfig.reorderItems(finalOrder, allowedItems)
                                            )
                                        } else {
                                            localItems = latestOrderedItems
                                        }
                                    }
                                }
                            }
                    ) {
                        localItems.forEachIndexed { index, item ->
                            key(item) {
                                val isVisible = item !in hiddenItems
                                val isLastVisible = isVisible && visibleCount <= 1
                                val isDragging = draggingItem == item
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(if (isDragging) 10f else 0f)
                                        .onGloballyPositioned { coords ->
                                            val list = listCoords
                                            if (list != null && list.isAttached && coords.isAttached) {
                                                val top = list.localPositionOf(coords, Offset.Zero).y
                                                rowBounds[item] = top to coords.size.height.toFloat()
                                            }
                                        }
                                ) {
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = if (isDragging) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isVisible) 0.65f else 0.30f)
                                        },
                                        shadowElevation = if (isDragging) 8.dp else 0.dp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer {
                                                if (isDragging) {
                                                    val bounds = rowBounds[item]
                                                    if (bounds != null) {
                                                        val maxTop = localItems.mapNotNull { rowBounds[it]?.first }
                                                            .maxOrNull() ?: bounds.first
                                                        val desiredTop = (fingerYInList - grabOffsetInRow)
                                                            .coerceIn(0f, maxTop)
                                                        translationY = desiredTop - bounds.first
                                                    }
                                                    scaleX = 1.02f
                                                    scaleY = 1.02f
                                                } else {
                                                    translationY = 0f
                                                    scaleX = 1f
                                                    scaleY = 1f
                                                }
                                            }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DragIndicator,
                                                contentDescription = "Drag to reorder",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                imageVector = toolbarItemIconFor(item),
                                                contentDescription = null,
                                                tint = if (isVisible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                item.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                enabled = index > 0,
                                                onClick = { onUpdateConfig(toolbarConfig.moveItem(item, -1, allowedItems)) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                                            }
                                            IconButton(
                                                enabled = index < localItems.lastIndex,
                                                onClick = { onUpdateConfig(toolbarConfig.moveItem(item, +1, allowedItems)) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            Switch(
                                                checked = isVisible,
                                                enabled = !isLastVisible,
                                                onCheckedChange = { checked ->
                                                    onUpdateConfig(toolbarConfig.setItemVisible(item, checked, allowedItems))
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Saved Pen Presets (editor mode)
                if (presets.isNotEmpty() && onReorderPresets != null && onDeletePreset != null) {
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Saved Pen Presets",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Drag directly on the toolbar after a long press, or reorder below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        presets.forEachIndexed { index, preset ->
                            val toolName = runCatching { ToolType.valueOf(preset.toolType).displayName }
                                .getOrDefault(preset.label)
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    PresetBadge(preset = preset)
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            preset.label.ifBlank { toolName },
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "$toolName • ${"%.1f".format(preset.strokeWidth)} pt",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        enabled = index > 0,
                                        onClick = {
                                            val ids = presets.map { it.id }.toMutableList()
                                            val moved = ids.removeAt(index)
                                            ids.add(index - 1, moved)
                                            onReorderPresets(ids)
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        enabled = index < presets.lastIndex,
                                        onClick = {
                                            val ids = presets.map { it.id }.toMutableList()
                                            val moved = ids.removeAt(index)
                                            ids.add(index + 1, moved)
                                            onReorderPresets(ids)
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { confirmDeletePreset = preset },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "Remove preset",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        },
        dismissButton = {
            TextButton(onClick = onResetConfig) {
                Text("Reset")
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        }
    )

    confirmDeletePreset?.let { preset ->
        ConfirmDeleteDialog(
            title = "Delete Pen Preset?",
            message = "Remove saved pen \"${preset.label}\"?",
            confirmLabel = "Remove",
            onConfirm = {
                onDeletePreset?.invoke(preset.id)
                confirmDeletePreset = null
            },
            onDismiss = { confirmDeletePreset = null }
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

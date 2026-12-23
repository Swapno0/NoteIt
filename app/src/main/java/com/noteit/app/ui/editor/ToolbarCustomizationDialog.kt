package com.noteit.app.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.ui.components.ConfirmDeleteDialog

@Composable
fun ToolbarCustomizationDialog(
    toolbarConfig: ToolbarConfig,
    toolbarDock: ToolbarDockPosition,
    presets: List<PenPresetEntity> = emptyList(),
    onUpdateConfig: (ToolbarConfig) -> Unit,
    onResetConfig: () -> Unit,
    onUpdateDock: (ToolbarDockPosition) -> Unit,
    onReorderPresets: ((List<String>) -> Unit)? = null,
    onDeletePreset: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val orderedTools = toolbarConfig.normalizedOrder()
    val visibleCount = orderedTools.count { it !in toolbarConfig.hiddenTools }
    var confirmDeletePreset by remember { mutableStateOf<PenPresetEntity?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Customize Toolbar") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Dock Position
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
                    ToggleRow(
                        title = "Quick colors",
                        checked = toolbarConfig.showQuickColors,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showQuickColors = it)) }
                    )
                    ToggleRow(
                        title = "Quick thicknesses",
                        checked = toolbarConfig.showQuickThicknesses,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showQuickThicknesses = it)) }
                    )
                    ToggleRow(
                        title = "Saved pen presets",
                        checked = toolbarConfig.showSavedPresets,
                        onCheckedChange = { onUpdateConfig(toolbarConfig.copy(showSavedPresets = it)) }
                    )
                }

                HorizontalDivider()

                // 3. Tools Show/Hide & Reorder
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Tools (Show / Hide & Reorder)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    orderedTools.forEachIndexed { index, tool ->
                        val isVisible = tool !in toolbarConfig.hiddenTools
                        val isLastVisible = isVisible && visibleCount <= 1
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isVisible) 0.65f else 0.30f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = toolIconFor(tool),
                                    contentDescription = null,
                                    tint = if (isVisible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tool.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    enabled = index > 0,
                                    onClick = { onUpdateConfig(toolbarConfig.moveTool(tool, -1)) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    enabled = index < orderedTools.lastIndex,
                                    onClick = { onUpdateConfig(toolbarConfig.moveTool(tool, +1)) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(4.dp))
                                Switch(
                                    checked = isVisible,
                                    enabled = !isLastVisible,
                                    onCheckedChange = { checked ->
                                        onUpdateConfig(toolbarConfig.setToolVisible(tool, checked))
                                    }
                                )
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

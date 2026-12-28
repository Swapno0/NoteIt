package com.noteit.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.EraserMode
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.ShapeType
import com.noteit.app.model.ToolType
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolSettingsPopover(
    modifier: Modifier = Modifier,
    tool: ToolType,
    config: CanvasToolConfig,
    onDismiss: () -> Unit,
    onSelectTool: ((ToolType) -> Unit)? = null,
    onOpenPalette: () -> Unit,
    onSetColor: (Long) -> Unit,
    onSetWidth: (Float) -> Unit,
    onSetStylePen: (ToolType) -> Unit,
    onSetOpacity: (Float) -> Unit,
    onSetPressure: (Float) -> Unit,
    onSetSmoothing: (Float) -> Unit,
    onSetAutoSnap: (Boolean) -> Unit,
    onSetEraserMode: (EraserMode) -> Unit,
    onSetHighlighterOnly: (Boolean) -> Unit,
    onClearPage: () -> Unit,
    onSetShapeType: (ShapeType) -> Unit,
    onSetShapeFill: (Boolean) -> Unit,
    onSetShapeDashed: (Boolean) -> Unit
) {
    Surface(
        modifier = modifier.width(300.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 12.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${tool.displayName} Settings",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (tool.isDrawingTool || tool == ToolType.CHANGE_STYLE || tool == ToolType.SHAPE) {
                    InkPaletteButton(config.colorArgb, onOpenPalette)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(18.dp))
                }
            }

            when {
                tool.isInkPen || tool == ToolType.CHANGE_STYLE -> {
                    val changingStyle = tool == ToolType.CHANGE_STYLE
                    if (changingStyle) {
                        Text("Brush over handwriting to restyle entire strokes.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    val choosePen = if (changingStyle) onSetStylePen else onSelectTool
                    if (choosePen != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(ToolType.FOUNTAIN, ToolType.FOUNTAIN_SOFT, ToolType.BALLPOINT, ToolType.BRUSH, ToolType.PENCIL).forEach { pen ->
                                FilterChip(
                                    selected = (if (changingStyle) config.stylePen else config.toolType) == pen,
                                    onClick = { choosePen(pen) },
                                    label = { Text(pen.displayName) }
                                )
                            }
                        }
                    }

                    LabeledSlider(
                        label = "Thickness",
                        valueText = "${"%.1f".format(config.strokeWidth)} pt",
                        value = config.strokeWidth,
                        range = 1.5f..22f,
                        onValueChange = onSetWidth
                    )
                    LabeledSlider(
                        label = "Opacity",
                        valueText = "${(config.opacity * 100).toInt()}%",
                        value = config.opacity,
                        range = 0.2f..1f,
                        onValueChange = onSetOpacity
                    )
                    if (!changingStyle) {
                        LabeledSlider(
                            label = "Pressure Sensitivity",
                            valueText = "${(config.pressureSensitivity * 100).toInt()}%",
                            value = config.pressureSensitivity,
                            range = 0f..1f,
                            onValueChange = onSetPressure
                        )
                        LabeledSlider(
                            label = "Stroke Smoothing",
                            valueText = "${(config.smoothing * 100).toInt()}%",
                            value = config.smoothing,
                            range = 0f..0.9f,
                            onValueChange = onSetSmoothing
                        )

                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Hold to snap shapes", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            Switch(checked = config.autoShapeSnapEnabled, onCheckedChange = onSetAutoSnap)
                        }
                    }

                    ColorGrid(InkColorPalette.fullColors, config.colorArgb, onSetColor)
                }

                tool == ToolType.HIGHLIGHTER -> {
                    LabeledSlider(
                        label = "Marker Width",
                        valueText = "${config.strokeWidth.toInt()} pt",
                        value = config.strokeWidth,
                        range = 12f..60f,
                        onValueChange = onSetWidth
                    )
                    LabeledSlider(
                        label = "Opacity",
                        valueText = "${(config.opacity * 100).toInt()}%",
                        value = config.opacity,
                        range = 0.15f..0.7f,
                        onValueChange = onSetOpacity
                    )
                    ColorGrid(InkColorPalette.highlighterColors + InkColorPalette.fullColors.take(8), config.colorArgb, onSetColor)
                }

                tool == ToolType.ERASER -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EraserMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.eraserMode == mode,
                                onClick = { onSetEraserMode(mode) },
                                label = { Text(mode.displayName) }
                            )
                        }
                    }
                    LabeledSlider(
                        label = "Eraser width",
                        valueText = "${config.toolWidth.roundToInt()} pt",
                        value = config.toolWidth,
                        range = eraserWidthRange,
                        onValueChange = { onSetWidth(it.roundToInt().toFloat()) }
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Erase highlighter only", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        Switch(checked = config.eraseHighlighterOnly, onCheckedChange = onSetHighlighterOnly)
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = { onClearPage(); onDismiss() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear Current Page")
                    }
                }

                tool == ToolType.SHAPE -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ShapeType.entries.forEach { st ->
                            FilterChip(
                                selected = config.shapeType == st,
                                onClick = { onSetShapeType(st) },
                                label = { Text(st.displayName) }
                            )
                        }
                    }
                    LabeledSlider(
                        label = "Stroke Width",
                        valueText = "${"%.1f".format(config.strokeWidth)} pt",
                        value = config.strokeWidth,
                        range = 1.5f..16f,
                        onValueChange = onSetWidth
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Fill inside", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        Switch(checked = config.shapeFillEnabled, onCheckedChange = onSetShapeFill)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Dashed outline", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        Switch(checked = config.shapeDashed, onCheckedChange = onSetShapeDashed)
                    }
                    ColorGrid(InkColorPalette.fullColors, config.colorArgb, onSetColor)
                }

                else -> {
                    Text(
                        "Tap or drag directly on the page to use ${tool.displayName}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorGrid(
    colors: List<Long>,
    selectedArgb: Long,
    onSelect: (Long) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        InkSwatches(colors, selectedArgb, 26.dp, onSelect)
    }
}

@Composable
internal fun QuickWidthButtons(
    config: CanvasToolConfig,
    compact: Boolean = false,
    onSelect: (Float) -> Unit
) {
    quickWidths(config.toolType).forEachIndexed { index, width ->
        val selected = abs(config.toolWidth - width) < 1.2f
        val dotSize = if (compact) (5 + index * 3).dp else (6 + index * 4).dp
        Box(
            modifier = Modifier
                .size(if (compact) 24.dp else 28.dp)
                .clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                .semantics { contentDescription = "${config.toolType.displayName} width $width pt" }
                .clickable { onSelect(width) },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            )
        }
    }
}

@Composable
internal fun InkSwatches(
    colors: List<Long>,
    selectedArgb: Long,
    diameter: Dp,
    onSelect: (Long) -> Unit
) {
    colors.forEach { argb ->
        val selected = argb == selectedArgb
        Box(
            modifier = Modifier
                .size(diameter)
                .clip(CircleShape)
                .background(Color(argb.toInt()))
                .border(
                    width = if (selected) 2.5.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape
                )
                .semantics { contentDescription = "Ink color #${InkColorPalette.hex(argb)}" }
                .clickable { onSelect(argb) }
        )
    }
}

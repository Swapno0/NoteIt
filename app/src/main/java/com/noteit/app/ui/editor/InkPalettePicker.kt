package com.noteit.app.ui.editor

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.noteit.app.model.InkColorPalette
import com.noteit.app.ui.components.ConfirmDeleteDialog
import kotlin.math.roundToInt

private val rainbow = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)

@Composable
internal fun InkPaletteButton(color: Long, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = "Color palette" },
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(26.dp).background(Brush.sweepGradient(rainbow), CircleShape))
        Box(Modifier.size(18.dp).background(Color(color.toInt()), CircleShape).border(2.dp, Color.White, CircleShape))
    }
}

// Keep HSV coordinates when dragging through black or gray, where RGB loses the hue.
private class PaletteInput(initial: Long) {
    var hue by mutableFloatStateOf(0f)
    var saturation by mutableFloatStateOf(0f)
    var value by mutableFloatStateOf(0f)
    var hex by mutableStateOf("")
    var color by mutableStateOf(initial)
        private set

    init { select(initial) }

    fun select(argb: Long) {
        color = argb
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(argb.toInt(), hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        hex = InkColorPalette.hex(argb)
    }

    fun updateFromSpectrum() {
        val hsv = floatArrayOf(hue % 360f, saturation, value)
        color = android.graphics.Color.HSVToColor(hsv).toLong() and 0xFFFFFFFF
        hex = InkColorPalette.hex(color)
    }
}

/** Lives over one editor pane, so picking a pixel never sends a stroke to the canvas. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InkPalettePicker(
    initialColor: Long,
    savedColors: List<Long>,
    onSetSaved: (Long, Boolean) -> Unit,
    onApply: (Long) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Ink color",
    allowPageSampling: Boolean = true
) {
    val first = remember { PaletteInput(initialColor) }
    val second = remember { PaletteInput(0xFFFFFFFF) }
    var mixing by remember { mutableStateOf(false) }
    var editSecond by remember { mutableStateOf(false) }
    var overlap by remember { mutableFloatStateOf(50f) }
    var sampling by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Long?>(null) }
    val input = if (editSecond) second else first
    val result = if (mixing) InkColorPalette.mix(first.color, second.color, overlap.roundToInt()) else first.color
    val valid = first.hex.length == 6 && (!mixing || second.hex.length == 6)

    if (sampling) {
        PageEyedropper(
            onPicked = { input.select(it); sampling = false },
            onCancel = { sampling = false }
        )
        return
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.widthIn(max = 400.dp).padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    FilterChip(
                        selected = mixing,
                        onClick = {
                            input.hex = InkColorPalette.hex(input.color)
                            mixing = !mixing
                            editSecond = mixing
                        },
                        label = { Text("Mix colors") },
                        leadingIcon = if (mixing) {
                            { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                        } else null
                    )
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (mixing) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !editSecond,
                                onClick = { second.hex = InkColorPalette.hex(second.color); editSecond = false },
                                leadingIcon = { ColorDot(first.color) },
                                label = { Text("Color 1") }
                            )
                            FilterChip(
                                selected = editSecond,
                                onClick = { first.hex = InkColorPalette.hex(first.color); editSecond = true },
                                leadingIcon = { ColorDot(second.color) },
                                label = { Text("Color 2") }
                            )
                        }
                    }
                    ColorSpectrum(input)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = input.hex,
                            onValueChange = { text ->
                                val rgb = text.trim().removePrefix("#")
                                if (rgb.length <= 6 && rgb.all { it in "0123456789abcdefABCDEF" }) {
                                    input.hex = rgb
                                    InkColorPalette.parseHex(rgb)?.let(input::select)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Hex") },
                            prefix = { Text("#") },
                            isError = input.hex.length != 6
                        )
                        if (allowPageSampling) TextButton(onClick = { sampling = true }) {
                            Icon(Icons.Default.Colorize, null, Modifier.size(18.dp))
                            Text(" Pick color")
                        }
                    }
                    if (mixing) {
                        Text("Color 2 overlap · ${overlap.roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ColorDot(first.color)
                            Slider(
                                value = overlap,
                                onValueChange = { overlap = it },
                                valueRange = 0f..100f,
                                modifier = Modifier.weight(1f).semantics { contentDescription = "Color 2 overlap" }
                            )
                            ColorDot(second.color)
                        }
                    }
                    if (savedColors.isNotEmpty()) {
                        Text("Saved colors", style = MaterialTheme.typography.labelLarge)
                        ColorGrid(savedColors, input.color, input::select)
                    }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(result)
                        Text("  #${InkColorPalette.hex(result)}", style = MaterialTheme.typography.labelLarge)
                        val saved = result in savedColors
                        TextButton(
                            enabled = valid,
                            onClick = { if (saved) removing = result else onSetSaved(result, true) }
                        ) {
                            Icon(
                                if (saved) Icons.Default.Star else Icons.Outlined.StarOutline,
                                contentDescription = if (saved) "Remove saved color" else null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(if (saved) " Saved" else " Save")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                        Button(enabled = valid, onClick = { onApply(result); onDismiss() }) { Text("Apply") }
                    }
                }
            }
        }
    }

    removing?.let { color ->
        ConfirmDeleteDialog(
            title = "Remove saved color?",
            message = "Remove #${InkColorPalette.hex(color)} from the palette in all notebooks?",
            confirmLabel = "Remove",
            onConfirm = { onSetSaved(color, false); removing = null },
            onDismiss = { removing = null }
        )
    }
}

@Composable
private fun ColorDot(color: Long) {
    Box(
        Modifier.size(22.dp).background(Color(color.toInt()), CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
    )
}

@Composable
private fun ColorSpectrum(input: PaletteInput) {
    val hue = Color.hsv(input.hue, 1f, 1f)
    SpectrumField(
        label = "Saturation and brightness",
        x = input.saturation, y = 1f - input.value,
        gradient = Brush.horizontalGradient(listOf(Color.White, hue)),
        onChange = { x, y ->
            input.saturation = x
            input.value = 1f - y
            input.updateFromSpectrum()
        }
    )
    SpectrumField(
        label = "Hue", x = input.hue / 360f, y = 0.5f,
        gradient = Brush.horizontalGradient(rainbow),
        hueStrip = true,
        onChange = { x, _ ->
            input.hue = x * 360f
            input.updateFromSpectrum()
        }
    )
}

@Composable
private fun SpectrumField(
    label: String,
    x: Float,
    y: Float,
    gradient: Brush,
    hueStrip: Boolean = false,
    onChange: (Float, Float) -> Unit
) {
    val change by rememberUpdatedState(onChange)
    val shade = remember { Brush.verticalGradient(listOf(Color.Transparent, Color.Black)) }
    Canvas(
        Modifier.fillMaxWidth().height(if (hueStrip) 30.dp else 156.dp)
            .semantics { contentDescription = label }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var point = down
                    while (true) {
                        point.consume()
                        change(
                            (point.position.x / size.width).coerceIn(0f, 1f),
                            (point.position.y / size.height).coerceIn(0f, 1f)
                        )
                        if (!point.pressed) break
                        point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    }
                }
            }
    ) {
        val corners = CornerRadius(8.dp.toPx())
        drawRoundRect(gradient, cornerRadius = corners)
        if (!hueStrip) drawRoundRect(shade, cornerRadius = corners)
        val center = Offset(size.width * x, size.height * y)
        drawCircle(Color.Black, 9.dp.toPx(), center, style = Stroke(4.dp.toPx()))
        drawCircle(Color.White, 9.dp.toPx(), center, style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun PageEyedropper(onPicked: (Long) -> Unit, onCancel: () -> Unit) {
    val window = LocalActivity.current?.window
    val latestOnPicked by rememberUpdatedState(onPicked)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            .pointerInput(window) {
                detectTapGestures { position ->
                    if (!busy) {
                        busy = true
                        samplePagePixel(window, origin + position) { color ->
                            busy = false
                            if (color == null) error = true else latestOnPicked(color)
                        }
                    }
                }
            }
    ) {
        Surface(
            modifier = Modifier.align(Alignment.CenterEnd).padding(8.dp),
            shape = MaterialTheme.shapes.large,
            shadowElevation = 4.dp
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Text(if (error) "Try another spot" else "Tap a color", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

// Read only the tapped pixel from the visible page, including transformed PDFs, images and ink.
private fun samplePagePixel(window: Window?, point: Offset, onResult: (Long?) -> Unit) {
    if (window == null) return onResult(null)
    val x = point.x.toInt()
    val y = point.y.toInt()
    val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    try {
        PixelCopy.request(window, Rect(x, y, x + 1, y + 1), pixel, { status ->
            val color = if (status == PixelCopy.SUCCESS) pixel.getPixel(0, 0).toLong() and 0xFFFFFFFF else null
            pixel.recycle()
            onResult(color)
        }, Handler(Looper.getMainLooper()))
    } catch (_: IllegalArgumentException) {
        pixel.recycle()
        onResult(null)
    }
}

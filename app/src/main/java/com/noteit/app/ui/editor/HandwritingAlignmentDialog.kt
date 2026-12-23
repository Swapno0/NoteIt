package com.noteit.app.ui.editor

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.noteit.app.data.local.PageEntity
import com.noteit.app.ink.AlignmentOptions
import com.noteit.app.ink.AlignmentPlan
import com.noteit.app.ink.HandwritingAlignment
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.PaperRuling
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.ui.components.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

internal class AlignmentRequest(
    val page: PageEntity, val source: PageContent, val version: Long, val ids: Set<String>?
) {
    val ruling = PaperRuling.forPage(page.template, page.pdfPageIndex != null)

    fun matches(current: PageEntity?, content: PageContent, revision: Long): Boolean =
        current?.id == page.id && version == revision && content === source &&
            current.template == page.template && current.pdfPageIndex == page.pdfPageIndex &&
            current.widthPt == page.widthPt && current.heightPt == page.heightPt

    fun hasRoom(): Boolean {
        val runtime = Runtime.getRuntime()
        val remaining = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        return HandwritingAlignment.fitsBudget(source, ids, remaining)
    }
}

@Composable
internal fun AlignInkButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(Icons.AutoMirrored.Filled.FormatAlignLeft, "Align handwriting", modifier = Modifier.size(18.dp))
    }
}

// Reduced centerlines for the preview only. The original points are transformed once, on Apply.
private class PreviewInk(val stroke: InkStroke) {
    val path = Path().apply {
        val points = stroke.points
        val first = points.first()
        moveTo(first.x, first.y)
        val step = (points.size / 96).coerceAtLeast(1)
        for (i in 1 until points.lastIndex step step) lineTo(points[i].x, points[i].y)
        lineTo(points.last().x, points.last().y)
    }
}

private class InkPreview(request: AlignmentRequest) {
    val strokes = request.source.strokes.filter {
        it.toolType.isInkPen && (request.ids == null || it.id in request.ids) &&
            it.points.isNotEmpty() && it.points.all { p -> p.x.isFinite() && p.y.isFinite() }
    }.map(::PreviewInk)
    val bounds = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE).apply {
        for (item in strokes) for (p in item.stroke.points) {
            left = minOf(left, p.x)
            right = maxOf(right, p.x)
            top = minOf(top, p.y)
            bottom = maxOf(bottom, p.y)
        }
        if (strokes.isEmpty()) set(0f, 0f, request.page.widthPt, request.page.heightPt)
        inset(-32f, -48f)
    }
}

@Composable
private fun InkPreviewCanvas(request: AlignmentRequest, preview: InkPreview, plan: AlignmentPlan?) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    } }
    Canvas(Modifier.fillMaxWidth().height(168.dp).clip(MaterialTheme.shapes.medium)
        .background(parseHexColor(request.page.paperColorHex, Color.White))
        .semantics { contentDescription = "Handwriting preview" }) {
        val canvas = drawContext.canvas.nativeCanvas
        val b = preview.bounds
        val scale = min(size.width / b.width(), size.height / b.height())
        canvas.save()
        canvas.translate(size.width / 2, size.height / 2)
        canvas.scale(scale, scale)
        canvas.translate(-b.centerX(), -b.centerY())
        request.ruling?.let { ruling ->
            paint.color = 0x65768498
            paint.strokeWidth = 1f / scale
            var y = ruling.first
            while (y < request.page.heightPt && y <= request.page.heightPt - ruling.bottom) {
                canvas.drawLine(0f, y, request.page.widthPt, y, paint)
                y += ruling.step
            }
        }
        for (item in preview.strokes) {
            val stroke = item.stroke
            val t = plan?.transforms?.get(stroke.id)
            if (t != null) {
                canvas.save()
                canvas.translate(t.tx, t.ty)
                canvas.rotate(Math.toDegrees(t.angle.toDouble()).toFloat())
            }
            paint.color = stroke.colorArgb.toInt()
            paint.alpha = (stroke.opacity * 255).roundToInt().coerceIn(0, 255)
            paint.strokeWidth = stroke.strokeWidth.coerceAtLeast(1f / scale)
            if (stroke.points.size == 1) canvas.drawPoint(stroke.points[0].x, stroke.points[0].y, paint)
            else canvas.drawPath(item.path, paint)
            if (t != null) canvas.restore()
        }
        canvas.restore()
    }
}

private const val MEMORY_MESSAGE = "This page needs more memory. Close other notebooks or try a smaller selection."

@Composable
internal fun HandwritingAlignmentDialog(
    request: AlignmentRequest,
    onDismiss: () -> Unit,
    onApply: (PageContent) -> Boolean
) {
    val scope = rememberCoroutineScope()
    val commit by rememberUpdatedState(onApply)
    var options by remember { mutableStateOf(AlignmentOptions()) }
    var preview by remember { mutableStateOf<InkPreview?>(null) }
    var plan by remember { mutableStateOf<AlignmentPlan?>(null) }
    var plannedOptions by remember { mutableStateOf<AlignmentOptions?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var original by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }

    LaunchedEffect(request) {
        try {
            preview = withContext(Dispatchers.Default) {
                if (request.hasRoom()) InkPreview(request) else null
            }
            if (preview == null) error = MEMORY_MESSAGE
        } catch (_: OutOfMemoryError) {
            error = MEMORY_MESSAGE
        }
    }
    LaunchedEffect(preview, options) {
        if (preview == null || error != null) return@LaunchedEffect
        val current = options
        if (plan != null) delay(60)
        try {
            plan = withContext(Dispatchers.Default) {
                HandwritingAlignment.plan(request.source, request.ids, request.page.widthPt,
                    request.page.heightPt, request.ruling, current)
            }
            plannedOptions = current
        } catch (_: OutOfMemoryError) {
            error = MEMORY_MESSAGE
        }
    }
    val ready = plannedOptions == options && !plan?.transforms.isNullOrEmpty() && error == null
    Dialog(onDismissRequest = { if (!applying) onDismiss() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.widthIn(max = 460.dp).padding(18.dp)) {
                Text("Align handwriting", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (request.ids == null) "Page ${request.page.pageIndex + 1}" else "Lasso selection",
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { original = !original }, enabled = !applying && plan != null) {
                            Text(if (original) "Show changes" else "Show original")
                        }
                    }
                    preview?.let { InkPreviewCanvas(request, it, if (original) null else plan) }
                    if (error == null && (applying || plannedOptions != options)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    val message = when {
                        error != null -> error!!
                        applying -> "Applying changes…"
                        plan == null -> "Finding handwriting…"
                        plan?.lines == 0 -> "No clear lines found. Try selecting several letters together."
                        original -> "Showing original ink"
                        !ready -> "No changes to apply"
                        else -> "Ink preview · ${plan?.transforms?.size} strokes adjusted"
                    }
                    Text(message, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (error == null) {
                        Text("Strength  ${(options.strength * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                        Slider(value = options.strength, enabled = !applying, onValueChange = {
                            options = options.copy(strength = it)
                            original = false
                        }, modifier = Modifier.semantics { contentDescription = "Alignment strength" })
                        AlignmentToggle("Straighten lines", options.straighten, !applying) {
                            options = options.copy(straighten = it); original = false
                        }
                        AlignmentToggle("Align letters", options.alignLetters, !applying) {
                            options = options.copy(alignLetters = it); original = false
                        }
                        AlignmentToggle("Even word spacing", options.wordSpacing, !applying) {
                            options = options.copy(wordSpacing = it); original = false
                        }
                        AlignmentToggle("Even line spacing", options.lineSpacing, !applying) {
                            options = options.copy(lineSpacing = it); original = false
                        }
                        if (request.ruling != null) {
                            AlignmentToggle("Snap to paper lines", options.snap, !applying) {
                                options = options.copy(snap = it); original = false
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, enabled = !applying) { Text("Cancel") }
                    Button(enabled = ready && !applying && !original, onClick = {
                        val finalPlan = plan ?: return@Button
                        applying = true
                        scope.launch {
                            val aligned = try {
                                withContext(Dispatchers.Default) {
                                    if (!request.hasRoom()) return@withContext null
                                    val changed = finalPlan.apply(request.source)
                                    // Build the changed stroke meshes away from the first frame after Apply.
                                    val dark = request.page.pdfPageIndex == null &&
                                        PaperColorPalette.isDarkPaper(request.page.paperColorHex)
                                    for (stroke in changed.strokes) {
                                        if (stroke.id in finalPlan.transforms) {
                                            InkStrokeBridge.getOrCreateNativeStroke(stroke, dark)
                                        }
                                    }
                                    changed
                                }
                            } catch (_: OutOfMemoryError) { null }
                            when {
                                aligned == null -> error = MEMORY_MESSAGE
                                !commit(aligned) -> error = "The page changed. Close this preview and try again."
                                else -> onDismiss()
                            }
                            applying = false
                        }
                    }) { Text("Apply") }
                }
            }
        }
    }
}

@Composable
private fun AlignmentToggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

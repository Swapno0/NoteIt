package com.noteit.app.ui.editor

import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.input.pointer.pointerInput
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
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.PaperRuling
import com.noteit.app.ink.WordGap
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.ToolType
import com.noteit.app.ui.components.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

internal class AlignmentRequest(
    val page: PageEntity, val source: PageContent, val version: Long, val ids: Set<String>
) {
    init { require(ids.isNotEmpty()) }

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

/** Transient per-pane tool. The actual pen and its settings stay untouched. */
internal class AlignmentPicker {
    var selecting by mutableStateOf(false)
        private set
    var path by mutableStateOf<List<Pair<Float, Float>>?>(null)
        private set
    var missed by mutableStateOf(false)
        private set
    var request by mutableStateOf<AlignmentRequest?>(null)
        private set

    fun cancel() {
        selecting = false
        path = null
        missed = false
        request = null
    }

    fun start(page: PageEntity, content: PageContent, version: Long, ids: Set<String>) {
        if (selecting) return cancel()
        if (ids.isNotEmpty() && content.strokes.any { it.id in ids && it.toolType.isInkPen }) {
            request = AlignmentRequest(page, content, version, ids)
        } else {
            selecting = true
        }
    }

    fun reselect() {
        cancel()
        selecting = true
    }

    fun capture(points: List<Pair<Float, Float>>) {
        if (selecting) path = points
    }

    fun finish(page: PageEntity, content: PageContent, version: Long, ids: Set<String>) {
        path = null
        if (ids.isEmpty()) {
            missed = true
        } else {
            selecting = false
            missed = false
            request = AlignmentRequest(page, content, version, ids)
        }
    }

    fun tool(config: CanvasToolConfig) =
        if (selecting) config.copy(toolType = ToolType.LASSO) else config
}

@Composable
internal fun AlignmentLassoHint(
    picker: AlignmentPicker, page: PageEntity, content: PageContent, version: Long, modifier: Modifier
) {
    BackHandler { picker.cancel() }
    val path = picker.path
    LaunchedEffect(picker, path, version) {
        if (path == null) return@LaunchedEffect
        val ids = withContext(Dispatchers.Default) { HandwritingAlignment.enclosedIds(content, path) }
        if (picker.path === path) picker.finish(page, content, version, ids)
    }
    Surface(modifier.padding(12.dp), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer, shadowElevation = 4.dp) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                path != null -> "Finding handwriting…"
                picker.missed -> "No ink inside. Circle complete letters or words."
                else -> "Circle the handwriting to align"
            }, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = picker::cancel) { Text("Cancel") }
        }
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
        it.toolType.isInkPen && it.id in request.ids &&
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
private fun InkPreviewCanvas(
    request: AlignmentRequest, preview: InkPreview, plan: AlignmentPlan?, onGapTap: ((WordGap) -> Unit)?
) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    } }
    val b = preview.bounds
    val tap by rememberUpdatedState(onGapTap)
    val gapInput = if (plan == null || plan.wordGaps.isEmpty() || onGapTap == null) Modifier
    else Modifier.pointerInput(plan, preview) {
        detectTapGestures { point ->
            val scale = min(size.width / b.width(), size.height / b.height())
            val x = b.centerX() + (point.x - size.width / 2f) / scale
            val y = b.centerY() + (point.y - size.height / 2f) / scale
            plan.nearestGap(x, y, 18.dp.toPx() / scale)?.let { tap?.invoke(it) }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(168.dp).clip(MaterialTheme.shapes.medium)
        .background(parseHexColor(PaperColorPalette.normalizePaperColorHex(request.page.paperColorHex), Color.White))
        .then(gapInput)
        .semantics { contentDescription = "Handwriting preview" }) {
        val canvas = drawContext.canvas.nativeCanvas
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
            }
            paint.color = stroke.colorArgb.toInt()
            paint.alpha = (stroke.opacity * 255).roundToInt().coerceIn(0, 255)
            paint.strokeWidth = stroke.strokeWidth.coerceAtLeast(1f / scale)
            if (stroke.points.size == 1) canvas.drawPoint(stroke.points[0].x, stroke.points[0].y, paint)
            else canvas.drawPath(item.path, paint)
            if (t != null) canvas.restore()
        }
        for (gap in plan?.wordGaps.orEmpty()) {
            paint.color = if (gap.joined) 0xFF888E98.toInt() else 0xFF2684FF.toInt()
            paint.strokeWidth = (if (gap.joined) 5.dp else 2.dp).toPx() / scale
            if (gap.joined) canvas.drawPoint(gap.x, gap.y, paint)
            else {
                val half = 5.dp.toPx() / scale
                canvas.drawLine(gap.x, gap.y - half, gap.x, gap.y + half, paint)
            }
        }
        canvas.restore()
    }
}

private const val MEMORY_MESSAGE = "This page needs more memory. Close other notebooks or try a smaller selection."

@Composable
internal fun HandwritingAlignmentDialog(
    request: AlignmentRequest,
    onDismiss: () -> Unit,
    onReselect: () -> Unit,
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
                        TextButton(onClick = onReselect, enabled = !applying) { Text("Select again") }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { original = !original }, enabled = !applying && plan != null) {
                            Text(if (original) "Show changes" else "Show original")
                        }
                    }
                    val canEditGaps = options.wordSpacing && !original && plannedOptions == options &&
                        !applying && error == null
                    preview?.let {
                        InkPreviewCanvas(request, it, if (original) null else plan,
                            onGapTap = if (canEditGaps) { gap -> options = options.toggleGap(gap) } else null)
                    }
                    if (canEditGaps && (plan?.lines ?: 0) > 0) {
                        val hint = if (plan?.wordGaps.isNullOrEmpty()) "Too few clear word gaps to adjust."
                            else "Tap a blue divider to keep letters together. Tap the gray dot to restore the gap."
                        Text(hint, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                    }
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
                        else -> {
                            val lines = plan?.lines ?: 0
                            "$lines ${if (lines == 1) "line" else "lines"} · ${plan?.transforms?.size} strokes adjusted"
                        }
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
                        AlignmentToggle("Fine-tune individual letters", options.alignLetters, !applying) {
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

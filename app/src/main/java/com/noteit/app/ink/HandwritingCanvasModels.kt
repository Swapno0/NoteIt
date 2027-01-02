package com.noteit.app.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.authoring.ExperimentalInkHandoffApi
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.EraserMode
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.theme.ThemeTypefaces
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal const val DEFAULT_ERASER_WIDTH_PT = 30f

data class CanvasToolConfig(
    val toolType: ToolType = ToolType.BALLPOINT,
    val colorArgb: Long = 0xFF1E293B,
    val strokeWidth: Float = 4.5f,
    val opacity: Float = 1f,
    val pressureSensitivity: Float = 0.72f,
    val smoothing: Float = 0.42f,
    val eraserMode: EraserMode = EraserMode.STROKE,
    val eraserRadius: Float = DEFAULT_ERASER_WIDTH_PT / 2f,
    val eraseHighlighterOnly: Boolean = false,
    val shapeType: ShapeType = ShapeType.RECTANGLE,
    val shapeFillEnabled: Boolean = false,
    val shapeDashed: Boolean = false,
    val autoShapeSnapEnabled: Boolean = true,
    val palmRejectionMode: PalmRejectionMode = PalmRejectionMode.AUTO_STYLUS_PRIORITY,
    val pageScrollDirection: PageScrollDirection = PageScrollDirection.VERTICAL,
    val motionPredictionEnabled: Boolean = true,
    val stylePen: ToolType = ToolType.BALLPOINT
)

data class PagePreviewData(
    val pageId: String,
    val widthPt: Float,
    val heightPt: Float,
    val template: PaperTemplate,
    val paperColorHex: String,
    val content: PageContent,
    val pdfBitmap: Bitmap? = null,
    val rasterBitmap: Bitmap? = null,
    val pdfFile: File? = null,
    val pdfPageIndex: Int? = null
)

data class CapturedRegion(
    val bitmap: Bitmap,
    val rectLeft: Float,
    val rectTop: Float,
    val widthPt: Float,
    val heightPt: Float,
    val sourcePageIndex: Int
)

internal data class LaserPoint(val x: Float, val y: Float, val createdAtMs: Long)

internal data class PageStrokeTarget(
    val pageIndex: Int,
    val pageId: String?
) {
    val key: String get() = pageId ?: "idx:$pageIndex"
}

internal data class PageStrokeBatch(
    val target: PageStrokeTarget,
    val strokes: List<InkStroke>
)

internal class PagePendingStrokeBuffer {
    private val byPage = HashMap<String, LinkedHashMap<String, InkStroke>>()

    fun addAll(pageKey: String, strokes: List<InkStroke>) {
        if (strokes.isEmpty()) return
        val bucket = byPage.getOrPut(pageKey) { LinkedHashMap() }
        for (stroke in strokes) {
            bucket[stroke.id] = stroke
        }
    }

    fun mergeForPage(pageKey: String, content: PageContent): PageContent {
        val bucket = byPage[pageKey] ?: return content
        if (bucket.isEmpty()) {
            byPage.remove(pageKey)
            return content
        }
        val presentIds = if (content.strokes.isEmpty()) {
            emptySet()
        } else {
            content.strokes.mapTo(HashSet(content.strokes.size)) { it.id }
        }
        if (presentIds.isNotEmpty()) {
            bucket.keys.removeAll(presentIds)
        }
        if (bucket.isEmpty()) {
            byPage.remove(pageKey)
            return content
        }
        val missing = bucket.values.filter { it.id !in presentIds }
        return if (missing.isEmpty()) content else content.copy(strokes = content.strokes + missing)
    }

    fun reconcileContent(
        pageKey: String,
        incoming: PageContent,
        current: PageContent,
        versionChanged: Boolean,
        isAuthoritativeReset: Boolean = false
    ): PageContent {
        val bucket = byPage[pageKey] ?: return incoming
        if (isAuthoritativeReset) {
            byPage.remove(pageKey)
            return incoming
        }
        if (bucket.isNotEmpty() && incoming.strokes.isNotEmpty()) {
            val committedIds = incoming.strokes.mapTo(HashSet(incoming.strokes.size)) { it.id }
            bucket.keys.removeAll(committedIds)
        }
        if (bucket.isEmpty()) {
            byPage.remove(pageKey)
            return incoming
        }
        return if (versionChanged) {
            // Preserve pending wet-to-dry strokes across intermediate echoes, unless this update
            // is an explicit shrink (undo/clear/erase) rather than a delayed save echo.
            val looksLikeUndoOrReset = incoming.strokes.size < current.strokes.size - bucket.size
            if (looksLikeUndoOrReset) {
                byPage.remove(pageKey)
                incoming
            } else {
                val present = incoming.strokes.mapTo(HashSet(incoming.strokes.size)) { it.id }
                val missing = bucket.values.filter { it.id !in present }
                if (missing.isEmpty()) incoming else incoming.copy(strokes = incoming.strokes + missing)
            }
        } else {
            incoming
        }
    }

    fun hasPendingForPage(pageKey: String): Boolean {
        return byPage[pageKey]?.isNotEmpty() == true
    }

    fun clearAll() {
        byPage.clear()
    }
}

internal fun partitionFinishedStrokesByPage(
    entries: List<Pair<PageStrokeTarget, InkStroke>>,
    currentTarget: PageStrokeTarget
): Pair<List<InkStroke>, List<PageStrokeBatch>> {
    val currentStrokes = ArrayList<InkStroke>()
    val otherGrouped = LinkedHashMap<String, Pair<PageStrokeTarget, MutableList<InkStroke>>>()
    for ((target, stroke) in entries) {
        if (target.key == currentTarget.key) {
            currentStrokes.add(stroke)
        } else {
            val entry = otherGrouped.getOrPut(target.key) { target to ArrayList() }
            entry.second.add(stroke)
        }
    }
    val otherBatches = if (otherGrouped.isEmpty()) {
        emptyList()
    } else {
        otherGrouped.values.map { (target, list) -> PageStrokeBatch(target, list) }
    }
    return currentStrokes to otherBatches
}

internal fun mergeEraseResultWithConcurrentStrokes(
    snapshotStrokes: List<InkStroke>,
    erasedStrokes: List<InkStroke>,
    currentStrokes: List<InkStroke>
): List<InkStroke> {
    if (currentStrokes === snapshotStrokes) return erasedStrokes
    val snapshotIds = snapshotStrokes.mapTo(HashSet(snapshotStrokes.size)) { it.id }
    val concurrentAdditions = currentStrokes.filter { it.id !in snapshotIds }
    if (concurrentAdditions.isEmpty()) return erasedStrokes
    val erasedIds = erasedStrokes.mapTo(HashSet(erasedStrokes.size)) { it.id }
    val toPreserve = concurrentAdditions.filter { it.id !in erasedIds }
    return if (toPreserve.isEmpty()) erasedStrokes else erasedStrokes + toPreserve
}

internal fun mergeEraseResultWithConcurrentShapes(
    snapshotShapes: List<CanvasShape>,
    erasedShapes: List<CanvasShape>,
    currentShapes: List<CanvasShape>
): List<CanvasShape> {
    if (currentShapes === snapshotShapes) return erasedShapes
    val snapshotIds = snapshotShapes.mapTo(HashSet(snapshotShapes.size)) { it.id }
    val concurrentAdditions = currentShapes.filter { it.id !in snapshotIds }
    if (concurrentAdditions.isEmpty()) return erasedShapes
    val erasedIds = erasedShapes.mapTo(HashSet(erasedShapes.size)) { it.id }
    val toPreserve = concurrentAdditions.filter { it.id !in erasedIds }
    return if (toPreserve.isEmpty()) erasedShapes else erasedShapes + toPreserve
}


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
    val toolType: ToolType = ToolType.FOUNTAIN,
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

private data class LaserPoint(val x: Float, val y: Float, val createdAtMs: Long)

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

private data class ActiveInkMeta(
    val pageIndex: Int,
    val pageId: String?,
    val toolType: ToolType,
    val colorArgb: Long,
    val strokeWidth: Float,
    val opacity: Float,
    val pressureSensitivity: Float,
    val smoothing: Float,
    val isDarkPaper: Boolean,
    val startTimestampMs: Long
)

class HandwritingCanvasView(context: Context) : View(context) {

    private companion object {
        const val STYLUS_LIFT_GRACE_MS = 180L
        const val PALM_TOUCH_MAJOR_DP = 36f
        const val STROKE_CHUNK_SIZE = 200
    }

    private class StrokeChunkNode(
        val node: RenderNode,
        var recordedStrokes: List<InkStroke> = emptyList(),
        var verifiedGeneration: Long = -1L,
        var recordedDark: Boolean = false,
        var recordedWidth: Int = -1,
        var recordedHeight: Int = -1
    )

    private class PooledPageSheetNode(
        val node: RenderNode,
        var key: PageSheetRenderKey? = null,
        var content: PageContent? = null,
        var usedFallbackStrokes: Boolean = false,
        var recordedWarmVersion: Long = -1L,
        var recordedImageGen: Long = -1L
    )

    // Front-buffered Jetpack Ink wet-stroke overlay (owned by HandwritingCanvasContainer)
    private var inProgressStrokesView: InProgressStrokesView? = null
    private val activeInkMeta = mutableMapOf<InProgressStrokeId, ActiveInkMeta>()
    private var activeWetStrokeId: InProgressStrokeId? = null
    private val pendingStrokeBuffer = PagePendingStrokeBuffer()
    private val wetMaskPath = Path()
    private val renderNodeScaleMatrix = Matrix()
    private val adjacentScaleMatrix = Matrix()
    private val visiblePageRect = RectF()
    private val screenBoundsRect = RectF()
    private val sheetVisibleRect = RectF()
    private val identityMatrix = Matrix()

    private val wetStrokesFinishedListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            if (strokes.isEmpty()) return
            val wetView = inProgressStrokesView
            val converted = ArrayList<Pair<PageStrokeTarget, InkStroke>>(strokes.size)

            for ((inProgressId, nativeStroke) in strokes) {
                val meta = activeInkMeta.remove(inProgressId) ?: continue
                val strokeId = UUID.randomUUID().toString()
                val model = InkStrokeBridge.toInkStrokeModel(
                    id = strokeId,
                    stroke = nativeStroke,
                    toolType = meta.toolType,
                    colorArgb = meta.colorArgb,
                    strokeWidth = meta.strokeWidth,
                    opacity = meta.opacity,
                    pressureSensitivity = meta.pressureSensitivity,
                    smoothing = meta.smoothing,
                    isDarkPaper = meta.isDarkPaper,
                    includeEncodedMesh = false,
                    baseTimestampMs = meta.startTimestampMs
                )
                converted.add(PageStrokeTarget(meta.pageIndex, meta.pageId) to model)
            }

            if (converted.isNotEmpty()) {
                val currentTarget = currentPageTarget()
                val (currentPageModels, otherPageBatches) = partitionFinishedStrokesByPage(converted, currentTarget)
                var mutatedAny = false

                if (currentPageModels.isNotEmpty()) {
                    lockActivePageForEditing(invalidateIfNewlyLocked = false)
                    val previous = pageContent
                    val existingIds = previous.strokes.mapTo(HashSet(previous.strokes.size)) { it.id }
                    val freshCurrent = currentPageModels.filter { it.id !in existingIds }
                    if (freshCurrent.isNotEmpty()) {
                        pendingStrokeBuffer.addAll(currentTarget.key, freshCurrent)
                        val updated = previous.copy(strokes = previous.strokes + freshCurrent)
                        pageContent = updated
                        pendingEraseSnapshot = pendingEraseSnapshot?.let { snap ->
                            snap.copy(strokes = snap.strokes + freshCurrent)
                        }
                        mutatedAny = true
                        onContentMutated?.invoke(previous, updated)
                    }
                }

                for (batch in otherPageBatches) {
                    if (batch.strokes.isNotEmpty()) {
                        pendingStrokeBuffer.addAll(batch.target.key, batch.strokes)
                        mutatedAny = true
                        onStrokesCommittedToPage?.invoke(batch.target.pageIndex, batch.target.pageId, batch.strokes)
                    }
                }

                if (mutatedAny) {
                    invalidate()
                }
            }

            // Remove finished strokes from wet overlay in the exact same UI run loop (zero blink / zero double draw).
            wetView?.removeFinishedStrokes(strokes.keys)
        }
    }

    // Worker-thread executor for ink-geometry hit-testing & partial erasing
    private fun newEraserExecutor(): java.util.concurrent.ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "NoteIt-InkEraser").apply { isDaemon = true }
        }
    private var eraserExecutor = newEraserExecutor()
    private val pendingEraseSegments = mutableListOf<EraserSegment>()
    private var inFlightEraseSegments: List<EraserSegment> = emptyList()
    private var eraseGestureGeneration = 0L
    private var eraseJobInFlight = false
    private var eraseFinishPending = false

    // S Pen hover cursor state (driven by onHoverEvent / AXIS_DISTANCE, rendered in screen coords)
    // Disabled visually because S Pen Air View already renders the system hover pointer.
    private var showCustomHoverCursor = false
    private var isStylusHovering = false
    private var hoverScreenX = 0f
    private var hoverScreenY = 0f
    private var lastDrawnHoverX = Float.NaN
    private var lastDrawnHoverY = Float.NaN
    private var hoverDistance = 0f
    private var hoverIsEraser = false

    // Logical page setup
    private var pageWidth = PageSizes.A4_WIDTH
    private var pageHeight = PageSizes.A4_HEIGHT
    private var paperTemplate = PaperTemplate.RULED
    private var paperColorHex = "#FFFFFF"
    private var pdfBackgroundBitmap: Bitmap? = null
    private var imageDir: File? = null

    // Content & tool state
    private var pageContent = PageContent()
    private var contentVersion = -1L
    private var lastDiscardPendingToken = 0L
    private var toolConfig = CanvasToolConfig()
    private var activeSelection = SelectionSet()
    private var selectedBlockId: String? = null
    private var isDraggingBlock = false
    private var isResizingBlock = false
    private var blockGestureStartX = 0f
    private var blockGestureStartY = 0f
    private var blockGestureStartScreenX = 0f
    private var blockGestureStartScreenY = 0f
    private var blockGestureMoved = false
    private var blockGestureDownTarget: CanvasBlock? = null
    private var blockWasSelectedOnDown = false
    private var blockLongPressPending = false
    private var blockHandedOffToScroll = false
    private var floatingBlock: CanvasBlock? = null
    private var floatingBlockContent: PageContent? = null
    private var blockStartBounds: BoundingBox? = null
    private var blockDragDx = 0f
    private var blockDragDy = 0f
    private var fingerControllingBlock = false

    // Direct image selection, drag, and 4-corner aspect-ratio resize state
    private var selectedImageId: String? = null
    private var isDraggingImage = false
    private var imageResizeCorner = -1 // -1 none, 0=TL, 1=TR, 2=BL, 3=BR
    private var imageGestureTarget: CanvasImage? = null
    private var imageGestureStartX = 0f
    private var imageGestureStartY = 0f
    private var imageGestureMoved = false
    private var floatingImage: CanvasImage? = null
    private var floatingImageContent: PageContent? = null
    private var imageStartBounds: BoundingBox? = null
    private var imageDragDx = 0f
    private var imageDragDy = 0f
    private var fingerControllingImage = false
    private var stylusControllingImage = false
    private var edgeAutoScrollRunning = false

    // Region Capture (crop-to-image) state
    private var captureStart: Pair<Float, Float>? = null
    private var captureEnd: Pair<Float, Float>? = null
    private var capturedRegion: CapturedRegion? = null
    private var isDraggingCapturedRegion = false
    private var fingerDraggingCapturedRegion = false
    private var lastClearCaptureToken = 0
    private val viewLocationInWindow = IntArray(2)

    // Pure-vector GPU rendering layers — razor sharp at ANY zoom level (up to 500%+) and silky 120Hz:
    // - Chunked RenderNodes on API 29+ keep pen-up re-recording strictly O(<= STROKE_CHUNK_SIZE)
    // - Exact z-order: background+images+blocks -> highlighter chunks -> shapes -> ink chunks -> text boxes
    // - liveVectorPath: resolution-independent live active stroke Path updated in O(1)
    private val backgroundLayerNode: RenderNode? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        RenderNode("NoteItBg")
    } else null
    private val shapesLayerNode: RenderNode? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        RenderNode("NoteItShapes")
    } else null
    private val textLayerNode: RenderNode? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        RenderNode("NoteItText")
    } else null
    var pageTileCache: PageTileCache? = null
    var showTileGridOverlay: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private var currentPdfFile: File? = null
    private var currentPdfPageIndex: Int? = null
    private val tileDrawPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = true
    }
    private val tileSrcRect = android.graphics.Rect()
    private val tileDstRect = android.graphics.Rect()
    private val tileFallbackSrc = android.graphics.Rect()
    private val tileDebugHitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 34, 197, 94)
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val tileDebugFallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 245, 158, 11)
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val tileDebugMissPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val tileDebugBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val tileDebugTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private data class PdfTileTrackedPageState(
        var pdfFilePath: String?,
        var pdfPageIndex: Int?,
        var pdfIdentity: Int,
        var width: Float,
        var height: Float,
        var epoch: Long
    )
    private var tileNextEpoch: Long = 1L
    private val tileTrackedPages = object : LinkedHashMap<String, PdfTileTrackedPageState>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PdfTileTrackedPageState>?): Boolean = size > 12
    }
    private var editingLockedPageId: String? = null
    private var lastSetPagesAccepted = true
    private var lastViewportClampedX = false
    private var lastViewportClampedY = false
    private val scratchCurrentBounds = RectF()
    private val scratchVisitA = RectF()
    private val scratchVisitB = RectF()
    private val scratchMoveBounds = RectF()
    private val scratchFocusNeighbor = RectF()
    private var pageSheetNodes: RenderNodeLruPolicy<String, PooledPageSheetNode> = createPageSheetNodePool(5)
    private var cacheWarmVersion = 0L
    private var imageLoadedGeneration = 0L
    private var lastAppliedJumpToken = 0
    private var lastMemoryTrimGeneration = 0
    private var wasFlinging = false
    private var pendingFocusSync = false
    private val sheetPdfRect = RectF()
    private var sheetRecordedFallback = false
    private val onSheetNativeCacheMiss: () -> Unit = { sheetRecordedFallback = true }
    var onScrollPageHint: ((Int) -> Unit)? = null

    private fun createPageSheetNodePool(maxEntries: Int): RenderNodeLruPolicy<String, PooledPageSheetNode> {
        return RenderNodeLruPolicy(maxEntries) { _, evicted ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                evicted.node.setUseCompositingLayer(false, null)
                evicted.node.discardDisplayList()
            }
        }
    }

    fun setMaxCachedPageNodes(maxEntries: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val clamped = maxEntries.coerceIn(2, 8)
        val old = pageSheetNodes
        old.clear()
        pageSheetNodes = createPageSheetNodePool(clamped)
    }

    fun setCacheWarmVersion(version: Long) {
        if (version == cacheWarmVersion) return
        cacheWarmVersion = version
        invalidate()
    }

    fun onBackgroundPageCacheUpdated() {
        cacheWarmVersion++
        postInvalidateOnAnimation()
    }

    private fun flushPendingFocusSync() {
        if (!pendingFocusSync) return
        pendingFocusSync = false
        val sheet = pageAt(currentPageIndex)
        if (sheet != null && sheet.pageId == currentPageId) {
            pageContent = pendingStrokeBuffer.mergeForPage(currentPageTarget().key, sheet.content)
        }
        onFocusPage(currentPageIndex, pageContent)
    }

    fun onMemoryTrimmed(generation: Int) {
        if (generation == lastMemoryTrimGeneration) return
        lastMemoryTrimGeneration = generation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val keepIds = HashSet<String>(4)
            currentPageId?.let { keepIds.add(it) }
            visitNeighbors { _, sheet, _ -> keepIds.add(sheet.pageId) }
            pageSheetNodes.trimKeeping(keepIds)
        }
    }
    // Page edits replace the stroke list. Reuse the two ordered layers between edits.
    private var partitionedStrokes: List<InkStroke>? = null
    private var strokeGeneration = 0L
    private val highlighters = ArrayList<InkStroke>()
    private val regularInk = ArrayList<InkStroke>()
    private val highlighterChunkNodes = mutableListOf<StrokeChunkNode>()
    private val inkChunkNodes = mutableListOf<StrokeChunkNode>()
    private var recordedBgWidth = -1
    private var recordedBgHeight = -1
    private var recordedBgTemplate: PaperTemplate? = null
    private var recordedBgColorHex = ""
    private var recordedBgPdf: Bitmap? = null
    private var recordedBgImages: List<com.noteit.app.model.CanvasImage> = emptyList()
    private var recordedBgBlocks: List<CanvasBlock> = emptyList()
    private var recordedBgDark = false
    private var recordedBgPdfDarkMode = false
    private var recordedBgSkipPaper = false
    private var recordedBgFontTag = ""
    private var pdfDarkMode = false
    private var themeFontTag: String = ThemeTypefaces.currentFontTag
    private var recordedShapesWidth = -1
    private var recordedShapesHeight = -1
    private var recordedShapesList: List<CanvasShape> = emptyList()
    private var recordedTextWidth = -1
    private var recordedTextHeight = -1
    private var recordedTextList: List<CanvasTextBox> = emptyList()
    private var recordedTextFontTag = ""
    private val pdfBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pdfDisplayPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pdfTileFallbackPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pageRasterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val activeRasterRect = RectF()
    private val sheetRasterRect = RectF()
    private val liveVectorPath = Path()
    private val liveVectorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var liveSmoothX = 0f
    private var liveSmoothY = 0f
    private var liveSmoothPressure = 0.5f
    private var liveSmoothVel = 0f
    private var liveSmoothRadius = 2f
    private var liveSegmentCount = 0
    private var liveStrokeIsMultiply = false
    private var liveStrokeIsCenterline = false
    private var bgImageDirty = false
    private val screenToPageScratch = FloatArray(2)
    private val strokeSpatialIndex = StrokeSpatialIndex(cellSize = 128f)
    private var indexedStrokesRef: List<InkStroke>? = null
    private val imageLoadedListener: () -> Unit = {
        bgImageDirty = true
        imageLoadedGeneration++
        invalidate()
    }
    private var hasLiveLayerInk = false
    private var lastLivePoint: StrokePoint? = null
    private var livePointerId = -1
    private var latchedGestureTool: ToolType? = null

    // Viewport transform (scale + pan in screen px)
    private var viewScale = 1f
    private var baseFitScale = 1f
    private var panX = 0f
    private var panY = 0f
    private val inverseMatrix = Matrix()
    private val drawMatrix = Matrix()

    // panX / panY are the active sheet's origin in viewport pixels.
    private var currentPageIndex = 0
    private var currentPageId: String? = null
    private var pageAt: (Int) -> PagePreviewData? = { null }

    private fun currentPageTarget(): PageStrokeTarget = PageStrokeTarget(currentPageIndex, currentPageId)
    private val horizontal get() = toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL
    private val gap = 12f * resources.displayMetrics.density
    private var velocityTracker: VelocityTracker? = null
    private val panFlingScroller = OverScroller(context)
    private val viewConfig = ViewConfiguration.get(context)
    private var lastFlingX = 0
    private var lastFlingY = 0
    private var isFingerSwipingPage = false
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var fingerMovedSignificantly = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f
    private var lastScrollMoveMs: Long = 0L
    private var currentDragVelocityPxPerSec: Float = 0f
    private var wasFastScrollProxyActive: Boolean = false
    private val fastScrollSettleRunnable = Runnable {
        currentDragVelocityPxPerSec = 0f
        if (wasFastScrollProxyActive) {
            wasFastScrollProxyActive = false
            invalidate()
        }
    }
    private var lastStylusSeenTimeMs = 0L
    private var endOverscrollPx = 0f
    private var pullAddArmedHapticFired = false
    private var lastAutoAddPageMs = 0L
    private val pullAddThresholdPx get() = 260f * resources.displayMetrics.density
    private val pullAddShowPillThresholdPx get() = 18f * resources.displayMetrics.density

    // Active stroke / gesture state
    private val activePoints = mutableListOf<StrokePoint>()
    private val predictedPoints = mutableListOf<StrokePoint>()
    private var motionPredictor: MotionEventPredictor? = null
    private var activeShapeStart: Pair<Float, Float>? = null
    private var activeShapeEnd: Pair<Float, Float>? = null
    private var activeLassoPath = mutableListOf<Pair<Float, Float>>()
    private var isDraggingSelection = false
    private var isScalingSelection = false
    private var lassoBaseContent: PageContent? = null
    private var lassoSelectedContent: PageContent? = null
    private var lassoStartBounds: BoundingBox? = null
    private var lassoDragDx = 0f
    private var lassoDragDy = 0f
    private var lassoDragScale = 1f
    private var currentPointerScreenX = 0f
    private var currentPointerScreenY = 0f
    private var lastDragPageX = 0f
    private var lastDragPageY = 0f
    private var scaleStartDist = 1f
    private var scalePivotX = 0f
    private var scalePivotY = 0f
    private var isMultiTouchGesture = false
    private var styleBrush: StyleBrush? = null
    private var styleStart: PageContent? = null
    private var stylePoint: Pair<Float, Float>? = null
    private var lastEraserPoint: Pair<Float, Float>? = null
    private var pendingEraseSnapshot: PageContent? = null
    private var pendingLassoSnapshot: PageContent? = null
    private var pendingBlockGestureSnapshot: PageContent? = null
    private var pendingImageGestureSnapshot: PageContent? = null

    // Hold-to-snap shape recognition
    private val snapHandler = Handler(Looper.getMainLooper())
    private var snappedPreviewShape: CanvasShape? = null
    private var lastSnapCheckX = 0f
    private var lastSnapCheckY = 0f
    private val blockLongPressTimeoutMs: Long
        get() = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(320L, 420L)
    private val blockLongPressRunnable = Runnable {
        if (!blockLongPressPending || isResizingBlock || blockHandedOffToScroll) return@Runnable
        val targetId = blockGestureDownTarget?.id ?: return@Runnable
        val target = pageContent.blocks.firstOrNull { it.id == targetId } ?: return@Runnable
        blockLongPressPending = false
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (selectedBlockId != target.id) {
            selectedBlockId = target.id
            onBlockSelected?.invoke(target.id)
        }
        if (selectedImageId != null) {
            selectedImageId = null
            onImageSelected?.invoke(null)
        }
        pendingBlockGestureSnapshot = pageContent
        floatingBlock = target
        floatingBlockContent = PageContent(blocks = listOf(target))
        val effH = LassoGeometry.effectiveBlockHeight(target)
        blockStartBounds = BoundingBox(target.x, target.y, target.x + target.width, target.y + effH)
        blockDragDx = 0f
        blockDragDy = 0f
        isDraggingBlock = true
        blockGestureMoved = true
        pageContent = pageContent.copy(blocks = pageContent.blocks.filterNot { it.id == target.id })
        invalidate()
    }
    private val edgeAutoScrollRunnable = object : Runnable {
        override fun run() {
            if (!edgeAutoScrollRunning) return
            if (!(isDraggingSelection || isDraggingBlock || isDraggingImage)) {
                edgeAutoScrollRunning = false
                return
            }
            if (applyEdgeAutoScrollStep()) {
                postOnAnimation(this)
            } else {
                edgeAutoScrollRunning = false
            }
        }
    }
    private val snapRunnable = Runnable {
        if (activePoints.isEmpty()) return@Runnable
        val tool = latchedGestureTool ?: toolConfig.toolType
        if (toolConfig.autoShapeSnapEnabled && tool.isInkPen && activePoints.size >= 6) {
            val recognized = ShapeRecognizer.recognize(activePoints)
            if (recognized != null) {
                snappedPreviewShape = ShapeRecognizer.toCanvasShape(
                    recognized = recognized,
                    colorArgb = toolConfig.colorArgb,
                    strokeWidth = toolConfig.strokeWidth,
                    opacity = toolConfig.opacity
                )
                activeWetStrokeId?.let { wetId ->
                    activeInkMeta.remove(wetId)
                    runCatching { inProgressStrokesView?.cancelStroke(wetId, null) }
                    activeWetStrokeId = null
                }
                clearLiveLayer()
                invalidate()
            }
        }
    }

    // Laser trail
    private val laserTrail = mutableListOf<LaserPoint>()

    // Callbacks
    var onContentMutated: ((previous: PageContent, updated: PageContent) -> Unit)? = null
    var onStrokesCommittedToPage: ((pageIndex: Int, pageId: String?, strokes: List<InkStroke>) -> Unit)? = null
    var onSelectionChanged: ((SelectionSet) -> Unit)? = null
    var onAlignmentLasso: ((List<Pair<Float, Float>>) -> Unit)? = null
        set(value) {
            if (field != null && value == null && activeLassoPath.isNotEmpty()) {
                activeLassoPath.clear()
                invalidate()
            }
            field = value
        }
    var onRequestTextInput: ((pageX: Float, pageY: Float, existing: CanvasTextBox?) -> Unit)? = null
    var onZoomChanged: ((zoomPercent: Int) -> Unit)? = null
    private var appliedSessionKey: String? = null
    var onBlockSelected: ((String?) -> Unit)? = null
    var onImageSelected: ((String?) -> Unit)? = null
    var onRequestEditBlock: ((CanvasBlock) -> Unit)? = null
    var onToggleBlockTab: ((blockId: String, tabIndex: Int) -> Unit)? = null
    var onToggleBlockExpand: ((blockId: String) -> Unit)? = null
    var onReferenceLinkClicked: ((notebookId: String, pageIndex: Int) -> Unit)? = null
    var onPdfPageTap: ((pageId: String, normX: Float, normY: Float) -> Unit)? = null
    var onFocusPage: (Int, PageContent) -> Unit = { _, _ -> }
    var onPullAddPage: ((template: PaperTemplate, paperColorHex: String) -> Unit)? = null
    var onMoveSelectionToPage: ((sourcePageIndex: Int, targetPageIndex: Int, selection: SelectionSet, dx: Float, dy: Float) -> Unit)? = null
    var onMoveBlockToPage: ((sourcePageIndex: Int, targetPageIndex: Int, blockId: String, targetX: Float, targetY: Float) -> Unit)? = null
    var onMoveImageToPage: ((sourcePageIndex: Int, targetPageIndex: Int, imageId: String, targetX: Float, targetY: Float) -> Unit)? = null
    var onCapturedRegionChanged: ((CapturedRegion?) -> Unit)? = null
    var onCaptureDragStart: ((region: CapturedRegion, windowX: Float, windowY: Float) -> Unit)? = null
    var onCaptureDragMove: ((windowX: Float, windowY: Float) -> Unit)? = null
    var onCaptureDragEnd: ((region: CapturedRegion, windowX: Float, windowY: Float) -> Unit)? = null
    var onCaptureDragCancel: (() -> Unit)? = null

    private val captureScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(72, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val captureBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(14, 165, 233)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val captureBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(14, 165, 233)
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val pullAddBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pullAddProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pullAddTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13.5f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = ThemeTypefaces.resolve(Typeface.BOLD, themeFontTag)
    }
    private val pullAddPillRect = RectF()
    private val pullAddProgressRect = RectF()
    private val pullAddClipPath = Path()

    private val pageBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 100, 116, 139)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val lassoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(32, 79, 70, 229)
        style = Paint.Style.FILL
    }
    private val lassoStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(79, 70, 229)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val selectionBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(79, 70, 229)
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(79, 70, 229)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val laserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val eraserFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(36, 239, 68, 68)
        style = Paint.Style.FILL
    }
    private val hoverOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val hoverInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                flushWetStrokesBeforeTransform()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val newScale = (viewScale * factor).coerceIn(0.6f, 5.0f)
                val actualFactor = newScale / viewScale
                panX = detector.focusX - (detector.focusX - panX) * actualFactor
                panY = detector.focusY - (detector.focusY - panY) * actualFactor
                viewScale = newScale
                onZoomChanged?.invoke((viewScale * 100f).toInt())
                invalidate()
                return true
            }
        }
    )

    init {
        // Default LAYER_TYPE_NONE keeps GPU vector rendering crisp at every zoom level with zero extra surface copy
        motionPredictor = runCatching { MotionEventPredictor.newInstance(this) }.getOrNull()
        contentDescription = context.getString(com.noteit.app.R.string.cd_handwriting_canvas)
    }

    fun attachInProgressStrokesView(view: InProgressStrokesView) {
        if (inProgressStrokesView === view) return
        inProgressStrokesView?.removeFinishedStrokesListener(wetStrokesFinishedListener)
        inProgressStrokesView = view
        view.addFinishedStrokesListener(wetStrokesFinishedListener)
    }

    @OptIn(ExperimentalInkHandoffApi::class)
    private fun flushWetStrokesBeforeTransform() {
        if (activeWetStrokeId == null && activeInkMeta.isEmpty()) return
        val wetView = inProgressStrokesView ?: return
        if (!InkRuntime.isAvailable) return
        val hasWet = runCatching {
            wetView.hasUnfinishedStrokes() || wetView.getFinishedStrokes().isNotEmpty()
        }.getOrDefault(false)
        if (hasWet) {
            // Non-blocking handoff request only; blocking flush() stalls the UI thread during scroll/pan.
            runCatching { wetView.requestHandoff() }
        }
    }

    fun setPdfDarkMode(enabled: Boolean) {
        if (enabled == pdfDarkMode) return
        pdfDarkMode = enabled
        val filter = if (enabled) com.noteit.app.pdf.PdfDarkModeFilter.colorFilter else null
        pdfDisplayPaint.colorFilter = filter
        pdfTileFallbackPaint.colorFilter = filter
        pageTileCache?.evictPdfTiles()
        pageSheetNodes.clear()
        bgImageDirty = true
        invalidate()
    }

    fun setThemeFontTag(tag: String) {
        if (tag == themeFontTag) return
        themeFontTag = tag
        pullAddTextPaint.typeface = ThemeTypefaces.resolve(Typeface.BOLD, tag)
        pageSheetNodes.clear()
        bgImageDirty = true
        invalidate()
    }

    fun configurePage(
        widthPt: Float,
        heightPt: Float,
        template: PaperTemplate,
        colorHex: String,
        pdfBitmap: Bitmap?,
        imagesDir: File?
    ) {
        val normalizedColorHex = PaperColorPalette.normalizePaperColorHex(colorHex)
        val sizeChanged = widthPt != pageWidth || heightPt != pageHeight
        val styleChanged = template != paperTemplate || normalizedColorHex != paperColorHex || pdfBitmap !== pdfBackgroundBitmap
        pageWidth = widthPt.coerceAtLeast(300f)
        pageHeight = heightPt.coerceAtLeast(300f)
        paperTemplate = template
        paperColorHex = normalizedColorHex
        pdfBackgroundBitmap = pdfBitmap
        imageDir = imagesDir
        if (sizeChanged) {
            recomputeFitTransform(resetZoom = false)
            centerViewportPreservingZoom()
        }
        if (sizeChanged || styleChanged) {
            invalidate()
        }
    }

    fun setContent(content: PageContent, version: Long, discardPendingToken: Long = lastDiscardPendingToken) {
        if (!lastSetPagesAccepted) return
        val isAuthoritativeReset = discardPendingToken != lastDiscardPendingToken
        if (isAuthoritativeReset) {
            lastDiscardPendingToken = discardPendingToken
        }
        val resolvedContent = pendingStrokeBuffer.reconcileContent(
            pageKey = currentPageTarget().key,
            incoming = content,
            current = pageContent,
            versionChanged = version != contentVersion,
            isAuthoritativeReset = isAuthoritativeReset
        )

        // Avoid redundant rebuild when EditorViewModel echoes back the stroke we just rendered
        if (resolvedContent == pageContent) {
            contentVersion = version
            return
        }
        if (version == contentVersion && !isAuthoritativeReset) return
        if (contentVersion != -1L) {
            lockActivePageForEditing(invalidateIfNewlyLocked = false)
        }
        finishStyleGesture(cancel = true)
        pageContent = resolvedContent
        contentVersion = version
        invalidate()
    }

    private fun lockActivePageForEditing(invalidateIfNewlyLocked: Boolean = false) {
        val pid = currentPageId ?: return
        if (editingLockedPageId != pid) {
            editingLockedPageId = pid
            if (invalidateIfNewlyLocked) invalidate()
        }
    }

    fun setToolConfig(config: CanvasToolConfig) {
        if (config == toolConfig) return
        val clearSel = config.toolType != ToolType.LASSO && toolConfig.toolType == ToolType.LASSO
        val clearCap = config.toolType != ToolType.CAPTURE && toolConfig.toolType == ToolType.CAPTURE
        if (toolConfig.pageScrollDirection != config.pageScrollDirection) resetZoom()
        toolConfig = config
        if (clearSel && !activeSelection.isEmpty) {
            activeSelection = SelectionSet()
            onSelectionChanged?.invoke(activeSelection)
        }
        if (clearCap && (capturedRegion != null || captureStart != null)) {
            resetCaptureState()
            onCapturedRegionChanged?.invoke(null)
        }
        if (config.toolType == ToolType.CAPTURE && selectedImageId != null) {
            selectedImageId = null
            onImageSelected?.invoke(null)
        }
        invalidate()
    }

    fun clearCapturedRegion(token: Int) {
        if (token == lastClearCaptureToken) return
        lastClearCaptureToken = token
        if (capturedRegion != null || captureStart != null || isDraggingCapturedRegion) {
            resetCaptureState()
            onCapturedRegionChanged?.invoke(null)
            invalidate()
        }
    }

    private fun resetCaptureState() {
        captureStart = null
        captureEnd = null
        capturedRegion = null
        isDraggingCapturedRegion = false
        fingerDraggingCapturedRegion = false
    }

    private fun isPointInCapturedRegion(px: Float, py: Float): Boolean {
        val reg = capturedRegion ?: return false
        val pad = 18f / viewScale.coerceIn(0.6f, 3f)
        return px >= reg.rectLeft - pad &&
            px <= reg.rectLeft + reg.widthPt + pad &&
            py >= reg.rectTop - pad &&
            py <= reg.rectTop + reg.heightPt + pad
    }

    fun setSelection(selection: SelectionSet) {
        if (selection == activeSelection) return
        activeSelection = selection
        invalidate()
    }

    fun setSelectedBlockId(blockId: String?) {
        if (selectedBlockId == blockId) return
        selectedBlockId = blockId
        invalidate()
    }

    fun setSelectedImageId(imageId: String?) {
        if (selectedImageId == imageId) return
        selectedImageId = imageId
        invalidate()
    }

    @OptIn(ExperimentalInkHandoffApi::class)
    private fun flushActiveWetInkSynchronously() {
        snapHandler.removeCallbacks(snapRunnable)
        val snapped = snappedPreviewShape
        if (snapped != null) {
            snappedPreviewShape = null
            activeWetStrokeId?.let { wetId ->
                activeInkMeta.remove(wetId)
                runCatching { inProgressStrokesView?.cancelStroke(wetId, null) }
                activeWetStrokeId = null
            }
            activePoints.clear()
            predictedPoints.clear()
            clearLiveLayer()
            val previous = pageContent
            val updated = previous.copy(shapes = previous.shapes + snapped)
            pageContent = updated
            onContentMutated?.invoke(previous, updated)
            return
        }

        val wetView = inProgressStrokesView
        if (wetView != null && InkRuntime.isAvailable && (activeWetStrokeId != null || activeInkMeta.isNotEmpty())) {
            val pendingActiveId = activeWetStrokeId
            val pendingActiveMeta = pendingActiveId?.let { activeInkMeta[it] }
            val fallbackPoints = activePoints.toList()
            runCatching { wetView.flush(200L, TimeUnit.MILLISECONDS, cancelAllInProgress = false) }
            val remainingFinished = runCatching { wetView.getFinishedStrokes() }.getOrDefault(emptyMap())
            if (remainingFinished.isNotEmpty()) {
                wetStrokesFinishedListener.onStrokesFinished(remainingFinished)
            }
            if (pendingActiveId != null && activeInkMeta.remove(pendingActiveId) != null) {
                runCatching { wetView.cancelStroke(pendingActiveId, null) }
                if (fallbackPoints.isNotEmpty() && pendingActiveMeta != null) {
                    val stroke = InkStroke(
                        id = UUID.randomUUID().toString(),
                        toolType = pendingActiveMeta.toolType,
                        colorArgb = pendingActiveMeta.colorArgb,
                        strokeWidth = pendingActiveMeta.strokeWidth,
                        opacity = pendingActiveMeta.opacity,
                        pressureSensitivity = pendingActiveMeta.pressureSensitivity,
                        smoothing = pendingActiveMeta.smoothing,
                        points = fallbackPoints
                    )
                    val target = PageStrokeTarget(pendingActiveMeta.pageIndex, pendingActiveMeta.pageId)
                    val currentTarget = currentPageTarget()
                    if (target.key == currentTarget.key) {
                        val previous = pageContent
                        pendingStrokeBuffer.addAll(currentTarget.key, listOf(stroke))
                        val updated = previous.copy(strokes = previous.strokes + stroke)
                        pageContent = updated
                        pendingEraseSnapshot = pendingEraseSnapshot?.let { snap ->
                            snap.copy(strokes = snap.strokes + stroke)
                        }
                        onContentMutated?.invoke(previous, updated)
                    } else {
                        pendingStrokeBuffer.addAll(target.key, listOf(stroke))
                        onStrokesCommittedToPage?.invoke(target.pageIndex, target.pageId, listOf(stroke))
                    }
                }
            }
            activeWetStrokeId = null
            activePoints.clear()
            predictedPoints.clear()
            clearLiveLayer()
            return
        }

        if (activePoints.isNotEmpty()) {
            val effectiveTool = latchedGestureTool ?: toolConfig.toolType
            if (effectiveTool.isInkPen) {
                val isDarkPaper = if (pdfBackgroundBitmap != null || currentPdfFile != null) pdfDarkMode else PaperColorPalette.isDarkPaper(paperColorHex)
                val committed = InkStroke(
                    id = UUID.randomUUID().toString(),
                    toolType = effectiveTool,
                    colorArgb = toolConfig.colorArgb,
                    strokeWidth = toolConfig.strokeWidth,
                    opacity = toolConfig.opacity,
                    pressureSensitivity = toolConfig.pressureSensitivity,
                    smoothing = toolConfig.smoothing,
                    points = activePoints.toList()
                )
                StrokeCanvasRenderer.getOrBuildStrokeGeometry(committed, isDarkPaper)
                val previous = pageContent
                pendingStrokeBuffer.addAll(currentPageTarget().key, listOf(committed))
                val updated = previous.copy(strokes = previous.strokes + committed)
                pageContent = updated
                onContentMutated?.invoke(previous, updated)
            }
            activePoints.clear()
            predictedPoints.clear()
            clearLiveLayer()
        }
    }

    private fun flushPendingEraseSynchronously() {
        if (!eraseJobInFlight && !eraseFinishPending && pendingEraseSegments.isEmpty() &&
            inFlightEraseSegments.isEmpty() && pendingEraseSnapshot == null
        ) {
            return
        }
        eraseGestureGeneration++
        val remainingSegments = ArrayList<EraserSegment>(inFlightEraseSegments.size + pendingEraseSegments.size).apply {
            addAll(inFlightEraseSegments)
            addAll(pendingEraseSegments)
        }
        inFlightEraseSegments = emptyList()
        pendingEraseSegments.clear()
        eraseFinishPending = false
        eraseJobInFlight = false
        lastEraserPoint = null
        if (remainingSegments.isNotEmpty()) {
            val strokesSnapshot = pageContent.strokes
            val shapesSnapshot = pageContent.shapes
            val radius = toolConfig.eraserRadius
            val hlOnly = toolConfig.eraseHighlighterOnly
            val isDarkPaper = if (pdfBackgroundBitmap != null || currentPdfFile != null) pdfDarkMode else PaperColorPalette.isDarkPaper(paperColorHex)
            val spatialCandidateMask = if (strokesSnapshot.size >= 32) {
                val idx = ensureSpatialIndex(strokesSnapshot)
                var sMinX = remainingSegments[0].x0; var sMaxX = sMinX
                var sMinY = remainingSegments[0].y0; var sMaxY = sMinY
                for (seg in remainingSegments) {
                    if (seg.x0 < sMinX) sMinX = seg.x0
                    if (seg.x1 < sMinX) sMinX = seg.x1
                    if (seg.x0 > sMaxX) sMaxX = seg.x0
                    if (seg.x1 > sMaxX) sMaxX = seg.x1
                    if (seg.y0 < sMinY) sMinY = seg.y0
                    if (seg.y1 < sMinY) sMinY = seg.y1
                    if (seg.y0 > sMaxY) sMaxY = seg.y0
                    if (seg.y1 > sMaxY) sMaxY = seg.y1
                }
                val pad = radius + 8f
                idx.queryBoundsMask(sMinX - pad, sMinY - pad, sMaxX + pad, sMaxY + pad)
            } else {
                null
            }
            val result = if (toolConfig.eraserMode == EraserMode.PARTIAL) {
                InkGeometryEraser.erasePartialStrokes(
                    strokes = strokesSnapshot,
                    shapes = shapesSnapshot,
                    segments = remainingSegments,
                    radius = radius,
                    highlighterOnly = hlOnly,
                    isDarkPaper = isDarkPaper,
                    candidateMask = spatialCandidateMask
                )
            } else {
                InkGeometryEraser.eraseWholeStrokes(
                    strokes = strokesSnapshot,
                    shapes = shapesSnapshot,
                    segments = remainingSegments,
                    radius = radius,
                    highlighterOnly = hlOnly,
                    isDarkPaper = isDarkPaper,
                    candidateMask = spatialCandidateMask
                )
            }
            if (result.changed) {
                pageContent = pageContent.copy(strokes = result.strokes, shapes = result.shapes)
            }
        }
        val startSnap = pendingEraseSnapshot
        pendingEraseSnapshot = null
        if (startSnap != null && startSnap != pageContent) {
            onContentMutated?.invoke(startSnap, pageContent)
        }
    }

    private fun finalizeOrCancelPageTransientWorkBeforeSwitch() {
        finishStyleGesture(cancel = false)
        flushActiveWetInkSynchronously()

        if (isDraggingSelection || isScalingSelection) {
            isDraggingSelection = false
            isScalingSelection = false
            lassoBaseContent = null
            lassoSelectedContent = null
            lassoStartBounds = null
            lassoDragDx = 0f
            lassoDragDy = 0f
            lassoDragScale = 1f
            pendingLassoSnapshot?.let { orig ->
                pageContent = orig
            }
            pendingLassoSnapshot = null
        }
        cancelFloatingBlockAndImageDrags()

        flushPendingEraseSynchronously()
    }

    fun setPages(
        index: Int,
        lookup: (Int) -> PagePreviewData?,
        images: File?,
        jumpToken: Int = lastAppliedJumpToken
    ): Boolean {
        val lookupChanged = pageAt !== lookup
        pageAt = lookup
        imageDir = images
        val sheet = lookup(index) ?: run {
            lastSetPagesAccepted = false
            return false
        }
        val decision = PageJumpPolicy.decide(
            requestedIndex = index,
            requestedPageId = sheet.pageId,
            currentPageIndex = currentPageIndex,
            currentPageId = currentPageId,
            jumpToken = jumpToken,
            lastAppliedJumpToken = lastAppliedJumpToken
        )
        if (!PageJumpPolicy.shouldApplyContent(decision)) {
            lastSetPagesAccepted = false
            val activeSheet = lookup(currentPageIndex)
            if (activeSheet != null && activeSheet.pageId == currentPageId) {
                val latestPdf = activeSheet.pdfBitmap?.takeIf { !it.isRecycled }
                if ((latestPdf != null && latestPdf !== pdfBackgroundBitmap) ||
                    (pdfBackgroundBitmap?.isRecycled == true)
                ) {
                    pdfBackgroundBitmap = latestPdf
                    bgImageDirty = true
                }
            }
            if (lookupChanged) invalidate()
            return false
        }
        lastSetPagesAccepted = true
        val switchedSheet = decision == PageJumpAction.JUMP_AND_RESET || decision == PageJumpAction.REBIND_SHEET
        if (switchedSheet) {
            editingLockedPageId = null
            pendingFocusSync = false
            cancelPagePress()
            resetPdfTextGestureState()
            finalizeOrCancelPageTransientWorkBeforeSwitch()
            flushWetStrokesBeforeTransform()
            contentVersion = -1L
            if (capturedRegion != null || captureStart != null) {
                resetCaptureState()
                onCapturedRegionChanged?.invoke(null)
            }
            if (selectedImageId != null) {
                selectedImageId = null
                onImageSelected?.invoke(null)
            }
        }
        val pdfSourceChanged = currentPdfFile != sheet.pdfFile || currentPdfPageIndex != sheet.pdfPageIndex
        currentPageIndex = index
        currentPageId = sheet.pageId
        currentPdfFile = sheet.pdfFile
        currentPdfPageIndex = sheet.pdfPageIndex
        lastAppliedJumpToken = jumpToken
        configurePage(sheet.widthPt, sheet.heightPt, sheet.template, sheet.paperColorHex, sheet.pdfBitmap, images)
        if (pdfSourceChanged) {
            bgImageDirty = true
        }
        if (decision == PageJumpAction.JUMP_AND_RESET) {
            centerViewportPreservingZoom()
        } else if (lookupChanged || decision == PageJumpAction.REBIND_SHEET || pdfSourceChanged) {
            invalidate()
        }
        return true
    }

    private fun fitScale(w: Float, h: Float): Float =
        min((width - 48f).coerceAtLeast(100f) / w, (height - 48f).coerceAtLeast(100f) / h)

    private fun fillCurrentBounds(out: RectF): RectF {
        val scale = baseFitScale * viewScale
        out.set(panX, panY, panX + pageWidth * scale, panY + pageHeight * scale)
        return out
    }

    // Use the same geometry for drawing, hit testing and changing the active sheet.
    private fun fillNeighborBounds(from: RectF, sheet: PagePreviewData, step: Int, out: RectF): RectF {
        val scale = fitScale(sheet.widthPt, sheet.heightPt) * viewScale
        val w = sheet.widthPt * scale
        val h = sheet.heightPt * scale
        val x = when {
            !horizontal -> from.centerX() - w / 2
            step > 0 -> from.right + gap
            else -> from.left - gap - w
        }
        val y = when {
            horizontal -> from.centerY() - h / 2
            step > 0 -> from.bottom + gap
            else -> from.top - gap - h
        }
        out.set(x, y, x + w, y + h)
        return out
    }

    private inline fun visitNeighbors(visit: (Int, PagePreviewData, RectF) -> Unit) {
        for (step in -1..1 step 2) {
            var cur = fillCurrentBounds(scratchVisitA)
            var next = scratchVisitB
            var index = currentPageIndex
            while (true) {
                val start = if (horizontal) cur.left else cur.top
                val end = if (horizontal) cur.right else cur.bottom
                if (step < 0 && start <= gap) break
                if (step > 0 && end + gap >= (if (horizontal) width else height)) break
                index += step
                val sheet = pageAt(index) ?: break
                fillNeighborBounds(cur, sheet, step, next)
                visit(index, sheet, next)
                val tmp = cur
                cur = next
                next = tmp
            }
        }
    }

    private fun focusSheet(index: Int, sheet: PagePreviewData, bounds: RectF, deferComposeSync: Boolean = false) {
        finalizeOrCancelPageTransientWorkBeforeSwitch()
        flushWetStrokesBeforeTransform()
        editingLockedPageId = null
        currentPageIndex = index
        currentPageId = sheet.pageId
        currentPdfFile = sheet.pdfFile
        currentPdfPageIndex = sheet.pdfPageIndex
        contentVersion = -1L
        val zoom = viewScale
        configurePage(sheet.widthPt, sheet.heightPt, sheet.template, sheet.paperColorHex, sheet.pdfBitmap, imageDir)
        viewScale = zoom
        panX = bounds.left
        panY = bounds.top
        pageContent = pendingStrokeBuffer.mergeForPage(currentPageTarget().key, sheet.content)
        activeSelection = SelectionSet()
        selectedBlockId = null
        if (selectedImageId != null) {
            selectedImageId = null
            onImageSelected?.invoke(null)
        }
        laserTrail.clear()
        if (deferComposeSync) {
            pendingFocusSync = true
            onScrollPageHint?.invoke(index)
        } else {
            pendingFocusSync = false
            onFocusPage(index, pageContent)
        }
        invalidate()
    }

    private fun focusAt(x: Float, y: Float): Boolean {
        if (fillCurrentBounds(scratchCurrentBounds).contains(x, y)) {
            flushPendingFocusSync()
            return true
        }
        visitNeighbors { index, sheet, bounds ->
            if (bounds.contains(x, y)) {
                focusSheet(index, sheet, bounds, deferComposeSync = false)
                return true
            }
        }
        return false
    }

    private fun hintScrollFrameVelocity(velocityPxPerSec: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setFrameContentVelocity(velocityPxPerSec.coerceAtLeast(0f))
        }
    }

    private fun moveViewport(
        dx: Float,
        dy: Float,
        allowEndOverscroll: Boolean = false,
        allowFocusSwitch: Boolean = true,
        invalidateView: Boolean = true
    ) {
        if (dx != 0f || dy != 0f) {
            flushWetStrokesBeforeTransform()
        }
        if (horizontal || viewScale > 1f) panX += dx
        if (!horizontal || viewScale > 1f) panY += dy
        // Rebase after crossing a seam, retaining all fractional movement and fling velocity.
        if (allowFocusSwitch) {
            val center = (if (horizontal) width else height) / 2f
            while (true) {
                val bounds = fillCurrentBounds(scratchMoveBounds)
                val start = if (horizontal) bounds.left else bounds.top
                val end = if (horizontal) bounds.right else bounds.bottom
                val step = when {
                    start > center + gap / 2 -> -1
                    end < center - gap / 2 -> 1
                    else -> break
                }
                val index = currentPageIndex + step
                val sheet = pageAt(index) ?: break
                val scrollingNow = isFingerSwipingPage || !panFlingScroller.isFinished
                focusSheet(
                    index,
                    sheet,
                    fillNeighborBounds(bounds, sheet, step, scratchFocusNeighbor),
                    deferComposeSync = scrollingNow
                )
            }
        }
        val unclampedPanX = panX
        val unclampedPanY = panY
        val bounds = fillCurrentBounds(scratchMoveBounds)
        val marginX = min(24f, (width - bounds.width()) / 2f).coerceAtLeast(0f)
        val marginY = min(24f, (height - bounds.height()) / 2f).coerceAtLeast(0f)
        val centerX = (width - bounds.width()) / 2f
        val centerY = (height - bounds.height()) / 2f
        if (!horizontal || currentPageIndex == 0) panX = min(panX, max(centerX, marginX))
        if (horizontal || currentPageIndex == 0) panY = min(panY, max(centerY, marginY))
        val isLastPage = pageAt(currentPageIndex + 1) == null
        val minPanX = min(centerX, 2 * centerX - marginX)
        val minPanY = min(centerY, 2 * centerY - marginY)
        if (!horizontal || isLastPage) panX = max(panX, minPanX)
        if (horizontal || isLastPage) panY = max(panY, minPanY)
        lastViewportClampedX = panX != unclampedPanX
        lastViewportClampedY = panY != unclampedPanY

        if (allowEndOverscroll && isLastPage) {
            val deltaTowardEnd = if (!horizontal) -dy else -dx
            val atEndEdge = if (!horizontal) panY <= minPanY + 1f else panX <= minPanX + 1f
            if (deltaTowardEnd > 0f && atEndEdge) {
                endOverscrollPx = (endOverscrollPx + deltaTowardEnd).coerceAtMost(pullAddThresholdPx * 1.35f)
                if (endOverscrollPx >= pullAddThresholdPx && !pullAddArmedHapticFired) {
                    pullAddArmedHapticFired = true
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            } else if (deltaTowardEnd < 0f && endOverscrollPx > 0f) {
                endOverscrollPx = (endOverscrollPx + deltaTowardEnd).coerceAtLeast(0f)
                if (endOverscrollPx < pullAddThresholdPx * 0.9f) {
                    pullAddArmedHapticFired = false
                }
            }
        } else if (!isLastPage) {
            endOverscrollPx = 0f
            pullAddArmedHapticFired = false
        }
        if (invalidateView) invalidate()
    }

    private fun isFastZoomScrollingNow(): Boolean {
        val isFlinging = !panFlingScroller.isFinished
        val isDragging = (isFingerSwipingPage && fingerMovedSignificantly) ||
            (isMultiTouchGesture && !scaleDetector.isInProgress)
        return ScrollRenderPolicy.isFastScrolling(
            isFlinging = isFlinging,
            flingVelocityPxPerSec = if (isFlinging) panFlingScroller.currVelocity else 0f,
            isDragging = isDragging,
            dragVelocityPxPerSec = currentDragVelocityPxPerSec,
            density = resources.displayMetrics.density
        )
    }

    private fun updateDragScrollVelocity(dx: Float, dy: Float, eventTimeMs: Long) {
        val dtMs = if (lastScrollMoveMs > 0L) (eventTimeMs - lastScrollMoveMs).coerceIn(4L, 100L) else 16L
        val instantVel = (hypot(dx, dy) * 1000f) / dtMs
        currentDragVelocityPxPerSec = currentDragVelocityPxPerSec * 0.45f + instantVel * 0.55f
        lastScrollMoveMs = eventTimeMs
        snapHandler.removeCallbacks(fastScrollSettleRunnable)
        val fastDragThreshold = ScrollRenderPolicy.FAST_DRAG_MIN_DP_PER_SEC * resources.displayMetrics.density.coerceAtLeast(1f)
        if (viewScale > ScrollRenderPolicy.CRISP_RASTER_MAX_SCALE && currentDragVelocityPxPerSec >= fastDragThreshold) {
            snapHandler.postDelayed(fastScrollSettleRunnable, 120L)
        }
    }

    private fun clearDragScrollVelocity() {
        currentDragVelocityPxPerSec = 0f
        lastScrollMoveMs = 0L
        snapHandler.removeCallbacks(fastScrollSettleRunnable)
    }

    private fun stopPanFling() {
        panFlingScroller.forceFinished(true)
        wasFlinging = false
        clearDragScrollVelocity()
    }

    override fun computeScroll() {
        if (panFlingScroller.computeScrollOffset()) {
            val wasAlreadyFlinging = wasFlinging
            wasFlinging = true
            val x = panFlingScroller.currX
            val y = panFlingScroller.currY
            val dx = (x - lastFlingX).toFloat()
            val dy = (y - lastFlingY).toFloat()
            moveViewport(dx, dy, invalidateView = false)
            lastFlingX = x
            lastFlingY = y
            val minVel = 60f * resources.displayMetrics.density
            val velocity = panFlingScroller.currVelocity
            val shouldStop = PageFlingPolicy.shouldStopFling(
                dx = dx,
                dy = dy,
                clampedX = lastViewportClampedX,
                clampedY = lastViewportClampedY,
                horizontal = horizontal,
                zoomedIn = viewScale > 1.001f,
                wasAlreadyFlinging = wasAlreadyFlinging,
                currVelocityPxPerSec = velocity,
                minVelocityPxPerSec = minVel
            )
            if (shouldStop) {
                stopPanFling()
                wasFastScrollProxyActive = false
                flushPendingFocusSync()
                invalidate()
            } else {
                hintScrollFrameVelocity(velocity)
                postInvalidateOnAnimation()
            }
        } else if (wasFlinging) {
            wasFlinging = false
            clearDragScrollVelocity()
            wasFastScrollProxyActive = false
            flushPendingFocusSync()
            invalidate()
        }
    }

    private fun resetForNewSession() {
        finalizeOrCancelPageTransientWorkBeforeSwitch()
        flushWetStrokesBeforeTransform()
        stopPanFling()
        cancelPagePress()
        resetPdfTextGestureState()
        currentPageId = null
        currentPageIndex = 0
        lastAppliedJumpToken = 0
        lastSetPagesAccepted = false
        editingLockedPageId = null
        pendingFocusSync = false
        pageContent = PageContent()
        contentVersion = -1L
        pdfBackgroundBitmap = null
        currentPdfFile = null
        currentPdfPageIndex = null
        activeSelection = SelectionSet()
        selectedBlockId = null
        selectedImageId = null
        resetCaptureState()
        laserTrail.clear()
        pendingStrokeBuffer.clearAll()
        pageSheetNodes.clear()
        tileTrackedPages.clear()
        bgImageDirty = true
        invalidate()
    }

    fun applySavedZoomForSession(sessionKey: String, zoomPercent: Int) {
        if (sessionKey.isEmpty() || sessionKey == appliedSessionKey) return
        val switchingSession = appliedSessionKey != null
        appliedSessionKey = sessionKey
        if (switchingSession) {
            resetForNewSession()
        }
        viewScale = zoomPercent.coerceIn(60, 500) / 100f
        if (width > 0 && height > 0) {
            centerViewportPreservingZoom()
        }
    }

    private fun centerViewportPreservingZoom() {
        stopPanFling()
        if (width <= 0 || height <= 0) return
        baseFitScale = fitScale(pageWidth, pageHeight)
        val drawnW = pageWidth * baseFitScale * viewScale
        val drawnH = pageHeight * baseFitScale * viewScale
        panX = (width - drawnW) * 0.5f
        panY = if (drawnH > height) 24f else (height - drawnH) * 0.5f
        invalidate()
    }

    fun resetZoom() {
        stopPanFling()
        recomputeFitTransform(resetZoom = true)
        onZoomChanged?.invoke(100)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            recomputeFitTransform(resetZoom = false)
            centerViewportPreservingZoom()
        }
    }

    private fun clearLiveLayer() {
        liveVectorPath.rewind()
        predictedPoints.clear()
        hasLiveLayerInk = false
        lastLivePoint = null
        liveSegmentCount = 0
        liveSmoothX = 0f
        liveSmoothY = 0f
        liveSmoothPressure = 0.5f
        liveSmoothRadius = 1f
        liveSmoothVel = 0f
    }

    private fun rebuildLiveLayerFromActivePoints(effectiveTool: ToolType, isDarkPaper: Boolean) {
        clearLiveLayer()
        if (activePoints.isEmpty()) return
        val firstPt = activePoints[0]
        lastLivePoint = firstPt
        configureLivePaint(effectiveTool, isDarkPaper)
        liveSmoothX = firstPt.x
        liveSmoothY = firstPt.y
        liveSmoothPressure = firstPt.pressure
        liveSmoothVel = 0f
        liveSegmentCount = 0
        if (liveStrokeIsCenterline) {
            liveVectorPath.moveTo(firstPt.x, firstPt.y)
        } else {
            liveSmoothRadius = StrokeSmoother.computeSegmentRadius(
                baseWidth = toolConfig.strokeWidth,
                toolType = effectiveTool,
                pressure = firstPt.pressure,
                velocityPxPerMs = 0f,
                pressureSensitivity = toolConfig.pressureSensitivity
            )
            liveVectorPath.addCircle(firstPt.x, firstPt.y, max(0.8f, liveSmoothRadius), Path.Direction.CW)
        }
        hasLiveLayerInk = true
        for (i in 1 until activePoints.size) {
            appendLiveSample(activePoints[i], effectiveTool)
        }
    }

    private fun configureLivePaint(tool: ToolType, isDarkPaper: Boolean) {
        val effectiveOpacity = if (tool == ToolType.PENCIL) toolConfig.opacity * 0.86f else toolConfig.opacity
        val baseArgb = toolConfig.colorArgb.toInt()
        val baseAlpha = (baseArgb ushr 24) and 0xFF
        val combinedAlpha = (baseAlpha * effectiveOpacity.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        val colorInt = (combinedAlpha shl 24) or (baseArgb and 0x00FFFFFF)

        liveStrokeIsCenterline = tool == ToolType.BALLPOINT || tool == ToolType.HIGHLIGHTER
        liveStrokeIsMultiply = tool == ToolType.HIGHLIGHTER && !isDarkPaper

        liveVectorPaint.reset()
        liveVectorPaint.isAntiAlias = true
        liveVectorPaint.color = colorInt
        if (liveStrokeIsMultiply) {
            liveVectorPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        }
        if (liveStrokeIsCenterline) {
            liveVectorPaint.style = Paint.Style.STROKE
            liveVectorPaint.strokeWidth = toolConfig.strokeWidth
            liveVectorPaint.strokeCap = Paint.Cap.ROUND
            liveVectorPaint.strokeJoin = Paint.Join.ROUND
        } else {
            liveVectorPaint.style = Paint.Style.FILL
        }
    }

    private fun recomputeFitTransform(resetZoom: Boolean) {
        if (width <= 0 || height <= 0) return
        baseFitScale = fitScale(pageWidth, pageHeight)
        if (resetZoom) {
            viewScale = 1f
            val drawnW = pageWidth * baseFitScale
            val drawnH = pageHeight * baseFitScale
            panX = (width - drawnW) * 0.5f
            panY = (height - drawnH) * 0.5f
        }
    }

    private fun updateMatrices() {
        val totalScale = baseFitScale * viewScale
        drawMatrix.reset()
        drawMatrix.postScale(totalScale, totalScale)
        drawMatrix.postTranslate(panX, panY)
        drawMatrix.invert(inverseMatrix)
    }

    private fun updateWetMaskPath() {
        val wetView = inProgressStrokesView ?: return
        wetMaskPath.rewind()
        wetMaskPath.addRect(0f, 0f, pageWidth, pageHeight, Path.Direction.CW)
        wetMaskPath.transform(drawMatrix)
        // InProgressStrokesView.maskPath defines the region NOT to draw in (exclusion mask),
        // so invert against the overlay bounds to clip wet strokes cleanly to the paper sheet.
        val overlayW = wetView.width.toFloat().coerceAtLeast(width.toFloat())
        val overlayH = wetView.height.toFloat().coerceAtLeast(height.toFloat())
        if (overlayW > 0f && overlayH > 0f) {
            wetMaskPath.fillType = Path.FillType.INVERSE_WINDING
            wetView.maskPath = wetMaskPath
        } else {
            wetView.maskPath = null
        }
    }

    private fun screenToPage(sx: Float, sy: Float): Pair<Float, Float> {
        updateMatrices()
        screenToPageScratch[0] = sx
        screenToPageScratch[1] = sy
        inverseMatrix.mapPoints(screenToPageScratch)
        return screenToPageScratch[0] to screenToPageScratch[1]
    }

    private fun screenToPageX(sx: Float, sy: Float): Float {
        updateMatrices()
        screenToPageScratch[0] = sx
        screenToPageScratch[1] = sy
        inverseMatrix.mapPoints(screenToPageScratch)
        return screenToPageScratch[0]
    }

    private fun screenToPageY(sx: Float, sy: Float): Float {
        updateMatrices()
        screenToPageScratch[0] = sx
        screenToPageScratch[1] = sy
        inverseMatrix.mapPoints(screenToPageScratch)
        return screenToPageScratch[1]
    }

    private fun ensureSpatialIndex(strokes: List<InkStroke>): StrokeSpatialIndex {
        if (indexedStrokesRef !== strokes) {
            strokeSpatialIndex.build(strokes)
            indexedStrokesRef = strokes
        }
        return strokeSpatialIndex
    }

    private fun renderCommittedPageVector(
        canvas: Canvas,
        isDarkPaper: Boolean,
        strokeToScreenMatrix: Matrix = identityMatrix,
        viewportBounds: RectF? = null,
        skipPaperBackground: Boolean = false
    ) {
        if (!skipPaperBackground) {
            val pdf = pdfBackgroundBitmap
            if (pdf != null && !pdf.isRecycled) {
                canvas.drawColor(if (pdfDarkMode) com.noteit.app.pdf.PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE)
                canvas.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), pdfDisplayPaint)
            } else {
                PageTemplateRenderer.drawTemplate(canvas, pageWidth, pageHeight, paperTemplate, paperColorHex, fontTag = themeFontTag)
            }
        }
        StrokeCanvasRenderer.renderPageContent(
            canvas = canvas,
            content = pageContent,
            imageDir = imageDir,
            isDarkPaper = isDarkPaper,
            strokeToScreenMatrix = strokeToScreenMatrix,
            viewportBounds = viewportBounds,
            fontTag = themeFontTag
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun drawChunkedPageLayers(
        canvas: Canvas,
        isDarkPaper: Boolean,
        totalScale: Float,
        skipPaperBackground: Boolean = false
    ) {
        val w = ceil(pageWidth).toInt().coerceAtLeast(1)
        val h = ceil(pageHeight).toInt().coerceAtLeast(1)
        renderNodeScaleMatrix.setScale(totalScale, totalScale)

        // 1. Background + PDF + images + Notion blocks
        // Ordinary pen strokes must never re-record the background layer.
        val bgNode = backgroundLayerNode ?: return
        if (!skipPaperBackground || pageContent.images.isNotEmpty() || pageContent.blocks.isNotEmpty()) {
            val bgInvalid = bgImageDirty || !bgNode.hasDisplayList() ||
                recordedBgWidth != w || recordedBgHeight != h ||
                recordedBgTemplate != paperTemplate || recordedBgColorHex != paperColorHex ||
                recordedBgPdf !== pdfBackgroundBitmap ||
                recordedBgImages != pageContent.images || recordedBgBlocks != pageContent.blocks ||
                recordedBgDark != isDarkPaper || recordedBgPdfDarkMode != pdfDarkMode ||
                recordedBgSkipPaper != skipPaperBackground || recordedBgFontTag != themeFontTag
            if (bgInvalid) {
                bgNode.setPosition(0, 0, w, h)
                bgNode.clipToBounds = true
                val c = bgNode.beginRecording(w, h)
                try {
                    if (!skipPaperBackground) {
                        val pdf = pdfBackgroundBitmap
                        if (pdf != null && !pdf.isRecycled) {
                            c.drawColor(if (pdfDarkMode) com.noteit.app.pdf.PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE)
                            c.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), pdfDisplayPaint)
                        } else {
                            PageTemplateRenderer.drawTemplate(c, pageWidth, pageHeight, paperTemplate, paperColorHex, fontTag = themeFontTag)
                        }
                    }
                    val dir = imageDir
                    if (dir != null) {
                        pageContent.images.forEach { img -> StrokeCanvasRenderer.drawImage(c, img, dir) }
                    }
                    pageContent.blocks.forEach { block -> StrokeCanvasRenderer.drawBlock(c, block, isDarkPaper, fontTag = themeFontTag) }
                } finally {
                    bgNode.endRecording()
                }
                bgImageDirty = false
                recordedBgWidth = w
                recordedBgHeight = h
                recordedBgTemplate = paperTemplate
                recordedBgColorHex = paperColorHex
                recordedBgPdf = pdfBackgroundBitmap
                recordedBgImages = pageContent.images
                recordedBgBlocks = pageContent.blocks
                recordedBgDark = isDarkPaper
                recordedBgPdfDarkMode = pdfDarkMode
                recordedBgSkipPaper = skipPaperBackground
                recordedBgFontTag = themeFontTag
            }
            canvas.drawRenderNode(bgNode)
        }

        // 2. Partition strokes preserving relative order (highlighters beneath shapes & ink)
        val allStrokes = pageContent.strokes
        if (partitionedStrokes !== allStrokes) {
            highlighters.clear()
            regularInk.clear()
            regularInk.ensureCapacity(allStrokes.size)
            for (i in allStrokes.indices) {
                val s = allStrokes[i]
                if (s.toolType == ToolType.HIGHLIGHTER) highlighters.add(s) else regularInk.add(s)
            }
            partitionedStrokes = allStrokes
            strokeGeneration++
        }
        syncAndDrawStrokeChunks(canvas, highlighterChunkNodes, highlighters, isDarkPaper, w, h, "NoteItHl")

        // 3. Shapes layer
        val shNode = shapesLayerNode ?: return
        val shapesInvalid = !shNode.hasDisplayList() ||
            recordedShapesWidth != w || recordedShapesHeight != h ||
            recordedShapesList != pageContent.shapes
        if (shapesInvalid) {
            shNode.setPosition(0, 0, w, h)
            shNode.clipToBounds = true
            val c = shNode.beginRecording(w, h)
            try {
                pageContent.shapes.forEach { shape -> StrokeCanvasRenderer.drawShape(c, shape) }
            } finally {
                shNode.endRecording()
            }
            recordedShapesWidth = w
            recordedShapesHeight = h
            recordedShapesList = pageContent.shapes
        }
        canvas.drawRenderNode(shNode)

        // 4. Regular ink chunks (Fountain, Ballpoint, Brush, Pencil)
        syncAndDrawStrokeChunks(canvas, inkChunkNodes, regularInk, isDarkPaper, w, h, "NoteItInk")

        // 5. Text boxes layer
        val txNode = textLayerNode ?: return
        val textInvalid = !txNode.hasDisplayList() ||
            recordedTextWidth != w || recordedTextHeight != h ||
            recordedTextList != pageContent.textBoxes ||
            recordedTextFontTag != themeFontTag
        if (textInvalid) {
            txNode.setPosition(0, 0, w, h)
            txNode.clipToBounds = true
            val c = txNode.beginRecording(w, h)
            try {
                pageContent.textBoxes.forEach { tb -> StrokeCanvasRenderer.drawTextBox(c, tb, fontTag = themeFontTag) }
            } finally {
                txNode.endRecording()
            }
            recordedTextWidth = w
            recordedTextHeight = h
            recordedTextList = pageContent.textBoxes
            recordedTextFontTag = themeFontTag
        }
        canvas.drawRenderNode(txNode)

    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun syncAndDrawStrokeChunks(
        canvas: Canvas,
        chunks: MutableList<StrokeChunkNode>,
        strokes: List<InkStroke>,
        isDarkPaper: Boolean,
        w: Int,
        h: Int,
        labelPrefix: String
    ) {
        if (strokes.isEmpty()) {
            for (c in chunks) c.node.discardDisplayList()
            chunks.clear()
            return
        }

        val existingCompatible = ArrayList<StrokeChunkNode>(chunks.size)
        val existingSlices = ArrayList<List<InkStroke>>(chunks.size)
        for (entry in chunks) {
            val usable = entry.node.hasDisplayList() &&
                entry.recordedDark == isDarkPaper &&
                entry.recordedWidth == w &&
                entry.recordedHeight == h &&
                entry.recordedStrokes.isNotEmpty()
            if (usable) {
                existingCompatible.add(entry)
                existingSlices.add(entry.recordedStrokes)
            } else {
                entry.node.discardDisplayList()
            }
        }

        val ops = StrokeChunkReconciler.plan(existingSlices, strokes, STROKE_CHUNK_SIZE)
        val reusedIndices = BooleanArray(existingCompatible.size)
        val nextChunks = ArrayList<StrokeChunkNode>(ops.size)
        var labelSeq = existingCompatible.size

        for (op in ops) {
            when (op) {
                is ChunkSyncOp.Reuse -> {
                    val entry = existingCompatible[op.existingIndex]
                    reusedIndices[op.existingIndex] = true
                    entry.verifiedGeneration = strokeGeneration
                    nextChunks.add(entry)
                }
                is ChunkSyncOp.Record -> {
                    val slice = strokes.subList(op.startIndex, op.endIndex).toList()
                    val node = RenderNode("$labelPrefix${labelSeq++}")
                    node.setPosition(0, 0, w, h)
                    node.clipToBounds = true
                    val c = node.beginRecording(w, h)
                    try {
                        for (k in slice.indices) {
                            StrokeCanvasRenderer.drawStroke(
                                canvas = c,
                                stroke = slice[k],
                                isDarkPaper = isDarkPaper,
                                strokeToScreenMatrix = identityMatrix,
                                viewportBounds = null,
                                useInkRenderer = true
                            )
                        }
                    } finally {
                        node.endRecording()
                    }
                    val entry = StrokeChunkNode(node).apply {
                        recordedStrokes = slice
                        recordedDark = isDarkPaper
                        recordedWidth = w
                        recordedHeight = h
                        verifiedGeneration = strokeGeneration
                    }
                    nextChunks.add(entry)
                }
            }
        }

        for (i in existingCompatible.indices) {
            if (!reusedIndices[i]) {
                existingCompatible[i].node.discardDisplayList()
            }
        }
        chunks.clear()
        chunks.addAll(nextChunks)
        for (entry in chunks) {
            canvas.drawRenderNode(entry.node)
        }
    }

    var pdfTextOverlay: com.noteit.app.pdf.PdfTextOverlay? = null
        set(value) {
            if (field != value) {
                field = value
                if (value == null || !value.isSelection || value.rectangles.isEmpty()) {
                    pdfHandlesVisible = false
                    reportPdfAnchorIfChanged(null)
                }
                invalidate()
            }
        }
    var onPdfSelectionHandleDrag: ((isStartHandle: Boolean, normX: Float, normY: Float) -> Unit)? = null
    var onPdfLongPressDrag: ((normX: Float, normY: Float) -> Unit)? = null
    var onPdfSelectionDragStateChanged: ((dragging: Boolean) -> Unit)? = null
    var onPdfSelectionDismiss: (() -> Unit)? = null
    var onPdfSelectionAnchorChanged: ((RectF?) -> Unit)? = null

    private enum class PdfDragMode { NONE, START_HANDLE, END_HANDLE }

    private val pdfSearchMatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x77F59E0B
        style = Paint.Style.FILL
    }
    private val pdfSearchMatchBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD97706.toInt()
        style = Paint.Style.STROKE
    }
    private val pdfSearchOtherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44FFCA28
        style = Paint.Style.FILL
    }
    private val pdfSelectionFillPaint = Paint().apply {
        color = 0x472563EB
        style = Paint.Style.FILL
    }
    private val pdfHandleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2563EB.toInt()
        style = Paint.Style.FILL
    }
    private val pdfHandleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * context.resources.displayMetrics.density
    }
    private val pdfTextHighlightRect = RectF()
    private val pdfHandlePath = Path()
    private val pdfHandlePt = FloatArray(2)
    private val pdfAnchorScratch = RectF()
    private val pdfHandleRectScratch = RectF()

    private var pdfDragMode = PdfDragMode.NONE
    private var pdfDragFingerOffsetY = 0f
    private var pdfLongPressDragActive = false
    private var lastLongPressViewX = 0f
    private var lastLongPressViewY = 0f
    private var pdfHandlesVisible = false
    private var pdfStartHandleX = 0f
    private var pdfStartHandleY = 0f
    private var pdfStartLineCenterY = 0f
    private var pdfEndHandleX = 0f
    private var pdfEndHandleY = 0f
    private var pdfEndLineCenterY = 0f
    private val lastReportedAnchor = RectF()
    private var hasReportedAnchor = false

    private fun reportPdfAnchorIfChanged(anchor: RectF?) {
        if (anchor == null) {
            if (hasReportedAnchor) {
                hasReportedAnchor = false
                lastReportedAnchor.setEmpty()
                post { onPdfSelectionAnchorChanged?.invoke(null) }
            }
            return
        }
        val changed = !hasReportedAnchor ||
            abs(anchor.left - lastReportedAnchor.left) >= 2f ||
            abs(anchor.top - lastReportedAnchor.top) >= 2f ||
            abs(anchor.right - lastReportedAnchor.right) >= 2f ||
            abs(anchor.bottom - lastReportedAnchor.bottom) >= 2f
        if (changed) {
            hasReportedAnchor = true
            lastReportedAnchor.set(anchor)
            val copy = RectF(anchor)
            post { onPdfSelectionAnchorChanged?.invoke(copy) }
        }
    }

    private fun resetPdfTextGestureState() {
        val wasDragging = pdfDragMode != PdfDragMode.NONE || pdfLongPressDragActive
        pdfDragMode = PdfDragMode.NONE
        pdfLongPressDragActive = false
        consumedPagePress = false
        if (wasDragging) {
            onPdfSelectionDragStateChanged?.invoke(false)
        }
    }

    private fun drawPdfTeardropHandle(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        lineTopY: Float,
        isStart: Boolean,
        density: Float
    ) {
        val radius = 10f * density
        val caretStroke = 2f * density
        val prevWidth = pdfHandleFillPaint.strokeWidth
        pdfHandleFillPaint.strokeWidth = caretStroke
        canvas.drawLine(tipX, lineTopY, tipX, tipY, pdfHandleFillPaint)
        pdfHandleFillPaint.strokeWidth = prevWidth

        // Drop extends downward and leans slightly outward away from the selected text.
        val cx = if (isStart) tipX - radius else tipX + radius
        val cy = tipY + radius * 1.1f
        pdfHandlePath.rewind()
        if (isStart) {
            pdfHandlePath.moveTo(tipX, tipY)
            pdfHandlePath.cubicTo(tipX, tipY + radius * 0.65f, cx - radius, cy - radius * 0.9f, cx - radius, cy)
            pdfHandlePath.cubicTo(cx - radius, cy + radius * 0.62f, cx - radius * 0.55f, cy + radius, cx, cy + radius)
            pdfHandlePath.cubicTo(cx + radius * 0.58f, cy + radius, cx + radius, cy + radius * 0.55f, cx + radius, cy)
            pdfHandlePath.cubicTo(cx + radius, cy - radius * 0.55f, tipX, tipY + radius * 0.35f, tipX, tipY)
        } else {
            pdfHandlePath.moveTo(tipX, tipY)
            pdfHandlePath.cubicTo(tipX, tipY + radius * 0.65f, cx + radius, cy - radius * 0.9f, cx + radius, cy)
            pdfHandlePath.cubicTo(cx + radius, cy + radius * 0.62f, cx + radius * 0.55f, cy + radius, cx, cy + radius)
            pdfHandlePath.cubicTo(cx - radius * 0.58f, cy + radius, cx - radius, cy + radius * 0.55f, cx - radius, cy)
            pdfHandlePath.cubicTo(cx - radius, cy - radius * 0.55f, tipX, tipY + radius * 0.35f, tipX, tipY)
        }
        pdfHandlePath.close()
        canvas.drawPath(pdfHandlePath, pdfHandleFillPaint)
        canvas.drawPath(pdfHandlePath, pdfHandleStrokePaint)

        if (isStart) {
            pdfStartHandleX = cx
            pdfStartHandleY = cy
            pdfStartLineCenterY = (lineTopY + tipY) * 0.5f
        } else {
            pdfEndHandleX = cx
            pdfEndHandleY = cy
            pdfEndLineCenterY = (lineTopY + tipY) * 0.5f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(PaperColorPalette.NOTEBOOK_CANVAS_BG_COLOR_INT)
        if (currentPageId == null) return
        val isLastPage = pageAt(currentPageIndex + 1) == null
        val overscroll = if (isLastPage) endOverscrollPx else 0f
        val rubber = if (overscroll > 4f) {
            (overscroll * 0.28f).coerceAtMost(96f * resources.displayMetrics.density)
        } else 0f
        val rubberX = if (horizontal) -rubber else 0f
        val rubberY = if (!horizontal) -rubber else 0f

        canvas.save()
        if (rubber != 0f) {
            canvas.translate(rubberX, rubberY)
        }
        visitNeighbors { _, sheet, bounds -> drawAdjacentPageSheet(canvas, sheet, bounds) }
        updateMatrices()
        val isDarkPaper = if (pdfBackgroundBitmap != null || currentPdfFile != null) pdfDarkMode else PaperColorPalette.isDarkPaper(paperColorHex)

        canvas.save()
        canvas.concat(drawMatrix)

        canvas.clipRect(0f, 0f, pageWidth, pageHeight)

        if (pendingFocusSync && pageContent.isEmpty) {
            val latestSheet = pageAt(currentPageIndex)
            if (latestSheet != null && latestSheet.pageId == currentPageId && !latestSheet.content.isEmpty) {
                pageContent = pendingStrokeBuffer.mergeForPage(currentPageTarget().key, latestSheet.content)
            }
        }
        if (currentPdfFile != null && currentPdfPageIndex != null) {
            val latestPdfSheet = pageAt(currentPageIndex)
            if (latestPdfSheet != null && latestPdfSheet.pageId == currentPageId) {
                val latestPdf = latestPdfSheet.pdfBitmap?.takeIf { !it.isRecycled }
                if ((latestPdf != null && latestPdf !== pdfBackgroundBitmap) ||
                    (pdfBackgroundBitmap?.isRecycled == true)
                ) {
                    pdfBackgroundBitmap = latestPdf
                    bgImageDirty = true
                }
            }
        }
        // Draw committed page: use pre-rendered crisp page raster when clean & at fit zoom (or while
        // vector strokes are still loading) for instant 0-10 ms entry and locked 120 Hz scrolling;
        // switch seamlessly to resolution-independent chunked vector RenderNodes when zoomed in or editing.
        val totalScale = (baseFitScale * viewScale).coerceAtLeast(0.1f)
        val fastScrolling = isFastZoomScrollingNow()
        if (tryDrawActivePageFromRaster(canvas, fastScrolling)) {
            // Crisp pre-rendered page bitmap drawn in a single GPU quad blit.
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated &&
            backgroundLayerNode != null && shapesLayerNode != null && textLayerNode != null
        ) {
            if (!tryDrawActivePageFromPoolDuringScroll(canvas, isDarkPaper, totalScale, fastScrolling)) {
                wasFastScrollProxyActive = false
                val drewPdfTiles = tryDrawPdfBackgroundTiles(canvas, totalScale, fastScrolling)
                drawChunkedPageLayers(canvas, isDarkPaper, totalScale, skipPaperBackground = drewPdfTiles)
                if (showTileGridOverlay && !drewPdfTiles) {
                    drawVectorModeDebugBadge(canvas, totalScale)
                }
            }
        } else {
            wasFastScrollProxyActive = false
            val drewPdfTiles = tryDrawPdfBackgroundTiles(canvas, totalScale, fastScrolling)
            screenBoundsRect.set(0f, 0f, width.toFloat(), height.toFloat())
            inverseMatrix.mapRect(visiblePageRect, screenBoundsRect)
            renderNodeScaleMatrix.setScale(totalScale, totalScale)
            renderCommittedPageVector(canvas, isDarkPaper, renderNodeScaleMatrix, visiblePageRect, skipPaperBackground = drewPdfTiles)
        }

        pdfTextOverlay?.takeIf { it.pageId == currentPageId }?.let { overlay ->
            if (!overlay.isSelection) {
                for (r in overlay.secondaryRectangles) {
                    pdfTextHighlightRect.set(r.left * pageWidth, r.top * pageHeight, r.right * pageWidth, r.bottom * pageHeight)
                    canvas.drawRect(pdfTextHighlightRect, pdfSearchOtherPaint)
                }
                pdfSearchMatchBorderPaint.strokeWidth = 1.5f / totalScale
                for (r in overlay.rectangles) {
                    pdfTextHighlightRect.set(r.left * pageWidth, r.top * pageHeight, r.right * pageWidth, r.bottom * pageHeight)
                    canvas.drawRect(pdfTextHighlightRect, pdfSearchMatchPaint)
                    canvas.drawRect(pdfTextHighlightRect, pdfSearchMatchBorderPaint)
                }
            } else {
                for (r in overlay.rectangles) {
                    pdfTextHighlightRect.set(r.left * pageWidth, r.top * pageHeight, r.right * pageWidth, r.bottom * pageHeight)
                    canvas.drawRect(pdfTextHighlightRect, pdfSelectionFillPaint)
                }
            }
        }

        // Draw resolution-independent pure-vector live ink layer (silky 120Hz at any zoom!)
        val snapPreview = snappedPreviewShape
        if (snapPreview != null) {
            StrokeCanvasRenderer.drawShape(canvas, snapPreview)
        } else {
            if (hasLiveLayerInk) {
                if (liveStrokeIsCenterline && liveSegmentCount == 0) {
                    val prevStyle = liveVectorPaint.style
                    liveVectorPaint.style = Paint.Style.FILL
                    canvas.drawCircle(liveSmoothX, liveSmoothY, toolConfig.strokeWidth * 0.5f, liveVectorPaint)
                    liveVectorPaint.style = prevStyle
                } else {
                    canvas.drawPath(liveVectorPath, liveVectorPaint)
                }
            }
            // Draw ONLY the tiny 1-2 predicted tip segments from MotionEventPredictor
            val tipStart = lastLivePoint
            if (toolConfig.motionPredictionEnabled && tipStart != null && predictedPoints.isNotEmpty()) {
                val activeTool = latchedGestureTool ?: toolConfig.toolType
                var prev: StrokePoint = tipStart
                for (pt in predictedPoints) {
                    StrokeCanvasRenderer.drawLiveSegment(
                        canvas = canvas,
                        p0 = prev,
                        p1 = pt,
                        strokeWidth = toolConfig.strokeWidth,
                        colorArgb = toolConfig.colorArgb,
                        opacity = toolConfig.opacity,
                        toolType = activeTool,
                        pressureSensitivity = toolConfig.pressureSensitivity,
                        isDarkPaper = isDarkPaper
                    )
                    prev = pt
                }
            }
        }

        // Draw crisp page border
        canvas.drawRect(0f, 0f, pageWidth, pageHeight, pageBorderPaint)

        // Active Shape tool preview
        if (toolConfig.toolType == ToolType.SHAPE && activeShapeStart != null && activeShapeEnd != null) {
            val s = activeShapeStart!!
            val e = activeShapeEnd!!
            val previewShape = CanvasShape(
                id = "preview-shape",
                shapeType = toolConfig.shapeType,
                startX = s.first,
                startY = s.second,
                endX = e.first,
                endY = e.second,
                strokeColorArgb = toolConfig.colorArgb,
                fillColorArgb = if (toolConfig.shapeFillEnabled) applyAlpha(toolConfig.colorArgb, 0.22f) else null,
                strokeWidth = toolConfig.strokeWidth,
                opacity = toolConfig.opacity,
                dashed = toolConfig.shapeDashed
            )
            StrokeCanvasRenderer.drawShape(canvas, previewShape)
        }

        stylePoint?.let { (x, y) ->
            hoverInnerPaint.color = toolConfig.colorArgb.toInt()
            hoverInnerPaint.strokeWidth = 2f / totalScale
            canvas.drawCircle(x, y, StyleBrush.RADIUS, hoverInnerPaint)
        }

        // Eraser visual cursor
        lastEraserPoint?.let { (ex, ey) ->
            canvas.drawCircle(ex, ey, toolConfig.eraserRadius, eraserFillPaint)
            canvas.drawCircle(ex, ey, toolConfig.eraserRadius, eraserCursorPaint)
        }

        // Active Lasso polygon
        if (activeLassoPath.size >= 2) {
            val path = Path().apply {
                moveTo(activeLassoPath[0].first, activeLassoPath[0].second)
                for (i in 1 until activeLassoPath.size) {
                    lineTo(activeLassoPath[i].first, activeLassoPath[i].second)
                }
                close()
            }
            canvas.drawPath(path, lassoFillPaint)
            canvas.drawPath(path, lassoStrokePaint)
        }

        // Active Region Capture crop overlay (outer scrim + dashed border + L-shaped corner brackets)
        val capRect = when {
            captureStart != null && captureEnd != null -> {
                val s = captureStart!!
                val e = captureEnd!!
                RectF(min(s.first, e.first), min(s.second, e.second), max(s.first, e.first), max(s.second, e.second))
            }
            capturedRegion != null && !isDraggingCapturedRegion -> {
                val r = capturedRegion!!
                RectF(r.rectLeft, r.rectTop, r.rectLeft + r.widthPt, r.rectTop + r.heightPt)
            }
            else -> null
        }
        if (capRect != null && capRect.width() >= 2f && capRect.height() >= 2f) {
            canvas.drawRect(0f, 0f, pageWidth, capRect.top, captureScrimPaint)
            canvas.drawRect(0f, capRect.bottom, pageWidth, pageHeight, captureScrimPaint)
            canvas.drawRect(0f, capRect.top, capRect.left, capRect.bottom, captureScrimPaint)
            canvas.drawRect(capRect.right, capRect.top, pageWidth, capRect.bottom, captureScrimPaint)

            val scaleNorm = viewScale.coerceIn(0.6f, 3.5f)
            captureBorderPaint.strokeWidth = 2.6f / scaleNorm
            captureBracketPaint.strokeWidth = 5.5f / scaleNorm
            canvas.drawRect(capRect, captureBorderPaint)

            val arm = min(28f / scaleNorm, min(capRect.width(), capRect.height()) * 0.35f)
            // Top-left
            canvas.drawLine(capRect.left, capRect.top, capRect.left + arm, capRect.top, captureBracketPaint)
            canvas.drawLine(capRect.left, capRect.top, capRect.left, capRect.top + arm, captureBracketPaint)
            // Top-right
            canvas.drawLine(capRect.right, capRect.top, capRect.right - arm, capRect.top, captureBracketPaint)
            canvas.drawLine(capRect.right, capRect.top, capRect.right, capRect.top + arm, captureBracketPaint)
            // Bottom-left
            canvas.drawLine(capRect.left, capRect.bottom, capRect.left + arm, capRect.bottom, captureBracketPaint)
            canvas.drawLine(capRect.left, capRect.bottom, capRect.left, capRect.bottom - arm, captureBracketPaint)
            // Bottom-right
            canvas.drawLine(capRect.right, capRect.bottom, capRect.right - arm, capRect.bottom, captureBracketPaint)
            canvas.drawLine(capRect.right, capRect.bottom, capRect.right, capRect.bottom - arm, captureBracketPaint)
        }

        // Selection bounding box & scale handle (hidden here while GPU-dragging/scaling so it floats unclipped on top)
        if (!activeSelection.isEmpty && !isDraggingSelection && !isScalingSelection) {
            LassoGeometry.computeSelectionBounds(pageContent, activeSelection)?.let { box ->
                val rect = RectF(box.left, box.top, box.right, box.bottom)
                canvas.drawRoundRect(rect, 8f, 8f, selectionBoxPaint)
                val handleR = 14f / viewScale.coerceIn(0.6f, 3f)
                canvas.drawCircle(box.right, box.bottom, handleR, handleFillPaint)
                canvas.drawCircle(box.right, box.bottom, handleR, handleStrokePaint)
            }
        }

        // Selected Notion block outline & bottom-right resize handle
        selectedBlockId?.let { selId ->
            pageContent.blocks.firstOrNull { it.id == selId }?.let { blk ->
                val effH = LassoGeometry.effectiveBlockHeight(blk)
                val rect = RectF(blk.x - 4f, blk.y - 4f, blk.x + blk.width + 4f, blk.y + effH + 4f)
                canvas.drawRoundRect(rect, 18f, 18f, selectionBoxPaint)
                val handleR = 15f / viewScale.coerceIn(0.6f, 3f)
                canvas.drawCircle(rect.right, rect.bottom, handleR, handleFillPaint)
                canvas.drawCircle(rect.right, rect.bottom, handleR, handleStrokePaint)
            }
        }

        // Selected Image outline & 4 corner proportional resize handles
        selectedImageId?.let { selId ->
            pageContent.images.firstOrNull { it.id == selId }?.let { img ->
                val rect = RectF(img.x - 2f, img.y - 2f, img.x + img.width + 2f, img.y + img.height + 2f)
                canvas.drawRoundRect(rect, 8f, 8f, selectionBoxPaint)
                val handleR = 14f / viewScale.coerceIn(0.6f, 3f)
                val corners = arrayOf(
                    rect.left to rect.top,
                    rect.right to rect.top,
                    rect.left to rect.bottom,
                    rect.right to rect.bottom
                )
                for ((cx, cy) in corners) {
                    canvas.drawCircle(cx, cy, handleR, handleFillPaint)
                    canvas.drawCircle(cx, cy, handleR, handleStrokePaint)
                }
            }
        }

        // Fading Laser trail
        if (laserTrail.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            laserTrail.removeAll { now - it.createdAtMs > 950L }
            if (laserTrail.size >= 2) {
                for (i in 1 until laserTrail.size) {
                    val a = laserTrail[i - 1]
                    val b = laserTrail[i]
                    val age = (now - b.createdAtMs).toFloat() / 950f
                    val alpha = ((1f - age).coerceIn(0f, 1f) * 240).toInt()
                    laserPaint.color = Color.argb(alpha, 239, 68, 68)
                    laserPaint.strokeWidth = 10f * (1f - age * 0.5f)
                    canvas.drawLine(a.x, a.y, b.x, b.y, laserPaint)
                }
                val tip = laserTrail.last()
                laserPaint.style = Paint.Style.FILL
                laserPaint.color = Color.argb(230, 255, 255, 255)
                canvas.drawCircle(tip.x, tip.y, 7f, laserPaint)
                laserPaint.style = Paint.Style.STROKE
                laserPaint.color = Color.argb(200, 239, 68, 68)
                laserPaint.strokeWidth = 5f
                canvas.drawCircle(tip.x, tip.y, 11f, laserPaint)
            }
            if (laserTrail.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }

        canvas.restore()

        // Unclipped floating GPU-transformed lasso overlay so dragged handwriting never disappears
        // at page edges and glides smoothly over neighboring pages.
        val floatingSel = lassoSelectedContent
        val floatingBounds = lassoStartBounds
        if ((isDraggingSelection || isScalingSelection) && floatingSel != null && floatingBounds != null) {
            canvas.save()
            canvas.concat(drawMatrix)
            if (isDraggingSelection) {
                canvas.translate(lassoDragDx, lassoDragDy)
            } else {
                canvas.scale(lassoDragScale, lassoDragScale, scalePivotX, scalePivotY)
            }
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = floatingSel,
                imageDir = imageDir,
                isDarkPaper = isDarkPaper,
                strokeToScreenMatrix = renderNodeScaleMatrix,
                viewportBounds = null,
                fontTag = themeFontTag
            )
            val rect = RectF(floatingBounds.left, floatingBounds.top, floatingBounds.right, floatingBounds.bottom)
            canvas.drawRoundRect(rect, 8f, 8f, selectionBoxPaint)
            val handleR = 14f / viewScale.coerceIn(0.6f, 3f)
            canvas.drawCircle(floatingBounds.right, floatingBounds.bottom, handleR, handleFillPaint)
            canvas.drawCircle(floatingBounds.right, floatingBounds.bottom, handleR, handleStrokePaint)
            canvas.restore()
        }

        // Unclipped floating Notion block drag overlay so blocks glide smoothly across pages.
        val floatingBlkContent = floatingBlockContent
        val floatingBlkBounds = blockStartBounds
        if (isDraggingBlock && floatingBlkContent != null && floatingBlkBounds != null) {
            canvas.save()
            canvas.concat(drawMatrix)
            canvas.translate(blockDragDx, blockDragDy)
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = floatingBlkContent,
                imageDir = imageDir,
                isDarkPaper = isDarkPaper,
                strokeToScreenMatrix = renderNodeScaleMatrix,
                viewportBounds = null,
                fontTag = themeFontTag
            )
            val rect = RectF(
                floatingBlkBounds.left,
                floatingBlkBounds.top,
                floatingBlkBounds.right,
                floatingBlkBounds.bottom
            )
            canvas.drawRoundRect(rect, 12f, 12f, selectionBoxPaint)
            canvas.restore()
        }

        // Unclipped floating image drag overlay so images glide smoothly across pages.
        val floatingImgContent = floatingImageContent
        val floatingImgBounds = imageStartBounds
        if (isDraggingImage && floatingImgContent != null && floatingImgBounds != null) {
            canvas.save()
            canvas.concat(drawMatrix)
            canvas.translate(imageDragDx, imageDragDy)
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = floatingImgContent,
                imageDir = imageDir,
                isDarkPaper = isDarkPaper,
                strokeToScreenMatrix = renderNodeScaleMatrix,
                viewportBounds = null,
                fontTag = themeFontTag
            )
            val rect = RectF(
                floatingImgBounds.left,
                floatingImgBounds.top,
                floatingImgBounds.right,
                floatingImgBounds.bottom
            )
            canvas.drawRoundRect(rect, 8f, 8f, selectionBoxPaint)
            canvas.restore()
        }

        // Screen-space teardrop handles for active PDF text selection (constant dp size at any zoom, unclipped at edges).
        val activePdfOverlay = pdfTextOverlay
        if (activePdfOverlay != null &&
            activePdfOverlay.isSelection &&
            activePdfOverlay.pageId == currentPageId &&
            activePdfOverlay.rectangles.isNotEmpty()
        ) {
            val rects = activePdfOverlay.rectangles
            pdfAnchorScratch.set(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            for (r in rects) {
                pdfHandleRectScratch.set(r.left * pageWidth, r.top * pageHeight, r.right * pageWidth, r.bottom * pageHeight)
                drawMatrix.mapRect(pdfHandleRectScratch)
                pdfAnchorScratch.union(pdfHandleRectScratch)
            }
            val density = resources.displayMetrics.density
            val first = rects.first()
            pdfHandlePt[0] = first.left * pageWidth
            pdfHandlePt[1] = first.top * pageHeight
            drawMatrix.mapPoints(pdfHandlePt)
            val startTopY = pdfHandlePt[1]
            pdfHandlePt[0] = first.left * pageWidth
            pdfHandlePt[1] = first.bottom * pageHeight
            drawMatrix.mapPoints(pdfHandlePt)
            drawPdfTeardropHandle(canvas, pdfHandlePt[0], pdfHandlePt[1], startTopY, isStart = true, density = density)

            val last = rects.last()
            pdfHandlePt[0] = last.right * pageWidth
            pdfHandlePt[1] = last.top * pageHeight
            drawMatrix.mapPoints(pdfHandlePt)
            val endTopY = pdfHandlePt[1]
            pdfHandlePt[0] = last.right * pageWidth
            pdfHandlePt[1] = last.bottom * pageHeight
            drawMatrix.mapPoints(pdfHandlePt)
            drawPdfTeardropHandle(canvas, pdfHandlePt[0], pdfHandlePt[1], endTopY, isStart = false, density = density)

            pdfHandlesVisible = true
            reportPdfAnchorIfChanged(pdfAnchorScratch)
        } else {
            pdfHandlesVisible = false
            reportPdfAnchorIfChanged(null)
        }

        canvas.restore()

        // Lightweight S Pen hover cursor ring in screen space (follows across all pages, fades with AXIS_DISTANCE)
        if (showCustomHoverCursor && isStylusHovering && livePointerId == -1) {
            val density = resources.displayMetrics.density
            val distanceAlpha = (1f - (hoverDistance / 20f)).coerceIn(0.32f, 1f)
            val hoverRadiusPx = if (hoverIsEraser) {
                max(4f * density, toolConfig.eraserRadius * totalScale)
            } else if (toolConfig.toolType == ToolType.CHANGE_STYLE) {
                StyleBrush.RADIUS * totalScale
            } else {
                max(3f * density, toolConfig.strokeWidth * 0.5f * totalScale)
            }
            hoverOuterPaint.strokeWidth = 2.2f * density
            hoverInnerPaint.strokeWidth = 1.25f * density
            hoverOuterPaint.color = if (isDarkPaper) {
                Color.argb((distanceAlpha * 120).toInt(), 0, 0, 0)
            } else {
                Color.argb((distanceAlpha * 185).toInt(), 255, 255, 255)
            }
            hoverInnerPaint.color = if (hoverIsEraser) {
                Color.argb((distanceAlpha * 210).toInt(), 239, 68, 68)
            } else if (toolConfig.toolType.isDrawingTool) {
                val baseRgb = toolConfig.colorArgb.toInt() and 0x00FFFFFF
                Color.argb((distanceAlpha * 220).toInt(), (baseRgb shr 16) and 0xFF, (baseRgb shr 8) and 0xFF, baseRgb and 0xFF)
            } else {
                Color.argb((distanceAlpha * 190).toInt(), 79, 70, 229)
            }
            canvas.drawCircle(hoverScreenX, hoverScreenY, hoverRadiusPx, hoverOuterPaint)
            canvas.drawCircle(hoverScreenX, hoverScreenY, hoverRadiusPx, hoverInnerPaint)
            lastDrawnHoverX = hoverScreenX
            lastDrawnHoverY = hoverScreenY
        }

        if (overscroll >= pullAddShowPillThresholdPx) {
            val armed = overscroll >= pullAddThresholdPx
            val label = if (armed) {
                "+ Release to add ${paperTemplate.displayName} page"
            } else if (horizontal) {
                "Keep pulling left to add page…"
            } else {
                "Keep pulling up to add page…"
            }
            val progress = (overscroll / pullAddThresholdPx).coerceIn(0f, 1f)
            val padH = 18f * resources.displayMetrics.density
            val pillW = pullAddTextPaint.measureText(label) + padH * 2f
            val pillH = 38f * resources.displayMetrics.density
            val radius = pillH * 0.5f
            val pillCenterX = if (horizontal) {
                (width - rubber * 0.6f).coerceIn(pillW * 0.5f + 16f, width - pillW * 0.5f - 16f)
            } else {
                width * 0.5f
            }
            val pillCenterY = if (horizontal) {
                height * 0.5f
            } else {
                (height - max(pillH * 0.85f, rubber * 0.8f) - 48f * resources.displayMetrics.density)
                    .coerceAtLeast(pillH)
            }
            pullAddPillRect.set(
                pillCenterX - pillW * 0.5f,
                pillCenterY - pillH * 0.5f,
                pillCenterX + pillW * 0.5f,
                pillCenterY + pillH * 0.5f
            )
            pullAddBgPaint.color = if (armed) {
                Color.argb(245, 37, 99, 235)
            } else {
                Color.argb(190, 15, 23, 42)
            }
            canvas.drawRoundRect(pullAddPillRect, radius, radius, pullAddBgPaint)
            if (!armed && progress > 0.02f) {
                pullAddClipPath.rewind()
                pullAddClipPath.addRoundRect(pullAddPillRect, radius, radius, Path.Direction.CW)
                pullAddProgressRect.set(
                    pullAddPillRect.left,
                    pullAddPillRect.top,
                    pullAddPillRect.left + pillW * progress,
                    pullAddPillRect.bottom
                )
                pullAddProgressPaint.color = Color.argb(215, 37, 99, 235)
                canvas.save()
                canvas.clipPath(pullAddClipPath)
                canvas.drawRect(pullAddProgressRect, pullAddProgressPaint)
                canvas.restore()
            }
            pullAddTextPaint.color = Color.WHITE
            val fm = pullAddTextPaint.fontMetrics
            val baselineY = pillCenterY - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, pillCenterX, baselineY, pullAddTextPaint)
        }
    }

    private fun syncPdfTileMetadata(
        tileCache: PageTileCache,
        pageId: String
    ): Long {
        val pdfIdentity = pdfBackgroundBitmap?.let { System.identityHashCode(it) } ?: 0
        val pdfFilePath = currentPdfFile?.absolutePath
        val existing = tileTrackedPages[pageId]
        if (existing == null) {
            val epoch = ++tileNextEpoch
            tileCache.invalidatePage(pageId)
            tileTrackedPages[pageId] = PdfTileTrackedPageState(
                pdfFilePath = pdfFilePath,
                pdfPageIndex = currentPdfPageIndex,
                pdfIdentity = pdfIdentity,
                width = pageWidth,
                height = pageHeight,
                epoch = epoch
            )
            return epoch
        }

        val metadataChanged = existing.pdfFilePath != pdfFilePath ||
            existing.pdfPageIndex != currentPdfPageIndex ||
            (pdfFilePath == null && existing.pdfIdentity != pdfIdentity) ||
            existing.width != pageWidth ||
            existing.height != pageHeight

        if (metadataChanged) {
            val epoch = ++tileNextEpoch
            tileCache.invalidatePage(pageId)
            existing.pdfFilePath = pdfFilePath
            existing.pdfPageIndex = currentPdfPageIndex
            existing.pdfIdentity = pdfIdentity
            existing.width = pageWidth
            existing.height = pageHeight
            existing.epoch = epoch
        }
        return existing.epoch
    }

    private fun tryDrawPdfBackgroundTiles(
        canvas: Canvas,
        totalScale: Float,
        fastScrolling: Boolean = false
    ): Boolean {
        // Strict firewall: GPU tiles are strictly for hardware-accelerated screen display of static PDF backgrounds.
        if (!canvas.isHardwareAccelerated) return false
        val tileCache = pageTileCache ?: return false
        val pageId = currentPageId ?: return false
        val hasPdf = pdfBackgroundBitmap != null || (currentPdfFile != null && currentPdfPageIndex != null)
        if (!PageTileMath.shouldUseTiles(pageContent.strokes.size, hasPdf)) return false

        val tileDark = pdfDarkMode
        val zoomBucket = PageTileMath.selectZoomBucket(totalScale)
        val pageEpoch = syncPdfTileMetadata(tileCache, pageId)
        val generation = tileCache.updateActiveViewport(pageId, zoomBucket)

        screenBoundsRect.set(0f, 0f, width.toFloat(), height.toFloat())
        inverseMatrix.mapRect(visiblePageRect, screenBoundsRect)
        val visible = PageTileMath.visibleTiles(
            visLeftPt = visiblePageRect.left,
            visTopPt = visiblePageRect.top,
            visRightPt = visiblePageRect.right,
            visBottomPt = visiblePageRect.bottom,
            pageWidthPt = pageWidth,
            pageHeightPt = pageHeight,
            zoomBucket = zoomBucket
        )
        if (visible.isEmpty()) return false

        val (cols, rows) = PageTileMath.gridDimensions(pageWidth, pageHeight, zoomBucket)
        val spec = TileRenderSpec(
            pageId = pageId,
            pageWidthPt = pageWidth,
            pageHeightPt = pageHeight,
            contentVersion = pageEpoch,
            pdfFile = currentPdfFile,
            pdfPageIndex = currentPdfPageIndex,
            fallbackPdfBitmap = pdfBackgroundBitmap,
            pdfDarkMode = tileDark
        )
        val fallbackPdf = pdfBackgroundBitmap?.takeIf { !it.isRecycled }

        // Draw static PDF background tiles in exact integer screen pixels.
        canvas.save()
        canvas.concat(inverseMatrix)
        val pad = 4f * resources.displayMetrics.density
        for (coord in visible) {
            val bounds = PageTileMath.tileBounds(coord.col, coord.row, zoomBucket, pageWidth, pageHeight)
            val screenRect = PageTileMath.snapTileScreenRect(
                col = coord.col,
                row = coord.row,
                cols = cols,
                rows = rows,
                zoomBucket = zoomBucket,
                pageWidthPt = pageWidth,
                pageHeightPt = pageHeight,
                panX = panX,
                panY = panY,
                totalScale = totalScale
            )
            tileDstRect.set(screenRect.left, screenRect.top, screenRect.right, screenRect.bottom)
            val key = TileKey(pageId, zoomBucket, coord.col, coord.row, darkMode = tileDark)
            val hit = tileCache.getTile(key, pageEpoch)
            val debugState: Int
            if (hit != null) {
                tileSrcRect.set(0, 0, hit.bitmap.width, hit.bitmap.height)
                canvas.drawBitmap(hit.bitmap, tileSrcRect, tileDstRect, tileDrawPaint)
                debugState = 0
            } else {
                val fb = tileCache.findFallbackTile(
                    pageId = pageId,
                    targetBucket = zoomBucket,
                    targetBounds = bounds,
                    pageWidthPt = pageWidth,
                    pageHeightPt = pageHeight,
                    minVersion = pageEpoch,
                    darkMode = tileDark
                )
                if (fb != null) {
                    val (fbEntry, fbSrcF) = fb
                    tileFallbackSrc.set(
                        fbSrcF.left.toInt().coerceIn(0, fbEntry.bitmap.width),
                        fbSrcF.top.toInt().coerceIn(0, fbEntry.bitmap.height),
                        ceil(fbSrcF.right).toInt().coerceIn(0, fbEntry.bitmap.width),
                        ceil(fbSrcF.bottom).toInt().coerceIn(0, fbEntry.bitmap.height)
                    )
                    canvas.drawBitmap(fbEntry.bitmap, tileFallbackSrc, tileDstRect, tileDrawPaint)
                    debugState = 1
                } else if (fallbackPdf != null) {
                    val sx = fallbackPdf.width.toFloat() / pageWidth.coerceAtLeast(1f)
                    val sy = fallbackPdf.height.toFloat() / pageHeight.coerceAtLeast(1f)
                    tileFallbackSrc.set(
                        (bounds.left * sx).toInt().coerceIn(0, fallbackPdf.width),
                        (bounds.top * sy).toInt().coerceIn(0, fallbackPdf.height),
                        ceil(bounds.right * sx).toInt().coerceIn(0, fallbackPdf.width),
                        ceil(bounds.bottom * sy).toInt().coerceIn(0, fallbackPdf.height)
                    )
                    canvas.drawBitmap(fallbackPdf, tileFallbackSrc, tileDstRect, pdfTileFallbackPaint)
                    debugState = 1
                } else {
                    val bgColor = if (tileDark) com.noteit.app.pdf.PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE
                    val prevColor = tileDrawPaint.color
                    tileDrawPaint.color = bgColor
                    canvas.drawRect(tileDstRect, tileDrawPaint)
                    tileDrawPaint.color = prevColor
                    debugState = 2
                }
                if (ScrollRenderPolicy.shouldRequestPdfTiles(fastScrolling)) {
                    tileCache.requestTile(
                        key = key,
                        spec = spec,
                        generation = generation,
                        preferHardware = true,
                        onTileReady = { postInvalidateOnAnimation() }
                    )
                }
            }

            if (showTileGridOverlay) {
                val borderPaint = when (debugState) {
                    0 -> tileDebugHitPaint
                    1 -> tileDebugFallbackPaint
                    else -> tileDebugMissPaint
                }
                canvas.drawRect(
                    tileDstRect.left.toFloat(),
                    tileDstRect.top.toFloat(),
                    tileDstRect.right.toFloat(),
                    tileDstRect.bottom.toFloat(),
                    borderPaint
                )
                val label = "T(${coord.col},${coord.row}) ${zoomBucket}x"
                val textW = tileDebugTextPaint.measureText(label)
                val fm = tileDebugTextPaint.fontMetrics
                val badgeH = (fm.descent - fm.ascent) + pad
                val bx = tileDstRect.left + pad
                val by = tileDstRect.top + pad
                canvas.drawRoundRect(bx, by, bx + textW + pad * 2f, by + badgeH, 6f, 6f, tileDebugBadgeBgPaint)
                canvas.drawText(label, bx + pad, by + pad * 0.5f - fm.ascent, tileDebugTextPaint)
            }
        }
        canvas.restore()
        return true
    }

    private fun drawVectorModeDebugBadge(canvas: Canvas, totalScale: Float) {
        canvas.save()
        canvas.concat(inverseMatrix)
        val pad = 6f * resources.displayMetrics.density
        val label = "VECTOR (${pageContent.strokes.size} strokes) · ${(totalScale * 100f).toInt()}%"
        val textW = tileDebugTextPaint.measureText(label)
        val fm = tileDebugTextPaint.fontMetrics
        val bx = max(pad, panX + pad)
        val by = max(pad, panY + pad)
        val bh = (fm.descent - fm.ascent) + pad
        canvas.drawRoundRect(bx, by, bx + textW + pad * 2f, by + bh, 8f, 8f, tileDebugBadgeBgPaint)
        canvas.drawText(label, bx + pad, by + pad * 0.5f - fm.ascent, tileDebugTextPaint)
        canvas.restore()
    }

    private fun tryDrawActivePageFromRaster(canvas: Canvas, fastScrolling: Boolean): Boolean {
        if (pdfBackgroundBitmap != null || currentPdfFile != null) return false
        if (showTileGridOverlay) return false
        if (editingLockedPageId != null && editingLockedPageId == currentPageId) return false
        if (!activeSelection.isEmpty || selectedBlockId != null || selectedImageId != null ||
            floatingBlock != null || floatingImage != null || lastEraserPoint != null ||
            pendingStrokeBuffer.hasPendingForPage(currentPageTarget().key)
        ) {
            return false
        }
        val activeSheet = pageAt(currentPageIndex) ?: return false
        if (activeSheet.pageId != currentPageId) return false
        val raster = activeSheet.rasterBitmap?.takeIf { !it.isRecycled } ?: return false
        if (!PageRasterCache.canDrawOnCanvas(raster, canvas)) return false
        val contentPendingLoad = pageContent.isEmpty
        if (!ScrollRenderPolicy.allowRasterForActivePage(viewScale, contentPendingLoad, fastScrolling)) return false
        wasFastScrollProxyActive = viewScale > ScrollRenderPolicy.CRISP_RASTER_MAX_SCALE && !contentPendingLoad
        activeRasterRect.set(0f, 0f, pageWidth, pageHeight)
        canvas.drawBitmap(raster, null, activeRasterRect, pageRasterPaint)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun tryDrawActivePageFromPoolDuringScroll(
        canvas: Canvas,
        isDarkPaper: Boolean,
        totalScale: Float,
        fastScrolling: Boolean
    ): Boolean {
        if (showTileGridOverlay) return false
        if (editingLockedPageId != null && editingLockedPageId == currentPageId) return false
        val activelyScrolling = (isFingerSwipingPage && fingerMovedSignificantly) ||
            !panFlingScroller.isFinished ||
            (isMultiTouchGesture && !scaleDetector.isInProgress)
        if (!ScrollRenderPolicy.allowPooledNodeForActivePage(activelyScrolling, viewScale, fastScrolling) ||
            livePointerId != -1 || hasLiveLayerInk ||
            !activeSelection.isEmpty || selectedBlockId != null || selectedImageId != null
        ) {
            return false
        }
        val pageId = currentPageId ?: return false
        wasFastScrollProxyActive = viewScale > ScrollRenderPolicy.CRISP_RASTER_MAX_SCALE
        val activeSheet = PagePreviewData(
            pageId = pageId,
            widthPt = pageWidth,
            heightPt = pageHeight,
            template = paperTemplate,
            paperColorHex = paperColorHex,
            content = pageContent,
            pdfBitmap = pdfBackgroundBitmap
        )
        val pooled = getOrRecordPooledPageNode(activeSheet, isDarkPaper, totalScale)
        canvas.drawRenderNode(pooled.node)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getOrRecordPooledPageNode(
        sheet: PagePreviewData,
        isDark: Boolean,
        sheetScale: Float
    ): PooledPageSheetNode {
        val w = ceil(sheet.widthPt).toInt().coerceAtLeast(1)
        val h = ceil(sheet.heightPt).toInt().coerceAtLeast(1)
        val pdf = sheet.pdfBitmap?.takeIf { !it.isRecycled }
        val key = PageSheetRenderKey(
            pageId = sheet.pageId,
            widthInt = w,
            heightInt = h,
            template = sheet.template,
            paperColorHex = sheet.paperColorHex,
            pdfBitmapIdentity = pdf?.let { System.identityHashCode(it) } ?: 0,
            isDarkPaper = isDark,
            scaleBucket = PageSheetRenderKey.computeScaleBucket(sheetScale),
            themeFontTag = themeFontTag
        )
        val existing = pageSheetNodes.get(sheet.pageId)
        if (existing != null &&
            existing.node.hasDisplayList() &&
            existing.key == key &&
            existing.recordedImageGen == imageLoadedGeneration &&
            (existing.content === sheet.content || existing.content == sheet.content) &&
            (!existing.usedFallbackStrokes || existing.recordedWarmVersion == cacheWarmVersion)
        ) {
            return existing
        }

        val entry = existing ?: PooledPageSheetNode(
            RenderNode("NoteItSheet-${sheet.pageId}").apply {
                setUseCompositingLayer(true, null)
            }
        ).also {
            pageSheetNodes.put(sheet.pageId, it)
        }
        entry.node.setUseCompositingLayer(true, null)
        entry.node.setPosition(0, 0, w, h)
        entry.node.clipToBounds = true
        adjacentScaleMatrix.setScale(sheetScale, sheetScale)
        sheetRecordedFallback = false
        val c = entry.node.beginRecording(w, h)
        try {
            if (pdf != null) {
                c.drawColor(if (pdfDarkMode) com.noteit.app.pdf.PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE)
                sheetPdfRect.set(0f, 0f, sheet.widthPt, sheet.heightPt)
                c.drawBitmap(pdf, null, sheetPdfRect, pdfDisplayPaint)
            } else {
                PageTemplateRenderer.drawTemplate(c, sheet.widthPt, sheet.heightPt, sheet.template, sheet.paperColorHex, fontTag = themeFontTag)
            }
            StrokeCanvasRenderer.renderPageContent(
                canvas = c,
                content = sheet.content,
                imageDir = imageDir,
                isDarkPaper = isDark,
                strokeToScreenMatrix = adjacentScaleMatrix,
                viewportBounds = null,
                useInkRenderer = true,
                allowSyncNativeBuild = false,
                onNativeCacheMiss = onSheetNativeCacheMiss,
                fontTag = themeFontTag
            )
        } finally {
            entry.node.endRecording()
        }
        entry.key = key
        entry.content = sheet.content
        entry.usedFallbackStrokes = sheetRecordedFallback
        entry.recordedWarmVersion = cacheWarmVersion
        entry.recordedImageGen = imageLoadedGeneration
        return entry
    }

    private fun drawAdjacentPageSheet(canvas: Canvas, sheet: PagePreviewData, bounds: RectF) {
        val w = sheet.widthPt
        val h = sheet.heightPt
        canvas.save()
        canvas.translate(bounds.left, bounds.top)
        canvas.scale(bounds.width() / w, bounds.height() / h)
        canvas.clipRect(0f, 0f, w, h)
        val pdf = sheet.pdfBitmap?.takeIf { !it.isRecycled }
        val raster = if (pdf == null) sheet.rasterBitmap?.takeIf { !it.isRecycled } else null
        val isDark = if (pdf != null) pdfDarkMode else PaperColorPalette.isDarkPaper(sheet.paperColorHex)
        val sheetScale = (bounds.width() / w).coerceAtLeast(0.1f)

        if (raster != null && PageRasterCache.canDrawOnCanvas(raster, canvas)) {
            sheetRasterRect.set(0f, 0f, w, h)
            canvas.drawBitmap(raster, null, sheetRasterRect, pageRasterPaint)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated) {
            val pooled = getOrRecordPooledPageNode(sheet, isDark, sheetScale)
            canvas.drawRenderNode(pooled.node)
        } else {
            if (pdf != null) {
                canvas.drawColor(if (pdfDarkMode) com.noteit.app.pdf.PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE)
                sheetPdfRect.set(0f, 0f, w, h)
                canvas.drawBitmap(pdf, null, sheetPdfRect, pdfDisplayPaint)
            } else {
                PageTemplateRenderer.drawTemplate(canvas, w, h, sheet.template, sheet.paperColorHex, fontTag = themeFontTag)
            }
            adjacentScaleMatrix.setScale(sheetScale, sheetScale)
            val visLeft = ((0f - bounds.left) / sheetScale).coerceAtLeast(0f)
            val visTop = ((0f - bounds.top) / sheetScale).coerceAtLeast(0f)
            val visRight = ((width - bounds.left) / sheetScale).coerceAtMost(w)
            val visBottom = ((height - bounds.top) / sheetScale).coerceAtMost(h)
            sheetVisibleRect.set(visLeft, visTop, visRight, visBottom)
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = sheet.content,
                imageDir = imageDir,
                isDarkPaper = isDark,
                strokeToScreenMatrix = adjacentScaleMatrix,
                viewportBounds = sheetVisibleRect,
                allowSyncNativeBuild = false,
                fontTag = themeFontTag
            )
        }
        canvas.drawRect(0f, 0f, w, h, pageBorderPaint)
        canvas.restore()
    }

    private fun isPointOnNotionBlockOrHandle(px: Float, py: Float): Boolean {
        val currentSel = selectedBlockId?.let { id -> pageContent.blocks.firstOrNull { it.id == id } }
        if (currentSel != null) {
            val effH = LassoGeometry.effectiveBlockHeight(currentSel)
            val hx = currentSel.x + currentSel.width + 4f
            val hy = currentSel.y + effH + 4f
            if (hypot(px - hx, py - hy) <= 44f) return true
        }
        return LassoGeometry.hitTestBlock(pageContent.blocks, px, py) != null
    }

    private fun hitTestSelectedImageCorner(img: CanvasImage, px: Float, py: Float): Int {
        val hitR = 42f / viewScale.coerceIn(0.6f, 3f)
        val corners = arrayOf(
            img.x to img.y,
            (img.x + img.width) to img.y,
            img.x to (img.y + img.height),
            (img.x + img.width) to (img.y + img.height)
        )
        for (i in corners.indices) {
            if (hypot(px - corners[i].first, py - corners[i].second) <= hitR) return i
        }
        return -1
    }

    private fun isPointOnSelectedImageOrHandle(px: Float, py: Float): Boolean {
        val sel = selectedImageId?.let { id -> pageContent.images.firstOrNull { it.id == id } } ?: return false
        if (hitTestSelectedImageCorner(sel, px, py) >= 0) return true
        return px in sel.x..(sel.x + sel.width) && py in sel.y..(sel.y + sel.height)
    }

    private fun findStylusPointerIndex(event: MotionEvent): Int {
        for (i in 0 until event.pointerCount) {
            val tt = event.getToolType(i)
            if (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER) {
                return i
            }
        }
        return -1
    }

    private fun clearStylusHover() {
        if (isStylusHovering) {
            isStylusHovering = false
            lastDrawnHoverX = Float.NaN
            lastDrawnHoverY = Float.NaN
            if (showCustomHoverCursor) invalidate()
        }
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val tt = event.getToolType(0)
        if (tt != MotionEvent.TOOL_TYPE_STYLUS && tt != MotionEvent.TOOL_TYPE_ERASER) {
            if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
                clearStylusHover()
            }
            return super.onHoverEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val sx = event.x
                val sy = event.y
                val nextIsEraser = tt == MotionEvent.TOOL_TYPE_ERASER ||
                    (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0 ||
                    toolConfig.toolType == ToolType.ERASER
                val wasHovering = isStylusHovering
                val movedFromLastDraw = lastDrawnHoverX.isNaN() ||
                    lastDrawnHoverY.isNaN() ||
                    hypot(sx - lastDrawnHoverX, sy - lastDrawnHoverY) >= 0.75f
                val toolChanged = nextIsEraser != hoverIsEraser
                hoverScreenX = sx
                hoverScreenY = sy
                hoverDistance = event.getAxisValue(MotionEvent.AXIS_DISTANCE)
                    .takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
                hoverIsEraser = nextIsEraser
                isStylusHovering = true
                if (showCustomHoverCursor) {
                    if (!wasHovering) {
                        invalidate()
                    } else if (toolChanged || movedFromLastDraw) {
                        postInvalidateOnAnimation()
                    }
                }
                return true
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                clearStylusHover()
                return true
            }
        }
        return super.onHoverEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    var onPageHold: ((PagePress) -> Unit)? = null
    private var pendingPagePress: PagePress? = null
    private var consumedPagePress = false
    private val openPageMenu = Runnable {
        val press = pendingPagePress ?: return@Runnable
        pendingPagePress = null
        val show = onPageHold ?: return@Runnable
        if (!isAttachedToWindow || !hasWindowFocus() || currentPageId != press.pageId ||
            isMultiTouchGesture || fingerMovedSignificantly && isFingerSwipingPage ||
            fingerControllingImage && (imageGestureMoved || imageResizeCorner >= 0)) return@Runnable
        consumedPagePress = true
        lastLongPressViewX = press.viewX
        lastLongPressViewY = press.viewY
        pdfLongPressDragActive = false
        isFingerSwipingPage = false
        velocityTracker?.recycle()
        velocityTracker = null
        if (fingerControllingImage) {
            cancelFloatingBlockAndImageDrags()
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        flushPendingFocusSync()
        show(press)
    }

    private fun cancelPagePress() {
        if (pendingPagePress == null) return
        pendingPagePress = null
        removeCallbacks(openPageMenu)
    }

    private fun schedulePagePress(event: MotionEvent, x: Float, y: Float) {
        val id = currentPageId ?: return
        if (onPageHold == null || x !in 0f..pageWidth || y !in 0f..pageHeight) return
        val scale = (baseFitScale * viewScale).coerceAtLeast(0.01f)
        pendingPagePress = PagePress(id, x, y, event.x, event.y, 6f * resources.displayMetrics.density / scale)
        postDelayed(openPageMenu, ViewConfiguration.getLongPressTimeout().toLong())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

        if (action == MotionEvent.ACTION_DOWN) consumedPagePress = false
        pendingPagePress?.let { press ->
            val tool = event.getToolType(0)
            if (action != MotionEvent.ACTION_MOVE || event.pointerCount != 1 ||
                (tool != MotionEvent.TOOL_TYPE_FINGER && tool != MotionEvent.TOOL_TYPE_MOUSE) ||
                hypot(event.x - press.viewX, event.y - press.viewY) > viewConfig.scaledTouchSlop ||
                event.getTouchMajor(0) > PALM_TOUCH_MAJOR_DP * resources.displayMetrics.density) {
                cancelPagePress()
            }
        }

        // Immediately claim touch stream; keep unbuffered dispatch strictly for stylus so finger
        // scrolling retains Android's 120 Hz VSync-aligned MotionEvent resampling.
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            stopPanFling()
            parent?.requestDisallowInterceptTouchEvent(true)
            if (findStylusPointerIndex(event) >= 0) {
                runCatching { requestUnbufferedDispatch(event) }
            }
        }

        // Priority 1: Scan ALL pointers for S-Pen / stylus — even if palm is already resting on the screen!
        val stylusIndex = findStylusPointerIndex(event)
        if (stylusIndex >= 0) {
            lastStylusSeenTimeMs = SystemClock.uptimeMillis()
            val stylusAction = mapPointerAction(event, stylusIndex)
            val stylusPointerId = event.getPointerId(stylusIndex)

            if (stylusAction == MotionEvent.ACTION_DOWN) {
                clearStylusHover()
                if (pdfTextOverlay?.isSelection == true) {
                    onPdfSelectionDismiss?.invoke()
                }
                // Cancel any accidental palm/finger swipe or block drag when S-Pen touches down
                isFingerSwipingPage = false
                val onPage = focusAt(event.getX(stylusIndex), event.getY(stylusIndex))
                if (!onPage && toolConfig.toolType != ToolType.HAND) return true
                if (fingerControllingBlock || fingerControllingImage) {
                    cancelFloatingBlockAndImageDrags()
                }
                if (fingerDraggingCapturedRegion) {
                    fingerDraggingCapturedRegion = false
                    if (isDraggingCapturedRegion) {
                        isDraggingCapturedRegion = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                        onCaptureDragCancel?.invoke()
                    }
                }
                isMultiTouchGesture = false
                livePointerId = stylusPointerId
                val stylusToolType = event.getToolType(stylusIndex)
                val stylusEraserActive = stylusToolType == MotionEvent.TOOL_TYPE_ERASER ||
                    (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                val (spx, spy) = screenToPage(event.getX(stylusIndex), event.getY(stylusIndex))
                if (!stylusEraserActive && selectedImageId != null && isPointOnSelectedImageOrHandle(spx, spy)) {
                    stylusControllingImage = true
                    latchedGestureTool = null
                } else if (!stylusEraserActive && (toolConfig.toolType == ToolType.IMAGE || toolConfig.toolType == ToolType.HAND) &&
                    LassoGeometry.hitTestImage(pageContent.images, spx, spy) != null
                ) {
                    stylusControllingImage = true
                    latchedGestureTool = null
                } else {
                    stylusControllingImage = false
                    if (selectedImageId != null) {
                        selectedImageId = null
                        onImageSelected?.invoke(null)
                        invalidate()
                    }
                    latchedGestureTool = if (stylusEraserActive) ToolType.ERASER else toolConfig.toolType
                }
            }

            if (stylusPointerId == livePointerId || stylusAction == MotionEvent.ACTION_DOWN) {
                currentPointerScreenX = event.getX(stylusIndex)
                currentPointerScreenY = event.getY(stylusIndex)
                val (px, py) = screenToPage(currentPointerScreenX, currentPointerScreenY)
                if (stylusControllingImage) {
                    handleImageInteraction(stylusAction, px, py)
                    if (stylusAction == MotionEvent.ACTION_UP || stylusAction == MotionEvent.ACTION_CANCEL) {
                        stylusControllingImage = false
                        latchedGestureTool = null
                        livePointerId = -1
                    }
                    return true
                }
                val activeTool = latchedGestureTool ?: toolConfig.toolType
                if (activeTool.isDrawingTool && toolConfig.motionPredictionEnabled) {
                    motionPredictor?.record(event)
                }
                dispatchPointerToTool(event, stylusIndex, stylusAction, px, py, activeTool)
                if (stylusAction == MotionEvent.ACTION_UP || stylusAction == MotionEvent.ACTION_CANCEL) {
                    latchedGestureTool = null
                    livePointerId = -1
                }
                return true
            }
            return true
        }

        // If a stylus stroke is actively finishing with ACTION_CANCEL, close it cleanly & rollback any erase
        if (livePointerId != -1 && action == MotionEvent.ACTION_CANCEL) {
            cancelActiveStroke()
            return true
        }

        // Active PDF selection handle drag (allows 2nd finger to fall through to pinch-to-zoom).
        if (pdfDragMode != PdfDragMode.NONE) {
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                pdfDragMode = PdfDragMode.NONE
                onPdfSelectionDragStateChanged?.invoke(false)
            } else if (action == MotionEvent.ACTION_MOVE) {
                val (px, py) = screenToPage(event.x, event.y - pdfDragFingerOffsetY)
                if (pageWidth > 0f && pageHeight > 0f) {
                    onPdfSelectionHandleDrag?.invoke(
                        pdfDragMode == PdfDragMode.START_HANDLE,
                        (px / pageWidth).coerceIn(0f, 1f),
                        (py / pageHeight).coerceIn(0f, 1f)
                    )
                }
                return true
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pdfDragMode = PdfDragMode.NONE
                onPdfSelectionDragStateChanged?.invoke(false)
                return true
            }
        }

        // Continuous drag right after long-press extends the PDF text selection smoothly.
        if (consumedPagePress) {
            when (action) {
                MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                    if (!pdfLongPressDragActive &&
                        hypot(event.x - lastLongPressViewX, event.y - lastLongPressViewY) > viewConfig.scaledTouchSlop * 0.5f
                    ) {
                        pdfLongPressDragActive = true
                        onPdfSelectionDragStateChanged?.invoke(true)
                    }
                    if (pdfLongPressDragActive && pageWidth > 0f && pageHeight > 0f) {
                        val (px, py) = screenToPage(event.x, event.y)
                        onPdfLongPressDrag?.invoke(
                            (px / pageWidth).coerceIn(0f, 1f),
                            (py / pageHeight).coerceIn(0f, 1f)
                        )
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pdfLongPressDragActive) {
                        pdfLongPressDragActive = false
                        onPdfSelectionDragStateChanged?.invoke(false)
                    }
                    consumedPagePress = false
                }
            }
            return true
        }

        // Priority 2: Multi-touch pan and pinch-to-zoom
        if (event.pointerCount >= 2 || isMultiTouchGesture) {
            handleMultiTouch(event)
            return true
        }

        // Priority 3: Single non-stylus finger/mouse touch
        val pointerToolType = event.getToolType(0)
        val isMouse = pointerToolType == MotionEvent.TOOL_TYPE_MOUSE
        if (!isMouse) {
            val touchMajor = event.getTouchMajor(0)
            val palmThresholdPx = PALM_TOUCH_MAJOR_DP * resources.displayMetrics.density
            if (touchMajor > palmThresholdPx) return true // Ignore resting palm immediately

            val withinStylusGrace = lastStylusSeenTimeMs > 0L &&
                (SystemClock.uptimeMillis() - lastStylusSeenTimeMs) < STYLUS_LIFT_GRACE_MS
            if (withinStylusGrace && toolConfig.palmRejectionMode != PalmRejectionMode.OFF) {
                return true // Ignore accidental post-lift palm touch right after S Pen leaves screen
            }
        }

        // Check PDF selection teardrop handles before scrolling or drawing so dragging handles always works.
        if (action == MotionEvent.ACTION_DOWN && pdfHandlesVisible) {
            val density = resources.displayMetrics.density
            val hitRadius = 28f * density
            val dStart = hypot(event.x - pdfStartHandleX, event.y - pdfStartHandleY)
            val dEnd = hypot(event.x - pdfEndHandleX, event.y - pdfEndHandleY)
            val minDist = min(dStart, dEnd)
            if (minDist <= hitRadius) {
                val isStart = dStart <= dEnd
                pdfDragMode = if (isStart) PdfDragMode.START_HANDLE else PdfDragMode.END_HANDLE
                val targetLineCenterY = if (isStart) pdfStartLineCenterY else pdfEndLineCenterY
                pdfDragFingerOffsetY = (event.y - targetLineCenterY).coerceIn(0f, 36f * density)
                val haptic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    HapticFeedbackConstants.TEXT_HANDLE_MOVE
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                performHapticFeedback(haptic)
                onPdfSelectionDragStateChanged?.invoke(true)
                return true
            }
        }

        val allowNonStylusDrawing = toolConfig.palmRejectionMode == PalmRejectionMode.OFF ||
            (isMouse && toolConfig.palmRejectionMode != PalmRejectionMode.STYLUS_ONLY)
        val navigate = !allowNonStylusDrawing || toolConfig.toolType == ToolType.HAND
        if (action == MotionEvent.ACTION_DOWN) {
            clearStylusHover()
            val onPage = focusAt(event.x, event.y)
            if (!navigate && !onPage) return true
        }
        if (navigate) {
            currentPointerScreenX = event.x
            currentPointerScreenY = event.y
            val (px, py) = screenToPage(event.x, event.y)
            if (action == MotionEvent.ACTION_DOWN) {
                fingerControllingBlock = isPointOnNotionBlockOrHandle(px, py)
                fingerDraggingCapturedRegion = !fingerControllingBlock && isPointInCapturedRegion(px, py)
                fingerControllingImage = !fingerControllingBlock && !fingerDraggingCapturedRegion && isPointOnSelectedImageOrHandle(px, py)
                if (!fingerControllingBlock && !fingerDraggingCapturedRegion &&
                    (pointerToolType == MotionEvent.TOOL_TYPE_FINGER || pointerToolType == MotionEvent.TOOL_TYPE_MOUSE)
                ) {
                    schedulePagePress(event, px, py)
                }
            }
            if (fingerControllingBlock) {
                // Tap interacts immediately, drag scrolls page, long-press + drag moves block (including across pages)!
                handleBlockTool(event, action, px, py, fromFingerNavigate = true)
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    fingerControllingBlock = false
                }
                return true
            }
            if (fingerDraggingCapturedRegion) {
                handleCaptureTool(event, 0, action, px, py)
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    fingerDraggingCapturedRegion = false
                }
                return true
            }
            if (fingerControllingImage) {
                handleImageInteraction(action, px, py)
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    fingerControllingImage = false
                }
                return true
            }
            // Finger smoothly scrolls between pages (or pans when zoomed in) & selects/clears images or blocks on clean tap
            handleFingerNavigation(event, px, py)
            return true
        }

        // Finger drawing mode (PalmRejectionMode.OFF)
        if (action != MotionEvent.ACTION_DOWN && livePointerId == -1) return true
        if (action == MotionEvent.ACTION_DOWN) {
            latchedGestureTool = toolConfig.toolType
            livePointerId = event.getPointerId(0)
        }
        val activeTool = latchedGestureTool ?: toolConfig.toolType
        val (px, py) = screenToPage(event.x, event.y)
        dispatchPointerToTool(event, 0, action, px, py, activeTool)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            latchedGestureTool = null
            livePointerId = -1
        }
        return true
    }

    private fun mapPointerAction(event: MotionEvent, pointerIndex: Int): Int {
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> MotionEvent.ACTION_DOWN
            MotionEvent.ACTION_POINTER_DOWN -> if (event.actionIndex == pointerIndex) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == pointerIndex) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
            MotionEvent.ACTION_UP -> MotionEvent.ACTION_UP
            MotionEvent.ACTION_CANCEL -> MotionEvent.ACTION_CANCEL
            else -> MotionEvent.ACTION_MOVE
        }
    }

    private fun dispatchPointerToTool(
        event: MotionEvent,
        pointerIndex: Int,
        action: Int,
        px: Float,
        py: Float,
        effectiveTool: ToolType
    ) {
        currentPointerScreenX = event.getX(pointerIndex)
        currentPointerScreenY = event.getY(pointerIndex)
        if (action == MotionEvent.ACTION_DOWN &&
            (effectiveTool.isDrawingTool || effectiveTool == ToolType.ERASER || effectiveTool == ToolType.SHAPE)
        ) {
            // Warm GPU RenderNode chunks before pen-up so dense pages never switch mid-stroke.
            lockActivePageForEditing(invalidateIfNewlyLocked = (pdfBackgroundBitmap == null && currentPdfFile == null))
        }
        when (effectiveTool) {
            ToolType.HAND, ToolType.IMAGE -> handleFingerNavigation(event, px, py)
            ToolType.FOUNTAIN, ToolType.FOUNTAIN_SOFT, ToolType.BALLPOINT, ToolType.BRUSH, ToolType.PENCIL, ToolType.HIGHLIGHTER ->
                handleInkTool(event, pointerIndex, action, px, py, effectiveTool)
            ToolType.CHANGE_STYLE -> handleStyleTool(event, pointerIndex, action, px, py)
            ToolType.ERASER -> handleEraserTool(event, pointerIndex, action, px, py)
            ToolType.LASSO -> handleLassoTool(action, px, py)
            ToolType.CAPTURE -> handleCaptureTool(event, pointerIndex, action, px, py)
            ToolType.SHAPE -> handleShapeTool(action, px, py)
            ToolType.TEXT -> handleTextTool(action, px, py)
            ToolType.BLOCK -> handleBlockTool(event, action, px, py, fromFingerNavigate = false)
            ToolType.LASER -> handleLaserTool(action, px, py)
        }
    }

    private fun handleMultiTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (!isMultiTouchGesture) {
                clearStylusHover()
                cancelActiveStroke()
                stopPanFling()
                velocityTracker?.recycle()
                velocityTracker = null
                isFingerSwipingPage = false
                isMultiTouchGesture = true
            }
            clearDragScrollVelocity()
            lastScrollMoveMs = event.eventTime
            lastPanFocusX = focusX(event)
            lastPanFocusY = focusY(event)
        }

        scaleDetector.onTouchEvent(event)

        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount >= 2) {
            val fx = focusX(event)
            val fy = focusY(event)
            val dx = fx - lastPanFocusX
            val dy = fy - lastPanFocusY
            if (!scaleDetector.isInProgress) {
                updateDragScrollVelocity(dx, dy, event.eventTime)
            } else {
                clearDragScrollVelocity()
            }
            moveViewport(dx, dy, invalidateView = true)
            hintScrollFrameVelocity(hypot(dx, dy) * 120f)
            lastPanFocusX = fx
            lastPanFocusY = fy
        }

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            isMultiTouchGesture = false
            clearDragScrollVelocity()
            if (wasFastScrollProxyActive) {
                wasFastScrollProxyActive = false
                invalidate()
            }
        }
    }

    private fun handleFingerNavigation(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopPanFling()
                clearDragScrollVelocity()
                lastScrollMoveMs = event.eventTime
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }

                swipeStartX = event.x
                swipeStartY = event.y
                lastPanFocusX = event.x
                lastPanFocusY = event.y
                fingerMovedSignificantly = false
                isFingerSwipingPage = true
                endOverscrollPx = 0f
                pullAddArmedHapticFired = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isFingerSwipingPage) return
                velocityTracker?.addMovement(event)
                val totalDx = event.x - swipeStartX
                val totalDy = event.y - swipeStartY
                if (hypot(totalDx, totalDy) > 12f) {
                    fingerMovedSignificantly = true
                }

                if (fingerMovedSignificantly) {
                    val dx = event.x - lastPanFocusX
                    val dy = event.y - lastPanFocusY
                    updateDragScrollVelocity(dx, dy, event.eventTime)
                    moveViewport(dx, dy, allowEndOverscroll = true, invalidateView = true)
                    hintScrollFrameVelocity(hypot(dx, dy) * 120f)
                }
                lastPanFocusX = event.x
                lastPanFocusY = event.y
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000, viewConfig.scaledMaximumFlingVelocity.toFloat())
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val wasSwiping = isFingerSwipingPage
                isFingerSwipingPage = false
                clearDragScrollVelocity()

                val pulledPastEnd = endOverscrollPx >= pullAddThresholdPx && pageAt(currentPageIndex + 1) == null
                endOverscrollPx = 0f
                pullAddArmedHapticFired = false
                if (pulledPastEnd) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastAutoAddPageMs > 600L) {
                        lastAutoAddPageMs = now
                        flushPendingFocusSync()
                        onPullAddPage?.invoke(paperTemplate, paperColorHex)
                    }
                    invalidate()
                    return
                }

                if (!fingerMovedSignificantly) {
                    flushPendingFocusSync()
                    if (pdfTextOverlay?.isSelection == true) {
                        onPdfSelectionDismiss?.invoke()
                        invalidate()
                        return
                    }
                    // Tap on empty canvas clears selected Notion block outline
                    val hit = LassoGeometry.hitTestBlock(pageContent.blocks, px, py)
                    if (hit != null) {
                        if (LassoGeometry.isReferenceLinkBadgeHit(hit, px, py)) {
                            onReferenceLinkClicked?.invoke(hit.sourceNotebookId!!, hit.sourcePageIndex ?: 0)
                        } else {
                            val tabIdx = LassoGeometry.hitTestTabHeaderIndex(hit, px, py)
                            if (tabIdx != null) {
                                onToggleBlockTab?.invoke(hit.id, tabIdx)
                            } else if (LassoGeometry.isToggleHeaderHit(hit, px, py)) {
                                onToggleBlockExpand?.invoke(hit.id)
                            }
                        }
                    } else {
                        val hitImg = LassoGeometry.hitTestImage(pageContent.images, px, py)
                        if (hitImg != null) {
                            selectedImageId = hitImg.id
                            onImageSelected?.invoke(hitImg.id)
                            if (selectedBlockId != null) {
                                selectedBlockId = null
                                onBlockSelected?.invoke(null)
                            }
                        } else {
                            if (selectedBlockId != null) {
                                selectedBlockId = null
                                onBlockSelected?.invoke(null)
                            }
                            if (selectedImageId != null) {
                                selectedImageId = null
                                onImageSelected?.invoke(null)
                            }
                            val pid = currentPageId
                            if (pid != null && (pdfBackgroundBitmap != null || currentPdfFile != null) &&
                                pageWidth > 0f && pageHeight > 0f
                            ) {
                                val normX = (px / pageWidth).coerceIn(0f, 1f)
                                val normY = (py / pageHeight).coerceIn(0f, 1f)
                                onPdfPageTap?.invoke(pid, normX, normY)
                            }
                        }
                    }
                    invalidate()
                } else if (wasSwiping && hypot(vx, vy) >= viewConfig.scaledMinimumFlingVelocity) {
                    lastFlingX = 0
                    lastFlingY = 0
                    panFlingScroller.fling(
                        0, 0, vx.toInt(), vy.toInt(),
                        Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE
                    )
                    postInvalidateOnAnimation()
                } else {
                    wasFastScrollProxyActive = false
                    flushPendingFocusSync()
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                isFingerSwipingPage = false
                clearDragScrollVelocity()
                wasFastScrollProxyActive = false
                endOverscrollPx = 0f
                pullAddArmedHapticFired = false
                flushPendingFocusSync()
                invalidate()
            }
        }
    }

    private data class CrossPageDropTarget(
        val pageIndex: Int,
        val sheet: PagePreviewData,
        val bounds: RectF
    )

    private fun resolveCrossPageDrop(
        startBounds: BoundingBox,
        dragDx: Float,
        dragDy: Float
    ): CrossPageDropTarget? {
        updateMatrices()
        val dropPt = floatArrayOf(startBounds.centerX + dragDx, startBounds.centerY + dragDy)
        drawMatrix.mapPoints(dropPt)
        val currentRect = RectF(0f, 0f, pageWidth, pageHeight)
        drawMatrix.mapRect(currentRect)
        if (currentRect.contains(dropPt[0], dropPt[1])) return null

        var exactHit: CrossPageDropTarget? = null
        var nearHit: CrossPageDropTarget? = null
        var nearDistSq = Float.MAX_VALUE
        val padX = if (horizontal) gap * 1.6f else gap
        val padY = if (horizontal) gap else gap * 1.6f

        visitNeighbors { idx, sheet, bounds ->
            if (exactHit != null) return@visitNeighbors
            if (bounds.contains(dropPt[0], dropPt[1])) {
                exactHit = CrossPageDropTarget(idx, sheet, RectF(bounds))
            } else if (
                dropPt[0] in (bounds.left - padX)..(bounds.right + padX) &&
                dropPt[1] in (bounds.top - padY)..(bounds.bottom + padY)
            ) {
                val dx = dropPt[0] - bounds.centerX()
                val dy = dropPt[1] - bounds.centerY()
                val dSq = dx * dx + dy * dy
                if (dSq < nearDistSq) {
                    nearDistSq = dSq
                    nearHit = CrossPageDropTarget(idx, sheet, RectF(bounds))
                }
            }
        }
        return exactHit ?: nearHit
    }

    private fun applyEdgeAutoScrollStep(): Boolean {
        val edgeZone = 56f * resources.displayMetrics.density
        val scrollStep = 14f * resources.displayMetrics.density
        val totalScale = (baseFitScale * viewScale).coerceAtLeast(0.01f)
        val edgeDx = when {
            horizontal && currentPointerScreenX > width - edgeZone -> -scrollStep
            horizontal && currentPointerScreenX < edgeZone -> scrollStep
            else -> 0f
        }
        val edgeDy = when {
            !horizontal && currentPointerScreenY > height - edgeZone -> -scrollStep
            !horizontal && currentPointerScreenY < edgeZone -> scrollStep
            else -> 0f
        }
        if (edgeDx == 0f && edgeDy == 0f) return false

        val prevPanX = panX
        val prevPanY = panY
        moveViewport(edgeDx, edgeDy, allowEndOverscroll = false, allowFocusSwitch = false)
        val appliedDx = panX - prevPanX
        val appliedDy = panY - prevPanY
        if (appliedDx == 0f && appliedDy == 0f) return false

        val deltaPageX = appliedDx / totalScale
        val deltaPageY = appliedDy / totalScale
        when {
            isDraggingSelection -> {
                lassoDragDx -= deltaPageX
                lassoDragDy -= deltaPageY
            }
            isDraggingBlock -> {
                blockDragDx -= deltaPageX
                blockDragDy -= deltaPageY
            }
            isDraggingImage -> {
                imageDragDx -= deltaPageX
                imageDragDy -= deltaPageY
            }
        }
        lastDragPageX -= deltaPageX
        lastDragPageY -= deltaPageY
        invalidate()
        return true
    }

    private fun startEdgeAutoScrollIfNeeded() {
        val edgeZone = 56f * resources.displayMetrics.density
        val nearEdge = if (horizontal) {
            currentPointerScreenX > width - edgeZone || currentPointerScreenX < edgeZone
        } else {
            currentPointerScreenY > height - edgeZone || currentPointerScreenY < edgeZone
        }
        if (nearEdge && (isDraggingSelection || isDraggingBlock || isDraggingImage)) {
            if (!edgeAutoScrollRunning) {
                edgeAutoScrollRunning = true
                postOnAnimation(edgeAutoScrollRunnable)
            }
        } else {
            stopEdgeAutoScroll()
        }
    }

    private fun stopEdgeAutoScroll() {
        edgeAutoScrollRunning = false
        removeCallbacks(edgeAutoScrollRunnable)
    }

    private fun cancelFloatingBlockAndImageDrags() {
        snapHandler.removeCallbacks(blockLongPressRunnable)
        stopEdgeAutoScroll()
        blockLongPressPending = false
        blockHandedOffToScroll = false
        val restorePrev = (floatingBlock != null || floatingImage != null || isResizingBlock || imageResizeCorner >= 0)
        fingerControllingBlock = false
        isDraggingBlock = false
        isResizingBlock = false
        blockGestureDownTarget = null
        floatingBlock = null
        floatingBlockContent = null
        blockStartBounds = null
        blockDragDx = 0f
        blockDragDy = 0f

        fingerControllingImage = false
        stylusControllingImage = false
        isDraggingImage = false
        imageResizeCorner = -1
        imageGestureTarget = null
        floatingImage = null
        floatingImageContent = null
        imageStartBounds = null
        imageDragDx = 0f
        imageDragDy = 0f

        if (restorePrev) {
            val orig = pendingImageGestureSnapshot ?: pendingBlockGestureSnapshot
            orig?.let {
                pageContent = it
            }
        }
        pendingImageGestureSnapshot = null
        pendingBlockGestureSnapshot = null
    }

    private fun handleBlockTool(
        event: MotionEvent,
        action: Int,
        px: Float,
        py: Float,
        fromFingerNavigate: Boolean
    ) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                snapHandler.removeCallbacks(blockLongPressRunnable)
                blockGestureStartX = px
                blockGestureStartY = py
                blockGestureStartScreenX = currentPointerScreenX
                blockGestureStartScreenY = currentPointerScreenY
                lastDragPageX = px
                lastDragPageY = py
                blockGestureMoved = false
                blockLongPressPending = false
                blockHandedOffToScroll = false
                isDraggingBlock = false
                isResizingBlock = false
                floatingBlock = null
                floatingBlockContent = null
                blockStartBounds = null
                blockDragDx = 0f
                blockDragDy = 0f
                blockGestureDownTarget = null

                val currentSel = selectedBlockId?.let { id -> pageContent.blocks.firstOrNull { it.id == id } }
                if (currentSel != null) {
                    val effH = LassoGeometry.effectiveBlockHeight(currentSel)
                    val hx = currentSel.x + currentSel.width + 4f
                    val hy = currentSel.y + effH + 4f
                    if (hypot(px - hx, py - hy) <= 38f) {
                        isResizingBlock = true
                        pendingBlockGestureSnapshot = pageContent
                        blockGestureDownTarget = currentSel
                        return
                    }
                }

                val hit = LassoGeometry.hitTestBlock(pageContent.blocks, px, py)
                if (hit != null) {
                    blockWasSelectedOnDown = (selectedBlockId == hit.id)
                    blockGestureDownTarget = hit
                    blockLongPressPending = true
                    snapHandler.postDelayed(blockLongPressRunnable, blockLongPressTimeoutMs)
                } else {
                    blockWasSelectedOnDown = false
                    if (selectedBlockId != null) {
                        selectedBlockId = null
                        onBlockSelected?.invoke(null)
                        invalidate()
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (blockHandedOffToScroll) {
                    handleFingerNavigation(event, px, py)
                    return
                }
                if (isResizingBlock) {
                    val targetId = blockGestureDownTarget?.id ?: return
                    if (hypot(px - blockGestureStartX, py - blockGestureStartY) > 10f) {
                        blockGestureMoved = true
                    }
                    if (!blockGestureMoved) return

                    val dx = px - lastDragPageX
                    val dy = py - lastDragPageY
                    lastDragPageX = px
                    lastDragPageY = py

                    val updatedBlocks = pageContent.blocks.map { b ->
                        if (b.id != targetId) b
                        else b.copy(
                            width = (b.width + dx).coerceIn(180f, pageWidth - b.x - 10f),
                            height = (b.height + dy).coerceIn(68f, pageHeight - b.y - 10f)
                        )
                    }
                    pageContent = pageContent.copy(blocks = updatedBlocks)
                    invalidate()
                    return
                }
                if (blockLongPressPending) {
                    val screenMoved = hypot(
                        currentPointerScreenX - blockGestureStartScreenX,
                        currentPointerScreenY - blockGestureStartScreenY
                    )
                    if (screenMoved > viewConfig.scaledTouchSlop) {
                        snapHandler.removeCallbacks(blockLongPressRunnable)
                        blockLongPressPending = false
                        blockGestureMoved = true
                        if (fromFingerNavigate) {
                            blockHandedOffToScroll = true
                            stopPanFling()
                            velocityTracker?.recycle()
                            velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                            swipeStartX = event.x
                            swipeStartY = event.y
                            lastPanFocusX = event.x
                            lastPanFocusY = event.y
                            isFingerSwipingPage = true
                            fingerMovedSignificantly = true
                            endOverscrollPx = 0f
                        }
                    }
                    return
                }
                if (isDraggingBlock) {
                    val dx = px - lastDragPageX
                    val dy = py - lastDragPageY
                    lastDragPageX = px
                    lastDragPageY = py
                    blockDragDx += dx
                    blockDragDy += dy
                    startEdgeAutoScrollIfNeeded()
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                snapHandler.removeCallbacks(blockLongPressRunnable)
                blockLongPressPending = false
                stopEdgeAutoScroll()

                if (blockHandedOffToScroll) {
                    blockHandedOffToScroll = false
                    blockGestureDownTarget = null
                    handleFingerNavigation(event, px, py)
                    return
                }

                val target = blockGestureDownTarget
                val floating = floatingBlock
                val startBounds = blockStartBounds
                val dragDx = blockDragDx
                val dragDy = blockDragDy
                val prev = pendingBlockGestureSnapshot
                val wasDragging = isDraggingBlock
                val wasResizing = isResizingBlock
                val wasMoved = blockGestureMoved

                isDraggingBlock = false
                isResizingBlock = false
                floatingBlock = null
                floatingBlockContent = null
                blockStartBounds = null
                blockDragDx = 0f
                blockDragDy = 0f
                pendingBlockGestureSnapshot = null
                blockGestureDownTarget = null

                if (action == MotionEvent.ACTION_CANCEL) {
                    if (prev != null) {
                        pageContent = prev
                    }
                    invalidate()
                    return
                }

                if (wasDragging && floating != null && startBounds != null && prev != null) {
                    val drop = resolveCrossPageDrop(startBounds, dragDx, dragDy)
                    if (drop != null && onMoveBlockToPage != null) {
                        val topLeftPt = floatArrayOf(startBounds.left + dragDx, startBounds.top + dragDy)
                        drawMatrix.mapPoints(topLeftPt)
                        val targetScale = (drop.bounds.width() / drop.sheet.widthPt).coerceAtLeast(0.01f)
                        val targetX = ((topLeftPt[0] - drop.bounds.left) / targetScale)
                            .coerceIn(8f, (drop.sheet.widthPt - floating.width).coerceAtLeast(8f))
                        val targetY = ((topLeftPt[1] - drop.bounds.top) / targetScale)
                            .coerceIn(8f, (drop.sheet.heightPt - startBounds.height).coerceAtLeast(8f))
                        pageContent = prev.copy(blocks = prev.blocks.filterNot { it.id == floating.id })
                        onMoveBlockToPage?.invoke(currentPageIndex, drop.pageIndex, floating.id, targetX, targetY)
                    } else {
                        val nx = (floating.x + dragDx).coerceIn(0f, (pageWidth - floating.width).coerceAtLeast(0f))
                        val ny = (floating.y + dragDy).coerceIn(0f, (pageHeight - startBounds.height).coerceAtLeast(0f))
                        val updated = prev.copy(
                            blocks = prev.blocks.map { if (it.id == floating.id) it.copy(x = nx, y = ny) else it }
                        )
                        pageContent = updated
                        if (updated != prev) {
                            onContentMutated?.invoke(prev, updated)
                        }
                    }
                } else if (wasResizing && wasMoved && prev != null && prev != pageContent) {
                    onContentMutated?.invoke(prev, pageContent)
                } else if (!wasMoved && target != null) {
                    if (selectedBlockId != target.id) {
                        selectedBlockId = target.id
                        onBlockSelected?.invoke(target.id)
                    }
                    if (LassoGeometry.isReferenceLinkBadgeHit(target, px, py)) {
                        onReferenceLinkClicked?.invoke(target.sourceNotebookId!!, target.sourcePageIndex ?: 0)
                    } else {
                        val tabIdx = LassoGeometry.hitTestTabHeaderIndex(target, px, py)
                        if (tabIdx != null) {
                            onToggleBlockTab?.invoke(target.id, tabIdx)
                        } else if (LassoGeometry.isToggleHeaderHit(target, px, py)) {
                            onToggleBlockExpand?.invoke(target.id)
                        } else if (blockWasSelectedOnDown) {
                            onRequestEditBlock?.invoke(target)
                        }
                    }
                }
                invalidate()
            }
        }
    }

    private fun handleImageInteraction(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                imageGestureStartX = px
                imageGestureStartY = py
                lastDragPageX = px
                lastDragPageY = py
                imageGestureMoved = false
                isDraggingImage = false
                imageResizeCorner = -1
                imageGestureTarget = null
                floatingImage = null
                floatingImageContent = null
                imageStartBounds = null
                imageDragDx = 0f
                imageDragDy = 0f

                val currentSel = selectedImageId?.let { id -> pageContent.images.firstOrNull { it.id == id } }
                if (currentSel != null) {
                    val corner = hitTestSelectedImageCorner(currentSel, px, py)
                    if (corner >= 0) {
                        imageResizeCorner = corner
                        imageGestureTarget = currentSel
                        pendingImageGestureSnapshot = pageContent
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return
                    }
                    if (px in currentSel.x..(currentSel.x + currentSel.width) &&
                        py in currentSel.y..(currentSel.y + currentSel.height)
                    ) {
                        isDraggingImage = true
                        imageGestureTarget = currentSel
                        pendingImageGestureSnapshot = pageContent
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return
                    }
                }

                val hit = LassoGeometry.hitTestImage(pageContent.images, px, py)
                if (hit != null) {
                    selectedImageId = hit.id
                    onImageSelected?.invoke(hit.id)
                    if (selectedBlockId != null) {
                        selectedBlockId = null
                        onBlockSelected?.invoke(null)
                    }
                    imageGestureTarget = hit
                    pendingImageGestureSnapshot = pageContent
                    isDraggingImage = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else if (selectedImageId != null) {
                    selectedImageId = null
                    onImageSelected?.invoke(null)
                }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val target = imageGestureTarget ?: return
                if (hypot(px - imageGestureStartX, py - imageGestureStartY) > 6f) {
                    imageGestureMoved = true
                }
                if (!imageGestureMoved) return

                val dx = px - lastDragPageX
                val dy = py - lastDragPageY
                lastDragPageX = px
                lastDragPageY = py

                if (imageResizeCorner >= 0) {
                    val updatedImages = pageContent.images.map { img ->
                        if (img.id != target.id) img
                        else LassoGeometry.resizeImageFromCorner(img, imageResizeCorner, px, py, pageWidth, pageHeight)
                    }
                    pageContent = pageContent.copy(images = updatedImages)
                    invalidate()
                } else if (isDraggingImage) {
                    if (floatingImage == null) {
                        floatingImage = target
                        floatingImageContent = PageContent(images = listOf(target))
                        imageStartBounds = BoundingBox(target.x, target.y, target.x + target.width, target.y + target.height)
                        imageDragDx = px - imageGestureStartX
                        imageDragDy = py - imageGestureStartY
                        pageContent = pageContent.copy(images = pageContent.images.filterNot { it.id == target.id })
                    } else {
                        imageDragDx += dx
                        imageDragDy += dy
                    }
                    startEdgeAutoScrollIfNeeded()
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopEdgeAutoScroll()
                val floating = floatingImage
                val startBounds = imageStartBounds
                val dragDx = imageDragDx
                val dragDy = imageDragDy
                val prev = pendingImageGestureSnapshot
                val wasMoved = imageGestureMoved
                val wasResizing = imageResizeCorner >= 0

                isDraggingImage = false
                imageResizeCorner = -1
                imageGestureTarget = null
                floatingImage = null
                floatingImageContent = null
                imageStartBounds = null
                imageDragDx = 0f
                imageDragDy = 0f
                pendingImageGestureSnapshot = null
                parent?.requestDisallowInterceptTouchEvent(false)

                if (action == MotionEvent.ACTION_CANCEL && prev != null) {
                    pageContent = prev
                } else if (action == MotionEvent.ACTION_UP && floating != null && startBounds != null && prev != null) {
                    val drop = resolveCrossPageDrop(startBounds, dragDx, dragDy)
                    if (drop != null && onMoveImageToPage != null) {
                        val topLeftPt = floatArrayOf(startBounds.left + dragDx, startBounds.top + dragDy)
                        drawMatrix.mapPoints(topLeftPt)
                        val targetScale = (drop.bounds.width() / drop.sheet.widthPt).coerceAtLeast(0.01f)
                        val targetX = ((topLeftPt[0] - drop.bounds.left) / targetScale)
                            .coerceIn(8f, (drop.sheet.widthPt - floating.width).coerceAtLeast(8f))
                        val targetY = ((topLeftPt[1] - drop.bounds.top) / targetScale)
                            .coerceIn(8f, (drop.sheet.heightPt - floating.height).coerceAtLeast(8f))
                        pageContent = prev.copy(images = prev.images.filterNot { it.id == floating.id })
                        onMoveImageToPage?.invoke(currentPageIndex, drop.pageIndex, floating.id, targetX, targetY)
                    } else {
                        val nx = (floating.x + dragDx).coerceIn(0f, (pageWidth - floating.width).coerceAtLeast(0f))
                        val ny = (floating.y + dragDy).coerceIn(0f, (pageHeight - floating.height).coerceAtLeast(0f))
                        val updated = prev.copy(
                            images = prev.images.map { if (it.id == floating.id) it.copy(x = nx, y = ny) else it }
                        )
                        pageContent = updated
                        if (updated != prev) {
                            onContentMutated?.invoke(prev, updated)
                        }
                    }
                } else if (action == MotionEvent.ACTION_UP && wasResizing && wasMoved && prev != null && prev != pageContent) {
                    onContentMutated?.invoke(prev, pageContent)
                }
                invalidate()
            }
        }
    }

    private fun appendLiveSample(pt: StrokePoint, effectiveTool: ToolType) {
        val alpha = (1f - toolConfig.smoothing * 0.45f).coerceIn(0.45f, 0.92f)
        val prevX = liveSmoothX
        val prevY = liveSmoothY
        val sx = prevX + (pt.x - prevX) * alpha
        val sy = prevY + (pt.y - prevY) * alpha
        val sp = liveSmoothPressure + (pt.pressure - liveSmoothPressure) * max(alpha, 0.5f)
        val dx = sx - prevX
        val dy = sy - prevY
        val dist = hypot(dx, dy)
        if (dist < 0.45f) return

        val prevPt = lastLivePoint ?: StrokePoint(prevX, prevY, liveSmoothPressure, pt.timestampMs)
        val smoothPt = StrokePoint(sx, sy, sp.coerceIn(0.05f, 1f), pt.timestampMs)

        if (liveStrokeIsCenterline) {
            val mx = (prevX + sx) * 0.5f
            val my = (prevY + sy) * 0.5f
            liveVectorPath.quadTo(prevX, prevY, mx, my)
        } else {
            val dt = max(1L, pt.timestampMs - prevPt.timestampMs).toFloat()
            val instVel = dist / dt
            liveSmoothVel = liveSmoothVel * 0.65f + instVel * 0.35f
            val targetR = StrokeSmoother.computeSegmentRadius(
                baseWidth = toolConfig.strokeWidth,
                toolType = effectiveTool,
                pressure = smoothPt.pressure,
                velocityPxPerMs = liveSmoothVel,
                pressureSensitivity = toolConfig.pressureSensitivity,
                dx = dx,
                dy = dy
            )
            val nextR = liveSmoothRadius * 0.55f + targetR * 0.45f
            StrokeCanvasRenderer.appendLiveRibbonSegment(liveVectorPath, prevPt, smoothPt, liveSmoothRadius, nextR)
            liveSmoothRadius = nextR
        }

        liveSmoothX = sx
        liveSmoothY = sy
        liveSmoothPressure = smoothPt.pressure
        lastLivePoint = smoothPt
        liveSegmentCount++
        hasLiveLayerInk = true
    }

    private fun handleInkTool(
        event: MotionEvent,
        pointerIndex: Int,
        action: Int,
        px: Float,
        py: Float,
        effectiveTool: ToolType
    ) {
        val isDarkPaper = if (pdfBackgroundBitmap != null || currentPdfFile != null) pdfDarkMode else PaperColorPalette.isDarkPaper(paperColorHex)
        val pointerId = event.getPointerId(pointerIndex)
        val wetView = inProgressStrokesView
        val useNativeWet = wetView != null && InkRuntime.isAvailable

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePoints.clear()
                predictedPoints.clear()
                clearLiveLayer()
                snappedPreviewShape = null
                val pressure = extractPressure(event, pointerIndex)
                val tilt = extractTilt(event, pointerIndex)
                val orientation = extractOrientation(event, pointerIndex)
                val firstPt = StrokePoint(px, py, pressure, event.eventTime, tilt, orientation)
                activePoints.add(firstPt)
                lastSnapCheckX = px
                lastSnapCheckY = py

                if (useNativeWet) {
                    activeWetStrokeId?.let { staleId ->
                        activeInkMeta.remove(staleId)
                        runCatching { wetView?.cancelStroke(staleId, null) }
                        activeWetStrokeId = null
                    }
                    updateMatrices()
                    // Leave maskPath null: mutating an INVERSE_WINDING maskPath triggers BlendMode.CLEAR issues on V33/HWUI.
                    wetView?.maskPath = null
                    val brush = InkBrushFactory.createBrush(
                        toolType = effectiveTool,
                        colorArgb = toolConfig.colorArgb,
                        strokeWidth = toolConfig.strokeWidth,
                        opacity = toolConfig.opacity,
                        pressureSensitivity = toolConfig.pressureSensitivity,
                        smoothing = toolConfig.smoothing
                    )
                    val startedId = runCatching {
                        wetView!!.startStroke(
                            event = event,
                            pointerId = pointerId,
                            brush = brush,
                            motionEventToWorldTransform = Matrix(inverseMatrix),
                            strokeToWorldTransform = Matrix()
                        )
                    }.getOrNull()
                    if (startedId != null) {
                        activeWetStrokeId = startedId
                        val resolvedPageId = currentPageId ?: pageAt(currentPageIndex)?.pageId
                        activeInkMeta[startedId] = ActiveInkMeta(
                            pageIndex = currentPageIndex,
                            pageId = resolvedPageId,
                            toolType = effectiveTool,
                            colorArgb = toolConfig.colorArgb,
                            strokeWidth = toolConfig.strokeWidth,
                            opacity = toolConfig.opacity,
                            pressureSensitivity = toolConfig.pressureSensitivity,
                            smoothing = toolConfig.smoothing,
                            isDarkPaper = isDarkPaper,
                            startTimestampMs = System.currentTimeMillis()
                        )
                        scheduleSnapTimer()
                        return
                    }
                }

                // Legacy fallback path (used only when native Ink is unavailable)
                lastLivePoint = firstPt
                configureLivePaint(effectiveTool, isDarkPaper)
                liveSmoothX = px
                liveSmoothY = py
                liveSmoothPressure = pressure
                liveSmoothVel = 0f
                liveSegmentCount = 0
                if (liveStrokeIsCenterline) {
                    liveVectorPath.moveTo(px, py)
                } else {
                    liveSmoothRadius = StrokeSmoother.computeSegmentRadius(
                        baseWidth = toolConfig.strokeWidth,
                        toolType = effectiveTool,
                        pressure = pressure,
                        velocityPxPerMs = 0f,
                        pressureSensitivity = toolConfig.pressureSensitivity
                    )
                    liveVectorPath.addCircle(px, py, max(0.8f, liveSmoothRadius), Path.Direction.CW)
                }
                hasLiveLayerInk = true

                scheduleSnapTimer()
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val wetId = activeWetStrokeId
                if (wetId != null && wetView != null) {
                    if (event.historySize > 0) updateMatrices()
                    for (h in 0 until event.historySize) {
                        screenToPageScratch[0] = event.getHistoricalX(pointerIndex, h)
                        screenToPageScratch[1] = event.getHistoricalY(pointerIndex, h)
                        inverseMatrix.mapPoints(screenToPageScratch)
                        activePoints.add(
                            StrokePoint(
                                x = screenToPageScratch[0],
                                y = screenToPageScratch[1],
                                pressure = extractHistoricalPressure(event, pointerIndex, h),
                                timestampMs = event.getHistoricalEventTime(h),
                                tilt = extractHistoricalTilt(event, pointerIndex, h),
                                orientation = extractHistoricalOrientation(event, pointerIndex, h)
                            )
                        )
                    }
                    activePoints.add(
                        StrokePoint(
                            x = px,
                            y = py,
                            pressure = extractPressure(event, pointerIndex),
                            timestampMs = event.eventTime,
                            tilt = extractTilt(event, pointerIndex),
                            orientation = extractOrientation(event, pointerIndex)
                        )
                    )

                    if (snappedPreviewShape == null) {
                        val predicted = if (toolConfig.motionPredictionEnabled) {
                            motionPredictor?.predict()
                        } else null
                        try {
                            wetView.addToStroke(event, pointerId, wetId, predicted)
                        } finally {
                            predicted?.recycle()
                        }
                    }

                    if (hypot(px - lastSnapCheckX, py - lastSnapCheckY) > 14f) {
                        if (snappedPreviewShape != null) {
                            snappedPreviewShape = null
                            rebuildLiveLayerFromActivePoints(effectiveTool, isDarkPaper)
                            invalidate()
                        }
                        lastSnapCheckX = px
                        lastSnapCheckY = py
                        scheduleSnapTimer()
                    }
                    // No invalidate() here: InProgressStrokesView front-buffers wet ink with zero dry-layer redraw!
                    return
                }

                // Legacy fallback: ingest batched high-frequency historical events into liveVectorPath
                if (event.historySize > 0) updateMatrices()
                for (h in 0 until event.historySize) {
                    screenToPageScratch[0] = event.getHistoricalX(pointerIndex, h)
                    screenToPageScratch[1] = event.getHistoricalY(pointerIndex, h)
                    inverseMatrix.mapPoints(screenToPageScratch)
                    val hp = extractHistoricalPressure(event, pointerIndex, h)
                    val pt = StrokePoint(
                        x = screenToPageScratch[0],
                        y = screenToPageScratch[1],
                        pressure = hp,
                        timestampMs = event.getHistoricalEventTime(h),
                        tilt = extractHistoricalTilt(event, pointerIndex, h),
                        orientation = extractHistoricalOrientation(event, pointerIndex, h)
                    )
                    activePoints.add(pt)
                    if (snappedPreviewShape == null) {
                        appendLiveSample(pt, effectiveTool)
                    }
                }

                val curr = StrokePoint(
                    x = px,
                    y = py,
                    pressure = extractPressure(event, pointerIndex),
                    timestampMs = event.eventTime,
                    tilt = extractTilt(event, pointerIndex),
                    orientation = extractOrientation(event, pointerIndex)
                )
                activePoints.add(curr)
                if (snappedPreviewShape == null) {
                    appendLiveSample(curr, effectiveTool)
                }

                if (hypot(px - lastSnapCheckX, py - lastSnapCheckY) > 14f) {
                    if (snappedPreviewShape != null) {
                        snappedPreviewShape = null
                        rebuildLiveLayerFromActivePoints(effectiveTool, isDarkPaper)
                    }
                    lastSnapCheckX = px
                    lastSnapCheckY = py
                    scheduleSnapTimer()
                }

                // Short predicted tip from Android MotionEventPredictor
                predictedPoints.clear()
                if (toolConfig.motionPredictionEnabled && snappedPreviewShape == null) {
                    val predicted = motionPredictor?.predict()
                    if (predicted != null) {
                        for (i in 0 until predicted.pointerCount) {
                            val (prx, pry) = screenToPage(predicted.getX(i), predicted.getY(i))
                            predictedPoints.add(
                                StrokePoint(
                                    x = prx,
                                    y = pry,
                                    pressure = InkBrushFactory.normalizePressure(predicted.getPressure(i)),
                                    timestampMs = predicted.eventTime
                                )
                            )
                        }
                        predicted.recycle()
                    }
                }
                invalidate()
            }

            MotionEvent.ACTION_UP -> {
                snapHandler.removeCallbacks(snapRunnable)
                predictedPoints.clear()
                val snapped = snappedPreviewShape
                snappedPreviewShape = null

                val wetId = activeWetStrokeId
                if (wetId != null && wetView != null) {
                    activeWetStrokeId = null
                    activePoints.clear()
                    if (snapped != null) {
                        activeInkMeta.remove(wetId)
                        runCatching { wetView.cancelStroke(wetId, event) }
                        val previous = pageContent
                        val updated = previous.copy(shapes = previous.shapes + snapped)
                        pageContent = updated
                        onContentMutated?.invoke(previous, updated)
                        invalidate()
                    } else {
                        runCatching { wetView.finishStroke(event, pointerId, wetId) }
                    }
                    return
                }

                clearLiveLayer()
                val previous = pageContent
                var committedStroke: InkStroke? = null
                val updated = if (snapped != null) {
                    previous.copy(shapes = previous.shapes + snapped)
                } else if (activePoints.isNotEmpty()) {
                    val committed = InkStroke(
                        id = UUID.randomUUID().toString(),
                        toolType = effectiveTool,
                        colorArgb = toolConfig.colorArgb,
                        strokeWidth = toolConfig.strokeWidth,
                        opacity = toolConfig.opacity,
                        pressureSensitivity = toolConfig.pressureSensitivity,
                        smoothing = toolConfig.smoothing,
                        points = activePoints.toList()
                    )
                    StrokeCanvasRenderer.getOrBuildStrokeGeometry(committed, isDarkPaper)
                    committedStroke = committed
                    previous.copy(strokes = previous.strokes + committed)
                } else {
                    previous
                }

                activePoints.clear()
                if (updated !== previous) {
                    if (committedStroke != null) {
                        pendingStrokeBuffer.addAll(currentPageTarget().key, listOf(committedStroke))
                    }
                    pageContent = updated
                    onContentMutated?.invoke(previous, updated)
                }
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveStroke()
            }
        }
    }

    private fun handleStyleTool(event: MotionEvent, pointerIndex: Int, action: Int, px: Float, py: Float) {
        if (action == MotionEvent.ACTION_CANCEL) {
            finishStyleGesture(cancel = true)
            return
        }
        if (action == MotionEvent.ACTION_DOWN) {
            lockActivePageForEditing()
            flushWetStrokesBeforeTransform()
            styleStart = pageContent
            styleBrush = StyleBrush(toolConfig)
            stylePoint = px to py
        }
        val brush = styleBrush ?: return
        var previous = stylePoint ?: return
        val segments = ArrayList<EraserSegment>(event.historySize + 1)
        fun append(x: Float, y: Float) {
            segments.add(EraserSegment(previous.first, previous.second, x, y))
            previous = x to y
        }
        for (h in 0 until event.historySize) {
            val (x, y) = screenToPage(event.getHistoricalX(pointerIndex, h), event.getHistoricalY(pointerIndex, h))
            append(x, y)
        }
        append(px, py)
        stylePoint = previous
        val updated = brush.apply(pageContent, segments)
        if (updated !== pageContent) {
            pageContent = updated
        }
        if (action == MotionEvent.ACTION_UP) finishStyleGesture(cancel = false)
        invalidate()
    }

    private fun finishStyleGesture(cancel: Boolean) {
        val before = styleStart ?: return
        styleStart = null
        stylePoint = null
        styleBrush = null
        if (before !== pageContent) {
            if (cancel) {
                pageContent = before
            } else {
                onContentMutated?.invoke(before, pageContent)
            }
        }
        invalidate()
    }

    private fun handleEraserTool(event: MotionEvent, pointerIndex: Int, action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                lockActivePageForEditing(invalidateIfNewlyLocked = false)
                flushWetStrokesBeforeTransform()
                eraseGestureGeneration++
                pendingEraseSegments.clear()
                eraseFinishPending = false
                pendingEraseSnapshot = pageContent
                lastEraserPoint = px to py
                pendingEraseSegments.add(EraserSegment(px, py, px, py))
                scheduleWorkerErase()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var prev = lastEraserPoint
                if (event.historySize > 0) updateMatrices()
                for (h in 0 until event.historySize) {
                    screenToPageScratch[0] = event.getHistoricalX(pointerIndex, h)
                    screenToPageScratch[1] = event.getHistoricalY(pointerIndex, h)
                    inverseMatrix.mapPoints(screenToPageScratch)
                    val hx = screenToPageScratch[0]
                    val hy = screenToPageScratch[1]
                    if (prev != null) {
                        pendingEraseSegments.add(EraserSegment(prev.first, prev.second, hx, hy))
                    } else {
                        pendingEraseSegments.add(EraserSegment(hx, hy, hx, hy))
                    }
                    prev = hx to hy
                }
                if (prev != null) {
                    pendingEraseSegments.add(EraserSegment(prev.first, prev.second, px, py))
                } else {
                    pendingEraseSegments.add(EraserSegment(px, py, px, py))
                }
                lastEraserPoint = px to py
                scheduleWorkerErase()
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                lastEraserPoint = null
                eraseFinishPending = true
                if (!eraseJobInFlight) {
                    if (pendingEraseSegments.isNotEmpty()) {
                        scheduleWorkerErase()
                    } else {
                        commitPendingErase()
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                rollbackPendingErase()
            }
        }
    }

    private fun scheduleWorkerErase() {
        if (eraseJobInFlight || pendingEraseSegments.isEmpty()) return
        if (eraserExecutor.isShutdown) {
            if (!isAttachedToWindow) return
            eraserExecutor = newEraserExecutor()
        }
        val gen = eraseGestureGeneration
        val targetPageKey = currentPageTarget().key
        val segments = pendingEraseSegments.toList()
        pendingEraseSegments.clear()
        val strokesSnapshot = pageContent.strokes
        val shapesSnapshot = pageContent.shapes
        val eraserMode = toolConfig.eraserMode
        val radius = toolConfig.eraserRadius
        val hlOnly = toolConfig.eraseHighlighterOnly
        val isDarkPaper = if (pdfBackgroundBitmap != null || currentPdfFile != null) pdfDarkMode else PaperColorPalette.isDarkPaper(paperColorHex)

        // Pre-filter candidate strokes via spatial hash grid on the Main thread (cheap bounds lookup).
        val spatialCandidateMask = if (strokesSnapshot.size >= 32) {
            val idx = ensureSpatialIndex(strokesSnapshot)
            var sMinX = segments[0].x0; var sMaxX = sMinX
            var sMinY = segments[0].y0; var sMaxY = sMinY
            for (seg in segments) {
                if (seg.x0 < sMinX) sMinX = seg.x0
                if (seg.x1 < sMinX) sMinX = seg.x1
                if (seg.x0 > sMaxX) sMaxX = seg.x0
                if (seg.x1 > sMaxX) sMaxX = seg.x1
                if (seg.y0 < sMinY) sMinY = seg.y0
                if (seg.y1 < sMinY) sMinY = seg.y1
                if (seg.y0 > sMaxY) sMaxY = seg.y0
                if (seg.y1 > sMaxY) sMaxY = seg.y1
            }
            val pad = radius + 8f
            idx.queryBoundsMask(sMinX - pad, sMinY - pad, sMaxX + pad, sMaxY + pad)
        } else {
            null
        }

        inFlightEraseSegments = segments
        eraseJobInFlight = true
        try {
            eraserExecutor.execute {
                val result = if (eraserMode == EraserMode.PARTIAL) {
                    InkGeometryEraser.erasePartialStrokes(
                        strokes = strokesSnapshot,
                        shapes = shapesSnapshot,
                        segments = segments,
                        radius = radius,
                        highlighterOnly = hlOnly,
                        isDarkPaper = isDarkPaper,
                        candidateMask = spatialCandidateMask
                    )
                } else {
                    InkGeometryEraser.eraseWholeStrokes(
                        strokes = strokesSnapshot,
                        shapes = shapesSnapshot,
                        segments = segments,
                        radius = radius,
                        highlighterOnly = hlOnly,
                        isDarkPaper = isDarkPaper,
                        candidateMask = spatialCandidateMask
                    )
                }
                post {
                    eraseJobInFlight = false
                    inFlightEraseSegments = emptyList()
                    if (gen != eraseGestureGeneration || targetPageKey != currentPageTarget().key) return@post
                    if (result.changed) {
                        val mergedStrokes = mergeEraseResultWithConcurrentStrokes(
                            snapshotStrokes = strokesSnapshot,
                            erasedStrokes = result.strokes,
                            currentStrokes = pageContent.strokes
                        )
                        val mergedShapes = mergeEraseResultWithConcurrentShapes(
                            snapshotShapes = shapesSnapshot,
                            erasedShapes = result.shapes,
                            currentShapes = pageContent.shapes
                        )
                        pageContent = pageContent.copy(strokes = mergedStrokes, shapes = mergedShapes)
                        invalidate()
                    }
                    if (pendingEraseSegments.isNotEmpty()) {
                        scheduleWorkerErase()
                    } else if (eraseFinishPending) {
                        commitPendingErase()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            inFlightEraseSegments = emptyList()
            eraseJobInFlight = false
        }
    }

    private fun commitPendingErase() {
        eraseFinishPending = false
        val startSnap = pendingEraseSnapshot
        pendingEraseSnapshot = null
        if (startSnap != null && startSnap != pageContent) {
            onContentMutated?.invoke(startSnap, pageContent)
        }
        invalidate()
    }

    private fun rollbackPendingErase() {
        eraseGestureGeneration++
        inFlightEraseSegments = emptyList()
        pendingEraseSegments.clear()
        eraseFinishPending = false
        eraseJobInFlight = false
        lastEraserPoint = null
        val startSnap = pendingEraseSnapshot
        pendingEraseSnapshot = null
        if (startSnap != null && startSnap != pageContent) {
            pageContent = startSnap
        }
        invalidate()
    }

    private fun handleLassoTool(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val bounds = LassoGeometry.computeSelectionBounds(pageContent, activeSelection)
                if (bounds != null) {
                    val handleDist = hypot(px - bounds.right, py - bounds.bottom)
                    if (handleDist < 36f) {
                        isScalingSelection = true
                        isDraggingSelection = false
                        scalePivotX = bounds.centerX
                        scalePivotY = bounds.centerY
                        scaleStartDist = max(20f, hypot(px - scalePivotX, py - scalePivotY))
                        pendingLassoSnapshot = pageContent
                        lassoStartBounds = bounds
                        lassoSelectedContent = LassoGeometry.extractClipboard(pageContent, activeSelection)
                        lassoBaseContent = LassoGeometry.deleteSelection(pageContent, activeSelection)
                        lassoDragDx = 0f
                        lassoDragDy = 0f
                        lassoDragScale = 1f
                        pageContent = lassoBaseContent!!
                        invalidate()
                        return
                    }
                    if (bounds.contains(px, py, padding = 16f)) {
                        isDraggingSelection = true
                        isScalingSelection = false
                        lastDragPageX = px
                        lastDragPageY = py
                        pendingLassoSnapshot = pageContent
                        lassoStartBounds = bounds
                        lassoSelectedContent = LassoGeometry.extractClipboard(pageContent, activeSelection)
                        lassoBaseContent = LassoGeometry.deleteSelection(pageContent, activeSelection)
                        lassoDragDx = 0f
                        lassoDragDy = 0f
                        lassoDragScale = 1f
                        pageContent = lassoBaseContent!!
                        invalidate()
                        return
                    }
                }
                isDraggingSelection = false
                isScalingSelection = false
                activeLassoPath.clear()
                activeLassoPath.add(px to py)
                if (!activeSelection.isEmpty) {
                    activeSelection = SelectionSet()
                    onSelectionChanged?.invoke(activeSelection)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                when {
                    isDraggingSelection -> {
                        val dx = px - lastDragPageX
                        val dy = py - lastDragPageY
                        lastDragPageX = px
                        lastDragPageY = py
                        lassoDragDx += dx
                        lassoDragDy += dy
                        startEdgeAutoScrollIfNeeded()
                        invalidate()
                    }
                    isScalingSelection -> {
                        val currDist = max(20f, hypot(px - scalePivotX, py - scalePivotY))
                        lassoDragScale = (currDist / scaleStartDist).coerceIn(0.2f, 5f)
                        invalidate()
                    }
                    else -> {
                        activeLassoPath.add(px to py)
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDraggingSelection || isScalingSelection) {
                    stopEdgeAutoScroll()
                    val wasDragging = isDraggingSelection
                    val orig = pendingLassoSnapshot
                    val sel = activeSelection
                    val startBounds = lassoStartBounds
                    val dragDx = lassoDragDx
                    val dragDy = lassoDragDy
                    val dragScale = lassoDragScale

                    pendingLassoSnapshot = null
                    isDraggingSelection = false
                    isScalingSelection = false
                    lassoBaseContent = null
                    lassoSelectedContent = null
                    lassoStartBounds = null
                    lassoDragDx = 0f
                    lassoDragDy = 0f
                    lassoDragScale = 1f

                    if (action == MotionEvent.ACTION_CANCEL || orig == null) {
                        if (orig != null) {
                            pageContent = orig
                        }
                        invalidate()
                        return
                    }

                    if (wasDragging && startBounds != null) {
                        val drop = resolveCrossPageDrop(startBounds, dragDx, dragDy)
                        if (drop != null && onMoveSelectionToPage != null) {
                            val topLeftPt = floatArrayOf(startBounds.left + dragDx, startBounds.top + dragDy)
                            drawMatrix.mapPoints(topLeftPt)
                            val targetScale = (drop.bounds.width() / drop.sheet.widthPt).coerceAtLeast(0.01f)
                            val targetLeft = ((topLeftPt[0] - drop.bounds.left) / targetScale)
                                .coerceIn(8f, (drop.sheet.widthPt - startBounds.width).coerceAtLeast(8f))
                            val targetTop = ((topLeftPt[1] - drop.bounds.top) / targetScale)
                                .coerceIn(8f, (drop.sheet.heightPt - startBounds.height).coerceAtLeast(8f))
                            val moveDx = targetLeft - startBounds.left
                            val moveDy = targetTop - startBounds.top
                            pageContent = LassoGeometry.deleteSelection(orig, sel)
                            activeSelection = SelectionSet()
                            onMoveSelectionToPage?.invoke(currentPageIndex, drop.pageIndex, sel, moveDx, moveDy)
                        } else {
                            // Keep selection center safely inside the current page so it can never disappear off-edge
                            val clampedCenterX = (startBounds.centerX + dragDx).coerceIn(16f, (pageWidth - 16f).coerceAtLeast(16f))
                            val clampedCenterY = (startBounds.centerY + dragDy).coerceIn(16f, (pageHeight - 16f).coerceAtLeast(16f))
                            val clampedDx = clampedCenterX - startBounds.centerX
                            val clampedDy = clampedCenterY - startBounds.centerY
                            val updated = LassoGeometry.transformSelection(orig, sel, dx = clampedDx, dy = clampedDy)
                            pageContent = updated
                            if (clampedDx != 0f || clampedDy != 0f) {
                                onContentMutated?.invoke(orig, updated)
                            }
                        }
                    } else if (!wasDragging) {
                        val updated = LassoGeometry.transformSelection(
                            orig,
                            sel,
                            scale = dragScale,
                            pivotX = scalePivotX,
                            pivotY = scalePivotY
                        )
                        pageContent = updated
                        if (abs(dragScale - 1f) > 0.005f) {
                            onContentMutated?.invoke(orig, updated)
                        }
                    }
                    invalidate()
                } else if (onAlignmentLasso != null) {
                    // Alignment owns this gesture only. Do not modify the regular lasso selection.
                    if (action == MotionEvent.ACTION_UP && activeLassoPath.size >= 3) {
                        onAlignmentLasso?.invoke(activeLassoPath.toList())
                    }
                    activeLassoPath.clear()
                    invalidate()
                } else if (activeLassoPath.size >= 3) {
                    activeSelection = LassoGeometry.findSelectedIds(pageContent, activeLassoPath)
                    activeLassoPath.clear()
                    onSelectionChanged?.invoke(activeSelection)
                    invalidate()
                } else {
                    activeLassoPath.clear()
                    invalidate()
                }
            }
        }
    }

    private fun handleCaptureTool(
        event: MotionEvent,
        pointerIndex: Int,
        action: Int,
        px: Float,
        py: Float
    ) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val existing = capturedRegion
                if (existing != null && isPointInCapturedRegion(px, py)) {
                    isDraggingCapturedRegion = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    getLocationInWindow(viewLocationInWindow)
                    val wx = viewLocationInWindow[0] + event.getX(pointerIndex)
                    val wy = viewLocationInWindow[1] + event.getY(pointerIndex)
                    onCaptureDragStart?.invoke(existing, wx, wy)
                    invalidate()
                    return
                }
                if (existing != null) {
                    capturedRegion = null
                    onCapturedRegionChanged?.invoke(null)
                }
                val cx = px.coerceIn(0f, pageWidth)
                val cy = py.coerceIn(0f, pageHeight)
                captureStart = cx to cy
                captureEnd = cx to cy
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDraggingCapturedRegion) {
                    getLocationInWindow(viewLocationInWindow)
                    val wx = viewLocationInWindow[0] + event.getX(pointerIndex)
                    val wy = viewLocationInWindow[1] + event.getY(pointerIndex)
                    onCaptureDragMove?.invoke(wx, wy)
                } else if (captureStart != null) {
                    captureEnd = px.coerceIn(0f, pageWidth) to py.coerceIn(0f, pageHeight)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDraggingCapturedRegion) {
                    val region = capturedRegion
                    isDraggingCapturedRegion = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (action == MotionEvent.ACTION_CANCEL || region == null) {
                        onCaptureDragCancel?.invoke()
                    } else {
                        getLocationInWindow(viewLocationInWindow)
                        val wx = viewLocationInWindow[0] + event.getX(pointerIndex)
                        val wy = viewLocationInWindow[1] + event.getY(pointerIndex)
                        onCaptureDragEnd?.invoke(region, wx, wy)
                    }
                    invalidate()
                    return
                }
                val s = captureStart
                val e = captureEnd
                captureStart = null
                captureEnd = null
                if (action != MotionEvent.ACTION_CANCEL && s != null && e != null) {
                    val rect = RectF(
                        min(s.first, e.first).coerceIn(0f, pageWidth),
                        min(s.second, e.second).coerceIn(0f, pageHeight),
                        max(s.first, e.first).coerceIn(0f, pageWidth),
                        max(s.second, e.second).coerceIn(0f, pageHeight)
                    )
                    if (rect.width() >= 24f && rect.height() >= 24f) {
                        val bmp = renderRegionToBitmap(rect)
                        if (bmp != null) {
                            capturedRegion = CapturedRegion(
                                bitmap = bmp,
                                rectLeft = rect.left,
                                rectTop = rect.top,
                                widthPt = rect.width(),
                                heightPt = rect.height(),
                                sourcePageIndex = currentPageIndex
                            )
                            onCapturedRegionChanged?.invoke(capturedRegion)
                        }
                    }
                }
                invalidate()
            }
        }
    }

    private fun renderRegionToBitmap(rect: RectF): Bitmap? {
        val wPt = rect.width().coerceAtLeast(1f)
        val hPt = rect.height().coerceAtLeast(1f)
        val desiredScale = 2.0f
        val maxSidePx = 1800f
        val capScale = min(desiredScale, maxSidePx / max(wPt, hPt))
        val outW = ceil(wPt * capScale).toInt().coerceIn(32, 1800)
        val outH = ceil(hPt * capScale).toInt().coerceIn(32, 1800)
        val sx = outW / wPt
        val sy = outH / hPt
        return runCatching {
            val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.save()
            canvas.scale(sx, sy)
            canvas.translate(-rect.left, -rect.top)
            val pdf = pdfBackgroundBitmap
            if (pdf != null && !pdf.isRecycled) {
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), pdfBitmapPaint)
            } else {
                PageTemplateRenderer.drawTemplate(canvas, pageWidth, pageHeight, paperTemplate, paperColorHex, fontTag = themeFontTag)
            }
            val isDarkPaper = pdf == null && PaperColorPalette.isDarkPaper(paperColorHex)
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = pageContent,
                imageDir = imageDir,
                isDarkPaper = isDarkPaper,
                useInkRenderer = false,
                fontTag = themeFontTag
            )
            canvas.restore()
            bitmap
        }.getOrNull()
    }

    private fun handleShapeTool(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activeShapeStart = px to py
                activeShapeEnd = px to py
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                activeShapeEnd = px to py
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val start = activeShapeStart
                val end = px to py
                activeShapeStart = null
                activeShapeEnd = null
                if (start != null && hypot(end.first - start.first, end.second - start.second) > 12f) {
                    val previous = pageContent
                    val shape = CanvasShape(
                        id = UUID.randomUUID().toString(),
                        shapeType = toolConfig.shapeType,
                        startX = start.first,
                        startY = start.second,
                        endX = end.first,
                        endY = end.second,
                        strokeColorArgb = toolConfig.colorArgb,
                        fillColorArgb = if (toolConfig.shapeFillEnabled) applyAlpha(toolConfig.colorArgb, 0.22f) else null,
                        strokeWidth = toolConfig.strokeWidth,
                        opacity = toolConfig.opacity,
                        dashed = toolConfig.shapeDashed
                    )
                    val updated = previous.copy(shapes = previous.shapes + shape)
                    pageContent = updated
                    onContentMutated?.invoke(previous, updated)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                activeShapeStart = null
                activeShapeEnd = null
                invalidate()
            }
        }
    }

    private fun handleTextTool(action: Int, px: Float, py: Float) {
        if (action == MotionEvent.ACTION_UP) {
            val existing = LassoGeometry.hitTestText(pageContent.textBoxes, px, py)
            onRequestTextInput?.invoke(px, py, existing)
        }
    }

    private fun handleLaserTool(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                laserTrail.add(LaserPoint(px, py, SystemClock.uptimeMillis()))
                invalidate()
            }
        }
    }

    private fun cancelActiveStroke() {
        finishStyleGesture(cancel = true)
        snapHandler.removeCallbacks(snapRunnable)
        stopEdgeAutoScroll()
        activeWetStrokeId?.let { wetId ->
            activeInkMeta.remove(wetId)
            runCatching { inProgressStrokesView?.cancelStroke(wetId, null) }
            activeWetStrokeId = null
        }
        activePoints.clear()
        predictedPoints.clear()
        clearLiveLayer()
        snappedPreviewShape = null
        activeShapeStart = null
        activeShapeEnd = null
        activeLassoPath.clear()
        if (isDraggingSelection || isScalingSelection) {
            isDraggingSelection = false
            isScalingSelection = false
            lassoBaseContent = null
            lassoSelectedContent = null
            lassoStartBounds = null
            lassoDragDx = 0f
            lassoDragDy = 0f
            lassoDragScale = 1f
            pendingLassoSnapshot?.let { orig ->
                pageContent = orig
            }
            pendingLassoSnapshot = null
        }
        cancelFloatingBlockAndImageDrags()
        // Restore any stroke accidentally erased during a canceled gesture
        if (pendingEraseSnapshot != null || eraseFinishPending || pendingEraseSegments.isNotEmpty() || lastEraserPoint != null) {
            rollbackPendingErase()
        }
        latchedGestureTool = null
        livePointerId = -1
        invalidate()
    }

    private fun scheduleSnapTimer() {
        snapHandler.removeCallbacks(snapRunnable)
        val tool = latchedGestureTool ?: toolConfig.toolType
        if (toolConfig.autoShapeSnapEnabled && tool.isInkPen) {
            snapHandler.postDelayed(snapRunnable, 420L)
        }
    }

    private fun extractPressure(event: MotionEvent, pointerIndex: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizePressure(event.getPressure(pointerIndex))
        } else {
            0.55f
        }
    }

    private fun extractHistoricalPressure(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizePressure(event.getHistoricalPressure(pointerIndex, historyPos))
        } else {
            0.55f
        }
    }

    private fun extractTilt(event: MotionEvent, pointerIndex: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizeTiltRadians(event.getAxisValue(MotionEvent.AXIS_TILT, pointerIndex))
        } else {
            0f
        }
    }

    private fun extractHistoricalTilt(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizeTiltRadians(
                event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, pointerIndex, historyPos)
            )
        } else {
            0f
        }
    }

    private fun extractOrientation(event: MotionEvent, pointerIndex: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizeAxisOrientationToRadians(
                event.getAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex)
            )
        } else {
            0f
        }
    }

    private fun extractHistoricalOrientation(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            InkBrushFactory.normalizeAxisOrientationToRadians(
                event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, pointerIndex, historyPos)
            )
        } else {
            0f
        }
    }

    private fun focusX(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getX(i)
        return sum / event.pointerCount
    }

    private fun focusY(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getY(i)
        return sum / event.pointerCount
    }

    private fun applyAlpha(argb: Long, opacity: Float): Long {
        val a = (opacity.coerceIn(0f, 1f) * 255).toLong() shl 24
        return a or (argb and 0x00FFFFFFL)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            cancelPagePress()
            resetPdfTextGestureState()
            clearStylusHover()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        StrokeCanvasRenderer.addImageLoadedListener(imageLoadedListener)
        if (eraserExecutor.isShutdown) {
            eraserExecutor = newEraserExecutor()
        }
        eraseJobInFlight = false
        eraseFinishPending = false
        pendingEraseSegments.clear()
        inProgressStrokesView?.let { v ->
            v.removeFinishedStrokesListener(wetStrokesFinishedListener)
            v.addFinishedStrokesListener(wetStrokesFinishedListener)
        }
    }

    override fun onDetachedFromWindow() {
        flushActiveWetInkSynchronously()
        finishStyleGesture(cancel = false)
        flushPendingEraseSynchronously()
        flushPendingFocusSync()
        stopPanFling()
        cancelPagePress()
        resetPdfTextGestureState()
        StrokeCanvasRenderer.removeImageLoadedListener(imageLoadedListener)
        clearStylusHover()
        snapHandler.removeCallbacksAndMessages(null)
        stopEdgeAutoScroll()
        cancelFloatingBlockAndImageDrags()
        inProgressStrokesView?.removeFinishedStrokesListener(wetStrokesFinishedListener)
        activeInkMeta.clear()
        pendingStrokeBuffer.clearAll()
        activeWetStrokeId = null
        eraseGestureGeneration++
        inFlightEraseSegments = emptyList()
        pendingEraseSegments.clear()
        eraseJobInFlight = false
        eraseFinishPending = false
        eraserExecutor.shutdownNow()
        velocityTracker?.recycle()
        velocityTracker = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            backgroundLayerNode?.discardDisplayList()
            shapesLayerNode?.discardDisplayList()
            textLayerNode?.discardDisplayList()
            pageSheetNodes.clear()
            highlighterChunkNodes.forEach { it.node.discardDisplayList() }
            highlighterChunkNodes.clear()
            partitionedStrokes = null
            highlighters.clear()
            regularInk.clear()
            inkChunkNodes.forEach { it.node.discardDisplayList() }
            inkChunkNodes.clear()
        }
        super.onDetachedFromWindow()
    }
}

/**
 * Hosts the dry vector [HandwritingCanvasView] beneath an optional transparent front-buffered Jetpack Ink
 * [InProgressStrokesView] overlay so wet S Pen ink draws with minimal latency and zero Compose
 * recomposition during active writing. When [enableFrontBuffer] is false (used for secondary split/popup
 * panes so only one front-buffered SurfaceView competes for HWC scanout), live ink runs on the fast
 * 120 Hz unbuffered vector path with motion prediction.
 */
class HandwritingCanvasContainer(
    context: Context,
    private val enableFrontBuffer: Boolean = true
) : FrameLayout(context) {
    val canvasView = HandwritingCanvasView(context)
    var onPaneInteraction: (() -> Unit)? = null
    val inProgressStrokesView: InProgressStrokesView? = if (enableFrontBuffer) {
        InProgressStrokesView(context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    } else {
        null
    }

    init {
        canvasView.setMaxCachedPageNodes(if (enableFrontBuffer) 5 else 4)
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        inProgressStrokesView?.let { wetView ->
            addView(
                wetView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            canvasView.attachInProgressStrokesView(wetView)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onPaneInteraction?.invoke()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        return canvasView.onHoverEvent(event) || super.dispatchHoverEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val wetView = inProgressStrokesView ?: return
        if (InkRuntime.isAvailable) {
            runCatching { wetView.eagerInit() }
        }
    }
}

@Composable
fun HandwritingCanvas(
    modifier: Modifier = Modifier,
    pageAt: (Int) -> PagePreviewData?,
    onFocusPage: (Int, PageContent) -> Unit,
    imageDir: File?,
    content: PageContent,
    contentVersion: Long,
    discardPendingStrokesToken: Long = 0L,
    toolConfig: CanvasToolConfig,
    selection: SelectionSet,
    selectedBlockId: String? = null,
    selectedImageId: String? = null,
    resetZoomTrigger: Int = 0,
    sessionKey: String = "",
    initialZoomPercent: Int = 100,
    currentPageIndex: Int = 0,
    pageJumpToken: Int = 0,
    cacheWarmVersion: Long = 0L,
    memoryTrimGeneration: Int = 0,
    onScrollPageHint: ((Int) -> Unit)? = null,
    registerCacheInvalidator: ((() -> Unit) -> (() -> Unit))? = null,
    onContentMutated: (previous: PageContent, updated: PageContent) -> Unit,
    onStrokesCommittedToPage: (pageIndex: Int, pageId: String?, strokes: List<InkStroke>) -> Unit = { _, _, _ -> },
    onSelectionChanged: (SelectionSet) -> Unit,
    onAlignmentLasso: ((List<Pair<Float, Float>>) -> Unit)? = null,
    onRequestTextInput: (pageX: Float, pageY: Float, existing: CanvasTextBox?) -> Unit,
    onZoomChanged: (Int) -> Unit,
    onBlockSelected: (String?) -> Unit = {},
    onImageSelected: (String?) -> Unit = {},
    onRequestEditBlock: (CanvasBlock) -> Unit = {},
    onToggleBlockTab: (blockId: String, tabIndex: Int) -> Unit = { _, _ -> },
    onToggleBlockExpand: (blockId: String) -> Unit = {},
    onReferenceLinkClicked: (notebookId: String, pageIndex: Int) -> Unit = { _, _ -> },
    onPullAddPage: (PaperTemplate, String) -> Unit = { _, _ -> },
    onMoveSelectionToPage: (Int, Int, SelectionSet, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onMoveBlockToPage: (Int, Int, String, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onMoveImageToPage: (Int, Int, String, Float, Float) -> Unit = { _, _, _, _, _ -> },
    clearCaptureToken: Int = 0,
    onCapturedRegionChanged: (CapturedRegion?) -> Unit = {},
    onCaptureDragStart: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragMove: (Float, Float) -> Unit = { _, _ -> },
    onCaptureDragEnd: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragCancel: () -> Unit = {},
    enableFrontBuffer: Boolean = true,
    onPaneInteraction: (() -> Unit)? = null,
    pageTileCache: PageTileCache? = null,
    showTileGridOverlay: Boolean = false,
    pdfDarkMode: Boolean = false,
    themeFontTag: String = ThemeTypefaces.currentFontTag,
    pdfTextOverlay: com.noteit.app.pdf.PdfTextOverlay? = null,
    onPdfPageTap: ((pageId: String, normX: Float, normY: Float) -> Unit)? = null,
    onPdfSelectionHandleDrag: ((isStartHandle: Boolean, normX: Float, normY: Float) -> Unit)? = null,
    onPdfLongPressDrag: ((normX: Float, normY: Float) -> Unit)? = null,
    onPdfSelectionDragStateChanged: ((dragging: Boolean) -> Unit)? = null,
    onPdfSelectionDismiss: (() -> Unit)? = null,
    onPdfSelectionAnchorChanged: ((RectF?) -> Unit)? = null,
    onPageHold: ((PagePress) -> Unit)? = null,
) {
    val containerRef = androidx.compose.runtime.remember { arrayOfNulls<HandwritingCanvasContainer>(1) }
    androidx.compose.runtime.DisposableEffect(registerCacheInvalidator) {
        val unregister = registerCacheInvalidator?.invoke {
            containerRef[0]?.canvasView?.onBackgroundPageCacheUpdated()
        }
        onDispose { unregister?.invoke() }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            HandwritingCanvasContainer(ctx, enableFrontBuffer = enableFrontBuffer).apply {
                canvasView.tag = resetZoomTrigger
                containerRef[0] = this
            }
        },
        update = { container ->
            containerRef[0] = container
            container.onPaneInteraction = onPaneInteraction
            val view = container.canvasView
            view.onFocusPage = onFocusPage
            view.onScrollPageHint = onScrollPageHint
            view.onContentMutated = onContentMutated
            view.onStrokesCommittedToPage = onStrokesCommittedToPage
            view.applySavedZoomForSession(sessionKey, initialZoomPercent)
            val pageAccepted = view.setPages(currentPageIndex, pageAt, imageDir, pageJumpToken)
            view.pageTileCache = pageTileCache
            view.showTileGridOverlay = showTileGridOverlay
            view.setPdfDarkMode(pdfDarkMode)
            view.setThemeFontTag(themeFontTag)
            view.setCacheWarmVersion(cacheWarmVersion)
            view.onMemoryTrimmed(memoryTrimGeneration)
            view.setToolConfig(toolConfig)
            if (pageAccepted) {
                view.setContent(content, contentVersion, discardPendingStrokesToken)
            }
            view.setSelection(selection)
            view.setSelectedBlockId(selectedBlockId)
            view.setSelectedImageId(selectedImageId)
            view.onSelectionChanged = onSelectionChanged
            view.onAlignmentLasso = onAlignmentLasso
            view.pdfTextOverlay = pdfTextOverlay
            view.onPdfPageTap = onPdfPageTap
            view.onPdfSelectionHandleDrag = onPdfSelectionHandleDrag
            view.onPdfLongPressDrag = onPdfLongPressDrag
            view.onPdfSelectionDragStateChanged = onPdfSelectionDragStateChanged
            view.onPdfSelectionDismiss = onPdfSelectionDismiss
            view.onPdfSelectionAnchorChanged = onPdfSelectionAnchorChanged
            view.onPageHold = onPageHold
            view.onRequestTextInput = onRequestTextInput
            view.onZoomChanged = onZoomChanged
            view.onBlockSelected = onBlockSelected
            view.onImageSelected = onImageSelected
            view.onRequestEditBlock = onRequestEditBlock
            view.onToggleBlockTab = onToggleBlockTab
            view.onToggleBlockExpand = onToggleBlockExpand
            view.onReferenceLinkClicked = onReferenceLinkClicked
            view.onPullAddPage = onPullAddPage
            view.onMoveSelectionToPage = onMoveSelectionToPage
            view.onMoveBlockToPage = onMoveBlockToPage
            view.onMoveImageToPage = onMoveImageToPage
            view.onCapturedRegionChanged = onCapturedRegionChanged
            view.onCaptureDragStart = onCaptureDragStart
            view.onCaptureDragMove = onCaptureDragMove
            view.onCaptureDragEnd = onCaptureDragEnd
            view.onCaptureDragCancel = onCaptureDragCancel
            view.clearCapturedRegion(clearCaptureToken)
            if (view.tag != resetZoomTrigger) {
                view.tag = resetZoomTrigger
                view.resetZoom()
            }
        }
    )
}

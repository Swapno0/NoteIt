package com.noteit.app.ink

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.input.motionprediction.MotionEventPredictor
import com.noteit.app.model.CanvasBlock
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
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class CanvasToolConfig(
    val toolType: ToolType = ToolType.FOUNTAIN,
    val colorArgb: Long = 0xFF1E293B,
    val strokeWidth: Float = 4.5f,
    val opacity: Float = 1f,
    val pressureSensitivity: Float = 0.72f,
    val smoothing: Float = 0.42f,
    val eraserMode: EraserMode = EraserMode.STROKE,
    val eraserRadius: Float = 26f,
    val eraseHighlighterOnly: Boolean = false,
    val shapeType: ShapeType = ShapeType.RECTANGLE,
    val shapeFillEnabled: Boolean = false,
    val shapeDashed: Boolean = false,
    val autoShapeSnapEnabled: Boolean = true,
    val palmRejectionMode: PalmRejectionMode = PalmRejectionMode.AUTO_STYLUS_PRIORITY,
    val pageScrollDirection: PageScrollDirection = PageScrollDirection.HORIZONTAL,
    val motionPredictionEnabled: Boolean = true,
    val twoFingerUndoEnabled: Boolean = true,
    val threeFingerRedoEnabled: Boolean = true
)

data class PagePreviewData(
    val pageId: String,
    val widthPt: Float,
    val heightPt: Float,
    val template: PaperTemplate,
    val paperColorHex: String,
    val content: PageContent,
    val pdfBitmap: Bitmap? = null
)

private data class LaserPoint(val x: Float, val y: Float, val createdAtMs: Long)

class HandwritingCanvasView(context: Context) : View(context) {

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
    private var toolConfig = CanvasToolConfig()
    private var activeSelection = SelectionSet()
    private var selectedBlockId: String? = null
    private var isDraggingBlock = false
    private var isResizingBlock = false
    private var blockGestureStartX = 0f
    private var blockGestureStartY = 0f
    private var blockGestureMoved = false
    private var blockGestureDownTarget: CanvasBlock? = null
    private var blockWasSelectedOnDown = false
    private var fingerControllingBlock = false

    // Pure-vector GPU rendering layers — razor sharp at ANY zoom level (up to 500%+) and silky 120Hz:
    // - pageRenderNode: hardware-accelerated vector display list (no compositing bitmap!) on API 29+
    // - liveVectorPath: resolution-independent live active stroke Path updated in O(1)
    private val pageRenderNode: RenderNode? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        RenderNode("NoteItPage")
    } else null
    private val pdfBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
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
    private var cacheDirty = true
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

    // Finger-swipe continuous page scrolling state
    private var currentPageIndex = 0
    private var totalPageCount = 1
    private var prevPagePreview: PagePreviewData? = null
    private var nextPagePreview: PagePreviewData? = null
    private var pageScrollAnimator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null
    private var awaitingSwipedPageIndex: Int? = null
    private val panFlingScroller = OverScroller(context)
    private val awaitingTimeoutRunnable = Runnable {
        awaitingSwipedPageIndex = null
        swipeOffsetX = 0f
        swipeOffsetY = 0f
        invalidate()
    }
    private val ghostTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 100, 116, 139)
        textSize = 34f
        textAlign = Paint.Align.CENTER
    }
    private var isFingerSwipingPage = false
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeStartTimeMs = 0L
    private var swipeOffsetX = 0f
    private var swipeOffsetY = 0f
    private var fingerMovedSignificantly = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f
    private var lastStylusSeenTimeMs = 0L

    // Active stroke / gesture state
    private val activePoints = mutableListOf<StrokePoint>()
    private val predictedPoints = mutableListOf<StrokePoint>()
    private var motionPredictor: MotionEventPredictor? = null
    private var activeShapeStart: Pair<Float, Float>? = null
    private var activeShapeEnd: Pair<Float, Float>? = null
    private var activeLassoPath = mutableListOf<Pair<Float, Float>>()
    private var isDraggingSelection = false
    private var isScalingSelection = false
    private var lastDragPageX = 0f
    private var lastDragPageY = 0f
    private var scaleStartDist = 1f
    private var scalePivotX = 0f
    private var scalePivotY = 0f
    private var isMultiTouchGesture = false
    private var maxPointersInGesture = 0
    private var gestureDownTime = 0L
    private var gestureMovedSignificantly = false
    private var multiSwipeStartX = 0f
    private var multiSwipeStartY = 0f
    private var lastEraserPoint: Pair<Float, Float>? = null
    private var pendingEraseSnapshot: PageContent? = null

    // Hold-to-snap shape recognition
    private val snapHandler = Handler(Looper.getMainLooper())
    private var snappedPreviewShape: CanvasShape? = null
    private var lastSnapCheckX = 0f
    private var lastSnapCheckY = 0f
    private val snapRunnable = Runnable {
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
                clearLiveLayer()
                invalidate()
            }
        }
    }

    // Laser trail
    private val laserTrail = mutableListOf<LaserPoint>()

    // Callbacks
    var onContentMutated: ((previous: PageContent, updated: PageContent) -> Unit)? = null
    var onSelectionChanged: ((SelectionSet) -> Unit)? = null
    var onRequestTextInput: ((pageX: Float, pageY: Float, existing: CanvasTextBox?) -> Unit)? = null
    var onZoomChanged: ((zoomPercent: Int) -> Unit)? = null
    var onTwoFingerUndo: (() -> Unit)? = null
    var onThreeFingerRedo: (() -> Unit)? = null
    var onBlockSelected: ((String?) -> Unit)? = null
    var onRequestEditBlock: ((CanvasBlock) -> Unit)? = null
    var onToggleBlockTab: ((blockId: String, tabIndex: Int) -> Unit)? = null
    var onToggleBlockExpand: ((blockId: String) -> Unit)? = null
    var onReferenceLinkClicked: ((notebookId: String, pageIndex: Int) -> Unit)? = null
    var onSwipeNextPage: (() -> Unit)? = null
    var onSwipePrevPage: (() -> Unit)? = null

    // Reusable paints
    private val pageShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(42, 15, 23, 42)
        style = Paint.Style.FILL
    }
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

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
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
    }

    fun configurePage(
        widthPt: Float,
        heightPt: Float,
        template: PaperTemplate,
        colorHex: String,
        pdfBitmap: Bitmap?,
        imagesDir: File?
    ) {
        val sizeChanged = widthPt != pageWidth || heightPt != pageHeight
        val styleChanged = template != paperTemplate || colorHex != paperColorHex || pdfBitmap !== pdfBackgroundBitmap
        pageWidth = widthPt.coerceAtLeast(300f)
        pageHeight = heightPt.coerceAtLeast(300f)
        paperTemplate = template
        paperColorHex = colorHex
        pdfBackgroundBitmap = pdfBitmap
        imageDir = imagesDir
        if (sizeChanged) {
            recomputeFitTransform(resetZoom = true)
        }
        if (sizeChanged || styleChanged) {
            cacheDirty = true
            invalidate()
        }
    }

    fun setContent(content: PageContent, version: Long) {
        // Avoid redundant rebuild when EditorViewModel echoes back the stroke we just rendered
        if (content == pageContent) {
            contentVersion = version
            return
        }
        if (version == contentVersion) return
        pageContent = content
        contentVersion = version
        cacheDirty = true
        invalidate()
    }

    fun setToolConfig(config: CanvasToolConfig) {
        val clearSel = config.toolType != ToolType.LASSO && toolConfig.toolType == ToolType.LASSO
        toolConfig = config
        if (clearSel && !activeSelection.isEmpty) {
            activeSelection = SelectionSet()
            onSelectionChanged?.invoke(activeSelection)
        }
        invalidate()
    }

    fun setSelection(selection: SelectionSet) {
        activeSelection = selection
        invalidate()
    }

    fun setSelectedBlockId(blockId: String?) {
        if (selectedBlockId == blockId) return
        selectedBlockId = blockId
        invalidate()
    }

    fun setPageNavigationState(
        pageIndex: Int,
        totalPages: Int,
        prevPreview: PagePreviewData?,
        nextPreview: PagePreviewData?
    ) {
        if (pageIndex != currentPageIndex) {
            snapHandler.removeCallbacks(awaitingTimeoutRunnable)
            awaitingSwipedPageIndex = null
            pageScrollAnimator?.cancel()
            pageScrollAnimator = null
            swipeOffsetX = 0f
            swipeOffsetY = 0f
            cacheDirty = true
        }
        currentPageIndex = pageIndex
        totalPageCount = totalPages.coerceAtLeast(1)
        prevPagePreview = prevPreview
        nextPagePreview = nextPreview
    }

    private fun pageGapScreenPx(): Float = 28f * resources.displayMetrics.density
    private fun pageStrideX(): Float = pageWidth * baseFitScale * viewScale + pageGapScreenPx()
    private fun pageStrideY(): Float = pageHeight * baseFitScale * viewScale + pageGapScreenPx()

    override fun computeScroll() {
        if (panFlingScroller.computeScrollOffset()) {
            panX = panFlingScroller.currX.toFloat()
            panY = panFlingScroller.currY.toFloat()
            postInvalidateOnAnimation()
        }
    }

    fun resetZoom() {
        pageScrollAnimator?.cancel()
        pageScrollAnimator = null
        panFlingScroller.forceFinished(true)
        awaitingSwipedPageIndex = null
        snapHandler.removeCallbacks(awaitingTimeoutRunnable)
        recomputeFitTransform(resetZoom = true)
        swipeOffsetX = 0f
        swipeOffsetY = 0f
        onZoomChanged?.invoke(100)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            recomputeFitTransform(resetZoom = oldw == 0 || oldh == 0)
            cacheDirty = true
        }
    }

    private fun clearLiveLayer() {
        liveVectorPath.rewind()
        hasLiveLayerInk = false
        lastLivePoint = null
        liveSegmentCount = 0
        liveSmoothVel = 0f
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
        val margin = 24f
        val availW = (width - margin * 2f).coerceAtLeast(100f)
        val availH = (height - margin * 2f).coerceAtLeast(100f)
        baseFitScale = min(availW / pageWidth, availH / pageHeight)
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
        drawMatrix.postTranslate(panX + swipeOffsetX, panY + swipeOffsetY)
        drawMatrix.invert(inverseMatrix)
    }

    private fun screenToPage(sx: Float, sy: Float): Pair<Float, Float> {
        updateMatrices()
        val pts = floatArrayOf(sx, sy)
        inverseMatrix.mapPoints(pts)
        return pts[0] to pts[1]
    }

    private fun renderCommittedPageVector(canvas: Canvas, isDarkPaper: Boolean) {
        val pdf = pdfBackgroundBitmap
        if (pdf != null && !pdf.isRecycled) {
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), pdfBitmapPaint)
        } else {
            PageTemplateRenderer.drawTemplate(canvas, pageWidth, pageHeight, paperTemplate, paperColorHex)
        }
        StrokeCanvasRenderer.renderPageContent(canvas, pageContent, imageDir, isDarkPaper)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun rebuildRenderNode(node: RenderNode, isDarkPaper: Boolean) {
        val w = ceil(pageWidth).toInt().coerceAtLeast(1)
        val h = ceil(pageHeight).toInt().coerceAtLeast(1)
        node.setPosition(0, 0, w, h)
        node.clipToBounds = true
        val recordingCanvas = node.beginRecording(w, h)
        try {
            // Pure vector display list — never call setUseCompositingLayer(true, ...) so zoom stays razor sharp!
            renderCommittedPageVector(recordingCanvas, isDarkPaper)
        } finally {
            node.endRecording()
        }
        cacheDirty = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        updateMatrices()
        val isDarkPaper = pdfBackgroundBitmap == null && PaperColorPalette.isDarkPaper(paperColorHex)

        canvas.save()
        canvas.concat(drawMatrix)

        // Subtle elevation shadow around the paper sheet
        canvas.drawRoundRect(
            RectF(6f, 10f, pageWidth + 10f, pageHeight + 14f),
            12f,
            12f,
            pageShadowPaint
        )

        // Draw committed page as pure vectors (GPU RenderNode display list on API 29+, direct vector fallback on API 26-28)
        val node = pageRenderNode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated && node != null) {
            if (cacheDirty || !node.hasDisplayList()) {
                rebuildRenderNode(node, isDarkPaper)
            }
            canvas.drawRenderNode(node)
        } else {
            renderCommittedPageVector(canvas, isDarkPaper)
            cacheDirty = false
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

        // Draw adjacent scrolling page preview right alongside/below when finger-scrolling
        val scrollOffset = if (toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL) swipeOffsetX else swipeOffsetY
        if (abs(scrollOffset) > 0.5f) {
            val stridePageUnits = (if (toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL) pageWidth else pageHeight) +
                (pageGapScreenPx() / (baseFitScale * viewScale).coerceAtLeast(0.01f))
            val isHorizontal = toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL
            if (scrollOffset > 0.5f && currentPageIndex > 0) {
                val dx = if (isHorizontal) -stridePageUnits else 0f
                val dy = if (isHorizontal) 0f else -stridePageUnits
                drawAdjacentPageSheet(canvas, dx, dy, prevPagePreview, isNewPageGhost = false)
            } else if (scrollOffset < -0.5f) {
                val dx = if (isHorizontal) stridePageUnits else 0f
                val dy = if (isHorizontal) 0f else stridePageUnits
                drawAdjacentPageSheet(canvas, dx, dy, nextPagePreview, isNewPageGhost = currentPageIndex >= totalPageCount - 1)
            }
        }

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

        // Selection bounding box & scale handle
        if (!activeSelection.isEmpty) {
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
    }

    private fun drawAdjacentPageSheet(
        canvas: Canvas,
        offsetX: Float,
        offsetY: Float,
        preview: PagePreviewData?,
        isNewPageGhost: Boolean
    ) {
        val w = preview?.widthPt ?: pageWidth
        val h = preview?.heightPt ?: pageHeight
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.drawRoundRect(RectF(6f, 10f, w + 10f, h + 14f), 12f, 12f, pageShadowPaint)
        if (isNewPageGhost && preview == null) {
            PageTemplateRenderer.drawTemplate(canvas, w, h, paperTemplate, paperColorHex)
            canvas.drawText("+ New Page", w * 0.5f, h * 0.5f, ghostTextPaint)
        } else if (preview != null) {
            val pdf = preview.pdfBitmap
            if (pdf != null && !pdf.isRecycled) {
                canvas.drawColor(Color.WHITE)
                canvas.drawBitmap(pdf, null, RectF(0f, 0f, w, h), pdfBitmapPaint)
            } else {
                PageTemplateRenderer.drawTemplate(canvas, w, h, preview.template, preview.paperColorHex)
            }
            val isDark = pdf == null && PaperColorPalette.isDarkPaper(preview.paperColorHex)
            StrokeCanvasRenderer.renderPageContent(canvas, preview.content, imageDir, isDark)
        } else {
            PageTemplateRenderer.drawTemplate(canvas, w, h, paperTemplate, paperColorHex)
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

    private fun findStylusPointerIndex(event: MotionEvent): Int {
        for (i in 0 until event.pointerCount) {
            val tt = event.getToolType(i)
            if (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER) {
                return i
            }
        }
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

        // Immediately claim touch stream & enable unbuffered low-latency dispatch on first contact!
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            runCatching { requestUnbufferedDispatch(event) }
        }

        // Priority 1: Scan ALL pointers for S-Pen / stylus — even if palm is already resting on the screen!
        val stylusIndex = findStylusPointerIndex(event)
        if (stylusIndex >= 0) {
            lastStylusSeenTimeMs = SystemClock.uptimeMillis()
            val stylusAction = mapPointerAction(event, stylusIndex)
            val stylusPointerId = event.getPointerId(stylusIndex)

            if (stylusAction == MotionEvent.ACTION_DOWN) {
                // Cancel any accidental palm/finger swipe or block drag when S-Pen touches down
                if (isFingerSwipingPage) {
                    isFingerSwipingPage = false
                    swipeOffsetX = 0f
                    swipeOffsetY = 0f
                }
                if (fingerControllingBlock) {
                    fingerControllingBlock = false
                    isDraggingBlock = false
                    isResizingBlock = false
                    blockGestureDownTarget = null
                    pendingEraseSnapshot = null
                }
                isMultiTouchGesture = false
                livePointerId = stylusPointerId
                val stylusToolType = event.getToolType(stylusIndex)
                val stylusEraserActive = stylusToolType == MotionEvent.TOOL_TYPE_ERASER ||
                    (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                latchedGestureTool = if (stylusEraserActive) ToolType.ERASER else toolConfig.toolType
            }

            if (stylusPointerId == livePointerId || stylusAction == MotionEvent.ACTION_DOWN) {
                val activeTool = latchedGestureTool ?: toolConfig.toolType
                if (activeTool.isDrawingTool && toolConfig.motionPredictionEnabled) {
                    motionPredictor?.record(event)
                }
                val (px, py) = screenToPage(event.getX(stylusIndex), event.getY(stylusIndex))
                dispatchPointerToTool(event, stylusIndex, stylusAction, px, py, activeTool)
                if (stylusAction == MotionEvent.ACTION_UP || stylusAction == MotionEvent.ACTION_CANCEL) {
                    latchedGestureTool = null
                    livePointerId = -1
                }
                return true
            }
            return true
        }

        // If a stylus stroke is actively finishing with ACTION_CANCEL, close it cleanly
        if (livePointerId != -1 && action == MotionEvent.ACTION_CANCEL) {
            cancelActiveStroke()
            return true
        }

        // Priority 2: Multi-touch pinch/zoom, 2-finger tap undo, 3-finger tap redo, and 2-finger swipe (in OFF mode)
        if (event.pointerCount >= 2 || isMultiTouchGesture) {
            handleMultiTouch(event)
            return true
        }

        // Priority 3: Single non-stylus finger touch
        val touchMajor = event.getTouchMajor(0)
        val isPalmSized = touchMajor > 118f
        if (isPalmSized) return true // Ignore resting palm immediately

        val allowFingerDrawing = toolConfig.palmRejectionMode == PalmRejectionMode.OFF
        if (!allowFingerDrawing || toolConfig.toolType == ToolType.HAND) {
            val (px, py) = screenToPage(event.x, event.y)
            if (action == MotionEvent.ACTION_DOWN) {
                fingerControllingBlock = isPointOnNotionBlockOrHandle(px, py)
            }
            if (fingerControllingBlock) {
                // Allow moving, resizing, and tapping Notion blocks with finger even in STYLUS_ONLY mode!
                handleBlockTool(action, px, py)
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    fingerControllingBlock = false
                }
                return true
            }
            // Finger smoothly scrolls between pages (or pans when zoomed in) & clears block selection on empty tap
            handleFingerNavigation(event, px, py)
            return true
        }

        // Finger drawing mode (PalmRejectionMode.OFF)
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
        when (effectiveTool) {
            ToolType.HAND, ToolType.IMAGE -> handleFingerNavigation(event, px, py)
            ToolType.FOUNTAIN, ToolType.BALLPOINT, ToolType.BRUSH, ToolType.PENCIL, ToolType.HIGHLIGHTER ->
                handleInkTool(event, pointerIndex, action, px, py, effectiveTool)
            ToolType.ERASER -> handleEraserTool(event, pointerIndex, action, px, py)
            ToolType.LASSO -> handleLassoTool(action, px, py)
            ToolType.SHAPE -> handleShapeTool(action, px, py)
            ToolType.TEXT -> handleTextTool(action, px, py)
            ToolType.BLOCK -> handleBlockTool(action, px, py)
            ToolType.LASER -> handleLaserTool(action, px, py)
        }
    }

    private fun handleMultiTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !isMultiTouchGesture) {
            cancelActiveStroke()
            pageScrollAnimator?.cancel()
            pageScrollAnimator = null
            panFlingScroller.forceFinished(true)
            velocityTracker?.recycle()
            velocityTracker = null
            isFingerSwipingPage = false
            swipeOffsetX = 0f
            swipeOffsetY = 0f
            isMultiTouchGesture = true
            gestureDownTime = SystemClock.uptimeMillis()
            gestureMovedSignificantly = false
            maxPointersInGesture = event.pointerCount
            lastPanFocusX = focusX(event)
            lastPanFocusY = focusY(event)
            multiSwipeStartX = lastPanFocusX
            multiSwipeStartY = lastPanFocusY
        } else if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            maxPointersInGesture = max(maxPointersInGesture, event.pointerCount)
            lastPanFocusX = focusX(event)
            lastPanFocusY = focusY(event)
        }

        scaleDetector.onTouchEvent(event)

        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount >= 2) {
            val fx = focusX(event)
            val fy = focusY(event)
            val dx = fx - lastPanFocusX
            val dy = fy - lastPanFocusY
            if (hypot(dx, dy) > 6f) {
                gestureMovedSignificantly = true
            }
            if (viewScale > 1.05f) {
                panX += dx
                panY += dy
            }
            lastPanFocusX = fx
            lastPanFocusY = fy
            invalidate()
        }

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val duration = SystemClock.uptimeMillis() - gestureDownTime
            val totalDx = lastPanFocusX - multiSwipeStartX
            val totalDy = lastPanFocusY - multiSwipeStartY
            if (!gestureMovedSignificantly && duration < 280L) {
                if (maxPointersInGesture == 2 && toolConfig.twoFingerUndoEnabled) {
                    onTwoFingerUndo?.invoke()
                } else if (maxPointersInGesture >= 3 && toolConfig.threeFingerRedoEnabled) {
                    onThreeFingerRedo?.invoke()
                }
            } else if (viewScale <= 1.08f && maxPointersInGesture == 2 && !scaleDetector.isInProgress) {
                maybeTriggerPageSwipe(totalDx, totalDy, duration)
            }
            isMultiTouchGesture = false
            maxPointersInGesture = 0
            gestureMovedSignificantly = false
        }
    }

    private fun handleFingerNavigation(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pageScrollAnimator?.cancel()
                pageScrollAnimator = null
                panFlingScroller.forceFinished(true)
                awaitingSwipedPageIndex = null
                snapHandler.removeCallbacks(awaitingTimeoutRunnable)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }

                swipeStartX = event.x
                swipeStartY = event.y
                lastPanFocusX = event.x
                lastPanFocusY = event.y
                swipeStartTimeMs = SystemClock.uptimeMillis()
                fingerMovedSignificantly = false
                isFingerSwipingPage = true
                swipeOffsetX = 0f
                swipeOffsetY = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isFingerSwipingPage) return
                velocityTracker?.addMovement(event)
                val totalDx = event.x - swipeStartX
                val totalDy = event.y - swipeStartY
                if (hypot(totalDx, totalDy) > 12f) {
                    fingerMovedSignificantly = true
                }

                if (viewScale > 1.08f) {
                    // When zoomed in, pan freely around the page
                    panX += event.x - lastPanFocusX
                    panY += event.y - lastPanFocusY
                } else {
                    // 1:1 continuous scroll tracking along the chosen direction
                    when (toolConfig.pageScrollDirection) {
                        PageScrollDirection.HORIZONTAL -> {
                            swipeOffsetX = if (currentPageIndex == 0 && totalDx > 0f) totalDx * 0.30f else totalDx
                            swipeOffsetY = 0f
                        }
                        PageScrollDirection.VERTICAL -> {
                            swipeOffsetY = if (currentPageIndex == 0 && totalDy > 0f) totalDy * 0.30f else totalDy
                            swipeOffsetX = 0f
                        }
                    }
                }
                lastPanFocusX = event.x
                lastPanFocusY = event.y
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val wasSwiping = isFingerSwipingPage
                isFingerSwipingPage = false

                if (!fingerMovedSignificantly) {
                    swipeOffsetX = 0f
                    swipeOffsetY = 0f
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
                    } else if (selectedBlockId != null) {
                        selectedBlockId = null
                        onBlockSelected?.invoke(null)
                    }
                    invalidate()
                } else if (wasSwiping && viewScale > 1.08f) {
                    panFlingScroller.fling(
                        panX.toInt(), panY.toInt(),
                        vx.toInt(), vy.toInt(),
                        -12000, 12000,
                        -12000, 12000
                    )
                    postInvalidateOnAnimation()
                } else if (wasSwiping) {
                    settlePageScroll(vx, vy)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                isFingerSwipingPage = false
                animateSwipeOffsetTo(0f, onComplete = null)
            }
        }
    }

    private fun settlePageScroll(vx: Float, vy: Float) {
        val isHorizontal = toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL
        val offset = if (isHorizontal) swipeOffsetX else swipeOffsetY
        val velocity = if (isHorizontal) vx else vy
        val stride = if (isHorizontal) pageStrideX() else pageStrideY()
        val density = resources.displayMetrics.density
        val distThreshold = stride * 0.22f
        val flingMinPx = 18f * density
        val flingVelThreshold = 650f

        val goNext = (offset <= -distThreshold) || (velocity <= -flingVelThreshold && offset <= -flingMinPx)
        val goPrev = currentPageIndex > 0 && ((offset >= distThreshold) || (velocity >= flingVelThreshold && offset >= flingMinPx))

        when {
            goNext -> animateSwipeOffsetTo(-stride) {
                awaitingSwipedPageIndex = currentPageIndex + 1
                snapHandler.removeCallbacks(awaitingTimeoutRunnable)
                snapHandler.postDelayed(awaitingTimeoutRunnable, 400L)
                onSwipeNextPage?.invoke()
            }
            goPrev -> animateSwipeOffsetTo(stride) {
                awaitingSwipedPageIndex = currentPageIndex - 1
                snapHandler.removeCallbacks(awaitingTimeoutRunnable)
                snapHandler.postDelayed(awaitingTimeoutRunnable, 400L)
                onSwipePrevPage?.invoke()
            }
            else -> animateSwipeOffsetTo(0f, onComplete = null)
        }
    }

    private fun animateSwipeOffsetTo(target: Float, onComplete: (() -> Unit)?) {
        val isHorizontal = toolConfig.pageScrollDirection == PageScrollDirection.HORIZONTAL
        val start = if (isHorizontal) swipeOffsetX else swipeOffsetY
        if (abs(target - start) < 1f) {
            if (isHorizontal) swipeOffsetX = target else swipeOffsetY = target
            invalidate()
            onComplete?.invoke()
            return
        }
        val stride = (if (isHorizontal) pageStrideX() else pageStrideY()).coerceAtLeast(1f)
        val durationMs = ((abs(target - start) / stride) * 280f).toLong().coerceIn(140L, 280L)
        pageScrollAnimator?.cancel()
        var cancelled = false
        val anim = ValueAnimator.ofFloat(start, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { va ->
                val v = va.animatedValue as Float
                if (isHorizontal) {
                    swipeOffsetX = v
                    swipeOffsetY = 0f
                } else {
                    swipeOffsetY = v
                    swipeOffsetX = 0f
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (pageScrollAnimator === this@apply) {
                        pageScrollAnimator = null
                    }
                    if (!cancelled) {
                        onComplete?.invoke()
                    }
                }
            })
        }
        pageScrollAnimator = anim
        anim.start()
    }

    private fun maybeTriggerPageSwipe(totalDx: Float, totalDy: Float, durationMs: Long) {
        val density = resources.displayMetrics.density
        val minDistancePx = 76f * density
        val fastFlickPx = 42f * density
        val isFast = durationMs < 260L

        when (toolConfig.pageScrollDirection) {
            PageScrollDirection.HORIZONTAL -> {
                val dominant = abs(totalDx) > abs(totalDy) * 1.15f
                if (dominant && (abs(totalDx) >= minDistancePx || (isFast && abs(totalDx) >= fastFlickPx))) {
                    if (totalDx < 0f) onSwipeNextPage?.invoke() else onSwipePrevPage?.invoke()
                }
            }
            PageScrollDirection.VERTICAL -> {
                val dominant = abs(totalDy) > abs(totalDx) * 1.15f
                if (dominant && (abs(totalDy) >= minDistancePx || (isFast && abs(totalDy) >= fastFlickPx))) {
                    if (totalDy < 0f) onSwipeNextPage?.invoke() else onSwipePrevPage?.invoke()
                }
            }
        }
    }

    private fun handleBlockTool(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                blockGestureStartX = px
                blockGestureStartY = py
                lastDragPageX = px
                lastDragPageY = py
                blockGestureMoved = false
                isDraggingBlock = false
                isResizingBlock = false
                blockGestureDownTarget = null

                val currentSel = selectedBlockId?.let { id -> pageContent.blocks.firstOrNull { it.id == id } }
                if (currentSel != null) {
                    val effH = LassoGeometry.effectiveBlockHeight(currentSel)
                    val hx = currentSel.x + currentSel.width + 4f
                    val hy = currentSel.y + effH + 4f
                    if (hypot(px - hx, py - hy) <= 38f) {
                        isResizingBlock = true
                        pendingEraseSnapshot = pageContent
                        blockGestureDownTarget = currentSel
                        return
                    }
                }

                val hit = LassoGeometry.hitTestBlock(pageContent.blocks, px, py)
                if (hit != null) {
                    blockWasSelectedOnDown = (selectedBlockId == hit.id)
                    blockGestureDownTarget = hit
                    pendingEraseSnapshot = pageContent
                    isDraggingBlock = true
                    if (selectedBlockId != hit.id) {
                        selectedBlockId = hit.id
                        onBlockSelected?.invoke(hit.id)
                    }
                    invalidate()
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
                    else if (isResizingBlock) {
                        b.copy(
                            width = (b.width + dx).coerceIn(180f, pageWidth - b.x - 10f),
                            height = (b.height + dy).coerceIn(68f, pageHeight - b.y - 10f)
                        )
                    } else {
                        b.copy(
                            x = (b.x + dx).coerceIn(0f, (pageWidth - b.width).coerceAtLeast(0f)),
                            y = (b.y + dy).coerceIn(0f, (pageHeight - LassoGeometry.effectiveBlockHeight(b)).coerceAtLeast(0f))
                        )
                    }
                }
                pageContent = pageContent.copy(blocks = updatedBlocks)
                cacheDirty = true
                invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val target = blockGestureDownTarget
                val prev = pendingEraseSnapshot
                val wasMoved = blockGestureMoved
                isDraggingBlock = false
                isResizingBlock = false
                pendingEraseSnapshot = null
                blockGestureDownTarget = null

                if (wasMoved && prev != null && prev != pageContent) {
                    onContentMutated?.invoke(prev, pageContent)
                } else if (!wasMoved && target != null) {
                    if (LassoGeometry.isReferenceLinkBadgeHit(target, px, py)) {
                        onReferenceLinkClicked?.invoke(target.sourceNotebookId!!, target.sourcePageIndex ?: 0)
                    } else {
                        val tabIdx = LassoGeometry.hitTestTabHeaderIndex(target, px, py)
                        if (tabIdx != null) {
                            onToggleBlockTab?.invoke(target.id, tabIdx)
                        } else if (LassoGeometry.isToggleHeaderHit(target, px, py)) {
                            onToggleBlockExpand?.invoke(target.id)
                        } else if (prev != null && blockWasSelectedOnDown) {
                            onRequestEditBlock?.invoke(target)
                        }
                    }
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
        val isDarkPaper = pdfBackgroundBitmap == null && PaperColorPalette.isDarkPaper(paperColorHex)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePoints.clear()
                predictedPoints.clear()
                clearLiveLayer()
                snappedPreviewShape = null
                val pressure = extractPressure(event, pointerIndex)
                val firstPt = StrokePoint(px, py, pressure, event.eventTime)
                activePoints.add(firstPt)
                lastLivePoint = firstPt
                lastSnapCheckX = px
                lastSnapCheckY = py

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
                // Ingest batched high-frequency historical events directly into the pure-vector live Path
                for (h in 0 until event.historySize) {
                    val (hx, hy) = screenToPage(event.getHistoricalX(pointerIndex, h), event.getHistoricalY(pointerIndex, h))
                    val hp = extractHistoricalPressure(event, pointerIndex, h)
                    val pt = StrokePoint(hx, hy, hp, event.getHistoricalEventTime(h))
                    activePoints.add(pt)
                    if (snappedPreviewShape == null) {
                        appendLiveSample(pt, effectiveTool)
                    }
                }

                val pressure = extractPressure(event, pointerIndex)
                val curr = StrokePoint(px, py, pressure, event.eventTime)
                activePoints.add(curr)
                if (snappedPreviewShape == null) {
                    appendLiveSample(curr, effectiveTool)
                }

                if (hypot(px - lastSnapCheckX, py - lastSnapCheckY) > 14f) {
                    if (snappedPreviewShape != null) {
                        snappedPreviewShape = null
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
                                StrokePoint(prx, pry, predicted.getPressure(i).coerceIn(0.05f, 1f), predicted.eventTime)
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
                clearLiveLayer()
                val previous = pageContent
                val snapped = snappedPreviewShape
                snappedPreviewShape = null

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
                    // Pre-warm vector Path cache so the next frame draws instantly with zero jank
                    StrokeCanvasRenderer.getOrBuildStrokeGeometry(committed, isDarkPaper)
                    previous.copy(strokes = previous.strokes + committed)
                } else {
                    previous
                }

                activePoints.clear()
                if (updated !== previous) {
                    pageContent = updated
                    cacheDirty = true
                    onContentMutated?.invoke(previous, updated)
                }
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveStroke()
            }
        }
    }

    private fun handleEraserTool(event: MotionEvent, pointerIndex: Int, action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                pendingEraseSnapshot = pageContent
                lastEraserPoint = px to py
                applyEraserAt(px, py)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var prev = lastEraserPoint
                // Ingest historical points AND interpolate fast sweeps so thin strokes are never skipped
                for (h in 0 until event.historySize) {
                    val (hx, hy) = screenToPage(event.getHistoricalX(pointerIndex, h), event.getHistoricalY(pointerIndex, h))
                    if (prev != null) {
                        sweepEraser(prev.first, prev.second, hx, hy)
                    } else {
                        applyEraserAt(hx, hy)
                    }
                    prev = hx to hy
                }
                if (prev != null) {
                    sweepEraser(prev.first, prev.second, px, py)
                } else {
                    applyEraserAt(px, py)
                }
                lastEraserPoint = px to py
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val startSnap = pendingEraseSnapshot
                pendingEraseSnapshot = null
                lastEraserPoint = null
                if (startSnap != null && startSnap != pageContent) {
                    onContentMutated?.invoke(startSnap, pageContent)
                }
                invalidate()
            }
        }
    }

    private fun sweepEraser(x0: Float, y0: Float, x1: Float, y1: Float) {
        val dist = hypot(x1 - x0, y1 - y0)
        val step = max(6f, toolConfig.eraserRadius * 0.45f)
        if (dist <= step) {
            applyEraserAt(x1, y1)
            return
        }
        val count = (dist / step).toInt().coerceAtMost(24)
        for (i in 1..count) {
            val t = i.toFloat() / count.toFloat()
            applyEraserAt(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
        }
    }

    private fun applyEraserAt(px: Float, py: Float) {
        val radius = toolConfig.eraserRadius
        val hlOnly = toolConfig.eraseHighlighterOnly
        val updatedStrokes = when (toolConfig.eraserMode) {
            EraserMode.STROKE -> pageContent.strokes.filterNot { stroke ->
                (!hlOnly || stroke.toolType == ToolType.HIGHLIGHTER) &&
                    LassoGeometry.hitTestStroke(stroke, px, py, radius)
            }
            EraserMode.PARTIAL -> pageContent.strokes.flatMap { stroke ->
                if (!hlOnly || stroke.toolType == ToolType.HIGHLIGHTER) {
                    LassoGeometry.eraseStrokePartially(stroke, px, py, radius)
                } else {
                    listOf(stroke)
                }
            }
        }

        val updatedShapes = if (!hlOnly && toolConfig.eraserMode == EraserMode.STROKE) {
            pageContent.shapes.filterNot { LassoGeometry.hitTestShape(it, px, py, radius) }
        } else pageContent.shapes

        if (updatedStrokes.size != pageContent.strokes.size ||
            updatedShapes.size != pageContent.shapes.size ||
            updatedStrokes != pageContent.strokes
        ) {
            pageContent = pageContent.copy(strokes = updatedStrokes, shapes = updatedShapes)
            cacheDirty = true
        }
    }

    private fun handleLassoTool(action: Int, px: Float, py: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val bounds = LassoGeometry.computeSelectionBounds(pageContent, activeSelection)
                if (bounds != null) {
                    val handleDist = hypot(px - bounds.right, py - bounds.bottom)
                    if (handleDist < 36f) {
                        isScalingSelection = true
                        scalePivotX = bounds.centerX
                        scalePivotY = bounds.centerY
                        scaleStartDist = max(20f, hypot(px - scalePivotX, py - scalePivotY))
                        pendingEraseSnapshot = pageContent
                        return
                    }
                    if (bounds.contains(px, py, padding = 16f)) {
                        isDraggingSelection = true
                        lastDragPageX = px
                        lastDragPageY = py
                        pendingEraseSnapshot = pageContent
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
                        pageContent = LassoGeometry.transformSelection(pageContent, activeSelection, dx = dx, dy = dy)
                        cacheDirty = true
                        invalidate()
                    }
                    isScalingSelection -> {
                        val currDist = max(20f, hypot(px - scalePivotX, py - scalePivotY))
                        val factor = (currDist / scaleStartDist).coerceIn(0.8f, 1.25f)
                        scaleStartDist = currDist
                        pageContent = LassoGeometry.transformSelection(
                            pageContent,
                            activeSelection,
                            scale = factor,
                            pivotX = scalePivotX,
                            pivotY = scalePivotY
                        )
                        cacheDirty = true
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
                    val prev = pendingEraseSnapshot
                    pendingEraseSnapshot = null
                    isDraggingSelection = false
                    isScalingSelection = false
                    if (prev != null && prev != pageContent) {
                        onContentMutated?.invoke(prev, pageContent)
                    }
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
                    cacheDirty = true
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
            val existing = pageContent.textBoxes.lastOrNull { tb ->
                val estH = max(60f, tb.text.lines().size * tb.fontSizeSp * 1.4f + 20f)
                px in (tb.x - 16f)..(tb.x + tb.width + 16f) && py in (tb.y - 16f)..(tb.y + estH)
            }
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
        snapHandler.removeCallbacks(snapRunnable)
        activePoints.clear()
        predictedPoints.clear()
        clearLiveLayer()
        snappedPreviewShape = null
        activeShapeStart = null
        activeShapeEnd = null
        activeLassoPath.clear()
        latchedGestureTool = null
        livePointerId = -1
        fingerControllingBlock = false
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
            event.getPressure(pointerIndex).coerceIn(0.05f, 1f)
        } else {
            0.55f
        }
    }

    private fun extractHistoricalPressure(event: MotionEvent, pointerIndex: Int, historyPos: Int): Float {
        return if (event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_STYLUS) {
            event.getHistoricalPressure(pointerIndex, historyPos).coerceIn(0.05f, 1f)
        } else {
            0.55f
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

    override fun onDetachedFromWindow() {
        snapHandler.removeCallbacks(snapRunnable)
        snapHandler.removeCallbacks(awaitingTimeoutRunnable)
        pageScrollAnimator?.cancel()
        pageScrollAnimator = null
        velocityTracker?.recycle()
        velocityTracker = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pageRenderNode?.discardDisplayList()
        }
        super.onDetachedFromWindow()
    }
}

@Composable
fun HandwritingCanvas(
    modifier: Modifier = Modifier,
    pageWidth: Float,
    pageHeight: Float,
    template: PaperTemplate,
    paperColorHex: String,
    pdfBitmap: Bitmap?,
    imageDir: File?,
    content: PageContent,
    contentVersion: Long,
    toolConfig: CanvasToolConfig,
    selection: SelectionSet,
    selectedBlockId: String? = null,
    resetZoomTrigger: Int = 0,
    currentPageIndex: Int = 0,
    totalPageCount: Int = 1,
    prevPagePreview: PagePreviewData? = null,
    nextPagePreview: PagePreviewData? = null,
    onContentMutated: (previous: PageContent, updated: PageContent) -> Unit,
    onSelectionChanged: (SelectionSet) -> Unit,
    onRequestTextInput: (pageX: Float, pageY: Float, existing: CanvasTextBox?) -> Unit,
    onZoomChanged: (Int) -> Unit,
    onTwoFingerUndo: () -> Unit,
    onThreeFingerRedo: () -> Unit,
    onBlockSelected: (String?) -> Unit = {},
    onRequestEditBlock: (CanvasBlock) -> Unit = {},
    onToggleBlockTab: (blockId: String, tabIndex: Int) -> Unit = { _, _ -> },
    onToggleBlockExpand: (blockId: String) -> Unit = {},
    onReferenceLinkClicked: (notebookId: String, pageIndex: Int) -> Unit = { _, _ -> },
    onSwipeNextPage: () -> Unit = {},
    onSwipePrevPage: () -> Unit = {}
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            HandwritingCanvasView(ctx).apply {
                this.tag = resetZoomTrigger
            }
        },
        update = { view ->
            view.configurePage(pageWidth, pageHeight, template, paperColorHex, pdfBitmap, imageDir)
            view.setToolConfig(toolConfig)
            view.setContent(content, contentVersion)
            view.setSelection(selection)
            view.setSelectedBlockId(selectedBlockId)
            view.setPageNavigationState(currentPageIndex, totalPageCount, prevPagePreview, nextPagePreview)
            view.onContentMutated = onContentMutated
            view.onSelectionChanged = onSelectionChanged
            view.onRequestTextInput = onRequestTextInput
            view.onZoomChanged = onZoomChanged
            view.onTwoFingerUndo = onTwoFingerUndo
            view.onThreeFingerRedo = onThreeFingerRedo
            view.onBlockSelected = onBlockSelected
            view.onRequestEditBlock = onRequestEditBlock
            view.onToggleBlockTab = onToggleBlockTab
            view.onToggleBlockExpand = onToggleBlockExpand
            view.onReferenceLinkClicked = onReferenceLinkClicked
            view.onSwipeNextPage = onSwipeNextPage
            view.onSwipePrevPage = onSwipePrevPage
            if (view.tag != resetZoomTrigger) {
                view.tag = resetZoomTrigger
                view.resetZoom()
            }
        }
    )
}

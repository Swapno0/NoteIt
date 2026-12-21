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
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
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
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import java.io.File
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class CanvasToolConfig(
    val toolType: ToolType = ToolType.FOUNTAIN,
    val colorArgb: Long = 0xFF1E293B,
    val strokeWidth: Float = 4.5f,
    val opacity: Float = 1f,
    val pressureSensitivity: Float = 0.72f,
    val smoothing: Float = 0.5f,
    val eraserMode: EraserMode = EraserMode.STROKE,
    val eraserRadius: Float = 26f,
    val eraseHighlighterOnly: Boolean = false,
    val shapeType: ShapeType = ShapeType.RECTANGLE,
    val shapeFillEnabled: Boolean = false,
    val shapeDashed: Boolean = false,
    val autoShapeSnapEnabled: Boolean = true,
    val palmRejectionMode: PalmRejectionMode = PalmRejectionMode.AUTO_STYLUS_PRIORITY,
    val motionPredictionEnabled: Boolean = true,
    val twoFingerUndoEnabled: Boolean = true,
    val threeFingerRedoEnabled: Boolean = true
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
    private var handTapDownX = 0f
    private var handTapDownY = 0f
    private var handTapMoved = false

    // Offscreen committed bitmap cache (for buttery 120Hz active stroke rendering)
    private var committedBitmap: Bitmap? = null
    private var committedCanvas: Canvas? = null
    private var cacheDirty = true

    // Viewport transform (scale + pan in screen px)
    private var viewScale = 1f
    private var baseFitScale = 1f
    private var panX = 0f
    private var panY = 0f
    private val inverseMatrix = Matrix()
    private val drawMatrix = Matrix()

    // Active gesture / stroke state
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
    private var activePointerId = -1
    private var isMultiTouchGesture = false
    private var maxPointersInGesture = 0
    private var gestureDownTime = 0L
    private var gestureMovedSignificantly = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f
    private var lastStylusSeenTimeMs = 0L
    private var lastEraserPoint: Pair<Float, Float>? = null
    private var pendingEraseSnapshot: PageContent? = null

    // Hold-to-snap shape recognition
    private val snapHandler = Handler(Looper.getMainLooper())
    private var snappedPreviewShape: CanvasShape? = null
    private var lastSnapCheckX = 0f
    private var lastSnapCheckY = 0f
    private val snapRunnable = Runnable {
        if (toolConfig.autoShapeSnapEnabled && toolConfig.toolType.isInkPen && activePoints.size >= 6) {
            val recognized = ShapeRecognizer.recognize(activePoints)
            if (recognized != null) {
                snappedPreviewShape = ShapeRecognizer.toCanvasShape(
                    recognized = recognized,
                    colorArgb = toolConfig.colorArgb,
                    strokeWidth = toolConfig.strokeWidth,
                    opacity = toolConfig.opacity
                )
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
        color = Color.argb(140, 239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val newScale = (viewScale * factor).coerceIn(0.5f, 5.0f)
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
        setLayerType(LAYER_TYPE_HARDWARE, null)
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
            allocateOffscreenBuffer()
        }
        if (sizeChanged || styleChanged) {
            cacheDirty = true
            invalidate()
        }
    }

    fun setContent(content: PageContent, version: Long) {
        if (version == contentVersion && content == pageContent) return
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

    fun resetZoom() {
        recomputeFitTransform(resetZoom = true)
        onZoomChanged?.invoke(100)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            recomputeFitTransform(resetZoom = oldw == 0 || oldh == 0)
            allocateOffscreenBuffer()
            cacheDirty = true
        }
    }

    private fun allocateOffscreenBuffer() {
        val targetW = pageWidth.toInt().coerceIn(300, 1600)
        val targetH = pageHeight.toInt().coerceIn(300, 2200)
        if (committedBitmap?.width == targetW && committedBitmap?.height == targetH) return
        committedBitmap?.recycle()
        committedBitmap = runCatching {
            Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        committedCanvas = committedBitmap?.let { Canvas(it) }
        cacheDirty = true
    }

    private fun recomputeFitTransform(resetZoom: Boolean) {
        if (width <= 0 || height <= 0) return
        val margin = 28f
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
        drawMatrix.postTranslate(panX, panY)
        drawMatrix.invert(inverseMatrix)
    }

    private fun screenToPage(sx: Float, sy: Float): Pair<Float, Float> {
        updateMatrices()
        val pts = floatArrayOf(sx, sy)
        inverseMatrix.mapPoints(pts)
        return pts[0] to pts[1]
    }

    private fun rebuildOffscreenCache() {
        val bmp = committedBitmap ?: return
        val c = committedCanvas ?: return
        c.save()
        val scaleX = bmp.width / pageWidth
        val scaleY = bmp.height / pageHeight
        c.scale(scaleX, scaleY)

        val pdf = pdfBackgroundBitmap
        if (pdf != null && !pdf.isRecycled) {
            c.drawColor(Color.WHITE)
            c.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), null)
        } else {
            PageTemplateRenderer.drawTemplate(c, pageWidth, pageHeight, paperTemplate, paperColorHex)
        }

        val isDark = pdf == null && PaperColorPalette.isDarkPaper(paperColorHex)
        StrokeCanvasRenderer.renderPageContent(c, pageContent, imageDir, isDark)
        c.restore()
        cacheDirty = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cacheDirty) {
            rebuildOffscreenCache()
        }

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

        // Draw cached committed page
        val bmp = committedBitmap
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, pageWidth, pageHeight), null)
        } else {
            PageTemplateRenderer.drawTemplate(canvas, pageWidth, pageHeight, paperTemplate, paperColorHex)
            StrokeCanvasRenderer.renderPageContent(canvas, pageContent, imageDir, isDarkPaper)
        }

        // Crisp page border
        canvas.drawRect(0f, 0f, pageWidth, pageHeight, pageBorderPaint)

        // Active shape snap preview replaces active raw stroke while holding still
        val snapPreview = snappedPreviewShape
        if (snapPreview != null) {
            StrokeCanvasRenderer.drawShape(canvas, snapPreview)
        } else if (activePoints.isNotEmpty() && toolConfig.toolType.isDrawingTool) {
            val previewPoints = if (toolConfig.motionPredictionEnabled && predictedPoints.isNotEmpty()) {
                activePoints + predictedPoints
            } else {
                activePoints
            }
            val liveStroke = InkStroke(
                id = "live",
                toolType = toolConfig.toolType,
                colorArgb = toolConfig.colorArgb,
                strokeWidth = toolConfig.strokeWidth,
                opacity = toolConfig.opacity,
                pressureSensitivity = toolConfig.pressureSensitivity,
                smoothing = toolConfig.smoothing,
                points = previewPoints
            )
            StrokeCanvasRenderer.drawStroke(canvas, liveStroke, isDarkPaper)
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
                // Glowing tip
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

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val toolType = event.getToolType(0)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        if (isStylus) {
            lastStylusSeenTimeMs = SystemClock.uptimeMillis()
        }

        // Palm rejection check for single-finger non-stylus touches
        if (event.pointerCount == 1 && !isStylus && toolConfig.toolType != ToolType.HAND) {
            val now = SystemClock.uptimeMillis()
            val touchMajor = event.getTouchMajor(0)
            val isPalmSized = touchMajor > 110f
            val blockedByMode = when (toolConfig.palmRejectionMode) {
                PalmRejectionMode.STYLUS_ONLY -> true
                PalmRejectionMode.AUTO_STYLUS_PRIORITY -> (now - lastStylusSeenTimeMs) < 3000L || isPalmSized
                PalmRejectionMode.OFF -> false
            }
            if (blockedByMode) return true
        }

        // Handle multi-touch pan/zoom & tap undo/redo
        if (event.pointerCount >= 2 || isMultiTouchGesture) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !isMultiTouchGesture) {
                // Cancel any active stroke before starting pinch/pan
                cancelActiveStroke()
                isMultiTouchGesture = true
                gestureDownTime = SystemClock.uptimeMillis()
                gestureMovedSignificantly = false
                maxPointersInGesture = event.pointerCount
                lastPanFocusX = focusX(event)
                lastPanFocusY = focusY(event)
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
                panX += dx
                panY += dy
                lastPanFocusX = fx
                lastPanFocusY = fy
                invalidate()
            }

            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val duration = SystemClock.uptimeMillis() - gestureDownTime
                if (!gestureMovedSignificantly && duration < 280L) {
                    if (maxPointersInGesture == 2 && toolConfig.twoFingerUndoEnabled) {
                        onTwoFingerUndo?.invoke()
                    } else if (maxPointersInGesture >= 3 && toolConfig.threeFingerRedoEnabled) {
                        onThreeFingerRedo?.invoke()
                    }
                }
                isMultiTouchGesture = false
                maxPointersInGesture = 0
                gestureMovedSignificantly = false
            }
            return true
        }

        // Hardware stylus eraser tail or side button overrides active tool temporarily
        val stylusEraserActive = toolType == MotionEvent.TOOL_TYPE_ERASER ||
            (isStylus && (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0)
        val effectiveTool = if (stylusEraserActive) ToolType.ERASER else toolConfig.toolType

        val (px, py) = screenToPage(event.x, event.y)

        // Feed motion predictor for active drawing tools
        if (effectiveTool.isDrawingTool && toolConfig.motionPredictionEnabled) {
            motionPredictor?.record(event)
        }

        when (effectiveTool) {
            ToolType.HAND -> handlePanTool(event, px, py)
            ToolType.FOUNTAIN, ToolType.BALLPOINT, ToolType.BRUSH, ToolType.PENCIL, ToolType.HIGHLIGHTER ->
                handleInkTool(event, px, py, effectiveTool)
            ToolType.ERASER -> handleEraserTool(event, px, py)
            ToolType.LASSO -> handleLassoTool(event, px, py)
            ToolType.SHAPE -> handleShapeTool(event, px, py)
            ToolType.TEXT -> handleTextTool(event, px, py)
            ToolType.BLOCK -> handleBlockTool(event, px, py)
            ToolType.LASER -> handleLaserTool(event, px, py)
            ToolType.IMAGE -> handlePanTool(event, px, py)
        }

        return true
    }

    private fun handlePanTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                lastPanFocusX = event.x
                lastPanFocusY = event.y
                handTapDownX = event.x
                handTapDownY = event.y
                handTapMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastPanFocusX
                val dy = event.y - lastPanFocusY
                if (hypot(event.x - handTapDownX, event.y - handTapDownY) > 12f) {
                    handTapMoved = true
                }
                panX += dx
                panY += dy
                lastPanFocusX = event.x
                lastPanFocusY = event.y
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (!handTapMoved) {
                    // Allow tapping Flexcil reference link badges, Notion Tabs & Toggle headers while panning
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
                    }
                }
                activePointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
            }
        }
    }

    private fun handleBlockTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                blockGestureStartX = px
                blockGestureStartY = py
                lastDragPageX = px
                lastDragPageY = py
                blockGestureMoved = false
                isDraggingBlock = false
                isResizingBlock = false
                blockGestureDownTarget = null

                // First check resize handle on currently selected block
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
                    blockGestureDownTarget = hit
                    pendingEraseSnapshot = pageContent
                    isDraggingBlock = true
                    if (selectedBlockId != hit.id) {
                        selectedBlockId = hit.id
                        onBlockSelected?.invoke(hit.id)
                    }
                    invalidate()
                } else {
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
                        } else if (prev != null && selectedBlockId == target.id) {
                            // Tapping a selected block body opens the Notion Block Editor dialog
                            onRequestEditBlock?.invoke(target)
                        }
                    }
                }
                invalidate()
            }
        }
    }

    private fun handleInkTool(event: MotionEvent, px: Float, py: Float, effectiveTool: ToolType) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePoints.clear()
                predictedPoints.clear()
                snappedPreviewShape = null
                val pressure = extractPressure(event, event.getToolType(0))
                activePoints.add(StrokePoint(px, py, pressure, event.eventTime))
                lastSnapCheckX = px
                lastSnapCheckY = py
                scheduleSnapTimer()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // Ingest batched high-frequency historical events for silky curves
                for (h in 0 until event.historySize) {
                    val (hx, hy) = screenToPage(event.getHistoricalX(h), event.getHistoricalY(h))
                    val hp = event.getHistoricalPressure(h).coerceIn(0.05f, 1f)
                    activePoints.add(StrokePoint(hx, hy, hp, event.getHistoricalEventTime(h)))
                }
                val pressure = extractPressure(event, event.getToolType(0))
                activePoints.add(StrokePoint(px, py, pressure, event.eventTime))

                if (hypot(px - lastSnapCheckX, py - lastSnapCheckY) > 12f) {
                    snappedPreviewShape = null
                    lastSnapCheckX = px
                    lastSnapCheckY = py
                    scheduleSnapTimer()
                }

                // Update predicted tip points
                predictedPoints.clear()
                if (toolConfig.motionPredictionEnabled) {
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

    private fun handleEraserTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pendingEraseSnapshot = pageContent
                lastEraserPoint = px to py
                applyEraserAt(px, py)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                lastEraserPoint = px to py
                applyEraserAt(px, py)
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
            updatedStrokes != pageContent.strokes ||
            updatedShapes.size != pageContent.shapes.size
        ) {
            pageContent = pageContent.copy(strokes = updatedStrokes, shapes = updatedShapes)
            cacheDirty = true
        }
    }

    private fun handleLassoTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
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
                // Start drawing new lasso polygon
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

    private fun handleShapeTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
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

    private fun handleTextTool(event: MotionEvent, px: Float, py: Float) {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            // Check if user tapped an existing text box
            val existing = pageContent.textBoxes.lastOrNull { tb ->
                val estH = max(60f, tb.text.lines().size * tb.fontSizeSp * 1.4f + 20f)
                px in (tb.x - 16f)..(tb.x + tb.width + 16f) && py in (tb.y - 16f)..(tb.y + estH)
            }
            onRequestTextInput?.invoke(px, py, existing)
        }
    }

    private fun handleLaserTool(event: MotionEvent, px: Float, py: Float) {
        when (event.actionMasked) {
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
        snappedPreviewShape = null
        activeShapeStart = null
        activeShapeEnd = null
        activeLassoPath.clear()
        invalidate()
    }

    private fun scheduleSnapTimer() {
        snapHandler.removeCallbacks(snapRunnable)
        if (toolConfig.autoShapeSnapEnabled && toolConfig.toolType.isInkPen) {
            snapHandler.postDelayed(snapRunnable, 420L)
        }
    }

    private fun extractPressure(event: MotionEvent, toolType: Int): Float {
        return if (toolType == MotionEvent.TOOL_TYPE_STYLUS) {
            event.pressure.coerceIn(0.05f, 1f)
        } else {
            // Touch/mouse often returns 1.0 or 0.0; keep natural mid-pressure for smooth strokes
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
        committedBitmap?.recycle()
        committedBitmap = null
        committedCanvas = null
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
    onReferenceLinkClicked: (notebookId: String, pageIndex: Int) -> Unit = { _, _ -> }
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
            if (view.tag != resetZoomTrigger) {
                view.tag = resetZoomTrigger
                view.resetZoom()
            }
        }
    )
}

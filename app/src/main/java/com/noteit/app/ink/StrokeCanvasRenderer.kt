package com.noteit.app.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import androidx.ink.brush.TextureBitmapStore
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageContent
import com.noteit.app.model.ShapeType
import com.noteit.app.model.ToolType
import com.noteit.app.ui.theme.ThemeTypefaces
import java.io.File
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class CachedStrokeGeometry(
    val path: Path,
    val isFilled: Boolean,
    val colorInt: Int,
    val strokeWidth: Float,
    val multiplyBlend: Boolean,
    val isSingleDot: Boolean,
    val startCapX: Float,
    val startCapY: Float,
    val startCapRadius: Float,
    val endCapX: Float,
    val endCapY: Float,
    val endCapRadius: Float
)

object StrokeCanvasRenderer {

    private const val DEFAULT_IMAGE_CACHE_KB = 32 * 1024 // 32 MB
    private const val DEFAULT_MAX_IMAGE_DIM_PX = 2560
    private val mainHandler = Handler(Looper.getMainLooper())
    private val imageDecodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
    private val inFlightImages = ConcurrentHashMap.newKeySet<String>()
    private val missingImageKeys = ConcurrentHashMap.newKeySet<String>()
    private val imageKeyByPath = ConcurrentHashMap<String, String>()
    private val imageLoadedListeners = CopyOnWriteArraySet<() -> Unit>()

    private var imageCache = createImageCache(DEFAULT_IMAGE_CACHE_KB)
    private val strokePathCache = LruCache<String, CachedStrokeGeometry>(600)
    private val identityMatrix = Matrix()
    private val multiplyXfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    private val fallbackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nativeOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val offscreenOutlinePaintThreadLocal = ThreadLocal<Paint>()
    private val liveFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    internal enum class DryInkRenderStrategy {
        OUTLINE_PATH,
        FALLBACK_GEOMETRY,
        CANVAS_STROKE_RENDERER
    }

    internal fun resolveDryInkRenderStrategy(
        hasOutlinePaths: Boolean,
        hasFallbackPoints: Boolean,
        hasCanvasStrokeRenderer: Boolean
    ): DryInkRenderStrategy = when {
        hasOutlinePaths -> DryInkRenderStrategy.OUTLINE_PATH
        hasFallbackPoints -> DryInkRenderStrategy.FALLBACK_GEOMETRY
        hasCanvasStrokeRenderer -> DryInkRenderStrategy.CANVAS_STROKE_RENDERER
        else -> DryInkRenderStrategy.FALLBACK_GEOMETRY
    }

    private fun obtainOutlinePaint(isMainThread: Boolean): Paint {
        val paint = if (isMainThread) {
            nativeOutlinePaint
        } else {
            offscreenOutlinePaintThreadLocal.get() ?: Paint(Paint.ANTI_ALIAS_FLAG).also {
                offscreenOutlinePaintThreadLocal.set(it)
            }
        }
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.xfermode = null
        paint.shader = null
        return paint
    }
    private val liveStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val liveSegPath = Path()

    // Main-thread reusable scratch objects to eliminate per-frame allocations during 120Hz previews.
    private val shapeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapeHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapeScratchRect = RectF()
    private val shapeScratchPath = Path()
    private val imageDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val imagePlaceholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1A64748B
        style = Paint.Style.FILL
    }
    private val imageScratchRect = RectF()

    // Single reused CanvasStrokeRenderer across all frames on Main thread, plus a dedicated
    // synchronized instance for off-thread page rasterization (identical Jetpack Ink geometry).
    private val sharedTextureStore = TextureBitmapStore { null }
    private val inkStrokeRenderer: CanvasStrokeRenderer? by lazy {
        if (!InkRuntime.isAvailable) {
            null
        } else {
            runCatching { CanvasStrokeRenderer.create(sharedTextureStore) }.getOrNull()
        }
    }
    private val offscreenInkRendererThreadLocal = ThreadLocal<CanvasStrokeRenderer?>()
    private fun getOffscreenInkRenderer(): CanvasStrokeRenderer? {
        if (!InkRuntime.isAvailable) return null
        var renderer = offscreenInkRendererThreadLocal.get()
        if (renderer == null) {
            renderer = runCatching { CanvasStrokeRenderer.create(sharedTextureStore) }.getOrNull()
            if (renderer != null) {
                offscreenInkRendererThreadLocal.set(renderer)
            }
        }
        return renderer
    }

    private fun createImageCache(maxSizeKb: Int): LruCache<String, Bitmap> {
        val safeKb = maxSizeKb.coerceAtLeast(8 * 1024)
        return object : LruCache<String, Bitmap>(safeKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun computeRecommendedImageCacheKb(memoryClassMb: Int): Int {
        return (memoryClassMb * 1024 / 10).coerceIn(24 * 1024, 64 * 1024)
    }

    fun configureImageCacheMaxBytes(maxBytes: Int) {
        val maxKb = (maxBytes / 1024).coerceAtLeast(8 * 1024)
        imageCache.evictAll()
        imageCache = createImageCache(maxKb)
    }

    fun addImageLoadedListener(listener: () -> Unit) {
        imageLoadedListeners.add(listener)
    }

    fun removeImageLoadedListener(listener: () -> Unit) {
        imageLoadedListeners.remove(listener)
    }

    fun clearImageCache() {
        imageCache.evictAll()
    }

    fun trimStrokePathCache(targetFraction: Float = 0.5f) {
        val target = (strokePathCache.maxSize() * targetFraction.coerceIn(0f, 1f)).toInt()
        strokePathCache.trimToSize(target)
    }

    fun clearStrokeCache() {
        strokePathCache.evictAll()
        InkStrokeBridge.clearCache()
    }

    /**
     * Appends a single tapered quad + rounded joint circle directly into a vector live-ink [Path]
     * for O(1) resolution-independent 120Hz writing.
     */
    fun appendLiveRibbonSegment(
        path: Path,
        p0: com.noteit.app.model.StrokePoint,
        p1: com.noteit.app.model.StrokePoint,
        r0: Float,
        r1: Float
    ) {
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val len = kotlin.math.hypot(dx, dy)
        if (len < 0.01f) {
            path.addCircle(p1.x, p1.y, max(0.8f, r1), Path.Direction.CW)
            return
        }
        val nx = -dy / len
        val ny = dx / len
        path.moveTo(p0.x + nx * r0, p0.y + ny * r0)
        path.lineTo(p1.x + nx * r1, p1.y + ny * r1)
        path.lineTo(p1.x - nx * r1, p1.y - ny * r1)
        path.lineTo(p0.x - nx * r0, p0.y - ny * r0)
        path.close()
        path.addCircle(p1.x, p1.y, max(0.6f, r1), Path.Direction.CW)
    }

    /**
     * Ultra-fast incremental single-segment renderer for 120Hz live ink rendering on an offscreen live layer.
     * Avoids re-smoothing or re-tessellating the entire active stroke on every ACTION_MOVE event.
     */
    fun drawLiveSegment(
        canvas: Canvas,
        p0: com.noteit.app.model.StrokePoint,
        p1: com.noteit.app.model.StrokePoint,
        strokeWidth: Float,
        colorArgb: Long,
        opacity: Float,
        toolType: ToolType,
        pressureSensitivity: Float,
        isDarkPaper: Boolean
    ) {
        val effectiveOpacity = if (toolType == ToolType.PENCIL) opacity * 0.86f else opacity
        val colorInt = applyOpacity(colorArgb.toInt(), effectiveOpacity)

        if (toolType == ToolType.HIGHLIGHTER) {
            liveStrokePaint.color = colorInt
            liveStrokePaint.strokeWidth = strokeWidth
            liveStrokePaint.xfermode = if (isDarkPaper) null else PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, liveStrokePaint)
            liveStrokePaint.xfermode = null
            return
        }

        if (toolType == ToolType.BALLPOINT) {
            liveStrokePaint.color = colorInt
            liveStrokePaint.strokeWidth = strokeWidth
            liveStrokePaint.xfermode = null
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, liveStrokePaint)
            return
        }

        // Variable-width tapered quad segment for FOUNTAIN, BRUSH, and PENCIL
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val len = kotlin.math.hypot(dx, dy)
        val dt = max(1L, p1.timestampMs - p0.timestampMs).toFloat()
        val vel = len / dt

        val r0 = StrokeSmoother.computeSegmentRadius(strokeWidth, toolType, p0.pressure, vel, pressureSensitivity, dx, dy)
        val r1 = StrokeSmoother.computeSegmentRadius(strokeWidth, toolType, p1.pressure, vel, pressureSensitivity, dx, dy)

        liveFillPaint.color = colorInt
        if (len < 0.01f) {
            canvas.drawCircle(p1.x, p1.y, max(0.8f, r1), liveFillPaint)
            return
        }

        val nx = -dy / len
        val ny = dx / len
        liveSegPath.rewind()
        liveSegPath.moveTo(p0.x + nx * r0, p0.y + ny * r0)
        liveSegPath.lineTo(p1.x + nx * r1, p1.y + ny * r1)
        liveSegPath.lineTo(p1.x - nx * r1, p1.y - ny * r1)
        liveSegPath.lineTo(p0.x - nx * r0, p0.y - ny * r0)
        liveSegPath.close()
        canvas.drawPath(liveSegPath, liveFillPaint)
        canvas.drawCircle(p1.x, p1.y, r1, liveFillPaint)
    }

    fun renderPageContent(
        canvas: Canvas,
        content: PageContent,
        imageDir: File?,
        isDarkPaper: Boolean,
        strokeToScreenMatrix: Matrix = identityMatrix,
        viewportBounds: RectF? = null,
        useInkRenderer: Boolean = true,
        allowSyncNativeBuild: Boolean = true,
        onNativeCacheMiss: (() -> Unit)? = null,
        fontTag: String = ThemeTypefaces.currentFontTag
    ) {
        // Draw images first (behind blocks, ink & annotations)
        if (imageDir != null) {
            content.images.forEach { img ->
                drawImage(canvas, img, imageDir)
            }
        }

        // Draw Notion-style structured blocks (headers, tabs, callouts, quotes, columns, toggles, color boxes)
        content.blocks.forEach { block ->
            drawBlock(canvas, block, isDarkPaper, fontTag = fontTag)
        }

        // Draw highlighters beneath regular ink so black ink stays crisp over yellow highlighter
        content.strokes.forEach { stroke ->
            if (stroke.toolType == ToolType.HIGHLIGHTER) {
                drawStroke(
                    canvas,
                    stroke,
                    isDarkPaper,
                    strokeToScreenMatrix,
                    viewportBounds,
                    useInkRenderer,
                    allowSyncNativeBuild,
                    onNativeCacheMiss
                )
            }
        }

        // Draw shapes
        content.shapes.forEach { shape ->
            drawShape(canvas, shape)
        }

        // Draw ink strokes (Fountain, Ballpoint, Brush, Pencil)
        content.strokes.forEach { stroke ->
            if (stroke.toolType != ToolType.HIGHLIGHTER) {
                drawStroke(
                    canvas,
                    stroke,
                    isDarkPaper,
                    strokeToScreenMatrix,
                    viewportBounds,
                    useInkRenderer,
                    allowSyncNativeBuild,
                    onNativeCacheMiss
                )
            }
        }

        // Draw text boxes on top
        content.textBoxes.forEach { textBox ->
            drawTextBox(canvas, textBox, fontTag = fontTag)
        }
    }

    fun getOrBuildStrokeGeometry(stroke: InkStroke, isDarkPaper: Boolean): CachedStrokeGeometry {
        val rawPts = stroke.points
        if (rawPts.isEmpty()) {
            return CachedStrokeGeometry(
                path = Path(),
                isFilled = true,
                colorInt = 0,
                strokeWidth = 0f,
                multiplyBlend = false,
                isSingleDot = false,
                startCapX = 0f,
                startCapY = 0f,
                startCapRadius = 0f,
                endCapX = 0f,
                endCapY = 0f,
                endCapRadius = 0f
            )
        }
        val first = rawPts.first()
        val last = rawPts.last()
        val key = buildString(96) {
            append(stroke.id).append('|')
            append(rawPts.size).append('|')
            append(first.x).append(',').append(first.y).append('|')
            append(last.x).append(',').append(last.y).append('|')
            append(stroke.colorArgb).append('|')
            append(stroke.strokeWidth).append('|')
            append(stroke.opacity).append('|')
            append(stroke.smoothing).append('|')
            append(stroke.pressureSensitivity).append('|')
            append(stroke.toolType.name).append('|')
            append(if (isDarkPaper) '1' else '0')
        }
        strokePathCache.get(key)?.let { return it }

        val built = buildStrokeGeometry(stroke, isDarkPaper)
        strokePathCache.put(key, built)
        return built
    }

    private fun buildStrokeGeometry(stroke: InkStroke, isDarkPaper: Boolean): CachedStrokeGeometry {
        val rawPts = stroke.points
        val colorInt = applyOpacity(stroke.colorArgb.toInt(), stroke.opacity)
        val cleaned = StrokeSmoother.filterNearDuplicates(
            StrokeSmoother.smoothPoints(rawPts, stroke.smoothing),
            minDistance = 0.45f
        )

        if (stroke.toolType == ToolType.HIGHLIGHTER || stroke.toolType == ToolType.BALLPOINT) {
            val isHighlighter = stroke.toolType == ToolType.HIGHLIGHTER
            val multiply = isHighlighter && !isDarkPaper
            if (cleaned.size == 1) {
                val p = cleaned[0]
                return CachedStrokeGeometry(
                    path = Path(),
                    isFilled = false,
                    colorInt = colorInt,
                    strokeWidth = stroke.strokeWidth,
                    multiplyBlend = multiply,
                    isSingleDot = true,
                    startCapX = p.x,
                    startCapY = p.y,
                    startCapRadius = stroke.strokeWidth * 0.5f,
                    endCapX = p.x,
                    endCapY = p.y,
                    endCapRadius = stroke.strokeWidth * 0.5f
                )
            }
            val needsInterp = cleaned.size in 3..1200 && (0 until cleaned.lastIndex).any { i ->
                val dx = cleaned[i + 1].x - cleaned[i].x
                val dy = cleaned[i + 1].y - cleaned[i].y
                dx * dx + dy * dy > 400f
            }
            val curvePts = if (needsInterp) StrokeSmoother.interpolateCatmullRom(cleaned, maxSegmentLength = 6f) else cleaned
            val path = buildSmoothCenterlinePath(curvePts)
            return CachedStrokeGeometry(
                path = path,
                isFilled = false,
                colorInt = colorInt,
                strokeWidth = stroke.strokeWidth,
                multiplyBlend = multiply,
                isSingleDot = false,
                startCapX = cleaned.first().x,
                startCapY = cleaned.first().y,
                startCapRadius = 0f,
                endCapX = cleaned.last().x,
                endCapY = cleaned.last().y,
                endCapRadius = 0f
            )
        }

        // Variable-width calligraphic ribbon fill for FOUNTAIN, BRUSH, and PENCIL
        val dense = if (cleaned.size in 3..1500) {
            StrokeSmoother.interpolateCatmullRom(cleaned, maxSegmentLength = 2.5f)
        } else {
            cleaned
        }

        val ribbon = StrokeSmoother.buildRibbonPolygon(
            points = dense,
            baseWidth = stroke.strokeWidth,
            toolType = stroke.toolType,
            pressureSensitivity = stroke.pressureSensitivity
        )

        val fillColor = if (stroke.toolType == ToolType.PENCIL) {
            applyOpacity(stroke.colorArgb.toInt(), stroke.opacity * 0.86f)
        } else {
            colorInt
        }

        if (dense.size == 1) {
            return CachedStrokeGeometry(
                path = Path(),
                isFilled = true,
                colorInt = fillColor,
                strokeWidth = stroke.strokeWidth,
                multiplyBlend = false,
                isSingleDot = true,
                startCapX = ribbon.startCapCenter.x,
                startCapY = ribbon.startCapCenter.y,
                startCapRadius = max(0.8f, ribbon.startCapRadius),
                endCapX = ribbon.endCapCenter.x,
                endCapY = ribbon.endCapCenter.y,
                endCapRadius = max(0.8f, ribbon.endCapRadius)
            )
        }

        val path = Path()
        path.moveTo(ribbon.left[0].x, ribbon.left[0].y)
        for (i in 1 until ribbon.left.size) {
            val prev = ribbon.left[i - 1]
            val curr = ribbon.left[i]
            val mx = (prev.x + curr.x) * 0.5f
            val my = (prev.y + curr.y) * 0.5f
            path.quadTo(prev.x, prev.y, mx, my)
        }
        val lastL = ribbon.left.last()
        path.lineTo(lastL.x, lastL.y)

        val lastR = ribbon.right.last()
        path.lineTo(lastR.x, lastR.y)
        for (i in ribbon.right.lastIndex - 1 downTo 0) {
            val prev = ribbon.right[i + 1]
            val curr = ribbon.right[i]
            val mx = (prev.x + curr.x) * 0.5f
            val my = (prev.y + curr.y) * 0.5f
            path.quadTo(prev.x, prev.y, mx, my)
        }
        path.lineTo(ribbon.right[0].x, ribbon.right[0].y)
        path.close()

        return CachedStrokeGeometry(
            path = path,
            isFilled = true,
            colorInt = fillColor,
            strokeWidth = stroke.strokeWidth,
            multiplyBlend = false,
            isSingleDot = false,
            startCapX = ribbon.startCapCenter.x,
            startCapY = ribbon.startCapCenter.y,
            startCapRadius = ribbon.startCapRadius,
            endCapX = ribbon.endCapCenter.x,
            endCapY = ribbon.endCapCenter.y,
            endCapRadius = ribbon.endCapRadius
        )
    }

    fun drawStroke(
        canvas: Canvas,
        stroke: InkStroke,
        isDarkPaper: Boolean,
        strokeToScreenMatrix: Matrix = identityMatrix,
        viewportBounds: RectF? = null,
        useInkRenderer: Boolean = true,
        allowSyncNativeBuild: Boolean = true,
        onNativeCacheMiss: (() -> Unit)? = null
    ) {
        if (stroke.points.isEmpty() && stroke.inkInputBatchBase64.isNullOrBlank()) return

        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        if (useInkRenderer && InkRuntime.isAvailable) {
            val cached = if (allowSyncNativeBuild) {
                InkStrokeBridge.getOrCreateNativeStroke(stroke, isDarkPaper)
            } else {
                InkStrokeBridge.getCachedNativeStroke(stroke, isDarkPaper).also {
                    if (it == null) onNativeCacheMiss?.invoke()
                }
            }
            if (cached != null) {
                if (viewportBounds != null && !RectF.intersects(viewportBounds, cached.bounds)) {
                    return
                }
                val outlinePaths = cached.getOrExtractOutlinePaths()
                when (
                    resolveDryInkRenderStrategy(
                        hasOutlinePaths = outlinePaths.isNotEmpty(),
                        hasFallbackPoints = stroke.points.isNotEmpty(),
                        hasCanvasStrokeRenderer = true
                    )
                ) {
                    DryInkRenderStrategy.OUTLINE_PATH -> {
                        val outlinePaint = obtainOutlinePaint(isMainThread)
                        outlinePaint.color = cached.stroke.brush.colorIntArgb
                        for (i in outlinePaths.indices) {
                            canvas.drawPath(outlinePaths[i], outlinePaint)
                        }
                        return
                    }
                    DryInkRenderStrategy.FALLBACK_GEOMETRY -> Unit
                    DryInkRenderStrategy.CANVAS_STROKE_RENDERER -> {
                        val renderer = if (isMainThread) inkStrokeRenderer else getOffscreenInkRenderer()
                        if (renderer != null) {
                            if (isMainThread) {
                                canvas.save()
                                try {
                                    renderer.draw(canvas, cached.stroke, strokeToScreenMatrix)
                                } finally {
                                    canvas.restore()
                                }
                                return
                            } else {
                                val drawn = runCatching {
                                    canvas.save()
                                    try {
                                        renderer.draw(canvas, cached.stroke, strokeToScreenMatrix)
                                    } finally {
                                        canvas.restore()
                                    }
                                }.isSuccess
                                if (drawn) return
                            }
                        }
                    }
                }
            }
        }

        if (stroke.points.isEmpty()) return
        val geom = getOrBuildStrokeGeometry(stroke, isDarkPaper)

        val paint = if (isMainThread) {
            fallbackStrokePaint.apply { reset() }
        } else {
            Paint(Paint.ANTI_ALIAS_FLAG)
        }
        paint.isAntiAlias = true
        paint.color = geom.colorInt
        if (geom.multiplyBlend) {
            paint.xfermode = multiplyXfermode
        }
        if (geom.isFilled || geom.isSingleDot) {
            paint.style = Paint.Style.FILL
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = geom.strokeWidth
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
        }

        if (geom.isSingleDot) {
            canvas.drawCircle(geom.startCapX, geom.startCapY, geom.startCapRadius, paint)
            return
        }

        canvas.drawPath(geom.path, paint)
        if (geom.isFilled) {
            canvas.drawCircle(geom.startCapX, geom.startCapY, geom.startCapRadius, paint)
            canvas.drawCircle(geom.endCapX, geom.endCapY, geom.endCapRadius, paint)
        }
    }

    /**
     * Draws a pending native dry [Stroke] using cached outline paths, falling back to
     * [CanvasStrokeRenderer] only if the mesh produces no outlines.
     */
    fun drawPendingNativeStroke(
        canvas: Canvas,
        nativeStroke: Stroke,
        strokeToScreenMatrix: Matrix = identityMatrix
    ) {
        val outlinePaths = InkStrokeBridge.extractOutlinePaths(nativeStroke)
        if (outlinePaths.isNotEmpty()) {
            val isMainThread = Looper.myLooper() == Looper.getMainLooper()
            val outlinePaint = obtainOutlinePaint(isMainThread)
            outlinePaint.color = nativeStroke.brush.colorIntArgb
            for (i in outlinePaths.indices) {
                canvas.drawPath(outlinePaths[i], outlinePaint)
            }
            return
        }
        val renderer = inkStrokeRenderer ?: return
        canvas.save()
        try {
            renderer.draw(canvas, nativeStroke, strokeToScreenMatrix)
        } finally {
            canvas.restore()
        }
    }

    fun drawShape(canvas: Canvas, shape: CanvasShape) {
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        val left = min(shape.startX, shape.endX)
        val top = min(shape.startY, shape.endY)
        val right = max(shape.startX, shape.endX)
        val bottom = max(shape.startY, shape.endY)
        val rect = if (isMainThread) {
            shapeScratchRect.apply { set(left, top, right, bottom) }
        } else {
            RectF(left, top, right, bottom)
        }

        val strokePaint = if (isMainThread) {
            shapeStrokePaint.apply { reset(); isAntiAlias = true }
        } else {
            Paint(Paint.ANTI_ALIAS_FLAG)
        }.apply {
            color = applyOpacity(shape.strokeColorArgb.toInt(), shape.opacity)
            style = Paint.Style.STROKE
            strokeWidth = shape.strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            if (shape.dashed) {
                pathEffect = DashPathEffect(floatArrayOf(shape.strokeWidth * 3.5f, shape.strokeWidth * 2.5f), 0f)
            }
        }

        val fillPaint = shape.fillColorArgb?.let { fillArgb ->
            val p = if (isMainThread) {
                shapeFillPaint.apply { reset(); isAntiAlias = true }
            } else {
                Paint(Paint.ANTI_ALIAS_FLAG)
            }
            p.color = applyOpacity(fillArgb.toInt(), shape.opacity)
            p.style = Paint.Style.FILL
            p
        }

        when (shape.shapeType) {
            ShapeType.LINE -> {
                canvas.drawLine(shape.startX, shape.startY, shape.endX, shape.endY, strokePaint)
            }

            ShapeType.ARROW -> {
                canvas.drawLine(shape.startX, shape.startY, shape.endX, shape.endY, strokePaint)
                val angle = atan2(shape.endY - shape.startY, shape.endX - shape.startX)
                val headLen = max(18f, shape.strokeWidth * 4.5f)
                val spread = Math.toRadians(28.0).toFloat()
                val x1 = shape.endX - headLen * cos(angle - spread)
                val y1 = shape.endY - headLen * sin(angle - spread)
                val x2 = shape.endX - headLen * cos(angle + spread)
                val y2 = shape.endY - headLen * sin(angle + spread)
                val head = if (isMainThread) shapeScratchPath.apply { rewind() } else Path()
                head.moveTo(x1, y1)
                head.lineTo(shape.endX, shape.endY)
                head.lineTo(x2, y2)
                val headPaint = if (isMainThread) {
                    shapeHeadPaint.apply { set(strokePaint); pathEffect = null }
                } else {
                    Paint(strokePaint).apply { pathEffect = null }
                }
                canvas.drawPath(head, headPaint)
            }

            ShapeType.RECTANGLE -> {
                fillPaint?.let { canvas.drawRect(rect, it) }
                canvas.drawRect(rect, strokePaint)
            }

            ShapeType.ROUNDED_RECT -> {
                val r = min(rect.width(), rect.height()).coerceAtLeast(16f) * 0.14f
                fillPaint?.let { canvas.drawRoundRect(rect, r, r, it) }
                canvas.drawRoundRect(rect, r, r, strokePaint)
            }

            ShapeType.OVAL -> {
                fillPaint?.let { canvas.drawOval(rect, it) }
                canvas.drawOval(rect, strokePaint)
            }

            ShapeType.TRIANGLE -> {
                val path = if (isMainThread) shapeScratchPath.apply { rewind() } else Path()
                path.moveTo((left + right) * 0.5f, top)
                path.lineTo(right, bottom)
                path.lineTo(left, bottom)
                path.close()
                fillPaint?.let { canvas.drawPath(path, it) }
                canvas.drawPath(path, strokePaint)
            }

            ShapeType.STAR -> {
                val path = buildStarPath(rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) * 0.5f)
                fillPaint?.let { canvas.drawPath(path, it) }
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    fun drawTextBox(
        canvas: Canvas,
        textBox: CanvasTextBox,
        fontTag: String = ThemeTypefaces.currentFontTag
    ) {
        if (textBox.text.isBlank()) return
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textBox.colorArgb.toInt()
            textSize = textBox.fontSizeSp
            typeface = ThemeTypefaces.resolve(textBox.isBold, textBox.isItalic, fontTag)
        }
        val widthPx = textBox.width.toInt().coerceAtLeast(80)
        val layout = StaticLayout.Builder
            .obtain(textBox.text, 0, textBox.text.length, textPaint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.18f)
            .setIncludePad(false)
            .build()

        canvas.save()
        canvas.translate(textBox.x, textBox.y)
        textBox.backgroundColorArgb?.let { bg ->
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bg.toInt()
                style = Paint.Style.FILL
            }
            val bgRect = RectF(-10f, -6f, textBox.width + 10f, layout.height + 8f)
            canvas.drawRoundRect(bgRect, 12f, 12f, bgPaint)
        }
        layout.draw(canvas)
        canvas.restore()
    }

    fun decodeSampledBitmap(file: File, maxDimPx: Int = DEFAULT_MAX_IMAGE_DIM_PX): Bitmap? {
        if (!file.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcMax = max(bounds.outWidth, bounds.outHeight)
            if (srcMax <= 0) return@runCatching null
            var sampleSize = 1
            while ((srcMax / sampleSize) > maxDimPx) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    fun preloadImages(imageDir: File, images: List<CanvasImage>) {
        if (images.isEmpty()) return
        for (image in images) {
            val file = File(imageDir, image.fileName)
            val path = file.absolutePath
            if (missingImageKeys.contains(path)) continue
            val existingKey = imageKeyByPath[path]
            if (existingKey != null) {
                val cached = imageCache.get(existingKey)
                if (cached != null && !cached.isRecycled) continue
            }
            preloadImageAsync(file)
        }
    }

    private fun preloadImageAsync(file: File) {
        val path = file.absolutePath
        if (!inFlightImages.add(path)) return
        imageDecodeScope.launch {
            try {
                if (!file.exists()) {
                    missingImageKeys.add(path)
                    return@launch
                }
                missingImageKeys.remove(path)
                val key = "$path:${file.lastModified()}"
                imageKeyByPath[path] = key
                val existing = imageCache.get(key)
                if (existing != null && !existing.isRecycled) {
                    mainHandler.post { imageLoadedListeners.forEach { it() } }
                    return@launch
                }
                val decoded = decodeSampledBitmap(file) ?: return@launch
                imageCache.put(key, decoded)
                mainHandler.post {
                    imageLoadedListeners.forEach { it() }
                }
            } finally {
                inFlightImages.remove(path)
            }
        }
    }

    fun clearMissingImageCache(fileName: String? = null) {
        if (fileName == null) {
            missingImageKeys.clear()
        } else {
            missingImageKeys.removeIf { it.endsWith("/$fileName") }
        }
    }

    fun drawImage(canvas: Canvas, image: CanvasImage, imageDir: File) {
        val file = File(imageDir, image.fileName)
        val path = file.absolutePath
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        // Check in-memory cache first on the UI thread to avoid disk file.exists() syscalls in onDraw().
        val cachedKey = imageKeyByPath[path]
        val cached = cachedKey?.let { imageCache.get(it)?.takeIf { bmp -> !bmp.isRecycled } }
        val bitmap = if (cached != null) {
            cached
        } else if (!isMainThread) {
            // Keep background PDF export synchronous so exported pages never miss images.
            if (!file.exists()) return
            val key = "$path:${file.lastModified()}"
            imageKeyByPath[path] = key
            imageCache.get(key)?.takeIf { !it.isRecycled }
                ?: decodeSampledBitmap(file)?.also { imageCache.put(key, it) }
                ?: return
        } else {
            if (missingImageKeys.contains(path)) return
            val dst = imageScratchRect.apply { set(image.x, image.y, image.x + image.width, image.y + image.height) }
            canvas.save()
            if (image.rotationDeg != 0f) {
                canvas.rotate(image.rotationDeg, dst.centerX(), dst.centerY())
            }
            canvas.drawRoundRect(dst, 12f, 12f, imagePlaceholderPaint)
            canvas.restore()
            preloadImageAsync(file)
            return
        }

        val paint = if (isMainThread) {
            imageDrawPaint.apply { alpha = (image.opacity.coerceIn(0f, 1f) * 255).toInt() }
        } else {
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (image.opacity.coerceIn(0f, 1f) * 255).toInt()
            }
        }
        val dst = if (isMainThread) {
            imageScratchRect.apply { set(image.x, image.y, image.x + image.width, image.y + image.height) }
        } else {
            RectF(image.x, image.y, image.x + image.width, image.y + image.height)
        }
        canvas.save()
        if (image.rotationDeg != 0f) {
            canvas.rotate(image.rotationDeg, dst.centerX(), dst.centerY())
        }
        canvas.drawBitmap(bitmap, null, dst, paint)
        canvas.restore()
    }

    fun drawBlock(
        canvas: Canvas,
        block: CanvasBlock,
        isDarkPaper: Boolean,
        fontTag: String = ThemeTypefaces.currentFontTag
    ) {
        val bgColor = (if (isDarkPaper) block.color.darkBgArgb else block.color.lightBgArgb).toInt()
        val accentColor = block.color.accentArgb.toInt()
        val borderColor = if (isDarkPaper) {
            applyOpacity(block.color.accentArgb.toInt(), 0.38f)
        } else {
            block.color.borderArgb.toInt()
        }
        val textColor = if (isDarkPaper) 0xFFF1F5F9.toInt() else 0xFF0F172A.toInt()
        val subTextColor = if (isDarkPaper) 0xFFCBD5E1.toInt() else 0xFF475569.toInt()

        val effH = LassoGeometry.effectiveBlockHeight(block)
        val rect = RectF(block.x, block.y, block.x + block.width, block.y + effH)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.FILL
        }

        when (block.blockType) {
            BlockType.HEADER_1, BlockType.HEADER_2, BlockType.HEADER_3 -> {
                val radius = 16f
                if (block.color != NotionColor.DEFAULT) {
                    canvas.drawRoundRect(rect, radius, radius, bgPaint)
                    canvas.drawRoundRect(rect, radius, radius, borderPaint)
                }
                val titleSize = when (block.blockType) {
                    BlockType.HEADER_1 -> 40f
                    BlockType.HEADER_2 -> 31f
                    else -> 24f
                }
                val padX = if (block.color != NotionColor.DEFAULT) 24f else 6f
                val displayTitle = if (block.icon.isNotBlank()) "${block.icon}  ${block.title}" else block.title
                val titleH = drawWrappedText(
                    canvas = canvas,
                    text = displayTitle,
                    x = block.x + padX,
                    y = block.y + (if (block.body.isNotBlank()) 18f else 22f),
                    maxWidth = (block.width - padX * 2f).coerceAtLeast(80f),
                    textSize = titleSize,
                    color = textColor,
                    isBold = true,
                    isItalic = false,
                    fontTag = fontTag
                )
                if (block.body.isNotBlank()) {
                    drawWrappedText(
                        canvas = canvas,
                        text = block.body,
                        x = block.x + padX,
                        y = block.y + 22f + titleH + 6f,
                        maxWidth = (block.width - padX * 2f).coerceAtLeast(80f),
                        textSize = 20f,
                        color = subTextColor,
                        isBold = false,
                        isItalic = false,
                        fontTag = fontTag
                    )
                }
                if (block.blockType == BlockType.HEADER_1 || block.blockType == BlockType.HEADER_2) {
                    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = applyOpacity(accentColor, 0.55f)
                        strokeWidth = if (block.blockType == BlockType.HEADER_1) 4f else 2.6f
                        strokeCap = Paint.Cap.ROUND
                    }
                    canvas.drawLine(block.x + padX, block.y + effH - 8f, block.x + block.width - padX, block.y + effH - 8f, linePaint)
                }
            }

            BlockType.CALLOUT -> {
                canvas.drawRoundRect(rect, 18f, 18f, bgPaint)
                canvas.drawRoundRect(rect, 18f, 18f, borderPaint)
                var contentX = block.x + 24f
                if (block.icon.isNotBlank()) {
                    val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = 34f
                        color = textColor
                        typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
                    }
                    canvas.drawText(block.icon, contentX, block.y + 58f, iconPaint)
                    contentX += 54f
                }
                val innerW = (block.x + block.width - 24f - contentX).coerceAtLeast(80f)
                var textY = block.y + 26f
                if (block.title.isNotBlank()) {
                    val th = drawWrappedText(canvas, block.title, contentX, textY, innerW, 25f, textColor, isBold = true, isItalic = false, fontTag = fontTag)
                    textY += th + 8f
                }
                if (block.body.isNotBlank()) {
                    drawWrappedText(canvas, block.body, contentX, textY, innerW, 22f, subTextColor, isBold = false, isItalic = false, fontTag = fontTag)
                }
            }

            BlockType.QUOTE -> {
                if (block.color != NotionColor.DEFAULT) {
                    canvas.drawRoundRect(rect, 14f, 14f, bgPaint)
                }
                // Signature Notion thick vertical quote bar
                val barRect = RectF(block.x + 12f, block.y + 14f, block.x + 20f, block.y + effH - 14f)
                canvas.drawRoundRect(barRect, 4f, 4f, accentPaint)
                val innerX = block.x + 38f
                val innerW = (block.width - 58f).coerceAtLeast(80f)
                var textY = block.y + 24f
                if (block.body.isNotBlank()) {
                    val bh = drawWrappedText(canvas, block.body, innerX, textY, innerW, 26f, textColor, isBold = false, isItalic = true, fontTag = fontTag)
                    textY += bh + 10f
                }
                if (block.title.isNotBlank()) {
                    drawWrappedText(canvas, block.title, innerX, textY, innerW, 20f, subTextColor, isBold = true, isItalic = false, fontTag = fontTag)
                }
            }

            BlockType.TABS -> {
                val cardBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isDarkPaper) 0xFF1A1E28.toInt() else 0xFFFFFFFF.toInt()
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(rect, 18f, 18f, cardBg)
                canvas.drawRoundRect(rect, 18f, 18f, borderPaint)

                val tabBarH = 56f
                // Soft tab bar backdrop
                canvas.save()
                val clipPath = Path().apply { addRoundRect(rect, 18f, 18f, Path.Direction.CW) }
                canvas.clipPath(clipPath)
                canvas.drawRect(block.x, block.y, block.x + block.width, block.y + tabBarH, bgPaint)

                val tabs = block.tabs
                if (tabs.isNotEmpty()) {
                    val activeIdx = block.activeTabIndex.coerceIn(0, tabs.lastIndex)
                    val tabW = block.width / tabs.size.toFloat()
                    tabs.forEachIndexed { idx, tab ->
                        val tx = block.x + idx * tabW
                        val isActive = idx == activeIdx
                        if (isActive) {
                            val pill = RectF(tx + 6f, block.y + 6f, tx + tabW - 6f, block.y + tabBarH - 6f)
                            canvas.drawRoundRect(pill, 10f, 10f, cardBg)
                            val underline = RectF(tx + 18f, block.y + tabBarH - 4f, tx + tabW - 18f, block.y + tabBarH)
                            canvas.drawRoundRect(underline, 2f, 2f, accentPaint)
                        }
                        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = if (isActive) textColor else subTextColor
                            textSize = 21f
                            typeface = ThemeTypefaces.resolve(if (isActive) Typeface.BOLD else Typeface.NORMAL, fontTag)
                        }
                        val maxLabelW = (tabW - 20f).coerceAtLeast(30f)
                        val truncated = android.text.TextUtils.ellipsize(tab.title, labelPaint, maxLabelW, android.text.TextUtils.TruncateAt.END).toString()
                        val textW = labelPaint.measureText(truncated)
                        canvas.drawText(truncated, tx + (tabW - textW) * 0.5f, block.y + tabBarH * 0.62f, labelPaint)
                    }

                    // Hairline divider under tab bar
                    val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = borderColor
                        strokeWidth = 1.8f
                    }
                    canvas.drawLine(block.x, block.y + tabBarH, block.x + block.width, block.y + tabBarH, divPaint)

                    // Active tab body
                    val activeTab = tabs[activeIdx]
                    if (activeTab.body.isNotBlank()) {
                        drawWrappedText(
                            canvas = canvas,
                            text = activeTab.body,
                            x = block.x + 26f,
                            y = block.y + tabBarH + 22f,
                            maxWidth = (block.width - 52f).coerceAtLeast(80f),
                            textSize = 22f,
                            color = subTextColor,
                            isBold = false,
                            isItalic = false,
                            fontTag = fontTag
                        )
                    }
                }
                canvas.restore()
            }

            BlockType.COLUMNS -> {
                val cols = block.columns
                if (cols.isEmpty()) {
                    canvas.drawRoundRect(rect, 18f, 18f, bgPaint)
                    canvas.drawRoundRect(rect, 18f, 18f, borderPaint)
                } else {
                    val gutter = 16f
                    val colW = ((block.width - gutter * (cols.size - 1)) / cols.size.toFloat()).coerceAtLeast(80f)
                    cols.forEachIndexed { idx, col ->
                        val cx = block.x + idx * (colW + gutter)
                        val colRect = RectF(cx, block.y, cx + colW, block.y + effH)
                        val cBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = (if (isDarkPaper) col.color.darkBgArgb else col.color.lightBgArgb).toInt()
                            style = Paint.Style.FILL
                        }
                        val cBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = if (isDarkPaper) applyOpacity(col.color.accentArgb.toInt(), 0.36f) else col.color.borderArgb.toInt()
                            style = Paint.Style.STROKE
                            strokeWidth = 2f
                        }
                        canvas.drawRoundRect(colRect, 16f, 16f, cBg)
                        canvas.drawRoundRect(colRect, 16f, 16f, cBorder)

                        var cy = block.y + 22f
                        val innerW = (colW - 36f).coerceAtLeast(40f)
                        if (col.header.isNotBlank()) {
                            val hh = drawWrappedText(canvas, col.header, cx + 18f, cy, innerW, 23f, textColor, isBold = true, isItalic = false, fontTag = fontTag)
                            cy += hh + 8f
                            val div = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = applyOpacity(col.color.accentArgb.toInt(), 0.4f)
                                strokeWidth = 2f
                            }
                            canvas.drawLine(cx + 18f, cy, cx + colW - 18f, cy, div)
                            cy += 14f
                        }
                        if (col.body.isNotBlank()) {
                            drawWrappedText(canvas, col.body, cx + 18f, cy, innerW, 21f, subTextColor, isBold = false, isItalic = false, fontTag = fontTag)
                        }
                    }
                }
            }

            BlockType.TOGGLE -> {
                canvas.drawRoundRect(rect, 16f, 16f, bgPaint)
                canvas.drawRoundRect(rect, 16f, 16f, borderPaint)

                // Draw crisp vector triangle indicator (▼ expanded / ▶ collapsed)
                val triPath = Path()
                val tx = block.x + 26f
                val ty = block.y + 31f
                if (block.isExpanded) {
                    triPath.moveTo(tx - 8f, ty - 5f)
                    triPath.lineTo(tx + 8f, ty - 5f)
                    triPath.lineTo(tx, ty + 6f)
                } else {
                    triPath.moveTo(tx - 5f, ty - 8f)
                    triPath.lineTo(tx + 6f, ty)
                    triPath.lineTo(tx - 5f, ty + 8f)
                }
                triPath.close()
                canvas.drawPath(triPath, accentPaint)

                drawWrappedText(
                    canvas = canvas,
                    text = block.title,
                    x = block.x + 48f,
                    y = block.y + 18f,
                    maxWidth = (block.width - 70f).coerceAtLeast(60f),
                    textSize = 23f,
                    color = textColor,
                    isBold = true,
                    isItalic = false,
                    fontTag = fontTag
                )

                if (block.isExpanded) {
                    val div = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = borderColor
                        strokeWidth = 1.6f
                    }
                    canvas.drawLine(block.x + 18f, block.y + 60f, block.x + block.width - 18f, block.y + 60f, div)
                    if (block.body.isNotBlank()) {
                        drawWrappedText(
                            canvas = canvas,
                            text = block.body,
                            x = block.x + 26f,
                            y = block.y + 76f,
                            maxWidth = (block.width - 52f).coerceAtLeast(80f),
                            textSize = 21f,
                            color = subTextColor,
                            isBold = false,
                            isItalic = false,
                            fontTag = fontTag
                        )
                    }
                }
            }

            BlockType.COLOR_SECTION -> {
                canvas.drawRoundRect(rect, 18f, 18f, bgPaint)
                canvas.drawRoundRect(rect, 18f, 18f, borderPaint)
                var cy = block.y + 20f
                if (block.title.isNotBlank()) {
                    cy += drawWrappedText(canvas, block.title, block.x + 22f, cy,
                        block.width - 44f, 18f, accentColor, isBold = true, isItalic = false, fontTag = fontTag).coerceAtLeast(34f)
                }
                if (block.body.isNotBlank()) {
                    drawWrappedText(
                        canvas = canvas,
                        text = block.body,
                        x = block.x + 22f,
                        y = cy,
                        maxWidth = (block.width - 44f).coerceAtLeast(80f),
                        textSize = 21f,
                        color = subTextColor,
                        isBold = false,
                        isItalic = false,
                        fontTag = fontTag
                    )
                }
            }
        }

        // Visual indicators for Live Synced Blocks and Flexcil Jump-Back Reference Links
        if (block.syncGroupId != null) {
            val syncBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = applyOpacity(0xFF4F46E5.toInt(), 0.72f)
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawRoundRect(rect, 18f, 18f, syncBorder)

            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF4F46E5.toInt()
                style = Paint.Style.FILL
            }
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                textSize = 15f
                typeface = ThemeTypefaces.resolve(Typeface.BOLD, fontTag)
            }
            val label = "⇄ Synced"
            val tw = textPaint.measureText(label)
            val pillRect = RectF(block.x + 12f, block.y - 12f, block.x + 12f + tw + 18f, block.y + 14f)
            canvas.drawRoundRect(pillRect, 12f, 12f, pillPaint)
            canvas.drawText(label, pillRect.left + 9f, pillRect.bottom - 7f, textPaint)
        }

        if (!block.sourceNotebookId.isNullOrBlank()) {
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF2563EB.toInt()
                style = Paint.Style.FILL
            }
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                textSize = 15f
                typeface = ThemeTypefaces.resolve(Typeface.BOLD, fontTag)
            }
            val srcName = (block.sourceNotebookTitle ?: "Source").take(14)
            val label = "↗ $srcName · p.${(block.sourcePageIndex ?: 0) + 1}"
            val tw = textPaint.measureText(label)
            val right = block.x + block.width - 10f
            val left = (right - tw - 20f).coerceAtLeast(block.x + 10f)
            val badgeRect = RectF(left, block.y + 8f, right, block.y + 34f)
            canvas.drawRoundRect(badgeRect, 12f, 12f, badgePaint)
            canvas.drawText(label, badgeRect.left + 10f, badgeRect.bottom - 7f, textPaint)
        }
    }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        textSize: Float,
        color: Int,
        isBold: Boolean,
        isItalic: Boolean,
        fontTag: String = ThemeTypefaces.currentFontTag
    ): Float {
        if (text.isBlank()) return 0f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.textSize = textSize
            typeface = ThemeTypefaces.resolve(isBold, isItalic, fontTag)
        }
        val styled = BlockText.styled(text)
        val layout = StaticLayout.Builder
            .obtain(styled, 0, styled.length, paint, maxWidth.toInt().coerceAtLeast(40))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.2f)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun buildSmoothCenterlinePath(points: List<com.noteit.app.model.StrokePoint>): Path {
        val path = Path()
        if (points.isEmpty()) return path
        path.moveTo(points[0].x, points[0].y)
        if (points.size == 2) {
            path.lineTo(points[1].x, points[1].y)
            return path
        }
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            val midX = (prev.x + curr.x) * 0.5f
            val midY = (prev.y + curr.y) * 0.5f
            path.quadTo(prev.x, prev.y, midX, midY)
        }
        path.lineTo(points.last().x, points.last().y)
        return path
    }

    private fun buildStarPath(cx: Float, cy: Float, outerR: Float): Path {
        val path = Path()
        val innerR = outerR * 0.42f
        val points = 10
        for (i in 0 until points) {
            val angle = (-PI / 2.0) + i * (PI / 5.0)
            val r = if (i % 2 == 0) outerR else innerR
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private fun applyOpacity(colorArgb: Int, opacity: Float): Int {
        val baseAlpha = (colorArgb ushr 24) and 0xFF
        val combined = (baseAlpha * opacity.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (combined shl 24) or (colorArgb and 0x00FFFFFF)
    }
}

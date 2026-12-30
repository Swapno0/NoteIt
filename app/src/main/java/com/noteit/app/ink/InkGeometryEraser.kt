package com.noteit.app.ink

import android.graphics.RectF
import androidx.annotation.WorkerThread
import androidx.ink.brush.InputToolType
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.MutableParallelogram
import androidx.ink.geometry.MutableSegment
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.ExperimentalInkEraserApi
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.InkStroke
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class EraserSegment(val x0: Float, val y0: Float, val x1: Float, val y1: Float)

data class EraserResult(
    val strokes: List<InkStroke>,
    val shapes: List<CanvasShape>,
    val changed: Boolean
)

/**
 * Performs exact `ink-geometry` [PartitionedMesh] hit-testing and experimental partial erasing
 * (`Stroke.subtract` / `Stroke.split`) strictly off the UI thread.
 *
 * Falls back cleanly to [LassoGeometry] when running without native Ink libraries (e.g. JVM tests).
 */
object InkGeometryEraser {

    @WorkerThread
    fun eraseWholeStrokes(
        strokes: List<InkStroke>,
        shapes: List<CanvasShape>,
        segments: List<EraserSegment>,
        radius: Float,
        highlighterOnly: Boolean,
        isDarkPaper: Boolean,
        candidateMask: BooleanArray? = null
    ): EraserResult {
        if (segments.isEmpty()) return EraserResult(strokes, shapes, false)

        val sweepBounds = computeSweepBounds(segments, radius)
        val scratchSeg = MutableSegment()
        val scratchParallelogram = MutableParallelogram()
        val identity = AffineTransform.IDENTITY
        val useNative = InkRuntime.isAvailable

        var changed = false
        val keptStrokes = ArrayList<InkStroke>(strokes.size)

        for (i in strokes.indices) {
            val stroke = strokes[i]
            if (candidateMask != null && i < candidateMask.size && !candidateMask[i]) {
                keptStrokes.add(stroke)
                continue
            }
            if (highlighterOnly && stroke.toolType != ToolType.HIGHLIGHTER) {
                keptStrokes.add(stroke)
                continue
            }

            val hit = if (useNative) {
                val cached = InkStrokeBridge.getOrCreateNativeStroke(stroke, isDarkPaper)
                if (cached != null) {
                    if (!RectF.intersects(sweepBounds, cached.bounds)) {
                        false
                    } else {
                        segments.any { seg ->
                            intersectsSegmentNative(
                                cached.stroke.shape,
                                seg,
                                radius,
                                scratchSeg,
                                scratchParallelogram,
                                identity
                            )
                        }
                    }
                } else {
                    intersectsSegmentFallback(stroke, segments, radius)
                }
            } else {
                intersectsSegmentFallback(stroke, segments, radius)
            }

            if (hit) {
                changed = true
            } else {
                keptStrokes.add(stroke)
            }
        }

        val keptShapes = if (!highlighterOnly) {
            val filtered = shapes.filterNot { shape ->
                segments.any { seg ->
                    val midX = (seg.x0 + seg.x1) * 0.5f
                    val midY = (seg.y0 + seg.y1) * 0.5f
                    LassoGeometry.hitTestShape(shape, seg.x0, seg.y0, radius) ||
                        LassoGeometry.hitTestShape(shape, midX, midY, radius) ||
                        LassoGeometry.hitTestShape(shape, seg.x1, seg.y1, radius)
                }
            }
            if (filtered.size != shapes.size) changed = true
            filtered
        } else {
            shapes
        }

        return EraserResult(keptStrokes, keptShapes, changed)
    }

    @WorkerThread
    @OptIn(ExperimentalInkEraserApi::class)
    fun erasePartialStrokes(
        strokes: List<InkStroke>,
        shapes: List<CanvasShape>,
        segments: List<EraserSegment>,
        radius: Float,
        highlighterOnly: Boolean,
        isDarkPaper: Boolean,
        candidateMask: BooleanArray? = null
    ): EraserResult {
        if (segments.isEmpty()) return EraserResult(strokes, shapes, false)

        if (!InkRuntime.isAvailable) {
            return erasePartialFallback(strokes, shapes, segments, radius, highlighterOnly)
        }

        val maskStroke = buildEraserMaskStroke(segments, radius)
            ?: return erasePartialFallback(strokes, shapes, segments, radius, highlighterOnly)
        val maskMesh = maskStroke.shape
        val maskBounds = computeSweepBounds(segments, radius)
        val identity = AffineTransform.IDENTITY
        val splitTolerance = max(1f, radius * 0.35f)

        var changed = false
        val outStrokes = ArrayList<InkStroke>(strokes.size)

        for (i in strokes.indices) {
            val stroke = strokes[i]
            if (candidateMask != null && i < candidateMask.size && !candidateMask[i]) {
                outStrokes.add(stroke)
                continue
            }
            if (highlighterOnly && stroke.toolType != ToolType.HIGHLIGHTER) {
                outStrokes.add(stroke)
                continue
            }

            val cached = InkStrokeBridge.getOrCreateNativeStroke(stroke, isDarkPaper)
            if (cached == null) {
                val pieces = eraseStrokeFallbackAcrossSegments(stroke, segments, radius)
                if (pieces.size != 1 || pieces[0] !== stroke) changed = true
                outStrokes.addAll(pieces)
                continue
            }

            if (!RectF.intersects(maskBounds, cached.bounds) ||
                !cached.stroke.shape.intersects(maskMesh, identity, identity)
            ) {
                outStrokes.add(stroke)
                continue
            }

            val subtracted = runCatching {
                cached.stroke.subtract(maskMesh, identity, identity)
            }.getOrNull()

            if (subtracted == null) {
                outStrokes.add(stroke)
                continue
            }

            val subBox = subtracted.shape.computeBoundingBox()
            if (subBox == null) {
                changed = true
                continue
            }

            val parts = runCatching {
                subtracted.split(identity, splitTolerance)
            }.getOrDefault(setOf(subtracted))

            changed = true
            for (part in parts) {
                val partBox = part.shape.computeBoundingBox() ?: continue
                val pad = stroke.strokeWidth + radius * 0.25f
                val filteredPts = filterSurvivingPointsForPart(
                    points = stroke.points,
                    partBoxMinX = partBox.xMin,
                    partBoxMinY = partBox.yMin,
                    partBoxMaxX = partBox.xMax,
                    partBoxMaxY = partBox.yMax,
                    pad = pad,
                    segments = segments,
                    eraserRadius = radius,
                    strokeWidth = stroke.strokeWidth
                )

                outStrokes.add(
                    InkStrokeBridge.toInkStrokeModel(
                        id = UUID.randomUUID().toString(),
                        stroke = part,
                        toolType = stroke.toolType,
                        colorArgb = stroke.colorArgb,
                        strokeWidth = stroke.strokeWidth,
                        opacity = stroke.opacity,
                        pressureSensitivity = stroke.pressureSensitivity,
                        smoothing = stroke.smoothing,
                        isDarkPaper = isDarkPaper,
                        includeEncodedMesh = true,
                        overridePoints = filteredPts
                    )
                )
            }
        }

        return EraserResult(outStrokes, shapes, changed)
    }

    internal fun filterSurvivingPointsForPart(
        points: List<StrokePoint>,
        partBoxMinX: Float,
        partBoxMinY: Float,
        partBoxMaxX: Float,
        partBoxMaxY: Float,
        pad: Float,
        segments: List<EraserSegment>,
        eraserRadius: Float,
        strokeWidth: Float
    ): List<StrokePoint> {
        val eraseHitRadius = eraserRadius + strokeWidth * 0.45f
        val runs = mutableListOf<List<StrokePoint>>()
        var current = mutableListOf<StrokePoint>()

        fun flushRun() {
            if (current.isNotEmpty()) {
                runs.add(current)
                current = mutableListOf()
            }
        }

        fun pointHitByEraser(px: Float, py: Float): Boolean =
            segments.any { seg -> pointToSegmentDist(px, py, seg.x0, seg.y0, seg.x1, seg.y1) <= eraseHitRadius }

        fun segmentHitByEraser(p0: StrokePoint, p1: StrokePoint): Boolean {
            val midX = (p0.x + p1.x) * 0.5f
            val midY = (p0.y + p1.y) * 0.5f
            return segments.any { seg ->
                pointToSegmentDist(seg.x0, seg.y0, p0.x, p0.y, p1.x, p1.y) <= eraseHitRadius ||
                    pointToSegmentDist(seg.x1, seg.y1, p0.x, p0.y, p1.x, p1.y) <= eraseHitRadius ||
                    pointToSegmentDist(midX, midY, seg.x0, seg.y0, seg.x1, seg.y1) <= eraseHitRadius
            }
        }

        for (i in points.indices) {
            val p = points[i]
            val inBox = p.x in (partBoxMinX - pad)..(partBoxMaxX + pad) &&
                p.y in (partBoxMinY - pad)..(partBoxMaxY + pad)
            if (!inBox || pointHitByEraser(p.x, p.y)) {
                flushRun()
                continue
            }
            if (i > 0 && current.isNotEmpty() && segmentHitByEraser(points[i - 1], p)) {
                flushRun()
            }
            current.add(p)
        }
        flushRun()

        val multiPointRuns = runs.filter { it.size >= 2 }
        val candidates = multiPointRuns.ifEmpty { runs }
        if (candidates.size == 2 && points.size >= 3) {
            val seamThreshold = max(strokeWidth * 3f, 24f)
            val originalClosed = hypot(
                points.last().x - points.first().x,
                points.last().y - points.first().y
            ) <= seamThreshold
            val runEndsMeet = hypot(
                candidates[1].last().x - candidates[0].first().x,
                candidates[1].last().y - candidates[0].first().y
            ) <= seamThreshold
            if (originalClosed && runEndsMeet) {
                return candidates[1] + candidates[0]
            }
        }
        if (candidates.isNotEmpty()) {
            return candidates.maxBy { it.size }
        }
        return listOf(
            StrokePoint(partBoxMinX, partBoxMinY, 0.5f, points.firstOrNull()?.timestampMs ?: 0L),
            StrokePoint(partBoxMaxX, partBoxMaxY, 0.5f, points.lastOrNull()?.timestampMs ?: 0L)
        )
    }

    private fun pointToSegmentDist(px: Float, py: Float, x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val dx = x1 - x0
        val dy = y1 - y0
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) return hypot(px - x0, py - y0)
        val t = (((px - x0) * dx + (py - y0) * dy) / lenSq).coerceIn(0f, 1f)
        return hypot(px - (x0 + t * dx), py - (y0 + t * dy))
    }

    private fun intersectsSegmentNative(
        shape: PartitionedMesh,
        seg: EraserSegment,
        radius: Float,
        scratchSeg: MutableSegment,
        scratchParallelogram: MutableParallelogram,
        identity: AffineTransform
    ): Boolean {
        val dx = seg.x1 - seg.x0
        val dy = seg.y1 - seg.y0
        return if (dx * dx + dy * dy < 0.01f) {
            val box = ImmutableBox.fromCenterAndDimensions(
                androidx.ink.geometry.ImmutableVec(seg.x0, seg.y0),
                width = radius * 2f,
                height = radius * 2f
            )
            shape.intersects(box, identity)
        } else {
            scratchSeg.start.x = seg.x0
            scratchSeg.start.y = seg.y0
            scratchSeg.end.x = seg.x1
            scratchSeg.end.y = seg.y1
            scratchParallelogram.populateFromSegmentAndPadding(scratchSeg, radius)
            shape.intersects(scratchParallelogram, identity)
        }
    }

    private fun buildEraserMaskStroke(segments: List<EraserSegment>, radius: Float): Stroke? {
        val batch = MutableStrokeInputBatch()
        var elapsed = 0L
        var lastX = Float.NaN
        var lastY = Float.NaN

        fun append(x: Float, y: Float) {
            if (!x.isFinite() || !y.isFinite()) return
            if (!lastX.isNaN() && abs(x - lastX) < 0.25f && abs(y - lastY) < 0.25f) return
            elapsed += 4L
            val ok = runCatching {
                batch.add(
                    type = InputToolType.STYLUS,
                    x = x,
                    y = y,
                    elapsedTimeMillis = elapsed
                )
            }.isSuccess
            if (ok) {
                lastX = x
                lastY = y
            }
        }

        for (seg in segments) {
            append(seg.x0, seg.y0)
            append(seg.x1, seg.y1)
        }
        if (batch.isEmpty()) return null
        val brush = InkBrushFactory.createEraserMaskBrush(radius)
        return runCatching { Stroke(brush, batch.toImmutable()) }.getOrNull()
    }

    private fun computeSweepBounds(segments: List<EraserSegment>, radius: Float): RectF {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (s in segments) {
            minX = min(minX, min(s.x0, s.x1))
            minY = min(minY, min(s.y0, s.y1))
            maxX = max(maxX, max(s.x0, s.x1))
            maxY = max(maxY, max(s.y0, s.y1))
        }
        return RectF(minX - radius, minY - radius, maxX + radius, maxY + radius)
    }

    private fun intersectsSegmentFallback(
        stroke: InkStroke,
        segments: List<EraserSegment>,
        radius: Float
    ): Boolean {
        val step = max(6f, radius * 0.45f)
        for (seg in segments) {
            val dist = hypot(seg.x1 - seg.x0, seg.y1 - seg.y0)
            val count = (dist / step).toInt().coerceIn(1, 24)
            for (i in 0..count) {
                val t = i.toFloat() / count.toFloat()
                val x = seg.x0 + (seg.x1 - seg.x0) * t
                val y = seg.y0 + (seg.y1 - seg.y0) * t
                if (LassoGeometry.hitTestStroke(stroke, x, y, radius)) return true
            }
        }
        return false
    }

    private fun erasePartialFallback(
        strokes: List<InkStroke>,
        shapes: List<CanvasShape>,
        segments: List<EraserSegment>,
        radius: Float,
        highlighterOnly: Boolean
    ): EraserResult {
        var changed = false
        val out = ArrayList<InkStroke>(strokes.size)
        for (stroke in strokes) {
            if (highlighterOnly && stroke.toolType != ToolType.HIGHLIGHTER) {
                out.add(stroke)
                continue
            }
            val pieces = eraseStrokeFallbackAcrossSegments(stroke, segments, radius)
            if (pieces.size != 1 || pieces[0] !== stroke) changed = true
            out.addAll(pieces)
        }
        return EraserResult(out, shapes, changed)
    }

    private fun eraseStrokeFallbackAcrossSegments(
        stroke: InkStroke,
        segments: List<EraserSegment>,
        radius: Float
    ): List<InkStroke> {
        var current = listOf(stroke)
        val step = max(6f, radius * 0.45f)
        for (seg in segments) {
            val dist = hypot(seg.x1 - seg.x0, seg.y1 - seg.y0)
            val count = (dist / step).toInt().coerceIn(1, 24)
            for (i in 0..count) {
                val t = i.toFloat() / count.toFloat()
                val x = seg.x0 + (seg.x1 - seg.x0) * t
                val y = seg.y0 + (seg.y1 - seg.y0) * t
                current = current.flatMap { LassoGeometry.eraseStrokePartially(it, x, y, radius) }
                if (current.isEmpty()) return emptyList()
            }
        }
        return current
    }
}

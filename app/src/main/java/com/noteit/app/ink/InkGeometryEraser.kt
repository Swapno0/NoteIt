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
        isDarkPaper: Boolean
    ): EraserResult {
        if (segments.isEmpty()) return EraserResult(strokes, shapes, false)

        val sweepBounds = computeSweepBounds(segments, radius)
        val scratchSeg = MutableSegment()
        val scratchParallelogram = MutableParallelogram()
        val identity = AffineTransform.IDENTITY
        val useNative = InkRuntime.isAvailable

        var changed = false
        val keptStrokes = ArrayList<InkStroke>(strokes.size)

        for (stroke in strokes) {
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
        isDarkPaper: Boolean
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

        for (stroke in strokes) {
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
                val filteredPts = stroke.points.filter { p ->
                    p.x in (partBox.xMin - pad)..(partBox.xMax + pad) &&
                        p.y in (partBox.yMin - pad)..(partBox.yMax + pad)
                }.ifEmpty {
                    listOf(
                        StrokePoint(partBox.xMin, partBox.yMin, 0.5f, stroke.points.firstOrNull()?.timestampMs ?: 0L),
                        StrokePoint(partBox.xMax, partBox.yMax, 0.5f, stroke.points.lastOrNull()?.timestampMs ?: 0L)
                    )
                }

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

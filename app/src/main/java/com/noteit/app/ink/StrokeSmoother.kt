package com.noteit.app.ink

import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class PointF2D(val x: Float, val y: Float)

data class RibbonGeometry(
    val left: List<PointF2D>,
    val right: List<PointF2D>,
    val startCapCenter: PointF2D,
    val startCapRadius: Float,
    val endCapCenter: PointF2D,
    val endCapRadius: Float
)

object StrokeSmoother {

    // Classic 38-degree calligraphic fountain nib angle
    private const val FOUNTAIN_NIB_ANGLE_RAD = 38.0 * PI / 180.0

    /**
     * Smooths raw stylus/touch points using a 2-pass zero-phase symmetric Gaussian filter
     * blended according to [smoothing] (0..1). Endpoints are always preserved exactly and
     * list length is unchanged, eliminating both forward EMA phase lag and high-frequency jitter.
     */
    fun smoothPoints(raw: List<StrokePoint>, smoothing: Float): List<StrokePoint> {
        if (raw.size <= 2) return raw
        val clamped = smoothing.coerceIn(0f, 0.92f)
        if (clamped < 0.02f) return raw

        val w = (clamped * 0.28f).coerceIn(0f, 0.26f)
        val centerW = 1f - 2f * w
        var src = raw
        repeat(2) {
            val dst = ArrayList<StrokePoint>(src.size)
            dst.add(src.first())
            for (i in 1 until src.lastIndex) {
                val prev = src[i - 1]
                val curr = src[i]
                val next = src[i + 1]
                val sx = prev.x * w + curr.x * centerW + next.x * w
                val sy = prev.y * w + curr.y * centerW + next.y * w
                val sp = prev.pressure * w + curr.pressure * centerW + next.pressure * w
                dst.add(StrokePoint(sx, sy, sp.coerceIn(0.05f, 1f), curr.timestampMs))
            }
            dst.add(src.last())
            src = dst
        }
        return src
    }

    /**
     * Drops near-duplicate overlapping micro-jitter samples while keeping the exact start and end points.
     * Prevents degenerate tangent spikes and pinched ribbon polygons on tight cursive loops.
     */
    fun filterNearDuplicates(points: List<StrokePoint>, minDistance: Float = 0.45f): List<StrokePoint> {
        if (points.size <= 2) return points
        val minDistSq = minDistance * minDistance
        val out = ArrayList<StrokePoint>(points.size)
        out.add(points.first())
        for (i in 1 until points.lastIndex) {
            val last = out.last()
            val curr = points[i]
            val dx = curr.x - last.x
            val dy = curr.y - last.y
            if (dx * dx + dy * dy >= minDistSq) {
                out.add(curr)
            }
        }
        val tail = points.last()
        val prev = out.last()
        val dx = tail.x - prev.x
        val dy = tail.y - prev.y
        if (dx * dx + dy * dy < 0.0001f && out.size > 1) {
            out[out.lastIndex] = tail
        } else {
            out.add(tail)
        }
        return out
    }

    /**
     * Interpolates sparse points using Catmull-Rom splines so fast curves stay silky smooth even at 500% zoom.
     */
    fun interpolateCatmullRom(points: List<StrokePoint>, maxSegmentLength: Float = 3f): List<StrokePoint> {
        if (points.size < 3) return points
        val out = ArrayList<StrokePoint>(points.size * 2)
        out.add(points.first())

        for (i in 0 until points.lastIndex) {
            val p0 = points[max(0, i - 1)]
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = points[min(points.lastIndex, i + 2)]

            val dist = hypot(p2.x - p1.x, p2.y - p1.y)
            val steps = (dist / maxSegmentLength).toInt().coerceIn(1, 8)

            for (s in 1..steps) {
                val t = s.toFloat() / steps.toFloat()
                val t2 = t * t
                val t3 = t2 * t

                val x = 0.5f * (
                    (2f * p1.x) +
                        (-p0.x + p2.x) * t +
                        (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 +
                        (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3
                    )
                val y = 0.5f * (
                    (2f * p1.y) +
                        (-p0.y + p2.y) * t +
                        (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 +
                        (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3
                    )
                val p = p1.pressure + (p2.pressure - p1.pressure) * t
                val ts = p1.timestampMs + ((p2.timestampMs - p1.timestampMs) * t).toLong()
                out.add(StrokePoint(x, y, p.coerceIn(0.05f, 1f), ts))
            }
        }
        return out
    }

    /**
     * Computes stroke half-width (radius) with distinct physical feel per pen type:
     * - FOUNTAIN: expressive calligraphic nib (~38°) + strong pressure & velocity variation
     * - BALLPOINT: crisp, uniform everyday width with minimal pressure drift
     * - BRUSH: wide dynamic swell & graceful tapering
     * - PENCIL: subtle pressure variation with softer alpha
     */
    fun computeSegmentRadius(
        baseWidth: Float,
        toolType: ToolType,
        pressure: Float,
        velocityPxPerMs: Float,
        pressureSensitivity: Float,
        dx: Float = 0f,
        dy: Float = 1f
    ): Float {
        val baseRadius = (baseWidth * 0.5f).coerceAtLeast(0.4f)
        val clampedPressure = pressure.coerceIn(0.05f, 1f)
        val sens = pressureSensitivity.coerceIn(0f, 1f)

        val factor = when (toolType) {
            ToolType.FOUNTAIN -> {
                // True calligraphic nib modulation based on stroke direction vs ~38° nib angle
                val hasDir = (dx * dx + dy * dy) > 0.01f
                val nibFactor = if (hasDir) {
                    val strokeAngle = atan2(dy.toDouble(), dx.toDouble())
                    0.34f + 0.92f * abs(sin(strokeAngle - FOUNTAIN_NIB_ANGLE_RAD)).toFloat()
                } else 0.85f
                val velocityThin = (1f - (velocityPxPerMs * 0.25f)).coerceIn(0.60f, 1.12f)
                val pressureFactor = 0.30f + clampedPressure * 1.45f
                val raw = nibFactor * pressureFactor * velocityThin
                1f + (raw - 1f) * max(sens, 0.55f)
            }
            ToolType.FOUNTAIN_SOFT -> {
                // Rounder, smoother hybrid between fountain pen and ballpoint
                val hasDir = (dx * dx + dy * dy) > 0.01f
                val nibFactor = if (hasDir) {
                    val strokeAngle = atan2(dy.toDouble(), dx.toDouble())
                    0.62f + 0.56f * abs(sin(strokeAngle - FOUNTAIN_NIB_ANGLE_RAD)).toFloat()
                } else 0.90f
                val velocityThin = (1f - (velocityPxPerMs * 0.21f)).coerceIn(0.68f, 1.10f)
                val pressureFactor = 0.42f + clampedPressure * 1.24f
                val raw = nibFactor * pressureFactor * velocityThin
                1f + (raw - 1f) * max(sens, 0.48f)
            }
            ToolType.BRUSH -> {
                val velocityThin = (1f - (velocityPxPerMs * 0.22f)).coerceIn(0.50f, 1.14f)
                val pressureFactor = 0.22f + clampedPressure * 2.15f
                val raw = pressureFactor * velocityThin
                1f + (raw - 1f) * max(sens, 0.65f)
            }
            ToolType.PENCIL -> {
                val pressureFactor = 0.68f + clampedPressure * 0.64f
                1f + (pressureFactor - 1f) * sens
            }
            ToolType.BALLPOINT -> {
                // Clean, steady, uniform line — unmistakably distinct from fountain & brush
                val pressureFactor = 0.89f + clampedPressure * 0.20f
                1f + (pressureFactor - 1f) * (sens * 0.35f)
            }
            else -> 1f
        }

        return (baseRadius * factor).coerceIn(baseRadius * 0.22f, baseRadius * 2.5f)
    }

    /**
     * Builds left/right offset edge polygons for variable-width filled ink rendering.
     */
    fun buildRibbonPolygon(
        points: List<StrokePoint>,
        baseWidth: Float,
        toolType: ToolType,
        pressureSensitivity: Float
    ): RibbonGeometry {
        if (points.isEmpty()) {
            val zero = PointF2D(0f, 0f)
            return RibbonGeometry(emptyList(), emptyList(), zero, 0f, zero, 0f)
        }

        if (points.size == 1) {
            val p = points.first()
            val r = computeSegmentRadius(baseWidth, toolType, p.pressure, 0f, pressureSensitivity)
            val center = PointF2D(p.x, p.y)
            return RibbonGeometry(
                left = listOf(PointF2D(p.x - r, p.y)),
                right = listOf(PointF2D(p.x + r, p.y)),
                startCapCenter = center,
                startCapRadius = r,
                endCapCenter = center,
                endCapRadius = r
            )
        }

        val left = ArrayList<PointF2D>(points.size)
        val right = ArrayList<PointF2D>(points.size)
        val radii = FloatArray(points.size)

        var lastVelocity = 0f
        for (i in points.indices) {
            val curr = points[i]
            val prev = if (i > 0) points[i - 1] else curr
            val next = if (i < points.lastIndex) points[i + 1] else curr

            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val len = hypot(dx, dy)

            val dt = if (i > 0) max(1L, curr.timestampMs - prev.timestampMs).toFloat() else 16f
            val stepDist = if (i > 0) hypot(curr.x - prev.x, curr.y - prev.y) else 0f
            val instantVel = stepDist / dt
            lastVelocity = lastVelocity * 0.6f + instantVel * 0.4f

            // Expressive start/end taper for Fountain and Brush; softer rounded taper for Fountain 2
            val progress = i.toFloat() / points.lastIndex.toFloat()
            val endTaper = when (toolType) {
                ToolType.FOUNTAIN, ToolType.BRUSH -> {
                    val tail = min(progress, 1f - progress)
                    if (tail < 0.09f && points.size > 5) 0.42f + (tail / 0.09f) * 0.58f else 1f
                }
                ToolType.FOUNTAIN_SOFT -> {
                    val tail = min(progress, 1f - progress)
                    if (tail < 0.08f && points.size > 5) 0.58f + (tail / 0.08f) * 0.42f else 1f
                }
                else -> 1f
            }

            val radius = computeSegmentRadius(
                baseWidth = baseWidth,
                toolType = toolType,
                pressure = curr.pressure,
                velocityPxPerMs = lastVelocity,
                pressureSensitivity = pressureSensitivity,
                dx = dx,
                dy = dy
            ) * endTaper

            radii[i] = radius
        }

        // 2-pass 3-tap smoothing on radii so nib angle / pressure transitions flow smoothly with zero saw-tooth edges
        if (radii.size >= 3) {
            val temp = FloatArray(radii.size)
            repeat(2) {
                temp[0] = radii[0]
                temp[radii.lastIndex] = radii[radii.lastIndex]
                for (i in 1 until radii.lastIndex) {
                    temp[i] = radii[i - 1] * 0.25f + radii[i] * 0.5f + radii[i + 1] * 0.25f
                }
                System.arraycopy(temp, 0, radii, 0, radii.size)
            }
        }

        var lastNx = 0f
        var lastNy = 1f
        for (i in points.indices) {
            val curr = points[i]
            val prev = if (i > 0) points[i - 1] else curr
            val next = if (i < points.lastIndex) points[i + 1] else curr
            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val len = hypot(dx, dy)

            val nx: Float
            val ny: Float
            if (len > 0.0001f) {
                nx = -dy / len
                ny = dx / len
                lastNx = nx
                lastNy = ny
            } else {
                nx = lastNx
                ny = lastNy
            }

            val radius = radii[i]
            left.add(PointF2D(curr.x + nx * radius, curr.y + ny * radius))
            right.add(PointF2D(curr.x - nx * radius, curr.y - ny * radius))
        }

        return RibbonGeometry(
            left = left,
            right = right,
            startCapCenter = PointF2D(points.first().x, points.first().y),
            startCapRadius = radii.first(),
            endCapCenter = PointF2D(points.last().x, points.last().y),
            endCapRadius = radii.last()
        )
    }
}

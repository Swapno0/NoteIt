package com.noteit.app.ink

import com.noteit.app.model.CanvasShape
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import java.util.UUID
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class RecognizedShape(
    val shapeType: ShapeType,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val confidence: Float
)

object ShapeRecognizer {

    fun recognize(points: List<StrokePoint>): RecognizedShape? {
        if (points.size < 4) return null

        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val width = maxX - minX
        val height = maxY - minY
        val diag = hypot(width, height)
        if (diag < 35f) return null

        val totalLength = pathLength(points)
        if (totalLength < 30f) return null

        val start = points.first()
        val end = points.last()
        val endGap = hypot(end.x - start.x, end.y - start.y)

        // 1. Straight line check
        val straightness = endGap / totalLength
        if (straightness > 0.90f) {
            val maxDev = maxPerpendicularDistance(points, start.x, start.y, end.x, end.y)
            if (maxDev <= max(14f, endGap * 0.08f)) {
                return RecognizedShape(
                    shapeType = ShapeType.LINE,
                    startX = start.x,
                    startY = start.y,
                    endX = end.x,
                    endY = end.y,
                    confidence = straightness.coerceIn(0f, 1f)
                )
            }
        }

        // Closed shape checks
        val isClosed = endGap <= max(45f, diag * 0.28f)
        if (!isClosed) return null

        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val rx = max(width * 0.5f, 1f)
        val ry = max(height * 0.5f, 1f)

        // 2. Circle / Ellipse check: normalized radial distance from center should stay near 1.0
        val radialErrors = points.map { p ->
            val nx = (p.x - cx) / rx
            val ny = (p.y - cy) / ry
            sqrt(nx * nx + ny * ny)
        }
        val meanR = radialErrors.average().toFloat()
        val variance = radialErrors.map { (it - meanR) * (it - meanR) }.average().toFloat()
        val stdDev = sqrt(variance)

        // 3. Corner count via simplified polyline (RDP)
        val simplified = ramerDouglasPeucker(points, epsilon = max(12f, diag * 0.06f))
        val vertices = removeClosureDuplicate(simplified, max(20f, diag * 0.12f))
        val cornerCount = countSharpCorners(vertices)

        // If ellipse fit is very tight and few sharp corners, prefer OVAL
        if (stdDev < 0.14f && meanR in 0.85f..1.15f && cornerCount <= 2) {
            return RecognizedShape(
                shapeType = ShapeType.OVAL,
                startX = minX,
                startY = minY,
                endX = maxX,
                endY = maxY,
                confidence = (1f - stdDev).coerceIn(0f, 1f)
            )
        }

        // Rectangle check: 4 dominant corners and points stay close to bounding box edges
        if (vertices.size in 4..6 && cornerCount in 3..5) {
            val edgeDeviation = points.map { p ->
                minOf(
                    abs(p.x - minX),
                    abs(p.x - maxX),
                    abs(p.y - minY),
                    abs(p.y - maxY)
                )
            }.average().toFloat()
            if (edgeDeviation <= max(14f, diag * 0.08f)) {
                return RecognizedShape(
                    shapeType = ShapeType.RECTANGLE,
                    startX = minX,
                    startY = minY,
                    endX = maxX,
                    endY = maxY,
                    confidence = 0.88f
                )
            }
        }

        // Triangle check: 3 dominant corners
        if (vertices.size == 3 || (vertices.size in 3..4 && cornerCount == 3)) {
            return RecognizedShape(
                shapeType = ShapeType.TRIANGLE,
                startX = minX,
                startY = minY,
                endX = maxX,
                endY = maxY,
                confidence = 0.84f
            )
        }

        // Fallback ellipse if reasonably round
        if (stdDev < 0.20f && meanR in 0.78f..1.22f) {
            return RecognizedShape(
                shapeType = ShapeType.OVAL,
                startX = minX,
                startY = minY,
                endX = maxX,
                endY = maxY,
                confidence = (1f - stdDev).coerceIn(0f, 1f)
            )
        }

        return null
    }

    fun toCanvasShape(
        recognized: RecognizedShape,
        colorArgb: Long,
        strokeWidth: Float,
        opacity: Float
    ): CanvasShape {
        return CanvasShape(
            id = UUID.randomUUID().toString(),
            shapeType = recognized.shapeType,
            startX = recognized.startX,
            startY = recognized.startY,
            endX = recognized.endX,
            endY = recognized.endY,
            strokeColorArgb = colorArgb,
            fillColorArgb = null,
            strokeWidth = strokeWidth,
            opacity = opacity,
            dashed = false
        )
    }

    private fun pathLength(points: List<StrokePoint>): Float {
        var len = 0f
        for (i in 1 until points.size) {
            len += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        return len
    }

    private fun maxPerpendicularDistance(
        points: List<StrokePoint>,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val denom = hypot(dx, dy)
        if (denom < 0.0001f) return 0f
        var maxD = 0f
        for (p in points) {
            val d = abs(dy * p.x - dx * p.y + x2 * y1 - y2 * x1) / denom
            if (d > maxD) maxD = d
        }
        return maxD
    }

    private fun ramerDouglasPeucker(points: List<StrokePoint>, epsilon: Float): List<StrokePoint> {
        if (points.size <= 2) return points
        var maxDist = 0f
        var index = 0
        val start = points.first()
        val end = points.last()

        val dx = end.x - start.x
        val dy = end.y - start.y
        val denom = hypot(dx, dy)

        for (i in 1 until points.lastIndex) {
            val p = points[i]
            val dist = if (denom < 0.0001f) {
                hypot(p.x - start.x, p.y - start.y)
            } else {
                abs(dy * p.x - dx * p.y + end.x * start.y - end.y * start.x) / denom
            }
            if (dist > maxDist) {
                maxDist = dist
                index = i
            }
        }

        return if (maxDist > epsilon) {
            val left = ramerDouglasPeucker(points.subList(0, index + 1), epsilon)
            val right = ramerDouglasPeucker(points.subList(index, points.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun removeClosureDuplicate(vertices: List<StrokePoint>, threshold: Float): List<StrokePoint> {
        if (vertices.size <= 2) return vertices
        val first = vertices.first()
        val last = vertices.last()
        return if (hypot(first.x - last.x, first.y - last.y) <= threshold) {
            vertices.dropLast(1)
        } else {
            vertices
        }
    }

    private fun countSharpCorners(vertices: List<StrokePoint>): Int {
        if (vertices.size < 3) return 0
        var count = 0
        val n = vertices.size
        for (i in 0 until n) {
            val prev = vertices[(i - 1 + n) % n]
            val curr = vertices[i]
            val next = vertices[(i + 1) % n]

            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y

            val l1 = hypot(v1x, v1y)
            val l2 = hypot(v2x, v2y)
            if (l1 < 1f || l2 < 1f) continue

            val dot = ((v1x * v2x + v1y * v2y) / (l1 * l2)).coerceIn(-1f, 1f)
            val angleDeg = Math.toDegrees(acos(dot).toDouble())
            if (angleDeg < 130.0) {
                count++
            }
        }
        return count
    }
}

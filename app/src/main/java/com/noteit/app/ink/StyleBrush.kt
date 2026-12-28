package com.noteit.app.ink

import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import kotlin.math.max
import kotlin.math.min

/** Sweeps the recorded centerlines, preserving stroke identity, input and drawing order. */
internal class StyleBrush(private val config: CanvasToolConfig) {
    companion object { const val RADIUS = 12f }

    fun apply(content: PageContent, sweep: List<EraserSegment>): PageContent {
        if (sweep.isEmpty() || !config.stylePen.isInkPen) return content
        var result: MutableList<InkStroke>? = null
        content.strokes.forEachIndexed { index, stroke ->
            if (!stroke.toolType.isInkPen) return@forEachIndexed
            val sameBrush = stroke.toolType == config.stylePen && stroke.strokeWidth == config.strokeWidth
            if (sameBrush && stroke.colorArgb == config.colorArgb && stroke.opacity == config.opacity) {
                return@forEachIndexed
            }
            if (sweep.none { hits(stroke, it) }) return@forEachIndexed
            val changed = result ?: content.strokes.toMutableList().also { result = it }
            changed[index] = stroke.copy(
                toolType = config.stylePen,
                colorArgb = config.colorArgb,
                strokeWidth = config.strokeWidth,
                opacity = config.opacity,
                inkMeshBase64 = if (sameBrush) stroke.inkMeshBase64 else null
            )
        }
        return result?.let { content.copy(strokes = it) } ?: content
    }

    private fun hits(stroke: InkStroke, sweep: EraserSegment): Boolean {
        val points = stroke.points
        if (points.isEmpty()) return false
        val reach = RADIUS + stroke.strokeWidth / 2f
        val (x, y, endX, endY) = sweep
        if (points is CompactStrokePointList && points.hasBounds() &&
            (points.boundsRight < min(x, endX) - reach || points.boundsLeft > max(x, endX) + reach ||
                points.boundsBottom < min(y, endY) - reach || points.boundsTop > max(y, endY) + reach)
        ) return false

        var a = points.first()
        if (LassoGeometry.pointToSegmentDistance(a.x, a.y, x, y, endX, endY) <= reach) return true
        for (i in 1 until points.size) {
            val b = points[i]
            // Long segments can cross even when all four endpoints are outside the brush.
            val dx = endX - x
            val dy = endY - y
            val sx = b.x - a.x
            val sy = b.y - a.y
            val cross = dx * sy - dy * sx
            if (cross != 0f) {
                val t = ((a.x - x) * sy - (a.y - y) * sx) / cross
                val u = ((a.x - x) * dy - (a.y - y) * dx) / cross
                if (t in 0f..1f && u in 0f..1f) return true
            }
            if (LassoGeometry.pointToSegmentDistance(b.x, b.y, x, y, endX, endY) <= reach ||
                LassoGeometry.pointToSegmentDistance(x, y, a.x, a.y, b.x, b.y) <= reach ||
                LassoGeometry.pointToSegmentDistance(endX, endY, a.x, a.y, b.x, b.y) <= reach
            ) return true
            a = b
        }
        return false
    }
}

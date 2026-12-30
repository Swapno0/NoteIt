package com.noteit.app.ink

import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.InkStroke
import com.noteit.app.model.ToolType
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TileCoord(val col: Int, val row: Int)

data class TileRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun intersects(other: TileRect): Boolean =
        left <= other.right && right >= other.left && top <= other.bottom && bottom >= other.top
}

data class TileLogicalBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val pxWidth: Int,
    val pxHeight: Int
)

data class TileScreenRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Pure tile geometry, PDF-background tiling policy, zoom-bucket selection, stroke-to-tile mapping,
 * and integer pixel snapping for `512×512` GPU page tiles.
 */
object PageTileMath {
    const val TILE_SIZE_PX = 512
    const val HEAVY_STROKE_THRESHOLD = 400

    /**
     * Only PDF pages use `512×512` GPU tiles (strictly for the static PDF background layer).
     * All notebook handwriting, shapes, blocks, and PDF ink overlays render synchronously through
     * GPU `RenderNode` chunks for zero-blink, zero-refresh writing and erasing.
     */
    fun shouldUseTiles(strokeCount: Int, hasPdf: Boolean): Boolean = hasPdf

    fun selectZoomBucket(totalScale: Float): Int = when {
        totalScale <= 1.35f -> 1
        totalScale <= 2.70f -> 2
        else -> 4
    }

    fun tileLogicalSize(zoomBucket: Int): Float =
        TILE_SIZE_PX.toFloat() / zoomBucket.coerceIn(1, 4)

    fun gridDimensions(pageWidthPt: Float, pageHeightPt: Float, zoomBucket: Int): Pair<Int, Int> {
        val logical = tileLogicalSize(zoomBucket)
        val cols = ceil(pageWidthPt.coerceAtLeast(1f) / logical).toInt().coerceAtLeast(1)
        val rows = ceil(pageHeightPt.coerceAtLeast(1f) / logical).toInt().coerceAtLeast(1)
        return cols to rows
    }

    fun tileBounds(
        col: Int,
        row: Int,
        zoomBucket: Int,
        pageWidthPt: Float,
        pageHeightPt: Float
    ): TileLogicalBounds {
        val bucket = zoomBucket.coerceIn(1, 4)
        val logical = tileLogicalSize(bucket)
        val left = (col * logical).coerceIn(0f, pageWidthPt)
        val top = (row * logical).coerceIn(0f, pageHeightPt)
        val right = ((col + 1) * logical).coerceIn(left, pageWidthPt)
        val bottom = ((row + 1) * logical).coerceIn(top, pageHeightPt)
        val pxWidth = ceil((right - left) * bucket).toInt().coerceIn(1, TILE_SIZE_PX)
        val pxHeight = ceil((bottom - top) * bucket).toInt().coerceIn(1, TILE_SIZE_PX)
        return TileLogicalBounds(left, top, right, bottom, pxWidth, pxHeight)
    }

    fun visibleTiles(
        visLeftPt: Float,
        visTopPt: Float,
        visRightPt: Float,
        visBottomPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        zoomBucket: Int
    ): List<TileCoord> {
        val clampedLeft = visLeftPt.coerceIn(0f, pageWidthPt)
        val clampedTop = visTopPt.coerceIn(0f, pageHeightPt)
        val clampedRight = visRightPt.coerceIn(clampedLeft, pageWidthPt)
        val clampedBottom = visBottomPt.coerceIn(clampedTop, pageHeightPt)
        if (clampedRight <= clampedLeft || clampedBottom <= clampedTop) return emptyList()

        val (cols, rows) = gridDimensions(pageWidthPt, pageHeightPt, zoomBucket)
        val logical = tileLogicalSize(zoomBucket)
        val minCol = floor(clampedLeft / logical).toInt().coerceIn(0, cols - 1)
        val maxCol = floor((clampedRight - 0.001f).coerceAtLeast(0f) / logical).toInt().coerceIn(minCol, cols - 1)
        val minRow = floor(clampedTop / logical).toInt().coerceIn(0, rows - 1)
        val maxRow = floor((clampedBottom - 0.001f).coerceAtLeast(0f) / logical).toInt().coerceIn(minRow, rows - 1)

        val centerX = (clampedLeft + clampedRight) * 0.5f
        val centerY = (clampedTop + clampedBottom) * 0.5f
        val out = ArrayList<TileCoord>((maxCol - minCol + 1) * (maxRow - minRow + 1))
        for (r in minRow..maxRow) {
            for (c in minCol..maxCol) {
                out.add(TileCoord(c, r))
            }
        }
        out.sortBy { coord ->
            val tx = (coord.col + 0.5f) * logical
            val ty = (coord.row + 0.5f) * logical
            val dx = tx - centerX
            val dy = ty - centerY
            dx * dx + dy * dy
        }
        return out
    }

    fun strokeBounds(stroke: InkStroke): TileRect? {
        val pts = stroke.points
        if (pts.isEmpty()) return null
        val minX: Float
        val minY: Float
        val maxX: Float
        val maxY: Float
        if (pts is CompactStrokePointList && pts.hasBounds()) {
            minX = pts.boundsLeft
            minY = pts.boundsTop
            maxX = pts.boundsRight
            maxY = pts.boundsBottom
        } else {
            var lx = Float.POSITIVE_INFINITY
            var ly = Float.POSITIVE_INFINITY
            var rx = Float.NEGATIVE_INFINITY
            var ry = Float.NEGATIVE_INFINITY
            for (i in pts.indices) {
                val x = if (pts is CompactStrokePointList) pts.getX(i) else pts[i].x
                val y = if (pts is CompactStrokePointList) pts.getY(i) else pts[i].y
                if (x < lx) lx = x
                if (y < ly) ly = y
                if (x > rx) rx = x
                if (y > ry) ry = y
            }
            minX = lx
            minY = ly
            maxX = rx
            maxY = ry
        }
        val pad = stroke.strokeWidth * 1.5f + 6f
        return TileRect(minX - pad, minY - pad, maxX + pad, maxY + pad)
    }

    fun shapeBounds(shape: CanvasShape): TileRect {
        val pad = shape.strokeWidth + 6f
        return TileRect(
            left = min(shape.startX, shape.endX) - pad,
            top = min(shape.startY, shape.endY) - pad,
            right = max(shape.startX, shape.endX) + pad,
            bottom = max(shape.startY, shape.endY) + pad
        )
    }

    fun imageBounds(img: CanvasImage): TileRect {
        if (img.rotationDeg == 0f) {
            return TileRect(img.x - 4f, img.y - 4f, img.x + img.width + 4f, img.y + img.height + 4f)
        }
        val cx = img.x + img.width * 0.5f
        val cy = img.y + img.height * 0.5f
        val halfDiag = hypot(img.width.toDouble(), img.height.toDouble()).toFloat() * 0.5f + 4f
        return TileRect(cx - halfDiag, cy - halfDiag, cx + halfDiag, cy + halfDiag)
    }

    fun blockBounds(block: CanvasBlock): TileRect {
        val effH = LassoGeometry.effectiveBlockHeight(block)
        val pad = 12f
        return TileRect(
            left = block.x - pad,
            top = block.y - pad,
            right = block.x + block.width + pad,
            bottom = block.y + effH + pad
        )
    }

    fun tilesIntersecting(
        rect: TileRect,
        pageWidthPt: Float,
        pageHeightPt: Float,
        zoomBucket: Int
    ): Set<TileCoord> {
        if (rect.right < 0f || rect.bottom < 0f || rect.left > pageWidthPt || rect.top > pageHeightPt) {
            return emptySet()
        }
        val (cols, rows) = gridDimensions(pageWidthPt, pageHeightPt, zoomBucket)
        val logical = tileLogicalSize(zoomBucket)
        val minCol = floor(rect.left.coerceAtLeast(0f) / logical).toInt().coerceIn(0, cols - 1)
        val maxCol = floor(rect.right.coerceAtMost(pageWidthPt) / logical).toInt().coerceIn(minCol, cols - 1)
        val minRow = floor(rect.top.coerceAtLeast(0f) / logical).toInt().coerceIn(0, rows - 1)
        val maxRow = floor(rect.bottom.coerceAtMost(pageHeightPt) / logical).toInt().coerceIn(minRow, rows - 1)
        val out = LinkedHashSet<TileCoord>((maxCol - minCol + 1) * (maxRow - minRow + 1))
        for (r in minRow..maxRow) {
            for (c in minCol..maxCol) {
                out.add(TileCoord(c, r))
            }
        }
        return out
    }

    /**
     * Computes integer screen-pixel destination rect so adjacent tiles share the exact same
     * interior edge coordinate (`left[col + 1] == right[col]`), preventing 1 px hairline gaps.
     */
    fun snapTileScreenRect(
        col: Int,
        row: Int,
        cols: Int,
        rows: Int,
        zoomBucket: Int,
        pageWidthPt: Float,
        pageHeightPt: Float,
        panX: Float,
        panY: Float,
        totalScale: Float
    ): TileScreenRect {
        val logical = tileLogicalSize(zoomBucket)
        val left = floor(panX + col * logical * totalScale).toInt()
        val top = floor(panY + row * logical * totalScale).toInt()
        val rawRight = if (col == cols - 1) {
            ceil(panX + pageWidthPt * totalScale).toInt()
        } else {
            floor(panX + (col + 1) * logical * totalScale).toInt()
        }
        val rawBottom = if (row == rows - 1) {
            ceil(panY + pageHeightPt * totalScale).toInt()
        } else {
            floor(panY + (row + 1) * logical * totalScale).toInt()
        }
        return TileScreenRect(
            left = left,
            top = top,
            right = rawRight.coerceAtLeast(left + 1),
            bottom = rawBottom.coerceAtLeast(top + 1)
        )
    }
}

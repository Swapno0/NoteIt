package com.noteit.app.ink

import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.InkStroke
import java.util.IdentityHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight spatial hash grid over a page's [InkStroke] bounding boxes.
 * Accelerates eraser, lasso, and style-brush hit queries from O(N) full scans down to the
 * small set of strokes overlapping the queried region.
 */
class StrokeSpatialIndex(
    val cellSize: Float = 128f
) {
    private val invCellSize = 1f / cellSize.coerceAtLeast(16f)
    private var strokeCount: Int = 0
    private var minXs: FloatArray = FloatArray(0)
    private var minYs: FloatArray = FloatArray(0)
    private var maxXs: FloatArray = FloatArray(0)
    private var maxYs: FloatArray = FloatArray(0)
    private val grid = HashMap<Long, MutableList<Int>>()

    val size: Int get() = strokeCount

    fun build(strokes: List<InkStroke>) {
        grid.clear()
        val n = strokes.size
        strokeCount = n
        if (n == 0) return
        if (minXs.size < n) {
            minXs = FloatArray(n)
            minYs = FloatArray(n)
            maxXs = FloatArray(n)
            maxYs = FloatArray(n)
        }
        for (i in 0 until n) {
            val s = strokes[i]
            val pts = s.points
            if (pts.isEmpty()) {
                minXs[i] = Float.NaN
                continue
            }
            var l: Float
            var t: Float
            var r: Float
            var b: Float
            val compact = pts as? CompactStrokePointList
            if (compact != null && compact.hasBounds()) {
                l = compact.boundsLeft
                t = compact.boundsTop
                r = compact.boundsRight
                b = compact.boundsBottom
            } else {
                l = pts[0].x
                r = l
                t = pts[0].y
                b = t
                for (pIdx in 1 until pts.size) {
                    val p = pts[pIdx]
                    if (p.x < l) l = p.x
                    if (p.x > r) r = p.x
                    if (p.y < t) t = p.y
                    if (p.y > b) b = p.y
                }
            }
            val pad = max(s.strokeWidth * 0.6f, 2f)
            l -= pad; t -= pad; r += pad; b += pad
            minXs[i] = l; minYs[i] = t; maxXs[i] = r; maxYs[i] = b

            val cx0 = cellCoord(l)
            val cx1 = cellCoord(r)
            val cy0 = cellCoord(t)
            val cy1 = cellCoord(b)
            // Guard degenerate giant strokes from flooding thousands of grid cells.
            if ((cx1 - cx0 + 1).toLong() * (cy1 - cy0 + 1).toLong() > 256L) {
                grid.getOrPut(GLOBAL_BUCKET_KEY) { ArrayList() }.add(i)
            } else {
                for (cy in cy0..cy1) {
                    for (cx in cx0..cx1) {
                        grid.getOrPut(packCell(cx, cy)) { ArrayList(4) }.add(i)
                    }
                }
            }
        }
    }

    /** Returns sorted, deduplicated stroke indices whose padded bounds intersect the given rectangle. */
    fun queryBounds(left: Float, top: Float, right: Float, bottom: Float): IntArray {
        if (strokeCount == 0 || left > right || top > bottom) return EMPTY_INT_ARRAY
        val seen = HashSet<Int>()
        fun collect(bucket: List<Int>?) {
            if (bucket == null) return
            for (k in bucket.indices) {
                val idx = bucket[k]
                val l = minXs[idx]
                if (l.isNaN()) continue
                if (maxXs[idx] >= left && l <= right && maxYs[idx] >= top && minYs[idx] <= bottom) {
                    seen.add(idx)
                }
            }
        }
        collect(grid[GLOBAL_BUCKET_KEY])
        val cx0 = cellCoord(left)
        val cx1 = cellCoord(right)
        val cy0 = cellCoord(top)
        val cy1 = cellCoord(bottom)
        for (cy in cy0..cy1) {
            for (cx in cx0..cx1) {
                collect(grid[packCell(cx, cy)])
            }
        }
        if (seen.isEmpty()) return EMPTY_INT_ARRAY
        return seen.toIntArray().also { it.sort() }
    }

    /** Returns sorted, deduplicated stroke indices whose padded bounds intersect the circle around (x, y). */
    fun queryCircle(x: Float, y: Float, radius: Float): IntArray {
        val r = radius.coerceAtLeast(0f)
        return queryBounds(x - r, y - r, x + r, y + r)
    }

    /** Returns a boolean mask (length [strokeCount]) marking strokes overlapping the given rectangle. */
    fun queryBoundsMask(left: Float, top: Float, right: Float, bottom: Float): BooleanArray {
        val mask = BooleanArray(strokeCount)
        val hits = queryBounds(left, top, right, bottom)
        for (idx in hits) mask[idx] = true
        return mask
    }

    private fun cellCoord(v: Float): Int = floor(v * invCellSize).toInt()

    private fun packCell(cx: Int, cy: Int): Long =
        (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)

    companion object {
        private val EMPTY_INT_ARRAY = IntArray(0)
        private const val GLOBAL_BUCKET_KEY = Long.MIN_VALUE
    }
}

/**
 * Reconciliation plan for chunked RenderNode layers so erasing/editing an early stroke
 * only re-records the affected chunk(s) instead of shifting and invalidating every downstream chunk.
 */
sealed interface ChunkSyncOp {
    data class Reuse(val existingIndex: Int) : ChunkSyncOp
    data class Record(val startIndex: Int, val endIndex: Int) : ChunkSyncOp
}

object StrokeChunkReconciler {
    /**
     * Reconciles [existingChunks] against the updated [strokes] list by identity.
     *
     * Any existing chunk whose strokes still appear contiguously in order in [strokes]
     * is reused verbatim. Gaps between reused chunks (and newly appended tails) are split
     * into [ChunkSyncOp.Record] slices of at most [maxChunkSize] strokes.
     */
    fun plan(
        existingChunks: List<List<InkStroke>>,
        strokes: List<InkStroke>,
        maxChunkSize: Int
    ): List<ChunkSyncOp> {
        if (strokes.isEmpty()) return emptyList()
        val chunkLimit = maxChunkSize.coerceAtLeast(1)
        if (existingChunks.isEmpty()) {
            return recordRanges(0, strokes.size, chunkLimit)
        }

        // Map each stroke instance to its index in the new list.
        val posMap = IdentityHashMap<InkStroke, Int>(strokes.size)
        for (i in strokes.indices) {
            posMap[strokes[i]] = i
        }

        val ops = ArrayList<ChunkSyncOp>(existingChunks.size + 2)
        var cursor = 0
        for (existingIdx in existingChunks.indices) {
            val slice = existingChunks[existingIdx]
            if (slice.isEmpty()) continue
            val firstPos = posMap[slice[0]] ?: continue
            if (firstPos < cursor || firstPos + slice.size > strokes.size) continue
            var matches = true
            for (k in 1 until slice.size) {
                if (strokes[firstPos + k] !== slice[k]) {
                    matches = false
                    break
                }
            }
            if (!matches) continue

            // Fill any gap before this reusable chunk.
            if (firstPos > cursor) {
                ops.addAll(recordRanges(cursor, firstPos, chunkLimit))
            }
            ops.add(ChunkSyncOp.Reuse(existingIdx))
            cursor = firstPos + slice.size
        }
        if (cursor < strokes.size) {
            ops.addAll(recordRanges(cursor, strokes.size, chunkLimit))
        }
        return ops
    }

    private fun recordRanges(start: Int, end: Int, maxChunkSize: Int): List<ChunkSyncOp.Record> {
        if (start >= end) return emptyList()
        val out = ArrayList<ChunkSyncOp.Record>(((end - start - 1) / maxChunkSize) + 1)
        var pos = start
        while (pos < end) {
            val next = min(pos + maxChunkSize, end)
            out.add(ChunkSyncOp.Record(pos, next))
            pos = next
        }
        return out
    }
}

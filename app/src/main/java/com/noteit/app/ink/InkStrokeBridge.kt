package com.noteit.app.ink

import android.graphics.Path
import android.graphics.RectF
import android.util.Base64
import android.util.LruCache
import androidx.ink.brush.InputToolType
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.geometry.outlinesToPath
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.InkStroke
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import kotlin.math.abs

data class CachedNativeStroke(
    val stroke: Stroke,
    val bounds: RectF
) {
    @Volatile
    private var cachedOutlinePaths: List<Path>? = null

    fun getOrExtractOutlinePaths(): List<Path> {
        cachedOutlinePaths?.let { return it }
        return synchronized(this) {
            cachedOutlinePaths?.let { return it }
            InkStrokeBridge.extractOutlinePaths(stroke).also { cachedOutlinePaths = it }
        }
    }
}

/**
 * Bridges NoteIt's serializable vector [InkStroke] model with Jetpack Ink's native [Stroke],
 * [StrokeInputBatch], and [PartitionedMesh] objects.
 *
 * Uses a thread-safe LRU cache keyed by stroke identity & visual metadata so rendering and
 * off-thread hit-testing reuse the exact same native geometry and shared [androidx.ink.brush.Brush].
 */
object InkStrokeBridge {

    private val cacheLock = Any()
    private var maxCacheEntries = 1500
    private val strokeCache = LruCache<String, CachedNativeStroke>(maxCacheEntries)

    fun computeRecommendedCacheSize(memoryClassMb: Int): Int {
        return when {
            memoryClassMb >= 512 -> 10000
            memoryClassMb >= 256 -> 6000
            memoryClassMb >= 192 -> 3500
            else -> 2000
        }
    }

    fun configureCacheCapacity(maxEntries: Int) {
        val clamped = maxEntries.coerceIn(500, 30000)
        synchronized(cacheLock) {
            maxCacheEntries = clamped
            strokeCache.resize(clamped)
        }
    }

    internal fun brushSignature(
        toolType: ToolType,
        colorArgb: Long,
        strokeWidth: Float,
        opacity: Float,
        pressureSensitivity: Float,
        smoothing: Float
    ): Int {
        var h = toolType.ordinal
        h = 31 * h + colorArgb.hashCode()
        h = 31 * h + strokeWidth.toRawBits()
        h = 31 * h + opacity.toRawBits()
        h = 31 * h + pressureSensitivity.toRawBits()
        h = 31 * h + smoothing.toRawBits()
        return h
    }

    internal fun brushSignature(model: InkStroke): Int = brushSignature(
        toolType = model.toolType,
        colorArgb = model.colorArgb,
        strokeWidth = model.strokeWidth,
        opacity = model.opacity,
        pressureSensitivity = model.pressureSensitivity,
        smoothing = model.smoothing
    )

    fun trimCache(targetFraction: Float = 0.5f) {
        val clampedFraction = targetFraction.coerceIn(0f, 1f)
        synchronized(cacheLock) {
            val targetSize = (maxCacheEntries * clampedFraction).toInt().coerceAtLeast(0)
            strokeCache.trimToSize(targetSize)
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            strokeCache.evictAll()
        }
    }

    /**
     * Extracts filled 2D outline [Path]s from a native Jetpack Ink [Stroke] using public
     * `PartitionedMesh.outlinesToPath` so dry rendering avoids Android 14+ `Canvas.drawMesh`
     * bugs inside hardware [android.graphics.RenderNode]s.
     */
    fun extractOutlinePaths(stroke: Stroke): List<Path> {
        val shape = stroke.shape
        return extractOutlinePaths(
            renderGroupCount = shape.getRenderGroupCount(),
            outlineCountForGroup = { group -> shape.getOutlineCount(group) },
            extractGroupPath = { group -> shape.outlinesToPath(group) }
        )
    }

    internal fun extractOutlinePaths(
        renderGroupCount: Int,
        outlineCountForGroup: (Int) -> Int,
        extractGroupPath: (Int) -> Path?,
        isPathEmpty: (Path) -> Boolean = { it.isEmpty }
    ): List<Path> {
        if (renderGroupCount <= 0) return emptyList()
        val out = ArrayList<Path>(renderGroupCount)
        for (group in 0 until renderGroupCount) {
            val outlineCount = runCatching { outlineCountForGroup(group) }.getOrDefault(0)
            if (outlineCount <= 0) continue
            val path = runCatching { extractGroupPath(group) }.getOrNull() ?: continue
            if (!isPathEmpty(path)) {
                out.add(path)
            }
        }
        return if (out.isEmpty()) emptyList() else out
    }

    /**
     * Converts a finished native [Stroke] into a persisted vector [InkStroke] model and
     * pre-populates the native cache with the exact [Stroke] instance so the wet-to-dry handoff
     * draws immediately with zero rebuild cost.
     */
    fun toInkStrokeModel(
        id: String,
        stroke: Stroke,
        toolType: ToolType,
        colorArgb: Long,
        strokeWidth: Float,
        opacity: Float,
        pressureSensitivity: Float,
        smoothing: Float,
        isDarkPaper: Boolean,
        includeEncodedInputs: Boolean = false,
        includeEncodedMesh: Boolean = false,
        overridePoints: List<StrokePoint>? = null,
        baseTimestampMs: Long = System.currentTimeMillis()
    ): InkStroke {
        val bounds = computeBounds(stroke, overridePoints ?: emptyList())
        val sig = brushSignature(toolType, colorArgb, strokeWidth, opacity, pressureSensitivity, smoothing)
        val points: List<StrokePoint> = overridePoints ?: NativeStrokeInputPoints(
            inputs = stroke.inputs,
            baseTimestampMs = baseTimestampMs,
            boundsLeft = bounds.left,
            boundsTop = bounds.top,
            boundsRight = bounds.right,
            boundsBottom = bounds.bottom,
            ownedStroke = stroke,
            brushSignature = sig
        )
        val encodedInputs = if (includeEncodedInputs) {
            runCatching {
                Base64.encodeToString(stroke.inputs.encode(), Base64.NO_WRAP)
            }.getOrNull()
        } else {
            null
        }
        val encodedMesh = if (includeEncodedMesh) {
            runCatching {
                Base64.encodeToString(stroke.shape.encode(), Base64.NO_WRAP)
            }.getOrNull()
        } else {
            null
        }

        val model = InkStroke(
            id = id,
            toolType = toolType,
            colorArgb = colorArgb,
            strokeWidth = strokeWidth,
            opacity = opacity,
            pressureSensitivity = pressureSensitivity,
            smoothing = smoothing,
            points = points,
            inkInputBatchBase64 = encodedInputs,
            inkMeshBase64 = encodedMesh
        )
        synchronized(cacheLock) {
            strokeCache.put(cacheKey(model, isDarkPaper), CachedNativeStroke(stroke, bounds))
        }
        return model
    }

    /**
     * Non-blocking cache-only lookup for a pre-built native [Stroke]. Returns `null` on a cache
     * miss without running native C++ tessellation on the calling thread.
     */
    fun getCachedNativeStroke(model: InkStroke, isDarkPaper: Boolean = false): CachedNativeStroke? {
        if (!InkRuntime.isAvailable) return null
        val key = cacheKey(model, isDarkPaper)
        synchronized(cacheLock) {
            strokeCache.get(key)?.let { return it }
        }
        val nativePts = model.points as? NativeStrokeInputPoints
        val owned = nativePts?.ownedStroke
        if (nativePts != null && owned != null &&
            model.inkMeshBase64 == null &&
            nativePts.brushSignature == brushSignature(model)
        ) {
            val cached = CachedNativeStroke(
                owned,
                RectF(nativePts.boundsLeft, nativePts.boundsTop, nativePts.boundsRight, nativePts.boundsBottom)
            )
            synchronized(cacheLock) {
                strokeCache.put(key, cached)
            }
            return cached
        }
        return null
    }

    /**
     * Retrieves or builds the native [Stroke] and its bounding box for rendering or geometry queries.
     * Returns `null` if native Ink libraries are unavailable or construction fails.
     */
    fun getOrCreateNativeStroke(model: InkStroke, isDarkPaper: Boolean = false): CachedNativeStroke? {
        if (!InkRuntime.isAvailable) return null
        getCachedNativeStroke(model, isDarkPaper)?.let { return it }
        val key = cacheKey(model, isDarkPaper)

        val built = runCatching {
            val brush = InkBrushFactory.createBrush(
                toolType = model.toolType,
                colorArgb = model.colorArgb,
                strokeWidth = model.strokeWidth,
                opacity = model.opacity,
                pressureSensitivity = model.pressureSensitivity,
                smoothing = model.smoothing
            )
            val inputs = decodeInputBatch(model.inkInputBatchBase64)
                ?: buildInputBatchFromPoints(model.points)
                ?: return null
            val mesh = decodeMesh(model.inkMeshBase64)
            val nativeStroke = if (mesh != null && mesh.getRenderGroupCount() == brush.family.coats.size) {
                Stroke(brush, inputs, mesh)
            } else {
                Stroke(brush, inputs)
            }
            CachedNativeStroke(nativeStroke, computeBounds(nativeStroke, model.points))
        }.getOrNull() ?: return null

        synchronized(cacheLock) {
            strokeCache.put(key, built)
        }
        return built
    }

    private fun cacheKey(model: InkStroke, isDarkPaper: Boolean): String {
        val pts = model.points
        return buildString(112) {
            append(model.id).append('|')
            append(model.toolType.name).append('|')
            append(model.colorArgb).append('|')
            append(model.strokeWidth).append('|')
            append(model.opacity).append('|')
            append(model.pressureSensitivity).append('|')
            append(model.smoothing).append('|')
            append(pts.size).append('|')
            if (pts is CompactStrokePointList) {
                if (pts.isNotEmpty()) {
                    append(pts.getX(0)).append(',').append(pts.getY(0))
                    append('|')
                    val lastIdx = pts.size - 1
                    append(pts.getX(lastIdx)).append(',').append(pts.getY(lastIdx))
                } else {
                    append('|')
                }
            } else {
                val first = pts.firstOrNull()
                val last = pts.lastOrNull()
                if (first != null) append(first.x).append(',').append(first.y)
                append('|')
                if (last != null) append(last.x).append(',').append(last.y)
            }
            append('|')
            append(model.inkInputBatchBase64?.hashCode() ?: 0).append('|')
            append(model.inkMeshBase64?.hashCode() ?: 0).append('|')
            append(if (isDarkPaper) '1' else '0')
        }
    }

    private fun extractPoints(inputs: StrokeInputBatch, baseTimestampMs: Long): List<StrokePoint> {
        val count = inputs.size
        if (count == 0) return emptyList()
        val scratch = StrokeInput()
        val out = ArrayList<StrokePoint>(count)
        for (i in 0 until count) {
            inputs.populate(i, scratch)
            val pressure = if (scratch.hasPressure) {
                InkBrushFactory.normalizePressure(scratch.pressure)
            } else {
                0.5f
            }
            val tilt = if (scratch.hasTilt) {
                InkBrushFactory.normalizeTiltRadians(scratch.tiltRadians)
            } else {
                0f
            }
            val orientation = if (scratch.hasOrientation) {
                scratch.orientationRadians.takeIf { it.isFinite() } ?: 0f
            } else {
                0f
            }
            out.add(
                StrokePoint(
                    x = scratch.x,
                    y = scratch.y,
                    pressure = pressure,
                    timestampMs = baseTimestampMs + scratch.elapsedTimeMillis,
                    tilt = tilt,
                    orientation = orientation
                )
            )
        }
        return out
    }

    private fun decodeInputBatch(base64: String?): StrokeInputBatch? {
        if (base64.isNullOrBlank()) return null
        return runCatching {
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            StrokeInputBatch.decode(bytes).takeIf { !it.isEmpty() }
        }.getOrNull()
    }

    private fun decodeMesh(base64: String?): PartitionedMesh? {
        if (base64.isNullOrBlank()) return null
        return runCatching {
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            PartitionedMesh.decode(bytes)
        }.getOrNull()
    }

    /**
     * Filters corrupted/non-finite points and evenly caps gigantic point counts so native
     * Jetpack Ink tessellation never freezes or OOMs.
     */
    fun sanitizePointsForNative(points: List<StrokePoint>): List<StrokePoint> {
        val filtered = points.filter {
            it.x.isFinite() && it.y.isFinite() &&
                abs(it.x) <= 100_000f && abs(it.y) <= 100_000f
        }
        if (filtered.size <= 3000) return filtered
        val targetCount = 2500
        val out = ArrayList<StrokePoint>(targetCount)
        val lastIdx = filtered.lastIndex
        for (i in 0 until targetCount - 1) {
            val idx = ((i.toLong() * lastIdx) / (targetCount - 1)).toInt()
            out.add(filtered[idx])
        }
        out.add(filtered.last())
        return out
    }

    /**
     * Converts legacy [StrokePoint] lists into a valid Jetpack Ink [MutableStrokeInputBatch],
     * enforcing monotonic clamped elapsed timestamps, duplicate rejection, and normalized sensor ranges.
     */
    fun buildInputBatchFromPoints(points: List<StrokePoint>): StrokeInputBatch? {
        if (points is NativeStrokeInputPoints && !points.inputs.isEmpty()) {
            return points.inputs
        }
        if (points is CompactStrokePointList) {
            return buildInputBatchFromCompact(points)
        }
        val safePoints = sanitizePointsForNative(points)
        if (safePoints.isEmpty()) return null
        val batch = MutableStrokeInputBatch()
        var prevRawTs = safePoints.first().timestampMs
        var elapsed = 0L
        var prevElapsed = -1L
        var prevX = Float.NaN
        var prevY = Float.NaN

        val hasTilt = safePoints.any { it.tilt != 0f }
        val hasOrientation = safePoints.any { it.orientation != 0f }

        for (i in safePoints.indices) {
            val p = safePoints[i]
            if (i > 0) {
                val stepMs = (p.timestampMs - prevRawTs).coerceIn(0L, 40L)
                elapsed += stepMs
                prevRawTs = p.timestampMs
            }

            // Jetpack Ink rejects identical consecutive (x, y, elapsedTimeMillis) inputs.
            if (prevElapsed >= 0L && elapsed == prevElapsed &&
                abs(p.x - prevX) < 0.001f && abs(p.y - prevY) < 0.001f
            ) {
                continue
            }

            val pressure = InkBrushFactory.normalizePressure(p.pressure)
            val tilt = if (hasTilt) InkBrushFactory.normalizeTiltRadians(p.tilt) else StrokeInput.NO_TILT
            val orientation = if (hasOrientation) {
                (p.orientation.takeIf { it.isFinite() } ?: 0f).mod((Math.PI * 2.0).toFloat())
            } else {
                StrokeInput.NO_ORIENTATION
            }

            val added = runCatching {
                batch.add(
                    type = InputToolType.STYLUS,
                    x = p.x,
                    y = p.y,
                    elapsedTimeMillis = elapsed,
                    pressure = pressure,
                    tiltRadians = tilt,
                    orientationRadians = orientation
                )
            }.isSuccess
            if (added) {
                prevElapsed = elapsed
                prevX = p.x
                prevY = p.y
            }
        }
        return if (batch.isEmpty()) null else batch.toImmutable()
    }

    private fun buildInputBatchFromCompact(points: CompactStrokePointList): StrokeInputBatch? {
        val count = points.size
        if (count == 0) return null
        val validIndices = IntArray(count)
        var validCount = 0
        var hasTilt = false
        var hasOrientation = false
        for (i in 0 until count) {
            val x = points.getX(i)
            val y = points.getY(i)
            if (x.isFinite() && y.isFinite() && abs(x) <= 100_000f && abs(y) <= 100_000f) {
                validIndices[validCount++] = i
                if (!hasTilt && points.getTilt(i) != 0f) hasTilt = true
                if (!hasOrientation && points.getOrientation(i) != 0f) hasOrientation = true
            }
        }
        if (validCount == 0) return null

        val targetCount = if (validCount > 3000) 2500 else validCount
        val lastPos = validCount - 1
        val batch = MutableStrokeInputBatch()
        var prevRawTs = 0L
        var elapsed = 0L
        var prevElapsed = -1L
        var prevX = Float.NaN
        var prevY = Float.NaN

        for (step in 0 until targetCount) {
            val idx = if (validCount > 3000) {
                if (step == targetCount - 1) validIndices[lastPos]
                else validIndices[((step.toLong() * lastPos) / (targetCount - 1)).toInt()]
            } else {
                validIndices[step]
            }
            val x = points.getX(idx)
            val y = points.getY(idx)
            val ts = points.getTimestampMs(idx)
            if (step == 0) {
                prevRawTs = ts
            } else {
                val stepMs = (ts - prevRawTs).coerceIn(0L, 40L)
                elapsed += stepMs
                prevRawTs = ts
            }
            if (prevElapsed >= 0L && elapsed == prevElapsed &&
                abs(x - prevX) < 0.001f && abs(y - prevY) < 0.001f
            ) {
                continue
            }
            val pressure = InkBrushFactory.normalizePressure(points.getPressure(idx))
            val tilt = if (hasTilt) InkBrushFactory.normalizeTiltRadians(points.getTilt(idx)) else StrokeInput.NO_TILT
            val orientation = if (hasOrientation) {
                (points.getOrientation(idx).takeIf { it.isFinite() } ?: 0f).mod((Math.PI * 2.0).toFloat())
            } else {
                StrokeInput.NO_ORIENTATION
            }
            val added = runCatching {
                batch.add(
                    type = InputToolType.STYLUS,
                    x = x,
                    y = y,
                    elapsedTimeMillis = elapsed,
                    pressure = pressure,
                    tiltRadians = tilt,
                    orientationRadians = orientation
                )
            }.isSuccess
            if (added) {
                prevElapsed = elapsed
                prevX = x
                prevY = y
            }
        }
        return if (batch.isEmpty()) null else batch.toImmutable()
    }

    private fun computeBounds(stroke: Stroke, fallbackPoints: List<StrokePoint>): RectF {
        val box = stroke.shape.computeBoundingBox()
        if (box != null) {
            return RectF(box.xMin, box.yMin, box.xMax, box.yMax)
        }
        if (fallbackPoints.isEmpty()) return RectF()
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in fallbackPoints) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        val pad = stroke.brush.size
        return RectF(minX - pad, minY - pad, maxX + pad, maxY + pad)
    }
}

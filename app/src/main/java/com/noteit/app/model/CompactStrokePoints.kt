package com.noteit.app.model

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Compact, immutable, thread-safe [List]<[StrokePoint]> backed by either off-heap direct memory
 * ([PackedStrokePoints]) or native C++ `androidx.ink.strokes.StrokeInputBatch` memory
 * (`NativeStrokeInputPoints`). Avoids allocating thousands of JVM [StrokePoint] objects on the ART heap.
 */
interface CompactStrokePointList : List<StrokePoint> {
    fun getX(index: Int): Float
    fun getY(index: Int): Float
    fun getPressure(index: Int): Float
    fun getTimestampMs(index: Int): Long
    fun getTilt(index: Int): Float
    fun getOrientation(index: Int): Float
    fun hasBounds(): Boolean
    val boundsLeft: Float
    val boundsTop: Float
    val boundsRight: Float
    val boundsBottom: Float

    /**
     * Copies `size * 28` big-endian `NIB1` bytes (`x, y, pressure, timestampMs, tilt, orientation`)
     * directly into [dest] starting at [destOffset]. Returns `true` on success.
     */
    fun copyRawNib1Bytes(dest: ByteArray, destOffset: Int = 0): Boolean
}

/**
 * Immutable off-heap direct [ByteBuffer]-backed point list matching the exact 28-byte `NIB1` layout:
 * - `0..3`: `x` (Float, BE)
 * - `4..7`: `y` (Float, BE)
 * - `8..11`: `pressure` (Float, BE)
 * - `12..19`: `timestampMs` (Long, BE)
 * - `20..23`: `tilt` (Float, BE)
 * - `24..27`: `orientation` (Float, BE)
 *
 * All reads use absolute indexed access so concurrent threads can share instances safely.
 */
class PackedStrokePoints internal constructor(
    private val buffer: ByteBuffer,
    private val byteOffset: Int,
    override val size: Int,
    override val boundsLeft: Float,
    override val boundsTop: Float,
    override val boundsRight: Float,
    override val boundsBottom: Float
) : AbstractList<StrokePoint>(), CompactStrokePointList {

    override fun hasBounds(): Boolean = size > 0 && boundsLeft <= boundsRight && boundsTop <= boundsBottom

    override fun getX(index: Int): Float {
        checkIndex(index)
        return buffer.getFloat(byteOffset + index * POINT_BYTES)
    }

    override fun getY(index: Int): Float {
        checkIndex(index)
        return buffer.getFloat(byteOffset + index * POINT_BYTES + 4)
    }

    override fun getPressure(index: Int): Float {
        checkIndex(index)
        return buffer.getFloat(byteOffset + index * POINT_BYTES + 8)
    }

    override fun getTimestampMs(index: Int): Long {
        checkIndex(index)
        return buffer.getLong(byteOffset + index * POINT_BYTES + 12)
    }

    override fun getTilt(index: Int): Float {
        checkIndex(index)
        return buffer.getFloat(byteOffset + index * POINT_BYTES + 20)
    }

    override fun getOrientation(index: Int): Float {
        checkIndex(index)
        return buffer.getFloat(byteOffset + index * POINT_BYTES + 24)
    }

    override fun get(index: Int): StrokePoint {
        checkIndex(index)
        val base = byteOffset + index * POINT_BYTES
        return StrokePoint(
            x = buffer.getFloat(base),
            y = buffer.getFloat(base + 4),
            pressure = buffer.getFloat(base + 8),
            timestampMs = buffer.getLong(base + 12),
            tilt = buffer.getFloat(base + 20),
            orientation = buffer.getFloat(base + 24)
        )
    }

    override fun copyRawNib1Bytes(dest: ByteArray, destOffset: Int): Boolean {
        val byteLen = size * POINT_BYTES
        if (byteLen == 0) return true
        if (destOffset < 0 || destOffset + byteLen > dest.size) return false
        val dup = buffer.duplicate()
        dup.position(byteOffset)
        dup.get(dest, destOffset, byteLen)
        return true
    }

    private fun checkIndex(index: Int) {
        if (index < 0 || index >= size) {
            throw IndexOutOfBoundsException("Index $index out of bounds for size $size")
        }
    }

    companion object {
        const val POINT_BYTES: Int = 28

        fun fromList(points: List<StrokePoint>): PackedStrokePoints {
            if (points is PackedStrokePoints) return points
            val count = points.size
            if (count == 0) {
                return PackedStrokePoints(
                    buffer = ByteBuffer.allocateDirect(0).order(ByteOrder.BIG_ENDIAN),
                    byteOffset = 0,
                    size = 0,
                    boundsLeft = 0f,
                    boundsTop = 0f,
                    boundsRight = -1f,
                    boundsBottom = -1f
                )
            }
            val byteLen = count * POINT_BYTES
            val direct = ByteBuffer.allocateDirect(byteLen).order(ByteOrder.BIG_ENDIAN)
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (i in 0 until count) {
                val p = points[i]
                direct.putFloat(p.x)
                direct.putFloat(p.y)
                direct.putFloat(p.pressure)
                direct.putLong(p.timestampMs)
                direct.putFloat(p.tilt)
                direct.putFloat(p.orientation)
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
            return PackedStrokePoints(direct, 0, count, minX, minY, maxX, maxY)
        }
    }
}

/**
 * Slab allocator packing multiple strokes of a single decoded page into shared direct [ByteBuffer]
 * chunks to minimize native allocation count and fragmentation.
 */
class NativePointSlabBuilder(private val chunkBytes: Int = 64 * 1024) {
    private var currentSlab: ByteBuffer? = null
    private var cursor: Int = 0

    fun allocateAndWrap(rawBytes: ByteArray, pointCount: Int): PackedStrokePoints {
        if (pointCount <= 0) {
            return PackedStrokePoints(
                buffer = ByteBuffer.allocateDirect(0).order(ByteOrder.BIG_ENDIAN),
                byteOffset = 0,
                size = 0,
                boundsLeft = 0f,
                boundsTop = 0f,
                boundsRight = -1f,
                boundsBottom = -1f
            )
        }
        val byteLen = pointCount * PackedStrokePoints.POINT_BYTES
        require(byteLen <= rawBytes.size) { "rawBytes too small: need $byteLen, have ${rawBytes.size}" }

        var slab = currentSlab
        if (slab == null || slab.capacity() - cursor < byteLen) {
            val allocSize = maxOf(chunkBytes, byteLen)
            slab = ByteBuffer.allocateDirect(allocSize).order(ByteOrder.BIG_ENDIAN)
            currentSlab = slab
            cursor = 0
        }

        val startOffset = cursor
        val writeView = slab.duplicate()
        writeView.position(startOffset)
        writeView.put(rawBytes, 0, byteLen)
        cursor += byteLen

        val reader = ByteBuffer.wrap(rawBytes, 0, byteLen).order(ByteOrder.BIG_ENDIAN)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var base = 0
        for (i in 0 until pointCount) {
            val x = reader.getFloat(base)
            val y = reader.getFloat(base + 4)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            base += PackedStrokePoints.POINT_BYTES
        }

        return PackedStrokePoints(
            buffer = slab,
            byteOffset = startOffset,
            size = pointCount,
            boundsLeft = minX,
            boundsTop = minY,
            boundsRight = maxX,
            boundsBottom = maxY
        )
    }
}

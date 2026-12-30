package com.noteit.app.ink

import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.PackedStrokePoints
import com.noteit.app.model.StrokePoint
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Zero-copy, thread-safe [List]<[StrokePoint]> view directly over Jetpack Ink's native C++
 * [StrokeInputBatch] memory. Keeps the freshly finished [Stroke] alive so wet-to-dry handoff and
 * post-LRU-eviction cache re-promotion incur zero tessellation cost and zero ART `StrokePoint`
 * allocations on pen-up.
 */
class NativeStrokeInputPoints(
    val inputs: StrokeInputBatch,
    val baseTimestampMs: Long,
    override val boundsLeft: Float,
    override val boundsTop: Float,
    override val boundsRight: Float,
    override val boundsBottom: Float,
    ownedStroke: Stroke? = null,
    internal val brushSignature: Int = 0
) : AbstractList<StrokePoint>(), CompactStrokePointList {
    // Weak reference lets the native LRU cache and GC reclaim C++ PartitionedMesh memory.
    private val ownedStrokeRef: WeakReference<Stroke>? = ownedStroke?.let { WeakReference(it) }
    internal val ownedStroke: Stroke? get() = ownedStrokeRef?.get()

    override val size: Int get() = inputs.size

    override fun hasBounds(): Boolean = size > 0 && boundsLeft <= boundsRight && boundsTop <= boundsBottom

    override fun getX(index: Int): Float {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return scratch.x
    }

    override fun getY(index: Int): Float {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return scratch.y
    }

    override fun getPressure(index: Int): Float {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return if (scratch.hasPressure) {
            InkBrushFactory.normalizePressure(scratch.pressure)
        } else {
            0.5f
        }
    }

    override fun getTimestampMs(index: Int): Long {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return baseTimestampMs + scratch.elapsedTimeMillis
    }

    override fun getTilt(index: Int): Float {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return if (scratch.hasTilt) {
            InkBrushFactory.normalizeTiltRadians(scratch.tiltRadians)
        } else {
            0f
        }
    }

    override fun getOrientation(index: Int): Float {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
        return if (scratch.hasOrientation) {
            scratch.orientationRadians.takeIf { it.isFinite() } ?: 0f
        } else {
            0f
        }
    }

    override fun get(index: Int): StrokePoint {
        checkIndex(index)
        val scratch = StrokeInput()
        inputs.populate(index, scratch)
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
        return StrokePoint(
            x = scratch.x,
            y = scratch.y,
            pressure = pressure,
            timestampMs = baseTimestampMs + scratch.elapsedTimeMillis,
            tilt = tilt,
            orientation = orientation
        )
    }

    override fun copyRawNib1Bytes(dest: ByteArray, destOffset: Int): Boolean {
        val count = inputs.size
        val byteLen = count * PackedStrokePoints.POINT_BYTES
        if (byteLen == 0) return true
        if (destOffset < 0 || destOffset + byteLen > dest.size) return false
        val bb = ByteBuffer.wrap(dest, destOffset, byteLen).order(ByteOrder.BIG_ENDIAN)
        val scratch = StrokeInput()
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
            bb.putFloat(scratch.x)
            bb.putFloat(scratch.y)
            bb.putFloat(pressure)
            bb.putLong(baseTimestampMs + scratch.elapsedTimeMillis)
            bb.putFloat(tilt)
            bb.putFloat(orientation)
        }
        return true
    }

    private fun checkIndex(index: Int) {
        if (index < 0 || index >= inputs.size) {
            throw IndexOutOfBoundsException("Index $index out of bounds for size ${inputs.size}")
        }
    }
}

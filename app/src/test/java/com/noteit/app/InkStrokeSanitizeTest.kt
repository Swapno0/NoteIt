package com.noteit.app

import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.model.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InkStrokeSanitizeTest {

    @Test
    fun filtersNonFiniteAndExtremeCoordinates() {
        val raw = listOf(
            StrokePoint(10f, 20f, 0.5f, 0L),
            StrokePoint(Float.NaN, 20f, 0.5f, 5L),
            StrokePoint(10f, Float.POSITIVE_INFINITY, 0.5f, 10L),
            StrokePoint(250_000f, 20f, 0.5f, 15L),
            StrokePoint(50f, 60f, 0.7f, 20L)
        )
        val cleaned = InkStrokeBridge.sanitizePointsForNative(raw)
        assertEquals(2, cleaned.size)
        assertEquals(10f, cleaned.first().x, 0.001f)
        assertEquals(50f, cleaned.last().x, 0.001f)
    }

    @Test
    fun downsamplesHugePointCountAndPreservesEndpoints() {
        val raw = (0 until 5000).map { i ->
            StrokePoint(x = i.toFloat(), y = i * 0.5f, pressure = 0.5f, timestampMs = i * 2L)
        }
        val cleaned = InkStrokeBridge.sanitizePointsForNative(raw)
        assertTrue("Expected <= 2500 points, got ${cleaned.size}", cleaned.size <= 2500)
        assertEquals(raw.first().x, cleaned.first().x, 0.001f)
        assertEquals(raw.last().x, cleaned.last().x, 0.001f)
    }
}

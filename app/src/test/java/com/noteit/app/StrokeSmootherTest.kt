package com.noteit.app

import com.noteit.app.ink.StrokeSmoother
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeSmootherTest {

    @Test
    fun singlePointRibbonProducesValidDot() {
        val pts = listOf(StrokePoint(100f, 150f, 0.7f, 1000L))
        val ribbon = StrokeSmoother.buildRibbonPolygon(pts, 6f, ToolType.FOUNTAIN, 0.8f)
        assertEquals(1, ribbon.left.size)
        assertEquals(1, ribbon.right.size)
        assertTrue(ribbon.startCapRadius > 0f)
        assertEquals(100f, ribbon.startCapCenter.x, 0.001f)
        assertEquals(150f, ribbon.startCapCenter.y, 0.001f)
    }

    @Test
    fun smoothPointsPreservesEndpointsAndReducesJitter() {
        val raw = listOf(
            StrokePoint(0f, 0f, 0.5f, 0L),
            StrokePoint(10f, 20f, 0.5f, 10L),
            StrokePoint(20f, -15f, 0.5f, 20L),
            StrokePoint(30f, 18f, 0.5f, 30L),
            StrokePoint(40f, 0f, 0.5f, 40L)
        )
        val smoothed = StrokeSmoother.smoothPoints(raw, smoothing = 0.75f)
        assertEquals(raw.size, smoothed.size)
        assertEquals(raw.first().x, smoothed.first().x, 0.001f)
        assertEquals(raw.first().y, smoothed.first().y, 0.001f)
        assertEquals(raw.last().x, smoothed.last().x, 0.001f)
        assertEquals(raw.last().y, smoothed.last().y, 0.001f)
        // Peak jitter at index 1 should move closer to baseline
        assertTrue(kotlin.math.abs(smoothed[1].y) < kotlin.math.abs(raw[1].y))
    }

    @Test
    fun fountainPenVariesWidthWithPressureAndVelocity() {
        val lightFast = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f,
            toolType = ToolType.FOUNTAIN,
            pressure = 0.15f,
            velocityPxPerMs = 1.8f,
            pressureSensitivity = 0.85f
        )
        val heavySlow = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f,
            toolType = ToolType.FOUNTAIN,
            pressure = 0.95f,
            velocityPxPerMs = 0.1f,
            pressureSensitivity = 0.85f
        )
        assertTrue("Expected heavy/slow radius ($heavySlow) > light/fast ($lightFast)", heavySlow > lightFast * 1.8f)
    }

    @Test
    fun catmullRomInterpolatesIntermediatePoints() {
        val raw = listOf(
            StrokePoint(0f, 0f, 0.5f, 0L),
            StrokePoint(40f, 20f, 0.6f, 20L),
            StrokePoint(80f, 0f, 0.7f, 40L)
        )
        val dense = StrokeSmoother.interpolateCatmullRom(raw, maxSegmentLength = 10f)
        assertTrue(dense.size > raw.size)
        assertEquals(0f, dense.first().x, 0.01f)
        assertEquals(80f, dense.last().x, 0.01f)
    }

    @Test
    fun fountainNibDiffersFromBallpointByStrokeAngle() {
        // Vertical downstroke vs 38-degree diagonal cross-stroke along the nib axis
        val fountainDown = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f, toolType = ToolType.FOUNTAIN, pressure = 0.7f,
            velocityPxPerMs = 0.3f, pressureSensitivity = 0.8f, dx = 0f, dy = 10f
        )
        val fountainEdge = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f, toolType = ToolType.FOUNTAIN, pressure = 0.7f,
            velocityPxPerMs = 0.3f, pressureSensitivity = 0.8f, dx = 10f, dy = 7.8f
        )
        val ballDown = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f, toolType = ToolType.BALLPOINT, pressure = 0.7f,
            velocityPxPerMs = 0.3f, pressureSensitivity = 0.8f, dx = 0f, dy = 10f
        )
        val ballEdge = StrokeSmoother.computeSegmentRadius(
            baseWidth = 6f, toolType = ToolType.BALLPOINT, pressure = 0.7f,
            velocityPxPerMs = 0.3f, pressureSensitivity = 0.8f, dx = 10f, dy = 7.8f
        )

        assertTrue("Fountain downstroke ($fountainDown) should be much thicker than edge ($fountainEdge)", fountainDown > fountainEdge * 1.4f)
        assertEquals("Ballpoint should stay uniform regardless of stroke angle", ballDown, ballEdge, 0.01f)
    }

    @Test
    fun filterNearDuplicatesDropsMicroJitterAndPreservesEndpoints() {
        val raw = listOf(
            StrokePoint(10f, 10f, 0.5f, 0L),
            StrokePoint(10.1f, 10.1f, 0.5f, 4L),
            StrokePoint(10.2f, 10.0f, 0.5f, 8L),
            StrokePoint(15f, 12f, 0.6f, 16L),
            StrokePoint(15.05f, 12.1f, 0.6f, 20L),
            StrokePoint(25f, 20f, 0.7f, 32L)
        )
        val filtered = StrokeSmoother.filterNearDuplicates(raw, minDistance = 0.45f)
        assertEquals(3, filtered.size)
        assertEquals(10f, filtered.first().x, 0.001f)
        assertEquals(25f, filtered.last().x, 0.001f)
    }

    @Test
    fun ribbonPolygonSmoothsSingleSamplePressureSpike() {
        val pts = listOf(
            StrokePoint(0f, 0f, 0.4f, 0L),
            StrokePoint(10f, 0f, 0.4f, 10L),
            StrokePoint(20f, 0f, 1.0f, 20L), // sudden glitch spike
            StrokePoint(30f, 0f, 0.4f, 30L),
            StrokePoint(40f, 0f, 0.4f, 40L)
        )
        val unspiked = pts.map { it.copy(pressure = 0.4f) }
        val rSpike = StrokeSmoother.buildRibbonPolygon(pts, 8f, ToolType.FOUNTAIN, 0.85f)
        val rBase = StrokeSmoother.buildRibbonPolygon(unspiked, 8f, ToolType.FOUNTAIN, 0.85f)

        val spikeHalfW = kotlin.math.hypot(rSpike.left[2].x - rSpike.right[2].x, rSpike.left[2].y - rSpike.right[2].y) * 0.5f
        val baseHalfW = kotlin.math.hypot(rBase.left[2].x - rBase.right[2].x, rBase.left[2].y - rBase.right[2].y) * 0.5f
        // After 2-pass smoothing, the spike should be significantly damped rather than jumping straight to full 1.0 pressure
        assertTrue("Expected smoothed spike ($spikeHalfW) to stay well under 2x baseline ($baseHalfW)", spikeHalfW < baseHalfW * 1.65f)
    }
}

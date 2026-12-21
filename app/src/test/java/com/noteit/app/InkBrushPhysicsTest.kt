package com.noteit.app

import com.noteit.app.ink.InkBrushFactory
import com.noteit.app.ink.InkBrushTuning
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.SelectionSet
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class InkBrushPhysicsTest {

    @Test
    fun normalizePressureClampsAndGuardsNonFinite() {
        assertEquals(0.5f, InkBrushFactory.normalizePressure(Float.NaN), 0.0001f)
        assertEquals(0.5f, InkBrushFactory.normalizePressure(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.5f, InkBrushFactory.normalizePressure(Float.NEGATIVE_INFINITY), 0.0001f)
        assertEquals(0f, InkBrushFactory.normalizePressure(-0.4f), 0.0001f)
        assertEquals(0f, InkBrushFactory.normalizePressure(0f), 0.0001f)
        assertEquals(0.62f, InkBrushFactory.normalizePressure(0.62f), 0.0001f)
        assertEquals(1f, InkBrushFactory.normalizePressure(1.75f), 0.0001f)
    }

    @Test
    fun normalizeTiltAndOrientationStayInInkRanges() {
        val halfPi = (PI / 2.0).toFloat()
        val twoPi = (PI * 2.0).toFloat()

        assertEquals(0f, InkBrushFactory.normalizeTiltRadians(Float.NaN), 0.0001f)
        assertEquals(0f, InkBrushFactory.normalizeTiltRadians(-0.5f), 0.0001f)
        assertEquals(0.75f, InkBrushFactory.normalizeTiltRadians(0.75f), 0.0001f)
        assertEquals(halfPi, InkBrushFactory.normalizeTiltRadians(3.0f), 0.0001f)

        val oriNeg = InkBrushFactory.normalizeAxisOrientationToRadians(-PI.toFloat())
        val oriZero = InkBrushFactory.normalizeAxisOrientationToRadians(0f)
        val oriPos = InkBrushFactory.normalizeAxisOrientationToRadians(PI.toFloat())
        assertTrue(oriNeg in 0f..<twoPi)
        assertTrue(oriZero in 0f..<twoPi)
        assertTrue(oriPos in 0f..<twoPi)
        assertEquals(0f, InkBrushFactory.normalizeAxisOrientationToRadians(Float.NaN), 0.0001f)
    }

    @Test
    fun slidingWindowMapsDefaultSmoothingNear15Ms() {
        val defaultWindow = InkBrushFactory.computeSlidingWindowMs(0.42f)
        assertEquals(15L, defaultWindow)
        assertEquals(InkBrushTuning.SMOOTHING_MIN_WINDOW_MS, InkBrushFactory.computeSlidingWindowMs(0f))
        assertEquals(InkBrushTuning.SMOOTHING_MAX_WINDOW_MS, InkBrushFactory.computeSlidingWindowMs(0.9f))
        assertEquals(InkBrushTuning.SMOOTHING_MAX_WINDOW_MS, InkBrushFactory.computeSlidingWindowMs(2.0f))
    }

    @Test
    fun serializerRoundTripsExtendedInkMetadataAndDecodesLegacyJson() {
        val original = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "ink-1",
                    toolType = ToolType.PENCIL,
                    colorArgb = 0xFF1E293B,
                    strokeWidth = 5f,
                    opacity = 0.9f,
                    pressureSensitivity = 0.72f,
                    smoothing = 0.42f,
                    points = listOf(
                        StrokePoint(10f, 20f, 0.3f, 1000L, tilt = 0.4f, orientation = 1.2f),
                        StrokePoint(40f, 60f, 0.7f, 1016L, tilt = 0.5f, orientation = 1.3f)
                    ),
                    inkInputBatchBase64 = "ZmFrZUJhdGNo",
                    inkMeshBase64 = "ZmFrZU1lc2g="
                )
            )
        )
        val encoded = PageContentSerializer.encode(original)
        val decoded = PageContentSerializer.decode(encoded)
        assertEquals(original, decoded)

        val legacyJson = """
            {"strokes":[{"id":"legacy","toolType":"FOUNTAIN","colorArgb":4280166715,"strokeWidth":4.5,"opacity":1.0,"pressureSensitivity":0.7,"smoothing":0.4,"points":[{"x":1.0,"y":2.0,"pressure":0.5,"timestampMs":10}]}]}
        """.trimIndent()
        val legacyDecoded = PageContentSerializer.decode(legacyJson)
        assertEquals(1, legacyDecoded.strokes.size)
        assertNull(legacyDecoded.strokes[0].inkInputBatchBase64)
        assertNull(legacyDecoded.strokes[0].inkMeshBase64)
        assertEquals(0f, legacyDecoded.strokes[0].points[0].tilt, 0.0001f)
        assertEquals(0f, legacyDecoded.strokes[0].points[0].orientation, 0.0001f)
    }

    @Test
    fun transformSelectionClearsCachedInkBlobsOnlyWhenGeometryChanges() {
        val stroke = InkStroke(
            id = "s1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(10f, 20f), StrokePoint(30f, 40f)),
            inkInputBatchBase64 = "YmF0Y2g=",
            inkMeshBase64 = "bWVzaA=="
        )
        val content = PageContent(strokes = listOf(stroke))
        val sel = SelectionSet(strokeIds = setOf("s1"))

        val recoloredOnly = LassoGeometry.transformSelection(content, sel, recolorArgb = 0xFFDC2626)
        assertEquals("YmF0Y2g=", recoloredOnly.strokes[0].inkInputBatchBase64)
        assertEquals("bWVzaA==", recoloredOnly.strokes[0].inkMeshBase64)

        val moved = LassoGeometry.transformSelection(content, sel, dx = 12f, dy = -4f)
        assertNull(moved.strokes[0].inkInputBatchBase64)
        assertNull(moved.strokes[0].inkMeshBase64)

        val (duped, _) = LassoGeometry.duplicateSelection(content, sel)
        val newCopy = duped.strokes.last()
        assertNull(newCopy.inkInputBatchBase64)
        assertNull(newCopy.inkMeshBase64)
    }
}

package com.noteit.app

import com.noteit.app.pdf.PdfOverlayTransform
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfOverlayTransformTest {

    private val eps = 1e-3f
    private val cropL = 50f
    private val cropB = 40f
    private val cropR = 650f
    private val cropT = 840f
    private val w = cropR - cropL // 600
    private val h = cropT - cropB // 800

    @Test
    fun normalizeRotationHandlesNegativeAndMultiples() {
        assertEquals(0, PdfOverlayTransform.normalizeRotation(0))
        assertEquals(0, PdfOverlayTransform.normalizeRotation(360))
        assertEquals(90, PdfOverlayTransform.normalizeRotation(90))
        assertEquals(90, PdfOverlayTransform.normalizeRotation(-270))
        assertEquals(180, PdfOverlayTransform.normalizeRotation(540))
        assertEquals(270, PdfOverlayTransform.normalizeRotation(-90))
    }

    @Test
    fun rotation0MapsAllCornersDirectlyToCropBox() {
        val visual = PdfOverlayTransform.computeVisualSize(cropL, cropB, cropR, cropT, 0)
        assertEquals(w, visual.widthPt, eps)
        assertEquals(h, visual.heightPt, eps)

        val m = PdfOverlayTransform.computeOverlayMatrix(cropL, cropB, cropR, cropT, 0)
        assertPoint(cropL, cropB, PdfOverlayTransform.mapPoint(m, 0f, 0f))
        assertPoint(cropR, cropB, PdfOverlayTransform.mapPoint(m, visual.widthPt, 0f))
        assertPoint(cropR, cropT, PdfOverlayTransform.mapPoint(m, visual.widthPt, visual.heightPt))
        assertPoint(cropL, cropT, PdfOverlayTransform.mapPoint(m, 0f, visual.heightPt))
    }

    @Test
    fun rotation90SwapsDimensionsAndRotatesUprightOverlay() {
        val visual = PdfOverlayTransform.computeVisualSize(cropL, cropB, cropR, cropT, 90)
        assertEquals(h, visual.widthPt, eps)
        assertEquals(w, visual.heightPt, eps)

        val m = PdfOverlayTransform.computeOverlayMatrix(cropL, cropB, cropR, cropT, 90)
        // Visual bottom-left (0,0) -> (cropR, cropB)
        assertPoint(cropR, cropB, PdfOverlayTransform.mapPoint(m, 0f, 0f))
        // Visual bottom-right (h,0) -> (cropR, cropT)
        assertPoint(cropR, cropT, PdfOverlayTransform.mapPoint(m, visual.widthPt, 0f))
        // Visual top-right (h,w) -> (cropL, cropT)
        assertPoint(cropL, cropT, PdfOverlayTransform.mapPoint(m, visual.widthPt, visual.heightPt))
        // Visual top-left (0,w) -> (cropL, cropB)
        assertPoint(cropL, cropB, PdfOverlayTransform.mapPoint(m, 0f, visual.heightPt))
    }

    @Test
    fun rotation180FlipsAroundCropBoxCenter() {
        val visual = PdfOverlayTransform.computeVisualSize(cropL, cropB, cropR, cropT, 180)
        assertEquals(w, visual.widthPt, eps)
        assertEquals(h, visual.heightPt, eps)

        val m = PdfOverlayTransform.computeOverlayMatrix(cropL, cropB, cropR, cropT, 180)
        assertPoint(cropR, cropT, PdfOverlayTransform.mapPoint(m, 0f, 0f))
        assertPoint(cropL, cropT, PdfOverlayTransform.mapPoint(m, visual.widthPt, 0f))
        assertPoint(cropL, cropB, PdfOverlayTransform.mapPoint(m, visual.widthPt, visual.heightPt))
        assertPoint(cropR, cropB, PdfOverlayTransform.mapPoint(m, 0f, visual.heightPt))
    }

    @Test
    fun rotation270SwapsDimensionsAndRotatesCounterClockwise() {
        val visual = PdfOverlayTransform.computeVisualSize(cropL, cropB, cropR, cropT, 270)
        assertEquals(h, visual.widthPt, eps)
        assertEquals(w, visual.heightPt, eps)

        val m = PdfOverlayTransform.computeOverlayMatrix(cropL, cropB, cropR, cropT, 270)
        assertPoint(cropL, cropT, PdfOverlayTransform.mapPoint(m, 0f, 0f))
        assertPoint(cropL, cropB, PdfOverlayTransform.mapPoint(m, visual.widthPt, 0f))
        assertPoint(cropR, cropB, PdfOverlayTransform.mapPoint(m, visual.widthPt, visual.heightPt))
        assertPoint(cropR, cropT, PdfOverlayTransform.mapPoint(m, 0f, visual.heightPt))
    }

    private fun assertPoint(expectedX: Float, expectedY: Float, actual: Pair<Float, Float>) {
        assertEquals(expectedX, actual.first, eps)
        assertEquals(expectedY, actual.second, eps)
    }
}

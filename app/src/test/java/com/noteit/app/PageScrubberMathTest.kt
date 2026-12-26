package com.noteit.app

import com.noteit.app.ui.editor.PageScrubberMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScrubberMathTest {

    @Test
    fun shouldShow_hidesOnOneOrTwoPagesAndShowsOnThreeOrMore() {
        assertFalse(PageScrubberMath.shouldShow(0))
        assertFalse(PageScrubberMath.shouldShow(1))
        assertFalse(PageScrubberMath.shouldShow(2))
        assertTrue(PageScrubberMath.shouldShow(3))
        assertTrue(PageScrubberMath.shouldShow(150))
    }

    @Test
    fun pageIndexToFraction_mapsEndpointsAndMidpointCleanly() {
        assertEquals(0f, PageScrubberMath.pageIndexToFraction(0, 1), 0.0001f)
        assertEquals(0f, PageScrubberMath.pageIndexToFraction(0, 10), 0.0001f)
        assertEquals(1f, PageScrubberMath.pageIndexToFraction(9, 10), 0.0001f)
        assertEquals(0.5f, PageScrubberMath.pageIndexToFraction(2, 5), 0.0001f)
        // Clamps out-of-bounds indices safely
        assertEquals(0f, PageScrubberMath.pageIndexToFraction(-3, 10), 0.0001f)
        assertEquals(1f, PageScrubberMath.pageIndexToFraction(99, 10), 0.0001f)
    }

    @Test
    fun fractionToPageIndex_roundsEvenlyAndClamps() {
        assertEquals(0, PageScrubberMath.fractionToPageIndex(0f, 1))
        assertEquals(0, PageScrubberMath.fractionToPageIndex(-0.5f, 10))
        assertEquals(9, PageScrubberMath.fractionToPageIndex(1.5f, 10))
        assertEquals(0, PageScrubberMath.fractionToPageIndex(0.0f, 5))
        assertEquals(2, PageScrubberMath.fractionToPageIndex(0.5f, 5))
        assertEquals(4, PageScrubberMath.fractionToPageIndex(1.0f, 5))
    }

    @Test
    fun offsetToFraction_handlesZeroTrackAndClampsToUnitRange() {
        assertEquals(0f, PageScrubberMath.offsetToFraction(50f, 0f, 0f), 0.0001f)
        assertEquals(0f, PageScrubberMath.offsetToFraction(10f, 20f, 100f), 0.0001f)
        assertEquals(0.5f, PageScrubberMath.offsetToFraction(70f, 20f, 100f), 0.0001f)
        assertEquals(1f, PageScrubberMath.offsetToFraction(150f, 20f, 100f), 0.0001f)
    }

    @Test
    fun isEligiblePointer_rejectsStylusEraserAndWidePalmTouches() {
        assertTrue(PageScrubberMath.isEligiblePointer(isStylus = false, isEraser = false, touchMajorPx = 20f, palmThresholdPx = 90f))
        assertFalse(PageScrubberMath.isEligiblePointer(isStylus = true, isEraser = false, touchMajorPx = 4f, palmThresholdPx = 90f))
        assertFalse(PageScrubberMath.isEligiblePointer(isStylus = false, isEraser = true, touchMajorPx = 4f, palmThresholdPx = 90f))
        assertFalse(PageScrubberMath.isEligiblePointer(isStylus = false, isEraser = false, touchMajorPx = 95f, palmThresholdPx = 90f))
    }
}

package com.noteit.app

import com.noteit.app.pdf.PdfDarkModeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDarkModeFilterTest {

    @Test
    fun pureWhiteMapsToSoftCharcoal() {
        val (r, g, b) = PdfDarkModeFilter.applyToRgb(255, 255, 255)
        assertEquals(23, r)
        assertEquals(25, g)
        assertEquals(29, b)
    }

    @Test
    fun pureBlackMapsToSoftOffWhite() {
        val (r, g, b) = PdfDarkModeFilter.applyToRgb(0, 0, 0)
        assertEquals(230, r)
        assertEquals(232, g)
        assertEquals(236, b)
    }

    @Test
    fun primaryColorsPreserveHueAndStayVisible() {
        val red = PdfDarkModeFilter.applyToRgb(255, 0, 0)
        assertTrue("Expected red channel dominant, got $red", red.first > red.second && red.first > red.third)
        assertTrue("Expected red legible on dark bg, got $red", red.first >= 180)

        val green = PdfDarkModeFilter.applyToRgb(0, 255, 0)
        assertTrue("Expected green channel dominant, got $green", green.second > green.first && green.second > green.third)
        assertTrue("Expected green legible on dark bg, got $green", green.second >= 180)

        val blue = PdfDarkModeFilter.applyToRgb(0, 0, 255)
        assertTrue("Expected blue channel dominant, got $blue", blue.third > blue.first && blue.third > blue.second)
        assertTrue("Expected blue legible on dark bg, got $blue", blue.third >= 180)
    }
}

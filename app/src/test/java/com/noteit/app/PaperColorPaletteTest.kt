package com.noteit.app

import com.noteit.app.model.PaperColorPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperColorPaletteTest {

    @Test
    fun `palette exposes pure black #000000 instead of bluish midnight #12141A`() {
        val hexes = PaperColorPalette.options.map { it.first }
        assertEquals("#000000", PaperColorPalette.PURE_BLACK_HEX)
        assertTrue("Expected #000000 in PaperColorPalette.options", "#000000" in hexes)
        assertFalse("Legacy bluish #12141A should be replaced by #000000", "#12141A" in hexes)
        assertTrue(PaperColorPalette.isDarkPaper("#000000"))
        assertFalse(PaperColorPalette.isDarkPaper("#FFFFFF"))
    }

    @Test
    fun `normalizePaperColorHex upgrades legacy #12141A to pure black #000000`() {
        assertEquals("#000000", PaperColorPalette.normalizePaperColorHex("#12141A"))
        assertEquals("#000000", PaperColorPalette.normalizePaperColorHex(" #12141a "))
        assertEquals("#000000", PaperColorPalette.normalizePaperColorHex("#000000"))
        assertEquals("#1E222B", PaperColorPalette.normalizePaperColorHex("#1E222B"))
        assertEquals("#FFFFFF", PaperColorPalette.normalizePaperColorHex("#FFFFFF"))
    }

    @Test
    fun `notebook canvas background matches Samsung Notes #737373 gray`() {
        assertEquals(0xFF737373L, PaperColorPalette.NOTEBOOK_CANVAS_BG_ARGB)
        assertEquals(0xFF737373.toInt(), PaperColorPalette.NOTEBOOK_CANVAS_BG_COLOR_INT)
    }
}

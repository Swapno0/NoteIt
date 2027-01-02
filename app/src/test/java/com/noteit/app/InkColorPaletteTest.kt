package com.noteit.app

import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InkColorPaletteTest {
    @Test
    fun hexRoundTripsLeadingZerosAndSeparatesOpacity() {
        assertEquals("0012AB", InkColorPalette.hex(0x400012AB))
        assertEquals(0xFF0012AB, InkColorPalette.parseHex("#0012ab"))
        assertEquals(0xFF000000, InkColorPalette.parseHex("000000"))
        assertEquals(0xFFFFFFFF, InkColorPalette.parseHex(InkColorPalette.hex(-1L)))
    }

    @Test
    fun rejectsIncompleteSignedAndAlphaHex() {
        listOf("", "FFF", "#12345", "+12345", "-12345", "12345Z", "FF112233").forEach {
            assertNull(InkColorPalette.parseHex(it))
        }
    }

    @Test
    fun overlapUsesSecondColorPercentageAndRoundsEachChannel() {
        val red = 0xFFFF0000
        val blue = 0xFF0000FF
        assertEquals(red, InkColorPalette.mix(red, blue, 0))
        assertEquals(0xFFBF0040, InkColorPalette.mix(red, blue, 25))
        assertEquals(0xFF800080, InkColorPalette.mix(red, blue, 50))
        assertEquals(blue, InkColorPalette.mix(red, blue, 100))
        assertEquals(0xFF808080, InkColorPalette.mix(0x00000000, 0xFFFFFFFF, 50))
        assertEquals(0xFF12ABCD, InkColorPalette.mix(0xFF12ABCD, 0xFF12ABCD, 37))
    }

    @Test
    fun everyPenGetsSavedColorsWithoutDuplicatingItsQuickColors() {
        val custom = 0xFF123456
        ToolType.entries.filter { it.isDrawingTool }.forEach { tool ->
            val defaults = if (tool == ToolType.HIGHLIGHTER) {
                InkColorPalette.highlighterColors.take(4)
            } else InkColorPalette.quickColors
            assertEquals(defaults, InkColorPalette.quickSwatches(tool, emptyList()))
            assertEquals(listOf(custom) + defaults, InkColorPalette.quickSwatches(tool, listOf(custom, defaults.first())))
        }
    }

    @Test
    fun oldToolbarsDefaultToolbarPaletteToHiddenAndRoundTrip() {
        val json = PageContentSerializer.json
        val old = json.decodeFromString<ToolbarConfig>("""{"showQuickColors":false}""")
        assertFalse(old.showColorPalette)
        assertFalse(old.showQuickColors)
        val hidden = old.copy(showColorPalette = false)
        assertEquals(hidden, json.decodeFromString<ToolbarConfig>(json.encodeToString(hidden)))
    }
}

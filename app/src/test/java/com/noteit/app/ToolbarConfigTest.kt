package com.noteit.app

import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarConfigTest {

    @Test
    fun normalizedOrderDeduplicatesAndAppendsAllMissingTools() {
        val cfg = ToolbarConfig(
            toolOrder = listOf(ToolType.BALLPOINT, ToolType.BALLPOINT, ToolType.ERASER)
        )
        val normalized = cfg.normalizedOrder()
        assertEquals(ToolType.entries.size, normalized.size)
        assertEquals(ToolType.BALLPOINT, normalized[0])
        assertEquals(ToolType.ERASER, normalized[1])
        assertTrue(normalized.contains(ToolType.FOUNTAIN_SOFT))
        assertEquals(normalized.size, normalized.toSet().size)
    }

    @Test
    fun defaultConfigIncludesFountainSoftAndHidesPencil() {
        val cfg = ToolbarConfig()
        val visible = cfg.visibleTools()
        assertTrue(visible.contains(ToolType.FOUNTAIN))
        assertTrue(visible.contains(ToolType.FOUNTAIN_SOFT))
        assertTrue(visible.contains(ToolType.CAPTURE))
        assertTrue(cfg.normalizedOrder().contains(ToolType.CAPTURE))
        assertFalse(visible.contains(ToolType.PENCIL))
    }

    @Test
    fun moveToolSwapsAndClampsAtBounds() {
        val cfg = ToolbarConfig()
        val movedUpAtStart = cfg.moveTool(ToolType.FOUNTAIN, -1)
        assertEquals(ToolType.FOUNTAIN, movedUpAtStart.normalizedOrder().first())

        val movedDown = cfg.moveTool(ToolType.FOUNTAIN, +1)
        assertEquals(ToolType.FOUNTAIN_SOFT, movedDown.normalizedOrder()[0])
        assertEquals(ToolType.FOUNTAIN, movedDown.normalizedOrder()[1])

        val movedUp = movedDown.moveTool(ToolType.FOUNTAIN, -1)
        assertEquals(ToolType.FOUNTAIN, movedUp.normalizedOrder()[0])
        assertEquals(ToolType.FOUNTAIN_SOFT, movedUp.normalizedOrder()[1])
    }

    @Test
    fun setToolVisibleGuardsLastVisibleTool() {
        val allExceptFountain = ToolType.entries.filter { it != ToolType.FOUNTAIN }.toSet()
        val singleToolCfg = ToolbarConfig(hiddenTools = allExceptFountain)
        assertEquals(listOf(ToolType.FOUNTAIN), singleToolCfg.visibleTools())

        // Cannot hide the last visible tool
        val attemptedHide = singleToolCfg.setToolVisible(ToolType.FOUNTAIN, visible = false)
        assertEquals(listOf(ToolType.FOUNTAIN), attemptedHide.visibleTools())

        // Can show another tool, then hide Fountain
        val withBallpoint = attemptedHide.setToolVisible(ToolType.BALLPOINT, visible = true)
        assertTrue(withBallpoint.visibleTools().contains(ToolType.BALLPOINT))
        val onlyBallpoint = withBallpoint.setToolVisible(ToolType.FOUNTAIN, visible = false)
        assertEquals(listOf(ToolType.BALLPOINT), onlyBallpoint.visibleTools())
    }

    @Test
    fun olderToolbarPreferencesIncludeAlignmentByDefault() {
        val config = PageContentSerializer.json.decodeFromString<ToolbarConfig>("""{"showQuickColors":false}""")
        assertTrue(config.showHandwritingAlignment)
        assertFalse(config.showQuickColors)
    }

    @Test
    fun toolbarConfigSerializesAndDeserializesRoundTrip() {
        val original = ToolbarConfig(
            toolOrder = listOf(ToolType.FOUNTAIN_SOFT, ToolType.FOUNTAIN, ToolType.BALLPOINT),
            hiddenTools = setOf(ToolType.LASER, ToolType.PENCIL),
            showQuickColors = false,
            showHandwritingAlignment = false,
            showQuickThicknesses = true,
            showSavedPresets = false
        )
        val encoded = PageContentSerializer.json.encodeToString(original)
        val decoded = PageContentSerializer.json.decodeFromString<ToolbarConfig>(encoded)
        assertEquals(original, decoded)
    }
}

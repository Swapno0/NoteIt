package com.noteit.app

import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarItem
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

    @Test
    fun normalizedItemsIncludesActionsAndAllTools() {
        val cfg = ToolbarConfig()
        val items = cfg.normalizedItems()
        assertEquals(ToolbarItem.entries.size, items.size)
        assertEquals(ToolbarItem.UNDO, items[0])
        assertEquals(ToolbarItem.REDO, items[1])
        assertEquals(ToolbarItem.NOTION_BLOCKS, items[2])
        ToolType.entries.forEach { tool ->
            assertTrue(items.contains(ToolbarItem.fromTool(tool)))
        }
    }

    @Test
    fun moveItemReordersActionsAndRoundTripsJson() {
        val cfg = ToolbarConfig()
            .moveItem(ToolbarItem.NOTION_BLOCKS, +3)
            .moveItem(ToolbarItem.UNDO, +1)
        val order = cfg.normalizedItems()
        assertEquals(ToolbarItem.REDO, order[0])
        assertEquals(ToolbarItem.UNDO, order[1])
        assertEquals(ToolbarItem.NOTION_BLOCKS, order[5])

        val encoded = PageContentSerializer.json.encodeToString(cfg)
        val decoded = PageContentSerializer.json.decodeFromString<ToolbarConfig>(encoded)
        assertEquals(order, decoded.normalizedItems())
        assertEquals(cfg.visibleItems(), decoded.visibleItems())
    }

    @Test
    fun setItemVisibleTogglesActionsAndGuardsLastVisibleItem() {
        val hiddenUndoRedo = ToolbarConfig()
            .setItemVisible(ToolbarItem.UNDO, visible = false)
            .setItemVisible(ToolbarItem.REDO, visible = false)
            .setItemVisible(ToolbarItem.NOTION_BLOCKS, visible = false)
        val visible = hiddenUndoRedo.visibleItems()
        assertFalse(visible.contains(ToolbarItem.UNDO))
        assertFalse(visible.contains(ToolbarItem.REDO))
        assertFalse(visible.contains(ToolbarItem.NOTION_BLOCKS))

        val restored = hiddenUndoRedo.setItemVisible(ToolbarItem.NOTION_BLOCKS, visible = true)
        assertTrue(restored.visibleItems().contains(ToolbarItem.NOTION_BLOCKS))

        val allExceptUndo = ToolbarItem.entries.filter { it != ToolbarItem.UNDO }.toSet()
        val singleItem = ToolbarConfig(
            itemOrder = ToolbarItem.entries,
            hiddenItems = allExceptUndo
        )
        assertEquals(listOf(ToolbarItem.UNDO), singleItem.visibleItems())
        val attemptHideLast = singleItem.setItemVisible(ToolbarItem.UNDO, visible = false)
        assertEquals(listOf(ToolbarItem.UNDO), attemptHideLast.visibleItems())
    }

    @Test
    fun legacyJsonMigratesWithActionsVisibleAndPencilHidden() {
        val legacyJson = """{"toolOrder":["BALLPOINT","FOUNTAIN"],"hiddenTools":["PENCIL"],"showQuickColors":true}"""
        val cfg = PageContentSerializer.json.decodeFromString<ToolbarConfig>(legacyJson)
        val items = cfg.normalizedItems()
        assertEquals(ToolbarItem.UNDO, items[0])
        assertEquals(ToolbarItem.REDO, items[1])
        assertEquals(ToolbarItem.NOTION_BLOCKS, items[2])
        assertEquals(ToolbarItem.BALLPOINT, items[3])
        assertEquals(ToolbarItem.FOUNTAIN, items[4])
        val visible = cfg.visibleItems()
        assertTrue(visible.contains(ToolbarItem.UNDO))
        assertTrue(visible.contains(ToolbarItem.REDO))
        assertTrue(visible.contains(ToolbarItem.NOTION_BLOCKS))
        assertFalse(visible.contains(ToolbarItem.PENCIL))
    }

    @Test
    fun secondaryDefaultConfigMatchesMinimalSetAndIsCustomizable() {
        val sec = ToolbarConfig.secondaryDefault()
        assertEquals(
            ToolbarConfig.SECONDARY_DEFAULT_ITEM_ORDER,
            sec.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        )
        assertTrue(sec.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS).contains(ToolbarItem.LASER))
        assertFalse(sec.showQuickColors)
        assertFalse(sec.showQuickThicknesses)
        assertFalse(sec.showColorPalette)
        assertTrue(sec.showHandwritingAlignment)
        assertTrue(sec.showSavedPresets)

        listOf(
            ToolbarItem.FOUNTAIN,
            ToolbarItem.FOUNTAIN_SOFT,
            ToolbarItem.BRUSH,
            ToolbarItem.PENCIL,
            ToolbarItem.CHANGE_STYLE,
            ToolbarItem.NOTION_BLOCKS,
            ToolbarItem.TEXT,
            ToolbarItem.BLOCK,
            ToolbarItem.HAND
        ).forEach { excluded ->
            assertFalse(sec.visibleItems().contains(excluded))
            assertFalse(sec.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS).contains(excluded))
        }
    }

    @Test
    fun legacyPrimaryConfigFiltersOutRemovedItemsAndNeverFallsBackToFountain() {
        val legacyJson = """{
            "itemOrder":["NOTION_BLOCKS","FOUNTAIN","FOUNTAIN_SOFT","BRUSH","PENCIL","CHANGE_STYLE","BLOCK","BALLPOINT"],
            "hiddenItems":[],
            "showColorPalette":true
        }"""
        val cfg = PageContentSerializer.json.decodeFromString<ToolbarConfig>(legacyJson)
        val removed = setOf(
            ToolbarItem.FOUNTAIN,
            ToolbarItem.FOUNTAIN_SOFT,
            ToolbarItem.BRUSH,
            ToolbarItem.PENCIL,
            ToolbarItem.CHANGE_STYLE,
            ToolbarItem.BLOCK,
            ToolbarItem.NOTION_BLOCKS
        )
        assertTrue(cfg.normalizedItems(ToolbarConfig.PRIMARY_ALLOWED_ITEMS).none { it in removed })
        assertTrue(cfg.visibleItems(ToolbarConfig.PRIMARY_ALLOWED_ITEMS).none { it in removed })
        assertEquals(ToolbarItem.BALLPOINT, cfg.visibleItems(ToolbarConfig.PRIMARY_ALLOWED_ITEMS).first())

        val allHidden = ToolbarConfig(hiddenItems = ToolbarItem.entries.toSet())
        assertEquals(listOf(ToolbarItem.UNDO), allHidden.visibleItems(ToolbarConfig.PRIMARY_ALLOWED_ITEMS))
        assertEquals(listOf(ToolbarItem.BALLPOINT), allHidden.visibleItems(emptySet()))
    }

    @Test
    fun scopedMoveItemSkipsExcludedItemsAndGuardsLastVisibleSecondaryItem() {
        val mixed = ToolbarConfig(
            itemOrder = listOf(
                ToolbarItem.BALLPOINT,
                ToolbarItem.FOUNTAIN,
                ToolbarItem.BRUSH,
                ToolbarItem.HIGHLIGHTER
            ),
            hiddenItems = setOf(ToolbarItem.PENCIL)
        )
        val moved = mixed.moveItem(ToolbarItem.HIGHLIGHTER, -1, ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        val scopedOrder = moved.normalizedItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        assertEquals(ToolbarItem.HIGHLIGHTER, scopedOrder[0])
        assertEquals(ToolbarItem.BALLPOINT, scopedOrder[1])

        // Even though excluded items (e.g. FOUNTAIN) are not hidden, last visible secondary item cannot be hidden.
        val allSecondaryExceptLaser = ToolbarConfig.SECONDARY_ALLOWED_ITEMS
            .filter { it != ToolbarItem.LASER }
            .toSet()
        val onlyLaser = ToolbarConfig(
            itemOrder = ToolbarConfig.SECONDARY_DEFAULT_ITEM_ORDER,
            hiddenItems = allSecondaryExceptLaser
        )
        assertEquals(
            listOf(ToolbarItem.LASER),
            onlyLaser.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        )
        val attemptHide = onlyLaser.setItemVisible(
            ToolbarItem.LASER,
            visible = false,
            allowedItems = ToolbarConfig.SECONDARY_ALLOWED_ITEMS
        )
        assertEquals(
            listOf(ToolbarItem.LASER),
            attemptHide.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        )
    }

    @Test
    fun reorderItemsMovesPrimaryItemsSyncsToolOrderPreservesHiddenAndRoundTripsJson() {
        val original = ToolbarConfig(
            hiddenItems = setOf(ToolbarItem.PENCIL, ToolbarItem.REDO),
            hiddenTools = setOf(ToolType.PENCIL)
        )
        val reorderedList = original.normalizedItems().toMutableList().apply {
            remove(ToolbarItem.ERASER)
            add(0, ToolbarItem.ERASER)
            remove(ToolbarItem.NOTION_BLOCKS)
            add(2, ToolbarItem.NOTION_BLOCKS)
        }
        val updated = original.reorderItems(reorderedList)

        assertEquals(reorderedList, updated.normalizedItems())
        assertEquals(
            reorderedList.mapNotNull { it.toolType },
            updated.toolOrder
        )
        assertEquals(original.effectiveHiddenItems(), updated.effectiveHiddenItems())

        val encoded = PageContentSerializer.json.encodeToString(updated)
        val decoded = PageContentSerializer.json.decodeFromString<ToolbarConfig>(encoded)
        assertEquals(reorderedList, decoded.normalizedItems())
        assertEquals(original.effectiveHiddenItems(), decoded.effectiveHiddenItems())
    }

    @Test
    fun scopedReorderItemsOnlyChangesAllowedSecondaryItemsAndAppendsMissingDefensively() {
        val original = ToolbarConfig(
            itemOrder = listOf(
                ToolbarItem.FOUNTAIN,
                ToolbarItem.BALLPOINT,
                ToolbarItem.BRUSH,
                ToolbarItem.HIGHLIGHTER,
                ToolbarItem.LASER
            )
        )
        // Intentionally omit most secondary items and sneak in an excluded primary item (FOUNTAIN_SOFT).
        val partialSecondaryOrder = listOf(
            ToolbarItem.LASER,
            ToolbarItem.FOUNTAIN_SOFT,
            ToolbarItem.HIGHLIGHTER
        )
        val updated = original.reorderItems(partialSecondaryOrder, ToolbarConfig.SECONDARY_ALLOWED_ITEMS)

        val scoped = updated.normalizedItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
        assertEquals(ToolbarItem.LASER, scoped[0])
        assertEquals(ToolbarItem.HIGHLIGHTER, scoped[1])
        assertEquals(ToolbarConfig.SECONDARY_ALLOWED_ITEMS.size, scoped.size)
        assertTrue(scoped.containsAll(ToolbarConfig.SECONDARY_ALLOWED_ITEMS))

        val excludedAfter = updated.normalizedItems().filterNot { it in ToolbarConfig.SECONDARY_ALLOWED_ITEMS }
        val excludedBefore = original.normalizedItems().filterNot { it in ToolbarConfig.SECONDARY_ALLOWED_ITEMS }
        assertEquals(excludedBefore, excludedAfter)
    }
}

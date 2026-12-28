package com.noteit.app

import com.noteit.app.ink.LassoGeometry
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.ColumnItem
import com.noteit.app.model.NotionColor
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.NotionTemplates
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.TabItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotionBlocksTest {

    @Test
    fun insertedBlocksAndNestedFieldsStartBlank() {
        for (type in BlockType.entries) {
            val block = NotionTemplates.createSingleBlock(type, columnCount = 3)
            assertEquals("", block.icon)
            assertEquals("", block.title)
            assertEquals("", block.body)
            if (type == BlockType.TABS) assertEquals(3, block.tabs.size)
            if (type == BlockType.COLUMNS) assertEquals(3, block.columns.size)
            assertTrue(block.tabs.all { it.title.isEmpty() && it.body.isEmpty() })
            assertTrue(block.columns.all { it.header.isEmpty() && it.body.isEmpty() })
        }
        val list = NotionTemplates.createSingleBlock(BlockType.COLOR_SECTION, prefix = "• ")
        assertEquals("• ", list.body)
    }


    @Test
    fun roundTripsAllBlockTypesInJson() {
        val blocks = listOf(
            CanvasBlock("b1", BlockType.HEADER_1, 40f, 40f, 1000f, 120f, title = "Main Header", body = "Subtitle", icon = "📖", color = NotionColor.BLUE),
            CanvasBlock("b2", BlockType.HEADER_2, 40f, 180f, 800f, 90f, title = "Section", color = NotionColor.PURPLE),
            CanvasBlock("b3", BlockType.HEADER_3, 40f, 280f, 600f, 70f, title = "Subhead", color = NotionColor.GRAY),
            CanvasBlock("b4", BlockType.CALLOUT, 40f, 360f, 900f, 160f, title = "Tip", body = "Important note", icon = "💡", color = NotionColor.YELLOW),
            CanvasBlock("b5", BlockType.QUOTE, 40f, 540f, 900f, 140f, title = "— Author", body = "Quoted text", color = NotionColor.ORANGE),
            CanvasBlock(
                "b6", BlockType.TABS, 40f, 700f, 900f, 360f,
                title = "Tabs",
                color = NotionColor.GREEN,
                tabs = listOf(
                    TabItem("t1", "One", "First tab"),
                    TabItem("t2", "Two", "Second tab"),
                    TabItem("t3", "Three", "Third tab")
                ),
                activeTabIndex = 1
            ),
            CanvasBlock(
                "b7", BlockType.COLUMNS, 40f, 1080f, 900f, 300f,
                title = "Cols",
                color = NotionColor.DEFAULT,
                columns = listOf(
                    ColumnItem("c1", "Left", "Body L", NotionColor.PINK),
                    ColumnItem("c2", "Right", "Body R", NotionColor.BLUE)
                )
            ),
            CanvasBlock("b8", BlockType.TOGGLE, 40f, 1400f, 900f, 200f, title = "Toggle", body = "Inside", color = NotionColor.RED, isExpanded = false),
            CanvasBlock("b9", BlockType.COLOR_SECTION, 40f, 1500f, 900f, 120f, title = "BOX", color = NotionColor.BROWN)
        )

        val original = PageContent(blocks = blocks)
        val encoded = PageContentSerializer.encode(original)
        val decoded = PageContentSerializer.decode(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun backwardCompatibilityDecodesJsonWithoutBlocksField() {
        val legacyJson = """{"strokes":[],"shapes":[],"textBoxes":[],"images":[]}"""
        val decoded = PageContentSerializer.decode(legacyJson)
        assertTrue(decoded.blocks.isEmpty())
        assertTrue(decoded.isEmpty)
    }

    @Test
    fun allNotionTemplatesGenerateValidNonEmptyLayouts() {
        NotionPageTemplate.entries.forEach { template ->
            val content = NotionTemplates.createTemplateContent(template)
            assertFalse("Template ${template.name} should have blocks", content.blocks.isEmpty())
            content.blocks.forEach { b ->
                assertTrue("Block width must be positive", b.width > 100f)
                assertTrue("Block height must be positive", b.height >= 60f)
                assertTrue("Block must stay within canvas X bounds", b.x >= 0f && b.x + b.width <= 1200f)
            }
        }
    }

    @Test
    fun hitTestsBlockTabHeadersAndToggleHeaders() {
        val tabsBlock = CanvasBlock(
            id = "tabs-1",
            blockType = BlockType.TABS,
            x = 100f, y = 100f, width = 900f, height = 400f,
            tabs = listOf(
                TabItem("t1", "A"),
                TabItem("t2", "B"),
                TabItem("t3", "C")
            )
        )
        val toggleBlock = CanvasBlock(
            id = "tog-1",
            blockType = BlockType.TOGGLE,
            x = 100f, y = 600f, width = 900f, height = 240f,
            title = "Collapse me",
            isExpanded = false
        )
        val list = listOf(tabsBlock, toggleBlock)

        assertEquals("tabs-1", LassoGeometry.hitTestBlock(list, 200f, 200f)?.id)
        assertEquals(0, LassoGeometry.hitTestTabHeaderIndex(tabsBlock, 150f, 120f))
        assertEquals(1, LassoGeometry.hitTestTabHeaderIndex(tabsBlock, 550f, 120f))
        assertEquals(2, LassoGeometry.hitTestTabHeaderIndex(tabsBlock, 950f, 120f))
        assertNull(LassoGeometry.hitTestTabHeaderIndex(tabsBlock, 550f, 260f))

        // Collapsed toggle shrinks effective hit height to 62f
        assertTrue(LassoGeometry.isToggleHeaderHit(toggleBlock, 300f, 620f))
        assertNotNull(LassoGeometry.hitTestBlock(list, 300f, 620f))
        assertNull(LassoGeometry.hitTestBlock(list, 300f, 750f))
    }

    @Test
    fun lassoSelectMoveDuplicateAndDeleteBlocks() {
        val block = CanvasBlock("blk-1", BlockType.CALLOUT, 100f, 100f, 400f, 160f, title = "Note")
        val content = PageContent(blocks = listOf(block))
        val lasso = listOf(50f to 50f, 600f to 50f, 600f to 400f, 50f to 400f)

        val sel = LassoGeometry.findSelectedIds(content, lasso)
        assertEquals(setOf("blk-1"), sel.blockIds)

        val moved = LassoGeometry.transformSelection(content, sel, dx = 50f, dy = 25f)
        assertEquals(150f, moved.blocks.first().x, 0.01f)
        assertEquals(125f, moved.blocks.first().y, 0.01f)

        val (duped, dupSel) = LassoGeometry.duplicateSelection(moved, sel)
        assertEquals(2, duped.blocks.size)
        assertEquals(1, dupSel.blockIds.size)

        val deleted = LassoGeometry.deleteSelection(duped, dupSel)
        assertEquals(1, deleted.blocks.size)
    }
}

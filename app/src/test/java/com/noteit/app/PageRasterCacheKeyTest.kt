package com.noteit.app

import com.noteit.app.ink.PageRasterCache
import com.noteit.app.ink.PageRasterCacheBudgets
import com.noteit.app.ink.PageRasterKey
import com.noteit.app.model.PaperTemplate
import com.noteit.app.ui.theme.ThemeTypefaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRasterCacheKeyTest {

    @Test
    fun `key normalizes legacy #12141A to #000000 and changes on content or style edits`() {
        val base = PageRasterKey.create(
            pageId = "p1",
            contentStamp = "@file:p1.json.gz?v=10",
            template = PaperTemplate.BLANK,
            paperColorHex = "#000000",
            widthPt = 1200f,
            heightPt = 1697f,
            targetWidthPx = 1200,
            syncedBlocksHash = 0
        )
        val legacyBlack = PageRasterKey.create(
            pageId = "p1",
            contentStamp = "@file:p1.json.gz?v=10",
            template = PaperTemplate.BLANK,
            paperColorHex = "#12141A",
            widthPt = 1200f,
            heightPt = 1697f,
            targetWidthPx = 1200,
            syncedBlocksHash = 0
        )
        assertEquals(base, legacyBlack)
        assertEquals(base.diskFileName, legacyBlack.diskFileName)

        val editedContent = PageRasterKey.create(
            pageId = "p1",
            contentStamp = "@file:p1.json.gz?v=11",
            template = PaperTemplate.BLANK,
            paperColorHex = "#000000",
            widthPt = 1200f,
            heightPt = 1697f,
            targetWidthPx = 1200,
            syncedBlocksHash = 0
        )
        assertNotEquals(base, editedContent)
        assertNotEquals(base.diskFileName, editedContent.diskFileName)

        val changedTemplate = PageRasterKey.create(
            pageId = "p1",
            contentStamp = "@file:p1.json.gz?v=10",
            template = PaperTemplate.RULED,
            paperColorHex = "#000000",
            widthPt = 1200f,
            heightPt = 1697f,
            targetWidthPx = 1200,
            syncedBlocksHash = 0
        )
        assertNotEquals(base, changedTemplate)
        assertNotEquals(base.diskFileName, changedTemplate.diskFileName)

        val changedFont = PageRasterKey.create(
            pageId = "p1",
            contentStamp = "@file:p1.json.gz?v=10",
            template = PaperTemplate.BLANK,
            paperColorHex = "#000000",
            widthPt = 1200f,
            heightPt = 1697f,
            targetWidthPx = 1200,
            syncedBlocksHash = 0,
            themeFontTag = ThemeTypefaces.FONT_TAG_JETBRAINS_MONO
        )
        assertNotEquals(base, changedFont)
        assertNotEquals(base.diskFileName, changedFont.diskFileName)
    }

    @Test
    fun `raster memory budget prioritizes handwriting generously on high-RAM tablets`() {
        val high = PageRasterCacheBudgets.memoryBudgetBytes(512)
        val mid = PageRasterCacheBudgets.memoryBudgetBytes(256)
        val low = PageRasterCacheBudgets.memoryBudgetBytes(128)
        assertTrue("Expected >= 96 MB on 512 MB+ devices, got $high", high >= 96 * 1024 * 1024)
        assertTrue(high > mid)
        assertTrue(mid > low)
    }

    @Test
    fun `hardware raster firewall blocks software canvases and allows hardware canvases`() {
        assertTrue(PageRasterCache.canDrawBitmapOnCanvas(isHardwareBitmap = true, isCanvasHardwareAccelerated = true))
        assertFalse(PageRasterCache.canDrawBitmapOnCanvas(isHardwareBitmap = true, isCanvasHardwareAccelerated = false))
        assertTrue(PageRasterCache.canDrawBitmapOnCanvas(isHardwareBitmap = false, isCanvasHardwareAccelerated = true))
        assertTrue(PageRasterCache.canDrawBitmapOnCanvas(isHardwareBitmap = false, isCanvasHardwareAccelerated = false))
    }
}

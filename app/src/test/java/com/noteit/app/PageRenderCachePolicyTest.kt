package com.noteit.app

import com.noteit.app.ink.PageSheetRenderKey
import com.noteit.app.ink.RenderNodeLruPolicy
import com.noteit.app.model.PaperTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageRenderCachePolicyTest {

    @Test
    fun scaleBucket_groupsCloseScalesAndSplitsLargeZoomChanges() {
        val base = PageSheetRenderKey.computeScaleBucket(1.0f)
        assertEquals(base, PageSheetRenderKey.computeScaleBucket(1.05f))
        assertNotEquals(base, PageSheetRenderKey.computeScaleBucket(1.8f))
        assertNotEquals(base, PageSheetRenderKey.computeScaleBucket(0.5f))
    }

    @Test
    fun renderKey_changesOnTemplateColorDarkModeDimensionsOrPdfChange() {
        val base = PageSheetRenderKey(
            pageId = "p1",
            widthInt = 1200,
            heightInt = 1600,
            template = PaperTemplate.RULED,
            paperColorHex = "#FFFFFF",
            pdfBitmapIdentity = 0,
            isDarkPaper = false,
            scaleBucket = PageSheetRenderKey.computeScaleBucket(1.0f)
        )
        assertNotEquals(base, base.copy(template = PaperTemplate.GRID))
        assertNotEquals(base, base.copy(paperColorHex = "#1E293B", isDarkPaper = true))
        assertNotEquals(base, base.copy(pdfBitmapIdentity = 42))
        assertNotEquals(base, base.copy(widthInt = 1000))
        assertNotEquals(base, base.copy(scaleBucket = PageSheetRenderKey.computeScaleBucket(2.5f)))
    }

    @Test
    fun renderNodeLruPolicy_evictsLeastRecentlyUsedAndTrimsUnkeptEntries() {
        val evicted = mutableListOf<String>()
        val pool = RenderNodeLruPolicy<String, String>(
            maxEntries = 3,
            onEvict = { k, _ -> evicted.add(k) }
        )

        pool.put("p1", "node1")
        pool.put("p2", "node2")
        pool.put("p3", "node3")
        // Touch p1 so p2 is LRU
        assertEquals("node1", pool.get("p1"))
        pool.put("p4", "node4")

        assertEquals(listOf("p2"), evicted)
        assertNull(pool.get("p2"))

        pool.trimKeeping(setOf("p4"))
        assertEquals(listOf("p2", "p3", "p1"), evicted)
        assertEquals("node4", pool.get("p4"))
        assertEquals(1, pool.size())
    }
}

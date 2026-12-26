package com.noteit.app

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PackedStrokePoints
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.editor.PageContentCacheBudgets
import com.noteit.app.ui.editor.WeightedPageContentCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageContentCacheTest {

    private fun makePage(strokeCount: Int, pointsPerStroke: Int = 20): PageContent {
        val strokes = List(strokeCount) { idx ->
            InkStroke(
                id = "s-$idx",
                toolType = ToolType.FOUNTAIN,
                colorArgb = 0xFF000000,
                strokeWidth = 4f,
                points = List(pointsPerStroke) { p -> StrokePoint(p.toFloat(), p.toFloat(), 0.5f, p.toLong()) }
            )
        }
        return PageContent(strokes = strokes)
    }

    @Test
    fun budgetsScaleByMemoryClassForPrimaryAndSecondary() {
        assertEquals(16 * 1024 * 1024, PageContentCacheBudgets.primaryBudgetBytes(128))
        assertEquals(24 * 1024 * 1024, PageContentCacheBudgets.primaryBudgetBytes(256))
        assertEquals(36 * 1024 * 1024, PageContentCacheBudgets.primaryBudgetBytes(384))
        assertEquals(48 * 1024 * 1024, PageContentCacheBudgets.primaryBudgetBytes(512))
        assertEquals(48 * 1024 * 1024, PageContentCacheBudgets.primaryBudgetBytes(1024))

        assertEquals(8 * 1024 * 1024, PageContentCacheBudgets.secondaryBudgetBytes(128))
        assertEquals(12 * 1024 * 1024, PageContentCacheBudgets.secondaryBudgetBytes(256))
        assertEquals(18 * 1024 * 1024, PageContentCacheBudgets.secondaryBudgetBytes(384))
        assertEquals(24 * 1024 * 1024, PageContentCacheBudgets.secondaryBudgetBytes(512))
    }

    @Test
    fun estimateBytesGrowsWithStrokeAndPointCount() {
        val emptyBytes = PageContentCacheBudgets.estimatePageContentBytes(PageContent())
        val lightBytes = PageContentCacheBudgets.estimatePageContentBytes(makePage(10, 20))
        val heavyBytes = PageContentCacheBudgets.estimatePageContentBytes(makePage(100, 40))

        assertTrue(emptyBytes > 0)
        assertTrue(lightBytes > emptyBytes)
        assertTrue(heavyBytes > lightBytes * 10)
    }

    @Test
    fun weightedCacheEvictsLruEntriesWhenBudgetExceededAndNotifiesCallback() {
        val pageA = makePage(20, 20)
        val pageB = makePage(20, 20)
        val pageC = makePage(20, 20)
        val onePageBytes = PageContentCacheBudgets.estimatePageContentBytes(pageA)
        val evicted = mutableListOf<String>()

        val cache = WeightedPageContentCache(
            maxBytes = (onePageBytes * 2.5).toInt(),
            onEvicted = { id, _ -> evicted.add(id) }
        )

        cache.put("p1", pageA)
        cache.put("p2", pageB)
        // Touch p1 so p2 becomes least recently used
        assertNotNull(cache.get("p1"))
        cache.put("p3", pageC)

        assertEquals(listOf("p2"), evicted)
        assertNotNull(cache.get("p1"))
        assertNull(cache.get("p2"))
        assertNotNull(cache.get("p3"))
        assertTrue(cache.currentBytes() <= (onePageBytes * 2.5).toInt())
    }

    @Test
    fun trimCleanEntriesEvictsOnlyUnprotectedPagesWhilePreservingDirtyAndActive() {
        val page = makePage(20, 20)
        val onePageBytes = PageContentCacheBudgets.estimatePageContentBytes(page)
        val evicted = mutableListOf<String>()
        val cache = WeightedPageContentCache(
            maxBytes = onePageBytes * 10,
            onEvicted = { id, _ -> evicted.add(id) }
        )

        cache.put("dirty-oldest", page)
        cache.put("clean-1", page)
        cache.put("clean-2", page)
        cache.put("active-newest", page)

        cache.trimCleanEntries(
            targetBytes = onePageBytes * 2,
            isProtected = { it == "dirty-oldest" || it == "active-newest" }
        )

        assertNotNull(cache.get("dirty-oldest"))
        assertNotNull(cache.get("active-newest"))
        assertNull(cache.get("clean-1"))
        assertNull(cache.get("clean-2"))
        assertEquals(listOf("clean-1", "clean-2"), evicted)
    }

    @Test
    fun packedStrokePointsEstimateSignificantlyLessArtHeapWeight() {
        val unpackedPage = makePage(50, 60)
        val packedPage = unpackedPage.copy(
            strokes = unpackedPage.strokes.map { s -> s.copy(points = PackedStrokePoints.fromList(s.points)) }
        )
        val unpackedBytes = PageContentCacheBudgets.estimatePageContentBytes(unpackedPage)
        val packedBytes = PageContentCacheBudgets.estimatePageContentBytes(packedPage)
        assertTrue(
            "Expected packed weight ($packedBytes) to be < 25% of unpacked weight ($unpackedBytes)",
            packedBytes * 4 < unpackedBytes
        )
    }
}

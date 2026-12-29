package com.noteit.app

import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.ui.editor.PdfPrefetchRequest
import com.noteit.app.ui.editor.buildPdfPrefetchPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfTwoTierPrefetchTest {

    @Test
    fun coldJump_schedulesImmediatePreviewsThenFullResThenWideWindow() {
        val plan = buildPdfPrefetchPlan(
            centerIndex = 10,
            pageCount = 30,
            direction = 1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 10,
            previewBehind = 6,
            previewWidthPx = 550,
            isPdfAt = { true },
            hasFullResAt = { false },
            hasAnyCachedAt = { false }
        )

        // Stage 1: instant 550px previews for center and ±1
        assertEquals(
            listOf(
                PdfPrefetchRequest(10, 550, isPreview = true, distance = 0),
                PdfPrefetchRequest(11, 550, isPreview = true, distance = 1),
                PdfPrefetchRequest(9, 550, isPreview = true, distance = 1)
            ),
            plan.subList(0, 3)
        )

        // Stage 2: crisp 2000px full-res for center and ±1
        assertEquals(
            listOf(
                PdfPrefetchRequest(10, 2000, isPreview = false, distance = 0),
                PdfPrefetchRequest(11, 2000, isPreview = false, distance = 1),
                PdfPrefetchRequest(9, 2000, isPreview = false, distance = 1)
            ),
            plan.subList(3, 6)
        )

        // Stage 3: remaining previews cover 12..20 ahead and 8..4 behind (no duplicates of 9/10/11)
        val stage3Positions = plan.subList(6, plan.size).map { it.pagePosition }.toSet()
        assertEquals((12..20).toSet() + (4..8).toSet(), stage3Positions)
        assertTrue(plan.subList(6, plan.size).all { it.isPreview && it.targetWidthPx == 550 })
        // Total unique requests = 3 stage1 + 3 stage2 + 14 stage3 = 20
        assertEquals(plan.size, plan.map { it.pagePosition to it.targetWidthPx }.toSet().size)
    }

    @Test
    fun backwardDirection_flipsTenAheadAndSixBehindWindow() {
        val plan = buildPdfPrefetchPlan(
            centerIndex = 15,
            pageCount = 30,
            direction = -1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 10,
            previewBehind = 6,
            previewWidthPx = 550,
            isPdfAt = { true },
            hasFullResAt = { false },
            hasAnyCachedAt = { false }
        )

        val previewPages = plan.filter { it.isPreview }.map { it.pagePosition }.toSet()
        // Moving backward: 10 ahead = 5..14, center = 15, 6 behind = 16..21
        assertEquals((5..21).toSet(), previewPages)
        // First neighbor preview favors backward direction (14 before 16)
        assertEquals(15, plan[0].pagePosition)
        assertEquals(14, plan[1].pagePosition)
        assertEquals(16, plan[2].pagePosition)
        // Full-res also favors backward direction (14 before 16)
        assertEquals(15, plan[3].pagePosition)
        assertEquals(14, plan[4].pagePosition)
        assertEquals(16, plan[5].pagePosition)
    }

    @Test
    fun mixedNotebook_skipsNonPdfPagesCleanly() {
        val pdfPages = setOf(2, 5, 7, 12)
        val plan = buildPdfPrefetchPlan(
            centerIndex = 5,
            pageCount = 15,
            direction = 1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 10,
            previewBehind = 6,
            previewWidthPx = 550,
            isPdfAt = { it in pdfPages },
            hasFullResAt = { false },
            hasAnyCachedAt = { false }
        )

        assertTrue(plan.all { it.pagePosition in pdfPages })
        // Center 5 gets preview then full-res; 7, 2, 12 get previews only
        assertEquals(
            listOf(
                PdfPrefetchRequest(5, 550, isPreview = true, distance = 0),
                PdfPrefetchRequest(5, 2000, isPreview = false, distance = 0),
                PdfPrefetchRequest(7, 550, isPreview = true, distance = 2),
                PdfPrefetchRequest(2, 550, isPreview = true, distance = 3),
                PdfPrefetchRequest(12, 550, isPreview = true, distance = 7)
            ),
            plan
        )
    }

    @Test
    fun skipsAlreadyCachedPages() {
        val fullCached = setOf(10, 11)
        val anyCached = setOf(9, 10, 11, 12, 13, 14)
        val plan = buildPdfPrefetchPlan(
            centerIndex = 10,
            pageCount = 25,
            direction = 1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 5,
            previewBehind = 2,
            previewWidthPx = 550,
            isPdfAt = { true },
            hasFullResAt = { it in fullCached },
            hasAnyCachedAt = { it in anyCached }
        )

        // Only page 9 needs full-res, page 15 and page 8 need previews
        assertEquals(
            listOf(
                PdfPrefetchRequest(9, 2000, isPreview = false, distance = 1),
                PdfPrefetchRequest(8, 550, isPreview = true, distance = 2),
                PdfPrefetchRequest(15, 550, isPreview = true, distance = 5)
            ),
            plan
        )
    }

    @Test
    fun clampsCleanlyAtEdgesAndHandlesEmpty() {
        assertTrue(
            buildPdfPrefetchPlan(
                centerIndex = 0,
                pageCount = 0,
                direction = 1,
                fullResRadius = 1,
                fullResWidthPx = 2000,
                previewAhead = 10,
                previewBehind = 6,
                previewWidthPx = 550,
                isPdfAt = { true },
                hasFullResAt = { false },
                hasAnyCachedAt = { false }
            ).isEmpty()
        )

        val atStart = buildPdfPrefetchPlan(
            centerIndex = 0,
            pageCount = 5,
            direction = 1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 10,
            previewBehind = 6,
            previewWidthPx = 550,
            isPdfAt = { true },
            hasFullResAt = { false },
            hasAnyCachedAt = { false }
        )
        assertTrue(atStart.all { it.pagePosition in 0 until 5 })
        assertEquals((0..4).toSet(), atStart.filter { it.isPreview }.map { it.pagePosition }.toSet())

        val atEnd = buildPdfPrefetchPlan(
            centerIndex = 4,
            pageCount = 5,
            direction = 1,
            fullResRadius = 1,
            fullResWidthPx = 2000,
            previewAhead = 10,
            previewBehind = 6,
            previewWidthPx = 550,
            isPdfAt = { true },
            hasFullResAt = { false },
            hasAnyCachedAt = { false }
        )
        assertTrue(atEnd.all { it.pagePosition in 0 until 5 })
        assertEquals((0..4).toSet(), atEnd.filter { it.isPreview }.map { it.pagePosition }.toSet())
    }

    @Test
    fun pdfPageCache_lockFreeLookupsReturnNullWhenColdOrNegative() {
        val cache = PdfPageCache()
        val dummyFile = File("nonexistent.pdf")
        assertNull(cache.getMemoryCached(dummyFile, -1, 2000))
        assertNull(cache.getMemoryCached(dummyFile, 0, 2000))
        assertNull(cache.getBestMemoryCached(dummyFile, -1, 2000, 550))
        assertNull(cache.getBestMemoryCached(dummyFile, 0, 2000, 550))
    }
}

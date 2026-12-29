package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.model.PageContent
import com.noteit.app.ui.editor.EditorPanePolicy
import com.noteit.app.ui.editor.EditorPaneRole
import com.noteit.app.ui.editor.LivePageUpdate
import com.noteit.app.ui.editor.PanePrefetchPriority
import com.noteit.app.ui.editor.SharedPaneRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPanePolicyTest {

    @Test
    fun secondaryAppearanceLeavesSavedPaperAndPdfSourcesAlone() {
        val light = PageEntity("a", "note", 0, paperColorHex = "#FAF6EE")
        val dark = PageEntity("b", "note", 1, paperColorHex = "#000000")
        val pdf = PageEntity("c", "note", 2, pdfPageIndex = 0, pdfFileName = "source.pdf")
        val pages = listOf(light, dark, pdf)
        assertTrue(pages === EditorPanePolicy.secondaryPages(pages, null))
        val night = EditorPanePolicy.secondaryPages(pages, true)
        val day = EditorPanePolicy.secondaryPages(pages, false)
        assertEquals("#000000", night.first().paperColorHex)
        assertEquals("#FFFFFF", day[1].paperColorHex)
        assertTrue(light === day.first() && dark === night[1])
        assertTrue(pdf === day.last() && pdf === night.last())
        assertEquals("#FAF6EE", pages.first().paperColorHex)
    }


    @Test
    fun optionA_locksFrontBufferStrictlyToPrimary() {
        val enabled = EditorPaneRole.entries.filter { EditorPanePolicy.enableFrontBuffer(it) }
        assertEquals(listOf(EditorPaneRole.PRIMARY), enabled)
        assertTrue(EditorPanePolicy.enableFrontBuffer(EditorPaneRole.PRIMARY))
        assertFalse(EditorPanePolicy.enableFrontBuffer(EditorPaneRole.SPLIT_SECONDARY))
        assertFalse(EditorPanePolicy.enableFrontBuffer(EditorPaneRole.POPUP_SECONDARY))
    }

    @Test
    fun prefetchBudgets_scaleByPriorityAndShareIdenticalRasterWidth() {
        val primaryActive = EditorPanePolicy.prefetchBudget(EditorPaneRole.PRIMARY, PanePrefetchPriority.ACTIVE)
        val primaryResting = EditorPanePolicy.prefetchBudget(EditorPaneRole.PRIMARY, PanePrefetchPriority.RESTING)
        val splitActive = EditorPanePolicy.prefetchBudget(EditorPaneRole.SPLIT_SECONDARY, PanePrefetchPriority.ACTIVE)
        val splitResting = EditorPanePolicy.prefetchBudget(EditorPaneRole.SPLIT_SECONDARY, PanePrefetchPriority.RESTING)
        val popupActive = EditorPanePolicy.prefetchBudget(EditorPaneRole.POPUP_SECONDARY, PanePrefetchPriority.ACTIVE)
        val popupResting = EditorPanePolicy.prefetchBudget(EditorPaneRole.POPUP_SECONDARY, PanePrefetchPriority.RESTING)

        // All roles and priorities share 1200px raster keys for zero duplicate PageRasterCache entries.
        listOf(primaryActive, primaryResting, splitActive, splitResting, popupActive, popupResting).forEach {
            assertEquals(EditorPanePolicy.SHARED_RASTER_WIDTH_PX, it.rasterWidthPx)
        }

        // Active panes get larger prefetch windows than resting panes.
        assertTrue(primaryActive.decodeAhead > primaryResting.decodeAhead)
        assertTrue(primaryActive.rasterAhead > primaryResting.rasterAhead)
        assertTrue(splitActive.decodeAhead > splitResting.decodeAhead)
        assertTrue(popupActive.decodeAhead > popupResting.decodeAhead)

        // Only active primary performs idle full-notebook raster warmup.
        assertTrue(primaryActive.allowIdleNotebookWarmup)
        assertFalse(primaryResting.allowIdleNotebookWarmup)
        assertFalse(splitActive.allowIdleNotebookWarmup)
        assertFalse(popupActive.allowIdleNotebookWarmup)

        // Resting panes trim to lightweight ±1 decode neighbors.
        assertEquals(1, primaryResting.decodeAhead)
        assertEquals(1, primaryResting.decodeBehind)
        assertEquals(1, splitResting.decodeAhead)
        assertEquals(1, splitResting.decodeBehind)
        assertEquals(1, popupResting.decodeAhead)
        assertEquals(1, popupResting.decodeBehind)

        // Option A two-tier PDF budgets: ±1 full-res across all roles/priorities,
        // shared 550px fast preview width, and 10 ahead / 6 back previews on active primary/split.
        listOf(primaryActive, primaryResting, splitActive, splitResting, popupActive, popupResting).forEach {
            assertEquals(1, it.pdfBitmapRadius)
            assertEquals(EditorPanePolicy.SHARED_PDF_PREVIEW_WIDTH_PX, it.pdfPreviewWidthPx)
        }
        assertEquals(550, EditorPanePolicy.SHARED_PDF_PREVIEW_WIDTH_PX)
        assertEquals(10, primaryActive.pdfPreviewAhead)
        assertEquals(6, primaryActive.pdfPreviewBehind)
        assertEquals(10, splitActive.pdfPreviewAhead)
        assertEquals(6, splitActive.pdfPreviewBehind)
        assertEquals(6, popupActive.pdfPreviewAhead)
        assertEquals(4, popupActive.pdfPreviewBehind)
        listOf(primaryResting, splitResting, popupResting).forEach {
            assertEquals(2, it.pdfPreviewAhead)
            assertEquals(1, it.pdfPreviewBehind)
        }
    }

    @Test
    fun sharedPaneRegistry_protectsActivePagesAcrossMultiplePanes() {
        val registry = SharedPaneRegistry()
        registry.setActivePage("primary", "page-A")
        registry.setActivePage("secondary", "page-A")

        assertTrue(registry.isActiveInAnyPane("page-A"))
        assertFalse(registry.isActiveInAnyPane("page-B"))

        registry.unregisterPane("secondary")
        assertTrue(registry.isActiveInAnyPane("page-A"))

        registry.unregisterPane("primary")
        assertFalse(registry.isActiveInAnyPane("page-A"))
    }

    @Test
    fun sharedPaneRegistry_refCountsOpenPdfsBeforeEvicting() {
        val registry = SharedPaneRegistry()
        registry.setOpenPdfs("primary", setOf("shared.pdf", "only-primary.pdf"))
        registry.setOpenPdfs("secondary", setOf("shared.pdf", "only-secondary.pdf"))

        // Closing secondary only releases PDFs no longer open in primary.
        assertEquals(setOf("only-secondary.pdf"), registry.unregisterPane("secondary"))
        // Closing primary releases both remaining PDFs.
        assertEquals(setOf("shared.pdf", "only-primary.pdf"), registry.unregisterPane("primary"))
    }

    @Test
    fun livePageUpdate_deliversToSiblingOnSameNotebookWithoutSelfEcho() {
        val update = LivePageUpdate(
            notebookId = "nb-1",
            pageId = "page-1",
            content = PageContent(),
            sourcePaneId = "pane-primary",
            revision = 42L
        )
        assertTrue(update.shouldDeliverTo(targetNotebookId = "nb-1", targetPaneId = "pane-secondary"))
        assertFalse(update.shouldDeliverTo(targetNotebookId = "nb-1", targetPaneId = "pane-primary"))
        assertFalse(update.shouldDeliverTo(targetNotebookId = "nb-2", targetPaneId = "pane-secondary"))
    }
}

package com.noteit.app.ui.editor

import com.noteit.app.data.local.PageEntity
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PageContent

/**
 * Role played by an [EditorViewModel] instance inside the workspace.
 * Under Option A, hardware front-buffered wet ink (`InProgressStrokesView`) is locked
 * strictly to [PRIMARY] so SurfaceFlinger/HWC never juggles two front-buffered surfaces.
 */
enum class EditorPaneRole {
    PRIMARY,
    SPLIT_SECONDARY,
    POPUP_SECONDARY
}

/**
 * Focus-driven prefetch priority so the pane the user is actively interacting with receives
 * full directional prefetching while a resting sibling stays lightweight.
 */
enum class PanePrefetchPriority {
    ACTIVE,
    RESTING
}

data class PanePrefetchBudget(
    val decodeAhead: Int,
    val decodeBehind: Int,
    val rasterAhead: Int,
    val rasterBehind: Int,
    val pdfBitmapRadius: Int,
    val rasterWidthPx: Int,
    val pdfRenderWidthPx: Int,
    val allowIdleNotebookWarmup: Boolean,
    val pdfPreviewAhead: Int = 0,
    val pdfPreviewBehind: Int = 0,
    val pdfPreviewWidthPx: Int = EditorPanePolicy.SHARED_PDF_PREVIEW_WIDTH_PX
)

object EditorPanePolicy {
    /** Only preview copies change. PDFs use the renderer's independent color filter. */
    fun secondaryPages(pages: List<PageEntity>, dark: Boolean?): List<PageEntity> {
        if (dark == null) return pages
        return pages.map { page ->
            if (page.pdfPageIndex != null || PaperColorPalette.isDarkPaper(page.paperColorHex) == dark) page
            else page.copy(paperColorHex = if (dark) PaperColorPalette.PURE_BLACK_HEX else "#FFFFFF")
        }
    }

    /**
     * Single shared raster width across Primary, Split, and Popup so `PageRasterKey`
     * matches 1:1 when the same notebook is visible in multiple panes.
     */
    const val SHARED_RASTER_WIDTH_PX = 1200

    /**
     * Single shared lightweight PDF preview width across Primary, Split, and Popup panes.
     * ~1.7 MB per A4 page (~13x smaller than 2000 px), shared inside `PdfPageCache`.
     */
    const val SHARED_PDF_PREVIEW_WIDTH_PX = 550

    /** Option A: strictly one hardware front-buffered surface, owned by [EditorPaneRole.PRIMARY]. */
    fun enableFrontBuffer(role: EditorPaneRole): Boolean = role == EditorPaneRole.PRIMARY

    fun maxCachedPageNodes(role: EditorPaneRole): Int =
        if (role == EditorPaneRole.PRIMARY) 5 else 4

    fun prefetchBudget(role: EditorPaneRole, priority: PanePrefetchPriority): PanePrefetchBudget =
        when {
            priority == PanePrefetchPriority.RESTING -> PanePrefetchBudget(
                decodeAhead = 1,
                decodeBehind = 1,
                rasterAhead = 2,
                rasterBehind = 1,
                pdfBitmapRadius = 1,
                rasterWidthPx = SHARED_RASTER_WIDTH_PX,
                pdfRenderWidthPx = if (role == EditorPaneRole.PRIMARY) 2000 else 1200,
                allowIdleNotebookWarmup = false,
                pdfPreviewAhead = 2,
                pdfPreviewBehind = 1,
                pdfPreviewWidthPx = SHARED_PDF_PREVIEW_WIDTH_PX
            )
            role == EditorPaneRole.PRIMARY -> PanePrefetchBudget(
                decodeAhead = 5,
                decodeBehind = 2,
                rasterAhead = 10,
                rasterBehind = 5,
                pdfBitmapRadius = 1,
                rasterWidthPx = SHARED_RASTER_WIDTH_PX,
                pdfRenderWidthPx = 2000,
                allowIdleNotebookWarmup = true,
                pdfPreviewAhead = 10,
                pdfPreviewBehind = 6,
                pdfPreviewWidthPx = SHARED_PDF_PREVIEW_WIDTH_PX
            )
            role == EditorPaneRole.SPLIT_SECONDARY -> PanePrefetchBudget(
                decodeAhead = 4,
                decodeBehind = 2,
                rasterAhead = 6,
                rasterBehind = 3,
                pdfBitmapRadius = 1,
                rasterWidthPx = SHARED_RASTER_WIDTH_PX,
                pdfRenderWidthPx = 1600,
                allowIdleNotebookWarmup = false,
                pdfPreviewAhead = 10,
                pdfPreviewBehind = 6,
                pdfPreviewWidthPx = SHARED_PDF_PREVIEW_WIDTH_PX
            )
            else -> PanePrefetchBudget(
                decodeAhead = 3,
                decodeBehind = 1,
                rasterAhead = 4,
                rasterBehind = 2,
                pdfBitmapRadius = 1,
                rasterWidthPx = SHARED_RASTER_WIDTH_PX,
                pdfRenderWidthPx = 1200,
                allowIdleNotebookWarmup = false,
                pdfPreviewAhead = 6,
                pdfPreviewBehind = 4,
                pdfPreviewWidthPx = SHARED_PDF_PREVIEW_WIDTH_PX
            )
        }
}

/**
 * In-memory live mutation event broadcast across sibling panes sharing [SharedEditorResources]
 * so same-notebook split/popup views update instantaneously without waiting on Room or disk.
 */
data class LivePageUpdate(
    val notebookId: String,
    val pageId: String,
    val content: PageContent,
    val sourcePaneId: String,
    val revision: Long
) {
    fun shouldDeliverTo(targetNotebookId: String, targetPaneId: String): Boolean =
        notebookId == targetNotebookId && sourcePaneId != targetPaneId
}

/**
 * Pure-Kotlin registry tracking active page IDs and open PDF filenames across all live panes
 * so cache eviction and PDF page cache cleanup remain reference-counted and race-free.
 */
class SharedPaneRegistry {
    private val lock = Any()
    private val activePageByPane = HashMap<String, String>()
    private val openPdfsByPane = HashMap<String, Set<String>>()

    fun setActivePage(paneId: String, pageId: String?) {
        synchronized(lock) {
            if (pageId == null) {
                activePageByPane.remove(paneId)
            } else {
                activePageByPane[paneId] = pageId
            }
        }
    }

    fun isActiveInAnyPane(pageId: String): Boolean = synchronized(lock) {
        activePageByPane.values.any { it == pageId }
    }

    fun activePaneCount(): Int = synchronized(lock) {
        activePageByPane.size
    }

    fun setOpenPdfs(paneId: String, pdfNames: Set<String>) {
        synchronized(lock) {
            if (pdfNames.isEmpty()) {
                openPdfsByPane.remove(paneId)
            } else {
                openPdfsByPane[paneId] = pdfNames.toSet()
            }
        }
    }

    /**
     * Unregisters [paneId] and returns ONLY the PDF filenames no longer open in any remaining pane.
     */
    fun unregisterPane(paneId: String): Set<String> = synchronized(lock) {
        activePageByPane.remove(paneId)
        val removed = openPdfsByPane.remove(paneId) ?: return@synchronized emptySet()
        if (removed.isEmpty()) return@synchronized emptySet()
        val stillOpen = HashSet<String>()
        for (pdfs in openPdfsByPane.values) {
            stillOpen.addAll(pdfs)
        }
        removed.filterNotTo(LinkedHashSet()) { it in stillOpen }
    }
}

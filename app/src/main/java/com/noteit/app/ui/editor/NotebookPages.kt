package com.noteit.app.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.PagePreviewData
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperTemplate
import kotlin.math.abs

internal data class PdfPrefetchRequest(
    val pagePosition: Int,
    val targetWidthPx: Int,
    val isPreview: Boolean,
    val distance: Int
)

/**
 * Pure two-tier PDF prefetch planner (Option A):
 * 1. Instant lightweight previews for center + immediate neighbors (if nothing cached yet)
 * 2. Crisp full-res for center ± fullResRadius (favoring scroll direction)
 * 3. Wide fast-scroll preview buffer (previewAhead in scroll direction, previewBehind opposite,
 *    interleaved 2:1 favoring scroll direction)
 */
internal fun buildPdfPrefetchPlan(
    centerIndex: Int,
    pageCount: Int,
    direction: Int,
    fullResRadius: Int,
    fullResWidthPx: Int,
    previewAhead: Int,
    previewBehind: Int,
    previewWidthPx: Int,
    isPdfAt: (Int) -> Boolean,
    hasFullResAt: (Int) -> Boolean,
    hasAnyCachedAt: (Int) -> Boolean
): List<PdfPrefetchRequest> {
    if (pageCount <= 0) return emptyList()
    val safeCenter = centerIndex.coerceIn(0, pageCount - 1)
    val dir = if (direction < 0) -1 else 1
    val scheduled = HashSet<Pair<Int, Int>>()
    val out = ArrayList<PdfPrefetchRequest>()

    fun enqueue(pos: Int, widthPx: Int, isPreview: Boolean) {
        if (pos !in 0 until pageCount || widthPx <= 0 || !isPdfAt(pos)) return
        if (scheduled.add(pos to widthPx)) {
            out.add(PdfPrefetchRequest(pos, widthPx, isPreview, abs(pos - safeCenter)))
        }
    }

    // Stage 1: Instant uncached previews for current + immediate neighbors
    if (previewWidthPx > 0 && previewWidthPx < fullResWidthPx) {
        for (pos in listOf(safeCenter, safeCenter + dir, safeCenter - dir)) {
            if (pos in 0 until pageCount && isPdfAt(pos) && !hasAnyCachedAt(pos)) {
                enqueue(pos, previewWidthPx, isPreview = true)
            }
        }
    }

    // Stage 2: Crisp full-res for center and 1..fullResRadius
    if (safeCenter in 0 until pageCount && isPdfAt(safeCenter) && !hasFullResAt(safeCenter)) {
        enqueue(safeCenter, fullResWidthPx, isPreview = false)
    }
    val safeFullRadius = fullResRadius.coerceAtLeast(0)
    for (d in 1..safeFullRadius) {
        val aheadPos = safeCenter + d * dir
        if (aheadPos in 0 until pageCount && isPdfAt(aheadPos) && !hasFullResAt(aheadPos)) {
            enqueue(aheadPos, fullResWidthPx, isPreview = false)
        }
        val behindPos = safeCenter - d * dir
        if (behindPos in 0 until pageCount && isPdfAt(behindPos) && !hasFullResAt(behindPos)) {
            enqueue(behindPos, fullResWidthPx, isPreview = false)
        }
    }

    // Stage 3: Wide fast-scroll preview buffer interleaved 2:1 favoring scroll direction
    if (previewWidthPx > 0) {
        val safeAhead = previewAhead.coerceAtLeast(0)
        val safeBehind = previewBehind.coerceAtLeast(0)
        var a = 1
        var b = 1
        while (a <= safeAhead || b <= safeBehind) {
            repeat(2) {
                if (a <= safeAhead) {
                    val pos = safeCenter + a * dir
                    if (pos in 0 until pageCount && isPdfAt(pos) && !hasAnyCachedAt(pos)) {
                        enqueue(pos, previewWidthPx, isPreview = true)
                    }
                    a++
                }
            }
            if (b <= safeBehind) {
                val pos = safeCenter - b * dir
                if (pos in 0 until pageCount && isPdfAt(pos) && !hasAnyCachedAt(pos)) {
                    enqueue(pos, previewWidthPx, isPreview = true)
                }
                b++
            }
        }
    }

    return out
}

/** Decode neighboring sheets once per data change. Supports multiple distinct PDFs per notebook. */
@Composable
internal fun rememberPageLookup(
    container: AppContainer,
    pdfName: String?,
    pages: List<PageEntity>,
    index: Int,
    targetWidth: Int,
    prefetchVersion: Long = 0L,
    prefetchRadius: Int = 1,
    previewAhead: Int = 10,
    previewBehind: Int = 6,
    previewWidth: Int = EditorPanePolicy.SHARED_PDF_PREVIEW_WIDTH_PX,
    scrollPageIndexFlow: StateFlow<Int>? = null,
    rasterAt: ((PageEntity) -> Bitmap?)? = null,
    content: (PageEntity) -> PageContent
): (Int) -> PagePreviewData? {
    val memoryTrimGen by container.memoryTrimGeneration.collectAsState()
    var pdfBitmapVersion by remember(pdfName) { mutableLongStateOf(0L) }
    val lastPrefetchIndexRef = remember(pdfName) { intArrayOf(index) }
    val flowFallbackKey = if (scrollPageIndexFlow == null) index else -1

    LaunchedEffect(
        pages,
        pdfName,
        targetWidth,
        previewWidth,
        prefetchRadius,
        previewAhead,
        previewBehind,
        scrollPageIndexFlow,
        memoryTrimGen,
        flowFallbackKey
    ) {
        suspend fun runPrefetchAround(center: Int) {
            if (pages.isEmpty()) return
            val direction = when (PagePrefetchPlanner.computeDirection(lastPrefetchIndexRef[0], center)) {
                ScrollDirection.BACKWARD -> -1
                ScrollDirection.FORWARD, ScrollDirection.NONE -> 1
            }
            lastPrefetchIndexRef[0] = center
            val plan = buildPdfPrefetchPlan(
                centerIndex = center,
                pageCount = pages.size,
                direction = direction,
                fullResRadius = prefetchRadius,
                fullResWidthPx = targetWidth,
                previewAhead = previewAhead,
                previewBehind = previewBehind,
                previewWidthPx = previewWidth,
                isPdfAt = { pos ->
                    val page = pages.getOrNull(pos) ?: return@buildPdfPrefetchPlan false
                    page.effectivePdfFileName(pdfName) != null && page.pdfPageIndex != null
                },
                hasFullResAt = { pos ->
                    val page = pages.getOrNull(pos) ?: return@buildPdfPrefetchPlan false
                    val fn = page.effectivePdfFileName(pdfName) ?: return@buildPdfPrefetchPlan false
                    val pdfIdx = page.pdfPageIndex ?: return@buildPdfPrefetchPlan false
                    val file = container.noteRepository.pdfFile(fn)
                    container.pdfPageCache.getMemoryCached(file, pdfIdx, targetWidth) != null
                },
                hasAnyCachedAt = { pos ->
                    val page = pages.getOrNull(pos) ?: return@buildPdfPrefetchPlan false
                    val fn = page.effectivePdfFileName(pdfName) ?: return@buildPdfPrefetchPlan false
                    val pdfIdx = page.pdfPageIndex ?: return@buildPdfPrefetchPlan false
                    val file = container.noteRepository.pdfFile(fn)
                    container.pdfPageCache.getBestMemoryCached(file, pdfIdx, targetWidth, previewWidth) != null
                }
            )
            for (req in plan) {
                val page = pages.getOrNull(req.pagePosition) ?: continue
                val fn = page.effectivePdfFileName(pdfName) ?: continue
                val pdfIdx = page.pdfPageIndex ?: continue
                val file = container.noteRepository.pdfFile(fn)
                val rendered = container.pdfPageCache.renderPage(file, pdfIdx, req.targetWidthPx)
                if (rendered != null && req.distance <= 2) {
                    pdfBitmapVersion++
                }
            }
        }

        if (scrollPageIndexFlow != null) {
            scrollPageIndexFlow.collectLatest { liveIndex ->
                runPrefetchAround(liveIndex)
            }
        } else {
            runPrefetchAround(index)
        }
    }

    // Keep the lookup reference stable across scroll-driven index changes so mid-fling seam
    // crossings do not wipe preview entries or trigger redundant setPages() churn.
    return remember(pages, pdfName, targetWidth, previewWidth, content, rasterAt, pdfBitmapVersion, memoryTrimGen) {
        val previews = mutableMapOf<Int, PagePreviewData>()
        fun lookup(position: Int): PagePreviewData? {
            val page = pages.getOrNull(position) ?: return null
            val latestContent = content(page)
            val resolvedPdf = page.effectivePdfFileName(pdfName)
            val resolvedPdfFile = resolvedPdf?.let { container.noteRepository.pdfFile(it) }
            val bmp = if (resolvedPdfFile != null && page.pdfPageIndex != null) {
                container.pdfPageCache.getBestMemoryCached(
                    pdfFile = resolvedPdfFile,
                    pageIndex = page.pdfPageIndex,
                    preferredWidthPx = targetWidth,
                    previewWidthPx = previewWidth
                )
            } else null
            val raster = if (bmp == null) rasterAt?.invoke(page) else null
            val existing = previews[position]
            if (existing != null && existing.pageId == page.id && existing.pdfBitmap === bmp) {
                return if (existing.content === latestContent && existing.rasterBitmap === raster) {
                    existing
                } else {
                    existing.copy(content = latestContent, rasterBitmap = raster).also { previews[position] = it }
                }
            }
            val widthPt = page.widthPt.coerceAtLeast(300f)
            val storedHeight = page.heightPt.coerceAtLeast(300f)
            val heightPt = if (bmp != null && !bmp.isRecycled) {
                val bmpRatio = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                val storedRatio = storedHeight / widthPt
                if (abs(bmpRatio - storedRatio) / storedRatio.coerceAtLeast(0.01f) > 0.03f) {
                    (widthPt * bmpRatio).coerceAtLeast(300f)
                } else storedHeight
            } else storedHeight
            return PagePreviewData(
                page.id, widthPt, heightPt,
                PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED,
                com.noteit.app.model.PaperColorPalette.normalizePaperColorHex(page.paperColorHex),
                latestContent, bmp, raster,
                pdfFile = resolvedPdfFile,
                pdfPageIndex = page.pdfPageIndex
            ).also { previews[position] = it }
        }
        ::lookup
    }
}

enum class PageRead(val showOverlay: Boolean) {
    LOADING(true), READY(false), REFRESHING(false), FAILED(true);

    /**
     * Only [FAILED] covers and blocks canvas input. [LOADING] stays non-blocking so users can
     * continue scrolling smoothly or begin writing immediately (strokes written during LOADING
     * are merged onto the decoded page once ready).
     */
    val blocksCanvas: Boolean get() = this == FAILED

    // A live revision can keep the last readable sheet on screen. Only READY allows
    // whole-page edits, so an older snapshot cannot overwrite the incoming revision.
    fun beginRead(samePage: Boolean): PageRead =
        if (samePage && this == READY) REFRESHING else LOADING
}

private const val LOADING_PILL_DELAY_MS = 180L

@Composable
internal fun PageReadOverlay(state: PageRead, onRetry: () -> Unit) {
    if (!state.showOverlay) return
    if (state.blocksCanvas) {
        // Hard read failure: block editing to protect persisted page data and offer Retry.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface.copy(alpha = .94f)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(16.dp)
            ) {
                Text("Couldn’t load this page. Editing is paused to protect your notes.")
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
        return
    }
    // Non-blocking subtle corner spinner shown only if decoding takes longer than LOADING_PILL_DELAY_MS.
    var showSpinner by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        delay(LOADING_PILL_DELAY_MS)
        showSpinner = true
    }
    if (!showSpinner) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        contentAlignment = Alignment.TopEnd
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
            shadowElevation = 4.dp
        ) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(8.dp)
                    .size(16.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

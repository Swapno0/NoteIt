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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.PagePreviewData
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperTemplate
import kotlin.math.abs

/** Decode neighboring sheets once per data change. Supports multiple distinct PDFs per notebook. */
@Composable
internal fun rememberPageLookup(
    container: AppContainer,
    pdfName: String?,
    pages: List<PageEntity>,
    index: Int,
    targetWidth: Int,
    prefetchVersion: Long = 0L,
    prefetchRadius: Int = 2,
    rasterAt: ((PageEntity) -> Bitmap?)? = null,
    content: (PageEntity) -> PageContent
): (Int) -> PagePreviewData? {
    val bitmaps = remember { mutableStateMapOf<Pair<String, Int>, Bitmap>() }
    val memoryTrimGen by container.memoryTrimGeneration.collectAsState()
    LaunchedEffect(memoryTrimGen) {
        if (memoryTrimGen > 0) {
            val currentPage = pages.getOrNull(index)
            val currentKey = currentPage?.let { p ->
                val fn = p.effectivePdfFileName(pdfName)
                val idx = p.pdfPageIndex
                if (fn != null && idx != null) fn to idx else null
            }
            if (currentKey != null) {
                bitmaps.keys.retainAll(setOf(currentKey))
            } else {
                bitmaps.clear()
            }
        }
    }
    val nearby = buildList {
        fun addAt(pos: Int) {
            val p = pages.getOrNull(pos) ?: return
            val fn = p.effectivePdfFileName(pdfName) ?: return
            val num = p.pdfPageIndex ?: return
            add(fn to num)
        }
        addAt(index)
        for (dist in 1..prefetchRadius.coerceAtLeast(0)) {
            addAt(index - dist)
            addAt(index + dist)
        }
    }
    var pdfBitmapVersion by remember(pdfName) { mutableLongStateOf(0L) }
    LaunchedEffect(nearby, targetWidth) {
        val nearbySet = nearby.toSet()
        bitmaps.keys.retainAll(nearbySet)
        for (key in nearby) {
            if (key !in bitmaps) {
                val file = container.noteRepository.pdfFile(key.first)
                container.pdfPageCache.renderPage(file, key.second, targetWidth)?.let {
                    bitmaps[key] = it
                    pdfBitmapVersion++
                }
            }
        }
    }
    // Keep the lookup reference stable across scroll-driven index changes so mid-fling seam
    // crossings do not wipe preview entries or trigger redundant setPages() churn.
    return remember(pages, pdfName, content, rasterAt, pdfBitmapVersion) {
        val previews = mutableMapOf<Int, PagePreviewData>()
        fun lookup(position: Int): PagePreviewData? {
            val page = pages.getOrNull(position) ?: return null
            val latestContent = content(page)
            val resolvedPdf = page.effectivePdfFileName(pdfName)
            val bmp = if (resolvedPdf != null && page.pdfPageIndex != null) {
                bitmaps[resolvedPdf to page.pdfPageIndex]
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
            val resolvedPdfFile = resolvedPdf?.let { container.noteRepository.pdfFile(it) }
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

package com.noteit.app.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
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
    LaunchedEffect(nearby, targetWidth) {
        val nearbySet = nearby.toSet()
        bitmaps.keys.retainAll(nearbySet)
        for (key in nearby) {
            if (key !in bitmaps) {
                val file = container.noteRepository.pdfFile(key.first)
                container.pdfPageCache.renderPage(file, key.second, targetWidth)?.let { bitmaps[key] = it }
            }
        }
    }
    val loaded = bitmaps.toMap()
    return remember(pages, pdfName, index, loaded, prefetchVersion, content) {
        val previews = mutableMapOf<Int, PagePreviewData>()
        fun lookup(position: Int): PagePreviewData? {
            val page = pages.getOrNull(position) ?: return null
            val latestContent = content(page)
            val existing = previews[position]
            if (existing != null && existing.pageId == page.id) {
                return if (existing.content === latestContent) {
                    existing
                } else {
                    existing.copy(content = latestContent).also { previews[position] = it }
                }
            }
            val resolvedPdf = page.effectivePdfFileName(pdfName)
            val bmp = if (resolvedPdf != null && page.pdfPageIndex != null) {
                loaded[resolvedPdf to page.pdfPageIndex]
            } else null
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
                page.paperColorHex, latestContent, bmp
            ).also { previews[position] = it }
        }
        ::lookup
    }
}

enum class PageRead(val showOverlay: Boolean) {
    LOADING(true), READY(false), REFRESHING(false), FAILED(true);

    // A live revision can keep the last readable sheet on screen. Only READY allows
    // whole-page edits, so an older snapshot cannot overwrite the incoming revision.
    fun beginRead(samePage: Boolean): PageRead =
        if (samePage && this == READY) REFRESHING else LOADING
}

@Composable
internal fun PageReadOverlay(state: PageRead, onRetry: () -> Unit) {
    if (!state.showOverlay) return
    // A placeholder must never become an editable blank page.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = .94f)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(16.dp)
        ) {
            if (state == PageRead.LOADING) {
                CircularProgressIndicator()
            } else {
                Text("Couldn’t load this page. Editing is paused to protect your notes.")
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

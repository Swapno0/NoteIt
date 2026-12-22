package com.noteit.app.ui.editor

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.ink.PagePreviewData
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperTemplate
import kotlin.math.abs

/** Decode neighboring sheets once per data change. Keep PDF rendering off the drawing thread. */
@Composable
internal fun rememberPageLookup(
    container: AppContainer,
    pdfName: String?,
    pages: List<PageEntity>,
    index: Int,
    targetWidth: Int,
    prefetchVersion: Long = 0L,
    content: (PageEntity) -> PageContent
): (Int) -> PagePreviewData? {
    val bitmaps = remember(pdfName) { mutableStateMapOf<Int, Bitmap>() }
    val nearby = listOf(index, index - 1, index + 1, index - 2, index + 2, index - 3, index + 3)
        .mapNotNull { pages.getOrNull(it)?.pdfPageIndex }
    LaunchedEffect(pdfName, nearby) {
        if (pdfName == null) return@LaunchedEffect
        bitmaps.keys.retainAll(nearby.toSet())
        val file = container.noteRepository.pdfFile(pdfName)
        for (number in nearby) {
            if (number !in bitmaps) {
                container.pdfPageCache.renderPage(file, number, targetWidth)?.let { bitmaps[number] = it }
            }
        }
    }
    val loaded = bitmaps.toMap()
    return remember(pages, index, loaded, prefetchVersion, content) {
        val previews = mutableMapOf<Int, PagePreviewData>()
        fun lookup(position: Int): PagePreviewData? {
            val page = pages.getOrNull(position) ?: return null
            return previews.getOrPut(position) {
                val bmp = loaded[page.pdfPageIndex]
                val widthPt = page.widthPt.coerceAtLeast(300f)
                val storedHeight = page.heightPt.coerceAtLeast(300f)
                val heightPt = if (bmp != null && !bmp.isRecycled) {
                    val bmpRatio = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                    val storedRatio = storedHeight / widthPt
                    if (abs(bmpRatio - storedRatio) / storedRatio.coerceAtLeast(0.01f) > 0.03f) {
                        (widthPt * bmpRatio).coerceAtLeast(300f)
                    } else storedHeight
                } else storedHeight
                PagePreviewData(
                    page.id, widthPt, heightPt,
                    PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED,
                    page.paperColorHex, content(page), bmp
                )
            }
        }
        ::lookup
    }
}

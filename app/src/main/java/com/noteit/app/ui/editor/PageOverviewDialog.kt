package com.noteit.app.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.PageRasterKey
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.pdf.PdfDarkModeFilter
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Composable
fun PageOverviewDialog(
    container: AppContainer,
    notebookPdfFileName: String?,
    pages: List<PageEntity>,
    currentPageIndex: Int,
    onDismiss: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onAddPage: () -> Unit,
    onInsertPdf: () -> Unit,
    onDuplicatePage: (String) -> Unit,
    onDeletePage: (String) -> Unit,
    onMovePage: (from: Int, to: Int) -> Unit,
    notebookTitle: String? = null,
    pdfDarkMode: Boolean = false,
    onOpenPdfOutline: (() -> Unit)? = null
) {
    val gridState = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    val thumbSemaphore = remember { Semaphore(2) }
    val themeFontTag by ThemeTypefaces.fontTagFlow.collectAsState()
    val latestPages by rememberUpdatedState(pages)
    val latestOnMovePage by rememberUpdatedState(onMovePage)

    var localPages by remember { mutableStateOf(pages) }
    var draggingPageId by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableStateOf<Int?>(null) }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var lastPointerY by remember { mutableFloatStateOf(0f) }
    var confirmDeletePage by remember { mutableStateOf<Pair<Int, String>?>(null) }

    LaunchedEffect(pages, draggingPageId) {
        if (draggingPageId == null) {
            localPages = pages
        }
    }

    // Auto-scroll smoothly when dragging a card near the top or bottom edges of the grid.
    LaunchedEffect(draggingPageId) {
        if (draggingPageId == null) return@LaunchedEffect
        while (draggingPageId != null) {
            val info = gridState.layoutInfo
            val viewH = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val edge = (viewH * 0.14f).coerceIn(56f, 120f)
            val delta = when {
                lastPointerY < info.viewportStartOffset + edge -> -18f
                lastPointerY > info.viewportEndOffset - edge -> 18f
                else -> 0f
            }
            if (delta != 0f) {
                val scrolled = gridState.scrollBy(delta)
                if (scrolled != 0f) {
                    dragOffset = Offset(dragOffset.x, dragOffset.y + scrolled)
                }
            }
            delay(16L)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Pages (${localPages.size})",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            if (!notebookTitle.isNullOrBlank()) {
                                "$notebookTitle · Long-press and drag any page to reorder"
                            } else {
                                "Long-press and drag any page to reorder"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (onOpenPdfOutline != null) {
                        IconButton(onClick = {
                            onDismiss()
                            onOpenPdfOutline()
                        }) {
                            Icon(
                                Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = "Table of Contents"
                            )
                        }
                    }
                    BookmarkListButton(pages, container.noteRepository) { index ->
                        onSelectPage(index)
                        onDismiss()
                    }
                    OutlinedButton(
                        onClick = onInsertPdf,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("PDF")
                    }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = onAddPage,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Page")
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(Modifier.height(12.dp))

                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 132.dp),
                    contentPadding = PaddingValues(6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .pointerInput(Unit) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { downOffset ->
                                    lastPointerY = downOffset.y
                                    val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                        downOffset.x >= item.offset.x &&
                                            downOffset.x <= item.offset.x + item.size.width &&
                                            downOffset.y >= item.offset.y &&
                                            downOffset.y <= item.offset.y + item.size.height
                                    } ?: return@detectDragGesturesAfterLongPress
                                    val page = localPages.getOrNull(hit.index) ?: return@detectDragGesturesAfterLongPress
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    draggingPageId = page.id
                                    dragStartIndex = hit.index
                                    draggingIndex = hit.index
                                    dragOffset = Offset.Zero
                                },
                                onDrag = { change, dragAmount ->
                                    if (draggingPageId == null) return@detectDragGesturesAfterLongPress
                                    change.consume()
                                    lastPointerY = change.position.y
                                    dragOffset += dragAmount

                                    val curIdx = draggingIndex ?: return@detectDragGesturesAfterLongPress
                                    val curItem = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == curIdx }
                                        ?: return@detectDragGesturesAfterLongPress
                                    val centerX = curItem.offset.x + curItem.size.width * 0.5f + dragOffset.x
                                    val centerY = curItem.offset.y + curItem.size.height * 0.5f + dragOffset.y

                                    val target = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                        item.index != curIdx &&
                                            centerX >= item.offset.x &&
                                            centerX <= item.offset.x + item.size.width &&
                                            centerY >= item.offset.y &&
                                            centerY <= item.offset.y + item.size.height
                                    }
                                    if (target != null && target.index in localPages.indices) {
                                        val mutable = localPages.toMutableList()
                                        val moved = mutable.removeAt(curIdx)
                                        mutable.add(target.index, moved)
                                        localPages = mutable
                                        // Keep the dragged card seamlessly under the finger after swapping grid slots.
                                        dragOffset = Offset(
                                            dragOffset.x + (curItem.offset.x - target.offset.x),
                                            dragOffset.y + (curItem.offset.y - target.offset.y)
                                        )
                                        draggingIndex = target.index
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                },
                                onDragEnd = {
                                    val start = dragStartIndex
                                    val end = draggingIndex
                                    draggingPageId = null
                                    dragStartIndex = null
                                    draggingIndex = null
                                    dragOffset = Offset.Zero
                                    if (start != null && end != null && start != end) {
                                        latestOnMovePage(start, end)
                                    } else {
                                        localPages = latestPages
                                    }
                                },
                                onDragCancel = {
                                    draggingPageId = null
                                    dragStartIndex = null
                                    draggingIndex = null
                                    dragOffset = Offset.Zero
                                    localPages = latestPages
                                }
                            )
                        }
                ) {
                    itemsIndexed(localPages, key = { _, p -> p.id }) { idx, page ->
                        val isDragged = page.id == draggingPageId
                        val isCurrent = page.id == pages.getOrNull(currentPageIndex)?.id
                        val pdfFileName = page.effectivePdfFileName(notebookPdfFileName)
                        val pdfPageNum = page.pdfPageIndex
                        val isPdfPage = pdfFileName != null && pdfPageNum != null
                        val paperColor = parseHexColor(
                            PaperColorPalette.normalizePaperColorHex(page.paperColorHex)
                        )
                        val tpl = remember(page.template) {
                            PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED
                        }
                        val thumbKey = remember(
                            page.id,
                            page.contentJson,
                            tpl,
                            page.paperColorHex,
                            page.widthPt,
                            page.heightPt,
                            isPdfPage,
                            themeFontTag
                        ) {
                            if (isPdfPage) null
                            else PageRasterKey.create(
                                pageId = page.id,
                                contentStamp = page.contentJson,
                                template = tpl,
                                paperColorHex = page.paperColorHex,
                                widthPt = page.widthPt,
                                heightPt = page.heightPt,
                                targetWidthPx = 260,
                                syncedBlocksHash = 0,
                                themeFontTag = themeFontTag
                            )
                        }

                        var thumbBitmap by remember(page.id, pdfFileName, pdfPageNum, thumbKey) {
                            mutableStateOf<Bitmap?>(
                                thumbKey?.let { container.pageRasterCache.getMemoryCached(it) }
                            )
                        }
                        if (isPdfPage) {
                            LaunchedEffect(pdfFileName, pdfPageNum) {
                                val file = container.noteRepository.pdfFile(pdfFileName!!)
                                thumbBitmap = container.pdfPageCache.renderPage(file, pdfPageNum!!, targetWidthPx = 260)
                            }
                        } else if (thumbKey != null) {
                            LaunchedEffect(thumbKey) {
                                if (thumbBitmap == null) {
                                    thumbBitmap = withContext(Dispatchers.IO) {
                                        container.pageRasterCache.loadFromDisk(thumbKey)
                                            ?: thumbSemaphore.withPermit {
                                                val content = container.getSharedPageContent(page.id, page.contentJson)
                                                    ?: if (page.contentJson.isNotEmpty() && page.contentJson != "{}") {
                                                        PageContentSerializer.decodeOrNull(page.contentJson) ?: PageContent()
                                                    } else {
                                                        PageContent()
                                                    }
                                                container.pageRasterCache.renderAndCache(
                                                    key = thumbKey,
                                                    content = content,
                                                    imageDir = container.noteRepository.imageDir,
                                                    persistToDisk = true,
                                                    storeInMemory = true
                                                )
                                            }
                                    }
                                }
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .zIndex(if (isDragged) 10f else 0f)
                                .graphicsLayer {
                                    if (isDragged) {
                                        translationX = dragOffset.x
                                        translationY = dragOffset.y
                                        scaleX = 1.05f
                                        scaleY = 1.05f
                                        shadowElevation = 14f
                                    }
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.74f)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(if (thumbBitmap != null) Color.White else paperColor)
                                    .border(
                                        width = if (isDragged || isCurrent) 3.dp else 1.dp,
                                        color = if (isDragged || isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        shape = MaterialTheme.shapes.small
                                    )
                                    .clickable(enabled = draggingPageId == null) {
                                        onSelectPage(idx)
                                        onDismiss()
                                    }
                            ) {
                                val bmp = thumbBitmap
                                if (bmp != null && !bmp.isRecycled) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = if (isPdfPage) "PDF page ${idx + 1}" else "Page ${idx + 1} preview",
                                        contentScale = ContentScale.Crop,
                                        colorFilter = if (isPdfPage && pdfDarkMode) PdfDarkModeFilter.composeColorFilter else null,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                                    shape = MaterialTheme.shapes.extraSmall,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)) {
                                        Text(
                                            if (pdfPageNum != null) "PDF" else page.template,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (page.strokeCount > 0) {
                                            Text(
                                                "${page.strokeCount} strokes",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    color = if (isCurrent || isDragged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                    shape = MaterialTheme.shapes.extraSmall,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                ) {
                                    Text(
                                        "${idx + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isCurrent || isDragged) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PageBookmarkButton(page, container.noteRepository, Modifier.size(30.dp))
                                IconButton(
                                    enabled = draggingPageId == null,
                                    onClick = { onDuplicatePage(page.id) },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    enabled = draggingPageId == null && localPages.size > 1,
                                    onClick = { confirmDeletePage = (idx + 1) to page.id },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDeletePage?.let { (pageNum, pageId) ->
        ConfirmDeleteDialog(
            title = "Delete Page $pageNum?",
            message = "Delete Page $pageNum? All handwriting, images, and blocks on this page will be removed.",
            onConfirm = {
                onDeletePage(pageId)
                confirmDeletePage = null
            },
            onDismiss = { confirmDeletePage = null }
        )
    }
}

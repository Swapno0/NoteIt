package com.noteit.app.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.PagePress
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.pdf.PdfNavigationHelper
import com.noteit.app.pdf.PdfOutlineEntry
import com.noteit.app.pdf.PdfPageLinkTarget
import com.noteit.app.pdf.PdfTextOverlay
import com.noteit.app.pdf.PdfTextService
import com.noteit.app.pdf.PdfTextService.DragSelectionMode
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.roundToInt

private const val MAX_BATCH_BOOKMARKS = 64
private const val MAX_SECONDARY_SEARCH_RECTS = 128

internal val PDF_HIGHLIGHT_SWATCHES = listOf(
    0xFFFFCA28L, // Yellow
    0xFF4ADE80L, // Green
    0xFF60A5FAL, // Blue
    0xFFF472B6L, // Pink
    0xFFFB923CL  // Orange
)

internal const val PDF_UNDERLINE_DEFAULT_COLOR = 0xFFDC2626L

internal data class BatchBookmark(
    val cursor: PdfTextService.Cursor,
    val globalStartIndex: Int
)

internal fun computeSelectionMenuOffset(
    anchorLeft: Float,
    anchorTop: Float,
    anchorRight: Float,
    anchorBottom: Float,
    menuWidth: Int,
    menuHeight: Int,
    containerWidth: Int,
    containerHeight: Int,
    gapPx: Int,
    bottomClearancePx: Int,
    edgePadPx: Int = 8
): Pair<Int, Int> {
    val maxX = (containerWidth - menuWidth - edgePadPx).coerceAtLeast(edgePadPx)
    val maxY = (containerHeight - menuHeight - edgePadPx).coerceAtLeast(edgePadPx)
    val desiredX = ((anchorLeft + anchorRight) * 0.5f - menuWidth * 0.5f).roundToInt()
    val x = desiredX.coerceIn(edgePadPx, maxX)
    val aboveY = (anchorTop - gapPx - menuHeight).roundToInt()
    val belowY = (anchorBottom + bottomClearancePx).roundToInt()
    val y = if (aboveY >= edgePadPx) aboveY else belowY.coerceIn(edgePadPx, maxY)
    return x to y
}

internal class PdfTextTools(
    private val service: PdfTextService,
    private val scope: CoroutineScope
) {
    private data class PendingDrag(
        val mode: DragSelectionMode,
        val normX: Float,
        val normY: Float
    )

    var pages: List<PageEntity> = emptyList()
    var fallback: String? = null
    var onNavigate: (Int) -> Unit = {}

    // Snapshot state so Strong Skipping Mode always recomposes search buttons when pages load asynchronously.
    var hasPdfPages by mutableStateOf(false)

    // Search state (holds only ONE bounded batch of <= 50 matches in RAM at a time).
    var searchOpen by mutableStateOf(false)
    var query by mutableStateOf("")
    var matchCase by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var hasSearched by mutableStateOf(false)
    var progress by mutableIntStateOf(0)
    var results by mutableStateOf<List<PdfTextService.Match>>(emptyList())
    var activeMatchIndex by mutableIntStateOf(-1)
    var nextCursor by mutableStateOf<PdfTextService.Cursor?>(null)
    var showResultsList by mutableStateOf(false)
    var batchGlobalOffset by mutableIntStateOf(0)
    private var currentBatchCursor = PdfTextService.Cursor()
    private val previousBatches = ArrayDeque<BatchBookmark>()

    // Selection state
    var selection by mutableStateOf<PdfTextService.Selection?>(null)
    var isDraggingSelection by mutableStateOf(false)
    var selectionAnchorRect by mutableStateOf<RectF?>(null)
    var highlightColorArgb by mutableLongStateOf(PDF_HIGHLIGHT_SWATCHES.first())
    var error by mutableStateOf<String?>(null)

    private var holdAnchorStart = 0
    private var holdAnchorEnd = 0
    private var dragFixedIndex = 0
    private var dragIsFixedEnd = false
    private var activeHandleDragIsStart: Boolean? = null
    private var pendingDragTarget: PendingDrag? = null

    private var searchJob: Job? = null
    private var holdJob: Job? = null
    private var dragJob: Job? = null
    private var searchGeneration = 0

    // TOC outline state
    var outlineOpen by mutableStateOf(false)
    var outlineLoading by mutableStateOf(false)
    var outlineEntries by mutableStateOf<List<PdfOutlineEntry>>(emptyList())
    private var outlineLoadedSignature: String? = null
    private var outlineJob: Job? = null

    // Clickable PDF links & jump-back state
    var pendingExternalUrl by mutableStateOf<String?>(null)
    var jumpBackPageIndex by mutableStateOf<Int?>(null)
    private var jumpBackJob: Job? = null
    private val loadedPageLinks = LinkedHashMap<String, List<PdfPageLinkTarget>>()
    private var linkPrefetchJob: Job? = null
    private var linkTapJob: Job? = null

    val overlay: PdfTextOverlay?
        get() {
            val sel = selection
            if (sel != null) {
                return PdfTextOverlay(
                    pageId = sel.page.id,
                    rectangles = sel.rects,
                    isSelection = true
                )
            }
            if (searchOpen && activeMatchIndex in results.indices) {
                val active = results[activeMatchIndex]
                val secondary = ArrayList<RectF>()
                for (i in results.indices) {
                    if (i == activeMatchIndex) continue
                    val match = results[i]
                    if (match.pageId == active.pageId) {
                        for (rect in match.rects) {
                            if (secondary.size >= MAX_SECONDARY_SEARCH_RECTS) break
                            secondary.add(rect)
                        }
                    }
                    if (secondary.size >= MAX_SECONDARY_SEARCH_RECTS) break
                }
                return PdfTextOverlay(
                    pageId = active.pageId,
                    rectangles = active.rects,
                    secondaryRectangles = secondary,
                    isSelection = false
                )
            }
            return null
        }

    fun cancelSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        busy = false
    }

    fun cancelAll() {
        cancelSearch()
        holdJob?.cancel()
        holdJob = null
        dragJob?.cancel()
        dragJob = null
        outlineJob?.cancel()
        outlineJob = null
        linkPrefetchJob?.cancel()
        linkPrefetchJob = null
        linkTapJob?.cancel()
        linkTapJob = null
        jumpBackJob?.cancel()
        jumpBackJob = null
        loadedPageLinks.clear()
        pendingDragTarget = null
        service.closeSelectionSession()
    }

    fun openOutline() {
        clearSelection()
        outlineOpen = true
        val signature = buildString {
            append(pages.size).append('|').append(fallback.orEmpty()).append('|')
            pages.mapNotNull { it.effectivePdfFileName(fallback) }.distinct().forEach { append(it).append(',') }
        }
        if (outlineLoadedSignature == signature && outlineEntries.isNotEmpty()) {
            return
        }
        outlineJob?.cancel()
        outlineLoading = true
        val snapshot = pages
        val source = fallback
        outlineJob = scope.launch {
            try {
                val loaded = service.loadOutline(snapshot, source)
                ensureActive()
                outlineEntries = loaded
                outlineLoadedSignature = signature
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                outlineEntries = emptyList()
            } finally {
                outlineLoading = false
            }
        }
    }

    fun closeOutline() {
        outlineOpen = false
    }

    fun handlePageTap(
        pageId: String,
        normX: Float,
        normY: Float,
        currentNotebookPageIndex: Int
    ) {
        val page = pages.firstOrNull { it.id == pageId } ?: return
        val pdfName = page.effectivePdfFileName(fallback) ?: return
        val cached = synchronized(loadedPageLinks) { loadedPageLinks[pageId] }
        if (cached != null) {
            dispatchLinkHit(cached, pdfName, normX, normY, currentNotebookPageIndex)
            return
        }
        linkTapJob?.cancel()
        val source = fallback
        linkTapJob = scope.launch {
            val loaded = runCatching { service.loadPageLinks(page, source) }.getOrDefault(emptyList())
            ensureActive()
            cachePageLinks(pageId, loaded)
            dispatchLinkHit(loaded, pdfName, normX, normY, currentNotebookPageIndex)
        }
    }

    private fun dispatchLinkHit(
        links: List<PdfPageLinkTarget>,
        pdfName: String,
        normX: Float,
        normY: Float,
        currentNotebookPageIndex: Int
    ) {
        val hit = PdfNavigationHelper.hitTestPdfLink(links, normX, normY) ?: return
        val destPdfIdx = hit.destPdfPageIndex
        if (destPdfIdx != null) {
            val targetIdx = PdfNavigationHelper.mapPdfPageToNotebookIndex(
                pages = pages,
                fallbackPdfFileName = fallback,
                pdfFileName = pdfName,
                pdfPageIndex = destPdfIdx
            )
            if (targetIdx != null && targetIdx != currentNotebookPageIndex) {
                jumpBackPageIndex = currentNotebookPageIndex
                jumpBackJob?.cancel()
                jumpBackJob = scope.launch {
                    delay(10_000L)
                    jumpBackPageIndex = null
                }
                onNavigate(targetIdx)
            }
        } else if (hit.uri != null) {
            pendingExternalUrl = hit.uri
        }
    }

    fun consumeJumpBack() {
        val target = jumpBackPageIndex ?: return
        jumpBackJob?.cancel()
        jumpBackJob = null
        jumpBackPageIndex = null
        onNavigate(target)
    }

    fun dismissJumpBack() {
        jumpBackJob?.cancel()
        jumpBackJob = null
        jumpBackPageIndex = null
    }

    private fun cachePageLinks(pageId: String, links: List<PdfPageLinkTarget>) {
        synchronized(loadedPageLinks) {
            loadedPageLinks.remove(pageId)
            loadedPageLinks[pageId] = links
            while (loadedPageLinks.size > 8) {
                val eldest = loadedPageLinks.entries.iterator()
                if (!eldest.hasNext()) break
                eldest.next()
                eldest.remove()
            }
        }
    }

    fun openSearch(initialQuery: String? = null) {
        clearSelection()
        searchOpen = true
        if (!initialQuery.isNullOrBlank()) {
            query = initialQuery.take(200)
            search()
        }
    }

    fun closeSearch() {
        cancelSearch()
        searchOpen = false
        results = emptyList()
        previousBatches.clear()
        nextCursor = null
        activeMatchIndex = -1
        batchGlobalOffset = 0
        currentBatchCursor = PdfTextService.Cursor()
        hasSearched = false
        progress = 0
        showResultsList = false
    }

    fun onQueryChanged(newQuery: String) {
        val trimmed = newQuery.take(200)
        if (trimmed == query) return
        cancelSearch()
        query = trimmed
        results = emptyList()
        previousBatches.clear()
        nextCursor = null
        activeMatchIndex = -1
        batchGlobalOffset = 0
        currentBatchCursor = PdfTextService.Cursor()
        hasSearched = false
        progress = 0
        showResultsList = false
    }

    fun toggleMatchCase() {
        matchCase = !matchCase
        if (query.isNotBlank()) {
            search()
        }
    }

    fun search(
        fromCursor: PdfTextService.Cursor = PdfTextService.Cursor(),
        globalOffset: Int = 0,
        pushCurrentToHistory: Boolean = false,
        selectLastMatch: Boolean = false
    ) {
        cancelSearch()
        if (query.isBlank()) return
        clearSelection()
        if (pushCurrentToHistory) {
            if (previousBatches.size >= MAX_BATCH_BOOKMARKS) {
                previousBatches.removeFirst()
            }
            previousBatches.addLast(BatchBookmark(currentBatchCursor, batchGlobalOffset))
        } else if (fromCursor.page == 0 && fromCursor.character == 0 && globalOffset == 0) {
            previousBatches.clear()
        }
        val thisGeneration = searchGeneration
        val searchQuery = query
        val isMatchCase = matchCase
        val snapshot = pages
        val source = fallback
        var cursor = fromCursor
        results = emptyList()
        activeMatchIndex = -1
        error = null
        busy = true
        hasSearched = true
        searchJob = scope.launch {
            try {
                var batchStartCursor = cursor
                while (true) {
                    batchStartCursor = cursor
                    val batch = service.search(snapshot, source, searchQuery, cursor, isMatchCase)
                    ensureActive()
                    progress = batch.scanned
                    nextCursor = batch.next
                    if (batch.matches.isNotEmpty() || batch.next == null) {
                        currentBatchCursor = batchStartCursor
                        batchGlobalOffset = globalOffset
                        results = batch.matches
                        if (batch.matches.isNotEmpty()) {
                            val idx = if (selectLastMatch) batch.matches.lastIndex else 0
                            activeMatchIndex = idx
                            onNavigate(batch.matches[idx].pageIndex)
                        }
                        break
                    }
                    cursor = batch.next
                    yield()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Could not search PDF: ${e.message}"
            } finally {
                if (searchGeneration == thisGeneration) {
                    busy = false
                }
            }
        }
    }

    fun selectMatch(index: Int) {
        if (index !in results.indices) return
        activeMatchIndex = index
        showResultsList = false
        onNavigate(results[index].pageIndex)
    }

    fun nextMatch() {
        if (busy || results.isEmpty()) return
        if (activeMatchIndex < results.lastIndex) {
            activeMatchIndex++
            onNavigate(results[activeMatchIndex].pageIndex)
        } else {
            val next = nextCursor
            if (next != null) {
                search(
                    fromCursor = next,
                    globalOffset = batchGlobalOffset + results.size,
                    pushCurrentToHistory = true,
                    selectLastMatch = false
                )
            } else if (previousBatches.isEmpty()) {
                activeMatchIndex = 0
                onNavigate(results[0].pageIndex)
            } else {
                search(
                    fromCursor = PdfTextService.Cursor(),
                    globalOffset = 0,
                    pushCurrentToHistory = false,
                    selectLastMatch = false
                )
            }
        }
    }

    fun prevMatch() {
        if (busy || results.isEmpty()) return
        if (activeMatchIndex > 0) {
            activeMatchIndex--
            onNavigate(results[activeMatchIndex].pageIndex)
        } else if (previousBatches.isNotEmpty()) {
            val prev = previousBatches.removeLast()
            search(
                fromCursor = prev.cursor,
                globalOffset = prev.globalStartIndex,
                pushCurrentToHistory = false,
                selectLastMatch = true
            )
        } else if (nextCursor == null) {
            activeMatchIndex = results.lastIndex
            onNavigate(results[activeMatchIndex].pageIndex)
        }
    }

    fun loadNextBatch() {
        val next = nextCursor ?: return
        search(
            fromCursor = next,
            globalOffset = batchGlobalOffset + results.size,
            pushCurrentToHistory = true,
            selectLastMatch = false
        )
    }

    fun hold(press: PagePress, fallbackAction: () -> Unit) {
        val page = pages.firstOrNull { it.id == press.pageId }
        if (page?.effectivePdfFileName(fallback) == null) {
            fallbackAction()
            return
        }
        holdJob?.cancel()
        dragJob?.cancel()
        dragJob = null
        pendingDragTarget = null
        activeHandleDragIsStart = null
        selection = null
        selectionAnchorRect = null
        isDraggingSelection = false
        val normX = (press.x / page.widthPt).coerceIn(0f, 1f)
        val normY = (press.y / page.heightPt).coerceIn(0f, 1f)
        holdJob = scope.launch {
            try {
                val picked = service.startSelection(page, fallback, normX, normY)
                ensureActive()
                if (picked == null || picked.text.isBlank()) {
                    pendingDragTarget = null
                    isDraggingSelection = false
                    fallbackAction()
                } else {
                    selection = picked
                    holdAnchorStart = picked.start
                    holdAnchorEnd = picked.end
                    if (pendingDragTarget != null) {
                        drainDragQueue()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingDragTarget = null
                isDraggingSelection = false
                error = "Could not select PDF text: ${e.message}"
                fallbackAction()
            }
        }
    }

    fun onLongPressDrag(normX: Float, normY: Float) {
        if (selection == null && holdJob?.isActive != true) return
        pendingDragTarget = PendingDrag(DragSelectionMode.LONG_PRESS_DRAG, normX, normY)
        if (selection != null) {
            drainDragQueue()
        }
    }

    fun onHandleDrag(isStartHandle: Boolean, normX: Float, normY: Float) {
        val cur = selection ?: return
        if (activeHandleDragIsStart != isStartHandle) {
            activeHandleDragIsStart = isStartHandle
            dragFixedIndex = if (isStartHandle) cur.end else cur.start
            dragIsFixedEnd = isStartHandle
        }
        pendingDragTarget = PendingDrag(
            mode = if (isStartHandle) DragSelectionMode.START_HANDLE else DragSelectionMode.END_HANDLE,
            normX = normX,
            normY = normY
        )
        drainDragQueue()
    }

    fun onDragStateChanged(dragging: Boolean) {
        isDraggingSelection = dragging
        if (!dragging) {
            activeHandleDragIsStart = null
        }
    }

    private fun drainDragQueue() {
        if (dragJob?.isActive == true) return
        dragJob = scope.launch {
            try {
                while (true) {
                    val target = pendingDragTarget ?: break
                    pendingDragTarget = null
                    val current = selection ?: break
                    val (fixedStart, fixedEnd) = when (target.mode) {
                        DragSelectionMode.LONG_PRESS_DRAG -> holdAnchorStart to holdAnchorEnd
                        DragSelectionMode.START_HANDLE -> current.start to dragFixedIndex
                        DragSelectionMode.END_HANDLE -> dragFixedIndex to current.end
                    }
                    val updated = service.updateSelectionRange(
                        pageEntity = current.page,
                        fallback = fallback,
                        fixedStart = fixedStart,
                        fixedEnd = fixedEnd,
                        mode = target.mode,
                        normX = target.normX,
                        normY = target.normY
                    )
                    ensureActive()
                    if (updated != null && updated.rects.isNotEmpty()) {
                        selection = updated
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previous valid selection without interrupting drag UX.
            } finally {
                dragJob = null
            }
        }
    }

    fun clearSelection() {
        holdJob?.cancel()
        holdJob = null
        dragJob?.cancel()
        dragJob = null
        pendingDragTarget = null
        activeHandleDragIsStart = null
        isDraggingSelection = false
        selection = null
        selectionAnchorRect = null
        service.closeSelectionSession()
    }

    fun onActivePageChanged(pageId: String?) {
        if (selection != null && selection?.page?.id != pageId) {
            clearSelection()
        }
        if (pageId == null) return
        val page = pages.firstOrNull { it.id == pageId } ?: return
        if (page.effectivePdfFileName(fallback) == null) return
        val alreadyLoaded = synchronized(loadedPageLinks) { loadedPageLinks.containsKey(pageId) }
        if (alreadyLoaded) return
        linkPrefetchJob?.cancel()
        val source = fallback
        linkPrefetchJob = scope.launch {
            val loaded = runCatching { service.loadPageLinks(page, source) }.getOrNull() ?: return@launch
            ensureActive()
            cachePageLinks(pageId, loaded)
        }
    }
}

@Composable
internal fun rememberPdfTextTools(
    container: AppContainer,
    key: Any,
    pages: List<PageEntity>,
    fallback: String?,
    onNavigate: (Int) -> Unit
): PdfTextTools {
    val scope = rememberCoroutineScope()
    val tools = remember(key) { PdfTextTools(container.pdfTextService, scope) }
    tools.pages = pages
    tools.fallback = fallback
    tools.onNavigate = onNavigate
    val hasPdf = remember(pages, fallback) {
        pages.any { it.effectivePdfFileName(fallback) != null }
    }
    tools.hasPdfPages = hasPdf
    DisposableEffect(tools) {
        onDispose { tools.cancelAll() }
    }
    return tools
}


internal fun PdfTextService.Selection.highlight(
    content: PageContent,
    colorArgb: Long = PDF_HIGHLIGHT_SWATCHES.first()
): PageContent {
    val strokes = rects.filter { (it.right - it.left) > 0f && (it.bottom - it.top) > 0f }.map { rect ->
        val y = ((rect.top + rect.bottom) * 0.5f) * page.heightPt
        val heightPt = ((rect.bottom - rect.top) * page.heightPt).coerceAtLeast(1f)
        InkStroke(
            id = UUID.randomUUID().toString(),
            toolType = ToolType.HIGHLIGHTER,
            colorArgb = colorArgb,
            strokeWidth = heightPt,
            opacity = 0.35f,
            points = listOf(
                StrokePoint(rect.left * page.widthPt, y),
                StrokePoint(rect.right * page.widthPt, y)
            )
        )
    }
    return if (strokes.isEmpty()) content else content.copy(strokes = content.strokes + strokes)
}

internal fun PdfTextService.Selection.underline(
    content: PageContent,
    colorArgb: Long = PDF_UNDERLINE_DEFAULT_COLOR
): PageContent {
    val strokes = rects.filter { (it.right - it.left) > 0f && (it.bottom - it.top) > 0f }.map { rect ->
        val heightPt = ((rect.bottom - rect.top) * page.heightPt).coerceAtLeast(1f)
        val strokeWidth = (heightPt * 0.14f).coerceIn(1.5f, 3.5f)
        val y = (rect.bottom * page.heightPt - strokeWidth * 0.5f).coerceIn(0f, page.heightPt)
        InkStroke(
            id = UUID.randomUUID().toString(),
            toolType = ToolType.BALLPOINT,
            colorArgb = colorArgb,
            strokeWidth = strokeWidth,
            opacity = 0.92f,
            points = listOf(
                StrokePoint(rect.left * page.widthPt, y),
                StrokePoint(rect.right * page.widthPt, y)
            )
        )
    }
    return if (strokes.isEmpty()) content else content.copy(strokes = content.strokes + strokes)
}

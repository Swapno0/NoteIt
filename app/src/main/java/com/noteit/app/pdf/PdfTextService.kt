package com.noteit.app.pdf

import android.content.Context
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import io.legere.pdfiumandroid.FindFlags
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPage
import io.legere.pdfiumandroid.PdfTextPage
import io.legere.pdfiumandroid.PdfiumCore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

internal const val MAX_SELECTION_CHARS = 8192
internal const val MAX_WORD_CHARS = 4096

internal fun computeWordAnchorDragRange(
    wordStart: Int,
    wordEnd: Int,
    charIndex: Int,
    charCount: Int
): IntRange {
    if (charCount <= 0) return 0 until 0
    val safeStart = wordStart.coerceIn(0, charCount - 1)
    val safeEnd = wordEnd.coerceIn(safeStart + 1, charCount)
    val idx = charIndex.coerceIn(0, charCount - 1)
    val rawStart: Int
    val rawEnd: Int
    when {
        idx < safeStart -> {
            rawEnd = safeEnd
            rawStart = idx.coerceAtLeast((rawEnd - MAX_SELECTION_CHARS).coerceAtLeast(0))
        }
        idx >= safeEnd -> {
            rawStart = safeStart
            rawEnd = (idx + 1).coerceAtMost(charCount).coerceAtMost(rawStart + MAX_SELECTION_CHARS)
        }
        else -> {
            rawStart = safeStart
            rawEnd = safeEnd.coerceAtMost(safeStart + MAX_SELECTION_CHARS)
        }
    }
    return rawStart until rawEnd
}

internal fun computeHandleDragRange(
    fixedIndex: Int,
    isFixedEnd: Boolean,
    charIndex: Int,
    charCount: Int
): IntRange {
    if (charCount <= 0) return 0 until 0
    val idx = charIndex.coerceIn(0, charCount - 1)
    return if (isFixedEnd) {
        val anchorEnd = fixedIndex.coerceIn(1, charCount)
        if (idx < anchorEnd) {
            val start = idx.coerceAtLeast((anchorEnd - MAX_SELECTION_CHARS).coerceAtLeast(0))
            start until anchorEnd
        } else {
            val start = (anchorEnd - 1).coerceIn(0, charCount - 1)
            val end = (idx + 1).coerceAtMost(charCount).coerceAtMost(start + MAX_SELECTION_CHARS)
            start until end
        }
    } else {
        val anchorStart = fixedIndex.coerceIn(0, charCount - 1)
        if (idx >= anchorStart) {
            val end = (idx + 1).coerceAtMost(charCount).coerceAtMost(anchorStart + MAX_SELECTION_CHARS)
            anchorStart until end
        } else {
            val end = (anchorStart + 1).coerceAtMost(charCount)
            val start = idx.coerceAtLeast((end - MAX_SELECTION_CHARS).coerceAtLeast(0))
            start until end
        }
    }
}

internal fun isPdfWordChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '\'' || ch == '\u2019' || ch == '-' || ch == '_'

/** A single low-priority worker, no rendered bitmaps and no document-wide text cache. */
class PdfTextService(context: Context, private val pdfFile: (String) -> File) {
    companion object {
        const val MAX_MATCHES_PER_BATCH = 50
        const val MAX_PAGES_PER_BATCH = 40
        const val MAX_PREVIEW_CHARS = 120
        private const val MAX_SEARCH_RECTS_PER_MATCH = 16
        private const val MAX_SELECTION_RECTS = 256
        private const val MAX_OUTLINE_DEPTH = 12
        private const val MAX_OUTLINE_NODES = 2000
        private const val MAX_WEB_LINKS_PER_PAGE = 128
        private const val MAX_WEB_LINK_RECTS = 8
        private const val MAX_WEB_LINK_URL_CHARS = 1024
        private const val COORD_SCALE = 10000
    }

    enum class DragSelectionMode {
        LONG_PRESS_DRAG,
        START_HANDLE,
        END_HANDLE
    }

    private val core by lazy { PdfiumCore(context.applicationContext) }
    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runnable.run()
            },
            "PDF text"
        ).apply { isDaemon = true }
    }
    private val worker = workerExecutor.asCoroutineDispatcher()

    private class ActivePageSession(
        val fileName: String,
        val pdfPageIndex: Int,
        val fd: ParcelFileDescriptor,
        val doc: PdfDocument,
        val page: PdfPage,
        val text: PdfTextPage
    ) {
        fun close() {
            runCatching { text.close() }
            runCatching { page.close() }
            runCatching { doc.close() }
            runCatching { fd.close() }
        }
    }

    private var activeSession: ActivePageSession? = null
    private val nativeMutex = Mutex()
    private val pageLinksCache = LruCache<String, List<PdfPageLinkTarget>>(24)

    data class Cursor(val page: Int = 0, val character: Int = 0)
    data class Match(
        val pageId: String,
        val pageIndex: Int,
        val start: Int,
        val length: Int,
        val preview: String,
        val rects: List<RectF>
    )
    data class Batch(val matches: List<Match>, val next: Cursor?, val scanned: Int)
    data class Selection(
        val page: PageEntity,
        val start: Int,
        val end: Int,
        val text: String,
        val rects: List<RectF>
    )

    private fun closeSelectionSessionLocked() {
        activeSession?.close()
        activeSession = null
    }

    fun closeSelectionSession() {
        workerExecutor.execute { closeSelectionSessionLocked() }
    }

    fun trimMemory() {
        pageLinksCache.evictAll()
        workerExecutor.execute { closeSelectionSessionLocked() }
    }

    fun evictNotebook(pdfFileName: String) {
        val prefix = "$pdfFileName:"
        val keys = pageLinksCache.snapshot().keys
        for (k in keys) {
            if (k.startsWith(prefix)) {
                pageLinksCache.remove(k)
            }
        }
        workerExecutor.execute {
            if (activeSession?.fileName == pdfFileName) {
                closeSelectionSessionLocked()
            }
        }
    }

    suspend fun loadOutline(
        pages: List<PageEntity>,
        fallback: String?
    ): List<PdfOutlineEntry> = withContext(worker) {
        nativeMutex.withLock {
        val pdfNames = pages.mapNotNull { it.effectivePdfFileName(fallback) }.distinct()
        if (pdfNames.isEmpty()) return@withLock emptyList()

        val perPdfOutlines = ArrayList<Pair<String, List<PdfOutlineEntry>>>()
        var nodeBudget = MAX_OUTLINE_NODES

        for (fileName in pdfNames) {
            ensureActive()
            if (nodeBudget <= 0) break
            val file = pdfFile(fileName)
            if (!file.exists()) continue
            var fd: ParcelFileDescriptor? = null
            var doc: PdfDocument? = null
            val entries = try {
                fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                doc = core.newDocument(fd)
                val rawBookmarks = runCatching { doc.getTableOfContents() }.getOrDefault(emptyList())
                val visitedPtrs = HashSet<Long>()
                var seq = 0
                fun convert(
                    bookmarks: List<PdfDocument.Bookmark>,
                    depth: Int,
                    baseDepth: Int
                ): List<PdfOutlineEntry> {
                    if (depth > MAX_OUTLINE_DEPTH || nodeBudget <= 0 || bookmarks.isEmpty()) {
                        return emptyList()
                    }
                    val list = ArrayList<PdfOutlineEntry>(bookmarks.size)
                    for (bm in bookmarks) {
                        if (nodeBudget <= 0) break
                        val ptr = bm.mNativePtr
                        if (ptr != 0L && !visitedPtrs.add(ptr)) continue
                        nodeBudget--
                        val rawIdx = bm.pageIdx.toInt()
                        val pdfIdx = if (rawIdx >= 0) rawIdx else -1
                        val title = bm.title?.trim().orEmpty().ifEmpty {
                            if (pdfIdx >= 0) "Page ${pdfIdx + 1}" else "Section"
                        }
                        val mappedPage = if (pdfIdx >= 0) {
                            PdfNavigationHelper.mapPdfPageToNotebookIndex(
                                pages = pages,
                                fallbackPdfFileName = fallback,
                                pdfFileName = fileName,
                                pdfPageIndex = pdfIdx
                            )
                        } else {
                            null
                        }
                        val id = "$fileName:${seq++}:$pdfIdx"
                        val children = convert(bm.children, depth + 1, baseDepth)
                        list.add(
                            PdfOutlineEntry(
                                id = id,
                                title = title,
                                pdfFileName = fileName,
                                pdfPageIndex = pdfIdx,
                                notebookPageIndex = mappedPage,
                                depth = baseDepth + depth,
                                children = children
                            )
                        )
                    }
                    return list
                }
                convert(rawBookmarks, depth = 0, baseDepth = 0)
            } catch (_: Throwable) {
                emptyList()
            } finally {
                runCatching { doc?.close() }
                runCatching { fd?.close() }
            }
            if (entries.isNotEmpty()) {
                perPdfOutlines.add(fileName to entries)
            }
        }

        when {
            perPdfOutlines.isEmpty() -> emptyList()
            perPdfOutlines.size == 1 -> perPdfOutlines[0].second
            else -> perPdfOutlines.mapIndexed { idx, (fileName, rootEntries) ->
                val firstNotebookPage = pages.indexOfFirst { it.effectivePdfFileName(fallback) == fileName }
                    .takeIf { it >= 0 }
                val bumped = bumpOutlineDepth(rootEntries, delta = 1)
                PdfOutlineEntry(
                    id = "pdf-group:$idx:$fileName",
                    title = "Inserted PDF ${idx + 1}",
                    pdfFileName = fileName,
                    pdfPageIndex = 0,
                    notebookPageIndex = firstNotebookPage,
                    depth = 0,
                    children = bumped
                )
            }
        }
        }
    }

    private fun bumpOutlineDepth(entries: List<PdfOutlineEntry>, delta: Int): List<PdfOutlineEntry> =
        entries.map { entry ->
            entry.copy(
                depth = entry.depth + delta,
                children = if (entry.children.isEmpty()) emptyList() else bumpOutlineDepth(entry.children, delta)
            )
        }

    suspend fun loadPageLinks(
        pageEntity: PageEntity,
        fallback: String?
    ): List<PdfPageLinkTarget> = withContext(worker) {
        nativeMutex.withLock {
        val name = pageEntity.effectivePdfFileName(fallback) ?: return@withLock emptyList()
        val pdfIdx = pageEntity.pdfPageIndex ?: return@withLock emptyList()
        val cacheKey = "$name:$pdfIdx"
        pageLinksCache.get(cacheKey)?.let { return@withLock it }

        val file = pdfFile(name)
        if (!file.exists()) return@withLock emptyList()

        val result = ArrayList<PdfPageLinkTarget>()
        val existingSession = activeSession?.takeIf { it.fileName == name && it.pdfPageIndex == pdfIdx }
        var fd: ParcelFileDescriptor? = null
        var doc: PdfDocument? = null
        var openedPage: PdfPage? = null
        try {
            val page = if (existingSession != null) {
                existingSession.page
            } else {
                fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                doc = core.newDocument(fd)
                openedPage = doc.openPage(pdfIdx)
                openedPage
            }

            // 1. Embedded PDF link annotations (internal jumps + explicit URIs)
            val annotLinks = runCatching { page.getPageLinks() }.getOrDefault(emptyList())
            for (link in annotLinks) {
                val mapped = mapNormalizedRect(page, link.bounds) ?: continue
                val destIdx = link.destPageIdx?.takeIf { it >= 0 }
                val uri = PdfNavigationHelper.normalizeExternalUri(link.uri)
                if (destIdx != null || uri != null) {
                    result.add(PdfPageLinkTarget(boundsNorm = mapped, destPdfPageIndex = destIdx, uri = uri))
                }
            }

            // 2. Plain-text URLs detected by PDFium
            val textPageToUse = existingSession?.text ?: runCatching { page.openTextPage() }.getOrNull()
            try {
                if (textPageToUse != null) {
                    runCatching {
                        textPageToUse.loadWebLink().use { webLinks ->
                            val count = webLinks.countWebLinks().coerceIn(0, MAX_WEB_LINKS_PER_PAGE)
                            for (i in 0 until count) {
                                val rawUrl = runCatching { webLinks.getURL(i, MAX_WEB_LINK_URL_CHARS) }.getOrNull()
                                val uri = PdfNavigationHelper.normalizeExternalUri(rawUrl) ?: continue
                                val rectCount = webLinks.countRects(i).coerceIn(0, MAX_WEB_LINK_RECTS)
                                for (r in 0 until rectCount) {
                                    val rawRect = runCatching { webLinks.getRect(i, r) }.getOrNull() ?: continue
                                    val mapped = mapNormalizedRect(page, rawRect) ?: continue
                                    val duplicate = result.any { existing ->
                                        existing.uri == uri && RectF.intersects(existing.boundsNorm, mapped)
                                    }
                                    if (!duplicate) {
                                        result.add(PdfPageLinkTarget(boundsNorm = mapped, destPdfPageIndex = null, uri = uri))
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                if (existingSession == null) {
                    runCatching { textPageToUse?.close() }
                }
            }
        } catch (_: Throwable) {
            return@withLock emptyList()
        } finally {
            if (existingSession == null) {
                runCatching { openedPage?.close() }
                runCatching { doc?.close() }
                runCatching { fd?.close() }
            }
        }

        pageLinksCache.put(cacheKey, result)
        result
        }
    }

    private fun mapNormalizedRect(page: PdfPage, rect: RectF): RectF? {
        val mapped = page.mapRectToDevice(0, 0, COORD_SCALE, COORD_SCALE, 0, rect)
        val normalized = RectF(
            mapped.left / COORD_SCALE.toFloat(),
            mapped.top / COORD_SCALE.toFloat(),
            mapped.right / COORD_SCALE.toFloat(),
            mapped.bottom / COORD_SCALE.toFloat()
        ).apply { sort() }
        return normalized.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun getOrOpenSessionLocked(pageEntity: PageEntity, fallback: String?): ActivePageSession {
        val name = pageEntity.effectivePdfFileName(fallback) ?: error("This page is not a PDF")
        val pdfPageIndex = pageEntity.pdfPageIndex ?: error("This page has no PDF index")
        val existing = activeSession
        if (existing != null && existing.fileName == name && existing.pdfPageIndex == pdfPageIndex) {
            return existing
        }
        closeSelectionSessionLocked()
        val fd = ParcelFileDescriptor.open(pdfFile(name), ParcelFileDescriptor.MODE_READ_ONLY)
        var doc: PdfDocument? = null
        var page: PdfPage? = null
        var text: PdfTextPage? = null
        return try {
            doc = core.newDocument(fd)
            page = doc.openPage(pdfPageIndex)
            text = page.openTextPage()
            ActivePageSession(name, pdfPageIndex, fd, doc, page, text).also {
                activeSession = it
            }
        } catch (t: Throwable) {
            runCatching { text?.close() }
            runCatching { page?.close() }
            runCatching { doc?.close() }
            runCatching { fd.close() }
            throw t
        }
    }

    private fun rectangles(
        page: PdfPage,
        text: PdfTextPage,
        start: Int,
        length: Int,
        maxRects: Int
    ): List<RectF> {
        if (length <= 0) return emptyList()
        val count = text.textPageCountRects(start, length).coerceIn(0, maxRects)
        val out = ArrayList<RectF>(count)
        for (i in 0 until count) {
            val rect = text.textPageGetRect(i) ?: continue
            val mapped = page.mapRectToDevice(0, 0, COORD_SCALE, COORD_SCALE, 0, rect)
            val normalized = RectF(
                mapped.left / COORD_SCALE.toFloat(),
                mapped.top / COORD_SCALE.toFloat(),
                mapped.right / COORD_SCALE.toFloat(),
                mapped.bottom / COORD_SCALE.toFloat()
            ).apply { sort() }
            if (normalized.width() > 0f && normalized.height() > 0f) {
                out.add(normalized)
            }
        }
        return out
    }

    private fun hitTestCharIndex(
        page: PdfPage,
        text: PdfTextPage,
        normX: Float,
        normY: Float,
        count: Int,
        tolerances: Array<Pair<Double, Double>>
    ): Int {
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        val point = page.mapDeviceCoordsToPage(
            0, 0, COORD_SCALE, COORD_SCALE, 0,
            (clampedX * COORD_SCALE).toInt(),
            (clampedY * COORD_SCALE).toInt()
        )
        val pageW = page.getPageWidthPoint().coerceAtLeast(72).toDouble()
        val pageH = page.getPageHeightPoint().coerceAtLeast(72).toDouble()
        val scaleX = (pageW / 612.0).coerceIn(0.4, 4.0)
        val scaleY = (pageH / 792.0).coerceIn(0.4, 4.0)
        for ((tx, ty) in tolerances) {
            val idx = text.textPageGetCharIndexAtPos(point.x.toDouble(), point.y.toDouble(), tx * scaleX, ty * scaleY)
            if (idx in 0 until count) return idx
        }
        return -1
    }

    /** At most 50 matches / 40 pages per batch; callers replace batches rather than accumulate them. */
    suspend fun search(
        pages: List<PageEntity>,
        fallback: String?,
        query: String,
        cursor: Cursor,
        matchCase: Boolean = false
    ): Batch = withContext(worker) {
        nativeMutex.withLock {
        require(query.isNotBlank() && query.length <= 200)
        // Release any active selection page so search and selection never hold concurrent native handles.
        closeSelectionSessionLocked()
        val flags = if (matchCase) setOf(FindFlags.MatchCase) else emptySet()
        val matches = mutableListOf<Match>()
        var scanned = 0
        var openedName: String? = null
        var opened: PdfDocument? = null
        var descriptor: ParcelFileDescriptor? = null
        try {
            for (index in cursor.page until pages.size) {
                ensureActive()
                val name = pages[index].effectivePdfFileName(fallback)
                val pdfIdx = pages[index].pdfPageIndex
                if (name != null && pdfIdx != null && pdfIdx >= 0) {
                    val file = pdfFile(name)
                    if (!file.exists()) {
                        scanned++
                        continue
                    }
                    if (name != openedName) {
                        runCatching { opened?.close() }; opened = null
                        runCatching { descriptor?.close() }; descriptor = null
                        val openResult = runCatching {
                            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                            descriptor = fd
                            core.newDocument(fd)
                        }
                        val doc = openResult.getOrNull()
                        if (doc == null) {
                            runCatching { descriptor?.close() }; descriptor = null
                            openedName = null
                            scanned++
                            continue
                        }
                        opened = doc
                        openedName = name
                    }
                    var resume: Cursor? = null
                    val doc = opened
                    val pageCount = if (doc != null) runCatching { doc.getPageCount() }.getOrDefault(0) else 0
                    if (doc != null && pdfIdx < pageCount) {
                        try {
                            doc.openPage(pdfIdx).use { page ->
                                page.openTextPage().use { text ->
                                    val startChar = if (index == cursor.page) cursor.character else 0
                                    text.findStart(query, flags, startChar)?.use { found ->
                                        while (found.findNext()) {
                                            ensureActive()
                                            val start = found.getSchResultIndex()
                                            val length = found.getSchCount().coerceAtLeast(1)
                                            val previewStart = (start - 35).coerceAtLeast(0)
                                            val totalChars = text.textPageCountChars()
                                            val previewCount = (length + 70)
                                                .coerceAtMost(MAX_PREVIEW_CHARS)
                                                .coerceAtMost((totalChars - previewStart).coerceAtLeast(0))
                                            val preview = text.textPageGetText(previewStart, previewCount)
                                                .orEmpty()
                                                .replace('\n', ' ')
                                                .replace('\r', ' ')
                                                .trim()
                                            matches += Match(
                                                pageId = pages[index].id,
                                                pageIndex = index,
                                                start = start,
                                                length = length,
                                                preview = preview,
                                                rects = rectangles(page, text, start, length, MAX_SEARCH_RECTS_PER_MATCH)
                                            )
                                            if (matches.size >= MAX_MATCHES_PER_BATCH) {
                                                resume = Cursor(index, start + length)
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Skip unreadable/corrupt page without aborting search across remaining pages.
                        }
                    }
                    if (resume != null) return@withLock Batch(matches, resume, index + 1)
                }
                scanned++
                if (scanned >= MAX_PAGES_PER_BATCH) {
                    val nextCursor = if (index + 1 < pages.size) Cursor(index + 1) else null
                    return@withLock Batch(matches, nextCursor, index + 1)
                }
            }
            Batch(matches, null, pages.size)
        } finally {
            runCatching { opened?.close() }
            runCatching { descriptor?.close() }
        }
        }
    }

    suspend fun startSelection(
        pageEntity: PageEntity,
        fallback: String?,
        normX: Float,
        normY: Float
    ): Selection? = withContext(worker) {
        nativeMutex.withLock {
        ensureActive()
        val session = try {
            getOrOpenSessionLocked(pageEntity, fallback)
        } catch (e: Exception) {
            closeSelectionSessionLocked()
            throw e
        }
        val text = session.text
        val page = session.page
        val count = text.textPageCountChars()
        if (count <= 0) return@withLock null
        val hitIndex = hitTestCharIndex(
            page = page,
            text = text,
            normX = normX,
            normY = normY,
            count = count,
            tolerances = arrayOf(10.0 to 10.0)
        )
        if (hitIndex < 0) return@withLock null

        fun isWord(i: Int) = i in 0 until count && isPdfWordChar(text.textPageGetUnicode(i))
        val hitChar = text.textPageGetUnicode(hitIndex)
        if (hitChar.isWhitespace()) return@withLock null
        var start = hitIndex
        var end = hitIndex + 1
        if (isPdfWordChar(hitChar)) {
            var budget = MAX_WORD_CHARS
            while (start > 0 && isWord(start - 1) && budget-- > 0) start--
            while (end < count && isWord(end) && budget-- > 0) end++
        }
        end = end.coerceAtMost(start + MAX_WORD_CHARS)
        val selectedText = text.textPageGetText(start, end - start).orEmpty()
        if (selectedText.isBlank()) return@withLock null
        val rects = rectangles(page, text, start, end - start, MAX_SELECTION_RECTS)
        if (rects.isEmpty()) return@withLock null
        Selection(pageEntity, start, end, selectedText, rects)
        }
    }

    suspend fun updateSelectionRange(
        pageEntity: PageEntity,
        fallback: String?,
        fixedStart: Int,
        fixedEnd: Int,
        mode: DragSelectionMode,
        normX: Float,
        normY: Float
    ): Selection? = withContext(worker) {
        nativeMutex.withLock {
        ensureActive()
        val session = try {
            getOrOpenSessionLocked(pageEntity, fallback)
        } catch (e: Exception) {
            closeSelectionSessionLocked()
            throw e
        }
        val text = session.text
        val page = session.page
        val count = text.textPageCountChars()
        if (count <= 0) return@withLock null
        val hitIndex = hitTestCharIndex(
            page = page,
            text = text,
            normX = normX,
            normY = normY,
            count = count,
            tolerances = arrayOf(
                12.0 to 12.0,
                36.0 to 22.0,
                140.0 to 18.0
            )
        )
        if (hitIndex < 0) return@withLock null

        val range = when (mode) {
            DragSelectionMode.LONG_PRESS_DRAG ->
                computeWordAnchorDragRange(fixedStart, fixedEnd, hitIndex, count)
            DragSelectionMode.START_HANDLE ->
                computeHandleDragRange(fixedEnd, isFixedEnd = true, charIndex = hitIndex, charCount = count)
            DragSelectionMode.END_HANDLE ->
                computeHandleDragRange(fixedStart, isFixedEnd = false, charIndex = hitIndex, charCount = count)
        }
        val start = range.first
        val end = range.last + 1
        if (end <= start) return@withLock null
        val selectedText = text.textPageGetText(start, end - start).orEmpty()
        val rects = rectangles(page, text, start, end - start, MAX_SELECTION_RECTS)
        if (rects.isEmpty()) return@withLock null
        Selection(pageEntity, start, end, selectedText, rects)
        }
    }

    suspend fun select(
        pageEntity: PageEntity,
        fallback: String?,
        x: Float,
        y: Float,
        previous: Selection? = null,
        extend: Int = 0
    ): Selection? {
        if (previous == null || extend == 0) {
            return startSelection(pageEntity, fallback, x, y)
        }
        return withContext(worker) {
            nativeMutex.withLock {
            ensureActive()
            val session = getOrOpenSessionLocked(pageEntity, fallback)
            val page = session.page
            val text = session.text
            val count = text.textPageCountChars()
            if (count <= 0) return@withLock null
            fun isWord(i: Int) = i in 0 until count && isPdfWordChar(text.textPageGetUnicode(i))
            var start = previous.start
            var end = previous.end
            if (extend < 0) {
                start = (start - 1).coerceAtLeast(0)
                while (start > 0 && !isWord(start)) start--
            } else {
                end = (end + 1).coerceAtMost(count)
                while (end < count && !isWord(end - 1)) end++
            }
            var budget = MAX_WORD_CHARS
            while (start > 0 && isWord(start - 1) && budget-- > 0) start--
            while (end < count && isWord(end) && budget-- > 0) end++
            end = end.coerceAtMost(start + MAX_WORD_CHARS)
            Selection(
                pageEntity,
                start,
                end,
                text.textPageGetText(start, end - start).orEmpty(),
                rectangles(page, text, start, end - start, MAX_SELECTION_RECTS)
            )
            }
        }
    }
}

data class PdfTextOverlay(
    val pageId: String,
    val rectangles: List<RectF> = emptyList(),
    val secondaryRectangles: List<RectF> = emptyList(),
    val isSelection: Boolean = false
)

package com.noteit.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thread-safe PDF page renderer with a byte-budgeted in-memory LRU bitmap cache and a small
 * LRU pool of open [PdfRenderer] handles (up to 3 distinct PDFs) so notes containing multiple
 * inserted PDFs scroll smoothly without constantly reopening files.
 * PdfRenderer permits only one open page at a time per renderer, so access is guarded by [rendererLock].
 */
class PdfPageCache(
    maxCacheBytes: Int = DEFAULT_MAX_CACHE_BYTES
) {
    companion object {
        const val EXACT_MEASURE_PAGE_LIMIT = 2000
        const val DEFAULT_MAX_CACHE_BYTES = 64 * 1024 * 1024 // 64 MB
        private const val MAX_OPEN_HANDLES = 3
        internal const val MAX_RENDER_HEIGHT_PX = 4096

        fun computeRecommendedCacheBytes(memoryClassMb: Int): Int {
            val kb = (memoryClassMb * 1024 / 6).coerceIn(48 * 1024, 112 * 1024)
            return kb * 1024
        }

        internal fun computeBoundedRenderSize(
            pageWidth: Int,
            pageHeight: Int,
            targetWidthPx: Int
        ): Pair<Int, Int> {
            val safeW = pageWidth.coerceAtLeast(1)
            val safeH = pageHeight.coerceAtLeast(1)
            val scale = targetWidthPx.toFloat() / safeW.toFloat()
            var bmpW = targetWidthPx.coerceAtLeast(100)
            var bmpH = (safeH * scale).toInt().coerceAtLeast(100)
            if (bmpH > MAX_RENDER_HEIGHT_PX) {
                val clamp = MAX_RENDER_HEIGHT_PX.toFloat() / bmpH.toFloat()
                bmpH = MAX_RENDER_HEIGHT_PX
                bmpW = (bmpW * clamp).toInt().coerceAtLeast(1)
            }
            return bmpW to bmpH
        }
    }

    private data class OpenPdfHandle(
        val filePath: String,
        val lastModified: Long,
        val pfd: ParcelFileDescriptor,
        val renderer: PdfRenderer
    ) {
        fun close() {
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
    }

    private val rendererLock = Any()
    @Volatile
    private var maxCacheKb = (maxCacheBytes / 1024).coerceAtLeast(16 * 1024)
    private val cache = createCache(maxCacheKb)
    private val openHandles = LinkedHashMap<String, OpenPdfHandle>(4, 0.75f, true)

    internal fun cacheKey(pdfFileName: String, lastModified: Long, pageIndex: Int, targetWidthPx: Int): String =
        "$pdfFileName:$lastModified:$pageIndex:$targetWidthPx"

    /**
     * Lock-free O(1) L1 memory lookup safe on the Main thread (never acquires [rendererLock]).
     */
    fun getMemoryCached(pdfFile: File, pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (pageIndex < 0) return null
        return cache.get(cacheKey(pdfFile.name, pdfFile.lastModified(), pageIndex, targetWidthPx))
            ?.takeIf { !it.isRecycled }
    }

    /**
     * Lock-free lookup returning the preferred full-res bitmap if cached, otherwise falling back
     * to the fast preview bitmap so flinging never blanks white when a preview is already in RAM.
     */
    fun getBestMemoryCached(
        pdfFile: File,
        pageIndex: Int,
        preferredWidthPx: Int,
        previewWidthPx: Int
    ): Bitmap? {
        getMemoryCached(pdfFile, pageIndex, preferredWidthPx)?.let { return it }
        if (previewWidthPx > 0 && previewWidthPx != preferredWidthPx) {
            return getMemoryCached(pdfFile, pageIndex, previewWidthPx)
        }
        return null
    }

    private fun createCache(maxSizeKb: Int): LruCache<String, Bitmap> {
        return object : LruCache<String, Bitmap>(maxSizeKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun configureCacheCapacity(maxBytes: Int) {
        val targetKb = (maxBytes / 1024).coerceAtLeast(16 * 1024)
        maxCacheKb = targetKb
        cache.resize(targetKb)
    }

    fun trimMemory(targetFraction: Float) {
        val clamped = targetFraction.coerceIn(0f, 1f)
        cache.trimToSize((maxCacheKb * clamped).toInt().coerceAtLeast(0))
    }

    fun evictMemoryCacheOnly() {
        cache.evictAll()
    }

    private fun closeAllRenderersLocked() {
        openHandles.values.forEach { it.close() }
        openHandles.clear()
    }

    private fun getOrOpenRendererLocked(pdfFile: File): PdfRenderer? {
        val path = pdfFile.absolutePath
        val lastMod = pdfFile.lastModified()
        val existing = openHandles[path]
        if (existing != null && existing.lastModified == lastMod) {
            return existing.renderer
        }
        existing?.let {
            it.close()
            openHandles.remove(path)
        }
        while (openHandles.size >= MAX_OPEN_HANDLES) {
            val eldest = openHandles.entries.iterator().next()
            eldest.value.close()
            openHandles.remove(eldest.key)
        }
        return runCatching {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
            val handle = OpenPdfHandle(path, lastMod, pfd, renderer)
            openHandles[path] = handle
            renderer
        }.getOrNull()
    }

    fun renderTileBlocking(
        pdfFile: File,
        pageIndex: Int,
        pageWidthPt: Float,
        pageHeightPt: Float,
        tileLeftPt: Float,
        tileTopPt: Float,
        zoomBucket: Int,
        destBitmap: Bitmap
    ): Boolean {
        if (!pdfFile.exists() || pageIndex < 0 || destBitmap.isRecycled) return false
        return synchronized(rendererLock) {
            runCatching {
                val renderer = getOrOpenRendererLocked(pdfFile) ?: return@runCatching false
                if (pageIndex >= renderer.pageCount) return@runCatching false
                renderer.openPage(pageIndex).use { page ->
                    val sx = (pageWidthPt / page.width.coerceAtLeast(1).toFloat()) * zoomBucket
                    val sy = (pageHeightPt / page.height.coerceAtLeast(1).toFloat()) * zoomBucket
                    val matrix = android.graphics.Matrix().apply {
                        setScale(sx, sy)
                        postTranslate(-tileLeftPt * zoomBucket, -tileTopPt * zoomBucket)
                    }
                    destBitmap.eraseColor(Color.WHITE)
                    page.render(destBitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    true
                }
            }.onFailure {
                openHandles.remove(pdfFile.absolutePath)?.close()
            }.getOrDefault(false)
        }
    }

    suspend fun renderPage(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int = 1200
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pageIndex < 0) return@withContext null
        val key = cacheKey(pdfFile.name, pdfFile.lastModified(), pageIndex, targetWidthPx)
        cache.get(key)?.let { if (!it.isRecycled) return@withContext it }

        synchronized(rendererLock) {
            cache.get(key)?.let { if (!it.isRecycled) return@withContext it }
            runCatching {
                val renderer = getOrOpenRendererLocked(pdfFile) ?: return@runCatching null
                if (pageIndex >= renderer.pageCount) return@runCatching null
                renderer.openPage(pageIndex).use { page ->
                    val (bmpW, bmpH) = computeBoundedRenderSize(page.width, page.height, targetWidthPx)
                    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    cache.put(key, bitmap)
                    bitmap
                }
            }.onFailure {
                openHandles.remove(pdfFile.absolutePath)?.close()
            }.getOrNull()
        }
    }

    suspend fun renderPageUncached(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int = 1200
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pageIndex < 0) return@withContext null
        synchronized(rendererLock) {
            runCatching {
                val renderer = getOrOpenRendererLocked(pdfFile) ?: return@runCatching null
                if (pageIndex >= renderer.pageCount) return@runCatching null
                renderer.openPage(pageIndex).use { page ->
                    val (bmpW, bmpH) = computeBoundedRenderSize(page.width, page.height, targetWidthPx)
                    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.onFailure {
                openHandles.remove(pdfFile.absolutePath)?.close()
            }.getOrNull()
        }
    }

    suspend fun getPageCount(pdfFile: File): Int? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists()) return@withContext null
        synchronized(rendererLock) {
            runCatching {
                val renderer = getOrOpenRendererLocked(pdfFile) ?: return@runCatching null
                renderer.pageCount
            }.onFailure {
                openHandles.remove(pdfFile.absolutePath)?.close()
            }.getOrNull()
        }
    }

    fun getPdfInfo(pdfFile: File): Pair<Int, List<Pair<Float, Float>>>? {
        if (!pdfFile.exists()) return null
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    if (count <= 0) return@runCatching 0 to emptyList()
                    val baseW = 1200f
                    val dims = if (count <= EXACT_MEASURE_PAGE_LIMIT) {
                        (0 until count).map { i ->
                            renderer.openPage(i).use { page ->
                                val ratio = (page.height.toFloat() / page.width.coerceAtLeast(1).toFloat())
                                    .coerceIn(0.2f, 5f)
                                baseW to (baseW * ratio)
                            }
                        }
                    } else {
                        val firstDims = renderer.openPage(0).use { page ->
                            val ratio = (page.height.toFloat() / page.width.coerceAtLeast(1).toFloat())
                                .coerceIn(0.2f, 5f)
                            baseW to (baseW * ratio)
                        }
                        List(count) { firstDims }
                    }
                    count to dims
                }
            }
        }.getOrNull()
    }

    fun evictNotebook(pdfFileName: String) {
        synchronized(rendererLock) {
            val snapshot = cache.snapshot()
            snapshot.keys.filter { it.startsWith("$pdfFileName:") }.forEach { cache.remove(it) }
            val toClose = openHandles.keys.filter { it.endsWith("/$pdfFileName") }
            toClose.forEach { key ->
                openHandles.remove(key)?.close()
            }
        }
    }

    fun clear() {
        synchronized(rendererLock) {
            cache.evictAll()
            closeAllRenderersLocked()
        }
    }
}

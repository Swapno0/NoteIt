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
 * Thread-safe PDF page renderer with an in-memory LRU bitmap cache and a persistent
 * single open [PdfRenderer] handle to avoid re-parsing large PDFs on every page render.
 * PdfRenderer permits only one open page at a time, so access is guarded by [rendererLock].
 */
class PdfPageCache(
    private val maxCacheEntries: Int = 10
) {
    companion object {
        const val EXACT_MEASURE_PAGE_LIMIT = 100
    }

    private val rendererLock = Any()
    private val cache = LruCache<String, Bitmap>(maxCacheEntries)

    private var openFilePath: String? = null
    private var openFileLastModified: Long = -1L
    private var openPfd: ParcelFileDescriptor? = null
    private var openRenderer: PdfRenderer? = null

    private fun closeOpenRendererLocked() {
        runCatching { openRenderer?.close() }
        runCatching { openPfd?.close() }
        openRenderer = null
        openPfd = null
        openFilePath = null
        openFileLastModified = -1L
    }

    private fun getOrOpenRendererLocked(pdfFile: File): PdfRenderer? {
        val path = pdfFile.absolutePath
        val lastMod = pdfFile.lastModified()
        val existing = openRenderer
        if (existing != null && openFilePath == path && openFileLastModified == lastMod) {
            return existing
        }
        closeOpenRendererLocked()
        return runCatching {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
            openFilePath = path
            openFileLastModified = lastMod
            openPfd = pfd
            openRenderer = renderer
            renderer
        }.getOrNull()
    }

    suspend fun renderPage(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int = 1200
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pageIndex < 0) return@withContext null
        val key = "${pdfFile.name}:$pageIndex:$targetWidthPx"
        cache.get(key)?.let { if (!it.isRecycled) return@withContext it }

        synchronized(rendererLock) {
            cache.get(key)?.let { if (!it.isRecycled) return@withContext it }
            runCatching {
                val renderer = getOrOpenRendererLocked(pdfFile) ?: return@runCatching null
                if (pageIndex >= renderer.pageCount) return@runCatching null
                renderer.openPage(pageIndex).use { page ->
                    val scale = targetWidthPx.toFloat() / page.width.coerceAtLeast(1).toFloat()
                    val bmpW = targetWidthPx.coerceAtLeast(100)
                    val bmpH = (page.height * scale).toInt().coerceAtLeast(100)
                    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    cache.put(key, bitmap)
                    bitmap
                }
            }.onFailure {
                closeOpenRendererLocked()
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
                                val ratio = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                                baseW to (baseW * ratio)
                            }
                        }
                    } else {
                        val firstDims = renderer.openPage(0).use { page ->
                            val ratio = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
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
        val snapshot = cache.snapshot()
        snapshot.keys.filter { it.startsWith("$pdfFileName:") }.forEach { cache.remove(it) }
        synchronized(rendererLock) {
            if (openFilePath?.endsWith("/$pdfFileName") == true) {
                closeOpenRendererLocked()
            }
        }
    }

    fun clear() {
        cache.evictAll()
        synchronized(rendererLock) {
            closeOpenRendererLocked()
        }
    }
}

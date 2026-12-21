package com.noteit.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thread-safe PDF page renderer with an in-memory LRU bitmap cache.
 * PdfRenderer permits only one open page at a time, so access is guarded by [mutex].
 */
class PdfPageCache(
    private val maxCacheEntries: Int = 12
) {
    private val mutex = Mutex()
    private val cache = LruCache<String, Bitmap>(maxCacheEntries)

    suspend fun renderPage(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int = 1200
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pageIndex < 0) return@withContext null
        val key = "${pdfFile.name}:$pageIndex:$targetWidthPx"
        cache.get(key)?.let { if (!it.isRecycled) return@withContext it }

        mutex.withLock {
            cache.get(key)?.let { if (!it.isRecycled) return@withLock it }
            runCatching {
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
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
                    }
                }
            }.getOrNull()
        }
    }

    fun getPdfInfo(pdfFile: File): Pair<Int, List<Pair<Float, Float>>>? {
        if (!pdfFile.exists()) return null
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    val dims = (0 until count).map { i ->
                        renderer.openPage(i).use { page ->
                            val baseW = 1200f
                            val ratio = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                            baseW to (baseW * ratio)
                        }
                    }
                    count to dims
                }
            }
        }.getOrNull()
    }

    fun evictNotebook(pdfFileName: String) {
        val snapshot = cache.snapshot()
        snapshot.keys.filter { it.startsWith("$pdfFileName:") }.forEach { cache.remove(it) }
    }

    fun clear() {
        cache.evictAll()
    }
}

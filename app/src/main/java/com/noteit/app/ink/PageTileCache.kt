package com.noteit.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.noteit.app.pdf.PdfDarkModeFilter
import com.noteit.app.pdf.PdfPageCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class TileKey(
    val pageId: String,
    val zoomBucket: Int,
    val col: Int,
    val row: Int,
    val darkMode: Boolean = false
)

data class TileEntry(
    val bitmap: Bitmap,
    val contentVersion: Long,
    val isHardware: Boolean,
    val isPdf: Boolean = false
)

data class TileRenderSpec(
    val pageId: String,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val contentVersion: Long,
    val pdfFile: File?,
    val pdfPageIndex: Int?,
    val fallbackPdfBitmap: Bitmap?,
    val pdfDarkMode: Boolean = false
)

/**
 * Thread-safe LRU cache of `512×512` static PDF background tiles across discrete `1x / 2x / 4x`
 * zoom buckets.
 *
 * Strictly for hardware-accelerated on-screen display of PDF paper backgrounds. All ink,
 * highlighters, shapes, images, Notion blocks, and text boxes render synchronously in GPU
 * `RenderNode` chunks on top; exports and region captures always render directly onto a software
 * canvas.
 */
class PageTileCache(
    private val pdfPageCache: PdfPageCache,
    maxMemoryBytes: Int
) {
    private data class InFlightTile(
        val generation: Long,
        val token: Long
    )

    private val lock = Any()
    private val pdfDarkTilePaint = object : ThreadLocal<android.graphics.Paint>() {
        override fun initialValue(): android.graphics.Paint =
            android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
            ).apply {
                colorFilter = PdfDarkModeFilter.colorFilter
            }
    }
    private var maxMemoryKb = (maxMemoryBytes / 1024).coerceAtLeast(16 * 1024)
    private var cache = createCache(maxMemoryKb)
    private val inFlight = ConcurrentHashMap<TileKey, InFlightTile>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val threadSeq = AtomicInteger(1)
    private val tileTaskSeq = AtomicLong(1L)
    private val tileExecutor = Executors.newFixedThreadPool(
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    ) { runnable ->
        Thread(runnable, "NoteIt-TileWorker-${threadSeq.getAndIncrement()}").apply {
            isDaemon = true
        }
    }

    @Volatile private var activePageId: String? = null
    @Volatile private var activeZoomBucket: Int = 1
    private val viewportGeneration = AtomicLong(0L)

    private fun createCache(sizeKb: Int): LruCache<TileKey, TileEntry> {
        return object : LruCache<TileKey, TileEntry>(sizeKb) {
            override fun sizeOf(key: TileKey, value: TileEntry): Int {
                return (value.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun updateActiveViewport(pageId: String, zoomBucket: Int): Long {
        if (pageId != activePageId || zoomBucket != activeZoomBucket) {
            activePageId = pageId
            activeZoomBucket = zoomBucket
            return viewportGeneration.incrementAndGet()
        }
        return viewportGeneration.get()
    }

    fun getTile(key: TileKey, minVersion: Long): TileEntry? {
        val entry = synchronized(lock) { cache.get(key) } ?: return null
        if (entry.bitmap.isRecycled || entry.contentVersion < minVersion) return null
        return entry
    }

    /**
     * Finds the best already-cached coarser tile covering [targetBounds] so zooming stays smooth
     * with zero blank flash while sharper tiles finish rendering off-thread.
     */
    fun findFallbackTile(
        pageId: String,
        targetBucket: Int,
        targetBounds: TileLogicalBounds,
        pageWidthPt: Float,
        pageHeightPt: Float,
        minVersion: Long,
        darkMode: Boolean = false
    ): Pair<TileEntry, RectF>? {
        val candidates = when (targetBucket) {
            4 -> intArrayOf(2, 1)
            2 -> intArrayOf(1)
            else -> return null
        }
        for (fbBucket in candidates) {
            val logical = PageTileMath.tileLogicalSize(fbBucket)
            val fc = (targetBounds.left / logical).toInt().coerceAtLeast(0)
            val fr = (targetBounds.top / logical).toInt().coerceAtLeast(0)
            val fbKey = TileKey(pageId, fbBucket, fc, fr, darkMode)
            val fbEntry = getTile(fbKey, minVersion) ?: continue
            val fbBounds = PageTileMath.tileBounds(fc, fr, fbBucket, pageWidthPt, pageHeightPt)
            val srcLeft = ((targetBounds.left - fbBounds.left) * fbBucket).coerceIn(0f, fbEntry.bitmap.width.toFloat())
            val srcTop = ((targetBounds.top - fbBounds.top) * fbBucket).coerceIn(0f, fbEntry.bitmap.height.toFloat())
            val srcRight = ((targetBounds.right - fbBounds.left) * fbBucket).coerceIn(srcLeft, fbEntry.bitmap.width.toFloat())
            val srcBottom = ((targetBounds.bottom - fbBounds.top) * fbBucket).coerceIn(srcTop, fbEntry.bitmap.height.toFloat())
            if (srcRight > srcLeft && srcBottom > srcTop) {
                return fbEntry to RectF(srcLeft, srcTop, srcRight, srcBottom)
            }
        }
        return null
    }

    fun requestTile(
        key: TileKey,
        spec: TileRenderSpec,
        generation: Long,
        preferHardware: Boolean,
        onTileReady: () -> Unit
    ) {
        if (tileExecutor.isShutdown) return
        if (getTile(key, spec.contentVersion) != null) return
        val existingInFlight = inFlight[key]
        if (existingInFlight != null && existingInFlight.generation >= generation) return
        val token = tileTaskSeq.incrementAndGet()
        val inFlightEntry = InFlightTile(generation, token)
        inFlight[key] = inFlightEntry

        try {
            tileExecutor.execute {
                try {
                    if (inFlight[key]?.token != token || isStale(key, generation)) return@execute
                    val bounds = PageTileMath.tileBounds(
                        col = key.col,
                        row = key.row,
                        zoomBucket = key.zoomBucket,
                        pageWidthPt = spec.pageWidthPt,
                        pageHeightPt = spec.pageHeightPt
                    )
                    val bmp = runCatching {
                        Bitmap.createBitmap(bounds.pxWidth, bounds.pxHeight, Bitmap.Config.ARGB_8888)
                    }.getOrNull() ?: return@execute

                    val canvas = Canvas(bmp)
                    val darkPaint = pdfDarkTilePaint.get()!!
                    var renderedPdfBg = false
                    if (spec.pdfFile != null && spec.pdfPageIndex != null) {
                        if (spec.pdfDarkMode) {
                            val rawPdfBmp = runCatching {
                                Bitmap.createBitmap(bounds.pxWidth, bounds.pxHeight, Bitmap.Config.ARGB_8888)
                            }.getOrNull()
                            if (rawPdfBmp != null) {
                                renderedPdfBg = pdfPageCache.renderTileBlocking(
                                    pdfFile = spec.pdfFile,
                                    pageIndex = spec.pdfPageIndex,
                                    pageWidthPt = spec.pageWidthPt,
                                    pageHeightPt = spec.pageHeightPt,
                                    tileLeftPt = bounds.left,
                                    tileTopPt = bounds.top,
                                    zoomBucket = key.zoomBucket,
                                    destBitmap = rawPdfBmp
                                )
                                if (renderedPdfBg) {
                                    canvas.drawColor(PdfDarkModeFilter.DARK_BG_COLOR)
                                    canvas.drawBitmap(rawPdfBmp, 0f, 0f, darkPaint)
                                }
                            }
                        } else {
                            renderedPdfBg = pdfPageCache.renderTileBlocking(
                                pdfFile = spec.pdfFile,
                                pageIndex = spec.pdfPageIndex,
                                pageWidthPt = spec.pageWidthPt,
                                pageHeightPt = spec.pageHeightPt,
                                tileLeftPt = bounds.left,
                                tileTopPt = bounds.top,
                                zoomBucket = key.zoomBucket,
                                destBitmap = bmp
                            )
                        }
                        if (!renderedPdfBg) {
                            val fbPdf = spec.fallbackPdfBitmap?.takeIf { !it.isRecycled }
                            if (fbPdf != null) {
                                canvas.drawColor(if (spec.pdfDarkMode) PdfDarkModeFilter.DARK_BG_COLOR else Color.WHITE)
                                val sx = fbPdf.width.toFloat() / spec.pageWidthPt.coerceAtLeast(1f)
                                val sy = fbPdf.height.toFloat() / spec.pageHeightPt.coerceAtLeast(1f)
                                val src = android.graphics.Rect(
                                    (bounds.left * sx).toInt().coerceIn(0, fbPdf.width),
                                    (bounds.top * sy).toInt().coerceIn(0, fbPdf.height),
                                    (bounds.right * sx).toInt().coerceIn(0, fbPdf.width),
                                    (bounds.bottom * sy).toInt().coerceIn(0, fbPdf.height)
                                )
                                val dst = android.graphics.Rect(0, 0, bounds.pxWidth, bounds.pxHeight)
                                canvas.drawBitmap(fbPdf, src, dst, if (spec.pdfDarkMode) darkPaint else null)
                                renderedPdfBg = true
                            }
                        }
                    }

                    if (!renderedPdfBg) return@execute

                    if (inFlight[key]?.token != token || isStale(key, generation)) return@execute

                    var finalBmp = bmp
                    var isHardware = false
                    if (preferHardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val hw = runCatching { bmp.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
                        if (hw != null) {
                            finalBmp = hw
                            isHardware = true
                        }
                    }

                    val entry = TileEntry(finalBmp, spec.contentVersion, isHardware, isPdf = true)
                    synchronized(lock) {
                        if (inFlight[key]?.token != token || isStale(key, generation)) return@execute
                        val existing = cache.get(key)
                        if (existing == null || existing.contentVersion <= entry.contentVersion) {
                            cache.put(key, entry)
                        } else {
                            return@execute
                        }
                    }
                    mainHandler.post(onTileReady)
                } finally {
                    inFlight.remove(key, inFlightEntry)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            inFlight.remove(key, inFlightEntry)
        }
    }

    fun invalidateTiles(pageId: String, zoomBucket: Int, tiles: Set<TileCoord>, darkMode: Boolean = false) {
        if (tiles.isEmpty()) return
        synchronized(lock) {
            for (coord in tiles) {
                val key = TileKey(pageId, zoomBucket, coord.col, coord.row, darkMode)
                cache.remove(key)
                inFlight.remove(key)
            }
        }
    }

    fun evictPdfTiles() {
        val evictedPageIds = HashSet<String>()
        synchronized(lock) {
            val snapshot = cache.snapshot()
            for ((k, v) in snapshot) {
                if (v.isPdf) {
                    cache.remove(k)
                    evictedPageIds.add(k.pageId)
                }
            }
        }
        if (evictedPageIds.isNotEmpty()) {
            inFlight.keys.removeIf { it.pageId in evictedPageIds }
        }
        inFlight.keys.removeIf { it.darkMode }
    }

    fun invalidatePage(pageId: String) {
        synchronized(lock) {
            val keys = cache.snapshot().keys
            for (k in keys) {
                if (k.pageId == pageId) cache.remove(k)
            }
        }
        inFlight.keys.removeIf { it.pageId == pageId }
    }

    fun invalidatePageOtherBuckets(pageId: String, keepBucket: Int) {
        synchronized(lock) {
            val keys = cache.snapshot().keys
            for (k in keys) {
                if (k.pageId == pageId && k.zoomBucket != keepBucket) cache.remove(k)
            }
        }
        inFlight.keys.removeIf { it.pageId == pageId && it.zoomBucket != keepBucket }
    }

    fun configureMemoryBudget(maxBytes: Int) {
        val targetKb = (maxBytes / 1024).coerceAtLeast(16 * 1024)
        synchronized(lock) {
            maxMemoryKb = targetKb
            cache.resize(targetKb)
        }
    }

    fun trimMemory(targetFraction: Float) {
        val clamped = targetFraction.coerceIn(0f, 1f)
        synchronized(lock) {
            cache.trimToSize((maxMemoryKb * clamped).toInt().coerceAtLeast(0))
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.evictAll()
        }
        inFlight.clear()
    }

    fun close() {
        clear()
        tileExecutor.shutdownNow()
    }

    private fun isStale(key: TileKey, generation: Long): Boolean {
        return key.pageId != activePageId ||
            key.zoomBucket != activeZoomBucket ||
            generation < viewportGeneration.get()
    }
}

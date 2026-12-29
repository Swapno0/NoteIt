package com.noteit.app.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.Build
import android.util.LruCache
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.ui.theme.ThemeTypefaces
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Handwriting-first memory budgets for [PageRasterCache] L1 in-memory bitmaps.
 * Shared across primary editor, split/popup secondary editor, and page overview thumbnails.
 */
object PageRasterCacheBudgets {
    private const val MB = 1024 * 1024

    fun memoryBudgetBytes(memoryClassMb: Int): Int = when {
        memoryClassMb >= 512 -> 160 * MB
        memoryClassMb >= 384 -> 96 * MB
        memoryClassMb >= 256 -> 56 * MB
        else -> 28 * MB
    }
}

/**
 * Immutable identity key for a pre-rendered page sheet bitmap (paper + template + all committed
 * images, blocks, highlighters, shapes, ink strokes, and text boxes).
 */
data class PageRasterKey(
    val pageId: String,
    val contentStamp: String,
    val template: PaperTemplate,
    val paperColorHex: String,
    val widthInt: Int,
    val heightInt: Int,
    val targetWidthPx: Int,
    val syncedBlocksHash: Int,
    val digest: String,
    val themeFontTag: String = ThemeTypefaces.FONT_TAG_SANS
) {
    val safePageId: String
        get() = pageId.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    val memoryKey: String
        get() = "$pageId|$targetWidthPx|$digest"

    val diskFileName: String
        get() = "${safePageId}_${targetWidthPx}_${digest}.png"

    companion object {
        fun create(
            pageId: String,
            contentStamp: String,
            template: PaperTemplate,
            paperColorHex: String,
            widthPt: Float,
            heightPt: Float,
            targetWidthPx: Int,
            syncedBlocksHash: Int = 0,
            themeFontTag: String = ThemeTypefaces.FONT_TAG_SANS
        ): PageRasterKey {
            val normalizedHex = PaperColorPalette.normalizePaperColorHex(paperColorHex)
            val wInt = ceil(widthPt.coerceAtLeast(300f)).toInt()
            val hInt = ceil(heightPt.coerceAtLeast(300f)).toInt()
            val safeTargetW = targetWidthPx.coerceIn(240, 1800)
            val stamp = PageBinaryCache.computeContentStamp(contentStamp)
            val raw = buildString(128) {
                append(pageId).append('|')
                append(stamp).append('|')
                append(template.name).append('|')
                append(normalizedHex.uppercase()).append('|')
                append(wInt).append('x').append(hInt).append('|')
                append(safeTargetW).append('|')
                append(syncedBlocksHash).append('|')
                append(themeFontTag)
            }
            val digest = fnv1a64Hex(raw)
            return PageRasterKey(
                pageId = pageId,
                contentStamp = stamp,
                template = template,
                paperColorHex = normalizedHex,
                widthInt = wInt,
                heightInt = hInt,
                targetWidthPx = safeTargetW,
                syncedBlocksHash = syncedBlocksHash,
                digest = digest,
                themeFontTag = themeFontTag
            )
        }

        private fun fnv1a64Hex(input: String): String {
            var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325UL
            val prime = 0x100000001b3L
            for (i in input.indices) {
                hash = hash xor input[i].code.toLong()
                hash *= prime
            }
            return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
        }
    }
}

/**
 * Two-tier (L1 RAM LRU + L2 persistent disk PNG) cache of pre-rendered handwritten page bitmaps.
 *
 * Gives handwritten notebooks Samsung Notes / PDF-class entry latency (~8-14 ms disk decode on
 * cold open, 0 ms on warm RAM hit) and locked 120 Hz scrolling (single GPU textured quad draw per
 * page with zero Main-thread stroke tessellation or RenderNode recording stalls).
 */
class PageRasterCache(
    cacheDir: File,
    maxMemoryBytes: Int = PageRasterCacheBudgets.memoryBudgetBytes(256)
) {
    companion object {
        fun canDrawBitmapOnCanvas(isHardwareBitmap: Boolean, isCanvasHardwareAccelerated: Boolean): Boolean =
            !isHardwareBitmap || isCanvasHardwareAccelerated

        fun canDrawOnCanvas(bitmap: Bitmap, canvas: Canvas): Boolean {
            val isHw = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                bitmap.config == Bitmap.Config.HARDWARE
            return canDrawBitmapOnCanvas(isHw, canvas.isHardwareAccelerated)
        }
    }

    private val rasterDir = File(cacheDir, "page_rasters").apply { mkdirs() }
    private val lock = Any()
    private var maxMemoryKb = (maxMemoryBytes / 1024).coerceAtLeast(16 * 1024)
    private var memoryCache = createCache(maxMemoryKb)

    private fun createCache(sizeKb: Int): LruCache<String, Bitmap> {
        return object : LruCache<String, Bitmap>(sizeKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    fun configureMemoryBudget(maxBytes: Int) {
        val targetKb = (maxBytes / 1024).coerceAtLeast(16 * 1024)
        synchronized(lock) {
            maxMemoryKb = targetKb
            memoryCache.resize(targetKb)
        }
    }

    /** Non-blocking O(1) L1 memory lookup safe inside `onDraw()`. */
    fun getMemoryCached(key: PageRasterKey): Bitmap? {
        val bmp = synchronized(lock) { memoryCache.get(key.memoryKey) }
        return bmp?.takeIf { !it.isRecycled }
    }

    /** Fast check for whether the exact PNG raster already exists on disk. */
    fun hasDiskCache(key: PageRasterKey): Boolean {
        val file = File(rasterDir, key.diskFileName)
        return file.isFile && file.length() > 64L
    }

    /**
     * Decodes an existing L2 disk raster PNG into L1 memory (~8-14 ms on flash storage),
     * preferring immutable GPU-backed [Bitmap.Config.HARDWARE] on API 26+ to avoid mid-scroll
     * CPU→GPU texture upload hitches. Falls back to `ARGB_8888` if hardware decode fails.
     * Call from a background I/O thread.
     */
    fun loadFromDisk(key: PageRasterKey): Bitmap? {
        getMemoryCached(key)?.let { return it }
        val file = File(rasterDir, key.diskFileName)
        if (!file.isFile || file.length() <= 64L) return null
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val hwOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.HARDWARE
                    inMutable = false
                }
                BitmapFactory.decodeFile(file.absolutePath, hwOpts)
            }.getOrNull()
        } else {
            null
        } ?: runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull() ?: return null
        synchronized(lock) {
            memoryCache.put(key.memoryKey, decoded)
        }
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        return decoded
    }

    /**
     * Renders [content] off-thread onto an ARGB_8888 [Bitmap], promotes it into L1 immediately,
     * and persists a lossless PNG atomically into L2 disk cache so subsequent opens/scrolls never
     * need to re-parse or re-tessellate the page.
     */
    fun renderAndCache(
        key: PageRasterKey,
        content: PageContent,
        imageDir: File?,
        persistToDisk: Boolean = true,
        storeInMemory: Boolean = true
    ): Bitmap? {
        getMemoryCached(key)?.let { return it }
        val scale = key.targetWidthPx.toFloat() / key.widthInt.coerceAtLeast(300).toFloat()
        val bmpW = key.targetWidthPx.coerceAtLeast(240)
        val bmpH = (key.heightInt * scale).roundToInt().coerceAtLeast(240)

        val bitmap = runCatching {
            Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        val canvas = Canvas(bitmap)
        val scaleMatrix = Matrix().apply { setScale(scale, scale) }
        canvas.save()
        canvas.scale(scale, scale)
        PageTemplateRenderer.drawTemplate(
            canvas = canvas,
            width = key.widthInt.toFloat(),
            height = key.heightInt.toFloat(),
            template = key.template,
            paperColorHex = key.paperColorHex,
            fontTag = key.themeFontTag
        )
        val isDark = PaperColorPalette.isDarkPaper(key.paperColorHex)
        StrokeCanvasRenderer.renderPageContent(
            canvas = canvas,
            content = content,
            imageDir = imageDir,
            isDarkPaper = isDark,
            strokeToScreenMatrix = scaleMatrix,
            viewportBounds = null,
            useInkRenderer = true,
            allowSyncNativeBuild = true,
            fontTag = key.themeFontTag
        )
        canvas.restore()

        // Write disk PNG BEFORE promoting to immutable HARDWARE memory (compress needs software pixels).
        if (persistToDisk) {
            writeDiskPngAtomically(key, bitmap)
        }
        if (!storeInMemory) {
            bitmap.recycle()
            return null
        }

        val cachedBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hw = runCatching { bitmap.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
            if (hw != null) {
                bitmap.recycle()
                hw
            } else {
                bitmap
            }
        } else {
            bitmap
        }
        synchronized(lock) {
            memoryCache.put(key.memoryKey, cachedBitmap)
        }
        return cachedBitmap
    }

    private fun writeDiskPngAtomically(key: PageRasterKey, bitmap: Bitmap) {
        runCatching {
            if (!rasterDir.exists()) rasterDir.mkdirs()
            val target = File(rasterDir, key.diskFileName)
            val tmp = File(rasterDir, "${key.diskFileName}.${Thread.currentThread().id}.tmp")
            try {
                FileOutputStream(tmp).buffered().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (!tmp.renameTo(target)) {
                    target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                throw t
            }
            // Remove older versions for this same page & resolution so disk stays compact.
            val prefix = "${key.safePageId}_${key.targetWidthPx}_"
            rasterDir.listFiles { f ->
                f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".png") && f.name != key.diskFileName
            }?.forEach { old -> runCatching { old.delete() } }
        }
    }

    fun deletePage(pageId: String) {
        val safe = pageId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val prefix = "${safe}_"
        runCatching {
            rasterDir.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.forEach { runCatching { it.delete() } }
        }
        synchronized(lock) {
            val snap = memoryCache.snapshot()
            for (k in snap.keys) {
                if (k.startsWith("$pageId|")) {
                    memoryCache.remove(k)
                }
            }
        }
    }

    fun trimMemory(targetFraction: Float) {
        val clamped = targetFraction.coerceIn(0f, 1f)
        synchronized(lock) {
            memoryCache.trimToSize((maxMemoryKb * clamped).toInt().coerceAtLeast(0))
        }
    }

    fun clearMemory() {
        synchronized(lock) {
            memoryCache.evictAll()
        }
    }

    fun pruneDiskCache(maxBytes: Long = 160L * 1024L * 1024L) {
        runCatching {
            val files = rasterDir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: return
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            val oldestFirst = files.sortedBy { it.lastModified() }
            for (f in oldestFirst) {
                if (total <= maxBytes * 3 / 4) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        }
    }
}

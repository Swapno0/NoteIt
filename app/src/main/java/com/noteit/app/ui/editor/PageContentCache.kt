package com.noteit.app.ui.editor

import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CompactStrokePointList
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent

/**
 * Handwriting-first memory budgets and heap-weight estimation for decoded [PageContent] caches
 * shared by both primary and secondary (split/popup) editors.
 */
object PageContentCacheBudgets {

    private const val MB = 1024 * 1024

    fun primaryBudgetBytes(memoryClassMb: Int): Int = when {
        memoryClassMb >= 512 -> 48 * MB
        memoryClassMb >= 384 -> 36 * MB
        memoryClassMb >= 256 -> 24 * MB
        else -> 16 * MB
    }

    fun secondaryBudgetBytes(memoryClassMb: Int): Int = when {
        memoryClassMb >= 512 -> 24 * MB
        memoryClassMb >= 384 -> 18 * MB
        memoryClassMb >= 256 -> 12 * MB
        else -> 8 * MB
    }

    fun sharedBudgetBytes(memoryClassMb: Int): Int = when {
        memoryClassMb >= 512 -> 64 * MB
        memoryClassMb >= 384 -> 48 * MB
        memoryClassMb >= 256 -> 32 * MB
        else -> 20 * MB
    }

    internal fun estimateStrokeBytes(stroke: InkStroke): Long {
        var bytes = if (stroke.points is CompactStrokePointList) {
            128L + stroke.points.size * 8L
        } else {
            256L + stroke.points.size * 48L
        }
        stroke.inkInputBatchBase64?.let { bytes += it.length * 2L }
        stroke.inkMeshBase64?.let { bytes += it.length * 2L }
        return bytes
    }

    internal fun estimateBlockBytes(block: CanvasBlock): Long {
        var bytes = 512L + block.title.length * 2L + block.body.length * 2L
        for (tab in block.tabs) {
            bytes += 128L + tab.title.length * 2L + tab.body.length * 2L
        }
        for (col in block.columns) {
            bytes += 128L + col.header.length * 2L + col.body.length * 2L
        }
        return bytes
    }

    /**
     * Estimates decoded JVM heap bytes of a [PageContent] instance so caches can hold many light
     * pages (~120–200+) while bounding memory cleanly on dense pages.
     */
    fun estimatePageContentBytes(content: PageContent): Int {
        var bytes = 1024L // base PageContent + empty collections overhead
        for (stroke in content.strokes) {
            bytes += estimateStrokeBytes(stroke)
        }
        for (block in content.blocks) {
            bytes += estimateBlockBytes(block)
        }
        bytes += content.shapes.size * 128L
        for (tb in content.textBoxes) {
            bytes += 256L + tb.text.length * 2L
        }
        bytes += content.images.size * 256L
        return bytes.coerceIn(1024L, Int.MAX_VALUE.toLong()).toInt()
    }
}

/**
 * Thread-safe byte-budgeted LRU cache for decoded [PageContent] objects.
 * Fires [onEvicted] whenever an entry is evicted due to capacity or memory trim so callers can
 * flush dirty unsaved pages safely without data loss.
 */
class WeightedPageContentCache(
    private val maxBytes: Int,
    private val onEvicted: (pageId: String, content: PageContent) -> Unit = { _, _ -> },
    private val isProtectedOnPut: ((String) -> Boolean)? = null
) {
    private data class Entry(
        val content: PageContent,
        val bytes: Int
    )

    private val lock = Any()
    private val map = LinkedHashMap<String, Entry>(32, 0.75f, true)
    private var totalBytes: Long = 0L

    fun get(pageId: String): PageContent? = synchronized(lock) {
        map[pageId]?.content
    }

    fun put(pageId: String, content: PageContent): PageContent? {
        val weight = PageContentCacheBudgets.estimatePageContentBytes(content)
        val evicted = ArrayList<Pair<String, PageContent>>()
        val previous = synchronized(lock) {
            val prev = map.put(pageId, Entry(content, weight))
            if (prev != null) {
                totalBytes -= prev.bytes
            }
            totalBytes += weight
            evictToLimitLocked(maxBytes.toLong(), evicted, isProtected = isProtectedOnPut)
            prev?.content
        }
        for ((evictedId, evictedContent) in evicted) {
            onEvicted(evictedId, evictedContent)
        }
        return previous
    }

    fun remove(pageId: String): PageContent? = synchronized(lock) {
        val removed = map.remove(pageId) ?: return null
        totalBytes = (totalBytes - removed.bytes).coerceAtLeast(0L)
        removed.content
    }

    fun currentBytes(): Int = synchronized(lock) {
        totalBytes.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    fun size(): Int = synchronized(lock) { map.size }

    /**
     * Evicts least-recently-used unprotected entries until total weight is at or below [targetBytes].
     * Protected entries (such as dirty unsaved pages or the currently active page) are skipped.
     */
    fun trimCleanEntries(targetBytes: Int, isProtected: (String) -> Boolean) {
        val evicted = ArrayList<Pair<String, PageContent>>()
        synchronized(lock) {
            evictToLimitLocked(targetBytes.coerceAtLeast(0).toLong(), evicted, isProtected)
        }
        for ((evictedId, evictedContent) in evicted) {
            onEvicted(evictedId, evictedContent)
        }
    }

    private fun evictToLimitLocked(
        limitBytes: Long,
        outEvicted: MutableList<Pair<String, PageContent>>,
        isProtected: ((String) -> Boolean)?
    ) {
        if (totalBytes <= limitBytes) return
        val it = map.entries.iterator()
        while (totalBytes > limitBytes && it.hasNext()) {
            val entry = it.next()
            if (isProtected != null && isProtected(entry.key)) {
                continue
            }
            // Keep at least the newly inserted single huge entry when evicting during put
            if (isProtected == null && map.size <= 1) {
                break
            }
            totalBytes = (totalBytes - entry.value.bytes).coerceAtLeast(0L)
            outEvicted.add(entry.key to entry.value.content)
            it.remove()
        }
    }
}

package com.noteit.app.ink

import com.noteit.app.model.PaperTemplate
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Cache identity key for a pooled per-page GPU [android.graphics.RenderNode] in [HandwritingCanvasView].
 * Any visual change to page dimensions, template, paper color, PDF bitmap, dark mode, or zoom bucket
 * produces a distinct key so stale pixels are never shown.
 */
data class PageSheetRenderKey(
    val pageId: String,
    val widthInt: Int,
    val heightInt: Int,
    val template: PaperTemplate,
    val paperColorHex: String,
    val pdfBitmapIdentity: Int,
    val isDarkPaper: Boolean,
    val scaleBucket: Int,
    val themeFontTag: String = ThemeTypefaces.FONT_TAG_SANS
) {
    companion object {
        // Bucket zoom levels logarithmically (~25% step) so gentle pinch jitter or neighbor fit
        // differences don't thrash RenderNodes while real zoom-ins re-record at crisp fidelity.
        private const val SCALE_STEP_LN = 0.22314355f // ln(1.25)

        fun computeScaleBucket(scale: Float): Int {
            val safe = scale.coerceIn(0.1f, 32f)
            return (ln(safe) / SCALE_STEP_LN).roundToInt()
        }
    }
}

/**
 * Pure-Kotlin LRU policy backing [HandwritingCanvasView]'s per-page [android.graphics.RenderNode]
 * pool, supporting deterministic eviction callbacks and memory-pressure trimming.
 */
class RenderNodeLruPolicy<K, V>(
    private val maxEntries: Int,
    private val onEvict: (K, V) -> Unit = { _, _ -> }
) {
    private val safeMax = maxEntries.coerceAtLeast(1)
    private val map = LinkedHashMap<K, V>(safeMax + 2, 0.75f, true)

    fun get(key: K): V? = map[key]

    fun put(key: K, value: V): V? {
        val prev = map.put(key, value)
        while (map.size > safeMax) {
            val eldest = map.entries.iterator().next()
            map.remove(eldest.key)
            onEvict(eldest.key, eldest.value)
        }
        return prev
    }

    fun remove(key: K): V? = map.remove(key)

    fun values(): Collection<V> = map.values

    fun size(): Int = map.size

    fun trimKeeping(keepKeys: Set<K>) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.key !in keepKeys) {
                it.remove()
                onEvict(entry.key, entry.value)
            }
        }
    }

    fun clear() {
        val snapshot = map.entries.toList()
        map.clear()
        for ((k, v) in snapshot) {
            onEvict(k, v)
        }
    }
}

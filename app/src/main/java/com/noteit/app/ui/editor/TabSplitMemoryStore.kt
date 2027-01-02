package com.noteit.app.ui.editor

import android.content.Context
import android.content.SharedPreferences
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.TabSplitConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly local per-tab split-screen memory (never synced to Drive).
 * Remembers each notebook's or document's last split partner, ratio, and side order
 * even after its tab is closed and later reopened or after app restarts.
 */
class TabSplitMemoryStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val cache = ConcurrentHashMap<String, TabSplitConfig>()

    init {
        for ((key, value) in prefs.all) {
            val raw = value as? String ?: continue
            val decoded = runCatching { json.decodeFromString<TabSplitConfig>(raw) }.getOrNull()
            if (decoded != null) {
                cache[key] = decoded
            }
        }
    }

    private fun keyFor(itemId: String, kind: EditorTabKind): String = "${kind.name}_$itemId"

    fun get(itemId: String, kind: EditorTabKind): TabSplitConfig? =
        cache[keyFor(itemId, kind)]

    fun set(itemId: String, kind: EditorTabKind, split: TabSplitConfig) {
        if (itemId.isBlank() || split.secondaryId.isBlank()) return
        val normalized = split.copy(splitRatio = split.splitRatio.coerceIn(0.25f, 0.75f))
        val key = keyFor(itemId, kind)
        val prev = cache.put(key, normalized)
        if (prev != normalized) {
            prefs.edit().putString(key, json.encodeToString(normalized)).apply()
        }
    }

    fun clear(itemId: String, kind: EditorTabKind) {
        val key = keyFor(itemId, kind)
        if (cache.remove(key) != null) {
            prefs.edit().remove(key).apply()
        }
    }

    fun clearReferencesTo(targetId: String, targetKind: EditorTabKind) {
        val editor = prefs.edit()
        var changed = false
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val split = entry.value
            if (split.secondaryId == targetId && split.secondaryKind == targetKind) {
                iterator.remove()
                editor.remove(entry.key)
                changed = true
            }
        }
        if (changed) {
            editor.apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "noteit_tab_split_memory"
    }
}

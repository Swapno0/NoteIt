package com.noteit.app.model

/**
 * Shared cycle-breaking, dangling-parent-normalizing, and topological ordering utilities
 * used by Notebook folders, Document folders, UI sidebars/dialogs, and Google Drive sync.
 */
object FolderTreeSanitizer {

    /**
     * Returns a map of `folderId -> safeParentId` where:
     * - Any parent not present in [items] is normalized to `null` (root).
     * - Any self-parent or multi-node cycle is broken deterministically by promoting the
     *   cycle member with the lexicographically smallest `id` to `null`.
     */
    fun <T> sanitizeFolderParents(
        items: List<T>,
        idOf: (T) -> String,
        parentIdOf: (T) -> String?
    ): Map<String, String?> {
        if (items.isEmpty()) return emptyMap()
        val ids = items.mapTo(HashSet(items.size)) { idOf(it) }
        val parents = LinkedHashMap<String, String?>(items.size)
        for (item in items) {
            val id = idOf(item)
            val rawParent = parentIdOf(item)
            parents[id] = when {
                rawParent == null -> null
                rawParent == id -> null
                rawParent !in ids -> null
                else -> rawParent
            }
        }

        // 0 = unvisited, 1 = visiting (on current chain), 2 = done
        val state = HashMap<String, Int>(items.size)
        for (id in parents.keys.sorted()) {
            if (state[id] == 2) continue
            val chain = mutableListOf<String>()
            val indexInChain = HashMap<String, Int>()
            var cursor: String? = id
            while (cursor != null) {
                val st = state[cursor] ?: 0
                if (st == 2) break
                if (st == 1) {
                    val startIdx = indexInChain[cursor] ?: 0
                    val cycle = chain.subList(startIdx, chain.size)
                    val breaker = cycle.minOrNull()
                    if (breaker != null) {
                        parents[breaker] = null
                    }
                    break
                }
                state[cursor] = 1
                indexInChain[cursor] = chain.size
                chain.add(cursor)
                cursor = parents[cursor]
            }
            for (node in chain) {
                state[node] = 2
            }
        }
        return parents
    }

    /**
     * Groups [items] by sanitized parent ID so no folder can ever disappear in a cycle or
     * beneath a deleted/missing parent.
     */
    fun <T> buildSafeChildrenMap(
        items: List<T>,
        idOf: (T) -> String,
        parentIdOf: (T) -> String?
    ): Map<String?, List<T>> {
        val sanitized = sanitizeFolderParents(items, idOf, parentIdOf)
        return items.groupBy { sanitized[idOf(it)] }
    }

    /**
     * Orders folders strictly parent-first across arbitrary nesting depths (depth 0, 1, 2, 3, ...),
     * breaking cycles and rescuing missing parents cleanly via [sanitizeFolderParents].
     */
    fun <T> topologicalParentFirst(
        items: List<T>,
        idOf: (T) -> String,
        parentIdOf: (T) -> String?,
        tieBreaker: Comparator<T>
    ): List<T> {
        if (items.size <= 1) return items
        val sanitized = sanitizeFolderParents(items, idOf, parentIdOf)
        val depthCache = HashMap<String, Int>(items.size)
        fun depth(id: String): Int {
            depthCache[id]?.let { return it }
            val parent = sanitized[id]
            val d = if (parent == null) 0 else depth(parent) + 1
            depthCache[id] = d
            return d
        }
        return items.sortedWith(compareBy<T> { depth(idOf(it)) }.then(tieBreaker))
    }
}

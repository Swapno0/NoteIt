package com.noteit.app.ui.library

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.model.FolderOrder

/** The DAO supplies alphabetical order. Unranked siblings keep that order after ranked ones. */
internal fun orderedFolders(folders: List<FolderEntity>, orders: List<FolderOrder>): List<FolderEntity> {
    if (orders.isEmpty()) return folders
    val byParent = orders.associateBy { it.parentId }
    return folders.groupBy { it.parentFolderId }.flatMap { (parentId, siblings) ->
        val order = byParent[parentId] ?: return@flatMap siblings
        val ranks = order.ids.withIndex().associate { it.value to it.index }
        siblings.sortedBy { ranks[it.id] ?: Int.MAX_VALUE }
    }
}

internal data class FolderRow(val folder: FolderEntity, val depth: Int)

internal fun folderRows(
    children: Map<String?, List<FolderEntity>>,
    expanded: Set<String>? = null
): List<FolderRow> = buildList {
    val stack = ArrayDeque<FolderRow>()
    fun push(parent: String?, depth: Int) {
        children[parent].orEmpty().asReversed().forEach { stack.addLast(FolderRow(it, depth)) }
    }
    push(null, 0)
    // Each Room id has exactly one parent. Cycles cannot be reached from the root.
    while (stack.isNotEmpty()) {
        val row = stack.removeLast()
        add(row)
        if (expanded == null || row.folder.id in expanded) push(row.folder.id, row.depth + 1)
    }
}

internal fun reorderedIds(siblings: List<FolderEntity>, fromId: String, toId: String): List<String>? {
    val from = siblings.indexOfFirst { it.id == fromId }
    val to = siblings.indexOfFirst { it.id == toId }
    if (from < 0 || to < 0 || from == to) return null
    return siblings.mapTo(ArrayList()) { it.id }.apply { add(to, removeAt(from)) }
}

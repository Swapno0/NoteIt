package com.noteit.app.ui.library

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.FolderTreeSanitizer

/** The DAO supplies alphabetical order. Unranked siblings keep that order after ranked ones. */
internal fun orderedFolders(folders: List<FolderEntity>, orders: List<FolderOrder>): List<FolderEntity> {
    if (orders.isEmpty()) return folders
    val byParent = orders.associateBy { it.parentId }
    val safeParents = FolderTreeSanitizer.sanitizeFolderParents(folders, { it.id }, { it.parentFolderId })
    return folders.groupBy { safeParents[it.id] }.flatMap { (parentId, siblings) ->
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
    val visited = HashSet<String>()
    fun push(parent: String?, depth: Int) {
        children[parent].orEmpty().asReversed().forEach { stack.addLast(FolderRow(it, depth)) }
    }
    push(null, 0)
    while (stack.isNotEmpty()) {
        val row = stack.removeLast()
        if (!visited.add(row.folder.id)) continue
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

internal sealed interface FolderDropTarget {
    data class Between(
        val parentId: String?,
        val insertIndex: Int,
        val anchorRowIndex: Int,
        val placeAfterAnchor: Boolean,
        val depth: Int
    ) : FolderDropTarget

    data class IntoFolder(
        val parentFolderId: String,
        val rowIndex: Int
    ) : FolderDropTarget

    data object RootEnd : FolderDropTarget
}

internal fun computeDroppedSiblingIds(
    orderedFolders: List<FolderEntity>,
    folderId: String,
    targetParentId: String?,
    insertIndex: Int?
): List<String> {
    val siblings = orderedFolders
        .filter { it.parentFolderId == targetParentId && it.id != folderId }
        .map { it.id }
        .toMutableList()
    val index = (insertIndex ?: siblings.size).coerceIn(0, siblings.size)
    siblings.add(index, folderId)
    return siblings
}

internal fun resolveFolderDropTarget(
    rows: List<FolderRow>,
    allFolders: List<FolderEntity>,
    draggedId: String,
    hoveredRowIndex: Int,
    fractionInRow: Float,
    outdentLevels: Int = 0
): FolderDropTarget? {
    val draggedFolder = allFolders.firstOrNull { it.id == draggedId } ?: return null

    fun isNoOpBetween(parentId: String?, insertIndex: Int): Boolean {
        val oldIds = allFolders.filter { it.parentFolderId == parentId }.map { it.id }
        val newIds = computeDroppedSiblingIds(allFolders, draggedId, parentId, insertIndex)
        return draggedFolder.parentFolderId == parentId && newIds == oldIds
    }

    fun indexBefore(target: FolderEntity): Int =
        allFolders
            .filter { it.parentFolderId == target.parentFolderId && it.id != draggedId }
            .indexOfFirst { it.id == target.id }
            .coerceAtLeast(0)

    fun indexAfter(target: FolderEntity): Int = indexBefore(target) + 1

    if (hoveredRowIndex < 0) {
        if (rows.isEmpty() || isNoOpBetween(null, 0)) return null
        return FolderDropTarget.Between(
            parentId = null,
            insertIndex = 0,
            anchorRowIndex = 0,
            placeAfterAnchor = false,
            depth = 0
        )
    }

    if (hoveredRowIndex >= rows.size) {
        val rootSiblings = allFolders.filter { it.parentFolderId == null }
        if (draggedFolder.parentFolderId == null && rootSiblings.lastOrNull()?.id == draggedId) {
            return null
        }
        return FolderDropTarget.RootEnd
    }

    val targetRow = rows[hoveredRowIndex]
    val targetFolder = targetRow.folder
    if (targetFolder.id == draggedId) return null

    val canMoveIntoTarget = NoteRepository.canMoveFolder(draggedId, targetFolder.id, allFolders)
    val canMoveBesideTarget = NoteRepository.canMoveFolder(draggedId, targetFolder.parentFolderId, allFolders)
    if (!canMoveIntoTarget && !canMoveBesideTarget) return null

    // Hovering the dragged folder's direct parent cannot re-nest into itself; top half pulls it out before the parent.
    if (targetFolder.id == draggedFolder.parentFolderId) {
        if (fractionInRow < 0.5f && canMoveBesideTarget) {
            val idx = indexBefore(targetFolder)
            return if (isNoOpBetween(targetFolder.parentFolderId, idx)) null
            else FolderDropTarget.Between(
                parentId = targetFolder.parentFolderId,
                insertIndex = idx,
                anchorRowIndex = hoveredRowIndex,
                placeAfterAnchor = false,
                depth = targetRow.depth
            )
        }
        return null
    }

    if (fractionInRow < 0.25f) {
        if (!canMoveBesideTarget) return null
        val idx = indexBefore(targetFolder)
        return if (isNoOpBetween(targetFolder.parentFolderId, idx)) null
        else FolderDropTarget.Between(
            parentId = targetFolder.parentFolderId,
            insertIndex = idx,
            anchorRowIndex = hoveredRowIndex,
            placeAfterAnchor = false,
            depth = targetRow.depth
        )
    }

    if (fractionInRow <= 0.75f) {
        return if (canMoveIntoTarget) FolderDropTarget.IntoFolder(targetFolder.id, hoveredRowIndex) else null
    }

    val nextRow = run {
        val immediate = rows.getOrNull(hoveredRowIndex + 1)
        if (immediate != null && immediate.folder.id == draggedId) {
            rows.getOrNull(hoveredRowIndex + 2)
        } else {
            immediate
        }
    }

    if (nextRow != null && nextRow.folder.parentFolderId == targetFolder.id) {
        if (!canMoveIntoTarget) return null
        return if (isNoOpBetween(targetFolder.id, 0)) null
        else FolderDropTarget.Between(
            parentId = targetFolder.id,
            insertIndex = 0,
            anchorRowIndex = hoveredRowIndex,
            placeAfterAnchor = true,
            depth = targetRow.depth + 1
        )
    }

    var anchor = targetFolder
    var anchorDepth = targetRow.depth
    if (outdentLevels > 0 && (nextRow == null || nextRow.depth < targetRow.depth)) {
        val minDepth = nextRow?.depth ?: 0
        val byId = allFolders.associateBy { it.id }
        var remaining = outdentLevels
        while (remaining > 0 && anchorDepth > minDepth) {
            val parentId = anchor.parentFolderId ?: break
            val parent = byId[parentId] ?: break
            anchor = parent
            anchorDepth--
            remaining--
        }
    }

    if (!NoteRepository.canMoveFolder(draggedId, anchor.parentFolderId, allFolders)) return null
    val idx = indexAfter(anchor)
    return if (isNoOpBetween(anchor.parentFolderId, idx)) null
    else FolderDropTarget.Between(
        parentId = anchor.parentFolderId,
        insertIndex = idx,
        anchorRowIndex = hoveredRowIndex,
        placeAfterAnchor = true,
        depth = anchorDepth
    )
}

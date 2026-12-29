package com.noteit.app

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.FoldersIndexPayload
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.mergeFolderOrders
import com.noteit.app.ui.library.FolderDropTarget
import com.noteit.app.ui.library.computeDroppedSiblingIds
import com.noteit.app.ui.library.folderRows
import com.noteit.app.ui.library.orderedFolders
import com.noteit.app.ui.library.reorderedIds
import com.noteit.app.ui.library.resolveFolderDropTarget
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderOrderTest {
    private val a = FolderEntity("a", "Art")
    private val b = FolderEntity("b", "Biology")
    private val x = FolderEntity("x", "X", "a")
    private val y = FolderEntity("y", "Y", "a")
    private val root = FolderOrder(null, listOf("b", "a"), 10)
    private val nested = FolderOrder("a", listOf("y", "x"), 20)

    @Test fun dragOnlyReordersSiblingsInEitherDirection() {
        val roots = listOf(a, b, x.copy(parentFolderId = null))
        assertEquals(listOf("b", "x", "a"), reorderedIds(roots, "a", "x"))
        assertEquals(listOf("x", "a", "b"), reorderedIds(roots, "x", "a"))
        assertNull(reorderedIds(roots, "a", "y"))
        assertNull(reorderedIds(roots, "b", "b"))
    }

    @Test fun draggingParentKeepsSubtreeAndCustomChildOrder() {
        val sorted = orderedFolders(listOf(a, b, x, y), listOf(root, nested))
        val groups = sorted.groupBy { it.parentFolderId }
        assertEquals(listOf(b, a), folderRows(groups, emptySet()).map { it.folder })
        assertEquals(listOf(b, a, y, x), folderRows(groups, setOf("a")).map { it.folder })
    }

    @Test fun staleIdsCannotRestoreDeletedFoldersOrMoveFoldersBack() {
        val moved = x.copy(parentFolderId = null)
        val extra = FolderEntity("c", "Chemistry")
        val folders = listOf(a, extra, moved, y)
        val sorted = orderedFolders(folders, listOf(root, nested))
        assertEquals(listOf(a, extra, moved), sorted.filter { it.parentFolderId == null })
        assertEquals(listOf(y), sorted.filter { it.parentFolderId == "a" })
    }

    @Test fun twoDevicesMergeByParentAndConvergeOnTies() {
        val other = root.copy(ids = root.ids.reversed())
        val a = listOf(root, nested)
        val b = listOf(other)
        assertEquals(a, mergeFolderOrders(a, b))
        assertEquals(a, mergeFolderOrders(b, a))
        val newer = other.copy(updatedAt = 11)
        assertEquals(listOf(newer, nested), mergeFolderOrders(a, listOf(newer)))
    }

    @Test fun existingDriveIndexesAndCustomOrderRoundTrip() {
        val json = PageContentSerializer.json
        val legacy = json.decodeFromString<FoldersIndexPayload>("""{"updatedAt":12,"folders":[]}""")
        assertEquals(emptyList<FolderOrder>(), legacy.orders)
        val custom = legacy.copy(orders = listOf(root, nested))
        assertEquals(custom, json.decodeFromString<FoldersIndexPayload>(json.encodeToString(custom)))
    }

    @Test fun computeDroppedSiblingIdsInsertsAtRequestedPositionAndAcrossParents() {
        val all = listOf(a, b, x, y)
        assertEquals(listOf("b", "a"), computeDroppedSiblingIds(all, "b", null, 0))
        assertEquals(listOf("x", "b", "y"), computeDroppedSiblingIds(all, "b", "a", 1))
        assertEquals(listOf("x", "y", "b"), computeDroppedSiblingIds(all, "b", "a", null))
        assertEquals(listOf("a", "b", "x"), computeDroppedSiblingIds(all, "x", null, 5))
    }

    @Test fun resolveFolderDropTargetReordersNestsAndPullsChildOutToRoot() {
        val grand = FolderEntity("g", "Grand", "x")
        val all = listOf(a, x, grand, y, b)
        val rows = folderRows(all.groupBy { it.parentFolderId }, setOf("a", "x"))
        // rows = [a(0), x(1), g(2), y(1), b(0)]

        // Dragging a root folder to bottom edge of another root places it after that root
        assertEquals(
            FolderDropTarget.Between(parentId = null, insertIndex = 1, anchorRowIndex = 4, placeAfterAnchor = true, depth = 0),
            resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = 4, fractionInRow = 0.9f)
        )
        // Dragging a root folder into middle of another root nests it
        assertEquals(
            FolderDropTarget.IntoFolder(parentFolderId = "b", rowIndex = 4),
            resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = 4, fractionInRow = 0.5f)
        )
        // Dragging an only child (g) above its parent (x) pulls it into grandparent (a) before x
        assertEquals(
            FolderDropTarget.Between(parentId = "a", insertIndex = 0, anchorRowIndex = 1, placeAfterAnchor = false, depth = 1),
            resolveFolderDropTarget(rows, all, draggedId = "g", hoveredRowIndex = 1, fractionInRow = 0.2f)
        )
        // Dragging child (x) to top half of its own direct parent (a) pulls it out to root above a
        assertEquals(
            FolderDropTarget.Between(parentId = null, insertIndex = 0, anchorRowIndex = 0, placeAfterAnchor = false, depth = 0),
            resolveFolderDropTarget(rows, all, draggedId = "x", hoveredRowIndex = 0, fractionInRow = 0.3f)
        )
        // Dragging child (x) to bottom half of its own direct parent (a) is a no-op
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "x", hoveredRowIndex = 0, fractionInRow = 0.8f))
        // Dragging child (x) below last row returns RootEnd
        assertEquals(
            FolderDropTarget.RootEnd,
            resolveFolderDropTarget(rows, all, draggedId = "x", hoveredRowIndex = rows.size, fractionInRow = 1f)
        )
        // Dragging child (x) to top edge of root sibling b places it at root between a and b
        assertEquals(
            FolderDropTarget.Between(parentId = null, insertIndex = 1, anchorRowIndex = 4, placeAfterAnchor = false, depth = 0),
            resolveFolderDropTarget(rows, all, draggedId = "x", hoveredRowIndex = 4, fractionInRow = 0.1f)
        )
        // Dragging root (b) into bottom edge of expanded parent (a) inserts as first child of a
        assertEquals(
            FolderDropTarget.Between(parentId = "a", insertIndex = 0, anchorRowIndex = 0, placeAfterAnchor = true, depth = 1),
            resolveFolderDropTarget(rows, all, draggedId = "b", hoveredRowIndex = 0, fractionInRow = 0.9f)
        )
        // Dragging grandchild (g) from Parent A into Parent B (middle band)
        assertEquals(
            FolderDropTarget.IntoFolder(parentFolderId = "b", rowIndex = 4),
            resolveFolderDropTarget(rows, all, draggedId = "g", hoveredRowIndex = 4, fractionInRow = 0.5f)
        )
        // Cycle & self protection
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = 0, fractionInRow = 0.5f))
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = 1, fractionInRow = 0.5f))
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = 2, fractionInRow = 0.5f))
    }

    @Test fun resolveFolderDropTargetHandlesOnlyChildAndOutdentAndNoOps() {
        val all = listOf(a, x, b)
        val rows = folderRows(all.groupBy { it.parentFolderId }, setOf("a"))
        // rows = [a(0), x(1), b(0)]

        // Only child can be dragged above root list
        assertEquals(
            FolderDropTarget.Between(parentId = null, insertIndex = 0, anchorRowIndex = 0, placeAfterAnchor = false, depth = 0),
            resolveFolderDropTarget(rows, all, draggedId = "x", hoveredRowIndex = -1, fractionInRow = 0f)
        )
        // Last root folder dragged past end is a no-op
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "b", hoveredRowIndex = rows.size, fractionInRow = 1f))
        // First root folder dragged above top is a no-op
        assertNull(resolveFolderDropTarget(rows, all, draggedId = "a", hoveredRowIndex = -1, fractionInRow = 0f))

        // Outdenting on bottom edge of last grandchild pops up to parent/root level
        val grand = FolderEntity("g", "Grand", "x")
        val grand2 = FolderEntity("g2", "Grand2", "x")
        val deepAll = listOf(a, x, grand, grand2)
        val deepRows = folderRows(deepAll.groupBy { it.parentFolderId }, setOf("a", "x"))
        // deepRows = [a(0), x(1), g(2), g2(2)]
        // Pull g2 left by 1 level while hovering bottom of g -> child of a right after x
        assertEquals(
            FolderDropTarget.Between(parentId = "a", insertIndex = 1, anchorRowIndex = 2, placeAfterAnchor = true, depth = 1),
            resolveFolderDropTarget(deepRows, deepAll, draggedId = "g2", hoveredRowIndex = 2, fractionInRow = 0.9f, outdentLevels = 1)
        )
        // Pull g2 left by 2 levels while hovering bottom of g -> root right after a
        assertEquals(
            FolderDropTarget.Between(parentId = null, insertIndex = 1, anchorRowIndex = 2, placeAfterAnchor = true, depth = 0),
            resolveFolderDropTarget(deepRows, deepAll, draggedId = "g2", hoveredRowIndex = 2, fractionInRow = 0.9f, outdentLevels = 2)
        )
    }
}

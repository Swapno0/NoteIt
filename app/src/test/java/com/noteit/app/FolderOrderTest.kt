package com.noteit.app

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.FoldersIndexPayload
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.mergeFolderOrders
import com.noteit.app.ui.library.folderRows
import com.noteit.app.ui.library.orderedFolders
import com.noteit.app.ui.library.reorderedIds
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
}

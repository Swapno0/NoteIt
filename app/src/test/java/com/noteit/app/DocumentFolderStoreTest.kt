package com.noteit.app

import com.noteit.app.documents.DocumentFolder
import com.noteit.app.documents.DocumentFolderLogic
import com.noteit.app.documents.DocumentFoldersPayload
import com.noteit.app.model.FolderOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentFolderStoreTest {

    @Test
    fun cycleDetectionRejectsSelfAndDescendants() {
        val root = DocumentFolder(id = "f1", name = "Root")
        val child = DocumentFolder(id = "f2", name = "Child", parentFolderId = "f1")
        val grand = DocumentFolder(id = "f3", name = "Grand", parentFolderId = "f2")
        val other = DocumentFolder(id = "f4", name = "Other")
        val map = listOf(root, child, grand, other).associateBy { it.id }

        assertTrue(DocumentFolderLogic.wouldCreateCycle("f1", "f1", map))
        assertTrue(DocumentFolderLogic.wouldCreateCycle("f1", "f2", map))
        assertTrue(DocumentFolderLogic.wouldCreateCycle("f1", "f3", map))
        assertFalse(DocumentFolderLogic.wouldCreateCycle("f1", "f4", map))
        assertFalse(DocumentFolderLogic.wouldCreateCycle("f3", null, map))
    }

    @Test
    fun effectiveFolderIdFallsBackToRootForOrphansOrLegacyNotebookFolders() {
        val valid = setOf("doc-folder-1", "doc-folder-2")
        assertEquals("doc-folder-1", DocumentFolderLogic.effectiveFolderId("doc-folder-1", valid))
        assertNull(DocumentFolderLogic.effectiveFolderId("legacy-notebook-folder", valid))
        assertNull(DocumentFolderLogic.effectiveFolderId(null, valid))
    }

    @Test
    fun breadcrumbsAndTreeRowsRespectExpansionAndCustomOrder() {
        val f1 = DocumentFolder(id = "a", name = "Alpha")
        val f2 = DocumentFolder(id = "b", name = "Beta")
        val f3 = DocumentFolder(id = "c", name = "Child", parentFolderId = "b")
        val payload = DocumentFoldersPayload(
            folders = listOf(f1, f2, f3, DocumentFolder(id = "del", name = "Deleted", isDeleted = true)),
            orders = listOf(FolderOrder(parentId = null, ids = listOf("b", "a"), updatedAt = 10L))
        )
        val ordered = DocumentFolderLogic.activeFolders(payload)
        assertEquals(listOf("b", "a", "c"), ordered.map { it.id })

        val byId = ordered.associateBy { it.id }
        assertEquals(listOf("b", "c"), DocumentFolderLogic.breadcrumbs("c", byId).map { it.id })

        val children = ordered.groupBy { DocumentFolderLogic.effectiveFolderId(it.parentFolderId, byId.keys) }
        assertEquals(listOf("b", "a"), DocumentFolderLogic.treeRows(children, emptySet()).map { it.folder.id })
        assertEquals(listOf("b", "c", "a"), DocumentFolderLogic.treeRows(children, setOf("b")).map { it.folder.id })
    }

    @Test
    fun mergePayloadsUsesLastWriterWinsAndPreservesTombstonesOnTie() {
        val local = DocumentFoldersPayload(
            updatedAt = 100L,
            folders = listOf(
                DocumentFolder(id = "f1", name = "Old", updatedAt = 50L),
                DocumentFolder(id = "f2", name = "Keep", isDeleted = false, updatedAt = 100L)
            )
        )
        val remote = DocumentFoldersPayload(
            updatedAt = 120L,
            folders = listOf(
                DocumentFolder(id = "f1", name = "New", updatedAt = 90L),
                DocumentFolder(id = "f2", name = "Keep", isDeleted = true, updatedAt = 100L),
                DocumentFolder(id = "f3", name = "RemoteOnly", updatedAt = 120L)
            )
        )
        val merged = DocumentFolderLogic.mergePayloads(local, remote)
        val byId = merged.folders.associateBy { it.id }
        assertEquals("New", byId["f1"]?.name)
        assertTrue(byId["f2"]?.isDeleted == true)
        assertEquals("RemoteOnly", byId["f3"]?.name)
        assertEquals(120L, merged.updatedAt)
    }
}

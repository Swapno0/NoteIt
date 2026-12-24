package com.noteit.app

import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.SyncedBlockMerger
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageContent
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.LocalFolderSnapshot
import com.noteit.app.sync.LocalNotebookSnapshot
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedBlockMergerTest {

    @Test
    fun mergesSharedBlockContentWhilePreservingLocalPositionAndReferenceMetadata() {
        val localBlock = CanvasBlock(
            id = "local-copy",
            blockType = BlockType.CALLOUT,
            x = 220f,
            y = 480f,
            width = 700f,
            height = 180f,
            title = "Old Title",
            body = "Old Body",
            color = NotionColor.BLUE,
            syncGroupId = "grp-1",
            sourceNotebookId = "src-nb",
            sourceNotebookTitle = "Lecture PDF",
            sourcePageIndex = 3
        )
        val content = PageContent(blocks = listOf(localBlock))
        val updatedShared = SyncedBlockPayload(
            blockType = BlockType.CALLOUT,
            title = "Updated Live Title",
            body = "Updated from File A!",
            icon = "🔥",
            color = NotionColor.YELLOW
        )

        val merged = SyncedBlockMerger.mergeIntoPage(content, mapOf("grp-1" to updatedShared))
        val result = merged.blocks.first()

        assertEquals("Updated Live Title", result.title)
        assertEquals("Updated from File A!", result.body)
        assertEquals("🔥", result.icon)
        assertEquals(NotionColor.YELLOW, result.color)
        // Local layout & reference link must stay intact
        assertEquals(220f, result.x, 0.01f)
        assertEquals(480f, result.y, 0.01f)
        assertEquals("src-nb", result.sourceNotebookId)
        assertEquals(3, result.sourcePageIndex)
    }

    @Test
    fun referenceLinkBadgeHitDetectsOnlyTopRightCorner() {
        val linked = CanvasBlock(
            id = "b1",
            blockType = BlockType.CALLOUT,
            x = 100f,
            y = 100f,
            width = 800f,
            height = 180f,
            sourceNotebookId = "nb-1",
            sourcePageIndex = 2
        )
        assertTrue(LassoGeometry.isReferenceLinkBadgeHit(linked, 860f, 120f))
        assertFalse(LassoGeometry.isReferenceLinkBadgeHit(linked, 200f, 120f))
        assertFalse(LassoGeometry.isReferenceLinkBadgeHit(linked, 860f, 220f))
    }

    @Test
    fun sortsNestedFoldersParentFirstRegardlessOfInputOrder() {
        val grandChild = LocalFolderSnapshot("gc", "Exam Prep", "c", null, false, SyncStatus.DIRTY, 1L, 0L)
        val child = LocalFolderSnapshot("c", "Calculus", "p", null, false, SyncStatus.DIRTY, 1L, 0L)
        val parent = LocalFolderSnapshot("p", "Math", null, null, false, SyncStatus.DIRTY, 1L, 0L)

        val sorted = DriveSyncPlanner.sortFoldersParentFirst(listOf(grandChild, child, parent))
        assertEquals(listOf("p", "c", "gc"), sorted.map { it.id })
    }

    @Test
    fun detectsUntouchedFreshStarterWhenRemoteAccountHasNotes() {
        val starterFolder = LocalFolderSnapshot("folder-getting-started", "Getting Started", null, null, false, SyncStatus.LOCAL_ONLY, 100L, 0L)
        val starterNote = LocalNotebookSnapshot("notebook-welcome", "Welcome to NoteIt", "folder-getting-started", null, false, SyncStatus.LOCAL_ONLY, 100L, 0L)
        val remoteNote = RemoteDriveItem("drv-1", "My Notes.noteit.json", DriveSyncPlanner.MIME_JSON, "root", 5000L, false, "nb-real", "notebook")

        assertTrue(DriveSyncPlanner.isUntouchedFreshStarter(listOf(starterFolder), listOf(starterNote), listOf(remoteNote)))

        val userNote = LocalNotebookSnapshot("nb-user", "User Note", null, null, false, SyncStatus.DIRTY, 200L, 0L)
        assertFalse(DriveSyncPlanner.isUntouchedFreshStarter(listOf(starterFolder), listOf(starterNote, userNote), listOf(remoteNote)))
    }

    @Test
    fun ignoresSpecialAccountFilesAndEmitsFolderUpdateOnRename() {
        val localFolder = LocalFolderSnapshot("f1", "Renamed Folder", null, "drv-f1", false, SyncStatus.DIRTY, 5000L, 1000L, colorHex = "#10B981")
        val remoteFolder = RemoteDriveItem("drv-f1", "Old Folder", DriveSyncPlanner.MIME_FOLDER, "root", 1000L, false, "f1", "folder", colorHex = "#4F46E5")
        val sourcePdf = RemoteDriveItem("drv-pdf", "book.source.pdf", DriveSyncPlanner.MIME_PDF, "root", 2000L, false, "nb-1", DriveSyncPlanner.KIND_SOURCE_PDF)
        val presets = RemoteDriveItem("drv-p", DriveSyncPlanner.PEN_PRESETS_FILE, DriveSyncPlanner.MIME_JSON, "root", 2000L, false, "account-pen-presets", DriveSyncPlanner.KIND_PEN_PRESETS)

        val plan = DriveSyncPlanner.planFolders(listOf(localFolder), listOf(remoteFolder, sourcePdf, presets))
        assertTrue(plan.actions.any { it is SyncAction.UpdateRemoteFolder && it.name == "Renamed Folder" && it.colorHex == "#10B981" })
        assertTrue(DriveSyncPlanner.filterRemoteAppDataNotebooks(listOf(remoteFolder, sourcePdf, presets)).isEmpty())
    }
}

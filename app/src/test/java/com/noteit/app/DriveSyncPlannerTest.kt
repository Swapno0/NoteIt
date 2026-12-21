package com.noteit.app

import com.noteit.app.model.SyncStatus
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.LocalFolderSnapshot
import com.noteit.app.sync.LocalNotebookSnapshot
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncAction
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSyncPlannerTest {

    @Test
    fun uploadsLocalOnlyNotebookAndCreatesRemoteFolder() {
        val folders = listOf(
            LocalFolderSnapshot("f1", "Math", null, null, false, SyncStatus.DIRTY, 1000L, 0L)
        )
        val notebooks = listOf(
            LocalNotebookSnapshot("n1", "Algebra", "f1", null, false, SyncStatus.LOCAL_ONLY, 1000L, 0L)
        )
        val plan = DriveSyncPlanner.plan(folders, notebooks, emptyList())
        assertTrue(plan.actions.any { it is SyncAction.CreateRemoteFolder && it.localFolderId == "f1" })
        assertTrue(plan.actions.any { it is SyncAction.UploadNotebook && it.localNotebookId == "n1" })
    }

    @Test
    fun downloadsNewRemoteNotebook() {
        val remote = RemoteDriveItem(
            id = "drive-n2",
            name = "Physics.noteit.json",
            mimeType = DriveSyncPlanner.MIME_JSON,
            parentId = "root",
            modifiedTimeMs = 5000L,
            trashed = false,
            noteItId = "n2",
            itemKind = "notebook"
        )
        val plan = DriveSyncPlanner.plan(emptyList(), emptyList(), listOf(remote))
        assertTrue(plan.actions.any { it is SyncAction.DownloadNotebook && it.remote.id == "drive-n2" })
    }

    @Test
    fun createsConflictCopyWhenBothLocalAndRemoteChanged() {
        val local = LocalNotebookSnapshot(
            id = "n1",
            title = "Shared Note",
            folderId = null,
            driveFileId = "drive-n1",
            isDeleted = false,
            syncStatus = SyncStatus.DIRTY,
            updatedAt = 9000L,
            lastSyncedAt = 1000L
        )
        val remote = RemoteDriveItem(
            id = "drive-n1",
            name = "Shared Note.noteit.json",
            mimeType = DriveSyncPlanner.MIME_JSON,
            parentId = "root",
            modifiedTimeMs = 8000L,
            trashed = false,
            noteItId = "n1",
            itemKind = "notebook"
        )
        val plan = DriveSyncPlanner.plan(emptyList(), listOf(local), listOf(remote))
        assertTrue(plan.actions.any { it is SyncAction.CreateConflictCopyAndDownload && it.localNotebookId == "n1" })
    }

    @Test
    fun propagatesLocalDeletionToRemote() {
        val local = LocalNotebookSnapshot(
            id = "n1",
            title = "Old Note",
            folderId = null,
            driveFileId = "drive-n1",
            isDeleted = true,
            syncStatus = SyncStatus.DIRTY,
            updatedAt = 5000L,
            lastSyncedAt = 1000L
        )
        val remote = RemoteDriveItem(
            id = "drive-n1",
            name = "Old Note.noteit.json",
            mimeType = DriveSyncPlanner.MIME_JSON,
            parentId = "root",
            modifiedTimeMs = 1000L,
            trashed = false,
            noteItId = "n1",
            itemKind = "notebook"
        )
        val plan = DriveSyncPlanner.plan(emptyList(), listOf(local), listOf(remote))
        assertTrue(plan.actions.any { it is SyncAction.TrashRemoteNotebook && it.remoteId == "drive-n1" })
    }

    @Test
    fun restoresFromRemoteWhenLocalNotebookHasZeroPages() {
        val localDirtyEmpty = LocalNotebookSnapshot(
            id = "n1",
            title = "Recovered Note",
            folderId = null,
            driveFileId = "drive-n1",
            isDeleted = false,
            syncStatus = SyncStatus.DIRTY,
            updatedAt = 9999L,
            lastSyncedAt = 1000L,
            localPageCount = 0
        )
        val remote = RemoteDriveItem(
            id = "drive-n1",
            name = "Recovered Note.noteit.json",
            mimeType = DriveSyncPlanner.MIME_JSON,
            parentId = "root",
            modifiedTimeMs = 1000L,
            trashed = false,
            noteItId = "n1",
            itemKind = "notebook"
        )
        val plan = DriveSyncPlanner.plan(emptyList(), listOf(localDirtyEmpty), listOf(remote))
        assertTrue(plan.actions.any { it is SyncAction.DownloadNotebook && it.remote.id == "drive-n1" })
        assertTrue(plan.actions.none { it is SyncAction.UploadNotebook })
    }
}

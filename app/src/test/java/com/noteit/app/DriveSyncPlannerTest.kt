package com.noteit.app

import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.SyncStatus
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.LocalFolderSnapshot
import com.noteit.app.sync.LocalNotebookSnapshot
import com.noteit.app.sync.LocalPageSnapshot
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun filtersOutSystemAppDataFilesAndKeepsRealNotebooks() {
        val items = listOf(
            RemoteDriveItem("sys-1", "folders_index.noteit.gz", "application/gzip", null, 1L, false, "account-folders-index", "folders_index"),
            RemoteDriveItem("sys-2", "pen_presets.noteit.gz", "application/gzip", null, 1L, false, "account-pen-presets", "pen_presets"),
            RemoteDriveItem("sys-3", "synced_blocks.noteit.gz", "application/gzip", null, 1L, false, "account-synced-blocks", "synced_blocks"),
            RemoteDriveItem("sys-4", "n1.source.pdf", "application/pdf", null, 1L, false, "n1", "source_pdf"),
            RemoteDriveItem("sys-5", "folders_index.noteit.gz", "application/gzip", null, 1L, false, null, null),
            RemoteDriveItem("nb-1", "n1.noteit.gz", "application/gzip", null, 1L, false, "n1", "notebook"),
            RemoteDriveItem("nb-2", "n2.noteit.gz", "application/gzip", null, 1L, false, "n2", null)
        )
        val filtered = DriveSyncPlanner.filterRemoteAppDataNotebooks(items)
        assertEquals(listOf("nb-1", "nb-2"), filtered.map { it.id })
    }

    @Test
    fun detectsIdenticalVsDifferentNotebookContent() {
        val localPages = listOf(
            LocalPageSnapshot(
                pageIndex = 0,
                template = "BLANK",
                paperColorHex = "#FFFFFF",
                contentJson = """{ "strokes" : [], "blocks" : [] }"""
            )
        )
        val identicalBundle = NotebookExportBundle(
            id = "n1",
            title = "Welcome to NoteIt",
            folderId = null,
            coverColorHex = "#4F46E5",
            coverStyle = "MINIMAL",
            defaultTemplate = "BLANK",
            defaultPaperColorHex = "#FFFFFF",
            isFavorite = false,
            hasPdfBackground = false,
            pdfFileName = null,
            createdAt = 100L,
            updatedAt = 999L,
            pages = listOf(
                PageExportBundle(
                    id = "p1",
                    pageIndex = 0,
                    widthPt = 1200f,
                    heightPt = 1697f,
                    template = "BLANK",
                    paperColorHex = "#FFFFFF",
                    pdfPageIndex = null,
                    content = PageContent(),
                    updatedAt = 555L
                )
            )
        )
        assertTrue(DriveSyncPlanner.hasIdenticalNotebookContent("Welcome to NoteIt", localPages, identicalBundle))
        assertFalse(DriveSyncPlanner.hasIdenticalNotebookContent("Renamed", localPages, identicalBundle))

        val unreadable = localPages.map { it.copy(contentJson = "{broken") }
        assertFalse(DriveSyncPlanner.hasIdenticalNotebookContent("Welcome to NoteIt", unreadable, identicalBundle))

        val differentTemplate = identicalBundle.copy(
            pages = listOf(identicalBundle.pages.first().copy(template = "RULED"))
        )
        assertFalse(DriveSyncPlanner.hasIdenticalNotebookContent("Welcome to NoteIt", localPages, differentTemplate))
    }

    @Test
    fun shouldUploadVisiblePdfCoversAllUpdateCases() {
        val existingPdf = RemoteDriveItem(
            id = "pdf-1",
            name = "Notes.pdf",
            mimeType = DriveSyncPlanner.MIME_PDF,
            parentId = "root",
            modifiedTimeMs = 10_000L,
            trashed = false,
            noteItId = "n1",
            itemKind = DriveSyncPlanner.KIND_PDF_BACKUP
        )

        // Missing remote PDF
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 5_000L,
                notebookLastSyncedAt = 5_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = null,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = false
            )
        )

        // Uploaded in current sync even when tablet clock is behind Drive server clock
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 8_000L,
                notebookLastSyncedAt = 8_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = true,
                pendingPdfRetry = false,
                manual = false
            )
        )

        // Pending PDF retry from prior failure/deferred edit
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 8_000L,
                notebookLastSyncedAt = 8_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = true,
                manual = false
            )
        )

        // Edited 500ms after existing PDF (no +2000ms skip)
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 10_500L,
                notebookLastSyncedAt = 9_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = false
            )
        )

        // Renamed notebook
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 9_000L,
                notebookLastSyncedAt = 9_000L,
                expectedPdfName = "Renamed.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = false
            )
        )

        // Manual sync catches stale PDF older than lastSyncedAt
        assertTrue(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 9_000L,
                notebookLastSyncedAt = 13_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = true
            )
        )

        // Unchanged notebook does not re-upload
        assertFalse(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 9_000L,
                notebookLastSyncedAt = 10_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = false
            )
        )
        assertFalse(
            DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = 9_000L,
                notebookLastSyncedAt = 11_000L,
                expectedPdfName = "Notes.pdf",
                existingPdf = existingPdf,
                uploadedInThisSync = false,
                pendingPdfRetry = false,
                manual = true
            )
        )
    }
}

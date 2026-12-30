package com.noteit.app

import com.noteit.app.model.SyncStatus
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.LocalFolderSnapshot
import com.noteit.app.sync.LocalNotebookSnapshot
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.sync.ContentAction
import com.noteit.app.sync.NotebookHistory
import com.noteit.app.sync.NotebookState
import kotlinx.coroutines.runBlocking
import com.noteit.app.sync.RemoteDriveItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveSyncPlannerTest {

    @Test
    fun uploadsLocalOnlyNotebook() {
        val notebook = NotebookEntity("n1", "Algebra", folderId = "f1")
        assertEquals(ContentAction.UPLOAD, DriveSyncPlanner.contentAction(notebook, null, NotebookState.ACTIVE))
    }

    private val local = NotebookEntity("n1", "Shared Note", driveFileId = "drive-n1",
        syncStatus = SyncStatus.DIRTY.name, updatedAt = 9000L, lastSyncedAt = 1000L)
    private val remote = RemoteDriveItem("drive-n1", "n1.noteit.gz", "application/gzip", null,
        8000L, false, "n1", "notebook")

    @Test
    fun downloadsNewRemoteNotebook() {
        assertEquals(ContentAction.DOWNLOAD, DriveSyncPlanner.contentAction(null, remote, NotebookState.ACTIVE))
    }

    @Test
    fun comparesBothChangedCopiesBeforeDeclaringAConflict() {
        assertEquals(ContentAction.COMPARE, DriveSyncPlanner.contentAction(local, remote, NotebookState.ACTIVE))
    }

    @Test
    fun propagatesDeletionEvenWhenTheNotebookFileIsMissing() = runBlocking {
        val deletion = NotebookHistory.trash(local.id)
        val published = mutableListOf<String>()
        NotebookHistory.reconcile(setOf(deletion), emptyList()) { published += it.notebookId }
        assertEquals(listOf(local.id), published)
        val clean = local.copy(isDeleted = true, syncStatus = SyncStatus.SYNCED.name)
        assertEquals(ContentAction.SKIP, DriveSyncPlanner.contentAction(clean,
            remote.copy(modifiedTimeMs = clean.lastSyncedAt), NotebookState.TRASHED))
    }

    @Test
    fun restoresFromRemoteWhenLocalNotebookHasZeroPages() {
        assertEquals(ContentAction.DOWNLOAD, DriveSyncPlanner.contentAction(local,
            remote.copy(modifiedTimeMs = local.lastSyncedAt), NotebookState.ACTIVE, empty = true))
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
    fun pdfExportTargetWidthScalesDownForLargerNotebooks() {
        assertEquals(1200, PdfExportManager.exportTargetWidthPx(1))
        assertEquals(1200, PdfExportManager.exportTargetWidthPx(25))
        assertEquals(960, PdfExportManager.exportTargetWidthPx(26))
        assertEquals(960, PdfExportManager.exportTargetWidthPx(60))
        assertEquals(768, PdfExportManager.exportTargetWidthPx(61))
        assertEquals(768, PdfExportManager.exportTargetWidthPx(100))
    }

    @Test
    fun filtersManifestNotebooksAndExcludesPageAndImageBlobs() {
        val items = listOf(
            RemoteDriveItem("m-1", "n1.manifest.gz", "application/gzip", null, 10L, false, "n1", DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST),
            RemoteDriveItem("v1-1", "n2.noteit.gz", "application/gzip", null, 10L, false, "n2", "notebook"),
            RemoteDriveItem("p-1", "page.n1.p1.abcd.nbin.gz", "application/gzip", null, 10L, false, "n1", DriveSyncPlanner.KIND_NOTEBOOK_PAGE),
            RemoteDriveItem("i-1", "img.n1.photo.png", "image/png", null, 10L, false, "n1", DriveSyncPlanner.KIND_NOTEBOOK_IMAGE)
        )
        val filtered = DriveSyncPlanner.filterRemoteAppDataNotebooks(items)
        assertEquals(listOf("m-1", "v1-1"), filtered.map { it.id })
    }

    @Test
    fun untouchedFreshStarterRecognizesV2ManifestAsRemoteLibrary() {
        val starterFolder = listOf(
            LocalFolderSnapshot("folder-getting-started", "Getting Started", null, null, false, SyncStatus.LOCAL_ONLY, 10L, 0L)
        )
        val starterNotebook = listOf(
            LocalNotebookSnapshot("notebook-welcome", "Welcome", "folder-getting-started", null, false, SyncStatus.LOCAL_ONLY, 10L, 0L)
        )
        val remoteManifestOnly = listOf(
            RemoteDriveItem("m-1", "n1.manifest.gz", "application/gzip", null, 10L, false, "n1", DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST)
        )
        val remotePageBlobOnly = listOf(
            RemoteDriveItem("p-1", "page.n1.p1.abcd.nbin.gz", "application/gzip", null, 10L, false, "n1", DriveSyncPlanner.KIND_NOTEBOOK_PAGE)
        )
        assertTrue(DriveSyncPlanner.isUntouchedFreshStarter(starterFolder, starterNotebook, remoteManifestOnly))
        assertFalse(DriveSyncPlanner.isUntouchedFreshStarter(starterFolder, starterNotebook, remotePageBlobOnly))
    }
}

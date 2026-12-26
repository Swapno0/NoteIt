package com.noteit.app

import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageExportBundle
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
        val notebook = NotebookEntity("n1", "Algebra", folderId = "f1")
        val plan = DriveSyncPlanner.planFolders(folders, emptyList())
        assertTrue(plan.actions.any { it is SyncAction.CreateRemoteFolder && it.localFolderId == "f1" })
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

    @Test
    fun shouldSkipVisiblePdfExportCapsAllLargeNotebooks() {
        assertFalse(DriveSyncPlanner.shouldSkipVisiblePdfExport(1))
        assertFalse(DriveSyncPlanner.shouldSkipVisiblePdfExport(100))
        assertTrue(DriveSyncPlanner.shouldSkipVisiblePdfExport(101))
        assertTrue(DriveSyncPlanner.shouldSkipVisiblePdfExport(852))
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

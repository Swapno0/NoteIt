package com.noteit.app.sync

import com.noteit.app.model.PageContentStorage
import com.noteit.app.ui.library.effectiveFolderIdForItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import java.nio.file.Files

class Tier1SyncTest {

    private fun entry(
        id: String,
        index: Int,
        pdfFileName: String? = null,
        hash: String = "hash-$id"
    ) = PageManifestEntry(
        id = id,
        pageIndex = index,
        widthPt = 400f,
        heightPt = 600f,
        template = "BLANK",
        paperColorHex = "#FFFFFF",
        pdfPageIndex = if (pdfFileName != null) 0 else null,
        pdfFileName = pdfFileName,
        updatedAt = 10L,
        pageHash = hash,
        pageBlobName = null
    )

    private fun manifest(
        id: String = "nb1",
        title: String = "Notes",
        pdfFileName: String? = null,
        updatedAt: Long = 10L,
        pages: List<PageManifestEntry> = listOf(entry("p0", 0))
    ) = NotebookManifestV2(
        schemaVersion = 2,
        id = id,
        title = title,
        coverColorHex = "#FFFFFF",
        coverStyle = "MINIMAL",
        defaultTemplate = "RULED",
        defaultPaperColorHex = "#FFFFFF",
        hasPdfBackground = pdfFileName != null || pages.any { it.pdfFileName != null },
        pdfFileName = pdfFileName,
        createdAt = 1L,
        updatedAt = updatedAt,
        pages = pages
    )

    private fun remotePdf(id: String, name: String, nbId: String = "nb1") = RemoteDriveItem(
        id = id,
        name = name,
        mimeType = DriveSyncPlanner.MIME_PDF,
        parentId = null,
        modifiedTimeMs = 10L,
        trashed = false,
        noteItId = nbId,
        itemKind = DriveSyncPlanner.KIND_SOURCE_PDF
    )

    private fun remoteManifest(id: String, modifiedTimeMs: Long) = RemoteDriveItem(
        id = id,
        name = "nb1.manifest.gz",
        mimeType = "application/gzip",
        parentId = null,
        modifiedTimeMs = modifiedTimeMs,
        trashed = false,
        noteItId = "nb1",
        itemKind = DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST
    )

    @Test
    fun orphanPdfCleanupKeepsLiveMainAndInsertedPdfsAndDeletesUnusedInsertedPdfs() {
        val withMain = manifest(
            pdfFileName = "nb1.pdf",
            pages = listOf(
                entry("p0", 0, pdfFileName = "nb1.pdf"),
                entry("p1", 1, pdfFileName = "nb1_pdf_keep.pdf")
            )
        )
        val mainRemote = remotePdf("r-main", "nb1.source.pdf")
        val keepInserted = remotePdf("r-keep", "nb1_pdf_keep.pdf")
        val orphanInserted = remotePdf("r-orphan", "nb1_pdf_deleted.pdf")

        assertEquals(
            setOf("nb1.source.pdf", "nb1_pdf_keep.pdf"),
            liveDrivePdfNames(withMain)
        )
        val orphansWithMain = computeOrphanBlobsToDelete(
            manifest = withMain,
            remotePageBlobs = emptyList(),
            remoteImageBlobs = emptyList(),
            legacyV1Items = emptyList(),
            remotePdfBlobs = listOf(mainRemote, keepInserted, orphanInserted)
        )
        assertEquals(listOf("r-orphan"), orphansWithMain.map { it.id })

        val withoutMain = manifest(
            pdfFileName = null,
            pages = listOf(
                entry("p0", 0, pdfFileName = null),
                entry("p1", 1, pdfFileName = "nb1_pdf_only.pdf")
            )
        )
        val onlyInserted = remotePdf("r-only", "nb1_pdf_only.pdf")
        val orphansWithoutMain = computeOrphanBlobsToDelete(
            manifest = withoutMain,
            remotePageBlobs = emptyList(),
            remoteImageBlobs = emptyList(),
            legacyV1Items = emptyList(),
            remotePdfBlobs = listOf(onlyInserted, orphanInserted)
        )
        assertEquals(listOf("r-orphan"), orphansWithoutMain.map { it.id })
    }

    @Test
    fun selectCanonicalRemoteNotebookExposesDuplicateManifests() {
        val m1 = remoteManifest("m1", 10L)
        val m2 = remoteManifest("m2", 20L)
        val v1 = RemoteDriveItem(
            id = "v1",
            name = "nb1.noteit.gz",
            mimeType = "application/gzip",
            parentId = null,
            modifiedTimeMs = 5L,
            trashed = false,
            noteItId = "nb1",
            itemKind = "notebook"
        )
        val selection = selectCanonicalRemoteNotebook(listOf(m1, m2, v1))
        assertTrue(selection.hasDuplicateConflict)
        assertNull(selection.primary)
        assertEquals(listOf(m1, m2), selection.duplicateManifests)
        assertEquals(listOf(v1), selection.supersededV1)
    }

    @Test
    fun classifyDuplicateManifestsHandlesIdenticalAndDivergentCopies() {
        val base = manifest(title = "Shared", updatedAt = 100L)
        val identicalA = remoteManifest("a", 10L) to base
        val identicalB = remoteManifest("b", 20L) to base.copy(updatedAt = 90L)
        val identicalC = remoteManifest("c", 20L) to base.copy(updatedAt = 100L)

        val identicalPlan = classifyDuplicateManifests(listOf(identicalA, identicalB, identicalC))
        assertEquals("c", identicalPlan.winner.first.id)
        assertTrue(identicalPlan.divergentExtras.isEmpty())
        assertEquals(setOf("a", "b"), identicalPlan.identicalExtras.map { it.id }.toSet())

        val loser = manifest(title = "Divergent", updatedAt = 50L)
        val winner = manifest(title = "Latest", updatedAt = 200L)
        val divergentPlan = classifyDuplicateManifests(
            listOf(
                remoteManifest("w", 10L) to winner,
                remoteManifest("l1", 15L) to loser,
                remoteManifest("l2", 12L) to loser.copy(updatedAt = 40L)
            )
        )
        assertEquals("w", divergentPlan.winner.first.id)
        assertEquals(listOf("l1"), divergentPlan.divergentExtras.map { it.first.id })
        assertEquals(listOf("l2"), divergentPlan.identicalExtras.map { it.id })
    }

    @Test
    fun shouldAbortSyncPassDistinguishesFatalFromPerNotebookErrors() {
        assertTrue(shouldAbortSyncPass(IllegalStateException("paused")) { false })
        assertTrue(shouldAbortSyncPass(CancellationException("cancelled")) { true })
        assertTrue(shouldAbortSyncPass(OutOfMemoryError("oom")) { true })
        assertTrue(shouldAbortSyncPass(DriveApiException(401, "auth")) { true })
        assertTrue(shouldAbortSyncPass(DriveApiException(429, "rate")) { true })
        assertTrue(shouldAbortSyncPass(DriveApiException(503, "server")) { true })
        assertTrue(shouldAbortSyncPass(SocketTimeoutException("timeout")) { true })

        assertFalse(shouldAbortSyncPass(DriveApiException(404, "not found")) { true })
        assertFalse(shouldAbortSyncPass(DriveApiException(412, "precondition")) { true })
        assertFalse(shouldAbortSyncPass(IllegalStateException("missing blob")) { true })
        assertFalse(shouldAbortSyncPass(FileNotFoundException("missing local file")) { true })
    }

    @Test
    fun effectiveFolderIdForItemFallsBackToRootWhenFolderMissing() {
        val active = setOf("f1", "f2")
        assertEquals("f1", effectiveFolderIdForItem("f1", active))
        assertNull(effectiveFolderIdForItem("deleted-folder", active))
        assertNull(effectiveFolderIdForItem(null, active))
    }

    @Test
    fun collectOrphanedPageFilesDeletesOnlyExpiredUnreferencedPageFiles() = runBlocking {
        val root = Files.createTempDirectory("noteit_orphan_pages_").toFile()
        try {
            PageContentStorage.init(root)
            val pagesDir = File(root, "pages")
            val oldMs = System.currentTimeMillis() - 48L * 60 * 60 * 1000L

            val liveRegular = File(pagesDir, "p_live.nbin.gz").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(oldMs)
            }
            val orphanRegular = File(pagesDir, "p_orphan.nbin.gz").apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(oldMs)
            }
            val orphanSync = File(pagesDir, "sync-abc.nbin.gz").apply {
                writeBytes(byteArrayOf(7, 8, 9))
                setLastModified(oldMs)
            }
            val freshOrphan = File(pagesDir, "p_fresh.nbin.gz").apply {
                writeBytes(byteArrayOf(10, 11))
            }
            val tempFile = File(pagesDir, "p_tmp.nbin.gz.tmp").apply {
                writeBytes(byteArrayOf(12))
                setLastModified(oldMs)
            }

            val deleted = PageContentStorage.collectOrphanedPageFiles(
                liveRefs = { listOf("@file:p_live.nbin.gz?v=123") },
                maxAgeMs = 24L * 60 * 60 * 1000L
            )
            assertEquals(2, deleted)
            assertTrue(liveRegular.exists())
            assertFalse(orphanRegular.exists())
            assertFalse(orphanSync.exists())
            assertTrue(freshOrphan.exists())
            assertTrue(tempFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

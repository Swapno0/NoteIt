package com.noteit.app

import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.documents.DocumentRevisions
import com.noteit.app.model.SyncStatus
import com.noteit.app.sync.DriveApiException
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.LocalFolderSnapshot
import com.noteit.app.sync.LocalNotebookSnapshot
import com.noteit.app.sync.NotebookHistory
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncHistoryArchive
import com.noteit.app.sync.SyncHistoryArchivePayload
import com.noteit.app.sync.SyncHistoryArchiveStore
import com.noteit.app.sync.SyncMetadataStore
import com.noteit.app.sync.revision
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SyncHistoryArchiveTest {

    private fun notebookStateItem(
        id: String,
        notebookId: String,
        operation: String,
        tag: String,
        trashed: Boolean = false
    ) = RemoteDriveItem(
        id = id,
        name = "state.$operation.$tag",
        mimeType = "application/json",
        parentId = "appDataFolder",
        modifiedTimeMs = 100L,
        trashed = trashed,
        noteItId = notebookId,
        itemKind = NotebookHistory.KIND
    )

    private fun docPurgeItem(id: String, docId: String) = RemoteDriveItem(
        id = id,
        name = DocumentRevisions.purgeFileName(docId),
        mimeType = "application/json",
        parentId = "appDataFolder",
        modifiedTimeMs = 100L,
        trashed = false,
        noteItId = docId,
        itemKind = DocumentRevisions.PURGE_KIND
    )

    private fun dbPurgeItem(id: String, dbId: String) = RemoteDriveItem(
        id = id,
        name = DriveSyncPlanner.databasePurgeFileName(dbId),
        mimeType = "application/json",
        parentId = "appDataFolder",
        modifiedTimeMs = 100L,
        trashed = false,
        noteItId = dbId,
        itemKind = DriveSyncPlanner.KIND_DATABASE_PURGE
    )

    @Test
    fun encodeDecodeRoundTripAndMergeAreCanonicalCommutativeAndDropPurgedRestores() {
        val a = SyncHistoryArchivePayload(
            updatedAt = 100L,
            purgedNotebookIds = setOf("nb-b", " ", "nb-a"),
            resolvedNotebookRestores = mapOf(
                "nb-a" to setOf("tag-purged"),
                "nb-live" to setOf("t2", "t1", ""),
                "nb-empty" to setOf("  ")
            ),
            purgedDocumentIds = setOf("doc-2", "doc-1"),
            purgedDatabaseIds = setOf("db-1")
        )
        val b = SyncHistoryArchivePayload(
            updatedAt = 200L,
            purgedNotebookIds = setOf("nb-c"),
            resolvedNotebookRestores = mapOf(
                "nb-c" to setOf("old-tag"),
                "nb-live" to setOf("t3", "t1")
            ),
            purgedDocumentIds = setOf("doc-3", "doc-1"),
            purgedDatabaseIds = setOf("db-2")
        )

        val ab = SyncHistoryArchive.merge(a, b)
        val ba = SyncHistoryArchive.merge(b, a)
        assertEquals(ab, ba)
        assertEquals(ab, SyncHistoryArchive.merge(ab, ab))
        assertEquals(setOf("nb-a", "nb-b", "nb-c"), ab.purgedNotebookIds)
        assertEquals(mapOf("nb-live" to setOf("t1", "t2", "t3")), ab.resolvedNotebookRestores)
        assertEquals(setOf("doc-1", "doc-2", "doc-3"), ab.purgedDocumentIds)
        assertEquals(setOf("db-1", "db-2"), ab.purgedDatabaseIds)
        assertEquals(200L, ab.updatedAt)

        val decoded = SyncHistoryArchive.decodeGzip(SyncHistoryArchive.encodeGzip(ab))
        assertEquals(ab, decoded)
        assertEquals(listOf("nb-a", "nb-b", "nb-c"), decoded.purgedNotebookIds.toList())
        assertEquals(listOf("t1", "t2", "t3"), decoded.resolvedNotebookRestores["nb-live"]?.toList())
    }

    @Test
    fun storeWritesReadsOverwritesAndDeletesAtomically() {
        val dir = Files.createTempDirectory("noteit_archive_store").toFile()
        try {
            val store = SyncHistoryArchiveStore(dir)
            assertNull(store.readOrNull())

            val first = SyncHistoryArchivePayload(
                updatedAt = 10L,
                purgedNotebookIds = setOf("nb-1"),
                purgedDocumentIds = setOf("doc-1")
            )
            store.write(first)
            assertEquals(first, store.readOrNull())

            val second = SyncHistoryArchive.merge(
                first,
                SyncHistoryArchivePayload(updatedAt = 20L, purgedDatabaseIds = setOf("db-1"))
            )
            store.write(second)
            assertEquals(second, store.readOrNull())

            store.delete()
            assertFalse(store.file.exists())
            assertNull(store.readOrNull())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun plannerIgnoresArchiveByKindAndByFileNameFallback() {
        val byKind = RemoteDriveItem(
            id = "arch-1",
            name = "custom_archive.gz",
            mimeType = "application/gzip",
            parentId = "appDataFolder",
            modifiedTimeMs = 1L,
            trashed = false,
            noteItId = DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_NOTEIT_ID,
            itemKind = DriveSyncPlanner.KIND_SYNC_HISTORY_ARCHIVE
        )
        val byName = RemoteDriveItem(
            id = "arch-2",
            name = DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE,
            mimeType = "application/gzip",
            parentId = "appDataFolder",
            modifiedTimeMs = 1L,
            trashed = false,
            noteItId = null,
            itemKind = null
        )
        val notebook = RemoteDriveItem(
            id = "nb-1",
            name = "nb-1.manifest.gz",
            mimeType = "application/gzip",
            parentId = "appDataFolder",
            modifiedTimeMs = 1L,
            trashed = false,
            noteItId = "nb-1",
            itemKind = DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST
        )

        assertTrue(SyncHistoryArchive.isArchiveItem(byKind))
        assertTrue(SyncHistoryArchive.isArchiveItem(byName))
        assertFalse(SyncHistoryArchive.isArchiveItem(byName.copy(trashed = true)))
        assertEquals(listOf("nb-1"), DriveSyncPlanner.filterRemoteAppDataNotebooks(listOf(byKind, byName, notebook)).map { it.id })

        val starterFolder = listOf(
            LocalFolderSnapshot("folder-getting-started", "Getting Started", null, null, false, SyncStatus.LOCAL_ONLY, 10L, 0L)
        )
        val starterNotebook = listOf(
            LocalNotebookSnapshot("notebook-welcome", "Welcome", "folder-getting-started", null, false, SyncStatus.LOCAL_ONLY, 10L, 0L)
        )
        assertFalse(DriveSyncPlanner.isUntouchedFreshStarter(starterFolder, starterNotebook, listOf(byKind, byName)))
    }

    @Test
    fun reconcileSkipsArchivedEventsAndStillPublishesUnarchivedEvents() = runBlocking {
        val archive = SyncHistoryArchivePayload(
            purgedNotebookIds = setOf("nb-purged"),
            resolvedNotebookRestores = mapOf("nb-restored" to setOf("resolved-tag"))
        )
        val archivedPurge = NotebookEvent("nb-purged", NotebookHistory.PURGE, "permanent")
        val archivedTrash = NotebookEvent("nb-purged", NotebookHistory.TRASH, "old-t")
        val archivedResolvedTrash = NotebookEvent("nb-restored", NotebookHistory.TRASH, "resolved-tag")
        val archivedResolvedRestore = NotebookEvent("nb-restored", NotebookHistory.RESTORE, "resolved-tag")
        val activeTrash = NotebookEvent("nb-restored", NotebookHistory.TRASH, "active-t")
        val activeRestore = NotebookEvent("nb-other", NotebookHistory.RESTORE, "other-t")
        val newPurge = NotebookEvent("nb-new-purge", NotebookHistory.PURGE, "permanent")

        val published = mutableListOf<NotebookEvent>()
        NotebookHistory.reconcile(
            local = setOf(
                archivedPurge,
                archivedTrash,
                archivedResolvedTrash,
                archivedResolvedRestore,
                activeTrash,
                activeRestore,
                newPurge
            ),
            items = emptyList(),
            archive = archive
        ) { published.add(it) }

        assertEquals(setOf(activeTrash, activeRestore, newPurge), published.toSet())
        // Restorations are still published before Trash
        assertTrue(published.indexOf(activeRestore) < published.indexOf(activeTrash))
    }

    @Test
    fun planCompactionRespectsThresholdAndCapsDeletesPerPass() {
        val underThreshold = (1..20).map { docPurgeItem("d-$it", "doc-$it") } +
            (1..20).map { dbPurgeItem("b-$it", "db-$it") } +
            (1..9).map { notebookStateItem("n-$it", "nb-$it", NotebookHistory.PURGE, "permanent") }
        assertEquals(49, underThreshold.size)

        val noOpPlan = SyncHistoryArchive.planCompaction(
            currentArchive = SyncHistoryArchivePayload.EMPTY,
            appDataItems = underThreshold,
            nowMs = 1000L
        )
        assertTrue(noOpPlan.isNoOp)
        assertFalse(noOpPlan.shouldUploadArchive)
        assertNull(noOpPlan.mergedArchive)
        assertTrue(noOpPlan.looseItemsToDelete.isEmpty())
        assertEquals(49, noOpPlan.newlyCompactableCount)

        val atThreshold = underThreshold + docPurgeItem("d-21", "doc-21")
        val fiftyPlan = SyncHistoryArchive.planCompaction(
            currentArchive = SyncHistoryArchivePayload.EMPTY,
            appDataItems = atThreshold,
            nowMs = 2000L
        )
        assertTrue(fiftyPlan.shouldUploadArchive)
        assertNotNull(fiftyPlan.mergedArchive)
        assertEquals(50, fiftyPlan.looseItemsToDelete.size)
        assertEquals(21, fiftyPlan.mergedArchive!!.purgedDocumentIds.size)
        assertEquals(20, fiftyPlan.mergedArchive!!.purgedDatabaseIds.size)
        assertEquals(9, fiftyPlan.mergedArchive!!.purgedNotebookIds.size)

        val overCap = (1..120).map { docPurgeItem("d-$it", "doc-$it") }
        val cappedPlan = SyncHistoryArchive.planCompaction(
            currentArchive = SyncHistoryArchivePayload.EMPTY,
            appDataItems = overCap,
            nowMs = 3000L
        )
        assertTrue(cappedPlan.shouldUploadArchive)
        assertEquals(120, cappedPlan.mergedArchive!!.purgedDocumentIds.size)
        assertEquals(50, cappedPlan.looseItemsToDelete.size)
        assertEquals(120, cappedPlan.newlyCompactableCount)
    }

    @Test
    fun planCompactionFinishesInterruptedDeletesWithoutWaitingForThreshold() {
        val archivedIds = (1..27).map { "doc-$it" }.toSet()
        val archive = SyncHistoryArchivePayload(updatedAt = 500L, purgedDocumentIds = archivedIds)
        val leftoverItems = archivedIds.map { docPurgeItem("id-$it", it) }
        val newItems = (1..5).map { docPurgeItem("new-$it", "new-doc-$it") }

        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = archive,
            appDataItems = leftoverItems + newItems,
            nowMs = 1000L
        )
        assertFalse(plan.shouldUploadArchive)
        assertNull(plan.mergedArchive)
        assertEquals(27, plan.alreadyArchivedCount)
        assertEquals(5, plan.newlyCompactableCount)
        assertEquals(leftoverItems.map { it.id }.toSet(), plan.looseItemsToDelete.map { it.id }.toSet())
    }

    @Test
    fun planCompactionNeverCompactsActiveTrashAndCompactsPurgedAndResolvedEntries() {
        val activeOnly = notebookStateItem("act-1", "nb-active", NotebookHistory.TRASH, "open-tag")
        val mixedActive = notebookStateItem("mix-active", "nb-mixed", NotebookHistory.TRASH, "still-trashed")
        val mixedResolvedT = notebookStateItem("mix-res-t", "nb-mixed", NotebookHistory.TRASH, "done-tag")
        val mixedResolvedR = notebookStateItem("mix-res-r", "nb-mixed", NotebookHistory.RESTORE, "done-tag")
        val purgedT = notebookStateItem("p-t", "nb-purged", NotebookHistory.TRASH, "old-t")
        val purgedR = notebookStateItem("p-r", "nb-purged", NotebookHistory.RESTORE, "old-t")
        val purgedP = notebookStateItem("p-p", "nb-purged", NotebookHistory.PURGE, "permanent")
        val docs = (1..46).map { docPurgeItem("d-$it", "doc-$it") }

        val currentArchive = SyncHistoryArchivePayload(
            updatedAt = 10L,
            resolvedNotebookRestores = mapOf("nb-purged" to setOf("stale-tag"))
        )
        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = currentArchive,
            appDataItems = listOf(activeOnly, mixedActive, mixedResolvedT, mixedResolvedR, purgedT, purgedR, purgedP) + docs,
            nowMs = 999L
        )
        assertTrue(plan.shouldUploadArchive)
        val merged = plan.mergedArchive!!
        assertEquals(setOf("nb-purged"), merged.purgedNotebookIds)
        assertEquals(mapOf("nb-mixed" to setOf("done-tag")), merged.resolvedNotebookRestores)
        assertFalse("nb-purged" in merged.resolvedNotebookRestores)

        val deleteIds = plan.looseItemsToDelete.map { it.id }.toSet()
        assertFalse("act-1" in deleteIds)
        assertFalse("mix-active" in deleteIds)
        assertTrue("mix-res-t" in deleteIds)
        assertTrue("mix-res-r" in deleteIds)
        assertTrue("p-t" in deleteIds)
        assertTrue("p-r" in deleteIds)
        assertTrue("p-p" in deleteIds)
        assertEquals(50, plan.looseItemsToDelete.size)
        assertEquals(51, plan.newlyCompactableCount)
    }

    @Test
    fun duplicateRemoteArchivesTriggerUploadEvenWithZeroLooseFiles() {
        val archive = SyncHistoryArchivePayload(updatedAt = 50L, purgedDocumentIds = setOf("doc-1"))
        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = archive,
            appDataItems = emptyList(),
            hasDuplicateRemoteArchives = true,
            nowMs = 100L
        )
        assertTrue(plan.shouldUploadArchive)
        assertEquals(setOf("doc-1"), plan.mergedArchive!!.purgedDocumentIds)
        assertTrue(plan.looseItemsToDelete.isEmpty())
    }

    @Test
    fun syncMetadataIdSetHelpersAppendAndRemoveCleanly() {
        val (added1, changed1) = SyncMetadataStore.appendIds(null, setOf("a", "b", " ", "a"))
        assertTrue(changed1)
        assertEquals("a\nb", added1)

        val (added2, changed2) = SyncMetadataStore.appendIds(added1, setOf("b"))
        assertFalse(changed2)
        assertEquals("a\nb", added2)

        val (removed1, rChanged1) = SyncMetadataStore.removeIds(added1, setOf("z"))
        assertFalse(rChanged1)
        assertEquals("a\nb", removed1)

        val (removed2, rChanged2) = SyncMetadataStore.removeIds(added1, setOf("a"))
        assertTrue(rChanged2)
        assertEquals("b", removed2)

        val (removedAll, rChangedAll) = SyncMetadataStore.removeIds(removed2, setOf("b"))
        assertTrue(rChangedAll)
        assertEquals("", removedAll)
    }

    private fun mockClient(handler: (Request) -> Response): GoogleDriveApiClient {
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> handler(chain.request()) }).build()
        return GoogleDriveApiClient(
            httpClient = okHttp,
            baseUrl = "https://drive.test/v3",
            uploadUrl = "https://drive.test/upload/v3"
        )
    }

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    @Test
    fun archiveUploadVerifiesExpectedRevisionSendsIfMatchAndFailsClosedOnMismatch() {
        val tempDir = Files.createTempDirectory("noteit_arch_upload").toFile()
        try {
            val archiveFile = File(tempDir, DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE).apply {
                writeBytes(SyncHistoryArchive.encodeGzip(SyncHistoryArchivePayload(purgedDocumentIds = setOf("d1"))))
            }

            var seenIfMatch: String? = null
            var getChecked = false
            val matchingClient = mockClient { req ->
                when {
                    req.method == "GET" -> {
                        getChecked = true
                        jsonResponse(
                            req, 200,
                            """{"id":"arch-1","name":"sync_history_archive.noteit.gz","mimeType":"application/gzip","version":"1","md5Checksum":"aaa"}""",
                            mapOf("ETag" to "\"etag-aaa\"")
                        )
                    }
                    req.method == "PATCH" -> {
                        seenIfMatch = req.header("If-Match")
                        jsonResponse(req, 200, "", mapOf("Location" to "https://drive.test/upload/session/1"))
                    }
                    req.method == "PUT" -> jsonResponse(
                        req, 200,
                        """{"id":"arch-1","name":"sync_history_archive.noteit.gz","mimeType":"application/gzip","version":"2","md5Checksum":"bbb"}"""
                    )
                    else -> jsonResponse(req, 500, "unexpected")
                }
            }

            val uploaded = runBlocking {
                matchingClient.uploadAppDataFileFromFile(
                    token = "t",
                    existingFileId = "arch-1",
                    expectedRevision = "arch-1:md5-aaa",
                    name = DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE,
                    mimeType = "application/gzip",
                    file = archiveFile,
                    appProperties = mapOf(
                        "noteit_id" to DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_NOTEIT_ID,
                        "noteit_kind" to DriveSyncPlanner.KIND_SYNC_HISTORY_ARCHIVE
                    )
                )
            }
            assertTrue(getChecked)
            assertEquals("\"etag-aaa\"", seenIfMatch)
            assertEquals("arch-1:md5-bbb", uploaded.revision)

            var patchAttemptedOnMismatch = false
            val mismatchClient = mockClient { req ->
                when (req.method) {
                    "GET" -> jsonResponse(
                        req, 200,
                        """{"id":"arch-1","name":"sync_history_archive.noteit.gz","mimeType":"application/gzip","version":"2","md5Checksum":"changed"}"""
                    )
                    else -> {
                        patchAttemptedOnMismatch = true
                        jsonResponse(req, 500, "should not upload")
                    }
                }
            }
            val mismatchError = runCatching {
                runBlocking {
                    mismatchClient.uploadAppDataFileFromFile(
                        token = "t",
                        existingFileId = "arch-1",
                        expectedRevision = "arch-1:md5-aaa",
                        name = DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE,
                        mimeType = "application/gzip",
                        file = archiveFile,
                        appProperties = mapOf(
                            "noteit_id" to DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_NOTEIT_ID,
                            "noteit_kind" to DriveSyncPlanner.KIND_SYNC_HISTORY_ARCHIVE
                        )
                    )
                }
            }.exceptionOrNull()
            assertNotNull(mismatchError)
            assertFalse(patchAttemptedOnMismatch)
            assertFalse(mismatchError is DriveApiException && mismatchError.code == 500)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

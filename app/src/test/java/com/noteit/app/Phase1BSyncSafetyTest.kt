package com.noteit.app

import com.noteit.app.data.local.DatabaseRowEntity
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.SyncedBlockEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.documents.DocumentFolder
import com.noteit.app.documents.DocumentFolderLogic
import com.noteit.app.documents.DocumentFoldersPayload
import com.noteit.app.documents.DocumentRevisions
import com.noteit.app.model.CalendarEventSyncRecord
import com.noteit.app.model.CellValue
import com.noteit.app.model.ColumnCalculation
import com.noteit.app.model.DatabaseFilterRule
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseRowSyncRecord
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseSortRule
import com.noteit.app.model.FilterOperator
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.sync.CompareResolution
import com.noteit.app.sync.DriveSyncManager
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.EditorSyncGate
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.NotebookFingerprint
import com.noteit.app.sync.NotebookManifestV2
import com.noteit.app.sync.ORPHAN_BLOB_GRACE_PERIOD_MS
import com.noteit.app.sync.PageManifestEntry
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncHistoryArchive
import com.noteit.app.sync.SyncHistoryArchivePayload
import com.noteit.app.sync.computeOrphanBlobsToDelete
import com.noteit.app.sync.duplicateManifestConflictId
import com.noteit.app.sync.mergeManifestsDetailed
import com.noteit.app.sync.resolveCompare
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class Phase1BSyncSafetyTest {

    private fun sampleStroke(id: String) = InkStroke(
        id = id,
        toolType = ToolType.BALLPOINT,
        colorArgb = 0xFF1E293B,
        strokeWidth = 3f,
        points = listOf(StrokePoint(1f, 1f, 0.5f, 1L), StrokePoint(10f, 10f, 0.5f, 2L))
    )

    private fun entry(
        id: String,
        index: Int,
        notebookId: String = "nb1",
        content: PageContent = PageContent()
    ): PageManifestEntry {
        val bundle = PageExportBundle(
            id = id,
            pageIndex = index,
            widthPt = 400f,
            heightPt = 600f,
            template = "RULED",
            paperColorHex = "#FFFFFF",
            pdfPageIndex = null,
            pdfFileName = null,
            content = content,
            updatedAt = 0L
        )
        val hash = NotebookFingerprint.pageHash(bundle)
        return PageManifestEntry(
            id = id,
            pageIndex = index,
            widthPt = 400f,
            heightPt = 600f,
            template = "RULED",
            paperColorHex = "#FFFFFF",
            updatedAt = 10L,
            pageHash = hash,
            pageBlobName = if (content.isEmpty) null else NotebookFingerprint.pageBlobName(notebookId, id, hash),
            contentHash = hash
        )
    }

    private fun manifest(pages: List<PageManifestEntry>, id: String = "nb1") = NotebookManifestV2(
        schemaVersion = 2,
        id = id,
        title = "Notes",
        coverColorHex = "#4F46E5",
        coverStyle = "MINIMAL",
        defaultTemplate = "RULED",
        defaultPaperColorHex = "#FFFFFF",
        createdAt = 1L,
        updatedAt = 10L,
        pages = pages
    )

    private fun mockClient(handler: (Request) -> Response): GoogleDriveApiClient {
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> handler(chain.request()) }).build()
        return GoogleDriveApiClient(
            httpClient = okHttp,
            baseUrl = "https://drive.test/v3",
            uploadUrl = "https://drive.test/upload/v3",
            retryDelayFn = { _, _ -> 0L }
        )
    }

    private fun response(
        req: Request,
        code: Int,
        body: String = "",
        contentType: String = "application/json",
        headers: Map<String, String> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody(contentType.toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    // 1. NotebookFingerprint pageOrder
    @Test
    fun fingerprintIncludesPageOrderForDigestEqualityAndCompareResolution() {
        val baseM = manifest(listOf(entry("p0", 0), entry("p1", 1), entry("p2", 2)))
        val reorderedLocalM = manifest(listOf(entry("p2", 0), entry("p0", 1), entry("p1", 2)))
        val reorderedRemoteM = manifest(listOf(entry("p1", 0), entry("p2", 1), entry("p0", 2)))
        val editedRemoteM = manifest(listOf(entry("p0", 0), entry("p1", 1, content = PageContent(strokes = listOf(sampleStroke("s1")))), entry("p2", 2)))

        val base = NotebookFingerprint.of(baseM)
        val localFp = NotebookFingerprint.of(reorderedLocalM)
        val remoteReorderFp = NotebookFingerprint.of(reorderedRemoteM)
        val remoteEditFp = NotebookFingerprint.of(editedRemoteM)

        assertNotEquals(base.digest(), localFp.digest())
        assertFalse(base.sameContentAs(localFp))
        assertFalse(localFp.sameContentAs(remoteReorderFp))

        // Competing reorders must go to MERGE_OR_CONFLICT and fail closed
        assertEquals(CompareResolution.MERGE_OR_CONFLICT, resolveCompare(localFp, remoteReorderFp, base, emptySet()))
        assertNull(mergeManifestsDetailed(base, reorderedLocalM, reorderedRemoteM, localFp, remoteReorderFp))

        // Single-side reorder vs remote stroke edit merges cleanly
        assertEquals(CompareResolution.MERGE_OR_CONFLICT, resolveCompare(localFp, remoteEditFp, base, emptySet()))
        val merged = mergeManifestsDetailed(base, reorderedLocalM, editedRemoteM, localFp, remoteEditFp)!!
        assertEquals(listOf("p2", "p0", "p1"), merged.manifest.pages.map { it.id })
        assertNotNull(merged.manifest.pages.first { it.id == "p1" }.pageBlobName)

        // Single-side reorder vs unchanged remote uploads local
        assertEquals(CompareResolution.UPLOAD_LOCAL, resolveCompare(localFp, base, base, emptySet()))
    }

    // 2. Pending self-upload safety
    @Test
    fun uncommittedMergedManifestNotInPendingUploadsDoesNotOverwriteRemote() {
        val baseM = manifest(listOf(entry("p0", 0), entry("p1", 1)))
        val localM = manifest(listOf(entry("p0", 0, content = PageContent(strokes = listOf(sampleStroke("l")))), entry("p1", 1)))
        val remoteMergedM = manifest(
            listOf(
                entry("p0", 0, content = PageContent(strokes = listOf(sampleStroke("l")))),
                entry("p1", 1, content = PageContent(strokes = listOf(sampleStroke("r"))))
            )
        )
        val resolution = resolveCompare(
            left = NotebookFingerprint.of(localM),
            right = NotebookFingerprint.of(remoteMergedM),
            base = NotebookFingerprint.of(baseM),
            pendingSelfUploads = emptySet()
        )
        assertEquals(CompareResolution.MERGE_OR_CONFLICT, resolution)
    }

    // 3. Deterministic duplicate manifest conflict ID
    @Test
    fun duplicateManifestConflictIdIsDeterministicAndDistinct() {
        val idA1 = duplicateManifestConflictId("nb1", "drive-loser-1", "digest-abc")
        val idA2 = duplicateManifestConflictId("nb1", "drive-loser-1", "digest-abc")
        val idB = duplicateManifestConflictId("nb1", "drive-loser-2", "digest-abc")
        val idC = duplicateManifestConflictId("nb1", "drive-loser-1", "digest-xyz")
        assertEquals(idA1, idA2)
        assertNotEquals(idA1, idB)
        assertNotEquals(idA1, idC)
    }

    // 4. EditorSyncGate
    @Test
    fun editorSyncGateTracksMultipleHoldersAndRestoresOnForeground() {
        val gate = EditorSyncGate()
        assertFalse(gate.isActive)

        assertTrue(gate.acquire(DriveSyncManager.NOTEBOOK_EDITOR_HOLDER))
        assertTrue(gate.isActive)

        // Second holder does not transition inactive -> active
        assertFalse(gate.acquire(DriveSyncManager.DOCUMENTS_EDITOR_HOLDER))
        assertTrue(gate.isActive)

        // Releasing one holder keeps gate active
        assertFalse(gate.release(DriveSyncManager.NOTEBOOK_EDITOR_HOLDER))
        assertTrue(gate.isActive)

        // Background yields gate without forgetting active holders
        assertTrue(gate.onAppBackground())
        assertFalse(gate.isActive)

        // Foreground immediately restores gate because Documents holder is still active
        assertTrue(gate.onAppForeground())
        assertTrue(gate.isActive)

        // Releasing last holder finally deactivates gate
        assertTrue(gate.release(DriveSyncManager.DOCUMENTS_EDITOR_HOLDER))
        assertFalse(gate.isActive)

        // Foreground with no holders stays inactive
        assertFalse(gate.onAppBackground())
        assertFalse(gate.onAppForeground())
        assertFalse(gate.isActive)
    }

    // 5. GoogleDriveApiClient retries, maxBytes, query escaping, pagination loop guard
    @Test
    fun driveClientRetriesWritesAndDownloadsOn429And503() = runBlocking {
        val dir = Files.createTempDirectory("noteit_p1b_retry").toFile()
        try {
            val attempts = mutableMapOf<String, AtomicInteger>()
            fun failOnce(key: String, code: Int): Boolean {
                val n = attempts.getOrPut(key) { AtomicInteger(0) }.incrementAndGet()
                return n == 1
            }
            val itemJson = """{"id":"f1","name":"x","mimeType":"application/json","version":"1"}"""
            val client = mockClient { req ->
                val key = "${req.method}:${req.url.encodedPath}"
                when {
                    req.url.encodedPath.endsWith("/files") && req.method == "POST" && req.url.queryParameter("uploadType") == null -> {
                        if (failOnce("createFolder", 429)) response(req, 429, "rate") else response(req, 200, itemJson)
                    }
                    req.method == "PATCH" && req.url.queryParameter("uploadType") == null -> {
                        if (failOnce("updateMeta", 503)) response(req, 503, "down") else response(req, 200, itemJson)
                    }
                    req.url.queryParameter("uploadType") == "multipart" -> {
                        if (failOnce("multipart", 429)) response(req, 429, "rate") else response(req, 200, itemJson)
                    }
                    req.url.queryParameter("uploadType") == "resumable" -> {
                        if (failOnce("resumableInit", 503)) response(req, 503, "down")
                        else response(req, 200, "", headers = mapOf("Location" to "https://drive.test/session/1"))
                    }
                    req.url.encodedPath.endsWith("/session/1") && req.method == "PUT" -> {
                        if (failOnce("resumableChunk", 429)) response(req, 429, "rate") else response(req, 200, itemJson)
                    }
                    req.method == "GET" && req.url.queryParameter("alt") == "media" -> {
                        if (failOnce("download", 503)) response(req, 503, "down") else response(req, 200, "hello", "text/plain")
                    }
                    else -> response(req, 404, "{}")
                }
            }

            assertEquals("f1", client.createFolder("t", "Dir", null, "id").id)
            assertEquals("f1", client.updateFileMetadata("t", "f1", newName = "New").id)
            assertEquals("f1", client.uploadFileMultipart("t", null, "n", null, "text/plain", "hi".toByteArray(), emptyMap()).id)

            val uploadSrc = File(dir, "u.bin").apply { writeBytes("payload".toByteArray()) }
            assertEquals("f1", client.uploadFileResumable("t", null, "u.bin", null, "application/octet-stream", uploadSrc, emptyMap()).id)

            val dlDest = File(dir, "d.bin")
            assertTrue(client.downloadFileToFile("t", "f1", dlDest))
            assertEquals("hello", dlDest.readText())
            assertTrue(attempts.values.all { it.get() == 2 })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun driveClientEnforcesMaxBytesOn200And206Downloads() = runBlocking {
        val dir = Files.createTempDirectory("noteit_p1b_maxbytes").toFile()
        try {
            val client200 = mockClient { req ->
                response(req, 200, "x".repeat(2048), "application/octet-stream")
            }
            val err200 = runCatching {
                client200.downloadFileToFile("t", "f1", File(dir, "a.bin"), maxBytes = 1024L)
            }.exceptionOrNull()
            assertTrue(err200 is IOException)

            val client206 = mockClient { req ->
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes 0-511/2048")
                    .body(ByteArray(512).toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            val err206 = runCatching {
                client206.downloadFileToFile("t", "f1", File(dir, "b.bin"), resume = true, maxBytes = 1024L)
            }.exceptionOrNull()
            assertTrue(err206 is IOException)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun driveClientEscapesParentIdAndGuardsRepeatingPageToken() = runBlocking {
        var seenQuery: String? = null
        val escapeClient = mockClient { req ->
            seenQuery = req.url.queryParameter("q")
            response(req, 200, """{"files":[]}""")
        }
        escapeClient.listChildrenRecursive("t", "folder'id\\x")
        assertTrue(seenQuery != null && seenQuery!!.contains("'folder\\'id\\\\x' in parents"))

        val loopClient = mockClient { req ->
            if (req.url.encodedPath.endsWith("/changes")) {
                response(req, 200, """{"changes":[],"nextPageToken":"same-tok"}""")
            } else {
                response(req, 200, """{"files":[],"nextPageToken":"same-tok"}""")
            }
        }
        assertTrue(runCatching { loopClient.listAppDataFiles("t") }.exceptionOrNull() is IOException)
        assertTrue(runCatching { loopClient.listAppDataChanges("t", "start") }.exceptionOrNull() is IOException)
    }

    // 6. Fail-closed modifiedTimeMs <= 0L grace periods
    @Test
    fun gracePeriodsFailClosedWhenModifiedTimeIsMissing() {
        val m = manifest(listOf(entry("p0", 0)))
        val unknownTimeBlob = RemoteDriveItem(
            "b0", "page.nb1.p0.dead.nbin.gz", "application/gzip", null,
            modifiedTimeMs = 0L, trashed = false, noteItId = "nb1", itemKind = DriveSyncPlanner.KIND_NOTEBOOK_PAGE
        )
        assertTrue(
            computeOrphanBlobsToDelete(
                manifest = m,
                remotePageBlobs = listOf(unknownTimeBlob),
                remoteImageBlobs = emptyList(),
                legacyV1Items = emptyList(),
                minAgeMs = ORPHAN_BLOB_GRACE_PERIOD_MS,
                nowMs = 100_000_000_000L
            ).isEmpty()
        )

        val unknownTimePurge = RemoteDriveItem(
            "p1", DocumentRevisions.purgeFileName("doc-1"), "application/json", null,
            modifiedTimeMs = 0L, trashed = false, noteItId = "doc-1", itemKind = DocumentRevisions.PURGE_KIND
        )
        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = SyncHistoryArchivePayload(purgedDocumentIds = setOf("doc-1")),
            appDataItems = listOf(unknownTimePurge),
            nowMs = 100_000_000_000L,
            minLooseDeleteAgeMs = SyncHistoryArchive.DEFAULT_LOOSE_DELETE_GRACE_MS
        )
        assertTrue(plan.looseItemsToDelete.isEmpty())
    }

    // 7. Non-notebook RMW planners & monotone DocumentFolder deletions
    @Test
    fun folderAndSyncedBlockPlannersProtectConcurrentLocalMutations() {
        val fDeleted = FolderEntity(id = "f-del", name = "Gone", isDeleted = true, updatedAt = 50L)
        val fNewer = FolderEntity(id = "f-new", name = "LocalNew", updatedAt = 500L)
        val fOlder = FolderEntity(id = "f-old", name = "LocalOld", updatedAt = 100L)
        val folderPlan = NoteRepository.planSyncedFolderUpsert(
            existingById = listOf(fDeleted, fNewer, fOlder).associateBy { it.id },
            incoming = listOf(
                FolderEntity(id = "f-del", name = "RemoteActive", updatedAt = 999L),
                FolderEntity(id = "f-new", name = "RemoteStale", updatedAt = 200L),
                FolderEntity(id = "f-old", name = "RemoteNewer", updatedAt = 300L),
                FolderEntity(id = "f-brand-new", name = "Added", updatedAt = 300L)
            )
        )
        assertEquals(listOf("f-del"), folderPlan.locallyDeleted.map { it.id })
        assertTrue(folderPlan.hasNewerLocal)
        assertEquals(setOf("f-old", "f-brand-new"), folderPlan.toUpsert.map { it.id }.toSet())

        val blockPlan = NoteRepository.planSyncedBlockUpsert(
            existing = listOf(
                SyncedBlockEntity("g-newer", "{}", 500L),
                SyncedBlockEntity("g-added", "{}", 250L),
                SyncedBlockEntity("g-older", "{}", 100L)
            ),
            incoming = listOf(
                SyncedBlockEntity("g-newer", "{}", 200L),
                SyncedBlockEntity("g-older", "{}", 300L),
                SyncedBlockEntity("g-remote", "{}", 300L)
            )
        )
        assertEquals(setOf("g-older", "g-remote"), blockPlan.itemsToUpsert.map { it.syncGroupId }.toSet())
        assertTrue(blockPlan.hasNewerOrAddedLocal)
    }

    @Test
    fun documentFolderMergeKeepsDeletionsMonotoneRegardlessOfClockSkew() {
        val local = DocumentFoldersPayload(
            updatedAt = 100L,
            folders = listOf(
                DocumentFolder(id = "f1", name = "DeletedLocal", isDeleted = true, updatedAt = 10L),
                DocumentFolder(id = "f2", name = "ActiveFastClock", isDeleted = false, updatedAt = 999L)
            )
        )
        val remote = DocumentFoldersPayload(
            updatedAt = 999L,
            folders = listOf(
                DocumentFolder(id = "f1", name = "ActiveFastClock", isDeleted = false, updatedAt = 999L),
                DocumentFolder(id = "f2", name = "DeletedRemote", isDeleted = true, updatedAt = 10L)
            )
        )
        val merged = DocumentFolderLogic.mergePayloads(local, remote).folders.associateBy { it.id }
        assertTrue(merged["f1"]!!.isDeleted)
        assertEquals(999L, merged["f1"]!!.updatedAt)
        assertTrue(merged["f2"]!!.isDeleted)
        assertEquals(999L, merged["f2"]!!.updatedAt)
    }

    // 8. Planner sync merge & primary date reindex
    @Test
    fun reindexPrimaryDateRowBumpsUpdatedAtOnlyWhenChanged() {
        val row = DatabaseRowEntity(
            id = "r1",
            databaseId = "db1",
            title = "Task",
            primaryDateEpochDay = 100L,
            primaryEndDateEpochDay = 100L,
            updatedAt = 500L
        )
        assertNull(
            PlannerRepository.reindexPrimaryDateRow(
                row,
                CellValue(dateEpochDay = 100L, endDateEpochDay = 100L),
                now = 600L
            )
        )
        val changed = PlannerRepository.reindexPrimaryDateRow(
            row,
            CellValue(dateEpochDay = 200L, endDateEpochDay = 201L),
            now = 400L // clock skewed behind row.updatedAt
        )
        assertNotNull(changed)
        assertEquals(200L, changed!!.primaryDateEpochDay)
        assertEquals(201L, changed.primaryEndDateEpochDay)
        assertEquals(501L, changed.updatedAt)
    }

    @Test
    fun mergeDatabaseBundlesPrunesViewsDeletedOptionsAndBreaksRowTiesDeterministically() {
        val titleProp = DatabaseProperty("p-title", "Name", PropertyType.TITLE, sortOrder = 0)
        val statusLocal = DatabaseProperty(
            id = "p-status",
            name = "Status",
            type = PropertyType.SELECT,
            options = listOf(PropertyOption("o-keep", "Keep"), PropertyOption("o-new-a", "A")),
            deletedOptionIds = setOf("o-del"),
            sortOrder = 1
        )
        val statusRemote = DatabaseProperty(
            id = "p-status",
            name = "Status",
            type = PropertyType.SELECT,
            options = listOf(PropertyOption("o-keep", "Keep"), PropertyOption("o-del", "Deleted"), PropertyOption("o-new-b", "B")),
            sortOrder = 1
        )
        val deletedDate = DatabaseProperty("p-date", "Date", PropertyType.DATE, sortOrder = 2)
        val dueLocal = DatabaseProperty("p-due", "Due", PropertyType.DUE_COUNTDOWN, targetDatePropertyId = "p-date", sortOrder = 3)

        val view = SavedDatabaseView(
            id = "v1",
            name = "Table",
            visiblePropertyIds = listOf("p-title", "p-date", "p-status"),
            filters = listOf(
                DatabaseFilterRule(id = "flt1", propertyId = "p-date", operator = FilterOperator.IS_NOT_EMPTY),
                DatabaseFilterRule(id = "flt2", propertyId = "p-status", operator = FilterOperator.IS_NOT_EMPTY)
            ),
            sorts = listOf(DatabaseSortRule("p-date"), DatabaseSortRule("p-title")),
            groupByPropertyId = "p-date",
            subGroupByPropertyId = "p-date",
            calendarDatePropertyId = "p-date",
            columnCalculations = mapOf("p-date" to ColumnCalculation.COUNT_ALL, "p-title" to ColumnCalculation.COUNT_ALL)
        )

        val dbA = UserDatabaseExportBundle(
            id = "db1",
            name = "DB",
            schema = DatabaseSchema(listOf(titleProp, statusLocal, dueLocal), deletedPropertyIds = setOf("p-date")),
            views = listOf(view),
            metaUpdatedAt = 200L,
            updatedAt = 200L,
            rows = listOf(DatabaseRowSyncRecord("r1", "db1", "Alpha", updatedAt = 100L))
        )
        val dbB = UserDatabaseExportBundle(
            id = "db1",
            name = "DB",
            schema = DatabaseSchema(listOf(titleProp, statusRemote, deletedDate)),
            views = listOf(view),
            metaUpdatedAt = 150L,
            updatedAt = 200L,
            rows = listOf(DatabaseRowSyncRecord("r1", "db1", "Zebra", updatedAt = 100L))
        )

        val ab = PlannerEngine.mergeDatabaseBundles(dbA, dbB)
        val ba = PlannerEngine.mergeDatabaseBundles(dbB, dbA)

        val statusMerged = ab.schema.properties.first { it.id == "p-status" }
        assertEquals(setOf("o-keep", "o-new-a", "o-new-b"), statusMerged.options.map { it.id }.toSet())
        assertFalse("o-del" in statusMerged.options.map { it.id })
        assertNull(ab.schema.properties.first { it.id == "p-due" }.targetDatePropertyId)

        val mergedView = ab.views.single()
        assertEquals(listOf("p-title", "p-status"), mergedView.visiblePropertyIds)
        assertEquals(listOf("p-status"), mergedView.filters.map { it.propertyId })
        assertEquals(listOf("p-title"), mergedView.sorts.map { it.propertyId })
        assertNull(mergedView.groupByPropertyId)
        assertNull(mergedView.subGroupByPropertyId)
        assertNull(mergedView.calendarDatePropertyId)
        assertEquals(setOf("p-title"), mergedView.columnCalculations.keys)

        // Row tie-break is commutative
        assertEquals("Zebra", ab.rows.single().title)
        assertEquals(ab.rows.single().title, ba.rows.single().title)
    }

    @Test
    fun mergeCalendarEventsHonorsUntilUpdatedAtAndBreaksTiesDeterministically() {
        val extended = CalendarEventSyncRecord(
            id = "rec1",
            title = "Series",
            startDateEpochDay = 100L,
            endDateEpochDay = 100L,
            recurrenceRule = RecurrenceSpec(RecurrenceRule.WEEKLY, untilEpochDay = 400L, excludedEpochDays = setOf(107L), untilUpdatedAt = 200L).encode(),
            updatedAt = 200L
        )
        val olderTruncated = CalendarEventSyncRecord(
            id = "rec1",
            title = "Series",
            startDateEpochDay = 100L,
            endDateEpochDay = 100L,
            recurrenceRule = RecurrenceSpec(RecurrenceRule.WEEKLY, untilEpochDay = 200L, excludedEpochDays = setOf(114L), untilUpdatedAt = 100L).encode(),
            updatedAt = 150L
        )
        val mergedExtended = PlannerEngine.mergeCalendarEvents(listOf(olderTruncated), listOf(extended)).single()
        val extSpec = RecurrenceSpec.parse(mergedExtended.recurrenceRule)
        assertEquals(400L, extSpec.untilEpochDay)
        assertEquals(200L, extSpec.untilUpdatedAt)
        assertEquals(setOf(107L, 114L), extSpec.excludedEpochDays)

        // Explicit THIS_AND_FOLLOWING truncation stamps untilUpdatedAt and beats older extended copy
        val truncatedSpec = PlannerEngine.applyRecurringDelete(
            startEpochDay = 100L,
            endEpochDay = 100L,
            spec = RecurrenceSpec(RecurrenceRule.WEEKLY, untilEpochDay = 400L, untilUpdatedAt = 200L),
            occurrenceStartEpochDay = 121L,
            scope = RecurringDeleteScope.THIS_AND_FOLLOWING,
            nowMs = 300L
        )!!
        assertEquals(120L, truncatedSpec.untilEpochDay)
        assertEquals(300L, truncatedSpec.untilUpdatedAt)
        val mergedTruncated = PlannerEngine.mergeCalendarEvents(
            listOf(extended),
            listOf(extended.copy(recurrenceRule = truncatedSpec.encode(), updatedAt = 300L))
        ).single()
        assertEquals(120L, RecurrenceSpec.parse(mergedTruncated.recurrenceRule).untilEpochDay)

        // Commutative equal-updatedAt tie-break
        val evA = CalendarEventSyncRecord("e1", "Alpha", startDateEpochDay = 10L, endDateEpochDay = 10L, updatedAt = 50L)
        val evB = CalendarEventSyncRecord("e1", "Zebra", startDateEpochDay = 10L, endDateEpochDay = 10L, updatedAt = 50L)
        assertEquals(
            PlannerEngine.mergeCalendarEvents(listOf(evA), listOf(evB)).single().title,
            PlannerEngine.mergeCalendarEvents(listOf(evB), listOf(evA)).single().title
        )
    }
}

package com.noteit.app

import com.noteit.app.documents.DocumentMarkdownImporter
import com.noteit.app.documents.DocumentRevisions
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.model.CalendarEventSyncRecord
import com.noteit.app.model.DatabaseFactory
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseRowSyncRecord
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.FolderTreeSanitizer
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.sync.BoundedInputStream
import com.noteit.app.sync.DriveApiException
import com.noteit.app.sync.DriveRevisionConflictException
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.GzipCodec
import com.noteit.app.sync.NotebookHistory
import com.noteit.app.sync.NotebookManifestV2
import com.noteit.app.sync.ORPHAN_BLOB_GRACE_PERIOD_MS
import com.noteit.app.sync.PageManifestEntry
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.RestoreStagingCache
import com.noteit.app.sync.SyncHistoryArchive
import com.noteit.app.sync.SyncHistoryArchivePayload
import com.noteit.app.sync.computeOrphanBlobsToDelete
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class Phase2SyncTest {

    private fun mockClient(handler: (Request) -> Response): GoogleDriveApiClient {
        val okHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> handler(chain.request()) }).build()
        return GoogleDriveApiClient(
            httpClient = okHttp,
            baseUrl = "https://custom.drive.test/v3",
            uploadUrl = "https://custom.drive.test/upload/v3"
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

    @Test
    fun gzipCodecAndBoundedInputStreamEnforceMaxBytes() {
        val raw = ByteArray(10_000) { (it % 251).toByte() }
        val compressed = GzipCodec.compress(raw)
        assertArrayEquals(raw, GzipCodec.decompressIfGzipped(compressed, maxBytes = 10_000))
        val err = runCatching { GzipCodec.decompressIfGzipped(compressed, maxBytes = 1024) }.exceptionOrNull()
        assertTrue(err is IOException)

        val bounded = BoundedInputStream(ByteArrayInputStream(raw), 512L)
        val buf = ByteArray(1024)
        val boundedErr = runCatching { bounded.read(buf, 0, buf.size) }.exceptionOrNull()
        assertTrue(boundedErr is IOException)
    }

    @Test
    fun restoreStagingCacheRejectsTraversalAndClearAllRemovesFiles() {
        val dir = Files.createTempDirectory("noteit_p2_stage").toFile()
        try {
            val cache = RestoreStagingCache(dir)
            assertTrue(runCatching { cache.pageFile("nb1", "..") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { cache.pageFile("nb1", ".") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { cache.imageFile("nb1", "..") }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { cache.imageFile("nb1", ".") }.exceptionOrNull() is IllegalArgumentException)

            val valid = cache.pageFile("nb1", "page.abc.nbin.gz")
            valid.writeText("ok")
            assertTrue(valid.exists())
            cache.clearAll()
            assertFalse(valid.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun driveClientHonorsBaseUrlFormatsErrorsAndCapsDownloads() = runBlocking {
        val seenUrls = mutableListOf<String>()
        val client = mockClient { req ->
            seenUrls.add(req.url.toString())
            when {
                req.url.encodedPath.endsWith("/files") && req.method == "GET" ->
                    response(req, 200, """{"files":[]}""")
                req.url.encodedPath.endsWith("/big") ->
                    response(req, 200, "x".repeat(4096), "text/plain")
                req.url.encodedPath.endsWith("/err") ->
                    response(req, 403, """{"error":{"code":403,"message":"Storage quota exceeded.\nMore details."}}""")
                req.method == "DELETE" ->
                    response(req, 204, "")
                else -> response(req, 404, "{}")
            }
        }

        client.listAppDataFiles("tok")
        client.deleteFilePermanently("tok", "abc")
        assertTrue(seenUrls.all { it.startsWith("https://custom.drive.test/v3/") })

        val capErr = runCatching { client.downloadFileBytes("tok", "big", maxBytes = 1024L) }.exceptionOrNull()
        assertTrue(capErr is IOException)

        val apiErr = runCatching { client.downloadFileBytes("tok", "err") }.exceptionOrNull() as? DriveApiException
        assertNotNull(apiErr)
        assertEquals(403, apiErr!!.code)
        assertFalse(apiErr.message.contains("{"))
        assertFalse(apiErr.message.contains("\n"))
        assertTrue(apiErr.message.contains("Storage quota exceeded."))
    }

    @Test
    fun downloadFileToFileHandlesMultiple206Chunks() = runBlocking {
        val dir = Files.createTempDirectory("noteit_p2_206").toFile()
        try {
            val payload = ByteArray(100) { i -> i.toByte() }
            val requests = mutableListOf<String?>()
            val client = mockClient { req ->
                val range = req.header("Range")
                requests.add(range)
                val start = range?.removePrefix("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                val end = minOf(start + 29, payload.lastIndex)
                val slice = payload.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${payload.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            val dest = File(dir, "multi.bin")
            val ok = client.downloadFileToFile("tok", "f1", dest, resume = true, remoteVersion = "v1")
            assertTrue(ok)
            assertArrayEquals(payload, dest.readBytes())
            assertEquals(4, requests.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resumableUploadDeletesSessionFileOn401And403() = runBlocking {
        val dir = Files.createTempDirectory("noteit_p2_resumable").toFile()
        try {
            val dataFile = File(dir, "source.pdf").apply { writeBytes(ByteArray(128) { 7 }) }
            for (status in listOf(401, 403)) {
                val sessionFile = File(dir, "upload-$status.meta").apply {
                    writeText(
                        """{"sessionUri":"https://custom.drive.test/sess/$status","fileLength":${dataFile.length()},"lastModifiedMs":${dataFile.lastModified()},"name":"source.pdf","createdAtMs":${System.currentTimeMillis()}}"""
                    )
                }
                val client = mockClient { req ->
                    response(req, status, """{"error":{"message":"Auth error $status"}}""")
                }
                val err = runCatching {
                    client.uploadFileResumable(
                        token = "tok",
                        existingFileId = null,
                        name = "source.pdf",
                        parentId = "appDataFolder",
                        mimeType = "application/pdf",
                        file = dataFile,
                        appProperties = emptyMap(),
                        sessionFile = sessionFile
                    )
                }.exceptionOrNull()
                assertTrue(err is DriveApiException && err.code == status)
                assertFalse("Session file must be deleted on HTTP $status", sessionFile.exists())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun multipartUploadChecksExpectedRevisionAndThrowsConflictException() = runBlocking {
        var seenIfMatch: String? = null
        val client = mockClient { req ->
            when {
                req.method == "GET" -> response(
                    req, 200,
                    """{"id":"doc-1","name":"folders.json","mimeType":"application/json","version":"1","md5Checksum":"abc"}""",
                    headers = mapOf("ETag" to "\"etag-abc\"")
                )
                req.method == "PATCH" -> {
                    seenIfMatch = req.header("If-Match")
                    response(
                        req, 200,
                        """{"id":"doc-1","name":"folders.json","mimeType":"application/json","version":"2","md5Checksum":"def"}"""
                    )
                }
                else -> response(req, 500, "{}")
            }
        }
        client.uploadAppDataFile(
            token = "tok",
            existingFileId = "doc-1",
            name = "folders.json",
            mimeType = "application/json",
            bytes = "{}".toByteArray(),
            appProperties = emptyMap(),
            expectedRevision = "doc-1:md5-abc"
        )
        assertEquals("\"etag-abc\"", seenIfMatch)

        val conflictClient = mockClient { req ->
            response(
                req, 200,
                """{"id":"doc-1","name":"folders.json","mimeType":"application/json","version":"2","md5Checksum":"other"}"""
            )
        }
        val conflictErr = runCatching {
            conflictClient.uploadAppDataFile(
                token = "tok",
                existingFileId = "doc-1",
                name = "folders.json",
                mimeType = "application/json",
                bytes = "{}".toByteArray(),
                appProperties = emptyMap(),
                expectedRevision = "doc-1:md5-abc"
            )
        }.exceptionOrNull()
        assertTrue(conflictErr is DriveRevisionConflictException)
    }

    @Test
    fun markdownImporterDegradesMissingAttachmentToText() {
        val md = "![Photo](12345678-1234-1234-1234-1234567890ab.png)"
        val doc = DocumentMarkdownImporter.parseMarkdown(md, attachmentExists = { false })
        val first = doc.blocks.first()
        assertEquals(TextBlockKind.TEXT, first.kind)
        assertNull(first.attachment)
    }

    @Test
    fun documentRevisionsBoundParentSegmentAndAvoidStackedSuffixes() {
        assertEquals(
            "r3+r4+r5+r6",
            DocumentRevisions.boundedParentSegment(listOf("r1", "r2", "r3", "r4", "r5", "r6"))
        )
        assertEquals("root", DocumentRevisions.boundedParentSegment(emptyList()))
        assertEquals(
            "Notes (conflict copy)",
            DocumentRevisions.conflictCopyTitle("Notes (conflict copy)", " (conflict copy)")
        )
        assertEquals(
            "Notes (conflict copy)",
            DocumentRevisions.conflictCopyTitle("Notes", " (conflict copy)")
        )
    }

    @Test
    fun notebookHistoryIgnoresMalformedNonPurgeAndFailsClosedOnBadPurge() {
        val badFutureOp = RemoteDriveItem(
            "1", "state.UNKNOWN_OP.tag1", "application/json", null, 1L, false, "nb-1", NotebookHistory.KIND
        )
        assertNull(NotebookHistory.parse(badFutureOp))

        val badPurge = RemoteDriveItem(
            "2", "state.PURGE.permanent", "application/json", null, 1L, false, null, NotebookHistory.KIND
        )
        assertTrue(runCatching { NotebookHistory.parse(badPurge) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun plannerMergeReconcilesColumnsViewsDeletesAndRescheduledRecurrence() {
        val bp = DatabaseFactory.createBlankDatabase("DB", id = "db-1")
        val colA = DatabaseProperty("col-a", "A", PropertyType.TEXT, sortOrder = 1)
        val colB = DatabaseProperty("col-b", "B", PropertyType.TEXT, sortOrder = 1)
        val colDeleted = DatabaseProperty("col-del", "Old", PropertyType.TEXT, sortOrder = 2)
        val viewA = SavedDatabaseView("view-a", "Board")
        val viewDeleted = SavedDatabaseView("view-del", "Gone")

        val local = UserDatabaseExportBundle(
            id = "db-1",
            name = "DB",
            schema = DatabaseSchema(bp.schema.properties + colA, deletedPropertyIds = setOf(colDeleted.id)),
            views = bp.views + viewA,
            deletedViewIds = setOf(viewDeleted.id),
            metaUpdatedAt = 200L,
            updatedAt = 200L,
            rows = listOf(
                DatabaseRowSyncRecord("r-del", "db-1", "Deleted", isDeleted = true, updatedAt = 100L)
            )
        )
        val remote = UserDatabaseExportBundle(
            id = "db-1",
            name = "DB",
            schema = DatabaseSchema(bp.schema.properties + colB + colDeleted),
            views = bp.views + viewDeleted,
            metaUpdatedAt = 150L,
            updatedAt = 300L,
            rows = listOf(
                DatabaseRowSyncRecord("r-del", "db-1", "Resurrected", isDeleted = false, updatedAt = 999L)
            )
        )
        val merged = PlannerEngine.mergeDatabaseBundles(local, remote)
        val propIds = merged.schema.properties.map { it.id }.toSet()
        assertTrue("col-a" in propIds && "col-b" in propIds)
        assertFalse("col-del" in propIds)
        val viewIds = merged.views.map { it.id }.toSet()
        assertTrue("view-a" in viewIds)
        assertFalse("view-del" in viewIds)
        assertTrue(merged.rows.single().isDeleted)
        assertEquals(999L, merged.rows.single().updatedAt)

        // Rescheduled recurring event must keep the winner's extended untilEpochDay instead of reverting via minOrNull().
        val localEv = CalendarEventSyncRecord(
            id = "ev-1",
            title = "Series",
            startDateEpochDay = 100L,
            endDateEpochDay = 100L,
            recurrenceRule = RecurrenceSpec(RecurrenceRule.WEEKLY, untilEpochDay = 200L, excludedEpochDays = setOf(107L)).encode(),
            updatedAt = 100L
        )
        val remoteExtended = CalendarEventSyncRecord(
            id = "ev-1",
            title = "Series",
            startDateEpochDay = 110L,
            endDateEpochDay = 110L,
            recurrenceRule = RecurrenceSpec(RecurrenceRule.WEEKLY, untilEpochDay = 400L, excludedEpochDays = emptySet()).encode(),
            updatedAt = 500L
        )
        val mergedEv = PlannerEngine.mergeCalendarEvents(listOf(localEv), listOf(remoteExtended)).single()
        val parsedSpec = RecurrenceSpec.parse(mergedEv.recurrenceRule)
        assertEquals(400L, parsedSpec.untilEpochDay)
        assertTrue(parsedSpec.excludedEpochDays.isEmpty())

        // Monotone calendar event deletion regardless of clock skew.
        val deletedEv = localEv.copy(id = "ev-2", isDeleted = true, updatedAt = 10L)
        val staleActiveEv = localEv.copy(id = "ev-2", isDeleted = false, updatedAt = 999L)
        val mergedDel = PlannerEngine.mergeCalendarEvents(listOf(deletedEv), listOf(staleActiveEv)).single()
        assertTrue(mergedDel.isDeleted)
        assertEquals(999L, mergedDel.updatedAt)
    }

    @Test
    fun orphanBlobAndHistoryArchiveRespectGracePeriods() {
        val now = 100_000_000_000L
        val recentBlob = RemoteDriveItem(
            "recent", "page.nb.p1.new.nbin.gz", "application/gzip", null,
            modifiedTimeMs = now - 60_000L, trashed = false, noteItId = "nb", itemKind = DriveSyncPlanner.KIND_NOTEBOOK_PAGE
        )
        val oldBlob = RemoteDriveItem(
            "old", "page.nb.p1.old.nbin.gz", "application/gzip", null,
            modifiedTimeMs = now - ORPHAN_BLOB_GRACE_PERIOD_MS - 1_000L, trashed = false, noteItId = "nb", itemKind = DriveSyncPlanner.KIND_NOTEBOOK_PAGE
        )
        val m = NotebookManifestV2(
            id = "nb",
            title = "NB",
            coverColorHex = "#000000",
            coverStyle = "MINIMAL",
            defaultTemplate = "BLANK",
            defaultPaperColorHex = "#FFFFFF",
            createdAt = 1L,
            updatedAt = now,
            pages = listOf(PageManifestEntry("p1", 0, 100f, 100f, "BLANK", "#FFFFFF", updatedAt = now, pageHash = "h"))
        )
        val orphans = computeOrphanBlobsToDelete(m, listOf(recentBlob, oldBlob), emptyList(), emptyList(), nowMs = now)
        assertEquals(listOf("old"), orphans.map { it.id })

        val recentPurges = (1..50).map { i ->
            RemoteDriveItem(
                "d-$i", "document.doc-$i.PURGE.json", "application/json", null,
                modifiedTimeMs = now - 1_000L, trashed = false, noteItId = "doc-$i", itemKind = "document_purge"
            )
        }
        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = SyncHistoryArchivePayload.EMPTY,
            appDataItems = recentPurges,
            nowMs = now,
            minLooseDeleteAgeMs = SyncHistoryArchive.DEFAULT_LOOSE_DELETE_GRACE_MS
        )
        assertTrue(plan.shouldUploadArchive)
        assertEquals(50, plan.mergedArchive!!.purgedDocumentIds.size)
        assertTrue("Recent loose purges must not be deleted immediately", plan.looseItemsToDelete.isEmpty())
    }

    @Test
    fun folderTreeSanitizerBreaksCyclesRescuesOrphansAndSortsDeepTrees() {
        data class Node(val id: String, val parentId: String?)

        val nodes = listOf(
            Node("a", "b"),
            Node("b", "c"),
            Node("c", "a"),
            Node("orphan", "missing-parent"),
            Node("self", "self"),
            Node("d0", null),
            Node("d1", "d0"),
            Node("d2", "d1"),
            Node("d3", "d2")
        )
        val safe = FolderTreeSanitizer.sanitizeFolderParents(nodes, { it.id }, { it.parentId })
        assertNull(safe["a"]) // smallest ID breaks cycle a->b->c->a
        assertEquals("c", safe["b"])
        assertEquals("a", safe["c"])
        assertNull(safe["orphan"])
        assertNull(safe["self"])

        val ordered = FolderTreeSanitizer.topologicalParentFirst(
            listOf(Node("d3", "d2"), Node("d1", "d0"), Node("d2", "d1"), Node("d0", null)),
            idOf = { it.id },
            parentIdOf = { it.parentId },
            tieBreaker = compareBy { it.id }
        )
        assertEquals(listOf("d0", "d1", "d2", "d3"), ordered.map { it.id })
    }
}

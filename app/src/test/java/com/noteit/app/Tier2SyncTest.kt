package com.noteit.app.sync

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class Tier2SyncTest {

    private fun stroke(id: String) = InkStroke(
        id = id,
        toolType = ToolType.BALLPOINT,
        colorArgb = 0xFF1E293B,
        strokeWidth = 3f,
        points = listOf(StrokePoint(1f, 1f, 0.5f, 1L), StrokePoint(10f, 10f, 0.5f, 2L))
    )

    private fun pageEntry(
        id: String,
        index: Int,
        notebookId: String = "nb1",
        template: String = "RULED",
        paperColorHex: String = "#FFFFFF",
        pdfFileName: String? = null,
        pdfPageIndex: Int? = null,
        bookmarkLabel: String? = null,
        bookmarkColorHex: String? = null,
        content: PageContent = PageContent(),
        updatedAt: Long = 10L
    ): PageManifestEntry {
        val bundle = PageExportBundle(
            id = id,
            pageIndex = index,
            widthPt = 400f,
            heightPt = 600f,
            template = template,
            paperColorHex = paperColorHex,
            pdfPageIndex = pdfPageIndex,
            pdfFileName = pdfFileName,
            content = content,
            updatedAt = 0L,
            bookmarkLabel = bookmarkLabel,
            bookmarkColorHex = bookmarkColorHex
        )
        val hash = NotebookFingerprint.pageHash(bundle)
        val contentHash = NotebookFingerprint.pageContentHash(bundle)
        return PageManifestEntry(
            id = id,
            pageIndex = index,
            widthPt = 400f,
            heightPt = 600f,
            template = template,
            paperColorHex = paperColorHex,
            pdfPageIndex = pdfPageIndex,
            pdfFileName = pdfFileName,
            bookmarkLabel = bookmarkLabel,
            bookmarkColorHex = bookmarkColorHex,
            updatedAt = updatedAt,
            pageHash = hash,
            pageBlobName = if (content.isEmpty) null else NotebookFingerprint.pageBlobName(notebookId, id, hash),
            contentHash = contentHash
        )
    }

    private fun manifest(
        id: String = "nb1",
        title: String = "Notes",
        folderId: String? = null,
        coverColorHex: String = "#4F46E5",
        coverStyle: String = "MINIMAL",
        defaultTemplate: String = "RULED",
        defaultPaperColorHex: String = "#FFFFFF",
        isFavorite: Boolean = false,
        pdfFileName: String? = null,
        isDatabaseNotebook: Boolean = false,
        updatedAt: Long = 10L,
        pages: List<PageManifestEntry>,
        images: List<String> = emptyList()
    ) = NotebookManifestV2(
        schemaVersion = 2,
        id = id,
        title = title,
        folderId = folderId,
        coverColorHex = coverColorHex,
        coverStyle = coverStyle,
        defaultTemplate = defaultTemplate,
        defaultPaperColorHex = defaultPaperColorHex,
        isFavorite = isFavorite,
        hasPdfBackground = pdfFileName != null || pages.any { it.pdfFileName != null },
        pdfFileName = pdfFileName,
        createdAt = 1L,
        updatedAt = updatedAt,
        isDatabaseNotebook = isDatabaseNotebook,
        pages = pages,
        images = images
    )

    @Test
    fun legacyFingerprintWithoutTier2FieldsMatchesInResolveCompare() {
        val m = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1)))
        val fullFp = NotebookFingerprint.of(m)
        val legacyBase = NotebookFingerprint(metadata = fullFp.metadata, pages = fullFp.pages)
        val editedLocal = manifest(title = "Edited", pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1)))
        val editedFp = NotebookFingerprint.of(editedLocal)

        // Legacy Room JSON deserializes cleanly with null optional fields
        val legacyJson = """{"metadata":"${fullFp.metadata}","pages":${PageContentSerializer.json.encodeToString(fullFp.pages)}}"""
        val decodedLegacy = PageContentSerializer.json.decodeFromString<NotebookFingerprint>(legacyJson)
        assertNull(decodedLegacy.metadataFields)
        assertNull(decodedLegacy.pageOrder)
        assertNull(decodedLegacy.pageContentHashes)

        assertEquals(CompareResolution.ACKNOWLEDGE_EQUAL, resolveCompare(fullFp, decodedLegacy, legacyBase, emptySet()))
        assertEquals(CompareResolution.UPLOAD_LOCAL, resolveCompare(editedFp, fullFp, decodedLegacy, emptySet()))
        assertEquals(CompareResolution.APPLY_REMOTE, resolveCompare(fullFp, editedFp, decodedLegacy, emptySet()))
    }

    @Test
    fun perFieldMetadataMergeHandlesIndependentEditsAndPdfFlagFlip() {
        val baseManifest = manifest(
            title = "Original",
            folderId = null,
            coverColorHex = "#111111",
            isFavorite = false,
            pages = listOf(pageEntry("p0", 0))
        )
        val base = NotebookFingerprint.of(baseManifest)

        val local = manifest(
            title = "Renamed",
            folderId = null,
            coverColorHex = "#222222",
            isFavorite = false,
            pages = listOf(
                pageEntry("p0", 0),
                pageEntry("pdf1", 1, pdfFileName = "nb1_pdf_extra.pdf", pdfPageIndex = 0)
            )
        )
        val remote = manifest(
            title = "Original",
            folderId = "folder-work",
            coverColorHex = "#111111",
            isFavorite = true,
            pages = listOf(pageEntry("p0", 0))
        )

        val plan = mergeManifestsDetailed(base, local, remote)!!
        assertEquals(0, plan.conflictPageCount)
        assertEquals("Renamed", plan.manifest.title)
        assertEquals("folder-work", plan.manifest.folderId)
        assertEquals("#222222", plan.manifest.coverColorHex)
        assertTrue(plan.manifest.isFavorite)
        assertTrue(plan.manifest.hasPdfBackground)
        assertEquals(listOf("p0", "pdf1"), plan.manifest.pages.map { it.id })

        // Competing edits to the same metadata field fail closed
        assertNull(mergeManifestsDetailed(base, local.copy(title = "A"), remote.copy(title = "B")))
        assertNull(mergeManifestsDetailed(base, local.copy(pdfFileName = "a.pdf"), remote.copy(pdfFileName = "b.pdf")))
    }

    @Test
    fun structuralMergeHandlesConcurrentPageAddsPdfInsertsAndShiftedEdits() {
        val basePages = listOf(pageEntry("p0", 0), pageEntry("p1", 1))
        val base = NotebookFingerprint.of(manifest(pages = basePages))

        // Local inserts a blank page before p0 and edits p1
        val localPages = listOf(
            pageEntry("new-local", 0, template = "GRID"),
            pageEntry("p0", 1),
            pageEntry("p1", 2, content = PageContent(strokes = listOf(stroke("s-local"))))
        )
        // Remote inserts a PDF page after p0 and edits p0
        val remotePages = listOf(
            pageEntry("p0", 0, content = PageContent(strokes = listOf(stroke("s-remote")))),
            pageEntry("new-pdf", 1, pdfFileName = "nb1_pdf_1.pdf", pdfPageIndex = 0),
            pageEntry("p1", 2)
        )

        val plan = mergeManifestsDetailed(
            base = base,
            local = manifest(pages = localPages),
            remote = manifest(pages = remotePages)
        )!!
        assertEquals(0, plan.conflictPageCount)
        assertEquals(listOf("new-local", "p0", "new-pdf", "p1"), plan.manifest.pages.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), plan.manifest.pages.map { it.pageIndex })
        assertTrue(plan.manifest.hasPdfBackground)
        assertEquals(MergedPageOrigin.REMOTE, plan.pages.first { it.entry.id == "p0" }.origin)
        assertEquals(MergedPageOrigin.LOCAL, plan.pages.first { it.entry.id == "p1" }.origin)
    }

    @Test
    fun structuralMergeHandlesUntouchedDeleteAndSingleSideReorderAndFailsOnCompetingReorders() {
        val basePages = listOf(pageEntry("p0", 0), pageEntry("p1", 1), pageEntry("p2", 2))
        val base = NotebookFingerprint.of(manifest(pages = basePages))

        // Delete untouched p1 on local, edit p2 on remote
        val deleteMerge = mergeManifestsDetailed(
            base = base,
            local = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p2", 1))),
            remote = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1), pageEntry("p2", 2, template = "DOT_GRID")))
        )!!
        assertEquals(0, deleteMerge.conflictPageCount)
        assertEquals(listOf("p0", "p2"), deleteMerge.manifest.pages.map { it.id })
        assertEquals("DOT_GRID", deleteMerge.manifest.pages.last().template)

        // Single-side reorder + edit on other side merges cleanly
        val reorderMerge = mergeManifestsDetailed(
            base = base,
            local = manifest(pages = listOf(pageEntry("p2", 0), pageEntry("p0", 1), pageEntry("p1", 2))),
            remote = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1, template = "GRID"), pageEntry("p2", 2)))
        )!!
        assertEquals(0, reorderMerge.conflictPageCount)
        assertEquals(listOf("p2", "p0", "p1"), reorderMerge.manifest.pages.map { it.id })
        assertEquals("GRID", reorderMerge.manifest.pages.first { it.id == "p1" }.template)

        // Competing reorders fail closed
        assertNull(
            mergeManifestsDetailed(
                base = base,
                local = manifest(pages = listOf(pageEntry("p2", 0), pageEntry("p1", 1), pageEntry("p0", 2))),
                remote = manifest(pages = listOf(pageEntry("p1", 0), pageEntry("p2", 1), pageEntry("p0", 2)))
            )
        )

        // Deleting all pages across both devices fails closed
        val twoPageBase = NotebookFingerprint.of(manifest(pages = listOf(pageEntry("a", 0), pageEntry("b", 1))))
        assertNull(
            mergeManifestsDetailed(
                base = twoPageBase,
                local = manifest(pages = listOf(pageEntry("a", 0))),
                remote = manifest(pages = listOf(pageEntry("b", 0)))
            )
        )
    }

    @Test
    fun samePageConflictCreatesSiblingCopySharingPdfAndMergesOtherPages() {
        val basePages = listOf(
            pageEntry("p0", 0, pdfFileName = "nb1.pdf", pdfPageIndex = 0),
            pageEntry("p1", 1, pdfFileName = "nb1.pdf", pdfPageIndex = 1)
        )
        val base = NotebookFingerprint.of(manifest(pdfFileName = "nb1.pdf", pages = basePages))

        val local = manifest(
            pdfFileName = "nb1.pdf",
            pages = listOf(
                pageEntry("p0", 0, pdfFileName = "nb1.pdf", pdfPageIndex = 0, bookmarkLabel = "Ch 1", content = PageContent(strokes = listOf(stroke("local-0")))),
                pageEntry("p1", 1, pdfFileName = "nb1.pdf", pdfPageIndex = 1, content = PageContent(strokes = listOf(stroke("local-1"))))
            )
        )
        val remote = manifest(
            pdfFileName = "nb1.pdf",
            pages = listOf(
                pageEntry("p0", 0, pdfFileName = "nb1.pdf", pdfPageIndex = 0, content = PageContent(strokes = listOf(stroke("remote-0")))),
                pageEntry("p1", 1, pdfFileName = "nb1.pdf", pdfPageIndex = 1)
            )
        )

        val ids = ArrayDeque(listOf("p0-conflict"))
        val plan = mergeManifestsDetailed(base, local, remote, idGenerator = { ids.removeFirst() })!!
        assertEquals(1, plan.conflictPageCount)
        assertEquals(listOf("p0", "p0-conflict", "p1"), plan.manifest.pages.map { it.id })
        assertEquals(listOf(0, 1, 2), plan.manifest.pages.map { it.pageIndex })

        val keptRemote = plan.pages[0]
        val siblingCopy = plan.pages[1]
        val mergedP1 = plan.pages[2]

        assertFalse(keptRemote.isConflictCopy)
        assertEquals(MergedPageOrigin.REMOTE, keptRemote.origin)

        assertTrue(siblingCopy.isConflictCopy)
        assertEquals(MergedPageOrigin.LOCAL, siblingCopy.origin)
        assertEquals("p0", siblingCopy.sourceEntry.id)
        assertEquals("Ch 1 (Conflict)", siblingCopy.entry.bookmarkLabel)
        assertEquals(CONFLICT_BOOKMARK_COLOR_HEX, siblingCopy.entry.bookmarkColorHex)
        assertEquals("nb1.pdf", siblingCopy.entry.pdfFileName)
        assertEquals(0, siblingCopy.entry.pdfPageIndex)

        assertFalse(mergedP1.isConflictCopy)
        assertEquals(MergedPageOrigin.LOCAL, mergedP1.origin)

        // Strict mergeManifests returns null whenever any page conflict copy is emitted
        assertNull(mergeManifests(base, local, remote))
    }

    @Test
    fun deleteVsEditConflictPreservesEditedPageWithConflictBookmarkInBothDirections() {
        val basePages = listOf(pageEntry("p0", 0), pageEntry("p1", 1))
        val base = NotebookFingerprint.of(manifest(pages = basePages))

        // Remote deleted p1, local edited p1
        val localWinsPlan = mergeManifestsDetailed(
            base = base,
            local = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1, content = PageContent(strokes = listOf(stroke("l1")))))),
            remote = manifest(pages = listOf(pageEntry("p0", 0)))
        )!!
        assertEquals(1, localWinsPlan.conflictPageCount)
        assertEquals(listOf("p0", "p1"), localWinsPlan.manifest.pages.map { it.id })
        assertTrue(localWinsPlan.pages[1].isConflictCopy)
        assertEquals("Conflict copy", localWinsPlan.pages[1].entry.bookmarkLabel)
        assertEquals(CONFLICT_BOOKMARK_COLOR_HEX, localWinsPlan.pages[1].entry.bookmarkColorHex)
        assertEquals(MergedPageOrigin.LOCAL, localWinsPlan.pages[1].origin)

        // Local deleted p1, remote edited p1
        val remoteWinsPlan = mergeManifestsDetailed(
            base = base,
            local = manifest(pages = listOf(pageEntry("p0", 0))),
            remote = manifest(pages = listOf(pageEntry("p0", 0), pageEntry("p1", 1, content = PageContent(strokes = listOf(stroke("r1"))))))
        )!!
        assertEquals(1, remoteWinsPlan.conflictPageCount)
        assertEquals(listOf("p0", "p1"), remoteWinsPlan.manifest.pages.map { it.id })
        assertTrue(remoteWinsPlan.pages[1].isConflictCopy)
        assertEquals("Conflict copy", remoteWinsPlan.pages[1].entry.bookmarkLabel)
        assertEquals(MergedPageOrigin.REMOTE, remoteWinsPlan.pages[1].origin)
    }

    private fun mockUploadClient(handler: (Request) -> Response): GoogleDriveApiClient {
        val interceptor = Interceptor { chain -> handler(chain.request()) }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return GoogleDriveApiClient(
            httpClient = okHttp,
            baseUrl = "https://drive.test/v3",
            uploadUrl = "https://drive.test/upload/v3"
        )
    }

    private fun response(
        request: Request,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Status")
            .body(body.toResponseBody("application/json".toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun readRequestBodyBytes(request: Request): ByteArray {
        val body = request.body ?: return ByteArray(0)
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer.readByteArray()
    }

    @Test
    fun resumableUploadPersistsSessionAndResumesOnlyRemainingBytes() {
        val tempDir = Files.createTempDirectory("noteit_up_resume").toFile()
        try {
            val chunkSize = GoogleDriveApiClient.RESUMABLE_CHUNK_SIZE
            val payload = ByteArray(chunkSize + 1024) { i -> ((i * 17 + 3) and 0xFF).toByte() }
            val pdfFile = File(tempDir, "book.pdf").apply { writeBytes(payload) }
            val sessionFile = File(tempDir, "book.upload.meta")
            val uploadedBuf = ByteArray(payload.size)
            val seenContentRanges = mutableListOf<String?>()
            var initCount = 0
            val sessionUrl = "https://drive.test/upload/session/abc"

            val client = mockUploadClient { req ->
                val cr = req.header("Content-Range")
                seenContentRanges.add(cr)
                when {
                    req.method == "POST" -> {
                        initCount++
                        response(req, 200, "", mapOf("Location" to sessionUrl))
                    }
                    req.method == "PUT" && cr == "bytes */${payload.size}" -> {
                        response(req, 308, "", mapOf("Range" to "bytes=0-${chunkSize - 1}"))
                    }
                    req.method == "PUT" && cr != null -> {
                        val range = cr.removePrefix("bytes ").substringBefore("/")
                        val start = range.substringBefore("-").toInt()
                        val end = range.substringAfter("-").toInt()
                        val bytes = readRequestBodyBytes(req)
                        assertEquals(end - start + 1, bytes.size)
                        System.arraycopy(bytes, 0, uploadedBuf, start, bytes.size)
                        if (end + 1 < payload.size) {
                            response(req, 308, "", mapOf("Range" to "bytes=0-$end"))
                        } else {
                            response(req, 200, """{"id":"drive-pdf-1","name":"nb1.source.pdf","mimeType":"application/pdf","version":"1"}""")
                        }
                    }
                    else -> response(req, 500, "unexpected")
                }
            }

            val checks = AtomicInteger(0)
            val paused = runCatching {
                runBlocking {
                    client.uploadFileResumable(
                        token = "t",
                        existingFileId = null,
                        name = "nb1.source.pdf",
                        parentId = "appDataFolder",
                        mimeType = "application/pdf",
                        file = pdfFile,
                        appProperties = mapOf("noteit_id" to "nb1"),
                        canContinue = { checks.incrementAndGet() <= 1 },
                        sessionFile = sessionFile
                    )
                }
            }
            assertTrue("First attempt should pause after chunk 1", paused.isFailure)
            assertTrue("Session metadata file must survive pause", sessionFile.isFile)
            assertEquals(1, initCount)

            val progressUpdates = mutableListOf<Long>()
            val completed = runBlocking {
                client.uploadFileResumable(
                    token = "t",
                    existingFileId = null,
                    name = "nb1.source.pdf",
                    parentId = "appDataFolder",
                    mimeType = "application/pdf",
                    file = pdfFile,
                    appProperties = mapOf("noteit_id" to "nb1"),
                    sessionFile = sessionFile,
                    onProgressBytes = { progressUpdates.add(it) }
                )
            }
            assertEquals("drive-pdf-1", completed.id)
            assertEquals(1, initCount)
            assertArrayEquals(payload, uploadedBuf)
            assertFalse("Session metadata file must be removed on completion", sessionFile.exists())
            assertEquals(
                listOf(
                    null,
                    "bytes 0-${chunkSize - 1}/${payload.size}",
                    "bytes */${payload.size}",
                    "bytes $chunkSize-${payload.size - 1}/${payload.size}"
                ),
                seenContentRanges
            )
            assertTrue(progressUpdates.contains(chunkSize.toLong()))
            assertEquals(payload.size.toLong(), progressUpdates.last())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resumableUploadProbeHandlesAlreadyCompletedExpiredFileChangedAndTransientErrors() {
        val tempDir = Files.createTempDirectory("noteit_up_cases").toFile()
        try {
            val payload = ByteArray(2048) { 42 }
            val pdfFile = File(tempDir, "doc.pdf").apply { writeBytes(payload) }
            val sessionFile = File(tempDir, "doc.upload.meta")
            val validSession = ResumableUploadSession(
                sessionUri = "https://drive.test/upload/session/xyz",
                fileLength = payload.size.toLong(),
                lastModifiedMs = pdfFile.lastModified(),
                name = "nb1.source.pdf",
                existingFileId = null,
                parentId = "appDataFolder"
            )

            // 1. Probe returns 200 OK -> completes immediately without re-uploading
            sessionFile.writeText(PageContentSerializer.json.encodeToString(validSession))
            var putCalls = 0
            var postCalls = 0
            val alreadyDoneClient = mockUploadClient { req ->
                if (req.method == "POST") postCalls++
                if (req.method == "PUT") putCalls++
                response(req, 200, """{"id":"done-1","name":"nb1.source.pdf","mimeType":"application/pdf","version":"2"}""")
            }
            val doneItem = runBlocking {
                alreadyDoneClient.uploadFileResumable(
                    token = "t", existingFileId = null, name = "nb1.source.pdf", parentId = "appDataFolder",
                    mimeType = "application/pdf", file = pdfFile, appProperties = emptyMap(), sessionFile = sessionFile
                )
            }
            assertEquals("done-1", doneItem.id)
            assertEquals(0, postCalls)
            assertEquals(1, putCalls)
            assertFalse(sessionFile.exists())

            // 2. Probe returns 404/410 -> clears stale session and starts a fresh session
            sessionFile.writeText(PageContentSerializer.json.encodeToString(validSession))
            var expiredPostCalls = 0
            val expiredClient = mockUploadClient { req ->
                when {
                    req.url.encodedPath.endsWith("/session/xyz") -> response(req, 410, "expired")
                    req.method == "POST" -> {
                        expiredPostCalls++
                        response(req, 200, "", mapOf("Location" to "https://drive.test/upload/session/fresh"))
                    }
                    else -> response(req, 200, """{"id":"fresh-1","name":"nb1.source.pdf","mimeType":"application/pdf","version":"1"}""")
                }
            }
            val freshItem = runBlocking {
                expiredClient.uploadFileResumable(
                    token = "t", existingFileId = null, name = "nb1.source.pdf", parentId = "appDataFolder",
                    mimeType = "application/pdf", file = pdfFile, appProperties = emptyMap(), sessionFile = sessionFile
                )
            }
            assertEquals("fresh-1", freshItem.id)
            assertEquals(1, expiredPostCalls)
            assertFalse(sessionFile.exists())

            // 3. File resized after pause -> invalidates session and starts fresh without probing old session
            sessionFile.writeText(PageContentSerializer.json.encodeToString(validSession.copy(fileLength = 999L)))
            var probedOld = false
            val resizedClient = mockUploadClient { req ->
                if (req.url.encodedPath.endsWith("/session/xyz")) probedOld = true
                if (req.method == "POST") {
                    response(req, 200, "", mapOf("Location" to "https://drive.test/upload/session/new"))
                } else {
                    response(req, 200, """{"id":"new-1","name":"nb1.source.pdf","mimeType":"application/pdf","version":"1"}""")
                }
            }
            val newItem = runBlocking {
                resizedClient.uploadFileResumable(
                    token = "t", existingFileId = null, name = "nb1.source.pdf", parentId = "appDataFolder",
                    mimeType = "application/pdf", file = pdfFile, appProperties = emptyMap(), sessionFile = sessionFile
                )
            }
            assertFalse(probedOld)
            assertEquals("new-1", newItem.id)
            assertFalse(sessionFile.exists())

            // 4. Transient 503 on chunk upload preserves sessionFile for retry
            sessionFile.writeText(PageContentSerializer.json.encodeToString(validSession))
            val transientClient = mockUploadClient { req ->
                if (req.header("Content-Range") == "bytes */${payload.size}") {
                    response(req, 308)
                } else {
                    response(req, 503, "unavailable")
                }
            }
            val err = runCatching {
                runBlocking {
                    transientClient.uploadFileResumable(
                        token = "t", existingFileId = null, name = "nb1.source.pdf", parentId = "appDataFolder",
                        mimeType = "application/pdf", file = pdfFile, appProperties = emptyMap(), sessionFile = sessionFile
                    )
                }
            }.exceptionOrNull()
            assertTrue(err is DriveApiException && err.code == 503)
            assertNotNull("Session file must survive 503", sessionFile.takeIf { it.isFile })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun uploadAppDataFileFromFileUsesMultipartForSmallBlobsAndResumableWhenGuardedOrLarge() {
        val tempDir = Files.createTempDirectory("noteit_mp_test").toFile()
        try {
            val smallFile = File(tempDir, "page.nbin.gz").apply { writeBytes(ByteArray(128) { it.toByte() }) }
            val sessionFile = File(tempDir, "page.upload.meta")

            // 1. Small file without expectedRevision/sessionFile/onProgressBytes -> 1 multipart POST + md5Checksum parsed
            val multipartCalls = mutableListOf<String>()
            val multipartClient = mockUploadClient { req ->
                multipartCalls.add("${req.method} ${req.url.encodedPath}?${req.url.encodedQuery}")
                response(
                    req,
                    200,
                    """{"id":"mp-1","name":"page.nbin.gz","mimeType":"application/gzip","version":"4","md5Checksum":"deadbeef"}"""
                )
            }
            val mpItem = runBlocking {
                multipartClient.uploadAppDataFileFromFile(
                    token = "t",
                    existingFileId = null,
                    name = "page.nbin.gz",
                    mimeType = "application/gzip",
                    file = smallFile,
                    appProperties = mapOf("noteit_id" to "nb1")
                )
            }
            assertEquals(1, multipartCalls.size)
            assertTrue(multipartCalls[0].startsWith("POST "))
            assertTrue(multipartCalls[0].contains("uploadType=multipart"))
            assertTrue(multipartCalls[0].contains("md5Checksum"))
            assertEquals("deadbeef", mpItem.md5Checksum)
            assertEquals("mp-1:md5-deadbeef", mpItem.revision)

            // 2. Small file WITH expectedRevision -> GET revision check + resumable upload
            val guardedCalls = mutableListOf<String>()
            val guardedClient = mockUploadClient { req ->
                guardedCalls.add("${req.method} ${req.url.encodedPath}?${req.url.encodedQuery.orEmpty()}")
                when {
                    req.method == "GET" ->
                        response(req, 200, """{"id":"m-1","name":"nb1.manifest.gz","mimeType":"application/gzip","version":"8","md5Checksum":"orig"}""")
                    req.method == "PATCH" ->
                        response(req, 200, "", mapOf("Location" to "https://drive.test/upload/session/guarded"))
                    req.method == "PUT" ->
                        response(req, 200, """{"id":"m-1","name":"nb1.manifest.gz","mimeType":"application/gzip","version":"9","md5Checksum":"next"}""")
                    else -> response(req, 500, "unexpected")
                }
            }
            val guardedItem = runBlocking {
                guardedClient.uploadAppDataFileFromFile(
                    token = "t",
                    existingFileId = "m-1",
                    name = "nb1.manifest.gz",
                    mimeType = "application/gzip",
                    file = smallFile,
                    appProperties = mapOf("noteit_id" to "nb1"),
                    expectedRevision = "m-1:md5-orig"
                )
            }
            assertEquals("next", guardedItem.md5Checksum)
            assertTrue(guardedCalls.any { it.startsWith("GET ") })
            assertTrue(guardedCalls.any { it.contains("uploadType=resumable") })

            // 3. Small file WITH sessionFile -> resumable upload
            val sessionCalls = mutableListOf<String>()
            val sessionClient = mockUploadClient { req ->
                sessionCalls.add("${req.method} ${req.url.encodedPath}?${req.url.encodedQuery.orEmpty()}")
                when (req.method) {
                    "POST" -> response(req, 200, "", mapOf("Location" to "https://drive.test/upload/session/sess"))
                    "PUT" -> response(req, 200, """{"id":"s-1","name":"page.nbin.gz","mimeType":"application/gzip","version":"1"}""")
                    else -> response(req, 500, "unexpected")
                }
            }
            val sessItem = runBlocking {
                sessionClient.uploadAppDataFileFromFile(
                    token = "t",
                    existingFileId = null,
                    name = "page.nbin.gz",
                    mimeType = "application/gzip",
                    file = smallFile,
                    appProperties = mapOf("noteit_id" to "nb1"),
                    sessionFile = sessionFile
                )
            }
            assertEquals("s-1", sessItem.id)
            assertTrue(sessionCalls.any { it.contains("uploadType=resumable") })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun collectOrphanedPageFilesDeletesUnreferencedOlderFilesAndKeepsLiveAndFreshFiles() {
        val tempDir = Files.createTempDirectory("noteit_orphan_pages").toFile()
        val pagesDirField = PageContentStorage::class.java.getDeclaredField("pagesDir").apply { isAccessible = true }
        val previousDir = pagesDirField.get(PageContentStorage)
        try {
            PageContentStorage.init(tempDir)
            val pagesDir = File(tempDir, "pages")
            val oldMs = System.currentTimeMillis() - 20L * 60L * 1000L

            val liveFile = File(pagesDir, "sync-live.nbin.gz").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(oldMs)
            }
            val oldOrphanFile = File(pagesDir, "sync-orphan.nbin.gz").apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(oldMs)
            }
            val freshOrphanFile = File(pagesDir, "sync-fresh.nbin.gz").apply {
                writeBytes(byteArrayOf(7, 8, 9))
            }

            assertEquals(liveFile, PageContentStorage.resolveExternalFile("@file:sync-live.nbin.gz?v=42"))
            assertTrue(PageContentStorage.externalFileExists("@file:sync-live.nbin.gz?v=42"))
            assertFalse(PageContentStorage.externalFileExists("@file:sync-missing.nbin.gz"))

            val deleted = runBlocking {
                PageContentStorage.collectOrphanedPageFiles(
                    liveRefs = { listOf("@file:sync-live.nbin.gz?v=42") },
                    maxAgeMs = 15L * 60L * 1000L
                )
            }

            assertEquals(1, deleted)
            assertTrue("Live referenced file must stay", liveFile.exists())
            assertFalse("Old unreferenced file must be deleted", oldOrphanFile.exists())
            assertTrue("Fresh unreferenced file must stay", freshOrphanFile.exists())
        } finally {
            pagesDirField.set(PageContentStorage, previousDir)
            tempDir.deleteRecursively()
        }
    }
}

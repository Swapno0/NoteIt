package com.noteit.app

import com.noteit.app.sync.DriveApiException
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.RestoreStagingCache
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.source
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
import java.util.concurrent.atomic.AtomicInteger

class ResumableRestoreTest {

    @Test
    fun parseContentRangeAndUnsatisfiableHeaderValidateInputs() {
        val spec = GoogleDriveApiClient.parseContentRange("bytes 100-999/1000")
        assertEquals(GoogleDriveApiClient.ContentRangeSpec(100L, 999L, 1000L), spec)
        assertEquals(
            GoogleDriveApiClient.ContentRangeSpec(0L, 49L, null),
            GoogleDriveApiClient.parseContentRange("bytes 0-49/*")
        )
        assertNull(GoogleDriveApiClient.parseContentRange(null))
        assertNull(GoogleDriveApiClient.parseContentRange("items 0-10/20"))
        assertNull(GoogleDriveApiClient.parseContentRange("bytes 10-5/20"))
        assertNull(GoogleDriveApiClient.parseContentRange("bytes 0-20/20"))
        assertNull(GoogleDriveApiClient.parseContentRange("bytes */100"))

        assertEquals(1234L, GoogleDriveApiClient.parseUnsatisfiableRangeTotal("bytes */1234"))
        assertEquals(0L, GoogleDriveApiClient.parseUnsatisfiableRangeTotal("bytes */0"))
        assertNull(GoogleDriveApiClient.parseUnsatisfiableRangeTotal("bytes */*"))
        assertNull(GoogleDriveApiClient.parseUnsatisfiableRangeTotal("bytes 0-10/20"))
    }

    private fun mockClient(handler: (Request) -> Response): GoogleDriveApiClient {
        val interceptor = Interceptor { chain -> handler(chain.request()) }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return GoogleDriveApiClient(httpClient = okHttp, baseUrl = "https://drive.test")
    }

    private fun response(
        request: Request,
        code: Int,
        body: ResponseBody = ByteArray(0).toResponseBody("application/octet-stream".toMediaType()),
        headers: Map<String, String> = emptyMap()
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun makePayload(size: Int): ByteArray = ByteArray(size) { i -> ((i * 31 + 17) and 0xFF).toByte() }

    @Test
    fun downloadResumesFromPartialAfterPauseAndAssemblesExactBytes() {
        val tempDir = Files.createTempDirectory("noteit_resume_ok").toFile()
        try {
            val payload = makePayload(256 * 1024)
            val seenRanges = mutableListOf<String?>()
            val client = mockClient { req ->
                val range = req.header("Range")
                seenRanges.add(range)
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                    val slice = payload.copyOfRange(start, payload.size)
                    response(
                        request = req,
                        code = 206,
                        body = slice.toResponseBody("application/pdf".toMediaType()),
                        headers = mapOf("Content-Range" to "bytes $start-${payload.size - 1}/${payload.size}")
                    )
                } else {
                    response(
                        request = req,
                        code = 200,
                        body = payload.toResponseBody("application/pdf".toMediaType())
                    )
                }
            }

            val dest = File(tempDir, "doc.pdf")
            val part = File(tempDir, "doc.pdf.part")
            val meta = File(tempDir, "doc.pdf.part.meta")

            val calls = AtomicInteger(0)
            val first = runCatching {
                runBlocking {
                    client.downloadFileToFile(
                        token = "t",
                        fileId = "pdf1",
                        destFile = dest,
                        canContinue = { calls.incrementAndGet() <= 2 },
                        resume = true,
                        remoteVersion = "pdf1:v1"
                    )
                }
            }
            assertTrue("First attempt should pause", first.isFailure)
            assertFalse(dest.exists())
            assertTrue("Partial file must survive pause", part.isFile && part.length() in 1 until payload.size.toLong())
            assertTrue("Meta sidecar must survive pause", meta.isFile)
            val offset = part.length()

            val ok = runBlocking {
                client.downloadFileToFile(
                    token = "t",
                    fileId = "pdf1",
                    destFile = dest,
                    resume = true,
                    remoteVersion = "pdf1:v1"
                )
            }
            assertTrue(ok)
            assertArrayEquals(payload, dest.readBytes())
            assertFalse(part.exists())
            assertFalse(meta.exists())
            assertEquals(listOf(null, "bytes=$offset-"), seenRanges)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadResetsPartialWhenRemoteVersionChanges() {
        val tempDir = Files.createTempDirectory("noteit_resume_ver").toFile()
        try {
            val payload = makePayload(4096)
            val seenRanges = mutableListOf<String?>()
            val client = mockClient { req ->
                seenRanges.add(req.header("Range"))
                response(req, 200, payload.toResponseBody("application/pdf".toMediaType()))
            }

            val dest = File(tempDir, "doc.pdf")
            File(tempDir, "doc.pdf.part").writeBytes(ByteArray(1024) { 1 })
            File(tempDir, "doc.pdf.part.meta").writeText("pdf1|pdf1:v1")

            val ok = runBlocking {
                client.downloadFileToFile(
                    token = "t",
                    fileId = "pdf1",
                    destFile = dest,
                    resume = true,
                    remoteVersion = "pdf1:v2"
                )
            }
            assertTrue(ok)
            assertEquals(listOf<String?>(null), seenRanges)
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun download416ExactLengthPromotesCompletePartialFile() {
        val tempDir = Files.createTempDirectory("noteit_resume_416_ok").toFile()
        try {
            val payload = makePayload(2048)
            val client = mockClient { req ->
                response(req, 416, headers = mapOf("Content-Range" to "bytes */${payload.size}"))
            }

            val dest = File(tempDir, "doc.pdf")
            val part = File(tempDir, "doc.pdf.part").apply { writeBytes(payload) }
            val meta = File(tempDir, "doc.pdf.part.meta").apply { writeText("pdf1|pdf1:v1") }

            val ok = runBlocking {
                client.downloadFileToFile(
                    token = "t",
                    fileId = "pdf1",
                    destFile = dest,
                    resume = true,
                    remoteVersion = "pdf1:v1"
                )
            }
            assertTrue(ok)
            assertArrayEquals(payload, dest.readBytes())
            assertFalse(part.exists())
            assertFalse(meta.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun download416MismatchResetsAndRetriesFull200() {
        val tempDir = Files.createTempDirectory("noteit_resume_416_retry").toFile()
        try {
            val payload = makePayload(1024)
            val seenRanges = mutableListOf<String?>()
            val client = mockClient { req ->
                val range = req.header("Range")
                seenRanges.add(range)
                if (range != null) {
                    response(req, 416, headers = mapOf("Content-Range" to "bytes */${payload.size}"))
                } else {
                    response(req, 200, payload.toResponseBody("application/pdf".toMediaType()))
                }
            }

            val dest = File(tempDir, "doc.pdf")
            File(tempDir, "doc.pdf.part").writeBytes(ByteArray(3000) { 9 })
            File(tempDir, "doc.pdf.part.meta").writeText("pdf1|pdf1:v1")

            val ok = runBlocking {
                client.downloadFileToFile(
                    token = "t",
                    fileId = "pdf1",
                    destFile = dest,
                    resume = true,
                    remoteVersion = "pdf1:v1"
                )
            }
            assertTrue(ok)
            assertArrayEquals(payload, dest.readBytes())
            assertEquals(listOf("bytes=3000-", null), seenRanges)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadServerIgnoringRange200OverwritesInsteadOfAppending() {
        val tempDir = Files.createTempDirectory("noteit_resume_200_override").toFile()
        try {
            val payload = makePayload(1500)
            val client = mockClient { req ->
                response(req, 200, payload.toResponseBody("application/pdf".toMediaType()))
            }

            val dest = File(tempDir, "doc.pdf")
            File(tempDir, "doc.pdf.part").writeBytes(ByteArray(500) { 0x55 })
            File(tempDir, "doc.pdf.part.meta").writeText("pdf1|pdf1:v1")

            val ok = runBlocking {
                client.downloadFileToFile(
                    token = "t",
                    fileId = "pdf1",
                    destFile = dest,
                    resume = true,
                    remoteVersion = "pdf1:v1"
                )
            }
            assertTrue(ok)
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun download401PreservesPartialAnd404DeletesPartial() {
        val tempDir = Files.createTempDirectory("noteit_resume_status").toFile()
        try {
            val statusCode = AtomicInteger(401)
            val client = mockClient { req -> response(req, statusCode.get()) }

            val dest = File(tempDir, "doc.pdf")
            val part = File(tempDir, "doc.pdf.part").apply { writeBytes(ByteArray(512) { 7 }) }
            val meta = File(tempDir, "doc.pdf.part.meta").apply { writeText("pdf1|pdf1:v1") }

            val err401 = runCatching {
                runBlocking {
                    client.downloadFileToFile("t", "pdf1", dest, resume = true, remoteVersion = "pdf1:v1")
                }
            }.exceptionOrNull()
            assertTrue(err401 is DriveApiException && err401.code == 401)
            assertTrue("401 must keep .part", part.exists())
            assertTrue("401 must keep .part.meta", meta.exists())

            statusCode.set(404)
            val err404 = runCatching {
                runBlocking {
                    client.downloadFileToFile("t", "pdf1", dest, resume = true, remoteVersion = "pdf1:v1")
                }
            }.exceptionOrNull()
            assertTrue(err404 is DriveApiException && err404.code == 404)
            assertFalse("404 must delete .part", part.exists())
            assertFalse("404 must delete .part.meta", meta.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadTruncatedStreamThrowsAndPreservesPartial() {
        val tempDir = Files.createTempDirectory("noteit_resume_trunc").toFile()
        try {
            val fullSize = 2048L
            val partialBytes = makePayload(700)
            val truncatedBody = object : ResponseBody() {
                override fun contentType() = "application/pdf".toMediaType()
                override fun contentLength() = fullSize
                override fun source(): BufferedSource = ByteArrayInputStream(partialBytes).source().buffer()
            }
            val client = mockClient { req -> response(req, 200, truncatedBody) }

            val dest = File(tempDir, "doc.pdf")
            val part = File(tempDir, "doc.pdf.part")
            val meta = File(tempDir, "doc.pdf.part.meta")

            val err = runCatching {
                runBlocking {
                    client.downloadFileToFile("t", "pdf1", dest, resume = true, remoteVersion = "pdf1:v1")
                }
            }.exceptionOrNull()
            assertNotNull(err)
            assertTrue("Expected IOException, got $err", err is IOException)
            assertFalse(dest.exists())
            assertTrue(part.isFile && part.length() == partialBytes.size.toLong())
            assertTrue(meta.isFile)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun restoreStagingCachePrunesObsoleteEntriesAndPreservesActivePartials() {
        val filesDir = Files.createTempDirectory("noteit_staging_prune").toFile()
        try {
            val cache = RestoreStagingCache(filesDir)
            val livePage = cache.pageFile("nb1", "page.nb1.p1.aaa.nbin.gz").apply { writeText("ok") }
            val livePagePart = File(cache.pageFile("nb1", "page.nb1.p2.bbb.nbin.gz").path + ".part").apply { writeText("p") }
            val livePageMeta = File(livePagePart.path + ".meta").apply { writeText("m") }
            val stalePage = cache.pageFile("nb1", "page.nb1.p1.old.nbin.gz").apply { writeText("old") }
            val stalePagePart = File(stalePage.path + ".part").apply { writeText("oldp") }

            val liveImg = cache.imageFile("nb1", "keep.png").apply { writeText("img") }
            val liveImgPart = File(cache.imageFile("nb1", "keep2.png").path + ".part").apply { writeText("ip") }
            val staleImg = cache.imageFile("nb1", "drop.png").apply { writeText("drop") }

            cache.pruneNotebook(
                notebookId = "nb1",
                validPageBlobs = setOf("page.nb1.p1.aaa.nbin.gz", "page.nb1.p2.bbb.nbin.gz"),
                validImageNames = setOf("keep.png", "keep2.png")
            )

            assertTrue(livePage.exists())
            assertTrue(livePagePart.exists())
            assertTrue(livePageMeta.exists())
            assertFalse(stalePage.exists())
            assertFalse(stalePagePart.exists())
            assertTrue(liveImg.exists())
            assertTrue(liveImgPart.exists())
            assertFalse(staleImg.exists())
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun restoreStagingCacheClearAndStaleTtlCleanup() {
        val filesDir = Files.createTempDirectory("noteit_staging_ttl").toFile()
        try {
            val cache = RestoreStagingCache(filesDir)
            val now = 10_000_000_000L
            val expiredTime = now - RestoreStagingCache.DEFAULT_MAX_AGE_MS - 1_000L
            val freshTime = now - 60_000L

            val oldFile = cache.pageFile("nb-old", "p.nbin.gz").apply {
                writeText("old")
                setLastModified(expiredTime)
            }
            val freshFile = cache.pageFile("nb-fresh", "p.nbin.gz").apply {
                writeText("fresh")
                setLastModified(freshTime)
            }
            val deleted = cache.pruneStale(nowMs = now)
            assertEquals(1, deleted)
            assertFalse(oldFile.exists())
            assertFalse(cache.notebookDir("nb-old").exists())
            assertTrue(freshFile.exists())

            cache.clearNotebook("nb-fresh")
            assertFalse(cache.notebookDir("nb-fresh").exists())
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun pruneStalePartialDownloadsRemovesOnlyExpiredParts() {
        val pdfDir = Files.createTempDirectory("noteit_pdf_prune").toFile()
        try {
            val now = 10_000_000_000L
            val expired = now - RestoreStagingCache.DEFAULT_MAX_AGE_MS - 5_000L
            val fresh = now - 10_000L

            val completePdf = File(pdfDir, "book.pdf").apply { writeText("pdf"); setLastModified(expired) }
            val oldPart = File(pdfDir, "old.pdf.part").apply { writeText("p"); setLastModified(expired) }
            val oldMeta = File(pdfDir, "old.pdf.part.meta").apply { writeText("m"); setLastModified(expired) }
            val freshPart = File(pdfDir, "fresh.pdf.part").apply { writeText("p"); setLastModified(fresh) }

            val removed = RestoreStagingCache.pruneStalePartialDownloads(pdfDir, nowMs = now)
            assertEquals(2, removed)
            assertTrue("Complete PDFs must never be pruned", completePdf.exists())
            assertFalse(oldPart.exists())
            assertFalse(oldMeta.exists())
            assertTrue(freshPart.exists())
        } finally {
            pdfDir.deleteRecursively()
        }
    }
}

package com.noteit.app

import com.noteit.app.update.ApkVerificationResult
import com.noteit.app.update.AppUpdateManager
import com.noteit.app.update.AppVersionComparator
import com.noteit.app.update.AvailableRelease
import com.noteit.app.update.UpdateCheckState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Phase2UpdateSafetyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun semVerPreReleaseOrderingAndMalformedInputs() {
        assertFalse(AppVersionComparator.isNewer("v1.2.3-beta.1", "1.2.3"))
        assertTrue(AppVersionComparator.isNewer("1.2.3", "v1.2.3-beta.1"))
        assertTrue(AppVersionComparator.isNewer("1.2.3-rc.1", "1.2.3-beta.2"))
        assertTrue(AppVersionComparator.isNewer("1.2.3-beta.10", "1.2.3-beta.2"))
        assertTrue(AppVersionComparator.isNewer("1.2.3-beta.1", "1.2.3-beta"))
        assertTrue(AppVersionComparator.isNewer("1.2.3-alpha", "1.2.3-1"))
        assertFalse(AppVersionComparator.isNewer("1.2.3+build.99", "1.2.3"))
        assertFalse(AppVersionComparator.isNewer("1.2.3-", "1.2.2"))
        assertFalse(AppVersionComparator.isNewer("1.2.3-beta..1", "1.2.2"))
        assertNull(AppVersionComparator.compare("1.2.3-", "1.2.3"))
        assertEquals(0, AppVersionComparator.compare("v1.2.3+abc", "1.2.3+xyz"))
    }

    @Test
    fun apkAssetSelectionPrefersReleaseOverDebug() {
        assertEquals(
            "app-release.apk",
            AppUpdateManager.selectPreferredApkName(listOf("app-debug.apk", "other.apk", "app-release.apk"))
        )
        assertEquals(
            "NoteIt-v1.0.50.apk",
            AppUpdateManager.selectPreferredApkName(listOf("app-debug.apk", "NoteIt-v1.0.50.apk"))
        )
        assertNull(
            AppUpdateManager.selectPreferredApkName(listOf("app-debug.apk"), allowDebugFallback = false)
        )
        assertEquals(
            "app-debug.apk",
            AppUpdateManager.selectPreferredApkName(listOf("app-debug.apk"), allowDebugFallback = true)
        )
        assertNull(
            AppUpdateManager.selectPreferredApkName(listOf("README.txt", "checksums.sha256"), allowDebugFallback = true)
        )
    }

    @Test
    fun urlAllowlistAndRedirectValidation() {
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://github.com/Swapno0/NoteIt/releases/download/v1.0.50/NoteIt.apk"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://api.github.com/repos/Swapno0/NoteIt/releases/latest"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://objects.githubusercontent.com/abc/NoteIt.apk"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://release-assets.githubusercontent.com/abc/NoteIt.apk"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("http://github.com/Swapno0/NoteIt/releases/download/v1.0.50/NoteIt.apk"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("https://evil.example.com/NoteIt.apk"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("https://user:pass@github.com/Swapno0/NoteIt/releases"))
        assertFalse(AppUpdateManager.isAllowedUpdateUrl("https://github.com:8443/Swapno0/NoteIt/releases"))

        assertTrue(AppUpdateManager.isAllowedReleaseHtmlUrl("https://github.com/Swapno0/NoteIt/releases/tag/v1.0.50"))
        assertFalse(AppUpdateManager.isAllowedReleaseHtmlUrl("https://github.com/other/repo/releases/tag/v1.0.50"))
        assertFalse(AppUpdateManager.isAllowedReleaseHtmlUrl("https://objects.githubusercontent.com/Swapno0/NoteIt/releases"))

        val allowedRedirectClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.startsWith("https://github.com/") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://objects.githubusercontent.com/assets/NoteIt.apk")
                        .body("".toResponseBody(null))
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("ok".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        AppUpdateManager.executeValidatedGet(
            allowedRedirectClient,
            "https://github.com/Swapno0/NoteIt/releases/download/v1.0.50/NoteIt.apk"
        ).use { res ->
            assertEquals(200, res.code)
            assertEquals("ok", res.body?.string())
        }

        for (badLocation in listOf(
            "http://objects.githubusercontent.com/assets/NoteIt.apk",
            "https://attacker.example.com/NoteIt.apk"
        )) {
            val badRedirectClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", badLocation)
                        .body("".toResponseBody(null))
                        .build()
                }
                .build()
            var threwSecurity = false
            try {
                AppUpdateManager.executeValidatedGet(
                    badRedirectClient,
                    "https://github.com/Swapno0/NoteIt/releases/download/v1.0.50/NoteIt.apk"
                ).close()
            } catch (_: SecurityException) {
                threwSecurity = true
            }
            assertTrue("Expected SecurityException for redirect to $badLocation", threwSecurity)
        }
    }

    @Test
    fun parsesSha256DigestsFromMultipleFormats() {
        val hashA = "a".repeat(64)
        val hashB = "B".repeat(64)
        assertEquals(hashA, AppUpdateManager.parseSha256Digest("sha256:$hashA"))
        assertEquals(hashB.lowercase(), AppUpdateManager.parseSha256Digest("SHA-256: $hashB"))
        assertEquals(hashA, AppUpdateManager.parseSha256Digest(hashA))

        val sums = """
            $hashA  other-file.apk
            $hashB *NoteIt-v1.0.50.apk
        """.trimIndent()
        assertEquals(hashB.lowercase(), AppUpdateManager.parseSha256Digest(sums, "NoteIt-v1.0.50.apk"))
        assertNull(AppUpdateManager.parseSha256Digest(sums, "Missing.apk"))
        assertNull(AppUpdateManager.parseSha256Digest("not-a-hash"))
    }

    @Test
    fun signingCertificateDigestVerification() {
        val cert1 = "1".repeat(64)
        val cert2 = "2".repeat(64)
        val cert3 = "3".repeat(64)

        assertTrue(AppUpdateManager.verifySigningCertificateDigests(setOf(cert1), setOf(cert1)))
        assertTrue(
            AppUpdateManager.verifySigningCertificateDigests(
                installedDigests = setOf(cert1),
                archiveCurrentDigests = setOf(cert2),
                archiveHistoryDigests = setOf(cert1, cert2)
            )
        )
        assertFalse(
            AppUpdateManager.verifySigningCertificateDigests(
                installedDigests = setOf(cert1),
                archiveCurrentDigests = setOf(cert2),
                archiveHistoryDigests = setOf(cert3)
            )
        )
        assertFalse(AppUpdateManager.verifySigningCertificateDigests(emptySet(), setOf(cert1)))
        assertFalse(AppUpdateManager.verifySigningCertificateDigests(setOf(cert1), emptySet()))
    }

    private fun testRelease(
        tag: String = "v1.0.50",
        sizeBytes: Long = 0L,
        expectedSha256: String? = null,
        checksumUrl: String? = null
    ) = AvailableRelease(
        versionTag = tag,
        title = "NoteIt $tag",
        releaseNotes = "",
        htmlUrl = "https://github.com/Swapno0/NoteIt/releases/tag/$tag",
        apkDownloadUrl = "https://github.com/Swapno0/NoteIt/releases/download/$tag/NoteIt-$tag.apk",
        apkSizeBytes = sizeBytes,
        expectedSha256 = expectedSha256,
        checksumDownloadUrl = checksumUrl,
        apkFileName = "NoteIt-$tag.apk"
    )

    private fun responseFor(request: Request, code: Int, bytes: ByteArray, declaredLength: Long? = null): Response {
        val mediaType = "application/octet-stream".toMediaType()
        val body = if (declaredLength == null) {
            bytes.toResponseBody(mediaType)
        } else {
            object : okhttp3.ResponseBody() {
                override fun contentType() = mediaType
                override fun contentLength() = declaredLength
                override fun source(): BufferedSource = object : ForwardingSource(Buffer().write(bytes)) {
                    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount)
                }.buffer()
            }
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body)
            .build()
    }

    @Test
    fun downloadUpdateSucceedsWithValidSha256AndVerifierAndConsumesAutoPromptOnce() = runTest {
        val payload = "valid-apk-bytes".toByteArray()
        val expectedHash = AppUpdateManager.sha256Hex(payload)
        val cacheDir = tempFolder.newFolder("cache_ok")
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> responseFor(chain.request(), 200, payload) }
            .build()

        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Valid },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        manager.downloadUpdate(testRelease(sizeBytes = payload.size.toLong(), expectedSha256 = expectedHash))
        val ready = manager.state.value as UpdateCheckState.ReadyToInstall
        assertTrue(ready.apkFile.isFile)
        assertEquals(payload.toList(), ready.apkFile.readBytes().toList())
        assertFalse(ready.autoPromptConsumed)
        val exportsDir = File(cacheDir, "exports")
        assertTrue(exportsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        assertTrue(manager.consumeAutoInstallPrompt(ready.apkFile))
        assertFalse(manager.consumeAutoInstallPrompt(ready.apkFile))
        assertTrue((manager.state.value as UpdateCheckState.ReadyToInstall).autoPromptConsumed)
    }

    @Test
    fun downloadUpdateRejectsChecksumMismatchAndCleansTmp() = runTest {
        val payload = "tampered-bytes".toByteArray()
        val cacheDir = tempFolder.newFolder("cache_bad_sha")
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> responseFor(chain.request(), 200, payload) }
            .build()
        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Valid },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        manager.downloadUpdate(testRelease(expectedSha256 = "0".repeat(64)))
        assertTrue(manager.state.value is UpdateCheckState.Error)
        assertTrue(File(cacheDir, "exports").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun downloadUpdateFailsClosedWhenCompanionChecksumFetchFails() = runTest {
        val cacheDir = tempFolder.newFolder("cache_checksum_fail")
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.endsWith(".sha256")) {
                    responseFor(chain.request(), 500, "boom".toByteArray())
                } else {
                    responseFor(chain.request(), 200, "apk".toByteArray())
                }
            }
            .build()
        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Valid },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        manager.downloadUpdate(
            testRelease(checksumUrl = "https://github.com/Swapno0/NoteIt/releases/download/v1.0.50/NoteIt-v1.0.50.apk.sha256")
        )
        assertTrue(manager.state.value is UpdateCheckState.Error)
        assertTrue(File(cacheDir, "exports").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun downloadUpdateRejectsTruncatedBodyWithoutClobberingExistingFile() = runTest {
        val cacheDir = tempFolder.newFolder("cache_trunc")
        val exportsDir = File(cacheDir, "exports").apply { mkdirs() }
        val existingTarget = File(exportsDir, "NoteIt-v1.0.50.apk").apply { writeText("previous-good") }
        val partialPayload = "short".toByteArray()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> responseFor(chain.request(), 200, partialPayload, declaredLength = 100L) }
            .build()
        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Valid },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        manager.downloadUpdate(testRelease(sizeBytes = 100L))
        assertTrue(manager.state.value is UpdateCheckState.Error)
        assertEquals("previous-good", existingTarget.readText())
        assertTrue(exportsDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun downloadUpdateRejectsInvalidApkVerification() = runTest {
        val payload = "wrong-signature".toByteArray()
        val cacheDir = tempFolder.newFolder("cache_bad_sig")
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> responseFor(chain.request(), 200, payload) }
            .build()
        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Invalid("Signing cert mismatch") },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        manager.downloadUpdate(testRelease())
        val err = manager.state.value as UpdateCheckState.Error
        assertEquals("Signing cert mismatch", err.message)
        assertTrue(File(cacheDir, "exports").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun downloadUpdateGuardsAgainstConcurrentDownloads() = runTest {
        val payload = "single-download".toByteArray()
        val cacheDir = tempFolder.newFolder("cache_concurrent")
        val requestCount = AtomicInteger(0)
        val entered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount.incrementAndGet()
                entered.countDown()
                releaseGate.await(5, TimeUnit.SECONDS)
                responseFor(chain.request(), 200, payload)
            }
            .build()
        val manager = AppUpdateManager(
            context = null,
            cacheDirProvider = { cacheDir },
            httpClient = client,
            apkVerifier = { ApkVerificationResult.Valid },
            currentVersionName = "1.0.46",
            allowDebugApkFallback = false
        )

        val rel = testRelease()
        val first = async(Dispatchers.IO) { manager.downloadUpdate(rel) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) { manager.downloadUpdate(rel) }
        releaseGate.countDown()
        awaitAll(first, second)

        assertEquals(1, requestCount.get())
        assertTrue(manager.state.value is UpdateCheckState.ReadyToInstall)
    }
}

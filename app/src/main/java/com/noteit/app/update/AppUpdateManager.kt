package com.noteit.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.noteit.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
private data class GitHubAssetDto(
    val name: String = "",
    val browser_download_url: String = "",
    val size: Long = 0L,
    val digest: String? = null
)

@Serializable
private data class GitHubReleaseDto(
    val tag_name: String = "",
    val name: String = "",
    val body: String = "",
    val html_url: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

data class AvailableRelease(
    val versionTag: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long,
    val expectedSha256: String? = null,
    val checksumDownloadUrl: String? = null,
    val apkFileName: String? = null
)

sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckState
    data class UpdateAvailable(val release: AvailableRelease) : UpdateCheckState
    data class Downloading(val release: AvailableRelease, val progressPercent: Int) : UpdateCheckState
    data class ReadyToInstall(
        val release: AvailableRelease,
        val apkFile: File,
        val autoPromptConsumed: Boolean = false
    ) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

internal sealed interface ApkVerificationResult {
    data object Valid : ApkVerificationResult
    data class Invalid(val reason: String) : ApkVerificationResult
}

class AppUpdateManager internal constructor(
    private val context: Context?,
    private val cacheDirProvider: () -> File,
    httpClient: OkHttpClient,
    private val apkVerifier: (File) -> ApkVerificationResult,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val allowDebugApkFallback: Boolean = BuildConfig.DEBUG
) {
    constructor(
        context: Context,
        httpClient: OkHttpClient = defaultHttpClient()
    ) : this(
        context = context.applicationContext,
        cacheDirProvider = { context.applicationContext.cacheDir },
        httpClient = httpClient,
        apkVerifier = { apkFile -> verifyApkWithPackageManager(context.applicationContext, apkFile) }
    )

    // Always disable automatic redirects so every redirect hop is validated against ALLOWED_UPDATE_HOSTS.
    private val strictClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    private val checkInProgress = AtomicBoolean(false)
    private val downloadInProgress = AtomicBoolean(false)

    companion object {
        const val GITHUB_OWNER = "Swapno0"
        const val GITHUB_REPO = "NoteIt"
        const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        private const val LATEST_WEB_RELEASE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        private const val MAX_JSON_BYTES = 2L * 1024L * 1024L
        private const val MAX_HTML_BYTES = 2L * 1024L * 1024L
        private const val MAX_CHECKSUM_BYTES = 64L * 1024L
        internal const val MAX_APK_DOWNLOAD_BYTES = 512L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private val APK_HREF_REGEX = Regex("""href="([^"]+\.apk)"""", RegexOption.IGNORE_CASE)
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val SHA256SUM_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")
        private val EXPLICIT_SHA256_REGEX = Regex("""(?:sha-?256)\s*[:=]\s*([0-9a-fA-F]{64})\b""", RegexOption.IGNORE_CASE)
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal val ALLOWED_UPDATE_HOSTS = setOf(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
        )

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        private fun expandedAssetsUrl(tag: String): String =
            "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/expanded_assets/$tag"

        internal fun isAllowedUpdateUrl(rawUrl: String?): Boolean {
            val url = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
            if (!url.isHttps) return false
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
            if (url.port != 443) return false
            return url.host.lowercase(Locale.ROOT) in ALLOWED_UPDATE_HOSTS
        }

        internal fun isAllowedReleaseHtmlUrl(rawUrl: String?): Boolean {
            if (!isAllowedUpdateUrl(rawUrl)) return false
            val url = rawUrl!!.trim().toHttpUrlOrNull() ?: return false
            if (!url.host.equals("github.com", ignoreCase = true)) return false
            return url.encodedPath.startsWith("/$GITHUB_OWNER/$GITHUB_REPO/", ignoreCase = true)
        }

        internal fun executeValidatedGet(
            client: OkHttpClient,
            initialUrl: String,
            headers: Map<String, String> = emptyMap(),
            maxRedirects: Int = MAX_REDIRECTS
        ): Response {
            val strict = if (client.followRedirects || client.followSslRedirects) {
                client.newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
            } else {
                client
            }

            var currentUrl = initialUrl.trim()
            val initialHost = currentUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
            for (hop in 0..maxRedirects) {
                if (!isAllowedUpdateUrl(currentUrl)) {
                    throw SecurityException("Blocked untrusted update URL: $currentUrl")
                }
                val currentHost = currentUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
                val reqBuilder = Request.Builder().url(currentUrl).get()
                headers.forEach { (key, value) ->
                    if (hop == 0 || currentHost == initialHost || key.equals("User-Agent", ignoreCase = true)) {
                        reqBuilder.header(key, value)
                    }
                }
                val response = strict.newCall(reqBuilder.build()).execute()
                if (response.code in REDIRECT_CODES) {
                    val location = response.header("Location")
                    val resolved = location?.let { response.request.url.resolve(it)?.toString() }
                    response.close()
                    if (resolved == null || !isAllowedUpdateUrl(resolved)) {
                        throw SecurityException("Blocked untrusted update redirect: ${location ?: "<missing>"}")
                    }
                    currentUrl = resolved
                    continue
                }
                return response
            }
            throw IOException("Too many redirects while contacting update server.")
        }

        internal fun readBoundedUtf8(body: ResponseBody, maxBytes: Long): String {
            val contentLength = body.contentLength()
            if (contentLength > maxBytes) {
                throw IOException("Response exceeds maximum allowed size ($maxBytes bytes).")
            }
            body.byteStream().use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Response exceeds maximum allowed size ($maxBytes bytes).")
                    }
                    out.write(buffer, 0, read)
                }
                return out.toString(Charsets.UTF_8.name())
            }
        }

        internal fun parseTagFromReleaseUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val marker = "/releases/tag/"
            val idx = url.indexOf(marker)
            if (idx < 0) return null
            val raw = url.substring(idx + marker.length)
                .substringBefore('?')
                .substringBefore('#')
                .trimEnd('/')
                .trim()
            return raw.takeIf { it.isNotEmpty() }
        }

        internal fun selectPreferredApkName(
            names: List<String>,
            allowDebugFallback: Boolean = false
        ): String? {
            val apkNames = names.filter { it.substringAfterLast('/').endsWith(".apk", ignoreCase = true) }
            if (apkNames.isEmpty()) return null

            val primary = apkNames.firstOrNull { candidate ->
                val base = candidate.substringAfterLast('/')
                base.equals("app-release.apk", ignoreCase = true) ||
                    (base.startsWith("noteit", ignoreCase = true) && !base.contains("debug", ignoreCase = true))
            }
            if (primary != null) return primary

            val nonDebug = apkNames.firstOrNull { candidate ->
                !candidate.substringAfterLast('/').contains("debug", ignoreCase = true)
            }
            if (nonDebug != null) return nonDebug

            return if (allowDebugFallback) apkNames.first() else null
        }

        internal fun parseApkDownloadUrlFromExpandedAssets(
            html: String,
            baseHost: String = "https://github.com",
            allowDebugFallback: Boolean = false
        ): String? {
            val resolvedCandidates = APK_HREF_REGEX.findAll(html)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .map { href ->
                    if (href.startsWith("/")) "${baseHost.trimEnd('/')}$href" else href
                }
                .filter { isAllowedUpdateUrl(it) }
                .toList()
            if (resolvedCandidates.isEmpty()) return null
            return selectPreferredApkName(resolvedCandidates, allowDebugFallback = allowDebugFallback)
        }

        internal fun parseSha256Digest(raw: String?, targetFileName: String? = null): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null

            if (SHA256_HEX_REGEX.matches(trimmed)) {
                return trimmed.lowercase(Locale.ROOT)
            }

            val normalizedTarget = targetFileName?.substringAfterLast('/')?.trim()
            val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

            if (normalizedTarget != null) {
                for (line in lines) {
                    val match = SHA256SUM_LINE_REGEX.matchEntire(line) ?: continue
                    val hash = match.groupValues[1]
                    val fileBase = match.groupValues[2].trim().substringAfterLast('/')
                    if (fileBase.equals(normalizedTarget, ignoreCase = true)) {
                        return hash.lowercase(Locale.ROOT)
                    }
                }
            }

            if (lines.size == 1) {
                val singleMatch = SHA256SUM_LINE_REGEX.matchEntire(lines[0])
                if (singleMatch != null) {
                    val fileBase = singleMatch.groupValues[2].trim().substringAfterLast('/')
                    if (normalizedTarget == null || fileBase.equals(normalizedTarget, ignoreCase = true)) {
                        return singleMatch.groupValues[1].lowercase(Locale.ROOT)
                    }
                    return null
                }
            }

            val explicit = EXPLICIT_SHA256_REGEX.find(trimmed)
            if (explicit != null) {
                return explicit.groupValues[1].lowercase(Locale.ROOT)
            }

            return null
        }

        internal fun verifySigningCertificateDigests(
            installedDigests: Set<String>,
            archiveCurrentDigests: Set<String>,
            archiveHistoryDigests: Set<String> = emptySet()
        ): Boolean {
            if (installedDigests.isEmpty() || archiveCurrentDigests.isEmpty()) return false
            if (installedDigests == archiveCurrentDigests) return true
            if (installedDigests.size == 1 &&
                archiveCurrentDigests.size == 1 &&
                installedDigests.first() in archiveHistoryDigests
            ) {
                return true
            }
            return false
        }

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.toHexStringLower()
        }

        private fun ByteArray.toHexStringLower(): String {
            val chars = CharArray(size * 2)
            val hex = "0123456789abcdef"
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        private fun moveFileAtomically(source: File, target: File) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                try {
                    Files.move(
                        source.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: IOException) {
                    if (target.exists()) target.delete()
                    if (!source.renameTo(target)) {
                        throw IOException("Failed to finalize downloaded APK file.")
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        internal fun verifyApkWithPackageManager(context: Context, apkFile: File): ApkVerificationResult {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            } ?: return ApkVerificationResult.Invalid("Downloaded file is not a valid Android APK.")

            if (archiveInfo.packageName != context.packageName) {
                return ApkVerificationResult.Invalid("Downloaded APK package name does not match NoteIt.")
            }

            val installedInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
                } else {
                    pm.getPackageInfo(context.packageName, flags)
                }
            }.getOrNull() ?: return ApkVerificationResult.Invalid("Could not verify installed app signature.")

            val archiveVersion = PackageInfoCompat.getLongVersionCode(archiveInfo)
            val installedVersion = PackageInfoCompat.getLongVersionCode(installedInfo)
            if (archiveVersion < installedVersion) {
                return ApkVerificationResult.Invalid("Downloaded APK is older than the installed version.")
            }

            val installedDigests: Set<String>
            val archiveCurrentDigests: Set<String>
            val archiveHistoryDigests: Set<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val installedSigning = installedInfo.signingInfo
                    ?: return ApkVerificationResult.Invalid("Installed app signing certificate is unavailable.")
                val archiveSigning = archiveInfo.signingInfo
                    ?: return ApkVerificationResult.Invalid("Downloaded APK is missing a signing certificate.")
                val installedSigners = if (installedSigning.hasMultipleSigners()) {
                    installedSigning.apkContentsSigners
                } else {
                    installedSigning.signingCertificateHistory
                        ?.lastOrNull()
                        ?.let { arrayOf(it) }
                        ?: installedSigning.apkContentsSigners
                }
                val archiveSigners = if (archiveSigning.hasMultipleSigners()) {
                    archiveSigning.apkContentsSigners
                } else {
                    archiveSigning.signingCertificateHistory
                        ?.lastOrNull()
                        ?.let { arrayOf(it) }
                        ?: archiveSigning.apkContentsSigners
                }
                installedDigests = installedSigners.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
                archiveCurrentDigests = archiveSigners.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
                archiveHistoryDigests = if (!archiveSigning.hasMultipleSigners()) {
                    archiveSigning.signingCertificateHistory.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
                } else {
                    emptySet()
                }
            } else {
                installedDigests = installedInfo.signatures.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
                archiveCurrentDigests = archiveInfo.signatures.orEmpty().map { sha256Hex(it.toByteArray()) }.toSet()
                archiveHistoryDigests = emptySet()
            }

            return if (verifySigningCertificateDigests(installedDigests, archiveCurrentDigests, archiveHistoryDigests)) {
                ApkVerificationResult.Valid
            } else {
                ApkVerificationResult.Invalid("Downloaded APK signing certificate does not match this installation.")
            }
        }
    }

    private fun fetchLatestReleaseViaWebFallback(): AvailableRelease? {
        return runCatching {
            val headReq = Request.Builder()
                .url(LATEST_WEB_RELEASE_URL)
                .header("User-Agent", "NoteIt-Android/$currentVersionName")
                .head()
                .build()
            val tag = strictClient.newCall(headReq).execute().use { res ->
                parseTagFromReleaseUrl(res.header("Location"))
                    ?: parseTagFromReleaseUrl(res.request.url.toString())
            } ?: return@runCatching null

            val apkUrl = runCatching {
                executeValidatedGet(
                    client = strictClient,
                    initialUrl = expandedAssetsUrl(tag),
                    headers = mapOf("User-Agent" to "NoteIt-Android/$currentVersionName")
                ).use { res ->
                    if (!res.isSuccessful) null
                    else {
                        val html = res.body?.let { readBoundedUtf8(it, MAX_HTML_BYTES) }.orEmpty()
                        parseApkDownloadUrlFromExpandedAssets(
                            html = html,
                            allowDebugFallback = allowDebugApkFallback
                        )
                    }
                }
            }.getOrNull()
                ?: "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/$tag/NoteIt-$tag.apk"
                    .takeIf { isAllowedUpdateUrl(it) }

            AvailableRelease(
                versionTag = tag,
                title = "NoteIt $tag",
                releaseNotes = "",
                htmlUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$tag",
                apkDownloadUrl = apkUrl,
                apkSizeBytes = 0L,
                apkFileName = apkUrl?.substringAfterLast('/')
            )
        }.getOrNull()
    }

    suspend fun checkForUpdates(silentIfNoRelease: Boolean = false) = withContext(Dispatchers.IO) {
        if (downloadInProgress.get() || !checkInProgress.compareAndSet(false, true)) return@withContext
        try {
            if (!silentIfNoRelease) {
                _state.value = UpdateCheckState.Checking
            }

            try {
                executeValidatedGet(
                    client = strictClient,
                    initialUrl = LATEST_RELEASE_URL,
                    headers = mapOf(
                        "Accept" to "application/vnd.github+json",
                        "User-Agent" to "NoteIt-Android/$currentVersionName"
                    )
                ).use { res ->
                    if (res.code == 404) {
                        _state.value = if (silentIfNoRelease) {
                            UpdateCheckState.Idle
                        } else {
                            UpdateCheckState.UpToDate(currentVersionName, latestTag = null)
                        }
                        return@withContext
                    }
                    if (!res.isSuccessful) {
                        val fallback = fetchLatestReleaseViaWebFallback()
                        if (fallback != null) {
                            val isNewer = AppVersionComparator.isNewer(fallback.versionTag, currentVersionName)
                            _state.value = when {
                                isNewer -> UpdateCheckState.UpdateAvailable(fallback)
                                silentIfNoRelease -> UpdateCheckState.Idle
                                else -> UpdateCheckState.UpToDate(currentVersionName, fallback.versionTag)
                            }
                            return@withContext
                        }
                        if (!silentIfNoRelease) {
                            val msg = if (res.code == 403 || res.code == 429) {
                                "Could not check GitHub Releases (HTTP ${res.code}). GitHub API rate limit reached — try again shortly or open Releases in browser."
                            } else {
                                "Could not check GitHub Releases (HTTP ${res.code})."
                            }
                            _state.value = UpdateCheckState.Error(msg)
                        }
                        return@withContext
                    }

                    val body = res.body?.let { readBoundedUtf8(it, MAX_JSON_BYTES) }.orEmpty()
                    val dto = json.decodeFromString<GitHubReleaseDto>(body)
                    if (dto.tag_name.isBlank()) {
                        _state.value = if (silentIfNoRelease) UpdateCheckState.Idle
                        else UpdateCheckState.UpToDate(currentVersionName, null)
                        return@withContext
                    }

                    val isNewer = AppVersionComparator.isNewer(dto.tag_name, currentVersionName)
                    if (!isNewer) {
                        _state.value = if (silentIfNoRelease) {
                            UpdateCheckState.Idle
                        } else {
                            UpdateCheckState.UpToDate(currentVersionName, dto.tag_name)
                        }
                        return@withContext
                    }

                    val allowedAssets = dto.assets.filter { isAllowedUpdateUrl(it.browser_download_url) }
                    val preferredName = selectPreferredApkName(
                        names = allowedAssets.map { it.name },
                        allowDebugFallback = allowDebugApkFallback
                    )
                    val apkAsset = preferredName?.let { name -> allowedAssets.firstOrNull { it.name == name } }
                    val checksumAsset = allowedAssets.firstOrNull { asset ->
                        val lower = asset.name.lowercase(Locale.ROOT)
                        (apkAsset != null && lower == "${apkAsset.name.lowercase(Locale.ROOT)}.sha256") ||
                            lower == "sha256sums" ||
                            lower == "sha256sums.txt" ||
                            lower == "checksums.txt"
                    }
                    val expectedSha256 = apkAsset?.let { asset ->
                        parseSha256Digest(asset.digest, asset.name)
                            ?: parseSha256Digest(dto.body, asset.name)
                    }
                    val safeHtmlUrl = dto.html_url.takeIf { isAllowedReleaseHtmlUrl(it) } ?: RELEASES_PAGE_URL

                    val release = AvailableRelease(
                        versionTag = dto.tag_name,
                        title = dto.name.ifBlank { dto.tag_name },
                        releaseNotes = dto.body.trim(),
                        htmlUrl = safeHtmlUrl,
                        apkDownloadUrl = apkAsset?.browser_download_url?.takeIf { it.isNotBlank() },
                        apkSizeBytes = apkAsset?.size ?: 0L,
                        expectedSha256 = expectedSha256,
                        checksumDownloadUrl = checksumAsset?.browser_download_url?.takeIf { it.isNotBlank() },
                        apkFileName = apkAsset?.name
                    )
                    _state.value = UpdateCheckState.UpdateAvailable(release)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (!silentIfNoRelease) {
                    _state.value = UpdateCheckState.Error(err.localizedMessage ?: "Network error while checking for updates.")
                }
            }
        } finally {
            checkInProgress.set(false)
        }
    }

    suspend fun downloadUpdate(release: AvailableRelease) = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl ?: run {
            _state.value = UpdateCheckState.Error("This release does not have a compatible .apk file attached yet.")
            return@withContext
        }
        if (!isAllowedUpdateUrl(downloadUrl)) {
            _state.value = UpdateCheckState.Error("Blocked untrusted update download URL.")
            return@withContext
        }
        if (!downloadInProgress.compareAndSet(false, true)) return@withContext

        var tempFile: File? = null
        var moved = false
        try {
            _state.value = UpdateCheckState.Downloading(release, 0)

            val resolvedExpectedSha256 = release.expectedSha256?.let { parseSha256Digest(it) }
                ?: if (release.checksumDownloadUrl != null) {
                    try {
                        executeValidatedGet(
                            client = strictClient,
                            initialUrl = release.checksumDownloadUrl,
                            headers = mapOf("User-Agent" to "NoteIt-Android/$currentVersionName")
                        ).use { checksumRes ->
                            if (!checksumRes.isSuccessful) {
                                _state.value = UpdateCheckState.Error("Could not verify APK checksum (HTTP ${checksumRes.code}).")
                                return@withContext
                            }
                            val checksumBody = checksumRes.body ?: run {
                                _state.value = UpdateCheckState.Error("Could not verify APK checksum.")
                                return@withContext
                            }
                            val text = readBoundedUtf8(checksumBody, MAX_CHECKSUM_BYTES)
                            parseSha256Digest(text, release.apkFileName ?: downloadUrl.substringAfterLast('/'))
                                ?: run {
                                    _state.value = UpdateCheckState.Error("Could not verify APK checksum.")
                                    return@withContext
                                }
                        }
                    } catch (ce: CancellationException) {
                        _state.value = UpdateCheckState.UpdateAvailable(release)
                        throw ce
                    } catch (_: Exception) {
                        _state.value = UpdateCheckState.Error("Could not verify APK checksum.")
                        return@withContext
                    }
                } else {
                    null
                }

            val exportDir = File(cacheDirProvider(), "exports").apply { mkdirs() }
            val safeTag = release.versionTag.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val targetFile = File(exportDir, "NoteIt-$safeTag.apk")
            val stagingFile = File(exportDir, "NoteIt-$safeTag.${UUID.randomUUID()}.apk.tmp")
            tempFile = stagingFile

            val digest = MessageDigest.getInstance("SHA-256")
            var downloadedBytes = 0L
            var contentLength = -1L

            executeValidatedGet(
                client = strictClient,
                initialUrl = downloadUrl,
                headers = mapOf("User-Agent" to "NoteIt-Android/$currentVersionName")
            ).use { res ->
                if (!res.isSuccessful) {
                    _state.value = UpdateCheckState.Error("Download failed (HTTP ${res.code}).")
                    return@withContext
                }
                val body = res.body ?: run {
                    _state.value = UpdateCheckState.Error("Empty download response.")
                    return@withContext
                }
                contentLength = body.contentLength()
                if (contentLength > MAX_APK_DOWNLOAD_BYTES) {
                    _state.value = UpdateCheckState.Error("Update APK exceeds maximum allowed size.")
                    return@withContext
                }
                val totalBytes = if (contentLength > 0L) contentLength else release.apkSizeBytes
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(stagingFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            downloadedBytes += read
                            if (downloadedBytes > MAX_APK_DOWNLOAD_BYTES) {
                                _state.value = UpdateCheckState.Error("Update APK exceeds maximum allowed size.")
                                return@withContext
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    _state.value = UpdateCheckState.Downloading(release, pct)
                                }
                            }
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }
            }

            if (downloadedBytes <= 0L) {
                _state.value = UpdateCheckState.Error("Downloaded APK file was empty.")
                return@withContext
            }
            if (contentLength > 0L && downloadedBytes != contentLength) {
                _state.value = UpdateCheckState.Error("Incomplete APK download ($downloadedBytes of $contentLength bytes).")
                return@withContext
            }
            if (contentLength <= 0L && release.apkSizeBytes > 0L && downloadedBytes != release.apkSizeBytes) {
                _state.value = UpdateCheckState.Error("Incomplete APK download ($downloadedBytes of ${release.apkSizeBytes} bytes).")
                return@withContext
            }

            if (resolvedExpectedSha256 != null) {
                val actualSha256 = digest.digest().toHexStringLower()
                if (!actualSha256.equals(resolvedExpectedSha256, ignoreCase = true)) {
                    _state.value = UpdateCheckState.Error("Downloaded APK failed SHA-256 integrity check.")
                    return@withContext
                }
            }

            when (val verification = apkVerifier(stagingFile)) {
                ApkVerificationResult.Valid -> Unit
                is ApkVerificationResult.Invalid -> {
                    _state.value = UpdateCheckState.Error(verification.reason)
                    return@withContext
                }
            }

            moveFileAtomically(stagingFile, targetFile)
            moved = true
            _state.value = UpdateCheckState.ReadyToInstall(release, targetFile, autoPromptConsumed = false)
        } catch (ce: CancellationException) {
            if (_state.value is UpdateCheckState.Downloading) {
                _state.value = UpdateCheckState.UpdateAvailable(release)
            }
            throw ce
        } catch (err: Exception) {
            _state.value = UpdateCheckState.Error(err.localizedMessage ?: "Failed to download update.")
        } finally {
            if (!moved) {
                tempFile?.let { runCatching { it.delete() } }
            }
            downloadInProgress.set(false)
        }
    }

    fun consumeAutoInstallPrompt(apkFile: File): Boolean {
        while (true) {
            val current = _state.value
            if (current !is UpdateCheckState.ReadyToInstall) return false
            if (current.apkFile != apkFile || current.autoPromptConsumed) return false
            if (_state.compareAndSet(current, current.copy(autoPromptConsumed = true))) {
                return true
            }
        }
    }

    fun canInstallPackages(): Boolean {
        val ctx = context ?: return false
        return ctx.packageManager.canRequestPackageInstalls()
    }

    fun createUnknownSourcesSettingsIntent(): Intent {
        val ctx = requireNotNull(context) { "Android context is required to open install settings." }
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun createInstallApkIntent(apkFile: File): Intent {
        val ctx = requireNotNull(context) { "Android context is required to launch installer." }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

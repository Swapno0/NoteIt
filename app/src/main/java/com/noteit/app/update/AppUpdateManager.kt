package com.noteit.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.noteit.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
private data class GitHubAssetDto(
    val name: String = "",
    val browser_download_url: String = "",
    val size: Long = 0L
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
    val apkSizeBytes: Long
)

sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckState
    data class UpdateAvailable(val release: AvailableRelease) : UpdateCheckState
    data class Downloading(val release: AvailableRelease, val progressPercent: Int) : UpdateCheckState
    data class ReadyToInstall(val release: AvailableRelease, val apkFile: File) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

class AppUpdateManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val state: StateFlow<UpdateCheckState> = _state.asStateFlow()

    companion object {
        const val GITHUB_OWNER = "Swapno0"
        const val GITHUB_REPO = "NoteIt"
        const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        private const val LATEST_WEB_RELEASE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        private val APK_HREF_REGEX = Regex("""href="([^"]+\.apk)"""", RegexOption.IGNORE_CASE)

        private fun expandedAssetsUrl(tag: String): String =
            "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/expanded_assets/$tag"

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

        internal fun parseApkDownloadUrlFromExpandedAssets(
            html: String,
            baseHost: String = "https://github.com"
        ): String? {
            val hrefs = APK_HREF_REGEX.findAll(html)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .toList()
            if (hrefs.isEmpty()) return null
            val preferred = hrefs.firstOrNull { it.endsWith("/app-debug.apk", ignoreCase = true) }
                ?: hrefs.first()
            return if (preferred.startsWith("/")) "${baseHost.trimEnd('/')}$preferred" else preferred
        }
    }

    private fun fetchLatestReleaseViaWebFallback(): AvailableRelease? {
        return runCatching {
            val noRedirectClient = httpClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val headReq = Request.Builder()
                .url(LATEST_WEB_RELEASE_URL)
                .header("User-Agent", "NoteIt-Android/${BuildConfig.VERSION_NAME}")
                .head()
                .build()
            val tag = noRedirectClient.newCall(headReq).execute().use { res ->
                parseTagFromReleaseUrl(res.header("Location"))
                    ?: parseTagFromReleaseUrl(res.request.url.toString())
            } ?: return@runCatching null

            val assetsReq = Request.Builder()
                .url(expandedAssetsUrl(tag))
                .header("User-Agent", "NoteIt-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            val apkUrl = runCatching {
                httpClient.newCall(assetsReq).execute().use { res ->
                    if (!res.isSuccessful) null
                    else parseApkDownloadUrlFromExpandedAssets(res.body?.string().orEmpty())
                }
            }.getOrNull()
                ?: "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/download/$tag/NoteIt-$tag.apk"

            AvailableRelease(
                versionTag = tag,
                title = "NoteIt $tag",
                releaseNotes = "",
                htmlUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$tag",
                apkDownloadUrl = apkUrl,
                apkSizeBytes = 0L
            )
        }.getOrNull()
    }

    suspend fun checkForUpdates(silentIfNoRelease: Boolean = false) = withContext(Dispatchers.IO) {
        val current = _state.value
        if (current is UpdateCheckState.Downloading || current is UpdateCheckState.Checking) return@withContext

        if (!silentIfNoRelease) {
            _state.value = UpdateCheckState.Checking
        }

        runCatching {
            val req = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "NoteIt-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            httpClient.newCall(req).execute().use { res ->
                if (res.code == 404) {
                    _state.value = if (silentIfNoRelease) {
                        UpdateCheckState.Idle
                    } else {
                        UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, latestTag = null)
                    }
                    return@withContext
                }
                if (!res.isSuccessful) {
                    val fallback = fetchLatestReleaseViaWebFallback()
                    if (fallback != null) {
                        val isNewer = AppVersionComparator.isNewer(fallback.versionTag, BuildConfig.VERSION_NAME)
                        _state.value = when {
                            isNewer -> UpdateCheckState.UpdateAvailable(fallback)
                            silentIfNoRelease -> UpdateCheckState.Idle
                            else -> UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, fallback.versionTag)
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

                val body = res.body?.string().orEmpty()
                val dto = json.decodeFromString<GitHubReleaseDto>(body)
                if (dto.tag_name.isBlank()) {
                    _state.value = if (silentIfNoRelease) UpdateCheckState.Idle
                    else UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, null)
                    return@withContext
                }

                val isNewer = AppVersionComparator.isNewer(dto.tag_name, BuildConfig.VERSION_NAME)
                if (!isNewer) {
                    _state.value = if (silentIfNoRelease) {
                        UpdateCheckState.Idle
                    } else {
                        UpdateCheckState.UpToDate(BuildConfig.VERSION_NAME, dto.tag_name)
                    }
                    return@withContext
                }

                val apkAsset = dto.assets.firstOrNull { it.name.equals("app-debug.apk", ignoreCase = true) }
                    ?: dto.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

                val release = AvailableRelease(
                    versionTag = dto.tag_name,
                    title = dto.name.ifBlank { dto.tag_name },
                    releaseNotes = dto.body.trim(),
                    htmlUrl = dto.html_url.ifBlank { RELEASES_PAGE_URL },
                    apkDownloadUrl = apkAsset?.browser_download_url?.takeIf { it.isNotBlank() },
                    apkSizeBytes = apkAsset?.size ?: 0L
                )
                _state.value = UpdateCheckState.UpdateAvailable(release)
            }
        }.onFailure { err ->
            if (!silentIfNoRelease) {
                _state.value = UpdateCheckState.Error(err.localizedMessage ?: "Network error while checking for updates.")
            }
        }
    }

    suspend fun downloadUpdate(release: AvailableRelease) = withContext(Dispatchers.IO) {
        val downloadUrl = release.apkDownloadUrl ?: run {
            _state.value = UpdateCheckState.Error("This release does not have an .apk file attached yet.")
            return@withContext
        }

        _state.value = UpdateCheckState.Downloading(release, 0)
        runCatching {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeTag = release.versionTag.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val targetFile = File(exportDir, "NoteIt-$safeTag.apk")

            val req = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "NoteIt-Android/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    _state.value = UpdateCheckState.Error("Download failed (HTTP ${res.code}).")
                    return@withContext
                }
                val body = res.body ?: run {
                    _state.value = UpdateCheckState.Error("Empty download response.")
                    return@withContext
                }
                val totalBytes = if (body.contentLength() > 0L) body.contentLength() else release.apkSizeBytes
                var downloadedBytes = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    _state.value = UpdateCheckState.Downloading(release, pct)
                                }
                            }
                        }
                    }
                }
            }

            if (targetFile.exists() && targetFile.length() > 0L) {
                _state.value = UpdateCheckState.ReadyToInstall(release, targetFile)
            } else {
                _state.value = UpdateCheckState.Error("Downloaded APK file was empty.")
            }
        }.onFailure { err ->
            _state.value = UpdateCheckState.Error(err.localizedMessage ?: "Failed to download update.")
        }
    }

    fun canInstallPackages(): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun createUnknownSourcesSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun createInstallApkIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

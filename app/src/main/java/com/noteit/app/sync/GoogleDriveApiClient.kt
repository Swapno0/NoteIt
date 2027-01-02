package com.noteit.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.TimeUnit

@Serializable
private data class DriveFileListResponse(
    val files: List<DriveFileDto> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
private data class DriveFileDto(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    val parents: List<String> = emptyList(),
    val modifiedTime: String? = null,
    val version: String? = null,
    val md5Checksum: String? = null,
    val trashed: Boolean = false,
    val appProperties: Map<String, String> = emptyMap()
)

@Serializable
private data class DriveMetadataPayload(
    val name: String,
    val mimeType: String? = null,
    val parents: List<String>? = null,
    val appProperties: Map<String, String>? = null,
    val trashed: Boolean? = null
)

@Serializable
internal data class ResumableUploadSession(
    val sessionUri: String,
    val fileLength: Long,
    val lastModifiedMs: Long,
    val name: String,
    val existingFileId: String? = null,
    val parentId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

class DriveApiException(val code: Int, override val message: String) : Exception(message)

class DriveRevisionConflictException(message: String) : IllegalStateException(message)

class GoogleDriveApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = BASE_URL,
    private val uploadUrl: String = UPLOAD_URL,
    private val retryDelayFn: (attempt: Int, retryAfterHeader: String?) -> Long = { attempt, header ->
        computeRetryDelayMs(attempt, header)
    }
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    internal data class ContentRangeSpec(
        val start: Long,
        val end: Long,
        val totalLength: Long?
    )

    companion object {
        private const val BASE_URL = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3"
        private const val FIELDS = "id,name,mimeType,parents,modifiedTime,version,md5Checksum,trashed,appProperties"
        const val RESUMABLE_CHUNK_SIZE = 8 * 1024 * 1024 // 8 MiB (multiple of 256 KiB)
        const val SMALL_MULTIPART_UPLOAD_THRESHOLD_BYTES = 2L * 1024L * 1024L
        const val MAX_UPLOAD_SESSION_AGE_MS = 6L * 24L * 60L * 60L * 1000L
        const val DEFAULT_MAX_DOWNLOAD_BYTES = 32L * 1024L * 1024L
        const val DEFAULT_MAX_FILE_DOWNLOAD_BYTES = 512L * 1024L * 1024L
        const val MAX_PAGINATION_PAGES = 500
        const val MAX_RECURSIVE_FOLDERS = 10_000

        internal fun isRetryableHttpCode(code: Int): Boolean =
            code == 429 || code == 500 || code == 502 || code == 503 || code == 504

        internal fun computeRetryDelayMs(
            attempt: Int,
            retryAfterHeader: String?,
            jitterMs: Long = (0L..250L).random()
        ): Long {
            val headerSeconds = retryAfterHeader?.trim()?.toLongOrNull()
            if (headerSeconds != null && headerSeconds >= 0L) {
                return (headerSeconds * 1000L).coerceAtMost(15_000L)
            }
            val base = when (attempt) {
                0 -> 500L
                1 -> 1_500L
                else -> 3_500L
            }
            return (base + jitterMs.coerceAtLeast(0L)).coerceAtMost(15_000L)
        }

        internal fun formatApiError(action: String, code: Int, body: String): String {
            val extracted = if (body.isNotBlank()) {
                runCatching {
                    val root = Json.parseToJsonElement(body).jsonObject
                    root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                }.getOrNull()
            } else null
            val detail = when {
                !extracted.isNullOrBlank() -> extracted
                code == 401 -> "Session expired. Please sign in again."
                code == 403 -> "Google Drive permission or quota error."
                code == 404 -> "File not found on Google Drive."
                code == 412 -> "Drive file changed during sync."
                code == 429 -> "Too many Drive requests — will retry shortly."
                code >= 500 -> "Google Drive is temporarily unavailable."
                else -> "Request failed."
            }
            val cleaned = detail.replace(Regex("\\s+"), " ").trim().take(140)
            return "$action ($code): $cleaned"
        }

        // Parses an HTTP Content-Range header such as "bytes 100-999/1000" or unknown-total range with "*".
        internal fun parseContentRange(header: String?): ContentRangeSpec? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
            val spec = trimmed.substring(6).trim()
            val slashIdx = spec.indexOf('/')
            if (slashIdx <= 0 || slashIdx + 1 >= spec.length) return null
            val rangePart = spec.substring(0, slashIdx).trim()
            val totalPart = spec.substring(slashIdx + 1).trim()
            val dashIdx = rangePart.indexOf('-')
            if (dashIdx <= 0 || dashIdx + 1 >= rangePart.length) return null
            val start = rangePart.substring(0, dashIdx).trim().toLongOrNull() ?: return null
            val end = rangePart.substring(dashIdx + 1).trim().toLongOrNull() ?: return null
            if (start < 0L || end < start) return null
            val total = if (totalPart == "*") {
                null
            } else {
                val parsed = totalPart.toLongOrNull() ?: return null
                if (parsed <= end) return null
                parsed
            }
            return ContentRangeSpec(start = start, end = end, totalLength = total)
        }

        // Parses a 416 Range Not Satisfiable Content-Range header carrying an unknown range and total length.
        internal fun parseUnsatisfiableRangeTotal(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("bytes */", ignoreCase = true)) return null
            val totalStr = trimmed.substring(8).trim()
            return totalStr.toLongOrNull()?.takeIf { it >= 0L }
        }

        /**
         * Parses a Drive resumable upload `Range` header such as `"bytes=0-4194303"`
         * and returns the inclusive last byte index received by Drive, or null if invalid.
         */
        internal fun parseResumableRangeEnd(rangeHeader: String?): Long? {
            if (rangeHeader.isNullOrBlank()) return null
            val trimmed = rangeHeader.trim()
            val prefixIdx = trimmed.indexOf('=')
            val rangePart = if (prefixIdx >= 0) trimmed.substring(prefixIdx + 1) else trimmed
            val dashIdx = rangePart.indexOf('-')
            if (dashIdx < 0 || dashIdx + 1 >= rangePart.length) return null
            val endStr = rangePart.substring(dashIdx + 1).trim()
            return endStr.toLongOrNull()?.takeIf { it >= 0L }
        }
    }

    fun cancelAllCalls() {
        httpClient.dispatcher.cancelAll()
    }

    suspend fun findOrCreateRootFolder(token: String, name: String = "NoteIt"): RemoteDriveItem =
        withContext(Dispatchers.IO) {
            val q = "name = '${escapeQuery(name)}' and mimeType = '${DriveSyncPlanner.MIME_FOLDER}' and 'root' in parents and trashed = false"
            val existing = queryFiles(token, q).firstOrNull()
            if (existing != null) return@withContext existing
            createFolder(token, name, parentId = null, noteItId = "root-noteit")
        }

    suspend fun createFolder(
        token: String,
        name: String,
        parentId: String?,
        noteItId: String,
        colorHex: String = "#4F46E5",
        iconName: String = "folder"
    ): RemoteDriveItem = withContext(Dispatchers.IO) {
        val meta = DriveMetadataPayload(
            name = name,
            mimeType = DriveSyncPlanner.MIME_FOLDER,
            parents = parentId?.let { listOf(it) },
            appProperties = mapOf(
                "noteit_id" to noteItId,
                "noteit_kind" to "folder",
                "noteit_color" to colorHex,
                "noteit_icon" to iconName
            )
        )
        val req = Request.Builder()
            .url("$baseUrl/files?fields=$FIELDS")
            .header("Authorization", "Bearer $token")
            .post(json.encodeToString(meta).toRequestBody(jsonMediaType))
            .build()

        executeWithRetry(req).use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Create folder failed", res.code, body))
            json.decodeFromString<DriveFileDto>(body).toRemoteItem()
        }
    }

    suspend fun updateFileMetadata(
        token: String,
        fileId: String,
        newName: String? = null,
        addParentId: String? = null,
        removeParentId: String? = null,
        appProperties: Map<String, String>? = null
    ): RemoteDriveItem = withContext(Dispatchers.IO) {
        val params = mutableListOf("fields=$FIELDS")
        if (!addParentId.isNullOrBlank()) params.add("addParents=${URLEncoder.encode(addParentId, "UTF-8")}")
        if (!removeParentId.isNullOrBlank() && removeParentId != addParentId) {
            params.add("removeParents=${URLEncoder.encode(removeParentId, "UTF-8")}")
        }
        val meta = DriveMetadataPayload(
            name = newName ?: "",
            appProperties = appProperties
        )
        // Build minimal JSON payload so omitted fields aren't cleared
        val bodyObj = buildString {
            append("{")
            val parts = mutableListOf<String>()
            if (newName != null) {
                parts.add("\"name\":${json.encodeToString(newName)}")
            }
            if (appProperties != null) {
                parts.add("\"appProperties\":${json.encodeToString(appProperties)}")
            }
            append(parts.joinToString(","))
            append("}")
        }
        @Suppress("UNUSED_VARIABLE")
        val ignored = meta
        val req = Request.Builder()
            .url("$baseUrl/files/$fileId?${params.joinToString("&")}")
            .header("Authorization", "Bearer $token")
            .patch(bodyObj.toRequestBody(jsonMediaType))
            .build()

        executeWithRetry(req).use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Update metadata failed", res.code, body))
            json.decodeFromString<DriveFileDto>(body).toRemoteItem()
        }
    }

    suspend fun listChildrenRecursive(token: String, rootFolderId: String): List<RemoteDriveItem> =
        withContext(Dispatchers.IO) {
            val collected = mutableListOf<RemoteDriveItem>()
            val queue = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            queue.add(rootFolderId)
            visited.add(rootFolderId)

            while (queue.isNotEmpty()) {
                val parentId = queue.removeFirst()
                val children = queryFiles(token, "'${escapeQuery(parentId)}' in parents and trashed = false")
                for (item in children) {
                    collected.add(item)
                    if (item.mimeType == DriveSyncPlanner.MIME_FOLDER &&
                        !item.trashed &&
                        visited.size < MAX_RECURSIVE_FOLDERS &&
                        visited.add(item.id)
                    ) {
                        queue.add(item.id)
                    }
                }
            }
            collected
        }

    suspend fun uploadFileMultipart(
        token: String,
        existingFileId: String?,
        name: String,
        parentId: String?,
        mimeType: String,
        bytes: ByteArray,
        appProperties: Map<String, String>,
        expectedRevision: String? = null
    ): RemoteDriveItem = withContext(Dispatchers.IO) {
        val meta = DriveMetadataPayload(
            name = name,
            mimeType = if (existingFileId == null) mimeType else null,
            parents = if (existingFileId == null && parentId != null) listOf(parentId) else null,
            appProperties = appProperties
        )

        val multipartBody = MultipartBody.Builder("noteit_boundary_${System.nanoTime()}")
            .setType("multipart/related".toMediaType())
            .addPart(json.encodeToString(meta).toRequestBody(jsonMediaType))
            .addPart(bytes.toRequestBody(mimeType.toMediaType()))
            .build()

        val url = if (existingFileId == null) {
            "$uploadUrl/files?uploadType=multipart&fields=$FIELDS"
        } else {
            "$uploadUrl/files/$existingFileId?uploadType=multipart&fields=$FIELDS"
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")

        if (existingFileId != null && expectedRevision != null) {
            val checkReq = Request.Builder()
                .url("$baseUrl/files/$existingFileId?fields=$FIELDS")
                .header("Authorization", "Bearer $token")
                .build()
            executeWithRetry(checkReq).use { res ->
                val checkBody = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw DriveApiException(res.code, formatApiError("Could not verify remote revision", res.code, checkBody))
                }
                val latest = json.decodeFromString<DriveFileDto>(checkBody).toRemoteItem()
                if (latest.trashed || latest.revision != expectedRevision) {
                    throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
                }
                res.header("ETag")?.let { reqBuilder.header("If-Match", it) }
            }
        }

        val req = if (existingFileId == null) {
            reqBuilder.post(multipartBody).build()
        } else {
            reqBuilder.patch(multipartBody).build()
        }

        executeWithRetry(req).use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 412) {
                throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
            }
            if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Upload failed", res.code, body))
            json.decodeFromString<DriveFileDto>(body).toRemoteItem()
        }
    }

    private fun persistUploadSession(file: File, session: ResumableUploadSession) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(session))
        moveAtomically(tmp, file)
    }

    private fun loadMatchingUploadSession(
        file: File,
        totalSize: Long,
        lastModifiedMs: Long,
        name: String,
        existingFileId: String?,
        parentId: String?
    ): ResumableUploadSession? {
        if (!file.isFile) return null
        val session = runCatching {
            json.decodeFromString<ResumableUploadSession>(file.readText())
        }.getOrNull()
        val valid = session != null &&
            session.sessionUri.isNotBlank() &&
            session.fileLength == totalSize &&
            session.lastModifiedMs == lastModifiedMs &&
            session.name == name &&
            session.existingFileId == existingFileId &&
            session.parentId == parentId &&
            System.currentTimeMillis() - session.createdAtMs <= MAX_UPLOAD_SESSION_AGE_MS
        if (!valid) {
            file.delete()
            return null
        }
        return session
    }

    suspend fun uploadFileResumable(
        token: String,
        existingFileId: String?,
        name: String,
        parentId: String?,
        mimeType: String,
        file: File,
        appProperties: Map<String, String>,
        expectedRevision: String? = null,
        canContinue: () -> Boolean = { true },
        sessionFile: File? = null,
        onProgressBytes: ((Long) -> Unit)? = null
    ): RemoteDriveItem = withContext(Dispatchers.IO) {
        val totalSize = file.length().coerceAtLeast(0L)
        val lastModifiedMs = file.lastModified()
        val mediaType = mimeType.toMediaType()

        for (sessionAttempt in 0..1) {
            var sessionUri: String? = null
            var offset = 0L
            var resumedSession = false

            if (sessionAttempt == 0 && sessionFile != null && expectedRevision == null && totalSize > 0L) {
                val saved = loadMatchingUploadSession(
                    file = sessionFile,
                    totalSize = totalSize,
                    lastModifiedMs = lastModifiedMs,
                    name = name,
                    existingFileId = existingFileId,
                    parentId = parentId
                )
                if (saved != null) {
                    check(canContinue()) { "Upload paused" }
                    val probeReq = Request.Builder()
                        .url(saved.sessionUri)
                        .header("Content-Range", "bytes */$totalSize")
                        .put(ByteArray(0).toRequestBody(mediaType))
                        .build()
                    val probeResult = executeWithRetry(probeReq, canContinue = canContinue).use { res ->
                        when {
                            res.code == 308 -> {
                                val rangeHeader = res.header("Range")
                                if (rangeHeader == null) {
                                    sessionUri = saved.sessionUri
                                    offset = 0L
                                    resumedSession = true
                                } else {
                                    val ackEnd = parseResumableRangeEnd(rangeHeader)
                                    if (ackEnd != null && ackEnd in 0 until totalSize) {
                                        sessionUri = saved.sessionUri
                                        offset = ackEnd + 1L
                                        resumedSession = true
                                    } else {
                                        sessionFile.delete()
                                    }
                                }
                                null
                            }
                            res.isSuccessful -> {
                                sessionFile.delete()
                                onProgressBytes?.invoke(totalSize)
                                val body = res.body?.string().orEmpty()
                                json.decodeFromString<DriveFileDto>(body).toRemoteItem()
                            }
                            res.code == 401 || res.code == 403 -> {
                                sessionFile.delete()
                                val body = res.body?.string().orEmpty()
                                throw DriveApiException(res.code, formatApiError("Resumable upload status check failed", res.code, body))
                            }
                            res.code == 404 || res.code == 410 -> {
                                sessionFile.delete()
                                null
                            }
                            else -> {
                                val body = res.body?.string().orEmpty()
                                throw DriveApiException(res.code, formatApiError("Resumable upload status check failed", res.code, body))
                            }
                        }
                    }
                    if (probeResult != null) return@withContext probeResult
                }
            }

            if (sessionUri == null) {
                val meta = DriveMetadataPayload(
                    name = name,
                    mimeType = if (existingFileId == null) mimeType else null,
                    parents = if (existingFileId == null && parentId != null) listOf(parentId) else null,
                    appProperties = appProperties
                )
                val initUrl = if (existingFileId == null) {
                    "$uploadUrl/files?uploadType=resumable&fields=$FIELDS"
                } else {
                    "$uploadUrl/files/$existingFileId?uploadType=resumable&fields=$FIELDS"
                }
                val initBody = json.encodeToString(meta).toRequestBody(jsonMediaType)
                val initReqBuilder = Request.Builder()
                    .url(initUrl)
                    .header("Authorization", "Bearer $token")
                    .header("X-Upload-Content-Type", mimeType)
                    .header("X-Upload-Content-Length", totalSize.toString())
                if (existingFileId != null && expectedRevision != null) {
                    val request = Request.Builder().url("$baseUrl/files/$existingFileId?fields=$FIELDS")
                        .header("Authorization", "Bearer $token").build()
                    executeWithRetry(request, canContinue = canContinue).use { res ->
                        val checkBody = res.body?.string().orEmpty()
                        if (!res.isSuccessful) {
                            throw DriveApiException(res.code, formatApiError("Could not verify remote revision", res.code, checkBody))
                        }
                        val latest = json.decodeFromString<DriveFileDto>(checkBody).toRemoteItem()
                        if (latest.trashed || latest.revision != expectedRevision) {
                            throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
                        }
                        res.header("ETag")?.let { initReqBuilder.header("If-Match", it) }
                    }
                }
                val initReq = if (existingFileId == null) initReqBuilder.post(initBody).build() else initReqBuilder.patch(initBody).build()

                sessionUri = executeWithRetry(initReq, canContinue = canContinue).use { res ->
                    if (res.code == 412) {
                        throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
                    }
                    if (!res.isSuccessful) {
                        val body = res.body?.string().orEmpty()
                        throw DriveApiException(res.code, formatApiError("Resumable upload init failed", res.code, body))
                    }
                    res.header("Location")?.takeIf { it.isNotBlank() }
                        ?: throw DriveApiException(res.code, "Resumable upload missing Location header")
                }
                offset = 0L
                resumedSession = false
                if (sessionFile != null && expectedRevision == null && totalSize > 0L) {
                    persistUploadSession(
                        sessionFile,
                        ResumableUploadSession(
                            sessionUri = sessionUri,
                            fileLength = totalSize,
                            lastModifiedMs = lastModifiedMs,
                            name = name,
                            existingFileId = existingFileId,
                            parentId = parentId
                        )
                    )
                }
            }

            val activeSessionUri = sessionUri
            if (totalSize == 0L) {
                val req = Request.Builder()
                    .url(activeSessionUri)
                    .header("Content-Range", "bytes */0")
                    .put(ByteArray(0).toRequestBody(mediaType))
                    .build()
                return@withContext executeWithRetry(req, canContinue = canContinue).use { res ->
                    val body = res.body?.string().orEmpty()
                    if (res.code == 412) {
                        throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
                    }
                    if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Empty resumable upload failed", res.code, body))
                    sessionFile?.delete()
                    onProgressBytes?.invoke(0L)
                    json.decodeFromString<DriveFileDto>(body).toRemoteItem()
                }
            }

            val chunkBufSize = minOf(RESUMABLE_CHUNK_SIZE.toLong(), totalSize).toInt().coerceAtLeast(1)
            val buffer = ByteArray(chunkBufSize)
            var restartSession = false

            if (offset > 0L) {
                onProgressBytes?.invoke(offset)
            }

            RandomAccessFile(file, "r").use { raf ->
                while (offset < totalSize) {
                    check(canContinue()) { "Upload paused" }
                    raf.seek(offset)
                    val remaining = (totalSize - offset).coerceAtMost(buffer.size.toLong()).toInt()
                    var bytesRead = 0
                    while (bytesRead < remaining) {
                        val r = raf.read(buffer, bytesRead, remaining - bytesRead)
                        if (r < 0) break
                        bytesRead += r
                    }
                    if (bytesRead <= 0) break

                    val rangeEnd = offset + bytesRead - 1L
                    val chunkReq = Request.Builder()
                        .url(activeSessionUri)
                        .header("Content-Range", "bytes $offset-$rangeEnd/$totalSize")
                        .put(buffer.toRequestBody(mediaType, 0, bytesRead))
                        .build()

                    val completedItem = executeWithRetry(chunkReq, canContinue = canContinue).use { res ->
                        when {
                            res.code == 308 -> {
                                val ackEnd = parseResumableRangeEnd(res.header("Range"))
                                check(ackEnd != null && ackEnd in offset..rangeEnd) { "Drive did not confirm the upload. Retry required." }
                                offset = ackEnd + 1L
                                onProgressBytes?.invoke(offset)
                                null
                            }
                            res.isSuccessful -> {
                                sessionFile?.delete()
                                onProgressBytes?.invoke(totalSize)
                                val body = res.body?.string().orEmpty()
                                json.decodeFromString<DriveFileDto>(body).toRemoteItem()
                            }
                            res.code == 412 -> {
                                sessionFile?.delete()
                                throw DriveRevisionConflictException("Drive changed during sync. Retry to merge.")
                            }
                            res.code == 401 || res.code == 403 -> {
                                sessionFile?.delete()
                                val body = res.body?.string().orEmpty()
                                throw DriveApiException(res.code, formatApiError("Resumable chunk upload failed", res.code, body))
                            }
                            res.code == 404 || res.code == 410 -> {
                                sessionFile?.delete()
                                if (resumedSession && sessionAttempt == 0) {
                                    restartSession = true
                                    null
                                } else {
                                    val body = res.body?.string().orEmpty()
                                    throw DriveApiException(res.code, formatApiError("Resumable chunk upload failed", res.code, body))
                                }
                            }
                            else -> {
                                val body = res.body?.string().orEmpty()
                                throw DriveApiException(res.code, formatApiError("Resumable chunk upload failed", res.code, body))
                            }
                        }
                    }
                    if (completedItem != null) return@withContext completedItem
                    if (restartSession) break
                }
            }
            if (restartSession) continue
            throw DriveApiException(500, "Resumable upload ended before server returned completion metadata")
        }
        throw DriveApiException(500, "Resumable upload ended before server returned completion metadata")
    }

    suspend fun uploadAppDataFileFromFile(
        token: String,
        existingFileId: String?,
        name: String,
        mimeType: String,
        file: File,
        appProperties: Map<String, String>,
        expectedRevision: String? = null,
        canContinue: () -> Boolean = { true },
        sessionFile: File? = null,
        onProgressBytes: ((Long) -> Unit)? = null
    ): RemoteDriveItem {
        val size = file.length()
        if (expectedRevision == null &&
            sessionFile == null &&
            onProgressBytes == null &&
            size in 0L..SMALL_MULTIPART_UPLOAD_THRESHOLD_BYTES
        ) {
            check(canContinue()) { "Upload paused" }
            return uploadFileMultipart(
                token = token,
                existingFileId = existingFileId,
                name = name,
                parentId = if (existingFileId == null) "appDataFolder" else null,
                mimeType = mimeType,
                bytes = withContext(Dispatchers.IO) { file.readBytes() },
                appProperties = appProperties
            )
        }
        return uploadFileResumable(
            token = token,
            existingFileId = existingFileId,
            name = name,
            parentId = if (existingFileId == null) "appDataFolder" else null,
            mimeType = mimeType,
            file = file,
            appProperties = appProperties,
            expectedRevision = expectedRevision,
            canContinue = canContinue,
            sessionFile = sessionFile,
            onProgressBytes = onProgressBytes
        )
    }

    private fun moveAtomically(source: File, dest: File) {
        try {
            Files.move(
                source.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            val parent = dest.parentFile ?: File(".")
            if (!parent.exists()) parent.mkdirs()
            val staged = File(parent, ".${dest.name}.${System.nanoTime()}.swap")
            try {
                source.inputStream().buffered().use { input ->
                    FileOutputStream(staged).use { fos ->
                        input.copyTo(fos)
                        fos.flush()
                        fos.fd.sync()
                    }
                }
                try {
                    Files.move(
                        staged.toPath(),
                        dest.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Exception) {
                    if (!staged.renameTo(dest)) {
                        Files.move(staged.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                source.delete()
            } finally {
                if (staged.exists()) staged.delete()
            }
        }
    }

    suspend fun downloadFileToFile(
        token: String,
        fileId: String,
        destFile: File,
        canContinue: () -> Boolean = { true },
        onProgressBytes: ((Long) -> Unit)? = null,
        resume: Boolean = false,
        remoteVersion: String? = null,
        maxBytes: Long = DEFAULT_MAX_FILE_DOWNLOAD_BYTES
    ): Boolean = withContext(Dispatchers.IO) {
        val parent = destFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tempFile = File(parent, "${destFile.name}.part")
        val metaFile = File(parent, "${destFile.name}.part.meta")
        val resumeKey = "$fileId|${remoteVersion.orEmpty()}"

        var resumeOffset = 0L
        if (resume) {
            val savedKey = if (metaFile.isFile) runCatching { metaFile.readText().trim() }.getOrNull() else null
            if (tempFile.isFile && tempFile.length() > 0L && savedKey == resumeKey) {
                resumeOffset = tempFile.length()
            } else {
                tempFile.delete()
                metaFile.delete()
            }
        } else {
            tempFile.delete()
            metaFile.delete()
        }

        var succeeded = false
        try {
            val reportStepBytes = 256L * 1024L
            var restartAttempts = 0
            var rangeChunks = 0
            val maxRangeChunks = 10_000
            while (rangeChunks <= maxRangeChunks) {
                check(canContinue()) { "Download paused" }
                val reqBuilder = Request.Builder()
                    .url("$baseUrl/files/$fileId?alt=media")
                    .header("Authorization", "Bearer $token")
                    .get()
                if (resume && resumeOffset > 0L) {
                    reqBuilder.header("Range", "bytes=$resumeOffset-")
                }

                var retryFromScratch = false
                var fetchNextChunk = false
                var completedVia416 = false
                executeWithRetry(reqBuilder.build(), canContinue = canContinue).use { res ->
                    when {
                        res.code == 416 && resume && resumeOffset > 0L -> {
                            val serverTotal = parseUnsatisfiableRangeTotal(res.header("Content-Range"))
                            if (serverTotal != null && serverTotal == resumeOffset && tempFile.length() == serverTotal) {
                                moveAtomically(tempFile, destFile)
                                metaFile.delete()
                                onProgressBytes?.invoke(serverTotal)
                                succeeded = destFile.exists()
                                completedVia416 = true
                            } else if (restartAttempts == 0) {
                                tempFile.delete()
                                metaFile.delete()
                                resumeOffset = 0L
                                restartAttempts++
                                retryFromScratch = true
                            } else {
                                tempFile.delete()
                                metaFile.delete()
                                throw DriveApiException(416, "Download range mismatch (416)")
                            }
                        }

                        res.code == 206 -> {
                            val spec = parseContentRange(res.header("Content-Range"))
                            if (!resume || spec == null || spec.start != resumeOffset) {
                                tempFile.delete()
                                metaFile.delete()
                                resumeOffset = 0L
                                if (restartAttempts == 0) {
                                    restartAttempts++
                                    retryFromScratch = true
                                } else {
                                    throw DriveApiException(206, "Invalid partial content range")
                                }
                            } else {
                                val body = res.body ?: return@withContext false
                                val bodyContentLen = body.contentLength().takeIf { it >= 0L }
                                if (spec.totalLength != null && spec.totalLength > maxBytes) {
                                    throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                                }
                                if (bodyContentLen != null && resumeOffset + bodyContentLen > maxBytes) {
                                    throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                                }
                                onProgressBytes?.invoke(resumeOffset)
                                var sessionBytes = 0L
                                var lastReportedBytes = resumeOffset
                                body.byteStream().use { input ->
                                    FileOutputStream(tempFile, true).use { output ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            check(canContinue()) { "Download paused" }
                                            val n = input.read(buffer)
                                            if (n < 0) break
                                            sessionBytes += n
                                            if (resumeOffset + sessionBytes > maxBytes) {
                                                throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                                            }
                                            output.write(buffer, 0, n)
                                            val totalBytes = resumeOffset + sessionBytes
                                            if (onProgressBytes != null && totalBytes - lastReportedBytes >= reportStepBytes) {
                                                lastReportedBytes = totalBytes
                                                onProgressBytes(totalBytes)
                                            }
                                        }
                                        val finalBytes = resumeOffset + sessionBytes
                                        if (onProgressBytes != null && finalBytes > 0L && finalBytes != lastReportedBytes) {
                                            onProgressBytes(finalBytes)
                                        }
                                        output.flush()
                                        output.fd.sync()
                                    }
                                }
                                val expectedSessionBytes = bodyContentLen ?: (spec.end - spec.start + 1L)
                                if (sessionBytes != expectedSessionBytes) {
                                    throw IOException("Incomplete download (${tempFile.length()} bytes received)")
                                }
                                if (spec.totalLength != null && tempFile.length() < spec.totalLength) {
                                    if (sessionBytes <= 0L) {
                                        throw IOException("Stalled partial download")
                                    }
                                    rangeChunks++
                                    if (rangeChunks > maxRangeChunks) {
                                        throw IOException("Partial download exceeded maximum chunk count")
                                    }
                                    resumeOffset = tempFile.length()
                                    fetchNextChunk = true
                                } else if (spec.totalLength != null && tempFile.length() != spec.totalLength) {
                                    throw IOException("Incomplete download (${tempFile.length()}/${spec.totalLength} bytes)")
                                }
                            }
                        }

                        res.code == 200 -> {
                            val body = res.body ?: return@withContext false
                            val expectedBytes = body.contentLength().takeIf { it >= 0L }
                            if (expectedBytes != null && expectedBytes > maxBytes) {
                                throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                            }
                            resumeOffset = 0L
                            if (resume) {
                                metaFile.writeText(resumeKey)
                            }
                            var totalBytes = 0L
                            var lastReportedBytes = 0L
                            body.byteStream().use { input ->
                                FileOutputStream(tempFile, false).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        check(canContinue()) { "Download paused" }
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        totalBytes += n
                                        if (totalBytes > maxBytes) {
                                            throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                                        }
                                        output.write(buffer, 0, n)
                                        if (onProgressBytes != null && totalBytes - lastReportedBytes >= reportStepBytes) {
                                            lastReportedBytes = totalBytes
                                            onProgressBytes(totalBytes)
                                        }
                                    }
                                    if (onProgressBytes != null && totalBytes > 0L && totalBytes != lastReportedBytes) {
                                        onProgressBytes(totalBytes)
                                    }
                                    output.flush()
                                    output.fd.sync()
                                }
                            }
                            if (expectedBytes != null && totalBytes != expectedBytes) {
                                throw IOException("Incomplete download ($totalBytes/$expectedBytes bytes)")
                            }
                        }

                        else -> {
                            if (res.code == 404 || res.code == 410) {
                                tempFile.delete()
                                metaFile.delete()
                            }
                            throw DriveApiException(res.code, formatApiError("Download failed", res.code, res.body?.string().orEmpty()))
                        }
                    }
                }

                if (completedVia416) {
                    return@withContext succeeded
                }
                if (retryFromScratch || fetchNextChunk) {
                    continue
                }

                moveAtomically(tempFile, destFile)
                metaFile.delete()
                succeeded = destFile.exists()
                return@withContext succeeded
            }
            throw IOException("Partial download exceeded maximum chunk count")
        } finally {
            if (!succeeded) {
                if (!resume) {
                    tempFile.delete()
                    metaFile.delete()
                } else if (tempFile.exists() && tempFile.length() == 0L) {
                    tempFile.delete()
                    metaFile.delete()
                }
            }
        }
    }

    private suspend fun executeWithRetry(
        request: Request,
        maxRetries: Int = 3,
        canContinue: () -> Boolean = { true }
    ): okhttp3.Response {
        var attempt = 0
        while (true) {
            if (attempt > 0) check(canContinue()) { "Drive request paused" }
            val res = httpClient.newCall(request).execute()
            if (!isRetryableHttpCode(res.code) || attempt >= maxRetries) {
                return res
            }
            val delayMs = retryDelayFn(attempt, res.header("Retry-After"))
            res.close()
            attempt++
            delay(delayMs)
        }
    }

    data class AppDataChange(
        val fileId: String,
        val removed: Boolean,
        val file: RemoteDriveItem?
    )

    data class AppDataChangesPage(
        val changes: List<AppDataChange>,
        val newStartPageToken: String?
    )

    @Serializable
    private data class StartPageTokenResponse(val startPageToken: String = "")

    @Serializable
    private data class DriveChangeDto(
        val fileId: String = "",
        val removed: Boolean = false,
        val file: DriveFileDto? = null
    )

    @Serializable
    private data class DriveChangesListResponse(
        val nextPageToken: String? = null,
        val newStartPageToken: String? = null,
        val changes: List<DriveChangeDto> = emptyList()
    )

    suspend fun getAppDataStartPageToken(token: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/changes/startPageToken?spaces=appDataFolder")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        executeWithRetry(req).use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Start page token failed", res.code, body))
            json.decodeFromString<StartPageTokenResponse>(body).startPageToken
        }
    }

    suspend fun listAppDataChanges(token: String, startPageToken: String): AppDataChangesPage = withContext(Dispatchers.IO) {
        val changes = mutableListOf<AppDataChange>()
        var pageToken: String? = startPageToken
        var newStartToken: String? = null
        val seenTokens = HashSet<String>()
        var pageCount = 0
        do {
            pageCount++
            if (pageCount > MAX_PAGINATION_PAGES) {
                throw IOException("Drive pagination exceeded maximum page limit ($MAX_PAGINATION_PAGES)")
            }
            val encodedToken = URLEncoder.encode(pageToken, "UTF-8")
            val url = "$baseUrl/changes?pageToken=$encodedToken&spaces=appDataFolder&includeRemoved=true&pageSize=1000&fields=nextPageToken,newStartPageToken,changes(fileId,removed,file($FIELDS))"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            executeWithRetry(req).use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Changes query failed", res.code, body))
                val parsed = json.decodeFromString<DriveChangesListResponse>(body)
                for (ch in parsed.changes) {
                    val fileId = ch.fileId.ifBlank { ch.file?.id.orEmpty() }
                    if (fileId.isNotBlank()) {
                        changes.add(AppDataChange(fileId = fileId, removed = ch.removed, file = ch.file?.toRemoteItem()))
                    }
                }
                val nextToken = parsed.nextPageToken
                if (!nextToken.isNullOrBlank() && !seenTokens.add(nextToken)) {
                    throw IOException("Drive pagination returned a repeating pageToken")
                }
                pageToken = nextToken
                if (!parsed.newStartPageToken.isNullOrBlank()) {
                    newStartToken = parsed.newStartPageToken
                }
            }
        } while (!pageToken.isNullOrBlank())
        AppDataChangesPage(changes = changes, newStartPageToken = newStartToken)
    }

    /**
     * Streams a Drive payload directly through optional GZIP decompression into a UTF-8 String,
     * enforcing [maxBytes] on decompressed output without holding multiple full ByteArray copies in RAM.
     */
    suspend fun downloadAndDecompressToString(
        token: String,
        fileId: String,
        maxBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES
    ): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        executeWithRetry(req).use { res ->
            if (!res.isSuccessful) {
                throw DriveApiException(res.code, formatApiError("Download failed", res.code, res.body?.string().orEmpty()))
            }
            val body = res.body ?: return@withContext ""
            PushbackInputStream(body.byteStream(), 2).use { pbis ->
                val magic = ByteArray(2)
                val read = pbis.read(magic)
                if (read <= 0) return@withContext ""
                pbis.unread(magic, 0, read)
                val isGzip = read == 2 && magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte()
                val rawStream = if (isGzip) GZIPInputStream(pbis, 16 * 1024) else pbis
                rawStream.use { input ->
                    val bounded = object : java.io.InputStream() {
                        private var total = 0L
                        override fun read(): Int {
                            val b = input.read()
                            if (b >= 0 && ++total > maxBytes) {
                                throw IOException("Remote file exceeds safe decompressed limit ($maxBytes bytes)")
                            }
                            return b
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            val n = input.read(b, off, len)
                            if (n > 0) {
                                total += n
                                if (total > maxBytes) {
                                    throw IOException("Remote file exceeds safe decompressed limit ($maxBytes bytes)")
                                }
                            }
                            return n
                        }
                    }
                    InputStreamReader(bounded, Charsets.UTF_8).buffered(16 * 1024).use { reader ->
                        val sb = StringBuilder()
                        val buf = CharArray(8192)
                        while (true) {
                            val n = reader.read(buf)
                            if (n < 0) break
                            sb.append(buf, 0, n)
                        }
                        sb.toString()
                    }
                }
            }
        }
    }

    suspend fun downloadFileBytes(
        token: String,
        fileId: String,
        maxBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES
    ): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        executeWithRetry(req).use { res ->
            if (!res.isSuccessful) {
                throw DriveApiException(res.code, formatApiError("Download failed", res.code, res.body?.string().orEmpty()))
            }
            val body = res.body ?: return@withContext ByteArray(0)
            val contentLen = body.contentLength()
            if (contentLen > maxBytes) {
                throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
            }
            val baos = ByteArrayOutputStream(if (contentLen > 0) contentLen.toInt() else 8192)
            body.byteStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Remote file exceeds safe size limit ($maxBytes bytes)")
                    }
                    baos.write(buffer, 0, read)
                }
            }
            baos.toByteArray()
        }
    }

    suspend fun listAppDataFiles(token: String): List<RemoteDriveItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<RemoteDriveItem>()
        var pageToken: String? = null
        val seenTokens = HashSet<String>()
        var pageCount = 0
        do {
            pageCount++
            if (pageCount > MAX_PAGINATION_PAGES) {
                throw IOException("Drive pagination exceeded maximum page limit ($MAX_PAGINATION_PAGES)")
            }
            val tokenParam = if (pageToken != null) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val url = "$baseUrl/files?spaces=appDataFolder&pageSize=1000&fields=nextPageToken,files($FIELDS)$tokenParam"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            executeWithRetry(req).use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("AppData query failed", res.code, body))
                val parsed = json.decodeFromString<DriveFileListResponse>(body)
                results.addAll(parsed.files.map { it.toRemoteItem() })
                val nextToken = parsed.nextPageToken
                if (!nextToken.isNullOrBlank() && !seenTokens.add(nextToken)) {
                    throw IOException("Drive pagination returned a repeating pageToken")
                }
                pageToken = nextToken
            }
        } while (!pageToken.isNullOrBlank())
        results
    }

    suspend fun uploadAppDataFile(
        token: String,
        existingFileId: String?,
        name: String,
        mimeType: String,
        bytes: ByteArray,
        appProperties: Map<String, String>,
        expectedRevision: String? = null
    ): RemoteDriveItem = uploadFileMultipart(
        token = token,
        existingFileId = existingFileId,
        name = name,
        parentId = if (existingFileId == null) "appDataFolder" else null,
        mimeType = mimeType,
        bytes = bytes,
        appProperties = appProperties,
        expectedRevision = expectedRevision
    )

    suspend fun deleteFilePermanently(token: String, fileId: String) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/files/$fileId")
            .header("Authorization", "Bearer $token")
            .delete()
            .build()
        executeWithRetry(req).use { res ->
            if (!res.isSuccessful && res.code != 404) {
                throw DriveApiException(res.code, formatApiError("Delete failed", res.code, res.body?.string().orEmpty()))
            }
        }
    }

    suspend fun trashFile(token: String, fileId: String) = withContext(Dispatchers.IO) {
        val meta = DriveMetadataPayload(name = "", trashed = true)
        val req = Request.Builder()
            .url("$baseUrl/files/$fileId?fields=id,trashed")
            .header("Authorization", "Bearer $token")
            .patch("""{"trashed":true}""".toRequestBody(jsonMediaType))
            .build()

        executeWithRetry(req).use { res ->
            if (!res.isSuccessful && res.code != 404) {
                throw DriveApiException(res.code, formatApiError("Trash failed", res.code, res.body?.string().orEmpty()))
            }
        }
        @Suppress("UNUSED_VARIABLE")
        val ignored = meta
    }

    suspend fun listPdfBackups(token: String) = withContext(Dispatchers.IO) {
        queryFiles(token, "trashed = false and appProperties has { key='noteit_kind' and value='pdf_backup' }")
    }

    private suspend fun queryFiles(token: String, query: String): List<RemoteDriveItem> {
        val results = mutableListOf<RemoteDriveItem>()
        var pageToken: String? = null
        val seenTokens = HashSet<String>()
        var pageCount = 0
        do {
            pageCount++
            if (pageCount > MAX_PAGINATION_PAGES) {
                throw IOException("Drive pagination exceeded maximum page limit ($MAX_PAGINATION_PAGES)")
            }
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val tokenParam = if (pageToken != null) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val url = "$baseUrl/files?q=$encodedQ&pageSize=100&fields=nextPageToken,files($FIELDS)$tokenParam"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            executeWithRetry(req).use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw DriveApiException(res.code, formatApiError("Drive query failed", res.code, body))
                val parsed = json.decodeFromString<DriveFileListResponse>(body)
                results.addAll(parsed.files.map { it.toRemoteItem() })
                val nextToken = parsed.nextPageToken
                if (!nextToken.isNullOrBlank() && !seenTokens.add(nextToken)) {
                    throw IOException("Drive pagination returned a repeating pageToken")
                }
                pageToken = nextToken
            }
        } while (!pageToken.isNullOrBlank())
        return results
    }

    private fun DriveFileDto.toRemoteItem(): RemoteDriveItem {
        val ts = modifiedTime?.let {
            runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
        } ?: 0L
        return RemoteDriveItem(
            id = id,
            name = name,
            mimeType = mimeType,
            parentId = parents.firstOrNull(),
            modifiedTimeMs = ts,
            version = version,
            md5Checksum = md5Checksum,
            trashed = trashed,
            noteItId = appProperties["noteit_id"],
            itemKind = appProperties["noteit_kind"],
            colorHex = appProperties["noteit_color"],
            iconName = appProperties["noteit_icon"]
        )
    }

    private fun escapeQuery(value: String): String = value.replace("\\", "\\\\").replace("'", "\\'")
}

package com.noteit.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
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

class DriveApiException(val code: Int, override val message: String) : Exception(message)

class GoogleDriveApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(40, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    companion object {
        private const val BASE_URL = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3"
        private const val FIELDS = "id,name,mimeType,parents,modifiedTime,trashed,appProperties"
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
            .url("$BASE_URL/files?fields=$FIELDS")
            .header("Authorization", "Bearer $token")
            .post(json.encodeToString(meta).toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, "Create folder failed (${res.code}): $body")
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
            .url("$BASE_URL/files/$fileId?${params.joinToString("&")}")
            .header("Authorization", "Bearer $token")
            .patch(bodyObj.toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, "Update metadata failed (${res.code}): $body")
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
                val children = queryFiles(token, "'$parentId' in parents")
                for (item in children) {
                    collected.add(item)
                    if (item.mimeType == DriveSyncPlanner.MIME_FOLDER && !item.trashed && visited.add(item.id)) {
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
        appProperties: Map<String, String>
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
            "$UPLOAD_URL/files?uploadType=multipart&fields=$FIELDS"
        } else {
            "$UPLOAD_URL/files/$existingFileId?uploadType=multipart&fields=$FIELDS"
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")

        val req = if (existingFileId == null) {
            reqBuilder.post(multipartBody).build()
        } else {
            reqBuilder.patch(multipartBody).build()
        }

        httpClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw DriveApiException(res.code, "Upload failed (${res.code}): $body")
            json.decodeFromString<DriveFileDto>(body).toRemoteItem()
        }
    }

    suspend fun downloadFileBytes(token: String, fileId: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$BASE_URL/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                throw DriveApiException(res.code, "Download failed (${res.code})")
            }
            res.body?.bytes() ?: ByteArray(0)
        }
    }

    suspend fun listAppDataFiles(token: String): List<RemoteDriveItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<RemoteDriveItem>()
        var pageToken: String? = null
        do {
            val tokenParam = if (pageToken != null) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val url = "$BASE_URL/files?spaces=appDataFolder&pageSize=100&fields=nextPageToken,files($FIELDS)$tokenParam"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            httpClient.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw DriveApiException(res.code, "AppData query failed (${res.code}): $body")
                val parsed = json.decodeFromString<DriveFileListResponse>(body)
                results.addAll(parsed.files.map { it.toRemoteItem() })
                pageToken = parsed.nextPageToken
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
        appProperties: Map<String, String>
    ): RemoteDriveItem = uploadFileMultipart(
        token = token,
        existingFileId = existingFileId,
        name = name,
        parentId = if (existingFileId == null) "appDataFolder" else null,
        mimeType = mimeType,
        bytes = bytes,
        appProperties = appProperties
    )

    suspend fun deleteFilePermanently(token: String, fileId: String) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$BASE_URL/files/$fileId")
            .header("Authorization", "Bearer $token")
            .delete()
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful && res.code != 404) {
                throw DriveApiException(res.code, "Delete failed (${res.code})")
            }
        }
    }

    suspend fun trashFile(token: String, fileId: String) = withContext(Dispatchers.IO) {
        val meta = DriveMetadataPayload(name = "", trashed = true)
        val req = Request.Builder()
            .url("$BASE_URL/files/$fileId?fields=id,trashed")
            .header("Authorization", "Bearer $token")
            .patch("""{"trashed":true}""".toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful && res.code != 404) {
                throw DriveApiException(res.code, "Trash failed (${res.code})")
            }
        }
        @Suppress("UNUSED_VARIABLE")
        val ignored = meta
    }

    private fun queryFiles(token: String, query: String): List<RemoteDriveItem> {
        val results = mutableListOf<RemoteDriveItem>()
        var pageToken: String? = null
        do {
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val tokenParam = if (pageToken != null) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val url = "$BASE_URL/files?q=$encodedQ&pageSize=100&fields=nextPageToken,files($FIELDS)$tokenParam"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            httpClient.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw DriveApiException(res.code, "Drive query failed (${res.code}): $body")
                val parsed = json.decodeFromString<DriveFileListResponse>(body)
                results.addAll(parsed.files.map { it.toRemoteItem() })
                pageToken = parsed.nextPageToken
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
            trashed = trashed,
            noteItId = appProperties["noteit_id"],
            itemKind = appProperties["noteit_kind"],
            colorHex = appProperties["noteit_color"],
            iconName = appProperties["noteit_icon"]
        )
    }

    private fun escapeQuery(value: String): String = value.replace("\\", "\\\\").replace("'", "\\'")
}

package com.noteit.app

import android.content.Context
import android.util.Log
import androidx.room.Room
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.sync.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/** Exercise production Drive HTTP requests, streaming codecs, Room transactions and notebook sync.
 * The interceptor never calls proceed. Only synthetic data is used. */
private class FakeDrive : Interceptor {
    val files = mutableMapOf<String, JsonObject>()
    val media = mutableMapOf<String, ByteArray>()
    private var sequence = 0
    private lateinit var pending: JsonObject
    var beforeCheck: ((String) -> Unit)? = null
    var afterPut: (() -> Unit)? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val id = req.url.pathSegments.last()
        val res = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        fun bytes(body: RequestBody) = Buffer().apply { body.writeTo(this) }.readByteArray()
        fun metadata(body: RequestBody): JsonObject {
            val key = if (req.method == "PATCH") id else "file${++sequence}"
            return buildJsonObject {
                files[key]?.forEach { (k, v) -> put(k, v) }
                Json.parseToJsonElement(bytes(body).decodeToString()).jsonObject.forEach { (k, v) -> put(k, v) }
                put("id", key)
                put("version", (++sequence).toString())
                put("modifiedTime", "2026-01-01T00:00:00Z")
            }
        }
        fun store(meta: JsonObject, data: ByteArray): String {
            val key = meta.getValue("id").jsonPrimitive.content
            files[key] = meta
            media[key] = data
            return meta.toString()
        }
        val response = when {
            req.url.queryParameter("spaces") == "appDataFolder" ->
                buildJsonObject { put("files", JsonArray(files.values.toList())) }.toString()
            req.method == "DELETE" -> {
                check(files.remove(id) != null)
                media.remove(id)
                "{}"
            }
            req.url.queryParameter("alt") == "media" ->
                return res.body(media.getValue(id).toResponseBody()).build()
            req.method == "GET" -> {
                beforeCheck?.invoke(id)
                files.getValue(id).toString()
            }
            req.url.queryParameter("uploadType") == "multipart" -> {
                val parts = (req.body as MultipartBody).parts
                store(metadata(parts[0].body), bytes(parts[1].body))
            }
            req.url.queryParameter("uploadType") == "resumable" -> {
                pending = metadata(req.body!!)
                res.header("Location", "https://example.invalid/session")
                "{}"
            }
            req.method == "PUT" -> store(pending, bytes(req.body!!)).also { afterPut?.invoke() }
            else -> error("Unexpected request ${req.method}")
        }
        return res.body(response.toResponseBody()).build()
    }
}

internal suspend fun verifyRoundTrip(context: Context) = withContext(Dispatchers.IO) {
    val fake = FakeDrive()
    val api = GoogleDriveApiClient(OkHttpClient.Builder().addInterceptor(fake).build())
    val cache = PdfPageCache()
    fun database() = Room.inMemoryDatabaseBuilder(context, NoteItDatabase::class.java).build()
    val a = database()
    val b = database()
    val tablet = NoteRepository(context, a)
    val phone = NoteRepository(context, b)
    var editing = false
    suspend fun sync(repo: NoteRepository): NotebookSync {
        val pass = NotebookSync(context, repo, api, cache, "dummy") { !editing }
        pass.reconcileHistory(api.listAppDataFiles("dummy"))
        pass.reconcileContent { _ -> }
        return pass
    }
    try {
        val id = tablet.createNotebook("Example", initialPageCount = 2).id
        sync(tablet)
        sync(phone)
        val pages = phone.getPages(id)
        check(pages.size == 2)
        tablet.moveToTrash(id)
        sync(tablet)
        check(sync(phone).uploaded.isEmpty())
        check(phone.getAllNotebooksIncludingDeleted().single().isDeleted)
        sync(phone)
        check(tablet.getAllNotebooksIncludingDeleted().single().isDeleted)
        phone.restoreFromTrash(id)
        sync(phone)
        sync(tablet)
        check(!tablet.getNotebookById(id)!!.isDeleted)
        tablet.setBookmark(id, pages[0].id, "tablet", null).join()
        phone.setBookmark(id, pages[1].id, "phone", null).join()
        sync(tablet)
        check(sync(phone).conflicts == 0)
        sync(tablet)
        check(tablet.getPages(id).map { it.bookmarkLabel } == listOf("tablet", "phone"))
        phone.setFavorite(id, true)
        fake.beforeCheck = { key ->
            fake.files[key] = buildJsonObject {
                fake.files.getValue(key).forEach { (k, v) -> put(k, v) }
                put("version", "raced")
            }
        }
        val raced = sync(phone)
        check(id in raced.unresolvedIds && raced.failed.isNotEmpty() && phone.getNotebookById(id)!!.dirty)
        fake.beforeCheck = null
        fake.afterPut = { editing = true }
        check(runCatching { sync(phone) }.isFailure)
        check(phone.getNotebookById(id)!!.dirty)
        editing = false
        fake.afterPut = null
        check(sync(phone).conflicts == 0)
        sync(tablet)
        check(tablet.getNotebookById(id)!!.isFavorite)
        phone.setBookmark(id, pages[0].id, "offline", null).join()
        tablet.moveToTrash(id)
        sync(tablet)
        check(sync(phone).recovered == 1)
        check(sync(phone).recovered == 0)
        val recovery = phone.getAllNotebooksIncludingDeleted().single { it.syncStatus == NoteRepository.RECOVERY }
        check(recovery.isDeleted && phone.getPages(recovery.id).first().bookmarkLabel == "offline")
        check(phone.getPages(id).first().bookmarkLabel == "tablet")
        tablet.emptyTrash()
        sync(tablet)
        phone.restoreFromTrash(id)
        sync(phone)
        check(phone.getNotebookById(id) == null)
        check(fake.files.values.none { it["name"].toString().contains(".noteit.gz") })
        phone.restoreFromTrash(recovery.id)
        sync(phone)
        sync(tablet)
        check(tablet.getPages(recovery.id).first().bookmarkLabel == "offline")
        val shared = tablet.getPages(recovery.id).first().id
        tablet.setBookmark(recovery.id, shared, "A", null).join()
        phone.setBookmark(recovery.id, shared, "B", null).join()
        sync(tablet)
        check(sync(phone).conflicts == 1)
        check(sync(phone).conflicts == 0)
        val phonePages = phone.getPages(recovery.id)
        check(phonePages.size == 3)
        check(phonePages[0].bookmarkLabel == "A")
        check(phonePages[1].bookmarkLabel == conflictCopyBookmarkLabel("B"))
        sync(tablet)
        check(phonePages.map { it.bookmarkLabel } == tablet.getPages(recovery.id).map { it.bookmarkLabel })
        Log.i("SyncBench", "PASS two Room replicas, offline recovery, merge, purge, racing upload and editor interruption")
    } finally {
        a.close()
        b.close()
    }
}

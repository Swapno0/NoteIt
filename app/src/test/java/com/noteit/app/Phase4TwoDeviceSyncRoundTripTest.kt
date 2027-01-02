package com.noteit.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.NotebookSync
import com.noteit.app.sync.conflictCopyBookmarkLabel
import com.noteit.app.sync.dirty
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Phase4TwoDeviceSyncRoundTripTest {

    private lateinit var tempRoot: File

    private class DeviceContextWrapper(
        base: Context,
        private val deviceId: String,
        private val deviceRoot: File
    ) : ContextWrapper(base) {
        private val files = File(deviceRoot, "files").apply { mkdirs() }
        private val cache = File(deviceRoot, "cache").apply { mkdirs() }

        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            return super.getSharedPreferences("${deviceId}_${name ?: "default"}", mode)
        }
    }

    private class FakeDriveInterceptor : Interceptor {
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

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("noteit-sync-roundtrip").toFile()
        val filesDir = File(tempRoot, "global_files").apply { mkdirs() }
        val cacheDir = File(tempRoot, "global_cache").apply { mkdirs() }
        PageContentStorage.init(filesDir)
        PageBinaryCache.init(cacheDir)
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private fun newDevice(name: String): Pair<Context, NoteItDatabase> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val ctx = DeviceContextWrapper(base, name, File(tempRoot, name).apply { mkdirs() })
        val db = Room.inMemoryDatabaseBuilder(ctx, NoteItDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        return ctx to db
    }

    @Test
    fun twoDeviceRoundTrip_createTrashRestoreMergeRaceInterruptRecoveryPurgeAndConflict() = runBlocking {
        val fake = FakeDriveInterceptor()
        val api = GoogleDriveApiClient(OkHttpClient.Builder().addInterceptor(fake).build())
        val cache = PdfPageCache()
        val (tabletCtx, tabletDb) = newDevice("tablet")
        val (phoneCtx, phoneDb) = newDevice("phone")
        val tablet = NoteRepository(tabletCtx, tabletDb)
        val phone = NoteRepository(phoneCtx, phoneDb)
        var editing = false

        suspend fun sync(ctx: Context, repo: NoteRepository): NotebookSync {
            val pass = NotebookSync(ctx, repo, api, cache, "dummy") { !editing }
            pass.reconcileHistory(api.listAppDataFiles("dummy"))
            pass.reconcileContent { _ -> }
            return pass
        }

        try {
            val id = tablet.createNotebook("Example", initialPageCount = 2).id
            sync(tabletCtx, tablet)
            sync(phoneCtx, phone)
            val pages = phone.getPages(id)
            assertEquals(2, pages.size)

            tablet.moveToTrash(id)
            sync(tabletCtx, tablet)
            assertTrue(sync(phoneCtx, phone).uploaded.isEmpty())
            assertTrue(phone.getAllNotebooksIncludingDeleted().single().isDeleted)
            sync(phoneCtx, phone)
            assertTrue(tablet.getAllNotebooksIncludingDeleted().single().isDeleted)

            phone.restoreFromTrash(id)
            sync(phoneCtx, phone)
            sync(tabletCtx, tablet)
            assertFalse(tablet.getNotebookById(id)!!.isDeleted)

            tablet.setBookmark(id, pages[0].id, "tablet", null).join()
            phone.setBookmark(id, pages[1].id, "phone", null).join()
            sync(tabletCtx, tablet)
            assertEquals(0, sync(phoneCtx, phone).conflicts)
            sync(tabletCtx, tablet)
            assertEquals(listOf("tablet", "phone"), tablet.getPages(id).map { it.bookmarkLabel })

            phone.setFavorite(id, true)
            fake.beforeCheck = { key ->
                fake.files[key] = buildJsonObject {
                    fake.files.getValue(key).forEach { (k, v) -> put(k, v) }
                    put("version", "raced")
                }
            }
            val racedPass = sync(phoneCtx, phone)
            assertTrue(id in racedPass.unresolvedIds && racedPass.failed.isNotEmpty())
            assertTrue(phone.getNotebookById(id)!!.dirty)
            fake.beforeCheck = null
            fake.afterPut = { editing = true }
            assertTrue(runCatching { sync(phoneCtx, phone) }.isFailure)
            assertTrue(phone.getNotebookById(id)!!.dirty)
            editing = false
            fake.afterPut = null
            assertEquals(0, sync(phoneCtx, phone).conflicts)
            sync(tabletCtx, tablet)
            assertTrue(tablet.getNotebookById(id)!!.isFavorite)

            phone.setBookmark(id, pages[0].id, "offline", null).join()
            tablet.moveToTrash(id)
            sync(tabletCtx, tablet)
            assertEquals(1, sync(phoneCtx, phone).recovered)
            assertEquals(0, sync(phoneCtx, phone).recovered)
            val recovery = phone.getAllNotebooksIncludingDeleted().single { it.syncStatus == NoteRepository.RECOVERY }
            assertTrue(recovery.isDeleted)
            assertEquals("offline", phone.getPages(recovery.id).first().bookmarkLabel)
            assertEquals("tablet", phone.getPages(id).first().bookmarkLabel)

            tablet.emptyTrash()
            sync(tabletCtx, tablet)
            phone.restoreFromTrash(id)
            sync(phoneCtx, phone)
            assertNull(phone.getNotebookById(id))
            assertTrue(fake.files.values.none { it["name"].toString().contains(".noteit.gz") })

            phone.restoreFromTrash(recovery.id)
            sync(phoneCtx, phone)
            sync(tabletCtx, tablet)
            assertEquals("offline", tablet.getPages(recovery.id).first().bookmarkLabel)

            val shared = tablet.getPages(recovery.id).first().id
            tablet.setBookmark(recovery.id, shared, "A", null).join()
            phone.setBookmark(recovery.id, shared, "B", null).join()
            sync(tabletCtx, tablet)
            assertEquals(1, sync(phoneCtx, phone).conflicts)
            assertEquals(0, sync(phoneCtx, phone).conflicts)
            val phonePages = phone.getPages(recovery.id)
            assertEquals(3, phonePages.size)
            assertEquals("A", phonePages[0].bookmarkLabel)
            assertEquals(conflictCopyBookmarkLabel("B"), phonePages[1].bookmarkLabel)
            sync(tabletCtx, tablet)
            assertEquals(
                phonePages.map { it.bookmarkLabel },
                tablet.getPages(recovery.id).map { it.bookmarkLabel }
            )
        } finally {
            tabletDb.close()
            phoneDb.close()
        }
    }

    @Test
    fun twoDeviceRoundTrip_mergesDisjointPageStrokesWithoutLoss() = runBlocking {
        val fake = FakeDriveInterceptor()
        val api = GoogleDriveApiClient(OkHttpClient.Builder().addInterceptor(fake).build())
        val cache = PdfPageCache()
        val (tabletCtx, tabletDb) = newDevice("tablet_strokes")
        val (phoneCtx, phoneDb) = newDevice("phone_strokes")
        val tablet = NoteRepository(tabletCtx, tabletDb)
        val phone = NoteRepository(phoneCtx, phoneDb)

        suspend fun sync(ctx: Context, repo: NoteRepository): NotebookSync {
            val pass = NotebookSync(ctx, repo, api, cache, "dummy") { true }
            pass.reconcileHistory(api.listAppDataFiles("dummy"))
            pass.reconcileContent { _ -> }
            return pass
        }

        try {
            val nbId = tablet.createNotebook("Sketch", initialPageCount = 2).id
            sync(tabletCtx, tablet)
            sync(phoneCtx, phone)
            val tabletPages = tablet.getPages(nbId)
            val phonePages = phone.getPages(nbId)

            val tabletStroke = InkStroke(
                id = "s-tablet",
                toolType = ToolType.FOUNTAIN,
                colorArgb = 0xFF1E293B,
                strokeWidth = 4f,
                points = listOf(StrokePoint(10f, 10f, 0.5f, 100L), StrokePoint(40f, 20f, 0.6f, 116L))
            )
            val phoneStroke = InkStroke(
                id = "s-phone",
                toolType = ToolType.BALLPOINT,
                colorArgb = 0xFF2563EB,
                strokeWidth = 3f,
                points = listOf(StrokePoint(50f, 60f, 0.4f, 200L), StrokePoint(90f, 80f, 0.5f, 216L))
            )

            tablet.savePageContent(nbId, tabletPages[0].id, PageContent(strokes = listOf(tabletStroke)))
            phone.savePageContent(nbId, phonePages[1].id, PageContent(strokes = listOf(phoneStroke)))

            sync(tabletCtx, tablet)
            assertEquals(0, sync(phoneCtx, phone).conflicts)
            sync(tabletCtx, tablet)

            for (repo in listOf(tablet, phone)) {
                val pages = repo.getPages(nbId)
                val p0 = PageContentSerializer.decodeOrNull(pages[0].contentJson)
                val p1 = PageContentSerializer.decodeOrNull(pages[1].contentJson)
                assertNotNull(p0)
                assertNotNull(p1)
                assertEquals(listOf("s-tablet"), p0!!.strokes.map { it.id })
                assertEquals(listOf("s-phone"), p1!!.strokes.map { it.id })
            }
        } finally {
            tabletDb.close()
            phoneDb.close()
        }
    }
}

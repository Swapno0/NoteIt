package com.noteit.app.documents

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Files are independent of handwriting pages. No media bytes or inactive document bodies in memory. */
class DocumentStore(context: Context) {
    private val context = context.applicationContext
    val root = File(context.filesDir, "documents").apply { mkdirs() }
    val attachments = File(root, "attachments").apply { mkdirs() }
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mutex = Mutex()
    val summaries = MutableStateFlow<List<DocumentSummary>>(emptyList())
    val loaded = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    var onChanged: () -> Unit = {}
    var onHistoryChanged: () -> Unit = {}
    val syncPrefs = context.getSharedPreferences("document_sync", Context.MODE_PRIVATE)
    fun file(id: String): File { require(id.matches(Regex("[a-zA-Z0-9-]+"))); return File(root, "$id.json") }
    fun attachment(name: String): File {
        require(name.matches(Regex("[a-zA-Z0-9-]+\\.(m4a|jpg|png|webp)")))
        return File(attachments, name)
    }
    private fun TextDocument.toSummary(): DocumentSummary = DocumentSummary(
        id = id,
        title = title,
        revision = revision,
        deleted = deleted,
        folderId = folderId,
        coverColor = coverColor,
        updatedAt = updatedAt,
        syncedRevision = syncPrefs.getString("base-$id", null)
    )

    // Serialize acknowledgements with saves so an older upload cannot mark newer edits synced.
    suspend fun recordSyncedRevision(id: String, revision: String?) {
        mutex.withLock {
            val key = "base-$id"
            if (syncPrefs.getString(key, null) == revision) return
            syncPrefs.edit().putString(key, revision).commit()
            summaries.value = summaries.value.map {
                if (it.id == id) it.copy(syncedRevision = revision) else it
            }
        }
    }

    suspend fun load(id: String): TextDocument = withContext(Dispatchers.IO) {
        mutex.withLock { json.decodeFromString<TextDocument>(AtomicFile(file(id)).openRead().bufferedReader().use { it.readText() }) }
    }
    fun recordKnownRevision(docId: String, revision: String) {
        val key = "history-$docId"
        val updated = DocumentRevisions.appendHistory(syncPrefs.getString(key, null), revision)
        syncPrefs.edit().putString(key, updated).commit()
    }
    fun knownRevisions(docId: String): Set<String> =
        DocumentRevisions.parseHistory(syncPrefs.getString("history-$docId", null))
    fun purgedIds(): Set<String> =
        DocumentRevisions.parsePurgedIds(syncPrefs.getString("purged_doc_ids", null))
    fun markPurged(id: String) {
        val updated = DocumentRevisions.appendPurgedId(syncPrefs.getString("purged_doc_ids", null), id)
        syncPrefs.edit().putString("purged_doc_ids", updated).commit()
    }
    suspend fun save(doc: TextDocument, notify: Boolean = true) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val atomic = AtomicFile(file(doc.id))
            val stream = atomic.startWrite()
            try { stream.write(json.encodeToString(doc).toByteArray()); atomic.finishWrite(stream) }
            catch (e: Exception) { atomic.failWrite(stream); throw e }
            recordKnownRevision(doc.id, doc.revision)
            val summary = doc.toSummary()
            summaries.value = (summaries.value.filterNot { it.id == doc.id } + summary).sortedBy { it.title.lowercase() }
        }
        if (notify) onChanged()
    }
    suspend fun createDocument(folderId: String? = null, title: String = "Untitled document"): TextDocument {
        val doc = TextDocument(title = title, folderId = folderId)
        save(doc)
        return doc
    }
    suspend fun moveDocument(id: String, folderId: String?) {
        val existing = load(id)
        save(
            existing.copy(
                folderId = folderId,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }
    suspend fun deleteDocument(id: String) {
        val existing = load(id)
        save(
            existing.copy(
                deleted = true,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            ),
            notify = false
        )
        onHistoryChanged()
    }
    suspend fun restoreDocument(id: String) {
        if (!file(id).exists()) return
        val existing = load(id)
        if (!existing.deleted) return
        save(
            existing.copy(
                deleted = false,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            ),
            notify = false
        )
        onHistoryChanged()
    }
    suspend fun referencedAttachmentsExcluding(excludedDocIds: Set<String>): Set<String>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val referenced = HashSet<String>()
            for (f in root.listFiles { f -> f.extension == "json" && f.nameWithoutExtension !in excludedDocIds }.orEmpty()) {
                try {
                    val doc = json.decodeFromString<TextDocument>(
                        AtomicFile(f).openRead().bufferedReader().use { it.readText() }
                    )
                    doc.blocks.mapNotNullTo(referenced) { it.attachment }
                } catch (_: Exception) {
                    return@withLock null
                }
            }
            referenced
        }
    }
    suspend fun deleteDocumentPermanently(id: String, notify: Boolean = true) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val targetFile = file(id)
            val candidateAttachments = if (targetFile.exists()) {
                runCatching {
                    json.decodeFromString<TextDocument>(
                        AtomicFile(targetFile).openRead().bufferedReader().use { it.readText() }
                    ).blocks.mapNotNull { it.attachment }.toSet()
                }.getOrDefault(emptySet())
            } else emptySet()
            markPurged(id)
            syncPrefs.edit().remove("base-$id").remove("history-$id").commit()
            if (targetFile.exists()) AtomicFile(targetFile).delete()
            summaries.value = summaries.value.filterNot { it.id == id }
            if (candidateAttachments.isNotEmpty()) {
                val referenced = HashSet<String>()
                var allReadable = true
                for (f in root.listFiles { f -> f.extension == "json" && f.nameWithoutExtension != id }.orEmpty()) {
                    try {
                        val doc = json.decodeFromString<TextDocument>(
                            AtomicFile(f).openRead().bufferedReader().use { it.readText() }
                        )
                        doc.blocks.mapNotNullTo(referenced) { it.attachment }
                    } catch (_: Exception) {
                        allReadable = false
                        break
                    }
                }
                if (allReadable) {
                    candidateAttachments.forEach { name ->
                        if (name !in referenced) runCatching { attachment(name).delete() }
                    }
                }
            }
        }
        if (notify) onHistoryChanged()
    }
    suspend fun emptyTrash() {
        val trashedIds = summaries.value.filter { it.deleted }.map { it.id }
        if (trashedIds.isEmpty()) return
        for (id in trashedIds) deleteDocumentPermanently(id, notify = false)
        onHistoryChanged()
    }
    /** Runs outside the UI lifecycle, so leaving a tab cannot cancel its last local save. */
    fun enqueueSave(doc: TextDocument) { scope.launch { try { save(doc) } catch (e: Exception) { error.value = "Could not save document: ${e.message}" } } }
    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val purged = purgedIds()
            val list = root.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
                if (f.nameWithoutExtension in purged) {
                    runCatching { AtomicFile(f).delete() }
                    return@mapNotNull null
                }
                try {
                    val doc = json.decodeFromString<TextDocument>(AtomicFile(f).openRead().bufferedReader().use { it.readText() })
                    doc.toSummary()
                } catch (e: Exception) { error.value = "Could not read ${f.name}; original kept"; null }
            }
            summaries.value = list.sortedBy { it.title.lowercase() }
            loaded.value = true
        }
    }
    suspend fun importImage(uri: Uri): String = withContext(Dispatchers.IO) {
        // Decode at a bounded size; never retain a camera-resolution bitmap in the editor.
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported image" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
        val bitmap = context.contentResolver.openInputStream(uri)!!.use {
            android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Cannot decode image")
        val name = "${UUID.randomUUID()}.jpg"
        try { attachment(name).outputStream().use { require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 84, it)) } }
        finally { bitmap.recycle() }
        name
    }
}

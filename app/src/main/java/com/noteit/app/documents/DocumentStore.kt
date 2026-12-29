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
    val index = MutableStateFlow(DocumentIndexSnapshot.EMPTY)
    val loaded = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    private val indexBuilder = DocumentIndexBuilder()
    var onChanged: () -> Unit = {}
    var onHistoryChanged: () -> Unit = {}
    val syncPrefs = context.getSharedPreferences("document_sync", Context.MODE_PRIVATE)
    companion object {
        private val DOC_ID_REGEX = Regex("[a-zA-Z0-9-]+")
        fun isDocumentJsonFile(f: File): Boolean =
            f.isFile && f.extension == "json" && f.name != "folders.json" && f.nameWithoutExtension.matches(DOC_ID_REGEX)
    }
    fun file(id: String): File { require(id.matches(DOC_ID_REGEX)); return File(root, "$id.json") }
    fun attachment(name: String): File {
        require(name.matches(Regex("[a-zA-Z0-9-]+\\.(m4a|mp3|wav|ogg|aac|jpg|png|webp|pdf)")))
        return File(attachments, name)
    }
    fun pdfThumbFile(attachmentName: String): File =
        File(File(context.cacheDir, "doc_pdf_thumbs").apply { mkdirs() }, "$attachmentName.jpg")
    private fun TextDocument.toSummary(): DocumentSummary = DocumentSummary(
        id = id,
        title = title,
        revision = revision,
        deleted = deleted,
        folderId = folderId,
        coverColor = coverColor,
        updatedAt = updatedAt,
        syncedRevision = syncPrefs.getString("base-$id", null),
        favorite = favorite,
        tags = tags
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
    fun existingDocumentIds(): Set<String> =
        root.listFiles { f -> isDocumentJsonFile(f) }
            ?.mapTo(HashSet()) { it.nameWithoutExtension }
            .orEmpty()
    fun purgedIds(): Set<String> =
        DocumentRevisions.parsePurgedIds(syncPrefs.getString("purged_doc_ids", null))
    fun markPurged(id: String) {
        val updated = DocumentRevisions.appendPurgedId(syncPrefs.getString("purged_doc_ids", null), id)
        syncPrefs.edit().putString("purged_doc_ids", updated).commit()
    }
    suspend fun prunePurgedIds(archivedIds: Set<String>) = withContext(Dispatchers.IO) {
        if (archivedIds.isEmpty()) return@withContext
        mutex.withLock {
            val existing = purgedIds()
            val remaining = existing - archivedIds
            if (remaining.size != existing.size) {
                syncPrefs.edit().apply {
                    if (remaining.isEmpty()) {
                        remove("purged_doc_ids")
                    } else {
                        putString("purged_doc_ids", remaining.joinToString("\n"))
                    }
                }.commit()
            }
        }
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
            index.value = indexBuilder.put(doc)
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
    suspend fun moveDocuments(ids: Collection<String>, folderId: String?): Int {
        var moved = 0
        for (id in ids.distinct()) {
            val f = runCatching { file(id) }.getOrNull() ?: continue
            if (!f.exists()) continue
            val existing = runCatching { load(id) }.getOrNull() ?: continue
            if (existing.deleted || existing.folderId == folderId) continue
            save(
                existing.copy(
                    folderId = folderId,
                    revision = UUID.randomUUID().toString(),
                    updatedAt = System.currentTimeMillis()
                ),
                notify = false
            )
            moved++
        }
        if (moved > 0) onChanged()
        return moved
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
    suspend fun deleteDocuments(ids: Collection<String>): Int {
        var trashed = 0
        for (id in ids.distinct()) {
            val f = runCatching { file(id) }.getOrNull() ?: continue
            if (!f.exists()) continue
            val existing = runCatching { load(id) }.getOrNull() ?: continue
            if (existing.deleted) continue
            save(
                existing.copy(
                    deleted = true,
                    revision = UUID.randomUUID().toString(),
                    updatedAt = System.currentTimeMillis()
                ),
                notify = false
            )
            trashed++
        }
        if (trashed > 0) onHistoryChanged()
        return trashed
    }
    suspend fun toggleFavorite(id: String): Boolean {
        val existing = load(id)
        val next = !existing.favorite
        save(
            existing.copy(
                favorite = next,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        )
        return next
    }
    suspend fun duplicateDocument(id: String): TextDocument {
        val existing = load(id)
        val baseTitle = existing.title.ifBlank { "Untitled document" }
        val copy = existing.copy(
            id = UUID.randomUUID().toString(),
            title = "$baseTitle (Copy)",
            deleted = false,
            revision = UUID.randomUUID().toString(),
            updatedAt = System.currentTimeMillis()
        )
        save(copy)
        return copy
    }
    suspend fun reparentDocumentsFromFolder(deletedFolderId: String, targetFolderId: String?) {
        val matchingIds = summaries.value.filter { it.folderId == deletedFolderId }.map { it.id }
        for (docId in matchingIds) {
            runCatching {
                val existing = load(docId)
                if (existing.folderId == deletedFolderId) {
                    save(
                        existing.copy(
                            folderId = targetFolderId,
                            revision = UUID.randomUUID().toString(),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }
    suspend fun restoreDocument(id: String, validFolderIds: Set<String>? = null) {
        if (!file(id).exists()) return
        val existing = load(id)
        if (!existing.deleted) return
        val safeFolderId = if (validFolderIds != null && existing.folderId != null && existing.folderId !in validFolderIds) {
            null
        } else {
            existing.folderId
        }
        save(
            existing.copy(
                deleted = false,
                folderId = safeFolderId,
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
            for (f in root.listFiles { f -> isDocumentJsonFile(f) && f.nameWithoutExtension !in excludedDocIds }.orEmpty()) {
                try {
                    val doc = json.decodeFromString<TextDocument>(
                        AtomicFile(f).openRead().bufferedReader().use { it.readText() }
                    )
                    if (doc.id != f.nameWithoutExtension) continue
                    doc.blocks.mapNotNullTo(referenced) { it.attachment }
                } catch (_: Exception) {
                    return@withLock null
                }
            }
            referenced
        }
    }
    suspend fun deleteDocumentPermanently(
        id: String,
        notify: Boolean = true,
        recordLocalPurge: Boolean = true
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val targetFile = file(id)
            val candidateAttachments = if (targetFile.exists()) {
                runCatching {
                    json.decodeFromString<TextDocument>(
                        AtomicFile(targetFile).openRead().bufferedReader().use { it.readText() }
                    ).blocks.mapNotNull { it.attachment }.toSet()
                }.getOrDefault(emptySet())
            } else emptySet()
            if (recordLocalPurge) markPurged(id)
            syncPrefs.edit().remove("base-$id").remove("history-$id").commit()
            if (targetFile.exists()) AtomicFile(targetFile).delete()
            summaries.value = summaries.value.filterNot { it.id == id }
            index.value = indexBuilder.remove(id)
            if (candidateAttachments.isNotEmpty()) {
                val referenced = HashSet<String>()
                var allReadable = true
                for (f in root.listFiles { f -> isDocumentJsonFile(f) && f.nameWithoutExtension != id }.orEmpty()) {
                    try {
                        val doc = json.decodeFromString<TextDocument>(
                            AtomicFile(f).openRead().bufferedReader().use { it.readText() }
                        )
                        if (doc.id != f.nameWithoutExtension) continue
                        doc.blocks.mapNotNullTo(referenced) { it.attachment }
                    } catch (_: Exception) {
                        allReadable = false
                        break
                    }
                }
                if (allReadable) {
                    candidateAttachments.forEach { name ->
                        if (name !in referenced) {
                            runCatching { attachment(name).delete() }
                            if (name.endsWith(".pdf")) runCatching { pdfThumbFile(name).delete() }
                        }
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
    fun enqueueSave(doc: TextDocument, onSaved: (() -> Unit)? = null) {
        scope.launch {
            try {
                save(doc)
                onSaved?.invoke()
            } catch (e: Exception) {
                error.value = "Could not save document: ${e.message}"
            }
        }
    }
    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val purged = purgedIds()
            val loadedDocs = ArrayList<TextDocument>()
            val list = root.listFiles { f -> isDocumentJsonFile(f) }.orEmpty().mapNotNull { f ->
                if (f.nameWithoutExtension in purged) {
                    runCatching { AtomicFile(f).delete() }
                    return@mapNotNull null
                }
                try {
                    val doc = json.decodeFromString<TextDocument>(AtomicFile(f).openRead().bufferedReader().use { it.readText() })
                    if (doc.id != f.nameWithoutExtension) return@mapNotNull null
                    loadedDocs.add(doc)
                    doc.toSummary()
                } catch (e: Exception) { error.value = "Could not read ${f.name}; original kept"; null }
            }
            summaries.value = list.sortedBy { it.title.lowercase() }
            index.value = indexBuilder.replaceAll(loadedDocs)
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
    suspend fun queryDisplayName(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
    suspend fun importPdf(uri: Uri): Pair<String, Int> = withContext(Dispatchers.IO) {
        val maxBytes = 100L * 1024L * 1024L
        val name = "${UUID.randomUUID()}.pdf"
        val dest = attachment(name)
        val temp = File(attachments, "$name.tmp")
        try {
            var total = 0L
            val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open PDF")
            input.use { stream ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(16 * 1024)
                    var checkedHeader = false
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        if (!checkedHeader) {
                            val header = String(buffer, 0, minOf(read, 5), Charsets.US_ASCII)
                            require(header == "%PDF-") { "Selected file is not a valid PDF" }
                            checkedHeader = true
                        }
                        total += read
                        require(total <= maxBytes) { "PDF is larger than 100 MB limit" }
                        out.write(buffer, 0, read)
                    }
                    require(checkedHeader) { "PDF file is empty" }
                }
            }
            check(temp.renameTo(dest)) { "Could not save PDF attachment" }
            val pageCount = runCatching {
                android.os.ParcelFileDescriptor.open(dest, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    android.graphics.pdf.PdfRenderer(pfd).use { renderer -> renderer.pageCount }
                }
            }.getOrElse {
                runCatching { dest.delete() }
                throw IllegalArgumentException("Could not read PDF: ${it.message}")
            }
            name to pageCount
        } catch (e: Exception) {
            runCatching { temp.delete() }
            runCatching { dest.delete() }
            throw e
        }
    }
    suspend fun importAudio(uri: Uri): Pair<String, Long> = withContext(Dispatchers.IO) {
        val maxBytes = 50L * 1024L * 1024L
        val displayName = queryDisplayName(uri).orEmpty().lowercase()
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        val ext = when {
            displayName.endsWith(".mp3") || mime.contains("mpeg") -> "mp3"
            displayName.endsWith(".wav") || mime.contains("wav") -> "wav"
            displayName.endsWith(".ogg") || mime.contains("ogg") -> "ogg"
            displayName.endsWith(".aac") || mime.contains("aac") -> "aac"
            else -> "m4a"
        }
        val name = "${UUID.randomUUID()}.$ext"
        val dest = attachment(name)
        val temp = File(attachments, "$name.tmp")
        try {
            var total = 0L
            val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open audio file")
            input.use { stream ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        require(total <= maxBytes) { "Audio file is larger than 50 MB limit" }
                        out.write(buffer, 0, read)
                    }
                    require(total > 0L) { "Audio file is empty" }
                }
            }
            check(temp.renameTo(dest)) { "Could not save audio attachment" }
            val durationMs = runCatching {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(dest.absolutePath)
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(0L)
            name to durationMs
        } catch (e: Exception) {
            runCatching { temp.delete() }
            runCatching { dest.delete() }
            throw e
        }
    }
    suspend fun pdfThumbnailFile(attachmentName: String): File? = withContext(Dispatchers.IO) {
        val thumb = pdfThumbFile(attachmentName)
        if (thumb.exists() && thumb.length() > 0L) return@withContext thumb
        val source = runCatching { attachment(attachmentName) }.getOrNull() ?: return@withContext null
        if (!source.exists()) return@withContext null
        var bitmap: android.graphics.Bitmap? = null
        try {
            android.os.ParcelFileDescriptor.open(source, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@withContext null
                    renderer.openPage(0).use { page ->
                        val maxW = 360
                        val scale = (maxW.toFloat() / page.width.coerceAtLeast(1)).coerceAtMost(2f)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                        val bmp = bitmap!!
                        val canvas = android.graphics.Canvas(bmp)
                        canvas.drawColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        thumb.outputStream().use { out ->
                            if (!bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)) {
                                return@withContext null
                            }
                        }
                    }
                }
            }
            thumb.takeIf { it.exists() && it.length() > 0L }
        } catch (_: Throwable) {
            runCatching { thumb.delete() }
            null
        } finally {
            bitmap?.recycle()
        }
    }
}

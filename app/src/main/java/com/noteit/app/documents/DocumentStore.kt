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

/** Serializes queued fire-and-forget and suspending document writes in strict FIFO order. */
internal class DocumentSaveQueue(private val scope: CoroutineScope) {
    private val lock = Any()
    private var tail: Job? = null

    fun enqueue(onError: (Exception) -> Unit, action: suspend () -> Unit) {
        synchronized(lock) {
            val prev = tail
            val next = scope.launch {
                prev?.join()
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                }
            }
            tail = next
        }
    }

    suspend fun <T> executeSerialized(action: suspend () -> T): T {
        val deferred = CompletableDeferred<T>()
        synchronized(lock) {
            val prev = tail
            val next = scope.launch {
                prev?.join()
                try {
                    deferred.complete(action())
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                    if (t is CancellationException) throw t
                }
            }
            tail = next
        }
        return deferred.await()
    }

    suspend fun flush() {
        while (true) {
            val job = synchronized(lock) { tail } ?: break
            job.join()
            if (synchronized(lock) { tail === job }) break
        }
    }
}

/** Files are independent of handwriting pages. No media bytes or inactive document bodies in memory. */
class DocumentStore(context: Context) {
    private val context = context.applicationContext
    val root = File(context.filesDir, "documents").apply { mkdirs() }
    val attachments = File(root, "attachments").apply { mkdirs() }
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @OptIn(ExperimentalCoroutinesApi::class)
    private val storeDispatcher = Dispatchers.IO.limitedParallelism(1)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val indexDispatcher = Dispatchers.Default.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + storeDispatcher)
    private val indexScope = CoroutineScope(SupervisorJob() + indexDispatcher)
    private val mutex = Mutex()
    private val indexMutex = Mutex()
    private val syncPrefsLock = Any()
    private val saveQueue = DocumentSaveQueue(scope)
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

        internal fun cleanupStaleRecordingsInDir(
            dir: File,
            nowMs: Long = System.currentTimeMillis(),
            maxAgeMs: Long = 10L * 60L * 1000L
        ): Int {
            if (!dir.isDirectory) return 0
            val cutoff = nowMs - maxAgeMs
            var deleted = 0
            dir.listFiles { f ->
                f.isFile && f.name.endsWith(".recording") && f.lastModified().let { it > 0L && it < cutoff }
            }?.forEach { f ->
                if (runCatching { f.delete() }.getOrDefault(false)) deleted++
            }
            return deleted
        }
    }
    fun cleanupStaleRecordings(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = 10L * 60L * 1000L
    ): Int = cleanupStaleRecordingsInDir(attachments, nowMs, maxAgeMs)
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
        syncedRevision = synchronized(syncPrefsLock) { syncPrefs.getString("base-$id", null) },
        favorite = favorite,
        tags = tags
    )

    suspend fun clearSyncState() = withContext(storeDispatcher) {
        mutex.withLock {
            synchronized(syncPrefsLock) {
                val editor = syncPrefs.edit()
                syncPrefs.all.keys.forEach { key ->
                    if (key.startsWith("base-") || key.startsWith("history-") || key == "purged_doc_ids") {
                        editor.remove(key)
                    }
                }
                editor.commit()
            }
            summaries.value = summaries.value.map { it.copy(syncedRevision = null) }
        }
    }

    // Serialize acknowledgements with saves so an older upload cannot mark newer edits synced.
    suspend fun recordSyncedRevision(id: String, revision: String?) = withContext(storeDispatcher) {
        mutex.withLock {
            val key = "base-$id"
            val changed = synchronized(syncPrefsLock) {
                if (syncPrefs.getString(key, null) == revision) false
                else {
                    syncPrefs.edit().putString(key, revision).commit()
                    true
                }
            }
            if (!changed) return@withLock
            summaries.value = summaries.value.map {
                if (it.id == id) it.copy(syncedRevision = revision) else it
            }
        }
    }

    private fun loadLocked(id: String): TextDocument =
        json.decodeFromString<TextDocument>(AtomicFile(file(id)).openRead().bufferedReader().use { it.readText() })

    private fun saveLocked(doc: TextDocument) {
        val atomic = AtomicFile(file(doc.id))
        val stream = atomic.startWrite()
        try { stream.write(json.encodeToString(doc).toByteArray()); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
        recordKnownRevision(doc.id, doc.revision)
        val summary = doc.toSummary()
        summaries.value = (summaries.value.filterNot { it.id == doc.id } + summary).sortedBy { it.title.lowercase() }
        indexScope.launch {
            indexMutex.withLock {
                indexBuilder.putIfChanged(doc)?.let { index.value = it }
            }
        }
    }

    suspend fun load(id: String): TextDocument = withContext(storeDispatcher) {
        mutex.withLock { loadLocked(id) }
    }
    fun recordKnownRevision(docId: String, revision: String) = synchronized(syncPrefsLock) {
        val key = "history-$docId"
        val updated = DocumentRevisions.appendHistory(syncPrefs.getString(key, null), revision)
        syncPrefs.edit().putString(key, updated).commit()
    }
    fun knownRevisions(docId: String): Set<String> = synchronized(syncPrefsLock) {
        DocumentRevisions.parseHistory(syncPrefs.getString("history-$docId", null))
    }
    fun syncedRevision(docId: String): String? = synchronized(syncPrefsLock) {
        syncPrefs.getString("base-$docId", null)
    }
    fun existingDocumentIds(): Set<String> =
        root.listFiles { f -> isDocumentJsonFile(f) }
            ?.mapTo(HashSet()) { it.nameWithoutExtension }
            .orEmpty()
    fun purgedIds(): Set<String> = synchronized(syncPrefsLock) {
        DocumentRevisions.parsePurgedIds(syncPrefs.getString("purged_doc_ids", null))
    }
    fun markPurged(id: String) = synchronized(syncPrefsLock) {
        val updated = DocumentRevisions.appendPurgedId(syncPrefs.getString("purged_doc_ids", null), id)
        syncPrefs.edit().putString("purged_doc_ids", updated).commit()
    }
    suspend fun prunePurgedIds(archivedIds: Set<String>) = withContext(storeDispatcher) {
        if (archivedIds.isEmpty()) return@withContext
        mutex.withLock {
            synchronized(syncPrefsLock) {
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
    }
    private suspend fun saveInternal(doc: TextDocument, notify: Boolean) {
        withContext(storeDispatcher) {
            mutex.withLock { saveLocked(doc) }
        }
        if (notify) onChanged()
    }
    suspend fun save(doc: TextDocument, notify: Boolean = true) {
        saveQueue.executeSerialized { saveInternal(doc, notify) }
    }
    suspend fun saveIfRevisionMatches(
        doc: TextDocument,
        expectedRevision: String?,
        notify: Boolean = false
    ): Boolean {
        flushPendingSaves()
        val saved = withContext(storeDispatcher) {
            mutex.withLock {
                val f = file(doc.id)
                val currentRev = if (f.exists()) loadLocked(doc.id).revision else null
                if (currentRev != expectedRevision) return@withLock false
                saveLocked(doc)
                true
            }
        }
        if (saved && notify) onChanged()
        return saved
    }
    /** Atomically loads, transforms, and persists a document under [mutex] with no unlock gap. */
    suspend fun updateDocument(
        id: String,
        notify: Boolean = true,
        notifyHistory: Boolean = false,
        transform: (TextDocument) -> TextDocument?
    ): TextDocument? {
        flushPendingSaves()
        val saved = withContext(storeDispatcher) {
            mutex.withLock {
                val f = runCatching { file(id) }.getOrNull() ?: return@withLock null
                if (!f.exists()) return@withLock null
                val existing = loadLocked(id)
                val next = transform(existing) ?: return@withLock null
                saveLocked(next)
                next
            }
        }
        if (saved != null) {
            if (notifyHistory) onHistoryChanged()
            else if (notify) onChanged()
        }
        return saved
    }
    suspend fun createDocument(folderId: String? = null, title: String = "Untitled document"): TextDocument {
        val doc = TextDocument(title = title, folderId = folderId)
        save(doc)
        return doc
    }
    suspend fun moveDocument(id: String, folderId: String?) {
        updateDocument(id) { existing ->
            existing.copy(
                folderId = folderId,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        }
    }
    suspend fun moveDocuments(ids: Collection<String>, folderId: String?): Int {
        flushPendingSaves()
        var moved = 0
        withContext(storeDispatcher) {
            mutex.withLock {
                for (id in ids.distinct()) {
                    val f = runCatching { file(id) }.getOrNull() ?: continue
                    if (!f.exists()) continue
                    val existing = runCatching { loadLocked(id) }.getOrNull() ?: continue
                    if (existing.deleted || existing.folderId == folderId) continue
                    saveLocked(
                        existing.copy(
                            folderId = folderId,
                            revision = UUID.randomUUID().toString(),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    moved++
                }
            }
        }
        if (moved > 0) onChanged()
        return moved
    }
    suspend fun deleteDocument(id: String) {
        updateDocument(id, notify = false, notifyHistory = true) { existing ->
            existing.copy(
                deleted = true,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        }
    }
    suspend fun deleteDocuments(ids: Collection<String>): Int {
        flushPendingSaves()
        var trashed = 0
        withContext(storeDispatcher) {
            mutex.withLock {
                for (id in ids.distinct()) {
                    val f = runCatching { file(id) }.getOrNull() ?: continue
                    if (!f.exists()) continue
                    val existing = runCatching { loadLocked(id) }.getOrNull() ?: continue
                    if (existing.deleted) continue
                    saveLocked(
                        existing.copy(
                            deleted = true,
                            revision = UUID.randomUUID().toString(),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    trashed++
                }
            }
        }
        if (trashed > 0) onHistoryChanged()
        return trashed
    }
    suspend fun toggleFavorite(id: String): Boolean {
        val updated = updateDocument(id) { existing ->
            existing.copy(
                favorite = !existing.favorite,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        } ?: error("Document not found: $id")
        return updated.favorite
    }
    suspend fun duplicateDocument(id: String): TextDocument {
        flushPendingSaves()
        val copy = withContext(storeDispatcher) {
            mutex.withLock {
                val existing = loadLocked(id)
                val baseTitle = existing.title.ifBlank { "Untitled document" }
                val remappedAttachments = LinkedHashMap<String, String>()
                val copiedFiles = mutableListOf<File>()
                try {
                    for (name in existing.blocks.mapNotNull { it.attachment }.distinct()) {
                        val src = runCatching { attachment(name) }.getOrNull() ?: continue
                        if (!src.isFile) continue
                        val ext = src.extension.lowercase()
                        val newName = "${UUID.randomUUID()}.$ext"
                        val dest = attachment(newName)
                        val tmp = File(attachments, "$newName.tmp")
                        try {
                            src.inputStream().buffered().use { input ->
                                tmp.outputStream().buffered().use { output -> input.copyTo(output) }
                            }
                            if (!tmp.renameTo(dest)) {
                                tmp.copyTo(dest, overwrite = true)
                                tmp.delete()
                            }
                        } finally {
                            if (tmp.exists()) tmp.delete()
                        }
                        copiedFiles.add(dest)
                        remappedAttachments[name] = newName
                    }
                    val dupBlocks = if (remappedAttachments.isEmpty()) existing.blocks else {
                        existing.blocks.map { block ->
                            val oldName = block.attachment
                            if (oldName != null && oldName in remappedAttachments) {
                                block.copy(attachment = remappedAttachments.getValue(oldName))
                            } else block
                        }
                    }
                    val dup = existing.copy(
                        id = UUID.randomUUID().toString(),
                        title = "$baseTitle (Copy)",
                        blocks = dupBlocks,
                        deleted = false,
                        revision = UUID.randomUUID().toString(),
                        updatedAt = System.currentTimeMillis()
                    )
                    saveLocked(dup)
                    dup
                } catch (t: Throwable) {
                    copiedFiles.forEach { runCatching { it.delete() } }
                    throw t
                }
            }
        }
        onChanged()
        return copy
    }
    suspend fun reparentDocumentsFromFolder(deletedFolderId: String, targetFolderId: String?) {
        flushPendingSaves()
        var changed = false
        withContext(storeDispatcher) {
            mutex.withLock {
                val matchingIds = summaries.value.filter { it.folderId == deletedFolderId }.map { it.id }
                for (docId in matchingIds) {
                    runCatching {
                        val f = file(docId)
                        if (!f.exists()) return@runCatching
                        val existing = loadLocked(docId)
                        if (existing.folderId == deletedFolderId) {
                            saveLocked(
                                existing.copy(
                                    folderId = targetFolderId,
                                    revision = UUID.randomUUID().toString(),
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            changed = true
                        }
                    }
                }
            }
        }
        if (changed) onChanged()
    }
    suspend fun restoreDocument(id: String, validFolderIds: Set<String>? = null) {
        updateDocument(id, notify = false, notifyHistory = true) { existing ->
            if (!existing.deleted) return@updateDocument null
            val safeFolderId = if (validFolderIds != null && existing.folderId != null && existing.folderId !in validFolderIds) {
                null
            } else {
                existing.folderId
            }
            existing.copy(
                deleted = false,
                folderId = safeFolderId,
                revision = UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        }
    }
    suspend fun referencedAttachmentsExcluding(excludedDocIds: Set<String>): Set<String>? = withContext(storeDispatcher) {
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
    ) {
        flushPendingSaves()
        withContext(storeDispatcher) {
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
            synchronized(syncPrefsLock) {
                syncPrefs.edit().remove("base-$id").remove("history-$id").commit()
            }
            if (targetFile.exists()) AtomicFile(targetFile).delete()
            summaries.value = summaries.value.filterNot { it.id == id }
            indexScope.launch {
                indexMutex.withLock {
                    index.value = indexBuilder.remove(id)
                }
            }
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
        }
        if (notify) onHistoryChanged()
    }
    suspend fun emptyTrash() {
        val trashedIds = summaries.value.filter { it.deleted }.map { it.id }
        if (trashedIds.isEmpty()) return
        for (id in trashedIds) deleteDocumentPermanently(id, notify = false)
        onHistoryChanged()
    }
    /** Blocks until every queued [enqueueSave] has finished writing to disk. */
    suspend fun flushPendingSaves() {
        saveQueue.flush()
        withContext(storeDispatcher) { }
    }
    /** Runs outside the UI lifecycle, so leaving a tab cannot cancel its last local save. */
    fun enqueueSave(doc: TextDocument, onSaved: (() -> Unit)? = null) {
        saveQueue.enqueue(
            onError = { e -> error.value = "Could not save document: ${e.message}" }
        ) {
            saveInternal(doc, notify = true)
            onSaved?.invoke()
        }
    }
    suspend fun refresh() = withContext(storeDispatcher) {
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
            indexScope.launch {
                indexMutex.withLock {
                    index.value = indexBuilder.replaceAll(loadedDocs)
                }
            }
            loaded.value = true
        }
    }
    suspend fun importImage(uri: Uri): String = withContext(Dispatchers.IO) {
        // Decode at a bounded size; never retain a camera-resolution bitmap in the editor.
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                android.media.ExifInterface(stream).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL
                )
            } ?: android.media.ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)

        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported image" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
        val decoded = context.contentResolver.openInputStream(uri)!!.use {
            android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Cannot decode image")
        val bitmap = applyExifOrientation(decoded, orientation)
        val name = "${UUID.randomUUID()}.jpg"
        val dest = attachment(name)
        val temp = File(attachments, "$name.tmp")
        try {
            temp.outputStream().use {
                require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 84, it))
            }
            check(temp.renameTo(dest)) { "Could not save image attachment" }
        } catch (e: Throwable) {
            runCatching { temp.delete() }
            runCatching { dest.delete() }
            throw e
        } finally {
            bitmap.recycle()
        }
        name
    }

    private fun applyExifOrientation(
        source: android.graphics.Bitmap,
        orientation: Int
    ): android.graphics.Bitmap {
        val matrix = android.graphics.Matrix()
        when (orientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        return try {
            val rotated = android.graphics.Bitmap.createBitmap(
                source, 0, 0, source.width, source.height, matrix, true
            )
            if (rotated !== source) source.recycle()
            rotated
        } catch (_: Throwable) {
            source
        }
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
        val tmp = File(thumb.parentFile, "${thumb.name}.${UUID.randomUUID()}.tmp")
        var bitmap: android.graphics.Bitmap? = null
        try {
            android.os.ParcelFileDescriptor.open(source, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@withContext null
                    renderer.openPage(0).use { page ->
                        val maxW = 360f
                        val maxH = 720f
                        val scale = minOf(
                            maxW / page.width.coerceAtLeast(1),
                            maxH / page.height.coerceAtLeast(1),
                            2f
                        )
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                        val bmp = bitmap!!
                        val canvas = android.graphics.Canvas(bmp)
                        canvas.drawColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        tmp.outputStream().use { out ->
                            if (!bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)) {
                                return@withContext null
                            }
                        }
                    }
                }
            }
            if (tmp.exists() && tmp.length() > 0L && tmp.renameTo(thumb)) {
                thumb.takeIf { it.exists() && it.length() > 0L }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            bitmap?.recycle()
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }
}

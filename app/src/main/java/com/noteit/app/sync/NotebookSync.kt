package com.noteit.app.sync

import android.content.Context
import android.util.Base64
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.SyncStatus
import com.noteit.app.pdf.PdfPageCache
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.PushbackInputStream
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One account, one scan. Checkpoints stop expensive work at notebook/page boundaries. */
internal class NotebookSync(
    private val context: Context,
    private val repository: NoteRepository,
    private val apiClient: GoogleDriveApiClient,
    private val pdfPageCache: PdfPageCache,
    private val token: String,
    private val canApply: () -> Boolean
) {
    private val json = PageContentSerializer.json
    private val pendingPrefs by lazy {
        context.getSharedPreferences("notebook_sync_pending", Context.MODE_PRIVATE)
    }
    private fun pendingUploads(id: String): Set<String> =
        PendingUploadHistory.parse(pendingPrefs.getString("pending-$id", null))
    private fun recordPendingUpload(id: String, fingerprint: NotebookFingerprint) {
        val key = "pending-$id"
        val updated = PendingUploadHistory.append(pendingPrefs.getString(key, null), fingerprint.digest())
        pendingPrefs.edit().putString(key, updated).commit()
    }
    private fun clearPendingUploads(id: String) {
        pendingPrefs.edit().remove("pending-$id").commit()
    }
    private fun checkpoint() = check(canApply()) { "Notebook sync deferred while editing." }
    val uploaded = mutableSetOf<String>()
    val missing = mutableListOf<String>()
    val unresolvedIds = mutableSetOf<String>()
    var recovered = 0
    var conflicts = 0
    private var states = emptyMap<String, NotebookState>()
    private var sources = emptyMap<Pair<String?, String>, RemoteDriveItem>()
    private var remoteById = emptyMap<String, List<RemoteDriveItem>>()

    suspend fun reconcileHistory(items: List<RemoteDriveItem>) {
        checkpoint()
        val events = NotebookHistory.reconcile(repository.notebookEvents(), items) { event ->
            checkpoint()
            apiClient.uploadAppDataFile(token, null, NotebookHistory.name(event), "application/json",
                "{}".toByteArray(), mapOf("noteit_id" to event.notebookId, "noteit_kind" to NotebookHistory.KIND))
        }
        recovered = repository.applyHistory(events, canApply)
        states = events.groupBy { it.notebookId }.mapValues { NotebookHistory.state(it.value) }
        remoteById = DriveSyncPlanner.filterRemoteAppDataNotebooks(items).groupBy {
            it.noteItId ?: it.name.removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
        }
        val pdfs = items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF }
        sources = pdfs.associateBy { it.noteItId to it.name }
        val pdfsById = pdfs.groupBy { it.noteItId }
        val locals = repository.getAllNotebooksIncludingDeleted().associateBy { it.id }
        // Only a published terminal event permits removal. Repeat on every scan, including
        // after a legacy client re-uploads a stale copy or a previous cleanup failed.
        for ((id, state) in states) {
            if (state != NotebookState.PURGED) continue
            checkpoint()
            (remoteById[id].orEmpty() + pdfsById[id].orEmpty()).forEach {
                apiClient.deleteFilePermanently(token, it.id)
            }
            if (id in locals) repository.deletePermanently(id)
            clearPendingUploads(id)
        }
    }

    val hasPurges get() = NotebookState.PURGED in states.values

    suspend fun cleanVisibleBackups(items: List<RemoteDriveItem>) {
        items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_PDF_BACKUP &&
            states[it.noteItId] == NotebookState.PURGED }.forEach {
            checkpoint()
            apiClient.trashFile(token, it.id)
        }
    }

    // Keep legacy originals until an independent migration can verify their replacements.
    suspend fun importLegacy(items: List<RemoteDriveItem>) {
        val legacy = items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF }
        for (item in items) {
            if (item.trashed || !item.name.endsWith(DriveSyncPlanner.NOTEBOOK_SUFFIX) ||
                item.name in setOf(DriveSyncPlanner.PEN_PRESETS_FILE, DriveSyncPlanner.SYNCED_BLOCKS_FILE)) continue
            checkpoint()
            val bundle = read(item)
            if (bundle.id in remoteById || bundle.id in states || repository.getNotebookById(bundle.id) != null) continue
            restoreAssets(bundle, legacy.associateBy { it.noteItId to it.name })
            apply(null, item, bundle, legacy = true)
        }
    }

    suspend fun reconcileContent(progress: (Int, Int) -> Unit): Int {
        val local = repository.getAllNotebooksIncludingDeleted().associateBy { it.id }
        val ids = local.keys + remoteById.keys
        val populated = repository.notebookIdsWithPages()
        var count = 0
        for ((index, id) in ids.withIndex()) {
            checkpoint()
            val nb = local[id]
            val state = states[id] ?: NotebookState.ACTIVE
            if (state == NotebookState.PURGED || nb?.syncStatus == NoteRepository.RECOVERY) continue
            if (nb != null && nb.isDeleted != (state == NotebookState.TRASHED)) continue // new local event
            val candidates = remoteById[id].orEmpty()
            val remote = candidates.maxWithOrNull(compareBy({ it.modifiedTimeMs }, { it.id }))
            if (candidates.size > 1) {
                // Never let an arbitrary duplicate overwrite another copy.
                unresolvedIds.add(id)
                missing.add("${nb?.title ?: id} (multiple Drive copies)")
                continue
            }
            val action = DriveSyncPlanner.contentAction(nb, remote, state, nb != null && id !in populated)
            if (action == ContentAction.SKIP) continue
            progress(index + 1, ids.size)
            when (action) {
                ContentAction.MISSING -> {
                    unresolvedIds.add(id)
                    missing.add(nb!!.title)
                    continue
                }
                ContentAction.DOWNLOAD -> {
                    val bundle = read(remote!!)
                    check(bundle.id == id)
                    restoreAssets(bundle)
                    apply(nb, remote, bundle)
                }
                ContentAction.UPLOAD -> upload(nb!!, buildBundle(nb), remote)
                ContentAction.COMPARE -> compare(nb!!, remote!!)
                ContentAction.SKIP -> continue
            }
            count++
        }
        return count
    }

    private suspend fun compare(nb: NotebookEntity, remote: RemoteDriveItem) {
        val other = read(remote)
        check(other.id == nb.id)
        val local = buildBundle(nb)
        val left = NotebookFingerprint.of(local)
        val right = NotebookFingerprint.of(other)
        val base = repository.notebookBase(nb.id)?.let { json.decodeFromString<NotebookFingerprint>(it) }
        when (resolveCompare(left, right, base, pendingUploads(nb.id))) {
            CompareResolution.ACKNOWLEDGE_EQUAL -> {
                acknowledge(nb, remote, right, nb.driveSourcePdfFileId)
                checkpoint()
            }
            CompareResolution.UPLOAD_LOCAL -> upload(nb, local, remote)
            CompareResolution.APPLY_REMOTE -> {
                restoreAssets(other)
                apply(nb, remote, other)
            }
            CompareResolution.MERGE_OR_CONFLICT -> {
                val merged = base?.let { mergeIndependentPages(it, local, other, left, right) }
                restoreAssets(other)
                if (merged != null) {
                    upload(nb, merged, remote, replaceLocal = true)
                } else {
                    apply(nb, remote, other, conflict = true)
                    if (nb.isDeleted) recovered++ else conflicts++
                }
            }
        }
    }

    private suspend fun read(item: RemoteDriveItem): NotebookExportBundle {
        checkpoint()
        val bundle = fetchNotebookBundle(token, item.id)
            ?: error("Could not read ${item.name}. Both versions have been kept.")
        check(item.noteItId == null || item.noteItId == bundle.id)
        check(bundle.schemaVersion == 1 && bundle.pages.isNotEmpty() &&
            bundle.id.isNotBlank() && File(bundle.id).name == bundle.id &&
            bundle.pages.all { it.id.isNotBlank() && File(it.id).name == it.id } &&
            bundle.pages.map { it.id }.distinct().size == bundle.pages.size &&
            bundle.pages.map { it.pageIndex }.sorted() == bundle.pages.indices.toList()) {
            "Invalid or incompatible notebook. Both versions have been kept."
        }
        return bundle
    }

    private suspend fun buildBundle(notebook: NotebookEntity): NotebookExportBundle {
        val pages = repository.getPages(notebook.id)
        check(pages.isNotEmpty())
        val embeddedImages = mutableMapOf<String, String>()
        val pageBundles = pages.sortedBy { it.pageIndex }.map { p ->
            checkpoint()
            val content = PageContentSerializer.decodeOrNull(p.contentJson)
                ?: error("Could not read page ${p.pageIndex + 1}. Sync stopped to protect the stored copy.")
            content.images.forEach { img ->
                val file = repository.imageFile(img.fileName)
                check(file.isFile && file.length() > 0) { "Missing image in ${notebook.title}" }
                if (!embeddedImages.containsKey(img.fileName)) {
                    embeddedImages[img.fileName] = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                }
            }
            PageExportBundle(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                content = content,
                updatedAt = p.updatedAt
            )
        }

        return NotebookExportBundle(
            id = notebook.id,
            title = notebook.title,
            folderId = notebook.folderId,
            coverColorHex = notebook.coverColorHex,
            coverStyle = notebook.coverStyle,
            defaultTemplate = notebook.defaultTemplate,
            defaultPaperColorHex = notebook.defaultPaperColorHex,
            isFavorite = notebook.isFavorite,
            hasPdfBackground = notebook.pdfFileName != null || pages.any { it.pdfFileName != null },
            pdfFileName = notebook.pdfFileName,
            createdAt = notebook.createdAt,
            updatedAt = notebook.updatedAt,
            pages = pageBundles,
            embeddedImagesBase64 = embeddedImages,
            isDatabaseNotebook = notebook.isDatabaseNotebook
        )

    }

    private fun pdfNames(bundle: NotebookExportBundle) =
        (listOfNotNull(bundle.pdfFileName) + bundle.pages.mapNotNull { it.pdfFileName }).distinct()

    private fun driveName(bundle: NotebookExportBundle, name: String) =
        if (name == bundle.pdfFileName) "${bundle.id}.source.pdf" else name

    private suspend fun upload(
        notebook: NotebookEntity, bundle: NotebookExportBundle, existing: RemoteDriveItem?, replaceLocal: Boolean = false
    ) {
        var mainPdf: String? = null
        for (name in pdfNames(bundle)) {
            checkpoint()
            val key = driveName(bundle, name)
            val file = repository.pdfFile(name)
            val asset = sources[bundle.id to key] ?: run {
                check(file.isFile && file.length() > 0) { "Missing source PDF in ${bundle.title}" }
                apiClient.uploadAppDataFileFromFile(token, null, key, DriveSyncPlanner.MIME_PDF, file,
                    mapOf("noteit_id" to bundle.id, "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF), canContinue = canApply)
            }
            if (name == bundle.pdfFileName) mainPdf = asset.id
        }
        val fingerprints = NotebookFingerprint.of(bundle)
        checkpoint()
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpGz = File(syncTmpDir, "${notebook.id}_${System.currentTimeMillis()}.noteit.gz")
        val uploaded = try {
            @OptIn(ExperimentalSerializationApi::class)
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(tmpGz))).use { gz ->
                PageContentSerializer.json.encodeToStream(bundle, gz)
                gz.finish()
            }
            checkpoint()
            check(repository.getNotebookById(notebook.id)?.localRevision == notebook.localRevision) {
                "Notebook changed during sync. Changes remain pending."
            }
            if (!replaceLocal) recordPendingUpload(notebook.id, fingerprints)
            apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = existing?.id,
                expectedRevision = existing?.revision,
                canContinue = canApply,
                name = "${notebook.id}${DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX}",
                mimeType = "application/gzip",
                file = tmpGz,
                appProperties = mapOf(
                    "noteit_id" to notebook.id,
                    "noteit_kind" to "notebook"
                )
            )
        } finally {
            tmpGz.delete()
        }

        if (replaceLocal) {
            apply(notebook, uploadedItem = uploaded, bundle = bundle)
            this.uploaded.add(notebook.id)
        } else {
            acknowledge(notebook, uploaded, fingerprints, mainPdf)
            this.uploaded.add(notebook.id)
            checkpoint()
        }
    }

    private suspend fun acknowledge(nb: NotebookEntity, item: RemoteDriveItem, base: NotebookFingerprint, source: String?) {
        repository.acknowledgeUpload(
            expected = nb,
            driveFileId = item.id,
            remoteRevision = item.revision,
            driveSourcePdfFileId = source,
            lastSyncedAt = item.modifiedTimeMs,
            fingerprints = json.encodeToString(base)
        )
        clearPendingUploads(nb.id)
    }

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun fetchNotebookBundle(token: String, fileId: String): NotebookExportBundle? {
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpFile = File(syncTmpDir, "dl_${fileId}_${System.currentTimeMillis()}.noteit.gz")
        return try {
            val downloaded = apiClient.downloadFileToFile(token, fileId, tmpFile, canApply)
            if (!downloaded || tmpFile.length() == 0L) return null
            runCatching {
                PushbackInputStream(BufferedInputStream(FileInputStream(tmpFile)), 2).use { pbis ->
                    val magic = ByteArray(2)
                    val read = pbis.read(magic)
                    if (read > 0) pbis.unread(magic, 0, read)
                    val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
                    if (isGzip) {
                        GZIPInputStream(pbis).use { gz ->
                            PageContentSerializer.json.decodeFromStream<NotebookExportBundle>(gz)
                        }
                    } else {
                        PageContentSerializer.json.decodeFromStream<NotebookExportBundle>(pbis)
                    }
                }
            }.getOrNull()
        } finally {
            tmpFile.delete()
        }
    }

    private suspend fun restoreAssets(
        bundle: NotebookExportBundle, assets: Map<Pair<String?, String>, RemoteDriveItem> = sources
    ) {
        for (name in bundle.pages.flatMap { it.content.images }.map { it.fileName }.distinct()) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val out = repository.imageFile(name)
            if (out.length() == 0L) {
                val data = bundle.embeddedImagesBase64[name] ?: error("Missing image in ${bundle.title}")
                val tmp = File.createTempFile("image", ".part", repository.imageDir)
                try {
                    tmp.writeBytes(Base64.decode(data, Base64.NO_WRAP))
                    check(tmp.length() > 0 && tmp.renameTo(out))
                } finally {
                    tmp.delete()
                }
            }
        }
        for (name in pdfNames(bundle)) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val file = repository.pdfFile(name)
            if (file.length() > 0) continue
            val pdf = assets[bundle.id to driveName(bundle, name)] ?: error("Missing PDF in ${bundle.title}")
            pdfPageCache.evictNotebook(name)
            check(apiClient.downloadFileToFile(token, pdf.id, file, canApply) && file.length() > 0)
        }
    }

    private suspend fun apply(
        expected: NotebookEntity?, uploadedItem: RemoteDriveItem, bundle: NotebookExportBundle,
        conflict: Boolean = false, legacy: Boolean = false
    ) {
        checkpoint()
        val now = System.currentTimeMillis()
        val remote = uploadedItem
        val sourcePdfRemoteId = sources[bundle.id to "${bundle.id}.source.pdf"]?.id
        val notebookEntity = NotebookEntity(
            id = bundle.id,
            title = bundle.title,
            folderId = bundle.folderId,
            coverColorHex = bundle.coverColorHex,
            coverStyle = bundle.coverStyle,
            defaultTemplate = bundle.defaultTemplate,
            defaultPaperColorHex = bundle.defaultPaperColorHex,
            pdfFileName = bundle.pdfFileName,
            pageCount = bundle.pages.size.coerceAtLeast(1),
            isFavorite = bundle.isFavorite,
            isDeleted = states[bundle.id] == NotebookState.TRASHED,
            isDatabaseNotebook = bundle.isDatabaseNotebook,
            driveFileId = if (legacy) null else remote.id,
            remoteRevision = if (legacy) null else remote.revision,
            drivePdfFileId = expected?.drivePdfFileId,
            driveSourcePdfFileId = sourcePdfRemoteId,
            syncStatus = if (legacy) SyncStatus.DIRTY.name else SyncStatus.SYNCED.name,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            lastOpenedAt = now,
            lastSyncedAt = if (legacy) 0L else remote.modifiedTimeMs
        )
        val pageEntities = bundle.pages.map { p ->
            checkpoint()
            PageEntity(
                id = p.id,
                notebookId = bundle.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                pdfFileName = p.pdfFileName,
                pdfPageIndex = p.pdfPageIndex,
                contentJson = PageContentStorage.stage(PageContentSerializer.encode(p.content)),
                strokeCount = p.content.strokes.size,
                updatedAt = p.updatedAt
            )
        }
        repository.commitSync(expected, notebookEntity, json.encodeToString(NotebookFingerprint.of(bundle)),
            pageEntities, conflict, canApply)
        clearPendingUploads(bundle.id)
    }
}

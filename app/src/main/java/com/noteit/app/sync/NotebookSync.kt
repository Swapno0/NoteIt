package com.noteit.app.sync

import android.content.Context
import android.util.Base64
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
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
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One account, one scan. Uses v2 manifests + per-page `.nbin.gz` delta blobs + separate Drive images. */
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
    private val remotePageBlobs = mutableMapOf<String, MutableMap<String, RemoteDriveItem>>()
    private val remoteImageBlobs = mutableMapOf<String, MutableMap<String, RemoteDriveItem>>()

    private data class LocalManifestScan(
        val manifest: NotebookManifestV2,
        val pagesById: Map<String, PageEntity>,
        val imagesByPageId: Map<String, Set<String>>
    )

    suspend fun reconcileHistory(items: List<RemoteDriveItem>) {
        checkpoint()
        val events = NotebookHistory.reconcile(repository.notebookEvents(), items) { event ->
            checkpoint()
            apiClient.uploadAppDataFile(
                token, null, NotebookHistory.name(event), "application/json",
                "{}".toByteArray(), mapOf("noteit_id" to event.notebookId, "noteit_kind" to NotebookHistory.KIND)
            )
        }
        recovered = repository.applyHistory(events, canApply)
        states = events.groupBy { it.notebookId }.mapValues { NotebookHistory.state(it.value) }
        remoteById = DriveSyncPlanner.filterRemoteAppDataNotebooks(items).groupBy { item ->
            item.noteItId ?: item.name
                .removeSuffix(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)
                .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
        }
        val pdfs = items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF }
        sources = pdfs.associateBy { it.noteItId to it.name }
        val pdfsById = pdfs.groupBy { it.noteItId }

        remotePageBlobs.clear()
        remoteImageBlobs.clear()
        for (item in items) {
            if (item.trashed) continue
            val nbId = item.noteItId ?: continue
            when (item.itemKind) {
                DriveSyncPlanner.KIND_NOTEBOOK_PAGE ->
                    remotePageBlobs.getOrPut(nbId) { mutableMapOf() }[item.name] = item
                DriveSyncPlanner.KIND_NOTEBOOK_IMAGE ->
                    remoteImageBlobs.getOrPut(nbId) { mutableMapOf() }[item.name] = item
            }
        }

        val locals = repository.getAllNotebooksIncludingDeleted().associateBy { it.id }
        // Only a published terminal event permits removal. Repeat on every scan, including
        // after a legacy client re-uploads a stale copy or a previous cleanup failed.
        for ((id, state) in states) {
            if (state != NotebookState.PURGED) continue
            checkpoint()
            val blobsToPurge = remoteById[id].orEmpty() +
                pdfsById[id].orEmpty() +
                remotePageBlobs[id]?.values.orEmpty() +
                remoteImageBlobs[id]?.values.orEmpty()
            blobsToPurge.forEach {
                apiClient.deleteFilePermanently(token, it.id)
            }
            remotePageBlobs.remove(id)
            remoteImageBlobs.remove(id)
            if (id in locals) repository.deletePermanently(id)
            clearPendingUploads(id)
        }
    }

    val hasPurges get() = NotebookState.PURGED in states.values

    suspend fun cleanVisibleBackups(items: List<RemoteDriveItem>) {
        items.filter {
            !it.trashed && it.itemKind == DriveSyncPlanner.KIND_PDF_BACKUP &&
                states[it.noteItId] == NotebookState.PURGED
        }.forEach {
            checkpoint()
            apiClient.trashFile(token, it.id)
        }
    }

    // Keep legacy originals until an independent migration can verify their replacements.
    suspend fun importLegacy(items: List<RemoteDriveItem>) {
        val legacy = items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF }
        for (item in items) {
            if (item.trashed || !item.name.endsWith(DriveSyncPlanner.NOTEBOOK_SUFFIX) ||
                item.name in setOf(DriveSyncPlanner.PEN_PRESETS_FILE, DriveSyncPlanner.SYNCED_BLOCKS_FILE)
            ) continue
            checkpoint()
            val bundle = readLegacyV1(item)
            if (bundle.id in remoteById || bundle.id in states || repository.getNotebookById(bundle.id) != null) continue
            restoreLegacyAssets(bundle, legacy.associateBy { it.noteItId to it.name })
            applyLegacyV1(null, item, bundle, legacy = true)
        }
    }

    private fun shortTitle(title: String): String =
        title.trim().ifBlank { "Notebook" }.let { if (it.length > 24) it.take(23) + "…" else it }

    suspend fun reconcileContent(progress: (String) -> Unit): Int {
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
            val selection = selectCanonicalRemoteNotebook(remoteById[id].orEmpty())
            if (selection.hasDuplicateConflict) {
                // Never let an arbitrary duplicate overwrite another copy.
                unresolvedIds.add(id)
                missing.add("${nb?.title ?: id} (multiple Drive copies)")
                continue
            }
            val remote = selection.primary
            val action = DriveSyncPlanner.contentAction(nb, remote, state, nb != null && id !in populated)
            if (action == ContentAction.SKIP) continue
            val label = shortTitle(
                nb?.title ?: remote?.name
                    ?.removeSuffix(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)
                    ?.removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
                    ?: "Notebook"
            )
            progress("Syncing \"$label\" (${index + 1}/${ids.size})…")
            when (action) {
                ContentAction.MISSING -> {
                    unresolvedIds.add(id)
                    missing.add(nb!!.title)
                    continue
                }
                ContentAction.DOWNLOAD -> {
                    if (isV2ManifestItem(remote!!)) {
                        downloadV2(nb, remote, preloadedManifest = null, conflict = false, onStatus = progress)
                    } else {
                        val bundle = readLegacyV1(remote, label, progress)
                        check(bundle.id == id)
                        restoreLegacyAssets(bundle)
                        applyLegacyV1(nb, remote, bundle)
                    }
                }
                ContentAction.UPLOAD -> {
                    val scan = buildLocalManifest(nb!!)
                    val existingManifest = remote?.takeIf(::isV2ManifestItem)
                    val supersededV1 = if (remote != null && !isV2ManifestItem(remote)) {
                        listOf(remote) + selection.supersededV1
                    } else {
                        selection.supersededV1
                    }
                    uploadV2(nb, scan, existingManifest, supersededV1, onStatus = progress)
                }
                ContentAction.COMPARE -> {
                    if (isV2ManifestItem(remote!!)) {
                        compareV2(nb!!, remote, selection.supersededV1, onStatus = progress)
                    } else {
                        compareLegacyV1(nb!!, remote, onStatus = progress)
                    }
                }
                ContentAction.SKIP -> continue
            }
            count++
        }
        return count
    }

    private suspend fun compareV2(
        nb: NotebookEntity,
        remote: RemoteDriveItem,
        supersededV1: List<RemoteDriveItem>,
        onStatus: (String) -> Unit
    ) {
        val remoteManifest = readManifestV2(remote)
        check(remoteManifest.id == nb.id)
        val localScan = buildLocalManifest(nb)
        val left = NotebookFingerprint.of(localScan.manifest)
        val right = NotebookFingerprint.of(remoteManifest)
        val base = repository.notebookBase(nb.id)?.let { json.decodeFromString<NotebookFingerprint>(it) }
        when (resolveCompare(left, right, base, pendingUploads(nb.id))) {
            CompareResolution.ACKNOWLEDGE_EQUAL -> {
                acknowledge(nb, remote, right, nb.driveSourcePdfFileId)
                cleanupOrphansBestEffort(remoteManifest, supersededV1)
                checkpoint()
            }
            CompareResolution.UPLOAD_LOCAL -> {
                uploadV2(nb, localScan, existingManifest = remote, supersededV1 = supersededV1, onStatus = onStatus)
            }
            CompareResolution.APPLY_REMOTE -> {
                downloadV2(nb, remote, preloadedManifest = remoteManifest, conflict = false, onStatus = onStatus)
            }
            CompareResolution.MERGE_OR_CONFLICT -> {
                val merged = base?.let { mergeManifests(it, localScan.manifest, remoteManifest, left, right) }
                if (merged != null) {
                    uploadMergedV2(nb, localScan, remote, remoteManifest, merged, supersededV1, onStatus = onStatus)
                } else {
                    downloadV2(nb, remote, preloadedManifest = remoteManifest, conflict = true, onStatus = onStatus)
                    if (nb.isDeleted) recovered++ else conflicts++
                }
            }
        }
    }

    private suspend fun compareLegacyV1(
        nb: NotebookEntity,
        remote: RemoteDriveItem,
        onStatus: (String) -> Unit
    ) {
        val other = readLegacyV1(remote, shortTitle(nb.title), onStatus)
        check(other.id == nb.id)
        val localScan = buildLocalManifest(nb)
        val left = NotebookFingerprint.of(localScan.manifest)
        val right = NotebookFingerprint.of(other)
        val base = repository.notebookBase(nb.id)?.let { json.decodeFromString<NotebookFingerprint>(it) }
        when (resolveCompare(left, right, base, pendingUploads(nb.id))) {
            CompareResolution.ACKNOWLEDGE_EQUAL -> {
                acknowledge(nb, remote, right, nb.driveSourcePdfFileId)
                checkpoint()
            }
            CompareResolution.UPLOAD_LOCAL -> {
                uploadV2(nb, localScan, existingManifest = null, supersededV1 = listOf(remote), onStatus = onStatus)
            }
            CompareResolution.APPLY_REMOTE -> {
                restoreLegacyAssets(other)
                applyLegacyV1(nb, remote, other)
            }
            CompareResolution.MERGE_OR_CONFLICT -> {
                val localBundle = buildLegacyBundleFromLocal(nb)
                val merged = base?.let { mergeIndependentPages(it, localBundle, other, left, right) }
                restoreLegacyAssets(other)
                if (merged != null) {
                    uploadMergedFromLegacyBundle(nb, merged, supersededV1 = listOf(remote), onStatus = onStatus)
                } else {
                    applyLegacyV1(nb, remote, other, conflict = true)
                    if (nb.isDeleted) recovered++ else conflicts++
                }
            }
        }
    }

    /**
     * Streams local pages one at a time to compute hashes, blob names, and referenced images
     * without holding the whole notebook's stroke payloads or Base64 photos in ART heap.
     */
    private suspend fun buildLocalManifest(notebook: NotebookEntity): LocalManifestScan {
        val pages = repository.getPages(notebook.id).sortedBy { it.pageIndex }
        check(pages.isNotEmpty())
        val allImages = linkedSetOf<String>()
        val imagesByPageId = mutableMapOf<String, Set<String>>()
        val pagesById = pages.associateBy { it.id }

        val entries = pages.map { p ->
            checkpoint()
            val content = PageContentSerializer.decodeOrNull(p.contentJson)
                ?: error("Could not read page ${p.pageIndex + 1}. Sync stopped to protect the stored copy.")
            val pageImages = content.images.mapTo(linkedSetOf()) { it.fileName }
            for (imgName in pageImages) {
                require(imgName.isNotBlank() && File(imgName).name == imgName)
                val file = repository.imageFile(imgName)
                check(file.isFile && file.length() > 0L) { "Missing image in ${notebook.title}" }
            }
            allImages.addAll(pageImages)
            imagesByPageId[p.id] = pageImages
            val hash = NotebookFingerprint.pageHash(
                PageExportBundle(
                    id = p.id,
                    pageIndex = p.pageIndex,
                    widthPt = p.widthPt,
                    heightPt = p.heightPt,
                    template = p.template,
                    paperColorHex = p.paperColorHex,
                    pdfPageIndex = p.pdfPageIndex,
                    pdfFileName = p.pdfFileName,
                    content = content,
                    updatedAt = 0L,
                    bookmarkLabel = p.bookmarkLabel,
                    bookmarkColorHex = p.bookmarkColorHex
                )
            )
            PageManifestEntry(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                updatedAt = p.updatedAt,
                pageHash = hash,
                pageBlobName = NotebookFingerprint.pageBlobName(notebook.id, p.id, hash)
            )
        }

        val manifest = NotebookManifestV2(
            schemaVersion = 2,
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
            isDatabaseNotebook = notebook.isDatabaseNotebook,
            pages = entries,
            images = allImages.toList()
        )
        return LocalManifestScan(manifest, pagesById, imagesByPageId)
    }

    private suspend fun buildLegacyBundleFromLocal(notebook: NotebookEntity): NotebookExportBundle {
        // Used only when merging against an old pre-v2 Drive copy.
        val pages = repository.getPages(notebook.id).sortedBy { it.pageIndex }
        val pageBundles = pages.map { p ->
            val content = PageContentSerializer.decodeOrNull(p.contentJson)
                ?: error("Could not read page ${p.pageIndex + 1}. Sync stopped to protect the stored copy.")
            PageExportBundle(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                content = content,
                updatedAt = p.updatedAt,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex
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
            embeddedImagesBase64 = emptyMap(),
            isDatabaseNotebook = notebook.isDatabaseNotebook
        )
    }

    private fun pdfNames(pdfFileName: String?, pages: List<PageManifestEntry>): List<String> =
        (listOfNotNull(pdfFileName) + pages.mapNotNull { it.pdfFileName }).distinct()

    private fun pdfNames(bundle: NotebookExportBundle): List<String> =
        (listOfNotNull(bundle.pdfFileName) + bundle.pages.mapNotNull { it.pdfFileName }).distinct()

    private fun drivePdfName(notebookId: String, mainPdfName: String?, name: String): String =
        if (name == mainPdfName) "$notebookId.source.pdf" else name

    private fun imageMimeType(fileName: String): String = when {
        fileName.endsWith(".png", ignoreCase = true) -> "image/png"
        fileName.endsWith(".webp", ignoreCase = true) -> "image/webp"
        fileName.endsWith(".jpg", ignoreCase = true) || fileName.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
        else -> "application/octet-stream"
    }

    private suspend fun uploadMissingPdfs(
        notebookId: String,
        notebookTitle: String,
        mainPdfName: String?,
        pages: List<PageManifestEntry>,
        onStatus: ((String) -> Unit)? = null
    ): String? {
        var mainPdfId: String? = null
        val sourceMap = sources.toMutableMap()
        val label = shortTitle(notebookTitle)
        for (name in pdfNames(mainPdfName, pages)) {
            checkpoint()
            val key = drivePdfName(notebookId, mainPdfName, name)
            val file = repository.pdfFile(name)
            val asset = sourceMap[notebookId to key] ?: run {
                check(file.isFile && file.length() > 0L) { "Missing source PDF in $notebookTitle" }
                onStatus?.invoke("Uploading PDF for \"$label\"…")
                apiClient.uploadAppDataFileFromFile(
                    token = token,
                    existingFileId = null,
                    name = key,
                    mimeType = DriveSyncPlanner.MIME_PDF,
                    file = file,
                    appProperties = mapOf("noteit_id" to notebookId, "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF),
                    canContinue = canApply
                ).also {
                    sourceMap[notebookId to key] = it
                    sources = sourceMap
                }
            }
            if (name == mainPdfName) mainPdfId = asset.id
        }
        return mainPdfId
    }

    private suspend fun uploadMissingImages(
        notebookId: String,
        notebookTitle: String,
        imageNames: Collection<String>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val existingMap = remoteImageBlobs.getOrPut(notebookId) { mutableMapOf() }
        val toUpload = computeImagesToUpload(notebookId, imageNames, existingMap.keys)
        val label = shortTitle(notebookTitle)
        for ((idx, name) in toUpload.withIndex()) {
            checkpoint()
            onStatus?.invoke("Uploading photos for \"$label\" (${idx + 1}/${toUpload.size})…")
            require(name.isNotBlank() && File(name).name == name)
            val file = repository.imageFile(name)
            check(file.isFile && file.length() > 0L) { "Missing image in $notebookTitle" }
            val blobName = NotebookFingerprint.imageBlobName(notebookId, name)
            val uploaded = apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = null,
                name = blobName,
                mimeType = imageMimeType(name),
                file = file,
                appProperties = mapOf(
                    "noteit_id" to notebookId,
                    "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_IMAGE
                ),
                canContinue = canApply
            )
            existingMap[blobName] = uploaded
        }
    }

    private suspend fun uploadPageBlobFromContent(
        notebookId: String,
        entry: PageManifestEntry,
        content: PageContent
    ) {
        val existingMap = remotePageBlobs.getOrPut(notebookId) { mutableMapOf() }
        if (entry.pageBlobName in existingMap) return
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpGz = File(syncTmpDir, "${entry.pageBlobName}.${System.nanoTime()}.tmp")
        try {
            PageContentStorage.writeAtomically(tmpGz) { out ->
                GZIPOutputStream(BufferedOutputStream(out)).use { gz ->
                    PageBinaryCache.writeContentToStream(gz, content)
                    gz.finish()
                }
            }
            checkpoint()
            val uploaded = apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = null,
                name = entry.pageBlobName,
                mimeType = "application/gzip",
                file = tmpGz,
                appProperties = mapOf(
                    "noteit_id" to notebookId,
                    "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_PAGE
                ),
                canContinue = canApply
            )
            existingMap[entry.pageBlobName] = uploaded
        } finally {
            tmpGz.delete()
        }
    }

    private suspend fun uploadManifestFile(
        notebook: NotebookEntity,
        manifest: NotebookManifestV2,
        existingManifest: RemoteDriveItem?,
        recordPending: Boolean
    ): RemoteDriveItem {
        val fingerprints = NotebookFingerprint.of(manifest)
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpGz = File(syncTmpDir, "${notebook.id}_${System.nanoTime()}.manifest.gz")
        return try {
            @OptIn(ExperimentalSerializationApi::class)
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(tmpGz))).use { gz ->
                json.encodeToStream(manifest, gz)
                gz.finish()
            }
            checkpoint()
            check(repository.getNotebookById(notebook.id)?.localRevision == notebook.localRevision) {
                "Notebook changed during sync. Changes remain pending."
            }
            if (recordPending) recordPendingUpload(notebook.id, fingerprints)
            apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = existingManifest?.id,
                expectedRevision = existingManifest?.revision,
                canContinue = canApply,
                name = "${notebook.id}${DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX}",
                mimeType = "application/gzip",
                file = tmpGz,
                appProperties = mapOf(
                    "noteit_id" to notebook.id,
                    "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST
                )
            )
        } finally {
            tmpGz.delete()
        }
    }

    private suspend fun uploadV2(
        notebook: NotebookEntity,
        scan: LocalManifestScan,
        existingManifest: RemoteDriveItem?,
        supersededV1: List<RemoteDriveItem>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val manifest = scan.manifest
        val label = shortTitle(notebook.title)
        // 1. Upload missing PDFs
        val mainPdfId = uploadMissingPdfs(notebook.id, notebook.title, manifest.pdfFileName, manifest.pages, onStatus)
        // 2. Upload missing images directly from disk (zero Base64)
        uploadMissingImages(notebook.id, notebook.title, manifest.images, onStatus)
        // 3. Upload only missing/changed per-page `.nbin.gz` blobs (1 page in RAM at a time)
        val existingPages = remotePageBlobs.getOrPut(notebook.id) { mutableMapOf() }
        val missingPages = computePagesToUpload(manifest, existingPages.keys)
        for ((idx, entry) in missingPages.withIndex()) {
            checkpoint()
            if (missingPages.size > 1) {
                onStatus?.invoke("Uploading \"$label\" — page ${idx + 1}/${missingPages.size}…")
            }
            val pageEntity = scan.pagesById.getValue(entry.id)
            val content = PageContentSerializer.decodeOrNull(pageEntity.contentJson)
                ?: error("Could not read page ${entry.pageIndex + 1}. Sync stopped to protect the stored copy.")
            uploadPageBlobFromContent(notebook.id, entry, content)
        }
        // 4. Upload manifest LAST
        val uploadedManifest = uploadManifestFile(notebook, manifest, existingManifest, recordPending = true)
        val fingerprints = NotebookFingerprint.of(manifest)
        acknowledge(notebook, uploadedManifest, fingerprints, mainPdfId)
        this.uploaded.add(notebook.id)
        cleanupOrphansBestEffort(manifest, supersededV1)
        checkpoint()
    }

    private suspend fun uploadMergedV2(
        notebook: NotebookEntity,
        localScan: LocalManifestScan,
        remoteItem: RemoteDriveItem,
        remoteManifest: NotebookManifestV2,
        merged: NotebookManifestV2,
        supersededV1: List<RemoteDriveItem>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val label = shortTitle(notebook.title)
        val localEntryById = localScan.manifest.pages.associateBy { it.id }
        val mergedPageEntities = ArrayList<PageEntity>(merged.pages.size)
        val finalImages = linkedSetOf<String>()
        val pagesToUpload = mutableListOf<Pair<PageManifestEntry, PageContent>>()

        for (entry in merged.pages) {
            checkpoint()
            val localEntry = localEntryById[entry.id]
            val fromLocal = localEntry != null && localEntry.pageHash == entry.pageHash
            if (fromLocal) {
                val localEntity = localScan.pagesById.getValue(entry.id)
                val content = PageContentSerializer.decodeOrNull(localEntity.contentJson)
                    ?: error("Could not read page ${entry.pageIndex + 1}. Sync stopped to protect the stored copy.")
                finalImages.addAll(localScan.imagesByPageId[entry.id].orEmpty())
                pagesToUpload.add(entry to content)
                mergedPageEntities.add(
                    PageEntity(
                        id = entry.id,
                        notebookId = merged.id,
                        pageIndex = entry.pageIndex,
                        widthPt = entry.widthPt,
                        heightPt = entry.heightPt,
                        template = entry.template,
                        paperColorHex = entry.paperColorHex,
                        bookmarkLabel = entry.bookmarkLabel,
                        bookmarkColorHex = entry.bookmarkColorHex,
                        pdfFileName = entry.pdfFileName,
                        pdfPageIndex = entry.pdfPageIndex,
                        contentJson = PageContentStorage.stageBinary(content),
                        strokeCount = content.strokes.size,
                        updatedAt = entry.updatedAt
                    )
                )
            } else {
                val (content, stagedRef) = downloadAndVerifyPageBlob(merged.id, entry)
                finalImages.addAll(content.images.map { it.fileName })
                mergedPageEntities.add(
                    PageEntity(
                        id = entry.id,
                        notebookId = merged.id,
                        pageIndex = entry.pageIndex,
                        widthPt = entry.widthPt,
                        heightPt = entry.heightPt,
                        template = entry.template,
                        paperColorHex = entry.paperColorHex,
                        bookmarkLabel = entry.bookmarkLabel,
                        bookmarkColorHex = entry.bookmarkColorHex,
                        pdfFileName = entry.pdfFileName,
                        pdfPageIndex = entry.pdfPageIndex,
                        contentJson = stagedRef,
                        strokeCount = content.strokes.size,
                        updatedAt = entry.updatedAt
                    )
                )
            }
        }

        // Ensure all referenced PDFs and images exist locally & remotely
        restorePdfs(merged.id, merged.title, merged.pdfFileName, merged.pages)
        val mainPdfId = uploadMissingPdfs(merged.id, merged.title, merged.pdfFileName, merged.pages, onStatus)
        // Download any remote-only images needed locally before uploading local-only images
        restoreImagesV2(merged.id, merged.title, finalImages, failIfMissingRemote = false)
        uploadMissingImages(merged.id, merged.title, finalImages, onStatus)

        val existingPages = remotePageBlobs.getOrPut(merged.id) { mutableMapOf() }
        val pendingPages = pagesToUpload.filter { it.first.pageBlobName !in existingPages }
        for ((idx, pair) in pendingPages.withIndex()) {
            if (pendingPages.size > 1) {
                onStatus?.invoke("Uploading \"$label\" — page ${idx + 1}/${pendingPages.size}…")
            }
            uploadPageBlobFromContent(merged.id, pair.first, pair.second)
        }

        val finalManifest = merged.copy(images = finalImages.toList())
        val uploadedManifest = uploadManifestFile(notebook, finalManifest, remoteItem, recordPending = false)
        applyManifestPages(notebook, uploadedManifest, finalManifest, mergedPageEntities, mainPdfId, conflict = false)
        this.uploaded.add(notebook.id)
        cleanupOrphansBestEffort(finalManifest, supersededV1)
    }

    private suspend fun uploadMergedFromLegacyBundle(
        notebook: NotebookEntity,
        bundle: NotebookExportBundle,
        supersededV1: List<RemoteDriveItem>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val label = shortTitle(bundle.title)
        val allImages = bundle.pages.flatMapTo(linkedSetOf()) { p -> p.content.images.map { it.fileName } }
        val entries = bundle.pages.sortedBy { it.pageIndex }.map { p ->
            val hash = NotebookFingerprint.pageHash(p)
            PageManifestEntry(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                updatedAt = p.updatedAt,
                pageHash = hash,
                pageBlobName = NotebookFingerprint.pageBlobName(bundle.id, p.id, hash)
            )
        }
        val manifest = NotebookManifestV2(
            schemaVersion = 2,
            id = bundle.id,
            title = bundle.title,
            folderId = bundle.folderId,
            coverColorHex = bundle.coverColorHex,
            coverStyle = bundle.coverStyle,
            defaultTemplate = bundle.defaultTemplate,
            defaultPaperColorHex = bundle.defaultPaperColorHex,
            isFavorite = bundle.isFavorite,
            hasPdfBackground = bundle.hasPdfBackground,
            pdfFileName = bundle.pdfFileName,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            isDatabaseNotebook = bundle.isDatabaseNotebook,
            pages = entries,
            images = allImages.toList()
        )
        val mainPdfId = uploadMissingPdfs(bundle.id, bundle.title, manifest.pdfFileName, manifest.pages, onStatus)
        uploadMissingImages(bundle.id, bundle.title, allImages, onStatus)
        val pageById = bundle.pages.associateBy { it.id }
        for ((idx, entry) in manifest.pages.withIndex()) {
            if (manifest.pages.size > 1) {
                onStatus?.invoke("Uploading \"$label\" — page ${idx + 1}/${manifest.pages.size}…")
            }
            uploadPageBlobFromContent(bundle.id, entry, pageById.getValue(entry.id).content)
        }
        val uploadedManifest = uploadManifestFile(notebook, manifest, existingManifest = null, recordPending = false)
        val pageEntities = bundle.pages.sortedBy { it.pageIndex }.map { p ->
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
                contentJson = PageContentStorage.stageBinary(p.content),
                strokeCount = p.content.strokes.size,
                updatedAt = p.updatedAt
            )
        }
        applyManifestPages(notebook, uploadedManifest, manifest, pageEntities, mainPdfId, conflict = false)
        this.uploaded.add(notebook.id)
        cleanupOrphansBestEffort(manifest, supersededV1)
    }

    private suspend fun downloadV2(
        expected: NotebookEntity?,
        remoteItem: RemoteDriveItem,
        preloadedManifest: NotebookManifestV2?,
        conflict: Boolean,
        onStatus: ((String) -> Unit)? = null
    ) {
        val manifest = preloadedManifest ?: readManifestV2(remoteItem)
        val label = shortTitle(manifest.title)
        check(manifest.id == (expected?.id ?: remoteItem.noteItId ?: manifest.id))
        restorePdfs(manifest.id, manifest.title, manifest.pdfFileName, manifest.pages)
        restoreImagesV2(manifest.id, manifest.title, manifest.images, failIfMissingRemote = true)

        // Reuse unchanged local pages so pulling a 1-page edit on a 100-page notebook downloads only 1 page!
        val localReuse = mutableMapOf<String, Pair<String, PageEntity>>()
        if (expected != null) {
            val existingPages = repository.getPages(expected.id)
            for (p in existingPages) {
                checkpoint()
                val content = PageContentSerializer.decodeOrNull(p.contentJson) ?: continue
                val hash = NotebookFingerprint.pageHash(
                    PageExportBundle(
                        id = p.id,
                        pageIndex = p.pageIndex,
                        widthPt = p.widthPt,
                        heightPt = p.heightPt,
                        template = p.template,
                        paperColorHex = p.paperColorHex,
                        pdfPageIndex = p.pdfPageIndex,
                        pdfFileName = p.pdfFileName,
                        content = content,
                        updatedAt = 0L,
                        bookmarkLabel = p.bookmarkLabel,
                        bookmarkColorHex = p.bookmarkColorHex
                    )
                )
                localReuse[p.id] = hash to p
            }
        }

        val sortedEntries = manifest.pages.sortedBy { it.pageIndex }
        val toDownloadCount = sortedEntries.count { entry ->
            localReuse[entry.id]?.takeIf { it.first == entry.pageHash } == null
        }
        var downloadedCount = 0
        val pageEntities = sortedEntries.map { entry ->
            checkpoint()
            val reused = localReuse[entry.id]?.takeIf { it.first == entry.pageHash }?.second
            if (reused != null) {
                val content = PageContentSerializer.decodeOrNull(reused.contentJson)
                    ?: error("Could not read reused local page ${entry.pageIndex + 1}.")
                PageEntity(
                    id = entry.id,
                    notebookId = manifest.id,
                    pageIndex = entry.pageIndex,
                    widthPt = entry.widthPt,
                    heightPt = entry.heightPt,
                    template = entry.template,
                    paperColorHex = entry.paperColorHex,
                    bookmarkLabel = entry.bookmarkLabel,
                    bookmarkColorHex = entry.bookmarkColorHex,
                    pdfFileName = entry.pdfFileName,
                    pdfPageIndex = entry.pdfPageIndex,
                    contentJson = PageContentStorage.stageBinary(content),
                    strokeCount = content.strokes.size,
                    updatedAt = entry.updatedAt
                )
            } else {
                downloadedCount++
                if (toDownloadCount > 1) {
                    onStatus?.invoke("Downloading \"$label\" — page $downloadedCount/$toDownloadCount…")
                }
                val (content, stagedRef) = downloadAndVerifyPageBlob(manifest.id, entry)
                PageEntity(
                    id = entry.id,
                    notebookId = manifest.id,
                    pageIndex = entry.pageIndex,
                    widthPt = entry.widthPt,
                    heightPt = entry.heightPt,
                    template = entry.template,
                    paperColorHex = entry.paperColorHex,
                    bookmarkLabel = entry.bookmarkLabel,
                    bookmarkColorHex = entry.bookmarkColorHex,
                    pdfFileName = entry.pdfFileName,
                    pdfPageIndex = entry.pdfPageIndex,
                    contentJson = stagedRef,
                    strokeCount = content.strokes.size,
                    updatedAt = entry.updatedAt
                )
            }
        }

        val mainPdfId = manifest.pdfFileName?.let { sources[manifest.id to "${manifest.id}.source.pdf"]?.id }
        applyManifestPages(expected, remoteItem, manifest, pageEntities, mainPdfId, conflict)
    }

    private suspend fun downloadAndVerifyPageBlob(
        notebookId: String,
        entry: PageManifestEntry
    ): Pair<PageContent, String> {
        val remoteBlob = remotePageBlobs[notebookId]?.get(entry.pageBlobName)
            ?: error("Missing page blob ${entry.pageBlobName}. Both versions have been kept.")
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpFile = File(syncTmpDir, "dl_${entry.pageBlobName}.${System.nanoTime()}.tmp")
        return try {
            val ok = apiClient.downloadFileToFile(token, remoteBlob.id, tmpFile, canApply)
            check(ok && tmpFile.length() > 0L) { "Could not download page ${entry.pageIndex + 1}." }
            val decoded = decodeBinaryOrGzipFile(tmpFile)
                ?: error("Corrupted page blob ${entry.pageBlobName}. Both versions have been kept.")
            val computedHash = NotebookFingerprint.pageHash(
                PageExportBundle(
                    id = entry.id,
                    pageIndex = entry.pageIndex,
                    widthPt = entry.widthPt,
                    heightPt = entry.heightPt,
                    template = entry.template,
                    paperColorHex = entry.paperColorHex,
                    pdfPageIndex = entry.pdfPageIndex,
                    pdfFileName = entry.pdfFileName,
                    content = decoded,
                    updatedAt = 0L,
                    bookmarkLabel = entry.bookmarkLabel,
                    bookmarkColorHex = entry.bookmarkColorHex
                )
            )
            check(computedHash == entry.pageHash) {
                "Page hash mismatch for ${entry.pageBlobName}. Sync stopped to protect your notes."
            }
            val stagedRef = if (decoded.isEmpty) "" else PageContentStorage.stageVerifiedBinaryFile(tmpFile)
            decoded to stagedRef
        } finally {
            tmpFile.delete()
        }
    }

    private fun decodeBinaryOrGzipFile(file: File): PageContent? = runCatching {
        PushbackInputStream(BufferedInputStream(FileInputStream(file)), 2).use { pbis ->
            val magic = ByteArray(2)
            val read = pbis.read(magic)
            if (read > 0) pbis.unread(magic, 0, read)
            val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
            if (isGzip) {
                GZIPInputStream(pbis).use { gz ->
                    PageBinaryCache.readContentFromStream(gz, expectedStamp = null)
                }
            } else {
                PageBinaryCache.readContentFromStream(pbis, expectedStamp = null)
            }
        }
    }.getOrNull()

    private suspend fun restorePdfs(
        notebookId: String,
        notebookTitle: String,
        mainPdfName: String?,
        pages: List<PageManifestEntry>
    ) {
        for (name in pdfNames(mainPdfName, pages)) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val file = repository.pdfFile(name)
            if (file.length() > 0L) continue
            val pdf = sources[notebookId to drivePdfName(notebookId, mainPdfName, name)]
                ?: error("Missing PDF in $notebookTitle")
            pdfPageCache.evictNotebook(name)
            check(apiClient.downloadFileToFile(token, pdf.id, file, canApply) && file.length() > 0L)
        }
    }

    private suspend fun restoreImagesV2(
        notebookId: String,
        notebookTitle: String,
        imageNames: Collection<String>,
        failIfMissingRemote: Boolean
    ) {
        val blobMap = remoteImageBlobs[notebookId].orEmpty()
        for (name in imageNames.distinct()) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val out = repository.imageFile(name)
            if (out.isFile && out.length() > 0L) continue
            val remote = blobMap[NotebookFingerprint.imageBlobName(notebookId, name)]
            if (remote == null) {
                if (failIfMissingRemote) error("Missing image $name in $notebookTitle")
                continue
            }
            val tmp = File.createTempFile("image", ".part", repository.imageDir)
            try {
                check(apiClient.downloadFileToFile(token, remote.id, tmp, canApply) && tmp.length() > 0L)
                PageContentStorage.writeAtomically(out) { fos ->
                    tmp.inputStream().buffered().use { it.copyTo(fos) }
                }
            } finally {
                tmp.delete()
            }
        }
    }

    private suspend fun applyManifestPages(
        expected: NotebookEntity?,
        uploadedItem: RemoteDriveItem,
        manifest: NotebookManifestV2,
        pageEntities: List<PageEntity>,
        mainPdfRemoteId: String?,
        conflict: Boolean
    ) {
        checkpoint()
        val now = System.currentTimeMillis()
        val notebookEntity = NotebookEntity(
            id = manifest.id,
            title = manifest.title,
            folderId = manifest.folderId,
            coverColorHex = manifest.coverColorHex,
            coverStyle = manifest.coverStyle,
            defaultTemplate = manifest.defaultTemplate,
            defaultPaperColorHex = manifest.defaultPaperColorHex,
            pdfFileName = manifest.pdfFileName,
            pageCount = manifest.pages.size.coerceAtLeast(1),
            isFavorite = manifest.isFavorite,
            isDeleted = states[manifest.id] == NotebookState.TRASHED,
            isDatabaseNotebook = manifest.isDatabaseNotebook,
            driveFileId = uploadedItem.id,
            remoteRevision = uploadedItem.revision,
            drivePdfFileId = expected?.drivePdfFileId,
            driveSourcePdfFileId = mainPdfRemoteId,
            syncStatus = SyncStatus.SYNCED.name,
            createdAt = manifest.createdAt,
            updatedAt = manifest.updatedAt,
            lastOpenedAt = now,
            lastSyncedAt = uploadedItem.modifiedTimeMs
        )
        repository.commitSync(
            expected = expected,
            synced = notebookEntity,
            fingerprints = json.encodeToString(NotebookFingerprint.of(manifest)),
            pages = pageEntities,
            conflict = conflict,
            canApply = canApply
        )
        clearPendingUploads(manifest.id)
    }

    /** Best-effort deletion of replaced page blobs, unused images, and superseded v1 `.noteit.gz` files. */
    private suspend fun cleanupOrphansBestEffort(
        manifest: NotebookManifestV2,
        supersededV1: List<RemoteDriveItem>
    ) {
        val pageMap = remotePageBlobs[manifest.id]
        val imageMap = remoteImageBlobs[manifest.id]
        val orphans = computeOrphanBlobsToDelete(
            manifest = manifest,
            remotePageBlobs = pageMap?.values?.toList().orEmpty(),
            remoteImageBlobs = imageMap?.values?.toList().orEmpty(),
            legacyV1Items = supersededV1
        )
        for (orphan in orphans) {
            runCatching { apiClient.deleteFilePermanently(token, orphan.id) }
            if (orphan.itemKind == DriveSyncPlanner.KIND_NOTEBOOK_PAGE) pageMap?.remove(orphan.name)
            if (orphan.itemKind == DriveSyncPlanner.KIND_NOTEBOOK_IMAGE) imageMap?.remove(orphan.name)
        }
    }

    private suspend fun acknowledge(
        nb: NotebookEntity,
        item: RemoteDriveItem,
        base: NotebookFingerprint,
        source: String?
    ) {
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
    private suspend fun readManifestV2(item: RemoteDriveItem): NotebookManifestV2 {
        checkpoint()
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpFile = File(syncTmpDir, "dl_${item.id}_${System.nanoTime()}.manifest.gz")
        val manifest = try {
            val downloaded = apiClient.downloadFileToFile(token, item.id, tmpFile, canApply)
            if (!downloaded || tmpFile.length() == 0L) {
                error("Could not read ${item.name}. Both versions have been kept.")
            }
            PushbackInputStream(BufferedInputStream(FileInputStream(tmpFile)), 2).use { pbis ->
                val magic = ByteArray(2)
                val read = pbis.read(magic)
                if (read > 0) pbis.unread(magic, 0, read)
                val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
                if (isGzip) {
                    GZIPInputStream(pbis).use { gz ->
                        json.decodeFromStream<NotebookManifestV2>(gz)
                    }
                } else {
                    json.decodeFromStream<NotebookManifestV2>(pbis)
                }
            }
        } finally {
            tmpFile.delete()
        }
        check(item.noteItId == null || item.noteItId == manifest.id)
        check(
            manifest.schemaVersion == 2 &&
                manifest.pages.isNotEmpty() &&
                manifest.id.isNotBlank() && File(manifest.id).name == manifest.id &&
                manifest.pages.all {
                    it.id.isNotBlank() && File(it.id).name == it.id &&
                        it.pageBlobName.isNotBlank() && File(it.pageBlobName).name == it.pageBlobName
                } &&
                manifest.pages.map { it.id }.distinct().size == manifest.pages.size &&
                manifest.pages.map { it.pageIndex }.sorted() == manifest.pages.indices.toList() &&
                manifest.images.all { it.isNotBlank() && File(it).name == it }
        ) {
            "Invalid or incompatible notebook manifest. Both versions have been kept."
        }
        return manifest
    }

    private suspend fun readLegacyV1(
        item: RemoteDriveItem,
        label: String = shortTitle(item.name),
        onStatus: ((String) -> Unit)? = null
    ): NotebookExportBundle {
        checkpoint()
        val bundle = fetchLegacyNotebookBundle(token, item.id, label, onStatus)
            ?: error("Could not read ${item.name}. Both versions have been kept.")
        check(item.noteItId == null || item.noteItId == bundle.id)
        check(
            bundle.schemaVersion == 1 && bundle.pages.isNotEmpty() &&
                bundle.id.isNotBlank() && File(bundle.id).name == bundle.id &&
                bundle.pages.all { it.id.isNotBlank() && File(it.id).name == it.id } &&
                bundle.pages.map { it.id }.distinct().size == bundle.pages.size &&
                bundle.pages.map { it.pageIndex }.sorted() == bundle.pages.indices.toList()
        ) {
            "Invalid or incompatible notebook. Both versions have been kept."
        }
        return bundle
    }

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun fetchLegacyNotebookBundle(
        token: String,
        fileId: String,
        label: String,
        onStatus: ((String) -> Unit)?
    ): NotebookExportBundle? {
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpFile = File(syncTmpDir, "dl_${fileId}_${System.nanoTime()}.noteit.gz")
        return try {
            val downloaded = apiClient.downloadFileToFile(
                token = token,
                fileId = fileId,
                destFile = tmpFile,
                canContinue = canApply,
                onProgressBytes = onStatus?.let { cb ->
                    { bytes ->
                        val mb = String.format(java.util.Locale.US, "%.1f", bytes / (1024.0 * 1024.0))
                        cb("Downloading \"$label\" ($mb MB)…")
                    }
                }
            )
            if (!downloaded || tmpFile.length() == 0L) return null
            runCatching {
                PushbackInputStream(BufferedInputStream(FileInputStream(tmpFile)), 2).use { pbis ->
                    val magic = ByteArray(2)
                    val read = pbis.read(magic)
                    if (read > 0) pbis.unread(magic, 0, read)
                    val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
                    if (isGzip) {
                        GZIPInputStream(pbis).use { gz ->
                            json.decodeFromStream<NotebookExportBundle>(gz)
                        }
                    } else {
                        json.decodeFromStream<NotebookExportBundle>(pbis)
                    }
                }
            }.getOrNull()
        } finally {
            tmpFile.delete()
        }
    }

    private suspend fun restoreLegacyAssets(
        bundle: NotebookExportBundle,
        assets: Map<Pair<String?, String>, RemoteDriveItem> = sources
    ) {
        for (name in bundle.pages.flatMap { it.content.images }.map { it.fileName }.distinct()) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val out = repository.imageFile(name)
            if (out.length() == 0L) {
                val data = bundle.embeddedImagesBase64[name] ?: error("Missing image in ${bundle.title}")
                PageContentStorage.writeAtomically(out) { fos ->
                    fos.write(Base64.decode(data, Base64.NO_WRAP))
                }
            }
        }
        for (name in pdfNames(bundle)) {
            checkpoint()
            require(name.isNotBlank() && File(name).name == name)
            val file = repository.pdfFile(name)
            if (file.length() > 0L) continue
            val pdf = assets[bundle.id to drivePdfName(bundle.id, bundle.pdfFileName, name)]
                ?: error("Missing PDF in ${bundle.title}")
            pdfPageCache.evictNotebook(name)
            check(apiClient.downloadFileToFile(token, pdf.id, file, canApply) && file.length() > 0L)
        }
    }

    private suspend fun applyLegacyV1(
        expected: NotebookEntity?,
        uploadedItem: RemoteDriveItem,
        bundle: NotebookExportBundle,
        conflict: Boolean = false,
        legacy: Boolean = false
    ) {
        checkpoint()
        val now = System.currentTimeMillis()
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
            driveFileId = if (legacy) null else uploadedItem.id,
            remoteRevision = if (legacy) null else uploadedItem.revision,
            drivePdfFileId = expected?.drivePdfFileId,
            driveSourcePdfFileId = sourcePdfRemoteId,
            syncStatus = if (legacy) SyncStatus.DIRTY.name else SyncStatus.SYNCED.name,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            lastOpenedAt = now,
            lastSyncedAt = if (legacy) 0L else uploadedItem.modifiedTimeMs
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
                contentJson = PageContentStorage.stageBinary(p.content),
                strokeCount = p.content.strokes.size,
                updatedAt = p.updatedAt
            )
        }
        repository.commitSync(
            expected, notebookEntity, json.encodeToString(NotebookFingerprint.of(bundle)),
            pageEntities, conflict, canApply
        )
        clearPendingUploads(bundle.id)
    }
}

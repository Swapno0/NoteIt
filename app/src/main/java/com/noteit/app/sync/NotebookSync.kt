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
    private val restoreStaging = RestoreStagingCache(context.filesDir)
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
    val failed = mutableListOf<String>()
    val unresolvedIds = mutableSetOf<String>()
    var recovered = 0
    var conflicts = 0
    private var states = emptyMap<String, NotebookState>()
    private var archivedPurgedIds = emptySet<String>()
    private val sources = mutableMapOf<Pair<String?, String>, RemoteDriveItem>()
    private var remoteById = emptyMap<String, List<RemoteDriveItem>>()
    private val remotePageBlobs = mutableMapOf<String, MutableMap<String, RemoteDriveItem>>()
    private val remoteImageBlobs = mutableMapOf<String, MutableMap<String, RemoteDriveItem>>()

    private data class PageHashCacheKey(
        val id: String,
        val contentJson: String,
        val widthPt: Float,
        val heightPt: Float,
        val template: String,
        val paperColorHex: String,
        val pdfPageIndex: Int?,
        val pdfFileName: String?,
        val bookmarkLabel: String?,
        val bookmarkColorHex: String?
    )

    private data class CachedPageScan(
        val pageHash: String,
        val isEmpty: Boolean,
        val imageNames: Set<String>,
        val strokeCount: Int
    )

    companion object {
        private val pageHashCacheLock = Any()
        private val pageHashCache = object : LinkedHashMap<PageHashCacheKey, CachedPageScan>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PageHashCacheKey, CachedPageScan>?): Boolean =
                size > 500
        }

        private fun getCachedPageScan(p: PageEntity): CachedPageScan? {
            if (p.contentJson.isEmpty()) return null
            val key = PageHashCacheKey(
                id = p.id,
                contentJson = p.contentJson,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex
            )
            return synchronized(pageHashCacheLock) { pageHashCache[key] }
        }

        private fun putCachedPageScan(p: PageEntity, scan: CachedPageScan) {
            if (p.contentJson.isEmpty()) return
            val key = PageHashCacheKey(
                id = p.id,
                contentJson = p.contentJson,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex
            )
            synchronized(pageHashCacheLock) { pageHashCache[key] = scan }
        }
    }

    private data class LocalManifestScan(
        val manifest: NotebookManifestV2,
        val pagesById: Map<String, PageEntity>,
        val imagesByPageId: Map<String, Set<String>>
    )

    private sealed interface PreparedPageSource {
        data object Empty : PreparedPageSource
        data class LocalReuse(val page: PageEntity, val strokeCount: Int? = null) : PreparedPageSource
        data class StagedBlob(val file: File, val strokeCount: Int) : PreparedPageSource
    }

    private data class StagedPageResult(
        val file: File,
        val strokeCount: Int,
        val isEmpty: Boolean,
        val imageNames: Set<String>,
        val fromCache: Boolean,
        val contentHash: String
    )

    suspend fun reconcileHistory(
        items: List<RemoteDriveItem>,
        archive: SyncHistoryArchivePayload = SyncHistoryArchivePayload.EMPTY
    ) {
        checkpoint()
        archivedPurgedIds = archive.purgedNotebookIds
        val localEvents = repository.notebookEvents()
        val events = NotebookHistory.reconcile(localEvents, items, archive) { event ->
            checkpoint()
            apiClient.uploadAppDataFile(
                token, null, NotebookHistory.name(event), "application/json",
                "{}".toByteArray(), mapOf("noteit_id" to event.notebookId, "noteit_kind" to NotebookHistory.KIND)
            )
        }
        val localsBeforeApply = repository.getAllNotebooksIncludingDeleted().associateBy { it.id }
        val eventsForApply = events.toMutableSet()
        for (id in archive.purgedNotebookIds) {
            if (id in localsBeforeApply || id == "notebook-welcome") {
                eventsForApply.add(NotebookHistory.purge(id))
            }
        }
        for (ev in localEvents) {
            if (ev.operation == NotebookHistory.TRASH &&
                ev.notebookId !in archive.purgedNotebookIds &&
                ev.tag in archive.resolvedNotebookRestores[ev.notebookId].orEmpty()
            ) {
                eventsForApply.add(ev.copy(operation = NotebookHistory.RESTORE))
            }
        }
        recovered = repository.applyHistory(eventsForApply, canApply)
        val computedStates = eventsForApply.groupBy { it.notebookId }
            .mapValuesTo(mutableMapOf()) { NotebookHistory.state(it.value) }
        for (id in archive.purgedNotebookIds) {
            computedStates[id] = NotebookState.PURGED
        }
        states = computedStates
        remoteById = DriveSyncPlanner.filterRemoteAppDataNotebooks(items).groupBy { item ->
            item.noteItId ?: item.name
                .removeSuffix(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)
                .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
        }
        val pdfs = items.filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF }
        sources.clear()
        pdfs.forEach { sources[it.noteItId to it.name] = it }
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
            val blobsToPurge = remoteById[id].orEmpty() +
                pdfsById[id].orEmpty() +
                remotePageBlobs[id]?.values.orEmpty() +
                remoteImageBlobs[id]?.values.orEmpty()
            val hasLocal = id in locals
            if (blobsToPurge.isEmpty() && !hasLocal && id in archive.purgedNotebookIds) {
                continue
            }
            checkpoint()
            blobsToPurge.forEach {
                apiClient.deleteFilePermanently(token, it.id)
            }
            remotePageBlobs.remove(id)
            remoteImageBlobs.remove(id)
            restoreStaging.clearNotebook(id)
            if (hasLocal) repository.deletePermanently(id)
            clearPendingUploads(id)
        }
    }

    val hasPurges get() = NotebookState.PURGED in states.values
    val purgedNotebookIds: Set<String> get() = states.filterValues { it == NotebookState.PURGED }.keys
    val loosePurgedNotebookIds: Set<String> get() = purgedNotebookIds - archivedPurgedIds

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
        val remotePdfNotebookIds = sources.keys.mapNotNullTo(HashSet()) { it.first }
        val ids = sortNotebookIdsLightFirst(local.keys + remoteById.keys, local, remotePdfNotebookIds)
        val populated = repository.notebookIdsWithPages()
        var count = 0
        for ((index, id) in ids.withIndex()) {
            checkpoint()
            val nb = local[id]
            val state = states[id] ?: NotebookState.ACTIVE
            if (state == NotebookState.PURGED || nb?.syncStatus == NoteRepository.RECOVERY) continue
            if (nb != null && nb.isDeleted != (state == NotebookState.TRASHED)) continue // new local event
            val selection = selectCanonicalRemoteNotebook(remoteById[id].orEmpty())
            val fallbackLabel = shortTitle(
                nb?.title ?: selection.primary?.name
                    ?.removeSuffix(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)
                    ?.removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
                    ?: selection.duplicateManifests.firstOrNull()?.name
                        ?.removeSuffix(DriveSyncPlanner.NOTEBOOK_MANIFEST_GZ_SUFFIX)
                    ?: id
            )
            try {
                val remote = if (selection.hasDuplicateConflict) {
                    if (selection.duplicateManifests.size > 1) {
                        val resolved = resolveDuplicateManifests(id, selection.duplicateManifests, progress)
                        if (resolved == null) {
                            unresolvedIds.add(id)
                            missing.add("${nb?.title ?: id} (multiple Drive copies)")
                            continue
                        }
                        resolved
                    } else {
                        // Never let an arbitrary duplicate v1 copy overwrite another copy.
                        unresolvedIds.add(id)
                        missing.add("${nb?.title ?: id} (multiple Drive copies)")
                        continue
                    }
                } else {
                    selection.primary
                }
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
            } catch (t: Throwable) {
                if (shouldAbortSyncPass(t, canApply)) throw t
                unresolvedIds.add(id)
                failed.add(fallbackLabel)
            }
        }
        return count
    }

    private suspend fun resolveDuplicateManifests(
        notebookId: String,
        duplicates: List<RemoteDriveItem>,
        onStatus: (String) -> Unit
    ): RemoteDriveItem? {
        val loaded = mutableListOf<Pair<RemoteDriveItem, NotebookManifestV2>>()
        for (item in duplicates) {
            checkpoint()
            val manifest = try {
                readManifestV2(item)
            } catch (t: Throwable) {
                if (shouldAbortSyncPass(t, canApply)) throw t
                return null
            }
            if (manifest.id != notebookId) return null
            loaded.add(item to manifest)
        }
        val plan = classifyDuplicateManifests(loaded)
        for ((loserItem, loserManifest) in plan.divergentExtras) {
            checkpoint()
            val label = shortTitle(loserManifest.title)
            val conflictId = duplicateManifestConflictId(
                notebookId = notebookId,
                loserDriveItemId = loserItem.id,
                loserFingerprintDigest = NotebookFingerprint.of(loserManifest).digest()
            )
            val existingConflict = repository.getNotebookById(conflictId)
            if (existingConflict == null) {
                onStatus("Resolving duplicate copy of \"$label\"…")
                restorePdfs(loserManifest.id, loserManifest.title, loserManifest.pdfFileName, loserManifest.pages, onStatus)
                restoreImagesV2(loserManifest.id, loserManifest.title, loserManifest.images, failIfMissingRemote = true, onStatus = onStatus)
                val stagedSources = loserManifest.pages.sortedBy { it.pageIndex }.map { entry ->
                    checkpoint()
                    if (entry.isSparseEmpty()) {
                        check(NotebookFingerprint.matchesEmptyPageHash(entry)) {
                            "Page hash mismatch for blank page ${entry.pageIndex + 1}."
                        }
                        entry to PreparedPageSource.Empty
                    } else {
                        val staged = ensureStagedPageBlob(loserManifest.id, entry) {
                            onStatus("Downloading duplicate \"$label\" — page ${entry.pageIndex + 1}…")
                        }
                        entry to if (staged.isEmpty) {
                            PreparedPageSource.Empty
                        } else {
                            PreparedPageSource.StagedBlob(staged.file, staged.strokeCount)
                        }
                    }
                }
                materializeStagedImages(loserManifest.id, loserManifest.images)

                val createdPdfFiles = mutableListOf<File>()
                try {
                    val pdfMap = mutableMapOf<String, String>()
                    val newMainPdfName = loserManifest.pdfFileName?.let { origName ->
                        val srcFile = repository.pdfFile(origName)
                        check(srcFile.isFile && srcFile.length() > 0L) { "Missing source PDF for duplicate copy of ${loserManifest.title}" }
                        val targetName = "$conflictId.pdf"
                        val dstFile = repository.pdfFile(targetName)
                        PageContentStorage.writeAtomically(dstFile) { out ->
                            srcFile.inputStream().buffered().use { it.copyTo(out) }
                        }
                        createdPdfFiles.add(dstFile)
                        pdfMap[origName] = targetName
                        targetName
                    }
                    for (pagePdf in loserManifest.pages.mapNotNull { it.pdfFileName }.distinct()) {
                        if (pagePdf in pdfMap) continue
                        val srcFile = repository.pdfFile(pagePdf)
                        check(srcFile.isFile && srcFile.length() > 0L) { "Missing inserted PDF for duplicate copy of ${loserManifest.title}" }
                        val targetName = "${conflictId}_pdf_${java.util.UUID.randomUUID()}.pdf"
                        val dstFile = repository.pdfFile(targetName)
                        PageContentStorage.writeAtomically(dstFile) { out ->
                            srcFile.inputStream().buffered().use { it.copyTo(out) }
                        }
                        createdPdfFiles.add(dstFile)
                        pdfMap[pagePdf] = targetName
                    }

                    val now = System.currentTimeMillis()
                    val conflictPages = stagedSources.map { (entry, source) ->
                        checkpoint()
                        val (contentRef, strokeCount) = when (source) {
                            PreparedPageSource.Empty -> "" to 0
                            is PreparedPageSource.StagedBlob ->
                                PageContentStorage.stageVerifiedBinaryFile(source.file) to source.strokeCount
                            is PreparedPageSource.LocalReuse -> error("Unexpected local reuse in duplicate manifest resolution")
                        }
                        PageEntity(
                            id = java.util.UUID.randomUUID().toString(),
                            notebookId = conflictId,
                            pageIndex = entry.pageIndex,
                            widthPt = entry.widthPt,
                            heightPt = entry.heightPt,
                            template = entry.template,
                            paperColorHex = entry.paperColorHex,
                            bookmarkLabel = entry.bookmarkLabel,
                            bookmarkColorHex = entry.bookmarkColorHex,
                            pdfFileName = entry.pdfFileName?.let { pdfMap[it] },
                            pdfPageIndex = entry.pdfPageIndex,
                            contentJson = contentRef,
                            strokeCount = strokeCount,
                            updatedAt = now
                        )
                    }
                    val conflictEntity = NotebookEntity(
                        id = conflictId,
                        title = "${loserManifest.title} (Conflict)",
                        folderId = loserManifest.folderId,
                        coverColorHex = loserManifest.coverColorHex,
                        coverStyle = loserManifest.coverStyle,
                        defaultTemplate = loserManifest.defaultTemplate,
                        defaultPaperColorHex = loserManifest.defaultPaperColorHex,
                        pdfFileName = newMainPdfName,
                        pageCount = conflictPages.size.coerceAtLeast(1),
                        isFavorite = loserManifest.isFavorite,
                        isDeleted = states[notebookId] == NotebookState.TRASHED,
                        isDatabaseNotebook = false,
                        driveFileId = null,
                        remoteRevision = null,
                        drivePdfFileId = null,
                        driveSourcePdfFileId = null,
                        syncStatus = SyncStatus.DIRTY.name,
                        createdAt = loserManifest.createdAt,
                        updatedAt = now,
                        lastOpenedAt = now,
                        lastSyncedAt = 0L
                    )
                    repository.insertStandaloneConflictCopy(conflictEntity, conflictPages, canApply)
                } catch (t: Throwable) {
                    createdPdfFiles.forEach { runCatching { it.delete() } }
                    throw t
                }
                conflicts++
            }
            val conflictNb = repository.getNotebookById(conflictId)
                ?: error("Missing conflict copy $conflictId")
            if (remoteById[conflictId].isNullOrEmpty() && conflictNb.driveFileId == null) {
                checkpoint()
                val conflictScan = buildLocalManifest(conflictNb)
                uploadV2(conflictNb, conflictScan, existingManifest = null, supersededV1 = emptyList(), onStatus = onStatus)
            }
            checkpoint()
            apiClient.deleteFilePermanently(token, loserItem.id)
        }
        for (extraItem in plan.identicalExtras) {
            checkpoint()
            apiClient.deleteFilePermanently(token, extraItem.id)
        }
        return plan.winner.first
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
                val plan = base?.let { mergeManifestsDetailed(it, localScan.manifest, remoteManifest, left, right) }
                if (plan != null) {
                    uploadMergedV2(nb, localScan, remote, remoteManifest, plan, supersededV1, onStatus = onStatus)
                    if (plan.conflictPageCount > 0) conflicts += plan.conflictPageCount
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
            val cached = getCachedPageScan(p)
            val hash: String
            val contentHash: String
            val isEmpty: Boolean
            val pageImages: Set<String>
            if (cached != null) {
                pageImages = cached.imageNames
                hash = cached.pageHash
                contentHash = cached.pageHash
                isEmpty = cached.isEmpty
            } else {
                val content = PageContentSerializer.decodeOrNull(p.contentJson)
                    ?: error("Could not read page ${p.pageIndex + 1}. Sync stopped to protect the stored copy.")
                pageImages = content.images.mapTo(linkedSetOf()) { it.fileName }
                val pageBundle = PageExportBundle(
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
                val (h, ch) = NotebookFingerprint.pageHashes(pageBundle)
                hash = h
                contentHash = ch
                isEmpty = content.isEmpty
                putCachedPageScan(p, CachedPageScan(hash, isEmpty, pageImages, content.strokes.size))
            }
            for (imgName in pageImages) {
                require(PageContentStorage.isSafeFileName(imgName)) { "Unsafe image name in notebook" }
                val file = repository.imageFile(imgName)
                check(file.isFile && file.length() > 0L) { "Missing image in ${notebook.title}" }
            }
            allImages.addAll(pageImages)
            imagesByPageId[p.id] = pageImages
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
                pageBlobName = if (isEmpty) null else NotebookFingerprint.pageBlobName(notebook.id, p.id, hash),
                contentHash = contentHash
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
        val label = shortTitle(notebookTitle)
        for (name in pdfNames(mainPdfName, pages)) {
            checkpoint()
            val key = drivePdfName(notebookId, mainPdfName, name)
            val file = repository.pdfFile(name)
            val asset = sources[notebookId to key] ?: run {
                check(file.isFile && file.length() > 0L) { "Missing source PDF in $notebookTitle" }
                val sessionFile = restoreStaging.uploadSessionFile(notebookId, key)
                val resuming = sessionFile.isFile
                val totalMb = String.format(java.util.Locale.US, "%.1f", file.length() / (1024.0 * 1024.0))
                val verb = if (resuming) "Resuming PDF upload" else "Uploading PDF"
                onStatus?.invoke("$verb for \"$label\"…")
                apiClient.uploadAppDataFileFromFile(
                    token = token,
                    existingFileId = null,
                    name = key,
                    mimeType = DriveSyncPlanner.MIME_PDF,
                    file = file,
                    appProperties = mapOf("noteit_id" to notebookId, "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF),
                    canContinue = canApply,
                    sessionFile = sessionFile,
                    onProgressBytes = onStatus?.let { cb ->
                        { bytes ->
                            val sentMb = String.format(java.util.Locale.US, "%.1f", bytes / (1024.0 * 1024.0))
                            cb("$verb for \"$label\" ($sentMb/$totalMb MB)…")
                        }
                    }
                ).also {
                    sources[notebookId to key] = it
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
            require(PageContentStorage.isSafeFileName(name)) { "Unsafe image name" }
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

    private suspend fun uploadPageBlobFromEntity(
        notebookId: String,
        entry: PageManifestEntry,
        pageEntity: PageEntity
    ) {
        val blobName = entry.pageBlobName?.takeIf { it.isNotBlank() } ?: return
        val existingMap = remotePageBlobs.getOrPut(notebookId) { mutableMapOf() }
        if (blobName in existingMap) return
        if (PageContentStorage.isBinaryRef(pageEntity.contentJson)) {
            val existingFile = PageContentStorage.resolveExternalFile(pageEntity.contentJson)
            if (existingFile != null && existingFile.isFile && existingFile.length() > 0L) {
                checkpoint()
                val uploaded = apiClient.uploadAppDataFileFromFile(
                    token = token,
                    existingFileId = null,
                    name = blobName,
                    mimeType = "application/gzip",
                    file = existingFile,
                    appProperties = mapOf(
                        "noteit_id" to notebookId,
                        "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_PAGE
                    ),
                    canContinue = canApply
                )
                existingMap[blobName] = uploaded
                return
            }
        }
        val content = PageContentSerializer.decodeOrNull(pageEntity.contentJson)
            ?: error("Could not read page ${entry.pageIndex + 1}. Sync stopped to protect the stored copy.")
        uploadPageBlobFromContent(notebookId, entry, content)
    }

    private suspend fun uploadPageBlobFromContent(
        notebookId: String,
        entry: PageManifestEntry,
        content: PageContent
    ) {
        val blobName = entry.pageBlobName?.takeIf { it.isNotBlank() } ?: return
        if (content.isEmpty) return
        val existingMap = remotePageBlobs.getOrPut(notebookId) { mutableMapOf() }
        if (blobName in existingMap) return
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpGz = File(syncTmpDir, "$blobName.${System.nanoTime()}.tmp")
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
                name = blobName,
                mimeType = "application/gzip",
                file = tmpGz,
                appProperties = mapOf(
                    "noteit_id" to notebookId,
                    "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_PAGE
                ),
                canContinue = canApply
            )
            existingMap[blobName] = uploaded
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
            uploadPageBlobFromEntity(notebook.id, entry, pageEntity)
        }
        // 4. Upload manifest LAST
        val uploadedManifest = uploadManifestFile(notebook, manifest, existingManifest, recordPending = true)
        val fingerprints = NotebookFingerprint.of(manifest)
        acknowledge(notebook, uploadedManifest, fingerprints, mainPdfId)
        this.uploaded.add(notebook.id)
        cleanupOrphansBestEffort(manifest, supersededV1)
        checkpoint()
    }

    private fun isGzipFile(file: File): Boolean = runCatching {
        FileInputStream(file).use { fis ->
            val magic = ByteArray(2)
            fis.read(magic) == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
        }
    }.getOrDefault(false)

    private suspend fun uploadMergedV2(
        notebook: NotebookEntity,
        localScan: LocalManifestScan,
        remoteItem: RemoteDriveItem,
        remoteManifest: NotebookManifestV2,
        plan: ManifestMergePlan,
        supersededV1: List<RemoteDriveItem>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val merged = plan.manifest
        val label = shortTitle(notebook.title)
        restoreStaging.pruneNotebook(
            merged.id,
            plan.pages.filter { it.origin == MergedPageOrigin.REMOTE }
                .mapNotNull { it.sourceEntry.pageBlobName?.takeIf(String::isNotBlank) }.toSet(),
            (localScan.manifest.images + remoteManifest.images + merged.images).toSet()
        )
        val localEntryById = localScan.manifest.pages.associateBy { it.id }
        val preparedPages = ArrayList<Pair<PageManifestEntry, PreparedPageSource>>(plan.pages.size)
        val normalizedEntries = ArrayList<PageManifestEntry>(plan.pages.size)
        val finalImages = linkedSetOf<String>()
        val localPagesToUpload = mutableListOf<Pair<PageManifestEntry, PageEntity>>()
        val stagedPagesToUpload = mutableListOf<Pair<PageManifestEntry, File>>()

        for (planPage in plan.pages) {
            checkpoint()
            val entry = planPage.entry
            val source = planPage.sourceEntry
            val metadataOrIdentityChanged = entry.id != source.id ||
                entry.pageIndex != source.pageIndex ||
                entry.bookmarkLabel != source.bookmarkLabel ||
                entry.bookmarkColorHex != source.bookmarkColorHex

            when (planPage.origin) {
                MergedPageOrigin.LOCAL -> {
                    val localEntity = localScan.pagesById.getValue(source.id)
                    finalImages.addAll(localScan.imagesByPageId[source.id].orEmpty())
                    val normalized = if (!metadataOrIdentityChanged && source.contentHash != null) {
                        if (source.isSparseEmpty()) source.copy(pageBlobName = null) else source
                    } else {
                        val content = PageContentSerializer.decodeOrNull(localEntity.contentJson)
                            ?: error("Could not read page ${entry.pageIndex + 1}. Sync stopped to protect the stored copy.")
                        val newHash = NotebookFingerprint.pageHash(entry, content)
                        val newContentHash = NotebookFingerprint.pageContentHash(entry, content)
                        val newBlob = if (content.isEmpty) null else NotebookFingerprint.pageBlobName(merged.id, entry.id, newHash)
                        entry.copy(pageHash = newHash, contentHash = newContentHash, pageBlobName = newBlob)
                    }
                    if (!normalized.pageBlobName.isNullOrBlank()) {
                        localPagesToUpload.add(normalized to localEntity)
                    }
                    normalizedEntries.add(normalized)
                    preparedPages.add(
                        normalized to if (normalized.pageBlobName.isNullOrBlank()) {
                            PreparedPageSource.Empty
                        } else {
                            PreparedPageSource.LocalReuse(localEntity)
                        }
                    )
                }

                MergedPageOrigin.REMOTE -> {
                    if (source.isSparseEmpty()) {
                        check(NotebookFingerprint.matchesEmptyPageHash(source)) {
                            "Page hash mismatch for blank page ${entry.pageIndex + 1}. Sync stopped to protect your notes."
                        }
                        val normalized = entry.copy(
                            pageHash = NotebookFingerprint.emptyPageHash(entry),
                            contentHash = NotebookFingerprint.emptyPageContentHash(entry),
                            pageBlobName = null
                        )
                        normalizedEntries.add(normalized)
                        preparedPages.add(normalized to PreparedPageSource.Empty)
                    } else {
                        val matchingLocal = localEntryById[source.id]?.takeIf { localEntry ->
                            val lContent = localEntry.effectiveContentHash()
                            val rContent = source.effectiveContentHash()
                            (lContent != null && rContent != null && lContent == rContent) ||
                                localEntry.pageHash == source.pageHash
                        }
                        if (matchingLocal != null) {
                            val localEntity = localScan.pagesById.getValue(matchingLocal.id)
                            finalImages.addAll(localScan.imagesByPageId[matchingLocal.id].orEmpty())
                            val normalized = if (!metadataOrIdentityChanged) {
                                source.copy(contentHash = source.contentHash ?: matchingLocal.effectiveContentHash())
                            } else {
                                val content = PageContentSerializer.decodeOrNull(localEntity.contentJson)
                                    ?: error("Could not read page ${entry.pageIndex + 1}. Sync stopped to protect the stored copy.")
                                val newHash = NotebookFingerprint.pageHash(entry, content)
                                val newContentHash = NotebookFingerprint.pageContentHash(entry, content)
                                val newBlob = if (content.isEmpty) null else NotebookFingerprint.pageBlobName(merged.id, entry.id, newHash)
                                entry.copy(pageHash = newHash, contentHash = newContentHash, pageBlobName = newBlob)
                            }
                            if (metadataOrIdentityChanged && !normalized.pageBlobName.isNullOrBlank()) {
                                localPagesToUpload.add(normalized to localEntity)
                            }
                            normalizedEntries.add(normalized)
                            preparedPages.add(
                                normalized to if (normalized.pageBlobName.isNullOrBlank()) {
                                    PreparedPageSource.Empty
                                } else {
                                    PreparedPageSource.LocalReuse(localEntity)
                                }
                            )
                        } else {
                            val staged = ensureStagedPageBlob(merged.id, source) {
                                onStatus?.invoke("Downloading \"$label\" — page ${entry.pageIndex + 1}…")
                            }
                            finalImages.addAll(staged.imageNames)
                            if (staged.isEmpty) {
                                val normalized = entry.copy(
                                    pageHash = NotebookFingerprint.emptyPageHash(entry),
                                    contentHash = NotebookFingerprint.emptyPageContentHash(entry),
                                    pageBlobName = null
                                )
                                normalizedEntries.add(normalized)
                                preparedPages.add(normalized to PreparedPageSource.Empty)
                            } else if (!metadataOrIdentityChanged) {
                                val normalized = source.copy(contentHash = source.contentHash ?: staged.contentHash)
                                normalizedEntries.add(normalized)
                                preparedPages.add(normalized to PreparedPageSource.StagedBlob(staged.file, staged.strokeCount))
                            } else {
                                val decoded = decodeBinaryOrGzipFile(staged.file)
                                    ?: error("Corrupted staged page blob for page ${entry.pageIndex + 1}.")
                                val newHash = NotebookFingerprint.pageHash(entry, decoded)
                                val newContentHash = NotebookFingerprint.pageContentHash(entry, decoded)
                                val newBlob = NotebookFingerprint.pageBlobName(merged.id, entry.id, newHash)
                                val normalized = entry.copy(
                                    pageHash = newHash,
                                    contentHash = newContentHash,
                                    pageBlobName = newBlob
                                )
                                stagedPagesToUpload.add(normalized to staged.file)
                                normalizedEntries.add(normalized)
                                preparedPages.add(normalized to PreparedPageSource.StagedBlob(staged.file, staged.strokeCount))
                            }
                        }
                    }
                }
            }
        }

        // Ensure all referenced PDFs and images exist locally & remotely
        restorePdfs(merged.id, merged.title, merged.pdfFileName, normalizedEntries, onStatus)
        val mainPdfId = uploadMissingPdfs(merged.id, merged.title, merged.pdfFileName, normalizedEntries, onStatus)
        // Stage any remote-only images needed locally before uploading local-only images
        restoreImagesV2(merged.id, merged.title, finalImages, failIfMissingRemote = false, onStatus = onStatus)
        uploadMissingImages(merged.id, merged.title, finalImages, onStatus)

        val existingPages = remotePageBlobs.getOrPut(merged.id) { mutableMapOf() }
        val pendingLocalPages = localPagesToUpload.filter { (entry, _) ->
            val blobName = entry.pageBlobName
            !blobName.isNullOrBlank() && blobName !in existingPages
        }
        val pendingStagedPages = stagedPagesToUpload.filter { (entry, _) ->
            val blobName = entry.pageBlobName
            !blobName.isNullOrBlank() && blobName !in existingPages
        }
        val totalUploads = pendingLocalPages.size + pendingStagedPages.size
        var uploadIndex = 0
        for ((entry, localEntity) in pendingLocalPages) {
            checkpoint()
            uploadIndex++
            if (totalUploads > 1) {
                onStatus?.invoke("Uploading \"$label\" — page $uploadIndex/$totalUploads…")
            }
            uploadPageBlobFromEntity(merged.id, entry, localEntity)
        }
        for ((entry, stagedFile) in pendingStagedPages) {
            checkpoint()
            val blobName = entry.pageBlobName?.takeIf { it.isNotBlank() } ?: continue
            if (blobName in existingPages) continue
            uploadIndex++
            if (totalUploads > 1) {
                onStatus?.invoke("Uploading \"$label\" — page $uploadIndex/$totalUploads…")
            }
            if (isGzipFile(stagedFile)) {
                val uploaded = apiClient.uploadAppDataFileFromFile(
                    token = token,
                    existingFileId = null,
                    name = blobName,
                    mimeType = "application/gzip",
                    file = stagedFile,
                    appProperties = mapOf(
                        "noteit_id" to merged.id,
                        "noteit_kind" to DriveSyncPlanner.KIND_NOTEBOOK_PAGE
                    ),
                    canContinue = canApply
                )
                existingPages[blobName] = uploaded
            } else {
                val decoded = decodeBinaryOrGzipFile(stagedFile)
                    ?: error("Corrupted staged page blob for page ${entry.pageIndex + 1}.")
                uploadPageBlobFromContent(merged.id, entry, decoded)
            }
        }

        val finalManifest = merged.copy(
            pages = normalizedEntries,
            images = finalImages.toList(),
            hasPdfBackground = merged.pdfFileName != null || normalizedEntries.any { it.pdfFileName != null }
        )
        val uploadedManifest = uploadManifestFile(notebook, finalManifest, remoteItem, recordPending = false)
        materializeStagedImages(merged.id, finalImages)
        val mergedPageEntities = materializePreparedPages(merged.id, preparedPages)
        applyManifestPages(notebook, uploadedManifest, finalManifest, mergedPageEntities, mainPdfId, conflict = false)
        restoreStaging.clearNotebook(merged.id)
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
                pageBlobName = if (p.content.isEmpty) null else NotebookFingerprint.pageBlobName(bundle.id, p.id, hash),
                contentHash = NotebookFingerprint.pageContentHash(p)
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
        val existingPages = remotePageBlobs.getOrPut(bundle.id) { mutableMapOf() }
        val toUploadPages = computePagesToUpload(manifest, existingPages.keys)
        for ((idx, entry) in toUploadPages.withIndex()) {
            if (toUploadPages.size > 1) {
                onStatus?.invoke("Uploading \"$label\" — page ${idx + 1}/${toUploadPages.size}…")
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

    private fun allReferencedAssetsPresentLocally(manifest: NotebookManifestV2): Boolean {
        for (name in pdfNames(manifest.pdfFileName, manifest.pages)) {
            val file = repository.pdfFile(name)
            if (!file.isFile || file.length() <= 0L) return false
        }
        for (name in manifest.images.distinct()) {
            val file = repository.imageFile(name)
            if (!file.isFile || file.length() <= 0L) return false
        }
        return true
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
        val remoteFingerprint = NotebookFingerprint.of(manifest)
        if (expected != null && !conflict && !expected.dirty && expected.remoteRevision != "recover") {
            val savedBase = repository.notebookBase(expected.id)
                ?.let { runCatching { json.decodeFromString<NotebookFingerprint>(it) }.getOrNull() }
            if (savedBase != null &&
                savedBase == remoteFingerprint &&
                expected.isDeleted == (states[manifest.id] == NotebookState.TRASHED) &&
                repository.countPages(expected.id) == manifest.pages.size &&
                allReferencedAssetsPresentLocally(manifest)
            ) {
                val mainPdfId = manifest.pdfFileName?.let { sources[manifest.id to "${manifest.id}.source.pdf"]?.id }
                    ?: expected.driveSourcePdfFileId
                acknowledge(expected, remoteItem, remoteFingerprint, mainPdfId)
                restoreStaging.clearNotebook(manifest.id)
                return
            }
        }
        restoreStaging.pruneNotebook(
            manifest.id,
            manifest.pages.mapNotNull { it.pageBlobName?.takeIf(String::isNotBlank) }.toSet(),
            manifest.images.toSet()
        )
        restorePdfs(manifest.id, manifest.title, manifest.pdfFileName, manifest.pages, onStatus)
        restoreImagesV2(manifest.id, manifest.title, manifest.images, failIfMissingRemote = true, onStatus = onStatus)

        // Reuse unchanged local pages so pulling a 1-page edit on a 100-page notebook downloads only 1 page!
        val nonEmptyManifestPageIds = manifest.pages.mapNotNullTo(HashSet()) {
            if (it.pageBlobName.isNullOrBlank()) null else it.id
        }
        val localReuse = mutableMapOf<String, Triple<String, PageEntity, Int>>()
        if (expected != null && nonEmptyManifestPageIds.isNotEmpty()) {
            val existingPages = repository.getPages(expected.id)
            for (p in existingPages) {
                if (p.id !in nonEmptyManifestPageIds) continue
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
                localReuse[p.id] = Triple(hash, p, content.strokes.size)
            }
        }

        val sortedEntries = manifest.pages.sortedBy { it.pageIndex }
        val totalBlobsToFetch = sortedEntries.count { entry ->
            !entry.isSparseEmpty() && localReuse[entry.id]?.takeIf { it.first == entry.pageHash } == null
        }
        var processedBlobs = 0
        var resumedFromCache = 0
        val preparedPages = sortedEntries.map { entry ->
            checkpoint()
            if (entry.pageBlobName.isNullOrBlank()) {
                // Already validated against emptyPageHash in readManifestV2.
                entry to PreparedPageSource.Empty
            } else if (NotebookFingerprint.matchesEmptyPageHash(entry)) {
                entry to PreparedPageSource.Empty
            } else {
                val reused = localReuse[entry.id]?.takeIf { it.first == entry.pageHash }
                if (reused != null) {
                    entry to PreparedPageSource.LocalReuse(reused.second, reused.third)
                } else {
                    val nextIndex = processedBlobs + 1
                    val staged = ensureStagedPageBlob(manifest.id, entry) {
                        if (totalBlobsToFetch > 1) {
                            val verb = if (resumedFromCache > 0) "Resuming" else "Downloading"
                            onStatus?.invoke("$verb \"$label\" — page $nextIndex/$totalBlobsToFetch…")
                        }
                    }
                    processedBlobs++
                    if (staged.fromCache) resumedFromCache++
                    entry to if (staged.isEmpty) {
                        PreparedPageSource.Empty
                    } else {
                        PreparedPageSource.StagedBlob(staged.file, staged.strokeCount)
                    }
                }
            }
        }

        materializeStagedImages(manifest.id, manifest.images)
        val pageEntities = materializePreparedPages(manifest.id, preparedPages, reuseLocalFiles = !conflict)
        val mainPdfId = manifest.pdfFileName?.let { sources[manifest.id to "${manifest.id}.source.pdf"]?.id }
        applyManifestPages(expected, remoteItem, manifest, pageEntities, mainPdfId, conflict, precomputedFingerprint = remoteFingerprint)
        restoreStaging.clearNotebook(manifest.id)
    }

    private fun materializePreparedPages(
        notebookId: String,
        preparedPages: List<Pair<PageManifestEntry, PreparedPageSource>>,
        reuseLocalFiles: Boolean = true
    ): List<PageEntity> = preparedPages.map { (entry, source) ->
        checkpoint()
        val (contentRef, strokeCount) = when (source) {
            PreparedPageSource.Empty -> "" to 0
            is PreparedPageSource.LocalReuse -> {
                val existingRef = source.page.contentJson
                val existingFile = if (PageContentStorage.isBinaryRef(existingRef)) {
                    PageContentStorage.resolveExternalFile(existingRef)?.takeIf { it.isFile && it.length() > 0L }
                } else {
                    null
                }
                val resolvedStrokes = source.strokeCount ?: source.page.strokeCount
                when {
                    reuseLocalFiles && entry.id == source.page.id && existingFile != null ->
                        existingRef to resolvedStrokes
                    existingFile != null ->
                        PageContentStorage.stageVerifiedBinaryFile(existingFile) to resolvedStrokes
                    else -> {
                        val content = PageContentSerializer.decodeOrNull(existingRef)
                            ?: error("Could not read reused local page ${entry.pageIndex + 1}.")
                        PageContentStorage.stageBinary(content) to content.strokes.size
                    }
                }
            }
            is PreparedPageSource.StagedBlob ->
                PageContentStorage.stageVerifiedBinaryFile(source.file) to source.strokeCount
        }
        PageEntity(
            id = entry.id,
            notebookId = notebookId,
            pageIndex = entry.pageIndex,
            widthPt = entry.widthPt,
            heightPt = entry.heightPt,
            template = entry.template,
            paperColorHex = entry.paperColorHex,
            bookmarkLabel = entry.bookmarkLabel,
            bookmarkColorHex = entry.bookmarkColorHex,
            pdfFileName = entry.pdfFileName,
            pdfPageIndex = entry.pdfPageIndex,
            contentJson = contentRef,
            strokeCount = strokeCount,
            updatedAt = entry.updatedAt
        )
    }

    private suspend fun ensureStagedPageBlob(
        notebookId: String,
        entry: PageManifestEntry,
        onBeforeDownload: () -> Unit
    ): StagedPageResult {
        val blobName = entry.pageBlobName?.takeIf { it.isNotBlank() }
            ?: error("Missing page blob reference for page ${entry.pageIndex + 1}.")
        val cachedFile = restoreStaging.pageFile(notebookId, blobName)
        if (cachedFile.isFile && cachedFile.length() > 0L) {
            val cachedContent = decodeBinaryOrGzipFile(cachedFile)
            if (cachedContent != null && NotebookFingerprint.matchesPageHash(entry, cachedContent, entry.pageHash)) {
                return StagedPageResult(
                    file = cachedFile,
                    strokeCount = cachedContent.strokes.size,
                    isEmpty = cachedContent.isEmpty,
                    imageNames = cachedContent.images.mapTo(linkedSetOf()) { it.fileName },
                    fromCache = true,
                    contentHash = NotebookFingerprint.pageContentHash(entry, cachedContent)
                )
            }
            cachedFile.delete()
        }

        onBeforeDownload()
        val remoteBlob = remotePageBlobs[notebookId]?.get(blobName)
            ?: error("Missing page blob $blobName. Both versions have been kept.")
        val ok = apiClient.downloadFileToFile(
            token = token,
            fileId = remoteBlob.id,
            destFile = cachedFile,
            canContinue = canApply,
            resume = true,
            remoteVersion = remoteBlob.revision
        )
        check(ok && cachedFile.length() > 0L) { "Could not download page ${entry.pageIndex + 1}." }
        val decoded = decodeBinaryOrGzipFile(cachedFile)
        if (decoded == null) {
            cachedFile.delete()
            error("Corrupted page blob $blobName. Both versions have been kept.")
        }
        if (!NotebookFingerprint.matchesPageHash(entry, decoded, entry.pageHash)) {
            cachedFile.delete()
            error("Page hash mismatch for $blobName. Sync stopped to protect your notes.")
        }
        return StagedPageResult(
            file = cachedFile,
            strokeCount = decoded.strokes.size,
            isEmpty = decoded.isEmpty,
            imageNames = decoded.images.mapTo(linkedSetOf()) { it.fileName },
            fromCache = false,
            contentHash = NotebookFingerprint.pageContentHash(entry, decoded)
        )
    }

    private fun decodeBinaryOrGzipFile(file: File): PageContent? = runCatching {
        PushbackInputStream(BufferedInputStream(FileInputStream(file)), 2).use { pbis ->
            val magic = ByteArray(2)
            val read = pbis.read(magic)
            if (read > 0) pbis.unread(magic, 0, read)
            val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
            if (isGzip) {
                GZIPInputStream(pbis).use { gz ->
                    BoundedInputStream(gz, 64L * 1024L * 1024L).use { bounded ->
                        PageBinaryCache.readContentFromStream(bounded, expectedStamp = null)
                    }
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
        pages: List<PageManifestEntry>,
        onStatus: ((String) -> Unit)? = null
    ) {
        val label = shortTitle(notebookTitle)
        for (name in pdfNames(mainPdfName, pages)) {
            checkpoint()
            require(PageContentStorage.isSafeFileName(name)) { "Unsafe PDF name" }
            val file = repository.pdfFile(name)
            if (file.isFile && file.length() > 0L) continue
            val pdf = sources[notebookId to drivePdfName(notebookId, mainPdfName, name)]
                ?: error("Missing PDF in $notebookTitle")
            val resuming = File(file.parentFile, "${file.name}.part").let { it.isFile && it.length() > 0L }
            pdfPageCache.evictNotebook(name)
            val verb = if (resuming) "Resuming" else "Downloading"
            onStatus?.invoke("$verb PDF for \"$label\"…")
            check(
                apiClient.downloadFileToFile(
                    token = token,
                    fileId = pdf.id,
                    destFile = file,
                    canContinue = canApply,
                    onProgressBytes = onStatus?.let { cb ->
                        { bytes ->
                            val mb = String.format(java.util.Locale.US, "%.1f", bytes / (1024.0 * 1024.0))
                            cb("$verb PDF for \"$label\" ($mb MB)…")
                        }
                    },
                    resume = true,
                    remoteVersion = pdf.revision
                ) && file.length() > 0L
            )
        }
    }

    private suspend fun restoreImagesV2(
        notebookId: String,
        notebookTitle: String,
        imageNames: Collection<String>,
        failIfMissingRemote: Boolean,
        onStatus: ((String) -> Unit)? = null
    ) {
        val blobMap = remoteImageBlobs[notebookId].orEmpty()
        val label = shortTitle(notebookTitle)
        val missing = imageNames.distinct().filter { name ->
            require(PageContentStorage.isSafeFileName(name)) { "Unsafe image name" }
            val out = repository.imageFile(name)
            if (out.isFile && out.length() > 0L) return@filter false
            val staged = restoreStaging.imageFile(notebookId, name)
            !(staged.isFile && staged.length() > 0L)
        }
        for ((idx, name) in missing.withIndex()) {
            checkpoint()
            val remote = blobMap[NotebookFingerprint.imageBlobName(notebookId, name)]
            if (remote == null) {
                if (failIfMissingRemote) error("Missing image $name in $notebookTitle")
                continue
            }
            if (missing.size > 1) {
                onStatus?.invoke("Downloading photos for \"$label\" (${idx + 1}/${missing.size})…")
            }
            val staged = restoreStaging.imageFile(notebookId, name)
            check(
                apiClient.downloadFileToFile(
                    token = token,
                    fileId = remote.id,
                    destFile = staged,
                    canContinue = canApply,
                    resume = true,
                    remoteVersion = remote.revision
                ) && staged.length() > 0L
            )
        }
    }

    private fun materializeStagedImages(
        notebookId: String,
        imageNames: Collection<String>
    ) {
        for (name in imageNames.distinct()) {
            checkpoint()
            val out = repository.imageFile(name)
            if (out.isFile && out.length() > 0L) continue
            val staged = restoreStaging.imageFile(notebookId, name)
            if (staged.isFile && staged.length() > 0L) {
                PageContentStorage.writeAtomically(out) { fos ->
                    staged.inputStream().buffered().use { it.copyTo(fos) }
                }
            }
        }
    }

    private suspend fun applyManifestPages(
        expected: NotebookEntity?,
        uploadedItem: RemoteDriveItem,
        manifest: NotebookManifestV2,
        pageEntities: List<PageEntity>,
        mainPdfRemoteId: String?,
        conflict: Boolean,
        precomputedFingerprint: NotebookFingerprint? = null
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
            fingerprints = json.encodeToString(precomputedFingerprint ?: NotebookFingerprint.of(manifest)),
            pages = pageEntities,
            conflict = conflict,
            canApply = canApply
        )
        clearPendingUploads(manifest.id)
    }

    /** Best-effort deletion of replaced page blobs, unused images, orphaned PDFs, and superseded v1 `.noteit.gz` files. */
    private suspend fun cleanupOrphansBestEffort(
        manifest: NotebookManifestV2,
        supersededV1: List<RemoteDriveItem>
    ) {
        val pageMap = remotePageBlobs[manifest.id]
        val imageMap = remoteImageBlobs[manifest.id]
        val pdfBlobs = sources.entries.filter { it.key.first == manifest.id }.map { it.value }
        val orphans = computeOrphanBlobsToDelete(
            manifest = manifest,
            remotePageBlobs = pageMap?.values?.toList().orEmpty(),
            remoteImageBlobs = imageMap?.values?.toList().orEmpty(),
            legacyV1Items = supersededV1,
            remotePdfBlobs = pdfBlobs
        )
        for (orphan in orphans) {
            val deleted = runCatching { apiClient.deleteFilePermanently(token, orphan.id) }.isSuccess
            if (deleted) {
                if (orphan.itemKind == DriveSyncPlanner.KIND_NOTEBOOK_PAGE) pageMap?.remove(orphan.name)
                if (orphan.itemKind == DriveSyncPlanner.KIND_NOTEBOOK_IMAGE) imageMap?.remove(orphan.name)
                if (orphan.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF) sources.remove(manifest.id to orphan.name)
            }
        }
    }

    private suspend fun acknowledge(
        nb: NotebookEntity,
        item: RemoteDriveItem,
        base: NotebookFingerprint,
        source: String?
    ) {
        checkpoint()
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
            val downloaded = apiClient.downloadFileToFile(
                token,
                item.id,
                tmpFile,
                canApply,
                maxBytes = GoogleDriveApiClient.DEFAULT_MAX_DOWNLOAD_BYTES
            )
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
                        BoundedInputStream(gz, 32L * 1024L * 1024L).use { bounded ->
                            json.decodeFromStream<NotebookManifestV2>(bounded)
                        }
                    }
                } else {
                    BoundedInputStream(pbis, 32L * 1024L * 1024L).use { bounded ->
                        json.decodeFromStream<NotebookManifestV2>(bounded)
                    }
                }
            }
        } finally {
            tmpFile.delete()
        }
        check(item.noteItId == null || item.noteItId == manifest.id)
        check(
            manifest.schemaVersion == 2 &&
                manifest.pages.isNotEmpty() &&
                PageContentStorage.isSafeFileName(manifest.id) &&
                manifest.pages.all {
                    PageContentStorage.isSafeFileName(it.id) &&
                        if (it.pageBlobName == null) {
                            NotebookFingerprint.matchesEmptyPageHash(it)
                        } else {
                            PageContentStorage.isSafeFileName(it.pageBlobName)
                        }
                } &&
                manifest.pages.map { it.id }.distinct().size == manifest.pages.size &&
                manifest.pages.map { it.pageIndex }.sorted() == manifest.pages.indices.toList() &&
                manifest.images.all { PageContentStorage.isSafeFileName(it) }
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
        val bundle = fetchLegacyNotebookBundle(token, item.id, label, onStatus, remoteRevision = item.revision)
            ?: error("Could not read ${item.name}. Both versions have been kept.")
        check(item.noteItId == null || item.noteItId == bundle.id)
        check(
            bundle.schemaVersion == 1 && bundle.pages.isNotEmpty() &&
                PageContentStorage.isSafeFileName(bundle.id) &&
                bundle.pages.all { PageContentStorage.isSafeFileName(it.id) } &&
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
        onStatus: ((String) -> Unit)?,
        remoteRevision: String? = null
    ): NotebookExportBundle? {
        val destFile = restoreStaging.legacyBundleFile(fileId)
        val resuming = File(destFile.parentFile, "${destFile.name}.part").let { it.isFile && it.length() > 0L }
        val verb = if (resuming) "Resuming" else "Downloading"
        val downloaded = apiClient.downloadFileToFile(
            token = token,
            fileId = fileId,
            destFile = destFile,
            canContinue = canApply,
            onProgressBytes = onStatus?.let { cb ->
                { bytes ->
                    val mb = String.format(java.util.Locale.US, "%.1f", bytes / (1024.0 * 1024.0))
                    cb("$verb \"$label\" ($mb MB)…")
                }
            },
            resume = true,
            remoteVersion = remoteRevision
        )
        if (!downloaded || destFile.length() == 0L) return null
        return try {
            runCatching {
                PushbackInputStream(BufferedInputStream(FileInputStream(destFile)), 2).use { pbis ->
                    val magic = ByteArray(2)
                    val read = pbis.read(magic)
                    if (read > 0) pbis.unread(magic, 0, read)
                    val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
                    if (isGzip) {
                        GZIPInputStream(pbis).use { gz ->
                            BoundedInputStream(gz, 128L * 1024L * 1024L).use { bounded ->
                                json.decodeFromStream<NotebookExportBundle>(bounded)
                            }
                        }
                    } else {
                        BoundedInputStream(pbis, 128L * 1024L * 1024L).use { bounded ->
                            json.decodeFromStream<NotebookExportBundle>(bounded)
                        }
                    }
                }
            }.getOrNull()
        } finally {
            destFile.delete()
        }
    }

    private suspend fun restoreLegacyAssets(
        bundle: NotebookExportBundle,
        assets: Map<Pair<String?, String>, RemoteDriveItem> = sources
    ) {
        for (name in bundle.pages.flatMap { it.content.images }.map { it.fileName }.distinct()) {
            checkpoint()
            require(PageContentStorage.isSafeFileName(name)) { "Unsafe image name" }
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
            require(PageContentStorage.isSafeFileName(name)) { "Unsafe PDF name" }
            val file = repository.pdfFile(name)
            if (file.length() > 0L) continue
            val pdf = assets[bundle.id to drivePdfName(bundle.id, bundle.pdfFileName, name)]
                ?: error("Missing PDF in ${bundle.title}")
            pdfPageCache.evictNotebook(name)
            check(
                apiClient.downloadFileToFile(
                    token = token,
                    fileId = pdf.id,
                    destFile = file,
                    canContinue = canApply,
                    resume = true,
                    remoteVersion = pdf.revision
                ) && file.length() > 0L
            )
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

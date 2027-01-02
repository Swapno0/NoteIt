package com.noteit.app.documents

import com.noteit.app.sync.DriveRevisionConflictException
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncMetadataStore
import com.noteit.app.sync.revision
import com.noteit.app.sync.shouldAbortSyncPass
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/** Immutable revision records avoid last-writer-wins loss. Attachments are uploaded before their manifest. */
class DocumentSync(
    private val store: DocumentStore,
    private val api: GoogleDriveApiClient,
    private val folderStore: DocumentFolderStore? = null,
    private val syncMeta: SyncMetadataStore? = null
) {
    companion object {
        const val FOLDERS_KIND = "document_folders"
        const val FOLDERS_FILE_NAME = "document_folders.json"
        const val FOLDERS_NOTEIT_ID = "document_folders_index"
    }

    val failedDocuments = mutableListOf<String>()

    private fun attachmentMimeType(name: String): String = when {
        name.endsWith(".pdf") -> "application/pdf"
        name.endsWith(".m4a") -> "audio/mp4"
        name.endsWith(".mp3") -> "audio/mpeg"
        name.endsWith(".wav") -> "audio/wav"
        name.endsWith(".ogg") -> "audio/ogg"
        name.endsWith(".aac") -> "audio/aac"
        name.endsWith(".png") -> "image/png"
        name.endsWith(".webp") -> "image/webp"
        else -> "image/jpeg"
    }

    suspend fun sync(
        token: String,
        items: List<RemoteDriveItem>,
        canContinue: () -> Boolean,
        archivedPurgedDocIds: Set<String> = emptySet()
    ): Int {
        fun checkActive() { check(canContinue()) { "Document sync paused while editing" } }
        store.flushPendingSaves() // Drain queued local saves before taking a snapshot.
        checkActive()
        if (!store.loaded.value) store.refresh()
        var syncedCount = 0
        syncedCount += syncFolders(token, items, canContinue)
        val media = items.filter { !it.trashed && it.itemKind == "document_attachment" }.associateBy { it.name }.toMutableMap()
        val mediaByDoc = items.filter { !it.trashed && it.itemKind == "document_attachment" }.groupBy { it.noteItId }
        val grouped = items.filter { !it.trashed && it.itemKind == "text_document" && it.name.split('.').size == 5 }.groupBy { it.noteItId }
        val remoteLoosePurged = items.filter { !it.trashed }
            .mapNotNull { DocumentRevisions.parsePurgeDocId(it.name, it.itemKind, it.noteItId) }
            .toSet()
        val remotePurged = remoteLoosePurged + archivedPurgedDocIds
        val localPurged = store.purgedIds()
        for (id in localPurged - remotePurged) {
            checkActive()
            api.uploadAppDataFile(
                token, null, DocumentRevisions.purgeFileName(id), "application/json", "{}".toByteArray(),
                mapOf("noteit_kind" to DocumentRevisions.PURGE_KIND, "noteit_id" to id)
            )
            syncedCount++
        }
        val allPurged = localPurged + remotePurged
        val existingLocalDocIds = store.existingDocumentIds()
        val activePurgeTargets = allPurged.filter { id ->
            grouped[id].orEmpty().isNotEmpty() ||
                mediaByDoc[id].orEmpty().isNotEmpty() ||
                id in existingLocalDocIds ||
                (id in remoteLoosePurged && id !in localPurged)
        }
        val purgedIdsWithRemoteMedia = activePurgeTargets.filter { mediaByDoc[it].orEmpty().isNotEmpty() }
        for (id in activePurgeTargets) {
            checkActive()
            val existsLocally = id in existingLocalDocIds
            if (id !in localPurged && existsLocally) {
                val local = runCatching { store.load(id) }.getOrNull()
                val base = store.syncedRevision(id)
                if (local != null && !local.deleted && local.revision != base) {
                    val copyId = DocumentRevisions.conflictId("purge:$id:${local.revision}")
                    if (copyId !in allPurged && !store.file(copyId).exists()) {
                        store.save(
                            local.copy(
                                id = copyId,
                                title = DocumentRevisions.conflictCopyTitle(local.title, " (Offline edits)"),
                                deleted = true,
                                revision = copyId
                            ),
                            notify = false
                        )
                    }
                }
            }
            grouped[id].orEmpty().forEach { item ->
                checkActive()
                api.deleteFilePermanently(token, item.id)
            }
            if (existsLocally || (id in remoteLoosePurged && id !in localPurged)) {
                store.deleteDocumentPermanently(
                    id,
                    notify = false,
                    recordLocalPurge = id !in archivedPurgedDocIds
                )
            }
        }
        suspend fun upload(doc: TextDocument, parent: String): String {
            for (name in doc.blocks.mapNotNull { it.attachment }.distinct()) {
                checkActive()
                if (name !in media) {
                    val file = store.attachment(name)
                    check(file.exists()) { "Missing attachment $name; document kept locally" }
                    val mimeType = attachmentMimeType(name)
                    media[name] = api.uploadAppDataFileFromFile(token, null, name, mimeType, file,
                        mapOf("noteit_kind" to "document_attachment", "noteit_id" to doc.id), canContinue = canContinue)
                }
            }
            checkActive()
            val ancestor = if (parent == doc.revision) "root" else parent
            val name = "document.${doc.id}.${doc.revision}.$ancestor.json"
            if (items.none { !it.trashed && it.name == name }) {
                val temp = File(store.root, "upload-${doc.id}.tmp")
                try {
                    temp.writeText(store.json.encodeToString(doc))
                    store.recordKnownRevision(doc.id, doc.revision)
                    api.uploadAppDataFileFromFile(token, null, name, "application/json", temp,
                        mapOf("noteit_kind" to "text_document", "noteit_id" to doc.id), canContinue = canContinue)
                    syncedCount++
                } finally { temp.delete() }
            }
            // Persist base & known revision immediately before checkActive() so an interrupted sync cannot lose ancestry.
            store.recordSyncedRevision(doc.id, doc.revision)
            store.recordKnownRevision(doc.id, doc.revision)
            checkActive()
            return name
        }
        suspend fun download(item: RemoteDriveItem): TextDocument {
            checkActive()
            val temp = File(store.root, "download-${UUID.randomUUID()}.tmp")
            try {
                check(api.downloadFileToFile(token, item.id, temp, canContinue, maxBytes = 16L * 1024L * 1024L)) { "Document download interrupted" }
                check(temp.length() <= 16 * 1024 * 1024) { "Document is too large to open safely" }
                val doc = store.json.decodeFromString<TextDocument>(temp.readText())
                require(doc.id == item.noteItId)
                for (name in doc.blocks.mapNotNull { it.attachment }.distinct()) {
                    checkActive()
                    val dest = store.attachment(name)
                    if (!dest.exists()) {
                        val remote = media[name] ?: error("Attachment is not yet available; retry sync")
                        val partial = File(dest.absolutePath + ".download")
                        try {
                            check(api.downloadFileToFile(token, remote.id, partial, canContinue))
                            checkActive(); check(partial.renameTo(dest))
                        } finally { partial.delete() }
                    }
                }
                syncedCount++
                return doc
            } finally { temp.delete() }
        }
        val summariesById = store.summaries.value.associateBy { it.id }
        val ids = (summariesById.keys + grouped.keys.filterNotNull()).distinct()
        for (id in ids) {
            if (id in allPurged) continue
            checkActive()
            try {
                val remote = grouped[id].orEmpty()
                val headNames = DocumentRevisions.heads(remote.map { it.name }).toSet()
                // Pick the newest modification time on multi-head conflicts rather than alphabetical revision UUID.
                val heads = remote.filter { it.name in headNames }
                    .distinctBy { it.name }
                    .sortedWith(compareBy<RemoteDriveItem>({ it.modifiedTimeMs }, { it.name }))
                val base = store.syncedRevision(id)
                val winner = heads.lastOrNull()
                val winnerRevision = winner?.name?.split('.')?.get(2)
                val summary = summariesById[id]
                if (summary != null &&
                    winner != null &&
                    heads.size == 1 &&
                    summary.revision == winnerRevision &&
                    base == winnerRevision &&
                    DocumentRevisions.prunableAncestors(remote, winner.name).isEmpty()
                ) {
                    continue
                }
                val local = if (store.file(id).exists()) store.load(id) else null
                val knownRevs = store.knownRevisions(id)
                if (winner == null) { if (local != null) upload(local, "root"); continue }
                // Every competing remote head (excluding our own superseded heads) is preserved as a deterministic conflict copy.
                for (head in heads.dropLast(1)) {
                    checkActive()
                    val headRev = head.name.split('.').getOrNull(2)
                    if (headRev != null && headRev in knownRevs) continue
                    val copyId = DocumentRevisions.conflictId(head.name)
                    if (copyId in allPurged || store.file(copyId).exists()) continue
                    val other = download(head)
                    checkActive()
                    if (local != null && other.sameContentAs(local)) continue
                    store.save(
                        other.copy(
                            id = copyId,
                            title = DocumentRevisions.conflictCopyTitle(other.title, " (conflict copy)"),
                            revision = copyId
                        ),
                        false
                    )
                }
                val boundedParents = DocumentRevisions.boundedParentSegment(heads.map { it.name.split('.')[2] })
                var winnerDownloaded = false
                var downloadedRev: String? = null
                if (local != null && local.revision != base && local.revision != winnerRevision) {
                    if (DocumentRevisions.isKnownAncestor(base, winnerRevision, knownRevs)) {
                        val uploadedName = upload(local, boundedParents)
                        DocumentRevisions.prunableAncestors(remote, uploadedName).forEach { old ->
                            runCatching { api.deleteFilePermanently(token, old.id) }
                        }
                        continue
                    }
                    val downloaded = download(winner)
                    winnerDownloaded = true
                    downloadedRev = downloaded.revision
                    checkActive()
                    if (!local.sameContentAs(downloaded)) {
                        val copyId = DocumentRevisions.conflictId("$id:${local.revision}")
                        if (copyId !in allPurged && !store.file(copyId).exists()) {
                            store.save(
                                local.copy(
                                    id = copyId,
                                    title = DocumentRevisions.conflictCopyTitle(local.title, " (local conflict copy)"),
                                    revision = copyId
                                ),
                                false
                            )
                        }
                    }
                    check(store.saveIfRevisionMatches(downloaded, expectedRevision = local.revision, notify = false)) {
                        "Document changed locally during sync; will retry."
                    }
                    if (winnerRevision != null) {
                        store.recordKnownRevision(id, winnerRevision)
                        if (heads.size == 1) store.recordSyncedRevision(id, winnerRevision)
                    }
                }
                if (!winnerDownloaded && local?.revision != winnerRevision) {
                    val downloaded = download(winner)
                    downloadedRev = downloaded.revision
                    checkActive()
                    check(store.saveIfRevisionMatches(downloaded, expectedRevision = local?.revision, notify = false)) {
                        "Document changed locally during sync; will retry."
                    }
                    if (winnerRevision != null) {
                        store.recordKnownRevision(id, winnerRevision)
                        if (heads.size == 1) store.recordSyncedRevision(id, winnerRevision)
                    }
                }
                checkActive()
                if (heads.size > 1) {
                    val expectedMergeRev = downloadedRev ?: local?.revision
                    val resolved = store.load(id).copy(revision = DocumentRevisions.conflictId("merge:" + heads.joinToString("|") { it.name }))
                    check(store.saveIfRevisionMatches(resolved, expectedRevision = expectedMergeRev, notify = false)) {
                        "Document changed locally during sync; will retry."
                    }
                    val uploadedName = upload(resolved, boundedParents)
                    DocumentRevisions.prunableAncestors(remote, uploadedName).forEach { old ->
                        runCatching { api.deleteFilePermanently(token, old.id) }
                    }
                } else {
                    store.recordSyncedRevision(id, winnerRevision)
                    val settledRev = downloadedRev ?: local?.revision
                    if (settledRev == winnerRevision) {
                        DocumentRevisions.prunableAncestors(remote, winner.name).forEach { old ->
                            runCatching { api.deleteFilePermanently(token, old.id) }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (shouldAbortSyncPass(t, canContinue)) throw t
                failedDocuments.add(summariesById[id]?.title?.ifBlank { id } ?: id)
            }
        }
        // Publish newly created conflict copies in the next pass as well as keep them locally.
        for (summary in store.summaries.value.filter { it.id !in ids && it.id !in allPurged }) {
            checkActive()
            try {
                upload(store.load(summary.id), "root")
            } catch (t: Throwable) {
                if (shouldAbortSyncPass(t, canContinue)) throw t
                failedDocuments.add(summary.title.ifBlank { summary.id })
            }
        }
        // Only remove purged documents' Drive attachments AFTER all remote docs & conflict copies have been pulled and reconciled.
        if (purgedIdsWithRemoteMedia.isNotEmpty() && failedDocuments.isEmpty()) {
            val liveAttachments = store.referencedAttachmentsExcluding(allPurged)
            if (liveAttachments != null) {
                for (id in purgedIdsWithRemoteMedia) {
                    mediaByDoc[id].orEmpty().forEach { item ->
                        if (item.name !in liveAttachments) {
                            checkActive()
                            api.deleteFilePermanently(token, item.id)
                            media.remove(item.name)
                        }
                    }
                }
            }
        }
        return syncedCount
    }

    private suspend fun syncFolders(
        token: String,
        initialItems: List<RemoteDriveItem>,
        canContinue: () -> Boolean
    ): Int {
        val folders = folderStore ?: return 0
        fun checkActive() { check(canContinue()) { "Document sync paused while editing" } }
        var items = initialItems
        for (attempt in 0..2) {
            checkActive()
            val local = folders.getSnapshot()
            val remoteMatches = items
                .filter { !it.trashed && (it.itemKind == FOLDERS_KIND || it.name == FOLDERS_FILE_NAME) }
                .sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            val remoteMeta = remoteMatches.firstOrNull()
            val duplicates = remoteMatches.drop(1)
            val remoteRev = remoteMeta?.revision
            val lastRev = syncMeta?.getDocumentFoldersRevision()
            val snapshotGen = syncMeta?.getDocumentFoldersDirtyGeneration() ?: 0L
            val hasLocalData = local.folders.isNotEmpty() || local.orders.isNotEmpty()
            val localDirty = syncMeta?.isDocumentFoldersDirty() == true || (hasLocalData && remoteMeta == null)
            val remoteChanged = remoteMeta != null &&
                (duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = true))

            if (!localDirty && !remoteChanged) {
                if (remoteMeta != null && lastRev == null) {
                    syncMeta?.setDocumentFoldersRevision(remoteRev)
                }
                return 0
            }

            var remoteMerged: DocumentFoldersPayload? = null
            for (item in remoteMatches) {
                val temp = File(store.root, "download-folders-${UUID.randomUUID()}.tmp")
                val decoded = try {
                    check(
                        api.downloadFileToFile(
                            token,
                            item.id,
                            temp,
                            canContinue,
                            maxBytes = GoogleDriveApiClient.DEFAULT_MAX_DOWNLOAD_BYTES
                        )
                    ) {
                        "Document folders download interrupted"
                    }
                    checkActive()
                    runCatching { store.json.decodeFromString<DocumentFoldersPayload>(temp.readText()) }
                        .getOrNull()
                } finally {
                    temp.delete()
                }
                if (decoded != null) {
                    remoteMerged = if (remoteMerged == null) decoded else DocumentFolderLogic.mergePayloads(remoteMerged, decoded)
                }
            }

            if (!hasLocalData && remoteMerged == null) return 0

            val (changedLocally, merged) = if (remoteMerged != null) {
                folders.mergeAndSaveRemote(remoteMerged, notify = false)
            } else {
                false to folders.getSnapshot()
            }
            val shouldUpload = remoteMeta == null || duplicates.isNotEmpty() || merged != remoteMerged
            if (shouldUpload && (merged.folders.isNotEmpty() || merged.orders.isNotEmpty())) {
                checkActive()
                val bytes = store.json.encodeToString(merged).toByteArray(Charsets.UTF_8)
                val uploaded = try {
                    api.uploadAppDataFile(
                        token = token,
                        existingFileId = remoteMeta?.id,
                        name = FOLDERS_FILE_NAME,
                        mimeType = "application/json",
                        bytes = bytes,
                        appProperties = mapOf(
                            "noteit_kind" to FOLDERS_KIND,
                            "noteit_id" to FOLDERS_NOTEIT_ID
                        ),
                        expectedRevision = remoteMeta?.revision
                    )
                } catch (e: DriveRevisionConflictException) {
                    if (attempt < 2) {
                        items = api.listAppDataFiles(token)
                        continue
                    }
                    throw e
                }
                syncMeta?.setDocumentFoldersRevision(uploaded.revision)
                syncMeta?.clearDocumentFoldersDirtyIfUnchanged(snapshotGen)
                duplicates.forEach { dup ->
                    runCatching { api.deleteFilePermanently(token, dup.id) }
                }
                return 1
            }
            if (remoteMeta != null) {
                syncMeta?.setDocumentFoldersRevision(remoteRev)
                syncMeta?.clearDocumentFoldersDirtyIfUnchanged(snapshotGen)
            }
            return if (changedLocally) 1 else 0
        }
        return 0
    }
}

package com.noteit.app.documents

import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.RemoteDriveItem
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/** Immutable revision records avoid last-writer-wins loss. Attachments are uploaded before their manifest. */
class DocumentSync(
    private val store: DocumentStore,
    private val api: GoogleDriveApiClient,
    private val folderStore: DocumentFolderStore? = null
) {
    companion object {
        const val FOLDERS_KIND = "document_folders"
        const val FOLDERS_FILE_NAME = "document_folders.json"
        const val FOLDERS_NOTEIT_ID = "document_folders_index"
    }

    suspend fun sync(token: String, items: List<RemoteDriveItem>, canContinue: () -> Boolean): Int {
        fun checkActive() { check(canContinue()) { "Document sync paused while editing" } }
        store.scope.async { }.await() // Drain queued local saves before taking a snapshot.
        checkActive()
        store.refresh()
        var syncedCount = 0
        syncedCount += syncFolders(token, items, canContinue)
        val media = items.filter { !it.trashed && it.itemKind == "document_attachment" }.associateBy { it.name }.toMutableMap()
        val mediaByDoc = items.filter { !it.trashed && it.itemKind == "document_attachment" }.groupBy { it.noteItId }
        val grouped = items.filter { !it.trashed && it.itemKind == "text_document" && it.name.split('.').size == 5 }.groupBy { it.noteItId }
        val remotePurged = items.filter { !it.trashed }
            .mapNotNull { DocumentRevisions.parsePurgeDocId(it.name, it.itemKind, it.noteItId) }
            .toSet()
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
        val liveLocalAttachments = if (allPurged.isNotEmpty()) {
            store.referencedAttachmentsExcluding(allPurged)
        } else {
            emptySet()
        }
        for (id in allPurged) {
            checkActive()
            if (id !in localPurged && store.file(id).exists()) {
                val local = runCatching { store.load(id) }.getOrNull()
                val base = store.syncPrefs.getString("base-$id", null)
                if (local != null && !local.deleted && local.revision != base) {
                    val copyId = DocumentRevisions.conflictId("purge:$id:${local.revision}")
                    if (copyId !in allPurged && !store.file(copyId).exists()) {
                        store.save(
                            local.copy(
                                id = copyId,
                                title = local.title + " (Offline edits)",
                                deleted = true,
                                revision = copyId
                            ),
                            notify = false
                        )
                    }
                }
            }
            val safeAttachments = if (id !in localPurged && store.file(id).exists()) {
                store.referencedAttachmentsExcluding(allPurged)
            } else {
                liveLocalAttachments
            }
            grouped[id].orEmpty().forEach { item ->
                checkActive()
                api.deleteFilePermanently(token, item.id)
            }
            if (safeAttachments != null) {
                mediaByDoc[id].orEmpty().forEach { item ->
                    if (item.name !in safeAttachments) {
                        checkActive()
                        api.deleteFilePermanently(token, item.id)
                        media.remove(item.name)
                    }
                }
            }
            if (id !in localPurged || store.file(id).exists()) {
                store.deleteDocumentPermanently(id, notify = false)
            }
        }
        suspend fun upload(doc: TextDocument, parent: String) {
            for (name in doc.blocks.mapNotNull { it.attachment }.distinct()) {
                checkActive()
                if (name !in media) {
                    val file = store.attachment(name)
                    check(file.exists()) { "Missing attachment $name; document kept locally" }
                    val mimeType = when {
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
        }
        suspend fun download(item: RemoteDriveItem): TextDocument {
            checkActive()
            val temp = File(store.root, "download-${UUID.randomUUID()}.tmp")
            try {
                check(api.downloadFileToFile(token, item.id, temp, canContinue)) { "Document download interrupted" }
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
        val ids = (store.summaries.value.map { it.id } + grouped.keys.filterNotNull()).distinct()
        for (id in ids) {
            if (id in allPurged) continue
            checkActive()
            val remote = grouped[id].orEmpty()
            val headNames = DocumentRevisions.heads(remote.map { it.name }).toSet()
            // Pick the newest modification time on multi-head conflicts rather than alphabetical revision UUID.
            val heads = remote.filter { it.name in headNames }
                .distinctBy { it.name }
                .sortedWith(compareBy<RemoteDriveItem>({ it.modifiedTimeMs }, { it.name }))
            val local = if (store.file(id).exists()) store.load(id) else null
            val base = store.syncPrefs.getString("base-$id", null)
            val knownRevs = store.knownRevisions(id)
            val winner = heads.lastOrNull()
            val winnerRevision = winner?.name?.split('.')?.get(2)
            if (winner == null) { if (local != null) upload(local, "root"); continue }
            // Every competing head is preserved as a deterministic conflict copy, never silently discarded.
            for (head in heads.dropLast(1)) {
                checkActive()
                val copyId = DocumentRevisions.conflictId(head.name)
                if (!store.file(copyId).exists()) {
                    val other = download(head)
                    checkActive()
                    store.save(other.copy(id = copyId, title = other.title + " (conflict copy)", revision = copyId), false)
                }
            }
            var winnerDownloaded = false
            if (local != null && local.revision != base && local.revision != winnerRevision) {
                if (DocumentRevisions.isKnownAncestor(base, winnerRevision, knownRevs)) {
                    upload(local, heads.joinToString("+") { it.name.split('.')[2] })
                    continue
                }
                val downloaded = download(winner)
                winnerDownloaded = true
                checkActive()
                if (!local.sameContentAs(downloaded)) {
                    val copyId = DocumentRevisions.conflictId("$id:${local.revision}")
                    if (!store.file(copyId).exists()) {
                        store.save(local.copy(id = copyId, title = local.title + " (local conflict copy)", revision = copyId), false)
                    }
                }
                store.save(downloaded, false)
                if (winnerRevision != null) {
                    store.recordKnownRevision(id, winnerRevision)
                    if (heads.size == 1) store.recordSyncedRevision(id, winnerRevision)
                }
            }
            if (!winnerDownloaded && local?.revision != winnerRevision) {
                val downloaded = download(winner)
                checkActive()
                store.save(downloaded, false)
                if (winnerRevision != null) {
                    store.recordKnownRevision(id, winnerRevision)
                    if (heads.size == 1) store.recordSyncedRevision(id, winnerRevision)
                }
            }
            checkActive()
            if (heads.size > 1) {
                val resolved = store.load(id).copy(revision = DocumentRevisions.conflictId("merge:" + heads.joinToString("|") { it.name }))
                store.save(resolved, false)
                upload(resolved, heads.joinToString("+") { it.name.split('.')[2] })
            } else {
                store.recordSyncedRevision(id, winnerRevision)
                val settledLocal = store.load(id)
                if (settledLocal.revision == winnerRevision) {
                    DocumentRevisions.prunableAncestors(remote, winner.name).forEach { old ->
                        runCatching { api.deleteFilePermanently(token, old.id) }
                    }
                }
            }
        }
        // Publish newly created conflict copies in the next pass as well as keep them locally.
        for (summary in store.summaries.value.filter { it.id !in ids && it.id !in allPurged }) {
            checkActive(); upload(store.load(summary.id), "root")
        }
        return syncedCount
    }

    private suspend fun syncFolders(
        token: String,
        items: List<RemoteDriveItem>,
        canContinue: () -> Boolean
    ): Int {
        val folders = folderStore ?: return 0
        fun checkActive() { check(canContinue()) { "Document sync paused while editing" } }
        checkActive()
        val local = folders.getSnapshot()
        val remoteMeta = items
            .filter { !it.trashed && (it.itemKind == FOLDERS_KIND || it.name == FOLDERS_FILE_NAME) }
            .maxByOrNull { it.modifiedTimeMs }
        val remote = if (remoteMeta != null) {
            val temp = File(store.root, "download-folders-${UUID.randomUUID()}.tmp")
            try {
                check(api.downloadFileToFile(token, remoteMeta.id, temp, canContinue)) {
                    "Document folders download interrupted"
                }
                checkActive()
                runCatching { store.json.decodeFromString<DocumentFoldersPayload>(temp.readText()) }
                    .getOrNull()
            } finally {
                temp.delete()
            }
        } else null

        if (local.folders.isEmpty() && local.orders.isEmpty() && remote == null) return 0

        val merged = if (remote != null) DocumentFolderLogic.mergePayloads(local, remote) else local
        if (merged != local) {
            folders.applyMergedPayload(merged, notify = false)
        }
        val shouldUpload = remote == null || merged != remote
        if (shouldUpload && (merged.folders.isNotEmpty() || merged.orders.isNotEmpty())) {
            checkActive()
            val bytes = store.json.encodeToString(merged).toByteArray(Charsets.UTF_8)
            api.uploadAppDataFile(
                token = token,
                existingFileId = remoteMeta?.id,
                name = FOLDERS_FILE_NAME,
                mimeType = "application/json",
                bytes = bytes,
                appProperties = mapOf(
                    "noteit_kind" to FOLDERS_KIND,
                    "noteit_id" to FOLDERS_NOTEIT_ID
                )
            )
            return 1
        }
        return if (merged != local) 1 else 0
    }
}

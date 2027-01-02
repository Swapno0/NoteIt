package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.documents.DocumentRevisions
import com.noteit.app.model.PageContentStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Compacted archive of durable sync history stored as a single GZIP JSON file in Drive `appDataFolder`.
 * Only terminal purges and fully cancelled (TRASH + RESTORE) notebook tag pairs are stored here;
 * active Trash entries always stay as loose records until restored or purged.
 */
@Serializable
data class SyncHistoryArchivePayload(
    val schemaVersion: Int = 1,
    val updatedAt: Long = 0L,
    val purgedNotebookIds: Set<String> = emptySet(),
    val resolvedNotebookRestores: Map<String, Set<String>> = emptyMap(),
    val purgedDocumentIds: Set<String> = emptySet(),
    val purgedDatabaseIds: Set<String> = emptySet()
) {
    val isEmpty: Boolean
        get() = purgedNotebookIds.isEmpty() &&
            resolvedNotebookRestores.isEmpty() &&
            purgedDocumentIds.isEmpty() &&
            purgedDatabaseIds.isEmpty()

    companion object {
        val EMPTY = SyncHistoryArchivePayload()
    }
}

data class SyncHistoryCompactionPlan(
    val shouldUploadArchive: Boolean,
    val mergedArchive: SyncHistoryArchivePayload?,
    val looseItemsToDelete: List<RemoteDriveItem>,
    val newlyCompactableCount: Int,
    val alreadyArchivedCount: Int
) {
    val isNoOp: Boolean get() = !shouldUploadArchive && looseItemsToDelete.isEmpty()
}

object SyncHistoryArchive {
    const val COMPACTION_THRESHOLD = 50
    const val MAX_DELETES_PER_PASS = 50
    const val DEFAULT_LOOSE_DELETE_GRACE_MS = 7L * 24L * 60L * 60L * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun isArchiveItem(item: RemoteDriveItem): Boolean =
        !item.trashed && (
            item.itemKind == DriveSyncPlanner.KIND_SYNC_HISTORY_ARCHIVE ||
                item.name == DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE
            )

    fun canonicalize(payload: SyncHistoryArchivePayload): SyncHistoryArchivePayload {
        val purgedNotebooks = payload.purgedNotebookIds
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSortedSet()
        val purgedDocs = payload.purgedDocumentIds
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSortedSet()
        val purgedDbs = payload.purgedDatabaseIds
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSortedSet()
        val resolvedRestores = LinkedHashMap<String, Set<String>>()
        for (nbId in payload.resolvedNotebookRestores.keys.sorted()) {
            val trimmedId = nbId.trim()
            if (trimmedId.isBlank() || trimmedId in purgedNotebooks) continue
            val tags = payload.resolvedNotebookRestores[nbId].orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toSortedSet()
            if (tags.isNotEmpty()) {
                resolvedRestores[trimmedId] = tags
            }
        }
        return SyncHistoryArchivePayload(
            schemaVersion = payload.schemaVersion.coerceAtLeast(1),
            updatedAt = payload.updatedAt,
            purgedNotebookIds = purgedNotebooks,
            resolvedNotebookRestores = resolvedRestores,
            purgedDocumentIds = purgedDocs,
            purgedDatabaseIds = purgedDbs
        )
    }

    fun merge(
        a: SyncHistoryArchivePayload,
        b: SyncHistoryArchivePayload,
        updatedAt: Long = maxOf(a.updatedAt, b.updatedAt)
    ): SyncHistoryArchivePayload {
        val mergedPurgedNotebooks = a.purgedNotebookIds + b.purgedNotebookIds
        val mergedPurgedDocs = a.purgedDocumentIds + b.purgedDocumentIds
        val mergedPurgedDbs = a.purgedDatabaseIds + b.purgedDatabaseIds
        val mergedRestores = LinkedHashMap<String, Set<String>>()
        for (nbId in (a.resolvedNotebookRestores.keys + b.resolvedNotebookRestores.keys)) {
            if (nbId in mergedPurgedNotebooks) continue
            val unionTags = a.resolvedNotebookRestores[nbId].orEmpty() +
                b.resolvedNotebookRestores[nbId].orEmpty()
            if (unionTags.isNotEmpty()) {
                mergedRestores[nbId] = unionTags
            }
        }
        return canonicalize(
            SyncHistoryArchivePayload(
                schemaVersion = maxOf(a.schemaVersion, b.schemaVersion, 1),
                updatedAt = updatedAt,
                purgedNotebookIds = mergedPurgedNotebooks,
                resolvedNotebookRestores = mergedRestores,
                purgedDocumentIds = mergedPurgedDocs,
                purgedDatabaseIds = mergedPurgedDbs
            )
        )
    }

    fun encodeGzip(payload: SyncHistoryArchivePayload): ByteArray {
        val encoded = json.encodeToString(canonicalize(payload)).toByteArray(Charsets.UTF_8)
        return GzipCodec.compress(encoded)
    }

    fun decodeGzip(bytes: ByteArray): SyncHistoryArchivePayload {
        val raw = GzipCodec.decompressIfGzipped(bytes).toString(Charsets.UTF_8)
        return canonicalize(json.decodeFromString<SyncHistoryArchivePayload>(raw))
    }

    fun planCompaction(
        currentArchive: SyncHistoryArchivePayload,
        appDataItems: List<RemoteDriveItem>,
        hasDuplicateRemoteArchives: Boolean = false,
        threshold: Int = COMPACTION_THRESHOLD,
        maxDeletesPerPass: Int = MAX_DELETES_PER_PASS,
        nowMs: Long = System.currentTimeMillis(),
        minLooseDeleteAgeMs: Long = 0L
    ): SyncHistoryCompactionPlan {
        fun isOldEnoughToDelete(item: RemoteDriveItem): Boolean =
            minLooseDeleteAgeMs <= 0L || (item.modifiedTimeMs > 0L && (nowMs - item.modifiedTimeMs) >= minLooseDeleteAgeMs)
        val notebookEntriesById = LinkedHashMap<String, MutableList<Pair<RemoteDriveItem, NotebookEvent>>>()
        val docPurgeEntries = mutableListOf<Pair<RemoteDriveItem, String>>()
        val dbPurgeEntries = mutableListOf<Pair<RemoteDriveItem, String>>()

        for (item in appDataItems) {
            if (item.trashed) continue
            val nbEvent = runCatching { NotebookHistory.parse(item) }.getOrNull()
            if (nbEvent != null) {
                notebookEntriesById.getOrPut(nbEvent.notebookId) { mutableListOf() }.add(item to nbEvent)
                continue
            }
            val docId = DocumentRevisions.parsePurgeDocId(item.name, item.itemKind, item.noteItId)
            if (docId != null) {
                docPurgeEntries.add(item to docId)
                continue
            }
            val dbId = DriveSyncPlanner.parseDatabasePurgeId(item)
            if (dbId != null) {
                dbPurgeEntries.add(item to dbId)
            }
        }

        val alreadyArchivedItems = mutableListOf<RemoteDriveItem>()
        val newlyCompactableItems = mutableListOf<RemoteDriveItem>()
        val newPurgedNotebooks = mutableSetOf<String>()
        val newResolvedRestores = LinkedHashMap<String, Set<String>>()
        val newPurgedDocs = mutableSetOf<String>()
        val newPurgedDbs = mutableSetOf<String>()

        for ((nbId, entries) in notebookEntriesById) {
            if (nbId in currentArchive.purgedNotebookIds) {
                entries.forEach { (item, _) -> alreadyArchivedItems.add(item) }
                continue
            }
            val remaining = mutableListOf<Pair<RemoteDriveItem, NotebookEvent>>()
            for (pair in entries) {
                if (NotebookHistory.isCoveredByArchive(pair.second, currentArchive)) {
                    alreadyArchivedItems.add(pair.first)
                } else {
                    remaining.add(pair)
                }
            }
            if (remaining.isEmpty()) continue
            if (remaining.any { it.second.operation == NotebookHistory.PURGE }) {
                newPurgedNotebooks.add(nbId)
                remaining.forEach { (item, _) -> newlyCompactableItems.add(item) }
            } else {
                val trashTags = remaining
                    .filter { it.second.operation == NotebookHistory.TRASH }
                    .mapTo(hashSetOf()) { it.second.tag }
                val restoreTags = remaining
                    .filter { it.second.operation == NotebookHistory.RESTORE }
                    .mapTo(hashSetOf()) { it.second.tag }
                val resolvedTags = trashTags intersect restoreTags
                if (resolvedTags.isNotEmpty()) {
                    newResolvedRestores[nbId] = resolvedTags
                    for ((item, ev) in remaining) {
                        if ((ev.operation == NotebookHistory.TRASH || ev.operation == NotebookHistory.RESTORE) &&
                            ev.tag in resolvedTags
                        ) {
                            newlyCompactableItems.add(item)
                        }
                    }
                }
            }
        }

        for ((item, docId) in docPurgeEntries) {
            if (docId in currentArchive.purgedDocumentIds) {
                alreadyArchivedItems.add(item)
            } else {
                newPurgedDocs.add(docId)
                newlyCompactableItems.add(item)
            }
        }

        for ((item, dbId) in dbPurgeEntries) {
            if (dbId in currentArchive.purgedDatabaseIds) {
                alreadyArchivedItems.add(item)
            } else {
                newPurgedDbs.add(dbId)
                newlyCompactableItems.add(item)
            }
        }

        val shouldUpload = hasDuplicateRemoteArchives || newlyCompactableItems.size >= threshold
        return if (shouldUpload) {
            val delta = SyncHistoryArchivePayload(
                updatedAt = nowMs,
                purgedNotebookIds = newPurgedNotebooks,
                resolvedNotebookRestores = newResolvedRestores,
                purgedDocumentIds = newPurgedDocs,
                purgedDatabaseIds = newPurgedDbs
            )
            val merged = merge(currentArchive, delta, updatedAt = maxOf(currentArchive.updatedAt, nowMs))
            val toDelete = (alreadyArchivedItems + newlyCompactableItems)
                .distinctBy { it.id }
                .filter(::isOldEnoughToDelete)
                .take(maxDeletesPerPass.coerceAtLeast(0))
            SyncHistoryCompactionPlan(
                shouldUploadArchive = true,
                mergedArchive = merged,
                looseItemsToDelete = toDelete,
                newlyCompactableCount = newlyCompactableItems.size,
                alreadyArchivedCount = alreadyArchivedItems.size
            )
        } else {
            val toDelete = alreadyArchivedItems
                .distinctBy { it.id }
                .filter(::isOldEnoughToDelete)
                .take(maxDeletesPerPass.coerceAtLeast(0))
            SyncHistoryCompactionPlan(
                shouldUploadArchive = false,
                mergedArchive = null,
                looseItemsToDelete = toDelete,
                newlyCompactableCount = newlyCompactableItems.size,
                alreadyArchivedCount = alreadyArchivedItems.size
            )
        }
    }
}

class SyncHistoryArchiveStore(filesDir: File) {
    val file = File(filesDir, "sync_history_archive.gz")

    fun readOrNull(): SyncHistoryArchivePayload? {
        if (!file.isFile || file.length() == 0L) return null
        return runCatching { SyncHistoryArchive.decodeGzip(file.readBytes()) }.getOrNull()
    }

    fun write(payload: SyncHistoryArchivePayload) {
        val bytes = SyncHistoryArchive.encodeGzip(payload)
        PageContentStorage.writeAtomically(file) { out ->
            out.write(bytes)
        }
    }

    fun delete() {
        runCatching { file.delete() }
    }
}

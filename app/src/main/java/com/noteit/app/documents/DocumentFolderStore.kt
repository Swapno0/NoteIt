package com.noteit.app.documents

import android.content.Context
import android.util.AtomicFile
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.FolderTreeSanitizer
import com.noteit.app.model.mergeFolderOrders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class DocumentFolder(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val parentFolderId: String? = null,
    val colorHex: String = "#4C8BF5",
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class DocumentFoldersPayload(
    val updatedAt: Long = 0L,
    val folders: List<DocumentFolder> = emptyList(),
    val orders: List<FolderOrder> = emptyList()
)

data class DocumentFolderRow(val folder: DocumentFolder, val depth: Int)

/** Pure, JVM-testable logic for the isolated Document folder hierarchy and Drive sync merging. */
object DocumentFolderLogic {
    fun activeFolders(payload: DocumentFoldersPayload): List<DocumentFolder> {
        val active = payload.folders
            .filterNot { it.isDeleted }
            .sortedBy { it.name.lowercase() }
        val safeParents = FolderTreeSanitizer.sanitizeFolderParents(active, { it.id }, { it.parentFolderId })
        val ordersByParent = payload.orders.associateBy { it.parentId }
        return active
            .groupBy { safeParents[it.id] }
            .flatMap { (parentId, siblings) ->
                val order = ordersByParent[parentId] ?: return@flatMap siblings
                val ranks = order.ids.withIndex().associate { it.value to it.index }
                siblings.sortedWith(compareBy({ ranks[it.id] ?: Int.MAX_VALUE }, { it.name.lowercase() }))
            }
    }

    fun effectiveFolderId(folderId: String?, validIds: Set<String>): String? =
        folderId?.takeIf { it in validIds }

    fun wouldCreateCycle(
        folderId: String,
        newParentId: String?,
        allActive: Map<String, DocumentFolder>
    ): Boolean {
        if (newParentId == null) return false
        if (newParentId == folderId) return true
        val visited = HashSet<String>()
        var cursor: String? = newParentId
        while (cursor != null) {
            if (!visited.add(cursor)) return true
            if (cursor == folderId) return true
            cursor = allActive[cursor]?.parentFolderId
        }
        return false
    }

    fun breadcrumbs(folderId: String?, byId: Map<String, DocumentFolder>): List<DocumentFolder> {
        if (folderId == null) return emptyList()
        val chain = mutableListOf<DocumentFolder>()
        val visited = HashSet<String>()
        var cursor: String? = folderId
        while (cursor != null && visited.add(cursor)) {
            val folder = byId[cursor] ?: break
            chain.add(folder)
            cursor = folder.parentFolderId
        }
        chain.reverse()
        return chain
    }

    fun treeRows(
        children: Map<String?, List<DocumentFolder>>,
        expanded: Set<String>? = null
    ): List<DocumentFolderRow> = buildList {
        val stack = ArrayDeque<DocumentFolderRow>()
        val visited = HashSet<String>()
        fun push(parent: String?, depth: Int) {
            children[parent].orEmpty().asReversed().forEach { stack.addLast(DocumentFolderRow(it, depth)) }
        }
        push(null, 0)
        while (stack.isNotEmpty()) {
            val row = stack.removeLast()
            if (!visited.add(row.folder.id)) continue
            add(row)
            if (expanded == null || row.folder.id in expanded) {
                push(row.folder.id, row.depth + 1)
            }
        }
    }

    fun mergePayloads(
        local: DocumentFoldersPayload,
        remote: DocumentFoldersPayload
    ): DocumentFoldersPayload {
        val merged = LinkedHashMap<String, DocumentFolder>()
        local.folders.forEach { merged[it.id] = it }
        remote.folders.forEach { incoming ->
            val existing = merged[incoming.id]
            when {
                existing == null -> merged[incoming.id] = incoming
                existing.isDeleted && incoming.isDeleted ->
                    merged[incoming.id] = (if (incoming.updatedAt >= existing.updatedAt) incoming else existing)
                        .copy(isDeleted = true, updatedAt = maxOf(existing.updatedAt, incoming.updatedAt))
                existing.isDeleted ->
                    merged[incoming.id] = existing.copy(isDeleted = true, updatedAt = maxOf(existing.updatedAt, incoming.updatedAt))
                incoming.isDeleted ->
                    merged[incoming.id] = incoming.copy(isDeleted = true, updatedAt = maxOf(existing.updatedAt, incoming.updatedAt))
                incoming.updatedAt > existing.updatedAt -> merged[incoming.id] = incoming
            }
        }
        val activeFolders = merged.values.filterNot { it.isDeleted }
        val safeParents = FolderTreeSanitizer.sanitizeFolderParents(activeFolders, { it.id }, { it.parentFolderId })
        activeFolders.forEach { folder ->
            val safeParent = safeParents[folder.id]
            if (safeParent != folder.parentFolderId) {
                merged[folder.id] = folder.copy(parentFolderId = safeParent)
            }
        }
        val mergedOrders = mergeFolderOrders(local.orders, remote.orders)
        val mergedUpdatedAt = maxOf(
            local.updatedAt,
            remote.updatedAt,
            merged.values.maxOfOrNull { it.updatedAt } ?: 0L,
            mergedOrders.maxOfOrNull { it.updatedAt } ?: 0L
        )
        return DocumentFoldersPayload(
            updatedAt = mergedUpdatedAt,
            folders = merged.values.sortedBy { it.id },
            orders = mergedOrders
        )
    }

    fun reorderedIds(siblings: List<DocumentFolder>, fromId: String, toId: String): List<String>? {
        val from = siblings.indexOfFirst { it.id == fromId }
        val to = siblings.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0 || from == to) return null
        return siblings.mapTo(ArrayList()) { it.id }.apply { add(to, removeAt(from)) }
    }
}

/**
 * Isolated nested folder store for typed Documents.
 * Stored atomically at `files/documents/folders.json` and synced independently of notebook folders.
 */
class DocumentFolderStore(context: Context) {
    private val root = File(context.applicationContext.filesDir, "documents").apply { mkdirs() }
    private val indexFile = File(root, "folders.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _payload = MutableStateFlow(DocumentFoldersPayload())
    val payload: StateFlow<DocumentFoldersPayload> = _payload.asStateFlow()

    private val _folders = MutableStateFlow<List<DocumentFolder>>(emptyList())
    val folders: StateFlow<List<DocumentFolder>> = _folders.asStateFlow()

    val error = MutableStateFlow<String?>(null)

    var onChanged: () -> Unit = {}

    private fun writeLocked(next: DocumentFoldersPayload) {
        val atomic = AtomicFile(indexFile)
        val stream = atomic.startWrite()
        try {
            stream.write(json.encodeToString(next).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        _payload.value = next
        _folders.value = DocumentFolderLogic.activeFolders(next)
        error.value = null
    }

    private fun readLockedStrict(): DocumentFoldersPayload {
        if (!indexFile.exists()) return DocumentFoldersPayload()
        return try {
            val raw = AtomicFile(indexFile).openRead().bufferedReader().use { it.readText() }
            json.decodeFromString<DocumentFoldersPayload>(raw)
        } catch (e: Exception) {
            runCatching {
                val hasBackup = root.listFiles { f ->
                    f.isFile && f.name.startsWith("folders.corrupt.") && f.name.endsWith(".json")
                }.orEmpty().isNotEmpty()
                if (!hasBackup) {
                    indexFile.copyTo(
                        File(root, "folders.corrupt.${System.currentTimeMillis()}.json"),
                        overwrite = false
                    )
                }
            }
            error.value = "Could not read document folders; original file kept safely."
            throw IllegalStateException("Corrupt document folders index", e)
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val loaded = readLockedStrict()
                _payload.value = loaded
                _folders.value = DocumentFolderLogic.activeFolders(loaded)
                error.value = null
            } catch (_: IllegalStateException) {
                // Keep existing in-memory state and preserve error banner; never wipe.
            }
        }
    }

    suspend fun getSnapshot(): DocumentFoldersPayload = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readLockedStrict()
            _payload.value = loaded
            _folders.value = DocumentFolderLogic.activeFolders(loaded)
            loaded
        }
    }

    suspend fun applyMergedPayload(merged: DocumentFoldersPayload, notify: Boolean = false) =
        withContext(Dispatchers.IO) {
            mutex.withLock { writeLocked(merged) }
            if (notify) onChanged()
        }

    suspend fun mergeAndSaveRemote(
        remote: DocumentFoldersPayload,
        notify: Boolean = false
    ): Pair<Boolean, DocumentFoldersPayload> = withContext(Dispatchers.IO) {
        val result = mutex.withLock {
            val current = readLockedStrict()
            val merged = DocumentFolderLogic.mergePayloads(current, remote)
            val changed = merged != current
            if (changed) writeLocked(merged)
            changed to merged
        }
        if (result.first && notify) onChanged()
        result
    }

    suspend fun createFolder(
        name: String,
        parentFolderId: String? = null,
        colorHex: String = "#4C8BF5"
    ): DocumentFolder = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifEmpty { "New Folder" }
        val created = mutex.withLock {
            val current = readLockedStrict()
            val activeIds = current.folders.filterNot { it.isDeleted }.mapTo(HashSet()) { it.id }
            val safeParent = DocumentFolderLogic.effectiveFolderId(parentFolderId, activeIds)
            val now = maxOf(System.currentTimeMillis(), current.updatedAt + 1L)
            val folder = DocumentFolder(
                name = cleanName,
                parentFolderId = safeParent,
                colorHex = colorHex,
                createdAt = now,
                updatedAt = now
            )
            writeLocked(current.copy(updatedAt = now, folders = current.folders + folder))
            folder
        }
        onChanged()
        created
    }

    suspend fun renameFolder(id: String, name: String, colorHex: String) = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return@withContext
        var changed = false
        mutex.withLock {
            val current = readLockedStrict()
            val now = maxOf(System.currentTimeMillis(), current.updatedAt + 1L)
            val updated = current.folders.map { folder ->
                if (folder.id == id && !folder.isDeleted) {
                    changed = true
                    folder.copy(name = cleanName, colorHex = colorHex, updatedAt = now)
                } else folder
            }
            if (changed) writeLocked(current.copy(updatedAt = now, folders = updated))
        }
        if (changed) onChanged()
    }

    suspend fun moveFolder(id: String, newParentId: String?): Boolean = withContext(Dispatchers.IO) {
        val moved = mutex.withLock {
            val current = readLockedStrict()
            val activeMap = current.folders.filterNot { it.isDeleted }.associateBy { it.id }
            val target = activeMap[id] ?: return@withLock false
            val safeParent = DocumentFolderLogic.effectiveFolderId(newParentId, activeMap.keys)
            if (target.parentFolderId == safeParent) return@withLock false
            if (DocumentFolderLogic.wouldCreateCycle(id, safeParent, activeMap)) return@withLock false
            val now = maxOf(System.currentTimeMillis(), current.updatedAt + 1L)
            val updated = current.folders.map { folder ->
                if (folder.id == id) folder.copy(parentFolderId = safeParent, updatedAt = now) else folder
            }
            writeLocked(current.copy(updatedAt = now, folders = updated))
            true
        }
        if (moved) onChanged()
        moved
    }

    suspend fun reorderSibling(parentId: String?, fromId: String, toId: String) = withContext(Dispatchers.IO) {
        var changed = false
        mutex.withLock {
            val current = readLockedStrict()
            val active = DocumentFolderLogic.activeFolders(current)
            val activeIds = active.mapTo(HashSet()) { it.id }
            val normalizedParent = DocumentFolderLogic.effectiveFolderId(parentId, activeIds)
            val siblings = active.filter {
                DocumentFolderLogic.effectiveFolderId(it.parentFolderId, activeIds) == normalizedParent
            }
            val newIds = DocumentFolderLogic.reorderedIds(siblings, fromId, toId) ?: return@withLock
            val previous = current.orders.find { it.parentId == normalizedParent }
            val now = maxOf(System.currentTimeMillis(), (previous?.updatedAt ?: 0L) + 1L, current.updatedAt + 1L)
            val order = FolderOrder(parentId = normalizedParent, ids = newIds, updatedAt = now)
            writeLocked(current.copy(updatedAt = now, orders = mergeFolderOrders(current.orders, listOf(order))))
            changed = true
        }
        if (changed) onChanged()
    }

    /**
     * Soft-deletes the folder and reparents its direct child folders to its parent.
     * Returns the replacement parent folderId so DocumentStore can reparent contained documents.
     */
    suspend fun deleteFolder(id: String): String? = withContext(Dispatchers.IO) {
        var replacementParent: String? = null
        var deleted = false
        mutex.withLock {
            val current = readLockedStrict()
            val activeIds = current.folders.filterNot { it.isDeleted }.mapTo(HashSet()) { it.id }
            val target = current.folders.firstOrNull { it.id == id && !it.isDeleted } ?: return@withLock
            replacementParent = DocumentFolderLogic.effectiveFolderId(target.parentFolderId, activeIds - id)
            val now = maxOf(System.currentTimeMillis(), current.updatedAt + 1L)
            val updated = current.folders.map { folder ->
                when {
                    folder.id == id -> folder.copy(isDeleted = true, updatedAt = now)
                    !folder.isDeleted && folder.parentFolderId == id ->
                        folder.copy(parentFolderId = replacementParent, updatedAt = now)
                    else -> folder
                }
            }
            writeLocked(current.copy(updatedAt = now, folders = updated))
            deleted = true
        }
        if (deleted) onChanged()
        replacementParent
    }
}

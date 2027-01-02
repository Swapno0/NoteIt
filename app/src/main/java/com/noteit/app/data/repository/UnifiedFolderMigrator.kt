package com.noteit.app.data.repository

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.documents.DocumentFolder
import com.noteit.app.documents.DocumentFolderStore
import com.noteit.app.model.SyncStatus

/**
 * One-way, idempotent bridge that migrates legacy isolated Document folders
 * (`files/documents/folders.json`) into the unified Room `FolderEntity` hierarchy.
 * Preserves IDs so existing documents stay inside their folders, and skips folders
 * that already exist (including soft-deleted tombstones) so deleted folders are never resurrected.
 */
object UnifiedFolderMigrator {
    suspend fun migrateIfNeeded(
        repository: NoteRepository,
        prefsRepo: UserPreferencesRepository,
        documentFolderStore: DocumentFolderStore?
    ): Int {
        val store = documentFolderStore ?: return 0
        val snapshot = runCatching { store.getSnapshot() }.getOrNull() ?: return 0
        if (snapshot.folders.isEmpty()) return 0

        val entities = snapshot.folders
            .filterNot { it.isDeleted }
            .map { folder ->
                FolderEntity(
                    id = folder.id,
                    name = folder.name.trim().ifEmpty { "Untitled Folder" },
                    parentFolderId = folder.parentFolderId,
                    colorHex = folder.colorHex,
                    isDeleted = false,
                    syncStatus = SyncStatus.DIRTY.name,
                    createdAt = folder.createdAt,
                    updatedAt = folder.updatedAt
                )
            }
        val inserted = repository.importLegacyDocumentFolders(entities)
        if (inserted > 0 && snapshot.orders.isNotEmpty()) {
            runCatching { prefsRepo.library.mergeOrders(snapshot.orders) }
        }
        return inserted
    }
}

fun FolderEntity.toDocumentFolder(): DocumentFolder = DocumentFolder(
    id = id,
    name = name,
    parentFolderId = parentFolderId,
    colorHex = colorHex,
    isDeleted = isDeleted,
    createdAt = createdAt,
    updatedAt = updatedAt
)

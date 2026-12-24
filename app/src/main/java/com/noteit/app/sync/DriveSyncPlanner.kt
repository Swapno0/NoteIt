package com.noteit.app.sync

import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.SyncStatus

data class LocalPageSnapshot(
    val pageIndex: Int,
    val template: String,
    val paperColorHex: String,
    val contentJson: String,
    val bookmarkLabel: String? = null,
    val bookmarkColorHex: String? = null
)

data class LocalFolderSnapshot(
    val id: String,
    val name: String,
    val parentFolderId: String?,
    val driveFolderId: String?,
    val isDeleted: Boolean,
    val syncStatus: SyncStatus,
    val updatedAt: Long,
    val lastSyncedAt: Long,
    val colorHex: String = "#4F46E5",
    val iconName: String = "folder"
)

data class LocalNotebookSnapshot(
    val id: String,
    val title: String,
    val folderId: String?,
    val driveFileId: String?,
    val isDeleted: Boolean,
    val syncStatus: SyncStatus,
    val updatedAt: Long,
    val lastSyncedAt: Long,
    val localPageCount: Int = 1
)

data class RemoteDriveItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val parentId: String?,
    val modifiedTimeMs: Long,
    val trashed: Boolean,
    val noteItId: String?,
    val itemKind: String?, // "folder", "notebook", "pdf_backup", "source_pdf", "pen_presets", "synced_blocks"
    val colorHex: String? = null,
    val iconName: String? = null
)

sealed interface SyncAction {
    data class CreateRemoteFolder(
        val localFolderId: String,
        val name: String,
        val parentLocalFolderId: String?,
        val colorHex: String = "#4F46E5",
        val iconName: String = "folder"
    ) : SyncAction

    data class UpdateRemoteFolder(
        val localFolderId: String,
        val remoteId: String,
        val name: String,
        val colorHex: String,
        val iconName: String,
        val targetParentLocalFolderId: String?,
        val currentRemoteParentId: String?
    ) : SyncAction

    data class PullRemoteFolder(val remote: RemoteDriveItem) : SyncAction
    data class TrashRemoteFolder(val remoteId: String, val localFolderId: String) : SyncAction
    data class UploadNotebook(
        val localNotebookId: String,
        val targetLocalFolderId: String?,
        val existingRemoteFileId: String?,
        val currentRemoteParentId: String? = null
    ) : SyncAction

    data class DownloadNotebook(val remote: RemoteDriveItem, val existingLocalId: String?) : SyncAction
    data class CreateConflictCopyAndDownload(val localNotebookId: String, val remote: RemoteDriveItem) : SyncAction
    data class TrashRemoteNotebook(val remoteId: String, val localNotebookId: String) : SyncAction
    data class DeleteLocalNotebook(val localNotebookId: String) : SyncAction
}

data class SyncPlan(
    val actions: List<SyncAction>
)

/**
 * Pure diff planner reconciling local Room state with remote Google Drive `NoteIt/` folder contents.
 * Uses topological parent-first ordering for folders and non-destructive conflict copies for notes.
 */
object DriveSyncPlanner {
    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    const val MIME_JSON = "application/json"
    const val MIME_PDF = "application/pdf"
    const val NOTEBOOK_SUFFIX = ".noteit.json"
    const val KIND_FOLDERS_INDEX = "folders_index"
    const val KIND_SOURCE_PDF = "source_pdf"
    const val KIND_PDF_BACKUP = "pdf_backup"
    const val KIND_PEN_PRESETS = "pen_presets"
    const val KIND_SYNCED_BLOCKS = "synced_blocks"
    const val KIND_USER_DATABASE = "user_database"
    const val KIND_CALENDAR_EVENTS = "calendar_events"
    const val PEN_PRESETS_FILE = "pen_presets.noteit.json"
    const val SYNCED_BLOCKS_FILE = "synced_blocks.noteit.json"
    const val NOTEBOOK_GZ_SUFFIX = ".noteit.gz"
    const val DATABASE_GZ_PREFIX = "db_"
    const val FOLDERS_INDEX_GZ_FILE = "folders_index.noteit.gz"
    const val PEN_PRESETS_GZ_FILE = "pen_presets.noteit.gz"
    const val SYNCED_BLOCKS_GZ_FILE = "synced_blocks.noteit.gz"
    const val CALENDAR_EVENTS_GZ_FILE = "calendar_events.noteit.gz"

    private val SPECIAL_KINDS = setOf(
        KIND_FOLDERS_INDEX,
        KIND_SOURCE_PDF,
        KIND_PDF_BACKUP,
        KIND_PEN_PRESETS,
        KIND_SYNCED_BLOCKS,
        KIND_USER_DATABASE,
        KIND_CALENDAR_EVENTS
    )
    private val SPECIAL_FILES = setOf(
        PEN_PRESETS_FILE,
        SYNCED_BLOCKS_FILE,
        FOLDERS_INDEX_GZ_FILE,
        PEN_PRESETS_GZ_FILE,
        SYNCED_BLOCKS_GZ_FILE,
        CALENDAR_EVENTS_GZ_FILE
    )

    /**
     * Filters hidden Drive `appDataFolder` items down to actual notebook payloads only,
     * excluding system index/metadata `.noteit.gz` files, databases, calendar events, and `.source.pdf` backups.
     */
    fun filterRemoteAppDataNotebooks(appDataItems: List<RemoteDriveItem>): List<RemoteDriveItem> {
        return appDataItems.filter { item ->
            !item.trashed &&
                item.itemKind !in SPECIAL_KINDS &&
                item.name !in SPECIAL_FILES &&
                !item.name.startsWith(DATABASE_GZ_PREFIX) &&
                (item.itemKind == "notebook" || item.name.endsWith(NOTEBOOK_GZ_SUFFIX))
        }
    }

    /**
     * Determines whether a notebook's visible readable PDF backup in `My Drive / NoteIt/` needs uploading.
     */
    fun shouldUploadVisiblePdf(
        notebookUpdatedAt: Long,
        notebookLastSyncedAt: Long,
        expectedPdfName: String,
        existingPdf: RemoteDriveItem?,
        uploadedInThisSync: Boolean,
        pendingPdfRetry: Boolean,
        manual: Boolean
    ): Boolean {
        if (existingPdf == null) return true
        if (uploadedInThisSync || pendingPdfRetry) return true
        if (existingPdf.name != expectedPdfName) return true
        if (notebookUpdatedAt > existingPdf.modifiedTimeMs) return true
        if (manual && notebookLastSyncedAt > existingPdf.modifiedTimeMs + 2000L) return true
        return false
    }

    /**
     * Returns true when local title and page contents are semantically identical to the downloaded remote bundle,
     * avoiding spurious `(Conflict)` copies caused by timestamp skew or re-serialisation.
     */
    fun hasIdenticalNotebookContent(
        localTitle: String,
        localPages: List<LocalPageSnapshot>,
        remoteBundle: NotebookExportBundle
    ): Boolean {
        if (localTitle != remoteBundle.title) return false
        val sortedLocal = localPages.sortedBy { it.pageIndex }
        val sortedRemote = remoteBundle.pages.sortedBy { it.pageIndex }
        if (sortedLocal.size != sortedRemote.size) return false
        return sortedLocal.indices.all { i ->
            val l = sortedLocal[i]
            val r = sortedRemote[i]
            l.pageIndex == r.pageIndex &&
                l.template == r.template &&
                l.bookmarkLabel == r.bookmarkLabel && l.bookmarkColorHex == r.bookmarkColorHex &&
                l.paperColorHex == r.paperColorHex &&
                PageContentSerializer.decodeOrNull(l.contentJson) == r.content
        }
    }

    /**
     * Detects a brand-new reinstall state where local DB holds only the untouched default welcome sample
     * while the connected Google account already has saved folders/notebooks in Drive.
     */
    fun isUntouchedFreshStarter(
        localFolders: List<LocalFolderSnapshot>,
        localNotebooks: List<LocalNotebookSnapshot>,
        remoteItems: List<RemoteDriveItem>
    ): Boolean {
        val activeLocalFolders = localFolders.filterNot { it.isDeleted }
        val activeLocalNotebooks = localNotebooks.filterNot { it.isDeleted }
        val onlyStarterFolders = activeLocalFolders.all { it.id == "folder-getting-started" && it.lastSyncedAt == 0L }
        val onlyStarterNotebooks = activeLocalNotebooks.all { it.id == "notebook-welcome" && it.lastSyncedAt == 0L }
        if (!onlyStarterFolders || !onlyStarterNotebooks) return false
        if (activeLocalFolders.isEmpty() && activeLocalNotebooks.isEmpty()) return false

        val hasRemoteLibrary = remoteItems.any { item ->
            !item.trashed &&
                item.itemKind !in SPECIAL_KINDS &&
                item.name !in SPECIAL_FILES &&
                !item.name.startsWith(DATABASE_GZ_PREFIX) &&
                (item.mimeType == MIME_FOLDER || item.itemKind == "notebook" || item.name.endsWith(NOTEBOOK_SUFFIX))
        }
        return hasRemoteLibrary
    }

    /**
     * Orders folders topologically parent-first so parent folders always exist on Drive before children.
     */
    fun sortFoldersParentFirst(folders: List<LocalFolderSnapshot>): List<LocalFolderSnapshot> {
        val byId = folders.associateBy { it.id }
        val depthCache = mutableMapOf<String, Int>()

        fun depth(folder: LocalFolderSnapshot, visiting: MutableSet<String>): Int {
            depthCache[folder.id]?.let { return it }
            val parentId = folder.parentFolderId ?: return 0.also { depthCache[folder.id] = 0 }
            val parent = byId[parentId] ?: return 0.also { depthCache[folder.id] = 0 }
            if (!visiting.add(folder.id)) return 0
            val d = depth(parent, visiting) + 1
            visiting.remove(folder.id)
            depthCache[folder.id] = d
            return d
        }

        return folders.sortedWith(compareBy({ depth(it, mutableSetOf()) }, { it.name.lowercase() }))
    }

    fun plan(
        localFolders: List<LocalFolderSnapshot>,
        localNotebooks: List<LocalNotebookSnapshot>,
        remoteItems: List<RemoteDriveItem>
    ): SyncPlan {
        val actions = mutableListOf<SyncAction>()

        val remoteFolders = remoteItems.filter { it.mimeType == MIME_FOLDER && !it.trashed }
        val remoteNotebooks = remoteItems.filter { item ->
            item.mimeType != MIME_FOLDER &&
                item.itemKind !in SPECIAL_KINDS &&
                item.name !in SPECIAL_FILES &&
                !item.name.startsWith(DATABASE_GZ_PREFIX) &&
                (item.itemKind == "notebook" || item.name.endsWith(NOTEBOOK_SUFFIX))
        }

        val remoteFolderById = remoteFolders.associateBy { it.id }
        val remoteFolderByLocalId = remoteFolders.mapNotNull { r -> r.noteItId?.let { it to r } }.toMap()

        // 1. Folders (sorted parent-first for clean nested tree creation)
        val matchedRemoteFolderIds = mutableSetOf<String>()
        val orderedLocalFolders = sortFoldersParentFirst(localFolders)

        for (folder in orderedLocalFolders) {
            val remote = folder.driveFolderId?.let { remoteFolderById[it] }
                ?: remoteFolderByLocalId[folder.id]

            if (remote != null) matchedRemoteFolderIds.add(remote.id)

            val localDirty = folder.syncStatus == SyncStatus.DIRTY ||
                folder.updatedAt > folder.lastSyncedAt

            when {
                folder.isDeleted -> {
                    if (remote != null && !remote.trashed) {
                        actions.add(SyncAction.TrashRemoteFolder(remote.id, folder.id))
                    }
                }
                remote == null -> {
                    actions.add(
                        SyncAction.CreateRemoteFolder(
                            localFolderId = folder.id,
                            name = folder.name,
                            parentLocalFolderId = folder.parentFolderId,
                            colorHex = folder.colorHex,
                            iconName = folder.iconName
                        )
                    )
                }
                localDirty && (remote.name != folder.name || (remote.colorHex != null && remote.colorHex != folder.colorHex)) -> {
                    actions.add(
                        SyncAction.UpdateRemoteFolder(
                            localFolderId = folder.id,
                            remoteId = remote.id,
                            name = folder.name,
                            colorHex = folder.colorHex,
                            iconName = folder.iconName,
                            targetParentLocalFolderId = folder.parentFolderId,
                            currentRemoteParentId = remote.parentId
                        )
                    )
                }
            }
        }

        for (remoteFolder in remoteFolders) {
            if (remoteFolder.id !in matchedRemoteFolderIds) {
                actions.add(SyncAction.PullRemoteFolder(remoteFolder))
            }
        }

        // 2. Notebooks
        val remoteNbById = remoteNotebooks.associateBy { it.id }
        val remoteNbByLocalId = remoteNotebooks.mapNotNull { r -> r.noteItId?.let { it to r } }.toMap()
        val matchedRemoteNbIds = mutableSetOf<String>()

        for (nb in localNotebooks) {
            val remote = nb.driveFileId?.let { remoteNbById[it] }
                ?: remoteNbByLocalId[nb.id]

            if (remote != null) matchedRemoteNbIds.add(remote.id)

            val localDirty = nb.syncStatus == SyncStatus.DIRTY ||
                nb.syncStatus == SyncStatus.LOCAL_ONLY ||
                nb.updatedAt > nb.lastSyncedAt

            val remoteChanged = remote != null && remote.modifiedTimeMs > nb.lastSyncedAt + 2000L

            when {
                nb.isDeleted -> {
                    if (remote != null && !remote.trashed) {
                        actions.add(SyncAction.TrashRemoteNotebook(remote.id, nb.id))
                    }
                }
                remote != null && !remote.trashed && nb.localPageCount == 0 -> {
                    // Self-healing recovery: if local pages are missing (e.g., after the old REPLACE cascade bug),
                    // always restore from Drive instead of overwriting Drive with an empty notebook.
                    actions.add(SyncAction.DownloadNotebook(remote, nb.id))
                }
                remote == null -> {
                    actions.add(SyncAction.UploadNotebook(nb.id, nb.folderId, null, null))
                }
                remote.trashed -> {
                    if (localDirty) {
                        actions.add(SyncAction.UploadNotebook(nb.id, nb.folderId, null, null))
                    } else {
                        actions.add(SyncAction.DeleteLocalNotebook(nb.id))
                    }
                }
                localDirty && remoteChanged -> {
                    actions.add(SyncAction.CreateConflictCopyAndDownload(nb.id, remote))
                }
                localDirty -> {
                    actions.add(SyncAction.UploadNotebook(nb.id, nb.folderId, remote.id, remote.parentId))
                }
                remoteChanged -> {
                    actions.add(SyncAction.DownloadNotebook(remote, nb.id))
                }
            }
        }

        // New notebooks discovered on Drive that don't exist locally
        for (remoteNb in remoteNotebooks) {
            if (remoteNb.id !in matchedRemoteNbIds && !remoteNb.trashed) {
                actions.add(SyncAction.DownloadNotebook(remoteNb, null))
            }
        }

        return SyncPlan(actions)
    }
}

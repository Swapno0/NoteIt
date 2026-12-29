package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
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
    val iconName: String? = null,
    val version: String? = null,
    val md5Checksum: String? = null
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
}

data class SyncPlan(
    val actions: List<SyncAction>
)

/**
 * Pure diff planner reconciling local Room state with remote Google Drive `NoteIt/` folder contents.
 * Uses topological parent-first ordering for folders and non-destructive conflict copies for notes.
 */
object DriveSyncPlanner {
    internal fun contentAction(
        local: NotebookEntity?,
        remote: RemoteDriveItem?,
        state: NotebookState,
        empty: Boolean = false
    ): ContentAction {
        if (state == NotebookState.PURGED || local?.syncStatus == SyncStatus.PENDING_DELETE.name) return ContentAction.SKIP
        if (local == null) return if (remote == null) ContentAction.SKIP else ContentAction.DOWNLOAD
        if (remote == null) return when {
            local.driveFileId != null || local.lastSyncedAt > 0 || local.remoteRevision != null -> ContentAction.MISSING
            empty -> ContentAction.SKIP
            else -> ContentAction.UPLOAD
        }
        if (empty) return ContentAction.DOWNLOAD
        val changed = local.remoteRevision?.let { it != remote.revision }
            ?: (local.driveFileId != remote.id || remote.modifiedTimeMs > local.lastSyncedAt)
        return when {
            local.dirty && changed -> ContentAction.COMPARE
            local.dirty -> ContentAction.UPLOAD
            changed -> ContentAction.DOWNLOAD
            else -> ContentAction.SKIP
        }
    }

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
    const val KIND_DATABASE_PURGE = "database_purge"
    const val KIND_CALENDAR_EVENTS = "calendar_events"
    const val KIND_NOTEBOOK_MANIFEST = "notebook_manifest"
    const val KIND_NOTEBOOK_PAGE = "notebook_page"
    const val KIND_NOTEBOOK_IMAGE = "notebook_image"
    const val KIND_SYNC_HISTORY_ARCHIVE = "sync_history_archive"
    const val PEN_PRESETS_FILE = "pen_presets.noteit.json"
    const val SYNCED_BLOCKS_FILE = "synced_blocks.noteit.json"
    const val NOTEBOOK_GZ_SUFFIX = ".noteit.gz"
    const val NOTEBOOK_MANIFEST_GZ_SUFFIX = ".manifest.gz"
    const val DATABASE_GZ_PREFIX = "db_"
    const val DATABASE_PURGE_PREFIX = "db."
    const val DATABASE_PURGE_SUFFIX = ".PURGE.json"
    const val FOLDERS_INDEX_GZ_FILE = "folders_index.noteit.gz"
    const val PEN_PRESETS_GZ_FILE = "pen_presets.noteit.gz"
    const val SYNCED_BLOCKS_GZ_FILE = "synced_blocks.noteit.gz"
    const val CALENDAR_EVENTS_GZ_FILE = "calendar_events.noteit.gz"
    const val SYNC_HISTORY_ARCHIVE_GZ_FILE = "sync_history_archive.noteit.gz"
    const val SYNC_HISTORY_ARCHIVE_NOTEIT_ID = "account-sync-history-archive"

    fun databasePurgeFileName(databaseId: String): String =
        "$DATABASE_PURGE_PREFIX$databaseId$DATABASE_PURGE_SUFFIX"

    fun parseDatabasePurgeId(item: RemoteDriveItem): String? {
        if (item.trashed) return null
        if (item.itemKind == KIND_DATABASE_PURGE && !item.noteItId.isNullOrBlank()) {
            return item.noteItId
        }
        if (item.name.startsWith(DATABASE_PURGE_PREFIX) && item.name.endsWith(DATABASE_PURGE_SUFFIX)) {
            val id = item.name.removePrefix(DATABASE_PURGE_PREFIX).removeSuffix(DATABASE_PURGE_SUFFIX)
            if (id.isNotBlank()) return id
        }
        return null
    }

    private val SPECIAL_KINDS = setOf(
        NotebookHistory.KIND,
        KIND_FOLDERS_INDEX,
        KIND_SOURCE_PDF,
        KIND_PDF_BACKUP,
        KIND_PEN_PRESETS,
        KIND_SYNCED_BLOCKS,
        KIND_USER_DATABASE,
        KIND_DATABASE_PURGE,
        KIND_CALENDAR_EVENTS,
        KIND_NOTEBOOK_PAGE,
        KIND_NOTEBOOK_IMAGE,
        KIND_SYNC_HISTORY_ARCHIVE
    )
    private val SPECIAL_FILES = setOf(
        PEN_PRESETS_FILE,
        SYNCED_BLOCKS_FILE,
        FOLDERS_INDEX_GZ_FILE,
        PEN_PRESETS_GZ_FILE,
        SYNCED_BLOCKS_GZ_FILE,
        CALENDAR_EVENTS_GZ_FILE,
        SYNC_HISTORY_ARCHIVE_GZ_FILE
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
                (item.itemKind == KIND_NOTEBOOK_MANIFEST ||
                    item.name.endsWith(NOTEBOOK_MANIFEST_GZ_SUFFIX) ||
                    item.itemKind == "notebook" ||
                    item.name.endsWith(NOTEBOOK_GZ_SUFFIX))
        }
    }

    const val MAX_VISIBLE_PDF_EXPORT_PAGES = 100

    fun shouldSkipVisiblePdfExport(pageCount: Int): Boolean = pageCount > MAX_VISIBLE_PDF_EXPORT_PAGES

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
                (item.mimeType == MIME_FOLDER ||
                    item.itemKind == KIND_NOTEBOOK_MANIFEST ||
                    item.name.endsWith(NOTEBOOK_MANIFEST_GZ_SUFFIX) ||
                    item.itemKind == "notebook" ||
                    item.name.endsWith(NOTEBOOK_SUFFIX))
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

    fun planFolders(
        localFolders: List<LocalFolderSnapshot>,
        remoteItems: List<RemoteDriveItem>
    ): SyncPlan {
        val actions = mutableListOf<SyncAction>()

        val remoteFolders = remoteItems.filter { it.mimeType == MIME_FOLDER && !it.trashed }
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

        return SyncPlan(actions)
    }
}

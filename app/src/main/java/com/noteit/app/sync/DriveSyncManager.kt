package com.noteit.app.sync

import android.content.Context
import android.util.Base64
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.data.local.SyncedBlockEntity
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.AccountPresetsPayload
import com.noteit.app.model.AccountSyncedBlocksPayload
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.PenPresetBundle
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.SyncedBlockRecord
import com.noteit.app.pdf.PdfExportManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SyncUiState(
    val isSyncing: Boolean = false,
    val progressMessage: String = "",
    val lastError: String? = null,
    val needsSignIn: Boolean = false,
    val lastSyncedCount: Int = 0
)

class DriveSyncManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val prefsRepo: UserPreferencesRepository,
    private val authManager: GoogleDriveAuthManager,
    private val apiClient: GoogleDriveApiClient,
    private val pdfExportManager: PdfExportManager
) {
    private val syncMutex = Mutex()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var debouncedSyncJob: Job? = null

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    companion object {
        private const val PERIODIC_WORK_NAME = "noteit_periodic_drive_sync"
    }

    /**
     * Triggers an automatic background sync 6 seconds after local edits settle,
     * keeping Google Drive continuously up to date like Samsung Notes.
     */
    fun requestDebouncedSync() {
        debouncedSyncJob?.cancel()
        debouncedSyncJob = syncScope.launch {
            delay(6_000L)
            val prefs = prefsRepo.current()
            if (prefs.autoSyncEnabled && !prefs.googleAccountEmail.isNullOrBlank()) {
                syncNow()
            }
        }
    }

    fun schedulePeriodicSync(enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<DriveSyncWorker>(30, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun enqueueImmediateSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    suspend fun syncNow(): Boolean = withContext(Dispatchers.IO) {
        if (syncMutex.isLocked) return@withContext false
        syncMutex.withLock {
            val prefs = prefsRepo.current()
            val account = authManager.getLastSignedInAccount()
            if (account == null || prefs.googleAccountEmail.isNullOrBlank()) {
                _uiState.value = SyncUiState(
                    isSyncing = false,
                    progressMessage = "Sign in to Google Drive to sync",
                    needsSignIn = true
                )
                return@withLock false
            }

            _uiState.value = SyncUiState(isSyncing = true, progressMessage = "Connecting to Google Drive…")
            var token: String? = null
            try {
                token = authManager.getAccessToken()
                if (token.isNullOrBlank()) {
                    _uiState.value = SyncUiState(
                        isSyncing = false,
                        lastError = "Unable to obtain Google Drive access token. Please reconnect your account in Settings.",
                        needsSignIn = true
                    )
                    return@withLock false
                }

                // 1. Ensure visible root folder My Drive / NoteIt exists
                val rootFolder = apiClient.findOrCreateRootFolder(token, "NoteIt")
                prefsRepo.setDriveRootFolderId(rootFolder.id)

                _uiState.value = _uiState.value.copy(progressMessage = "Scanning NoteIt folder on Drive…")
                val remoteItems = apiClient.listChildrenRecursive(token, rootFolder.id)

                var localFolders = repository.getAllFoldersIncludingDeleted()
                var localNotebooks = repository.getAllNotebooksIncludingDeleted()

                // 2. Clean reinstall handling: drop untouched Welcome sample if user's account already has notes in Drive
                val initialNbSnapshots = localNotebooks.map { nb ->
                    nb.toSnapshot(localPageCount = repository.getPages(nb.id).size)
                }
                val isFreshStarter = DriveSyncPlanner.isUntouchedFreshStarter(
                    localFolders = localFolders.map { it.toSnapshot() },
                    localNotebooks = initialNbSnapshots,
                    remoteItems = remoteItems
                )
                if (isFreshStarter) {
                    repository.removeUntouchedSeededStarter()
                    localFolders = repository.getAllFoldersIncludingDeleted()
                    localNotebooks = repository.getAllNotebooksIncludingDeleted()
                }

                // Index remote source PDFs for fast background restoration on download
                val remoteSourcePdfsByNoteId = remoteItems
                    .filter { it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF && !it.trashed && it.noteItId != null }
                    .associateBy { it.noteItId!! }

                // 3. Plan & execute folder + notebook reconciliation
                val plan = DriveSyncPlanner.plan(
                    localFolders = localFolders.map { it.toSnapshot() },
                    localNotebooks = localNotebooks.map { nb ->
                        nb.toSnapshot(localPageCount = repository.getPages(nb.id).size)
                    },
                    remoteItems = remoteItems
                )

                val folderDriveMap = mutableMapOf<String, String>()
                localFolders.forEach { f -> f.driveFolderId?.let { folderDriveMap[f.id] = it } }
                val driveToLocalFolderMap = mutableMapOf<String, String>()
                localFolders.forEach { f -> f.driveFolderId?.let { driveToLocalFolderMap[it] = f.id } }

                var syncedCount = 0
                val total = plan.actions.size

                for ((index, action) in plan.actions.withIndex()) {
                    _uiState.value = _uiState.value.copy(
                        progressMessage = "Syncing item ${index + 1} of $total…"
                    )
                    when (action) {
                        is SyncAction.CreateRemoteFolder -> {
                            val local = repository.getFolderById(action.localFolderId) ?: continue
                            val parentDriveId = action.parentLocalFolderId?.let { folderDriveMap[it] } ?: rootFolder.id
                            val created = apiClient.createFolder(
                                token = token,
                                name = action.name,
                                parentId = parentDriveId,
                                noteItId = local.id,
                                colorHex = action.colorHex,
                                iconName = action.iconName
                            )
                            folderDriveMap[local.id] = created.id
                            driveToLocalFolderMap[created.id] = local.id
                            val now = System.currentTimeMillis()
                            repository.upsertSyncedFolder(
                                local.copy(
                                    driveFolderId = created.id,
                                    syncStatus = SyncStatus.SYNCED.name,
                                    lastSyncedAt = now
                                )
                            )
                            syncedCount++
                        }

                        is SyncAction.UpdateRemoteFolder -> {
                            val local = repository.getFolderById(action.localFolderId) ?: continue
                            val targetParentDriveId = action.targetParentLocalFolderId?.let { folderDriveMap[it] } ?: rootFolder.id
                            apiClient.updateFileMetadata(
                                token = token,
                                fileId = action.remoteId,
                                newName = action.name,
                                addParentId = if (targetParentDriveId != action.currentRemoteParentId) targetParentDriveId else null,
                                removeParentId = if (targetParentDriveId != action.currentRemoteParentId) action.currentRemoteParentId else null,
                                appProperties = mapOf(
                                    "noteit_id" to local.id,
                                    "noteit_kind" to "folder",
                                    "noteit_color" to action.colorHex,
                                    "noteit_icon" to action.iconName
                                )
                            )
                            repository.upsertSyncedFolder(
                                local.copy(
                                    syncStatus = SyncStatus.SYNCED.name,
                                    lastSyncedAt = System.currentTimeMillis()
                                )
                            )
                            syncedCount++
                        }

                        is SyncAction.PullRemoteFolder -> {
                            val remote = action.remote
                            val localId = remote.noteItId ?: UUID.randomUUID().toString()
                            val parentLocalId = remote.parentId?.let { driveToLocalFolderMap[it] }
                            val now = System.currentTimeMillis()
                            val entity = FolderEntity(
                                id = localId,
                                name = remote.name,
                                parentFolderId = parentLocalId,
                                colorHex = remote.colorHex ?: "#4F46E5",
                                iconName = remote.iconName ?: "folder",
                                driveFolderId = remote.id,
                                syncStatus = SyncStatus.SYNCED.name,
                                createdAt = remote.modifiedTimeMs.takeIf { it > 0L } ?: now,
                                updatedAt = remote.modifiedTimeMs.takeIf { it > 0L } ?: now,
                                lastSyncedAt = now
                            )
                            repository.upsertSyncedFolder(entity)
                            folderDriveMap[localId] = remote.id
                            driveToLocalFolderMap[remote.id] = localId
                            syncedCount++
                        }

                        is SyncAction.TrashRemoteFolder -> {
                            apiClient.trashFile(token, action.remoteId)
                            repository.hardDeleteFolder(action.localFolderId)
                            syncedCount++
                        }

                        is SyncAction.UploadNotebook -> {
                            val nb = repository.getNotebookById(action.localNotebookId) ?: continue
                            val pages = repository.getPages(nb.id)
                            val targetDriveFolderId = action.targetLocalFolderId?.let { folderDriveMap[it] } ?: rootFolder.id
                            uploadNotebookBundle(
                                token = token,
                                notebook = nb,
                                pages = pages,
                                parentDriveFolderId = targetDriveFolderId,
                                existingDriveFileId = action.existingRemoteFileId,
                                currentRemoteParentId = action.currentRemoteParentId,
                                exportPdfBackup = prefs.exportPdfOnSync
                            )
                            syncedCount++
                        }

                        is SyncAction.DownloadNotebook -> {
                            downloadNotebookBundle(token, action.remote, driveToLocalFolderMap, remoteSourcePdfsByNoteId)
                            syncedCount++
                        }

                        is SyncAction.CreateConflictCopyAndDownload -> {
                            val local = repository.getNotebookById(action.localNotebookId)
                            if (local != null) {
                                val dup = repository.duplicateNotebook(local.id)
                                if (dup != null) {
                                    repository.renameNotebook(dup.id, "${local.title} (Conflict)")
                                }
                            }
                            downloadNotebookBundle(token, action.remote, driveToLocalFolderMap, remoteSourcePdfsByNoteId)
                            syncedCount++
                        }

                        is SyncAction.TrashRemoteNotebook -> {
                            apiClient.trashFile(token, action.remoteId)
                            repository.deletePermanently(action.localNotebookId)
                            syncedCount++
                        }

                        is SyncAction.DeleteLocalNotebook -> {
                            repository.deletePermanently(action.localNotebookId)
                            syncedCount++
                        }
                    }
                }

                // 4. Sync Account-level Live Synced Blocks & Pen Presets
                syncAccountSyncedBlocks(token, rootFolder.id, remoteItems)
                syncAccountPenPresets(token, rootFolder.id, remoteItems)

                val now = System.currentTimeMillis()
                val summary = if (syncedCount == 0) {
                    "Up to date with My Drive / NoteIt"
                } else {
                    "Synced $syncedCount item(s) with My Drive / NoteIt"
                }
                prefsRepo.setLastSync(now, summary)
                _uiState.value = SyncUiState(
                    isSyncing = false,
                    progressMessage = summary,
                    lastSyncedCount = syncedCount
                )
                true
            } catch (e: DriveApiException) {
                if (e.code == 401 && token != null) {
                    authManager.invalidateToken(token)
                }
                val msg = "Drive sync error (${e.code}): ${e.message}"
                prefsRepo.setLastSync(System.currentTimeMillis(), msg)
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg)
                false
            } catch (e: Exception) {
                val msg = "Sync failed: ${e.localizedMessage ?: "Check network connection"}"
                prefsRepo.setLastSync(System.currentTimeMillis(), msg)
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg)
                false
            }
        }
    }

    private suspend fun uploadNotebookBundle(
        token: String,
        notebook: NotebookEntity,
        pages: List<PageEntity>,
        parentDriveFolderId: String,
        existingDriveFileId: String?,
        currentRemoteParentId: String?,
        exportPdfBackup: Boolean
    ) {
        // Defensive guard: never overwrite an existing Drive notebook with an empty page list
        if (pages.isEmpty() && existingDriveFileId != null) {
            return
        }
        val embeddedImages = mutableMapOf<String, String>()
        val pageBundles = pages.sortedBy { it.pageIndex }.map { p ->
            val content = PageContentSerializer.decode(p.contentJson)
            content.images.forEach { img ->
                val file = repository.imageFile(img.fileName)
                if (file.exists() && file.length() < 4_000_000L && !embeddedImages.containsKey(img.fileName)) {
                    val encoded = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                    embeddedImages[img.fileName] = encoded
                }
            }
            PageExportBundle(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                content = content,
                updatedAt = p.updatedAt
            )
        }

        val bundle = NotebookExportBundle(
            id = notebook.id,
            title = notebook.title,
            folderId = notebook.folderId,
            coverColorHex = notebook.coverColorHex,
            coverStyle = notebook.coverStyle,
            defaultTemplate = notebook.defaultTemplate,
            defaultPaperColorHex = notebook.defaultPaperColorHex,
            isFavorite = notebook.isFavorite,
            hasPdfBackground = notebook.pdfFileName != null,
            pdfFileName = notebook.pdfFileName,
            createdAt = notebook.createdAt,
            updatedAt = notebook.updatedAt,
            pages = pageBundles,
            embeddedImagesBase64 = embeddedImages
        )

        val safeName = sanitizeFileName(notebook.title)
        val payloadBytes = PageContentSerializer.json.encodeToString(bundle).toByteArray(Charsets.UTF_8)
        val uploaded = apiClient.uploadFileMultipart(
            token = token,
            existingFileId = existingDriveFileId,
            name = "$safeName${DriveSyncPlanner.NOTEBOOK_SUFFIX}",
            parentId = parentDriveFolderId,
            mimeType = DriveSyncPlanner.MIME_JSON,
            bytes = payloadBytes,
            appProperties = mapOf(
                "noteit_id" to notebook.id,
                "noteit_kind" to "notebook"
            )
        )

        // Move remote file if notebook changed folders locally
        if (existingDriveFileId != null && !currentRemoteParentId.isNullOrBlank() && currentRemoteParentId != parentDriveFolderId) {
            runCatching {
                apiClient.updateFileMetadata(
                    token = token,
                    fileId = uploaded.id,
                    addParentId = parentDriveFolderId,
                    removeParentId = currentRemoteParentId
                )
            }
        }

        // Upload original imported source PDF so reinstalls restore full editable PDF backgrounds
        var driveSourcePdfId = notebook.driveSourcePdfFileId
        val sourcePdfFile = notebook.pdfFileName?.let { repository.pdfFile(it) }
        if (sourcePdfFile != null && sourcePdfFile.exists() && driveSourcePdfId == null) {
            val uploadedSource = apiClient.uploadFileMultipart(
                token = token,
                existingFileId = null,
                name = "${safeName}.source.pdf",
                parentId = parentDriveFolderId,
                mimeType = DriveSyncPlanner.MIME_PDF,
                bytes = sourcePdfFile.readBytes(),
                appProperties = mapOf(
                    "noteit_id" to notebook.id,
                    "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF
                )
            )
            driveSourcePdfId = uploadedSource.id
        }

        // Optional human-readable annotated PDF backup visible right next to the notebook in Drive
        var drivePdfId = notebook.drivePdfFileId
        if (exportPdfBackup) {
            val pdfBytes = pdfExportManager.exportToBytes(notebook, pages)
            if (pdfBytes != null && pdfBytes.isNotEmpty()) {
                val pdfRemote = apiClient.uploadFileMultipart(
                    token = token,
                    existingFileId = notebook.drivePdfFileId,
                    name = "$safeName.pdf",
                    parentId = parentDriveFolderId,
                    mimeType = DriveSyncPlanner.MIME_PDF,
                    bytes = pdfBytes,
                    appProperties = mapOf(
                        "noteit_id" to notebook.id,
                        "noteit_kind" to DriveSyncPlanner.KIND_PDF_BACKUP
                    )
                )
                drivePdfId = pdfRemote.id
            }
        }

        val now = System.currentTimeMillis()
        repository.updateNotebookSyncState(
            notebook.copy(
                driveFileId = uploaded.id,
                drivePdfFileId = drivePdfId,
                driveSourcePdfFileId = driveSourcePdfId,
                syncStatus = SyncStatus.SYNCED.name,
                lastSyncedAt = now
            )
        )
    }

    private suspend fun downloadNotebookBundle(
        token: String,
        remote: RemoteDriveItem,
        driveToLocalFolderMap: Map<String, String>,
        remoteSourcePdfsByNoteId: Map<String, RemoteDriveItem>
    ) {
        val bytes = apiClient.downloadFileBytes(token, remote.id)
        if (bytes.isEmpty()) return
        val raw = bytes.toString(Charsets.UTF_8)
        val bundle = runCatching {
            PageContentSerializer.json.decodeFromString<NotebookExportBundle>(raw)
        }.getOrNull() ?: return

        // Restore embedded images
        bundle.embeddedImagesBase64.forEach { (fileName, base64Data) ->
            runCatching {
                val out = File(repository.imageDir, fileName)
                if (!out.exists()) {
                    out.writeBytes(Base64.decode(base64Data, Base64.NO_WRAP))
                }
            }
        }

        // Restore underlying source PDF background for annotated PDFs after reinstall
        var sourcePdfRemoteId: String? = null
        if (bundle.hasPdfBackground && !bundle.pdfFileName.isNullOrBlank()) {
            val localPdf = repository.pdfFile(bundle.pdfFileName)
            val remoteSrc = remoteSourcePdfsByNoteId[bundle.id]
            sourcePdfRemoteId = remoteSrc?.id
            if (!localPdf.exists() && remoteSrc != null) {
                runCatching {
                    val pdfBytes = apiClient.downloadFileBytes(token, remoteSrc.id)
                    if (pdfBytes.isNotEmpty()) localPdf.writeBytes(pdfBytes)
                }
            }
        }

        val resolvedFolderId = remote.parentId?.let { driveToLocalFolderMap[it] } ?: bundle.folderId
        val now = System.currentTimeMillis()
        val notebookEntity = NotebookEntity(
            id = bundle.id,
            title = bundle.title,
            folderId = resolvedFolderId,
            coverColorHex = bundle.coverColorHex,
            coverStyle = bundle.coverStyle,
            defaultTemplate = bundle.defaultTemplate,
            defaultPaperColorHex = bundle.defaultPaperColorHex,
            pdfFileName = bundle.pdfFileName,
            pageCount = bundle.pages.size.coerceAtLeast(1),
            isFavorite = bundle.isFavorite,
            isDeleted = false,
            driveFileId = remote.id,
            driveSourcePdfFileId = sourcePdfRemoteId,
            syncStatus = SyncStatus.SYNCED.name,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            lastOpenedAt = now,
            lastSyncedAt = now
        )
        val pageEntities = bundle.pages.map { p ->
            PageEntity(
                id = p.id,
                notebookId = bundle.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                contentJson = PageContentSerializer.encode(p.content),
                updatedAt = p.updatedAt
            )
        }
        repository.upsertSyncedNotebook(notebookEntity, pageEntities)
    }

    private suspend fun syncAccountSyncedBlocks(
        token: String,
        rootFolderId: String,
        remoteItems: List<RemoteDriveItem>
    ) {
        val localRows = repository.getAllSyncedBlockEntities()
        val remoteMeta = remoteItems.firstOrNull {
            !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_SYNCED_BLOCKS || it.name == DriveSyncPlanner.SYNCED_BLOCKS_FILE)
        }
        val mergedById = mutableMapOf<String, SyncedBlockRecord>()
        localRows.forEach { row ->
            runCatching {
                val payload = PageContentSerializer.json.decodeFromString<SyncedBlockPayload>(row.payloadJson)
                mergedById[row.syncGroupId] = SyncedBlockRecord(row.syncGroupId, payload, row.updatedAt)
            }
        }
        if (remoteMeta != null) {
            runCatching {
                val raw = apiClient.downloadFileBytes(token, remoteMeta.id).toString(Charsets.UTF_8)
                val remotePayload = PageContentSerializer.json.decodeFromString<AccountSyncedBlocksPayload>(raw)
                remotePayload.items.forEach { rec ->
                    val existing = mergedById[rec.syncGroupId]
                    if (existing == null || rec.updatedAt > existing.updatedAt) {
                        mergedById[rec.syncGroupId] = rec
                    }
                }
            }
        }
        if (mergedById.isEmpty()) return

        repository.upsertSyncedBlockEntities(
            mergedById.values.map { rec ->
                SyncedBlockEntity(
                    syncGroupId = rec.syncGroupId,
                    payloadJson = PageContentSerializer.json.encodeToString(rec.payload),
                    updatedAt = rec.updatedAt
                )
            }
        )

        val outPayload = AccountSyncedBlocksPayload(
            updatedAt = System.currentTimeMillis(),
            items = mergedById.values.toList()
        )
        runCatching {
            apiClient.uploadFileMultipart(
                token = token,
                existingFileId = remoteMeta?.id,
                name = DriveSyncPlanner.SYNCED_BLOCKS_FILE,
                parentId = rootFolderId,
                mimeType = DriveSyncPlanner.MIME_JSON,
                bytes = PageContentSerializer.json.encodeToString(outPayload).toByteArray(Charsets.UTF_8),
                appProperties = mapOf(
                    "noteit_id" to "account-synced-blocks",
                    "noteit_kind" to DriveSyncPlanner.KIND_SYNCED_BLOCKS
                )
            )
        }
    }

    private suspend fun syncAccountPenPresets(
        token: String,
        rootFolderId: String,
        remoteItems: List<RemoteDriveItem>
    ) {
        val localPresets = repository.getAllPenPresets()
        val remoteMeta = remoteItems.firstOrNull {
            !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_PEN_PRESETS || it.name == DriveSyncPlanner.PEN_PRESETS_FILE)
        }

        if (remoteMeta != null && localPresets.size <= 5) {
            runCatching {
                val raw = apiClient.downloadFileBytes(token, remoteMeta.id).toString(Charsets.UTF_8)
                val cloud = PageContentSerializer.json.decodeFromString<AccountPresetsPayload>(raw)
                if (cloud.presets.isNotEmpty()) {
                    repository.replacePenPresetsFromCloud(
                        cloud.presets.map { p ->
                            PenPresetEntity(
                                id = p.id,
                                label = p.label,
                                toolType = p.toolType,
                                colorArgb = p.colorArgb,
                                strokeWidth = p.strokeWidth,
                                opacity = p.opacity,
                                pressureSensitivity = p.pressureSensitivity,
                                smoothing = p.smoothing,
                                sortOrder = p.sortOrder
                            )
                        }
                    )
                    return
                }
            }
        }

        if (localPresets.isNotEmpty()) {
            val payload = AccountPresetsPayload(
                updatedAt = System.currentTimeMillis(),
                presets = localPresets.map { p ->
                    PenPresetBundle(
                        id = p.id,
                        label = p.label,
                        toolType = p.toolType,
                        colorArgb = p.colorArgb,
                        strokeWidth = p.strokeWidth,
                        opacity = p.opacity,
                        pressureSensitivity = p.pressureSensitivity,
                        smoothing = p.smoothing,
                        sortOrder = p.sortOrder
                    )
                }
            )
            runCatching {
                apiClient.uploadFileMultipart(
                    token = token,
                    existingFileId = remoteMeta?.id,
                    name = DriveSyncPlanner.PEN_PRESETS_FILE,
                    parentId = rootFolderId,
                    mimeType = DriveSyncPlanner.MIME_JSON,
                    bytes = PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8),
                    appProperties = mapOf(
                        "noteit_id" to "account-pen-presets",
                        "noteit_kind" to DriveSyncPlanner.KIND_PEN_PRESETS
                    )
                )
            }
        }
    }

    private fun FolderEntity.toSnapshot() = LocalFolderSnapshot(
        id = id,
        name = name,
        parentFolderId = parentFolderId,
        driveFolderId = driveFolderId,
        isDeleted = isDeleted,
        syncStatus = parseSyncStatus(syncStatus),
        updatedAt = updatedAt,
        lastSyncedAt = lastSyncedAt,
        colorHex = colorHex,
        iconName = iconName
    )

    private fun NotebookEntity.toSnapshot(localPageCount: Int = 1) = LocalNotebookSnapshot(
        id = id,
        title = title,
        folderId = folderId,
        driveFileId = driveFileId,
        isDeleted = isDeleted,
        syncStatus = parseSyncStatus(syncStatus),
        updatedAt = updatedAt,
        lastSyncedAt = lastSyncedAt,
        localPageCount = localPageCount
    )

    private fun parseSyncStatus(raw: String): SyncStatus {
        return runCatching { SyncStatus.valueOf(raw) }.getOrDefault(SyncStatus.LOCAL_ONLY)
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifEmpty { "Note" }
    }
}

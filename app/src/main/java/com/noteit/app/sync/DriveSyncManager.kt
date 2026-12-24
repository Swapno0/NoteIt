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
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.model.AccountPresetsPayload
import com.noteit.app.model.AccountSyncedBlocksPayload
import com.noteit.app.model.CalendarEventsPayload
import com.noteit.app.model.FolderSyncRecord
import com.noteit.app.model.FoldersIndexPayload
import com.noteit.app.model.NotebookExportBundle
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PageExportBundle
import com.noteit.app.model.PenPresetBundle
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.SyncedBlockRecord
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.pdf.PdfPageCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class SyncUiState(
    val isSyncing: Boolean = false,
    val progressMessage: String = "",
    val lastError: String? = null,
    val needsSignIn: Boolean = false,
    val lastSyncedCount: Int = 0
)

/**
 * Clean, space-efficient Google Drive sync engine:
 * - ALL editable data (folders index, notebooks, strokes, Notion blocks, source PDFs, synced blocks, pen presets)
 *   is GZIP-compressed (~85-90% smaller) and stored privately in Drive's hidden `appDataFolder` — zero clutter!
 * - Auto-migrates any legacy visible `.noteit.json` / `.source.pdf` files from `My Drive / NoteIt/` into `appDataFolder`
 *   and trashes the clutter files automatically.
 * - Visible `My Drive / NoteIt/` only receives clean, readable `.pdf` backups when `exportPdfOnSync` is enabled.
 */
class DriveSyncManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val plannerRepository: PlannerRepository,
    private val prefsRepo: UserPreferencesRepository,
    private val authManager: GoogleDriveAuthManager,
    private val apiClient: GoogleDriveApiClient,
    private val pdfExportManager: PdfExportManager,
    private val pdfPageCache: PdfPageCache
) {
    private val syncMutex = Mutex()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var debouncedSyncJob: Job? = null
    private var activeSyncJob: Job? = null
    private var activeManualSyncJob: Deferred<Boolean>? = null
    private val manualSyncQueued = AtomicBoolean(false)
    private val backgroundSyncQueued = AtomicBoolean(false)
    private val pendingPdfNotebookIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    @Volatile private var editorActive = false
    @Volatile private var plannerActive = false
    @Volatile private var pendingSyncAfterEdit = false

    private data class PdfSyncResult(
        val uploadedCount: Int = 0,
        val failedNames: List<String> = emptyList(),
        val skippedLargeNames: List<String> = emptyList()
    )

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    companion object {
        private const val PERIODIC_WORK_NAME = "noteit_periodic_drive_sync"
        private const val MIME_GZIP = "application/gzip"
        private const val MAX_AUTO_PDF_EXPORT_PAGES = 100
        private const val FOLDERS_INDEX_FILE = DriveSyncPlanner.FOLDERS_INDEX_GZ_FILE
        private const val KIND_FOLDERS_INDEX = DriveSyncPlanner.KIND_FOLDERS_INDEX
        private const val NOTEBOOK_GZ_SUFFIX = DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX
        private const val PEN_PRESETS_GZ_FILE = DriveSyncPlanner.PEN_PRESETS_GZ_FILE

        internal fun mergeFolderSyncRecords(
            localFolders: List<FolderEntity>,
            remoteRecords: List<FolderSyncRecord>
        ): MutableMap<String, FolderSyncRecord> {
            val localById = localFolders.associateBy { it.id }
            val merged = mutableMapOf<String, FolderSyncRecord>()
            localFolders.forEach { f ->
                merged[f.id] = FolderSyncRecord(
                    id = f.id,
                    name = f.name,
                    parentFolderId = f.parentFolderId,
                    colorHex = f.colorHex,
                    iconName = f.iconName,
                    isDeleted = f.isDeleted,
                    createdAt = f.createdAt,
                    updatedAt = f.updatedAt
                )
            }
            remoteRecords.forEach { rec ->
                val local = localById[rec.id]
                val existing = merged[rec.id]
                when {
                    local != null && local.isDeleted && !rec.isDeleted && rec.updatedAt <= local.updatedAt -> Unit
                    existing == null || rec.updatedAt > existing.updatedAt -> merged[rec.id] = rec
                }
            }
            return merged
        }
        private const val SYNCED_BLOCKS_GZ_FILE = DriveSyncPlanner.SYNCED_BLOCKS_GZ_FILE
    }

    fun setEditorActive(active: Boolean) {
        editorActive = active
        if (active) {
            // Never trigger mid-sentence Drive sync or PDF exports while actively writing.
            debouncedSyncJob?.cancel()
        }
    }

    fun setPlannerActive(active: Boolean) {
        plannerActive = active
        if (active) {
            // Defer Drive sync while actively editing Databases or Calendar, just like the Editor.
            debouncedSyncJob?.cancel()
        }
    }

    fun markEditedInEditor() {
        pendingSyncAfterEdit = true
    }

    fun markPlannerDataChanged() {
        if (editorActive || plannerActive) {
            pendingSyncAfterEdit = true
            return
        }
        requestDebouncedSync()
    }

    fun requestSyncAfterEditorExit() {
        editorActive = false
        if (pendingSyncAfterEdit && !plannerActive) {
            pendingSyncAfterEdit = false
            scheduleDeferredSync(1_500L)
        }
    }

    fun requestSyncAfterPlannerExit() {
        plannerActive = false
        if (pendingSyncAfterEdit && !editorActive) {
            pendingSyncAfterEdit = false
            scheduleDeferredSync(1_500L)
        }
    }

    fun requestSyncOnAppBackground(fromSaveFlush: Boolean = false) {
        editorActive = false
        plannerActive = false
        if (pendingSyncAfterEdit || fromSaveFlush) {
            pendingSyncAfterEdit = false
            scheduleDeferredSync(1_500L)
        }
    }

    fun requestDebouncedSync() {
        if (editorActive || plannerActive) {
            pendingSyncAfterEdit = true
            return
        }
        scheduleDeferredSync(15_000L)
    }

    private fun scheduleDeferredSync(delayMs: Long) {
        debouncedSyncJob?.cancel()
        debouncedSyncJob = syncScope.launch {
            delay(delayMs)
            val prefs = prefsRepo.current()
            if (prefs.autoSyncEnabled && !prefs.googleAccountEmail.isNullOrBlank()) {
                launchBackgroundSync()
            }
        }
    }

    private fun launchBackgroundSync() {
        if (activeSyncJob?.isActive == true) {
            backgroundSyncQueued.set(true)
            return
        }
        activeSyncJob = syncScope.launch {
            try {
                syncNow()
            } finally {
                if (backgroundSyncQueued.compareAndSet(true, false)) {
                    scheduleDeferredSync(2_000L)
                }
            }
        }
    }

    /**
     * Runs a user-initiated manual sync on the app-level [syncScope] so navigating away
     * from Settings, Library, or the Editor never cancels it.
     */
    fun startManualSync(allowPdfWhileEditing: Boolean = true): Deferred<Boolean> {
        debouncedSyncJob?.cancel()
        if (syncMutex.isLocked && !manualSyncQueued.compareAndSet(false, true)) {
            return activeManualSyncJob ?: syncScope.async { true }
        }
        val job = syncScope.async {
            runSyncInternal(allowPdfWhileEditing = allowPdfWhileEditing, manual = true)
        }
        activeManualSyncJob = job
        return job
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

    suspend fun syncNow(allowPdfWhileEditing: Boolean = false, manual: Boolean = false): Boolean {
        return if (manual) {
            startManualSync(allowPdfWhileEditing = true).await()
        } else {
            withContext(Dispatchers.IO) {
                runSyncInternal(allowPdfWhileEditing = allowPdfWhileEditing, manual = false)
            }
        }
    }

    private suspend fun runSyncInternal(allowPdfWhileEditing: Boolean, manual: Boolean): Boolean {
        if (!manual && syncMutex.isLocked) return false
        return syncMutex.withLock {
            if (manual) {
                manualSyncQueued.set(false)
            }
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

            if (!authManager.hasAppDataPermission()) {
                val msg = "Tap Sign Out → Sign In once in Settings to enable hidden compressed Drive sync."
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg, needsSignIn = true)
                return@withLock false
            }

            _uiState.value = SyncUiState(isSyncing = true, progressMessage = "Connecting to Google Drive…")
            var token: String? = null
            var finishedCleanly = false
            try {
                token = authManager.getAccessToken()
                if (token.isNullOrBlank()) {
                    _uiState.value = SyncUiState(
                        isSyncing = false,
                        lastError = "Unable to obtain Google Drive access token. Please reconnect in Settings.",
                        needsSignIn = true
                    )
                    finishedCleanly = true
                    return@withLock false
                }

                val ok = try {
                    executeSyncPass(token, prefs.exportPdfOnSync, allowPdfWhileEditing, manual)
                } catch (e: DriveApiException) {
                    if (e.code == 401) {
                        authManager.invalidateToken(token)
                        val refreshed = authManager.getAccessToken()
                        if (refreshed.isNullOrBlank()) {
                            throw e
                        }
                        token = refreshed
                        _uiState.value = _uiState.value.copy(progressMessage = "Refreshing Google Drive session…")
                        executeSyncPass(refreshed, prefs.exportPdfOnSync, allowPdfWhileEditing, manual)
                    } else {
                        throw e
                    }
                }
                finishedCleanly = true
                ok
            } catch (e: CancellationException) {
                throw e
            } catch (e: DriveApiException) {
                if (e.code == 401 && token != null) {
                    authManager.invalidateToken(token)
                }
                val msg = "Drive sync error (${e.code}): ${e.message}"
                prefsRepo.setLastSync(System.currentTimeMillis(), msg)
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg, needsSignIn = e.code == 401)
                finishedCleanly = true
                false
            } catch (e: Exception) {
                val msg = "Sync failed: ${e.localizedMessage ?: "Check network connection"}"
                prefsRepo.setLastSync(System.currentTimeMillis(), msg)
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg)
                finishedCleanly = true
                false
            } finally {
                if (!finishedCleanly && _uiState.value.isSyncing) {
                    _uiState.value = _uiState.value.copy(
                        isSyncing = false,
                        progressMessage = "Sync cancelled"
                    )
                }
            }
        }
    }

    private suspend fun executeSyncPass(
        token: String,
        exportPdfOnSync: Boolean,
        allowPdfWhileEditing: Boolean,
        manual: Boolean
    ): Boolean {
        // 1. Scan hidden compressed appDataFolder
        _uiState.value = _uiState.value.copy(progressMessage = "Scanning hidden cloud storage…")
        var appDataItems = apiClient.listAppDataFiles(token)

        // 2. Find visible `My Drive / NoteIt/` folder and fetch children once
        // Skip the recursive visible Drive scan entirely when PDF backups are off and legacy migration is already complete.
        val prefsSnapshot = prefsRepo.current()
        val needsVisibleScan = exportPdfOnSync || !prefsSnapshot.legacyDriveMigrationDone
        var visibleDriveError: String? = null
        val legacyRootFolder = if (needsVisibleScan) {
            try {
                apiClient.findOrCreateRootFolder(token, "NoteIt")
            } catch (e: DriveApiException) {
                if (e.code == 401) throw e
                if (exportPdfOnSync) {
                    visibleDriveError = "Drive folder access failed (${e.code}): ${e.message}"
                }
                null
            } catch (e: Exception) {
                if (exportPdfOnSync) {
                    visibleDriveError = "Drive folder access failed: ${e.localizedMessage ?: "Check connection"}"
                }
                null
            }
        } else null

        var visibleItems: List<RemoteDriveItem>? = null
        if (legacyRootFolder != null) {
            prefsRepo.setDriveRootFolderId(legacyRootFolder.id)
            visibleItems = try {
                apiClient.listChildrenRecursive(token, legacyRootFolder.id)
            } catch (e: DriveApiException) {
                if (e.code == 401) throw e
                if (exportPdfOnSync) {
                    visibleDriveError = "Unable to scan My Drive / NoteIt (${e.code}): ${e.message}"
                }
                null
            } catch (e: Exception) {
                if (exportPdfOnSync) {
                    visibleDriveError = "Unable to scan My Drive / NoteIt: ${e.localizedMessage ?: "Check connection"}"
                }
                null
            }

            if (visibleItems != null) {
                val migrated = migrateAndCleanLegacyVisibleFiles(token, visibleItems)
                if (migrated) {
                    appDataItems = apiClient.listAppDataFiles(token)
                    visibleItems = try {
                        apiClient.listChildrenRecursive(token, legacyRootFolder.id)
                    } catch (e: DriveApiException) {
                        if (e.code == 401) throw e
                        if (exportPdfOnSync) {
                            visibleDriveError = "Unable to rescan My Drive / NoteIt (${e.code}): ${e.message}"
                        }
                        null
                    } catch (e: Exception) {
                        if (exportPdfOnSync) {
                            visibleDriveError = "Unable to rescan My Drive / NoteIt: ${e.localizedMessage ?: "Check connection"}"
                        }
                        null
                    }
                    if (visibleItems != null && !prefsSnapshot.legacyDriveMigrationDone) {
                        prefsRepo.setLegacyDriveMigrationDone(true)
                    }
                } else if (!prefsSnapshot.legacyDriveMigrationDone) {
                    prefsRepo.setLegacyDriveMigrationDone(true)
                }
            }
        }

        // 3. Reconcile full folder tree via single tiny `folders_index.noteit.gz`
        var syncedCount = syncFoldersIndex(token, appDataItems)

        // Clean up any accidental identical unsynced `(Conflict)` copies before reading local state
        repository.pruneIdenticalUnsyncedConflictCopies()

        var localNotebooks = repository.getAllNotebooksIncludingDeleted()
        val localFolders = repository.getAllFoldersIncludingDeleted()

        // Index remote hidden appData notebooks & source PDFs (excluding system `.noteit.gz` metadata files)
        val remoteNotebookItems = DriveSyncPlanner.filterRemoteAppDataNotebooks(appDataItems)
        val remoteSourcePdfItems = appDataItems.filter {
            it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF && !it.trashed && it.noteItId != null
        }
        val remoteSourcePdfsByNoteId = remoteSourcePdfItems.associateBy { it.noteItId!! }
        val remoteSourcePdfsListByNoteId = remoteSourcePdfItems.groupBy { it.noteItId!! }
        val remoteSourcePdfsByName = remoteSourcePdfItems.associateBy { it.name }

        // Clean reinstall starter check
        val isFreshStarter = DriveSyncPlanner.isUntouchedFreshStarter(
            localFolders = localFolders.map { it.toSnapshot() },
            localNotebooks = localNotebooks.map { it.toSnapshot(repository.getPages(it.id).size) },
            remoteItems = remoteNotebookItems
        )
        if (isFreshStarter) {
            repository.removeUntouchedSeededStarter()
            localNotebooks = repository.getAllNotebooksIncludingDeleted()
        }

        val remoteById = remoteNotebookItems.associateBy { it.id }
        val remoteByLocalId = remoteNotebookItems.mapNotNull { r -> r.noteItId?.let { it to r } }.toMap()
        val matchedRemoteIds = mutableSetOf<String>()
        val uploadedNotebookIds = mutableSetOf<String>()

        // 4. Reconcile notebooks (upload GZIP to appDataFolder / download / recover empty / delete)
        for ((idx, initialNb) in localNotebooks.withIndex()) {
            val nb = repository.getNotebookById(initialNb.id) ?: continue
            val remote = nb.driveFileId?.let { remoteById[it] } ?: remoteByLocalId[nb.id]
            if (remote != null) matchedRemoteIds.add(remote.id)

            val pages = repository.getPages(nb.id)
            val localDirty = nb.syncStatus == SyncStatus.DIRTY.name ||
                nb.syncStatus == SyncStatus.LOCAL_ONLY.name ||
                nb.updatedAt > nb.lastSyncedAt
            val remoteChanged = remote != null && remote.modifiedTimeMs > nb.lastSyncedAt + 2000L

            _uiState.value = _uiState.value.copy(
                progressMessage = "Syncing notebook ${idx + 1} of ${localNotebooks.size}…"
            )

            when {
                nb.isDeleted -> {
                    if (remote != null) {
                        val remoteDeleted = runCatching {
                            apiClient.deleteFilePermanently(token, remote.id)
                            true
                        }.getOrElse { err ->
                            err.message?.contains("404") == true
                        }
                        if (remoteDeleted) {
                            remoteSourcePdfsListByNoteId[nb.id].orEmpty().forEach { src ->
                                runCatching { apiClient.deleteFilePermanently(token, src.id) }
                            }
                            nb.drivePdfFileId?.let { pdfId ->
                                runCatching { apiClient.trashFile(token, pdfId) }
                            }
                            pendingPdfNotebookIds.remove(nb.id)
                            repository.deletePermanently(nb.id, keepCloudTombstone = false)
                            syncedCount++
                        }
                    } else if (nb.syncStatus == SyncStatus.PENDING_DELETE.name) {
                        pendingPdfNotebookIds.remove(nb.id)
                        repository.deletePermanently(nb.id, keepCloudTombstone = false)
                    }
                }

                remote != null && pages.isEmpty() -> {
                    // Self-healing recovery: restore missing local pages from hidden cloud storage
                    downloadNotebookFromDrive(token, remote, remoteSourcePdfsByNoteId, remoteSourcePdfsByName)
                    syncedCount++
                }

                remote == null -> {
                    if (pages.isNotEmpty()) {
                        uploadNotebookCompressedToAppData(token, nb, pages, null, remoteSourcePdfsByNoteId[nb.id]?.id, remoteSourcePdfsByName)
                        uploadedNotebookIds.add(nb.id)
                        syncedCount++
                    }
                }

                localDirty && remoteChanged -> {
                    val remoteBundle = fetchNotebookBundle(token, remote.id)
                    val localPageSnapshots = pages.map {
                        LocalPageSnapshot(it.pageIndex, it.template, it.paperColorHex, it.contentJson, it.bookmarkLabel, it.bookmarkColorHex)
                    }
                    when {
                        remoteBundle == null -> {
                            uploadNotebookCompressedToAppData(token, nb, pages, remote.id, remoteSourcePdfsByNoteId[nb.id]?.id, remoteSourcePdfsByName)
                            uploadedNotebookIds.add(nb.id)
                        }
                        nb.coverColorHex == remoteBundle.coverColorHex &&
                            DriveSyncPlanner.hasIdenticalNotebookContent(nb.title, localPageSnapshots, remoteBundle) -> {
                            // Content is identical — skip creating a duplicate conflict copy and anchor lastSyncedAt
                            val fresh = repository.getNotebookById(nb.id)
                            if (fresh != null && !fresh.isDeleted) {
                                repository.updateNotebookSyncState(
                                    fresh.copy(
                                        driveFileId = remote.id,
                                        syncStatus = SyncStatus.SYNCED.name,
                                        lastSyncedAt = maxOf(System.currentTimeMillis(), remote.modifiedTimeMs)
                                    )
                                )
                            }
                        }
                        else -> {
                            val fresh = repository.getNotebookById(nb.id)
                            if (fresh != null && !fresh.isDeleted) {
                                if (!fresh.title.endsWith(" (Conflict)")) {
                                    repository.createConflictCopySilent(fresh.id, "${fresh.title} (Conflict)")
                                }
                                applyDownloadedNotebookBundle(
                                    token = token,
                                    remote = remote,
                                    bundle = remoteBundle,
                                    remoteSourcePdfsByNoteId = remoteSourcePdfsByNoteId,
                                    remoteSourcePdfsByName = remoteSourcePdfsByName,
                                    existingDrivePdfFileId = fresh.drivePdfFileId
                                )
                            }
                        }
                    }
                    syncedCount++
                }

                localDirty -> {
                    uploadNotebookCompressedToAppData(token, nb, pages, remote.id, remoteSourcePdfsByNoteId[nb.id]?.id, remoteSourcePdfsByName)
                    uploadedNotebookIds.add(nb.id)
                    syncedCount++
                }

                remoteChanged -> {
                    downloadNotebookFromDrive(token, remote, remoteSourcePdfsByNoteId, remoteSourcePdfsByName)
                    syncedCount++
                }
            }
        }

        // Pull brand-new notebooks stored in appDataFolder (e.g., fresh reinstall or second device)
        for (remoteNb in remoteNotebookItems) {
            if (remoteNb.id !in matchedRemoteIds) {
                val localById = remoteNb.noteItId?.let { repository.getNotebookById(it) }
                if (localById?.isDeleted == true) {
                    val remoteDeleted = runCatching {
                        apiClient.deleteFilePermanently(token, remoteNb.id)
                        true
                    }.getOrElse { err ->
                        err.message?.contains("404") == true
                    }
                    if (remoteDeleted) {
                        remoteSourcePdfsListByNoteId[localById.id].orEmpty().forEach { src ->
                            runCatching { apiClient.deleteFilePermanently(token, src.id) }
                        }
                        localById.drivePdfFileId?.let { pdfId ->
                            runCatching { apiClient.trashFile(token, pdfId) }
                        }
                        pendingPdfNotebookIds.remove(localById.id)
                        repository.deletePermanently(localById.id, keepCloudTombstone = false)
                        syncedCount++
                    }
                    continue
                }
                _uiState.value = _uiState.value.copy(progressMessage = "Restoring ${remoteNb.name}…")
                downloadNotebookFromDrive(token, remoteNb, remoteSourcePdfsByNoteId, remoteSourcePdfsByName)
                syncedCount++
            }
        }

        // 5. Sync account-level Live Synced Blocks, Pen Presets, Custom Databases & Calendar Events (compressed in appDataFolder)
        syncAccountSyncedBlocks(token, appDataItems)
        syncAccountPenPresets(token, appDataItems)
        runCatching { syncUserDatabases(token, appDataItems) }
        runCatching { syncCalendarEvents(token, appDataItems) }

        // 6. Optional clean readable PDF backups in visible `My Drive / NoteIt/` (skipped while actively writing unless manual)
        var pdfResult = PdfSyncResult()
        if (exportPdfOnSync) {
            if (!allowPdfWhileEditing && editorActive) {
                pendingPdfNotebookIds.addAll(uploadedNotebookIds)
            } else if (legacyRootFolder != null && visibleItems != null) {
                _uiState.value = _uiState.value.copy(progressMessage = "Updating readable PDF backups…")
                pdfResult = syncVisiblePdfBackups(
                    token = token,
                    rootFolderId = legacyRootFolder.id,
                    visibleItems = visibleItems,
                    uploadedNotebookIds = uploadedNotebookIds,
                    manual = manual
                )
            } else if (uploadedNotebookIds.isNotEmpty()) {
                pendingPdfNotebookIds.addAll(uploadedNotebookIds)
            }
        }

        val now = System.currentTimeMillis()
        val hasPdfError = visibleDriveError != null || pdfResult.failedNames.isNotEmpty()
        val summary = if (!exportPdfOnSync) {
            if (syncedCount == 0) {
                "Up to date in hidden App Data (PDF backups off in Settings)"
            } else {
                "Synced $syncedCount item(s) to hidden App Data (PDF backups off in Settings)"
            }
        } else if (syncedCount == 0 && pdfResult.uploadedCount == 0) {
            if (pdfResult.skippedLargeNames.isNotEmpty()) {
                "Up to date (${pdfResult.skippedLargeNames.size} large PDF(s) skipped in auto sync)"
            } else {
                "Up to date"
            }
        } else {
            val parts = mutableListOf<String>()
            if (syncedCount > 0) parts.add("Synced $syncedCount note(s)")
            if (pdfResult.uploadedCount > 0) parts.add("updated ${pdfResult.uploadedCount} PDF(s) in Drive")
            parts.joinToString(", ")
        }

        if (exportPdfOnSync && hasPdfError) {
            val errorMsg = buildString {
                if (syncedCount > 0) {
                    append("Notes synced to hidden App Data, but ")
                }
                if (visibleDriveError != null) {
                    append(visibleDriveError)
                }
                if (pdfResult.failedNames.isNotEmpty()) {
                    if (visibleDriveError != null) append(" • ")
                    append("failed to update PDF(s): ${pdfResult.failedNames.joinToString(", ")}")
                }
            }
            prefsRepo.setLastSync(now, errorMsg)
            _uiState.value = SyncUiState(
                isSyncing = false,
                progressMessage = summary,
                lastError = errorMsg,
                lastSyncedCount = syncedCount + pdfResult.uploadedCount
            )
            return syncedCount > 0 || pdfResult.uploadedCount > 0
        }

        prefsRepo.setLastSync(now, summary)
        _uiState.value = SyncUiState(
            isSyncing = false,
            progressMessage = summary,
            lastSyncedCount = syncedCount + pdfResult.uploadedCount
        )
        return true
    }

    /**
     * One-time cleanup: moves any legacy visible `.noteit.json`, `pen_presets.noteit.json`,
     * `synced_blocks.noteit.json`, and `.source.pdf` clutter out of `My Drive / NoteIt/` by importing
     * them locally and trashing the visible copies so Drive only shows clean PDFs!
     */
    private suspend fun migrateAndCleanLegacyVisibleFiles(
        token: String,
        visibleItems: List<RemoteDriveItem>
    ): Boolean {
        val legacyClutter = visibleItems.filter { item ->
            !item.trashed && item.mimeType != DriveSyncPlanner.MIME_FOLDER && (
                item.name.endsWith(DriveSyncPlanner.NOTEBOOK_SUFFIX) ||
                    item.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF ||
                    item.itemKind == DriveSyncPlanner.KIND_PEN_PRESETS ||
                    item.itemKind == DriveSyncPlanner.KIND_SYNCED_BLOCKS ||
                    item.name == DriveSyncPlanner.PEN_PRESETS_FILE ||
                    item.name == DriveSyncPlanner.SYNCED_BLOCKS_FILE
                )
        }
        if (legacyClutter.isEmpty()) return false

        _uiState.value = _uiState.value.copy(progressMessage = "Cleaning up legacy Drive JSON files…")
        val legacySourcePdfs = legacyClutter
            .filter { it.itemKind == DriveSyncPlanner.KIND_SOURCE_PDF && it.noteItId != null }
            .associateBy { it.noteItId!! }

        // Restore any legacy notebook whose local copy is missing or empty before trashing visible clutter
        for (item in legacyClutter) {
            if (item.name.endsWith(DriveSyncPlanner.NOTEBOOK_SUFFIX) &&
                item.name != DriveSyncPlanner.PEN_PRESETS_FILE &&
                item.name != DriveSyncPlanner.SYNCED_BLOCKS_FILE
            ) {
                val localNb = item.noteItId?.let { repository.getNotebookById(it) }
                val localPagesCount = localNb?.let { repository.getPages(it.id).size } ?: 0
                if (localNb == null || localPagesCount == 0) {
                    runCatching { downloadNotebookFromDrive(token, item, legacySourcePdfs) }
                }
            }
        }

        // Trash all legacy visible JSON & source.pdf clutter files
        for (clutter in legacyClutter) {
            runCatching { apiClient.trashFile(token, clutter.id) }
        }
        return true
    }

    private suspend fun syncFoldersIndex(token: String, appDataItems: List<RemoteDriveItem>): Int {
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (it.itemKind == KIND_FOLDERS_INDEX || it.name == FOLDERS_INDEX_FILE)
        }
        val remoteRecords = if (remoteMeta != null) {
            runCatching {
                val rawBytes = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id))
                PageContentSerializer.json.decodeFromString<FoldersIndexPayload>(rawBytes.toString(Charsets.UTF_8)).folders
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        // Re-read fresh local folders AFTER the network download so concurrent local deletions are never overwritten.
        val freshLocalFolders = repository.getAllFoldersIncludingDeleted()
        val merged = mergeFolderSyncRecords(freshLocalFolders, remoteRecords)
        if (merged.isEmpty()) return 0

        val now = System.currentTimeMillis()
        // Apply non-deleted folders parent-first, skipping any folder deleted mid-loop.
        val sortedRecords = merged.values.sortedWith(compareBy({ if (it.parentFolderId == null) 0 else 1 }, { it.name.lowercase() }))
        sortedRecords.forEach { rec ->
            if (!rec.isDeleted) {
                val currentLocal = repository.getFolderById(rec.id)
                if (currentLocal?.isDeleted == true) {
                    merged[rec.id] = FolderSyncRecord(
                        id = currentLocal.id,
                        name = currentLocal.name,
                        parentFolderId = currentLocal.parentFolderId,
                        colorHex = currentLocal.colorHex,
                        iconName = currentLocal.iconName,
                        isDeleted = true,
                        createdAt = currentLocal.createdAt,
                        updatedAt = currentLocal.updatedAt
                    )
                } else {
                    repository.upsertSyncedFolder(
                        FolderEntity(
                            id = rec.id,
                            name = rec.name,
                            parentFolderId = rec.parentFolderId,
                            colorHex = rec.colorHex,
                            iconName = rec.iconName,
                            isDeleted = false,
                            driveFolderId = null,
                            syncStatus = SyncStatus.SYNCED.name,
                            createdAt = rec.createdAt.takeIf { it > 0L } ?: now,
                            updatedAt = rec.updatedAt.takeIf { it > 0L } ?: now,
                            lastSyncedAt = now
                        )
                    )
                }
            }
        }

        val payload = FoldersIndexPayload(updatedAt = now, folders = merged.values.toList())
        val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8))
        val uploadSucceeded = runCatching {
            apiClient.uploadAppDataFile(
                token = token,
                existingFileId = remoteMeta?.id,
                name = FOLDERS_INDEX_FILE,
                mimeType = MIME_GZIP,
                bytes = compressed,
                appProperties = mapOf("noteit_id" to "account-folders-index", "noteit_kind" to KIND_FOLDERS_INDEX)
            )
            true
        }.getOrDefault(false)

        // Only purge local deletion tombstones AFTER the updated folders index is safely persisted in Drive.
        if (uploadSucceeded) {
            merged.values.forEach { rec ->
                if (rec.isDeleted) {
                    repository.hardDeleteFolder(rec.id)
                }
            }
        }
        return if (remoteMeta == null) 1 else 0
    }

    private suspend fun uploadNotebookCompressedToAppData(
        token: String,
        notebook: NotebookEntity,
        pages: List<PageEntity>,
        existingAppDataFileId: String?,
        existingSourcePdfId: String?,
        remoteSourcePdfsByName: Map<String, RemoteDriveItem> = emptyMap()
    ) {
        if (pages.isEmpty() && existingAppDataFileId != null) return

        val embeddedImages = mutableMapOf<String, String>()
        val pageBundles = pages.sortedBy { it.pageIndex }.map { p ->
            val content = PageContentSerializer.decodeOrNull(p.contentJson)
                ?: error("Could not read page ${p.pageIndex + 1}. Sync stopped to protect the stored copy.")
            content.images.forEach { img ->
                val file = repository.imageFile(img.fileName)
                if (file.exists() && file.length() < 4_000_000L && !embeddedImages.containsKey(img.fileName)) {
                    embeddedImages[img.fileName] = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                }
            }
            PageExportBundle(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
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
            hasPdfBackground = notebook.pdfFileName != null || pages.any { it.pdfFileName != null },
            pdfFileName = notebook.pdfFileName,
            createdAt = notebook.createdAt,
            updatedAt = notebook.updatedAt,
            pages = pageBundles,
            embeddedImagesBase64 = embeddedImages,
            isDatabaseNotebook = notebook.isDatabaseNotebook
        )

        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpGz = File(syncTmpDir, "${notebook.id}_${System.currentTimeMillis()}.noteit.gz")
        val uploaded = try {
            @OptIn(ExperimentalSerializationApi::class)
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(tmpGz))).use { gz ->
                PageContentSerializer.json.encodeToStream(bundle, gz)
                gz.finish()
            }
            apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = existingAppDataFileId,
                name = "${notebook.id}$NOTEBOOK_GZ_SUFFIX",
                mimeType = MIME_GZIP,
                file = tmpGz,
                appProperties = mapOf(
                    "noteit_id" to notebook.id,
                    "noteit_kind" to "notebook"
                )
            )
        } finally {
            tmpGz.delete()
        }

        // Upload hidden original source PDF into appDataFolder using resumable streaming so huge PDFs never OOM
        var sourcePdfRemoteId = existingSourcePdfId ?: notebook.driveSourcePdfFileId
        val localPdf = notebook.pdfFileName?.let { repository.pdfFile(it) }
        if (localPdf != null && localPdf.exists() && sourcePdfRemoteId == null) {
            val uploadedSrc = apiClient.uploadAppDataFileFromFile(
                token = token,
                existingFileId = null,
                name = "${notebook.id}.source.pdf",
                mimeType = DriveSyncPlanner.MIME_PDF,
                file = localPdf,
                appProperties = mapOf(
                    "noteit_id" to notebook.id,
                    "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF
                )
            )
            sourcePdfRemoteId = uploadedSrc.id
        }

        // Upload any additional PDFs inserted onto individual pages (one upload per distinct PDF file).
        val extraPdfNames = pages.mapNotNull { it.pdfFileName }.distinct().filter { it != notebook.pdfFileName }
        for (extraName in extraPdfNames) {
            if (remoteSourcePdfsByName.containsKey(extraName)) continue
            val extraFile = repository.pdfFile(extraName)
            if (extraFile.exists() && extraFile.length() > 0L) {
                runCatching {
                    apiClient.uploadAppDataFileFromFile(
                        token = token,
                        existingFileId = null,
                        name = extraName,
                        mimeType = DriveSyncPlanner.MIME_PDF,
                        file = extraFile,
                        appProperties = mapOf(
                            "noteit_id" to notebook.id,
                            "noteit_kind" to DriveSyncPlanner.KIND_SOURCE_PDF
                        )
                    )
                }
            }
        }

        val latestLocal = repository.getNotebookById(notebook.id)
        if (latestLocal == null || latestLocal.isDeleted) return
        val now = System.currentTimeMillis()
        repository.updateNotebookSyncState(
            latestLocal.copy(
                driveFileId = uploaded.id,
                driveSourcePdfFileId = sourcePdfRemoteId,
                syncStatus = SyncStatus.SYNCED.name,
                lastSyncedAt = maxOf(now, uploaded.modifiedTimeMs)
            )
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun fetchNotebookBundle(token: String, fileId: String): NotebookExportBundle? {
        val syncTmpDir = File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tmpFile = File(syncTmpDir, "dl_${fileId}_${System.currentTimeMillis()}.noteit.gz")
        return try {
            val downloaded = apiClient.downloadFileToFile(token, fileId, tmpFile)
            if (!downloaded || tmpFile.length() == 0L) return null
            runCatching {
                PushbackInputStream(BufferedInputStream(FileInputStream(tmpFile)), 2).use { pbis ->
                    val magic = ByteArray(2)
                    val read = pbis.read(magic)
                    if (read > 0) pbis.unread(magic, 0, read)
                    val isGzip = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
                    if (isGzip) {
                        GZIPInputStream(pbis).use { gz ->
                            PageContentSerializer.json.decodeFromStream<NotebookExportBundle>(gz)
                        }
                    } else {
                        PageContentSerializer.json.decodeFromStream<NotebookExportBundle>(pbis)
                    }
                }
            }.getOrNull()
        } finally {
            tmpFile.delete()
        }
    }

    private suspend fun downloadNotebookFromDrive(
        token: String,
        remote: RemoteDriveItem,
        remoteSourcePdfsByNoteId: Map<String, RemoteDriveItem>,
        remoteSourcePdfsByName: Map<String, RemoteDriveItem> = emptyMap()
    ) {
        val bundle = fetchNotebookBundle(token, remote.id) ?: return
        val existingPdfFileId = repository.getNotebookById(bundle.id)?.drivePdfFileId
        applyDownloadedNotebookBundle(
            token = token,
            remote = remote,
            bundle = bundle,
            remoteSourcePdfsByNoteId = remoteSourcePdfsByNoteId,
            remoteSourcePdfsByName = remoteSourcePdfsByName,
            existingDrivePdfFileId = existingPdfFileId
        )
    }

    private suspend fun applyDownloadedNotebookBundle(
        token: String,
        remote: RemoteDriveItem,
        bundle: NotebookExportBundle,
        remoteSourcePdfsByNoteId: Map<String, RemoteDriveItem>,
        remoteSourcePdfsByName: Map<String, RemoteDriveItem> = emptyMap(),
        existingDrivePdfFileId: String?
    ) {
        bundle.embeddedImagesBase64.forEach { (fileName, base64Data) ->
            runCatching {
                val out = File(repository.imageDir, fileName)
                if (!out.exists()) {
                    out.writeBytes(Base64.decode(base64Data, Base64.NO_WRAP))
                }
            }
        }

        var sourcePdfRemoteId: String? = null
        if (bundle.hasPdfBackground && !bundle.pdfFileName.isNullOrBlank()) {
            val localPdf = repository.pdfFile(bundle.pdfFileName)
            val remoteSrc = remoteSourcePdfsByNoteId[bundle.id]
            sourcePdfRemoteId = remoteSrc?.id
            if (!localPdf.exists() && remoteSrc != null) {
                runCatching {
                    pdfPageCache.evictNotebook(bundle.pdfFileName)
                    apiClient.downloadFileToFile(token, remoteSrc.id, localPdf)
                }
            }
        }

        // Restore any extra per-page PDF files referenced by pages in this notebook.
        val extraPdfNames = bundle.pages.mapNotNull { it.pdfFileName }.distinct().filter { it != bundle.pdfFileName }
        for (extraName in extraPdfNames) {
            val localExtra = repository.pdfFile(extraName)
            if (!localExtra.exists()) {
                val remoteExtra = remoteSourcePdfsByName[extraName]
                if (remoteExtra != null) {
                    runCatching {
                        pdfPageCache.evictNotebook(extraName)
                        apiClient.downloadFileToFile(token, remoteExtra.id, localExtra)
                    }
                }
            }
        }

        val now = System.currentTimeMillis()
        val anchoredSyncTs = maxOf(now, remote.modifiedTimeMs)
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
            isDeleted = false,
            isDatabaseNotebook = bundle.isDatabaseNotebook,
            driveFileId = remote.id,
            drivePdfFileId = existingDrivePdfFileId,
            driveSourcePdfFileId = sourcePdfRemoteId,
            syncStatus = SyncStatus.SYNCED.name,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            lastOpenedAt = now,
            lastSyncedAt = anchoredSyncTs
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
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                pdfFileName = p.pdfFileName,
                pdfPageIndex = p.pdfPageIndex,
                contentJson = PageContentStorage.writeIfLarge(p.id, PageContentSerializer.encode(p.content), now),
                strokeCount = p.content.strokes.size,
                updatedAt = p.updatedAt
            )
        }
        val latestLocalBeforeUpsert = repository.getNotebookById(bundle.id)
        if (latestLocalBeforeUpsert?.isDeleted == true) return
        repository.upsertSyncedNotebook(notebookEntity, pageEntities)
    }

    /**
     * Keeps visible `My Drive / NoteIt/` super clean — ONLY human-readable `.pdf` exports (no JSON clutter!).
     */
    private suspend fun syncVisiblePdfBackups(
        token: String,
        rootFolderId: String,
        visibleItems: List<RemoteDriveItem>,
        uploadedNotebookIds: Set<String>,
        manual: Boolean
    ): PdfSyncResult {
        val folderByLocalId = visibleItems
            .filter { it.mimeType == DriveSyncPlanner.MIME_FOLDER && !it.trashed && it.noteItId != null }
            .associateBy { it.noteItId!! }
            .toMutableMap()

        val localFolders = DriveSyncPlanner.sortFoldersParentFirst(
            repository.getAllFoldersIncludingDeleted().filterNot { it.isDeleted }.map { it.toSnapshot() }
        )
        for (f in localFolders) {
            if (!folderByLocalId.containsKey(f.id)) {
                val parentDriveId = f.parentFolderId?.let { folderByLocalId[it]?.id } ?: rootFolderId
                try {
                    val created = apiClient.createFolder(token, f.name, parentDriveId, f.id, f.colorHex, f.iconName)
                    folderByLocalId[f.id] = created
                } catch (e: DriveApiException) {
                    if (e.code == 401) throw e
                } catch (_: Exception) {
                }
            }
        }

        data class PdfTarget(
            val notebook: NotebookEntity,
            val pages: List<PageEntity>,
            val existingPdf: RemoteDriveItem?,
            val parentDriveId: String,
            val expectedName: String
        )

        val targets = mutableListOf<PdfTarget>()
        val skippedLargeNames = mutableListOf<String>()
        val activeNotebooks = repository.getAllNotebooksIncludingDeleted().filter { !it.isDeleted && !it.isDatabaseNotebook }
        for (nb in activeNotebooks) {
            val pages = repository.getPages(nb.id)
            if (pages.isEmpty()) continue
            val matchingPdfs = visibleItems
                .filter { !it.trashed && it.itemKind == DriveSyncPlanner.KIND_PDF_BACKUP && it.noteItId == nb.id }
                .sortedByDescending { it.modifiedTimeMs }
            val existingPdf = matchingPdfs.firstOrNull()
            // Auto-clean duplicate visible PDF backups left over from earlier versions
            matchingPdfs.drop(1).forEach { dup ->
                try {
                    apiClient.trashFile(token, dup.id)
                } catch (e: DriveApiException) {
                    if (e.code == 401) throw e
                } catch (_: Exception) {
                }
            }

            val parentDriveId = nb.folderId?.let { folderByLocalId[it]?.id } ?: rootFolderId
            if (existingPdf != null && existingPdf.parentId != null && existingPdf.parentId != parentDriveId) {
                try {
                    apiClient.updateFileMetadata(
                        token = token,
                        fileId = existingPdf.id,
                        addParentId = parentDriveId,
                        removeParentId = existingPdf.parentId
                    )
                } catch (e: DriveApiException) {
                    if (e.code == 401) throw e
                } catch (_: Exception) {
                }
            }

            val expectedName = "${sanitizeFileName(nb.title)}.pdf"
            val shouldUpload = DriveSyncPlanner.shouldUploadVisiblePdf(
                notebookUpdatedAt = nb.updatedAt,
                notebookLastSyncedAt = nb.lastSyncedAt,
                expectedPdfName = expectedName,
                existingPdf = existingPdf,
                uploadedInThisSync = nb.id in uploadedNotebookIds,
                pendingPdfRetry = nb.id in pendingPdfNotebookIds,
                manual = manual
            )
            if (!shouldUpload) continue

            // Skip automatic background flattened-PDF export for very large imported PDFs;
            // on manual Sync Now we allow streaming export + resumable upload so the user sees changes.
            if (!manual && nb.pdfFileName != null && pages.size > MAX_AUTO_PDF_EXPORT_PAGES) {
                pendingPdfNotebookIds.add(nb.id)
                skippedLargeNames.add(nb.title)
                continue
            }

            targets.add(PdfTarget(nb, pages, existingPdf, parentDriveId, expectedName))
        }

        var uploadedCount = 0
        val failedNames = mutableListOf<String>()
        for ((idx, target) in targets.withIndex()) {
            val nb = target.notebook
            _uiState.value = _uiState.value.copy(
                progressMessage = "Updating PDF (${idx + 1}/${targets.size}): ${nb.title}…"
            )
            val tmpPdf = pdfExportManager.exportToTempFile(nb, target.pages)
            if (tmpPdf == null) {
                pendingPdfNotebookIds.add(nb.id)
                failedNames.add(nb.title)
                continue
            }

            try {
                val uploaded = apiClient.uploadFileResumable(
                    token = token,
                    existingFileId = target.existingPdf?.id,
                    name = target.expectedName,
                    parentId = target.parentDriveId,
                    mimeType = DriveSyncPlanner.MIME_PDF,
                    file = tmpPdf,
                    appProperties = mapOf("noteit_id" to nb.id, "noteit_kind" to DriveSyncPlanner.KIND_PDF_BACKUP)
                )
                repository.updateNotebookDrivePdfFileId(nb.id, uploaded.id)
                pendingPdfNotebookIds.remove(nb.id)
                uploadedCount++
            } catch (e: DriveApiException) {
                if (e.code == 401) throw e
                pendingPdfNotebookIds.add(nb.id)
                failedNames.add(nb.title)
            } catch (_: Exception) {
                pendingPdfNotebookIds.add(nb.id)
                failedNames.add(nb.title)
            } finally {
                tmpPdf.delete()
            }
        }

        return PdfSyncResult(
            uploadedCount = uploadedCount,
            failedNames = failedNames,
            skippedLargeNames = skippedLargeNames
        )
    }

    private suspend fun syncAccountSyncedBlocks(token: String, appDataItems: List<RemoteDriveItem>) {
        val localRows = repository.getAllSyncedBlockEntities()
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_SYNCED_BLOCKS || it.name == SYNCED_BLOCKS_GZ_FILE)
        }
        val lastSyncedAt = prefsRepo.current().syncedBlocksLastSyncedAtMs
        val localMaxUpdated = localRows.maxOfOrNull { it.updatedAt } ?: 0L
        val localDirty = localMaxUpdated > lastSyncedAt || (localRows.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null && remoteMeta.modifiedTimeMs > lastSyncedAt + 2000L
        if (!localDirty && !remoteChanged) return

        val mergedById = mutableMapOf<String, SyncedBlockRecord>()
        localRows.forEach { row ->
            runCatching {
                val payload = PageContentSerializer.json.decodeFromString<SyncedBlockPayload>(row.payloadJson)
                mergedById[row.syncGroupId] = SyncedBlockRecord(row.syncGroupId, payload, row.updatedAt)
            }
        }
        if (remoteMeta != null && (remoteChanged || localDirty)) {
            runCatching {
                val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id)).toString(Charsets.UTF_8)
                val remotePayload = PageContentSerializer.json.decodeFromString<AccountSyncedBlocksPayload>(raw)
                remotePayload.items.forEach { rec ->
                    val existing = mergedById[rec.syncGroupId]
                    if (existing == null || rec.updatedAt > existing.updatedAt) mergedById[rec.syncGroupId] = rec
                }
            }
        }
        if (mergedById.isEmpty()) return

        repository.upsertSyncedBlockEntities(
            mergedById.values.map { rec ->
                SyncedBlockEntity(rec.syncGroupId, PageContentSerializer.json.encodeToString(rec.payload), rec.updatedAt)
            }
        )
        val now = System.currentTimeMillis()
        if (localDirty) {
            val outPayload = AccountSyncedBlocksPayload(now, mergedById.values.toList())
            val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(outPayload).toByteArray(Charsets.UTF_8))
            val uploaded = runCatching {
                apiClient.uploadAppDataFile(
                    token = token,
                    existingFileId = remoteMeta?.id,
                    name = SYNCED_BLOCKS_GZ_FILE,
                    mimeType = MIME_GZIP,
                    bytes = compressed,
                    appProperties = mapOf("noteit_id" to "account-synced-blocks", "noteit_kind" to DriveSyncPlanner.KIND_SYNCED_BLOCKS)
                )
            }.getOrNull()
            if (uploaded != null) {
                prefsRepo.setSyncedBlocksLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
            }
        } else if (remoteChanged && remoteMeta != null) {
            prefsRepo.setSyncedBlocksLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
        }
    }

    private suspend fun syncAccountPenPresets(token: String, appDataItems: List<RemoteDriveItem>) {
        val localPresets = repository.getAllPenPresets()
        val prefs = prefsRepo.current()
        val localUpdatedAt = prefs.penPresetsUpdatedAtMs
        val lastSyncedAt = prefs.penPresetsLastSyncedAtMs
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_PEN_PRESETS || it.name == PEN_PRESETS_GZ_FILE)
        }
        val localDirty = localUpdatedAt > lastSyncedAt || (localPresets.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null && remoteMeta.modifiedTimeMs > lastSyncedAt + 2000L
        if (!localDirty && !remoteChanged) return

        val now = System.currentTimeMillis()
        if (remoteMeta != null && remoteChanged) {
            val appliedCloud = runCatching {
                val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id)).toString(Charsets.UTF_8)
                val cloud = PageContentSerializer.json.decodeFromString<AccountPresetsPayload>(raw)
                if (cloud.presets.isNotEmpty() &&
                    ((localUpdatedAt == 0L && localPresets.size <= 5) || cloud.updatedAt > localUpdatedAt)
                ) {
                    repository.replacePenPresetsFromCloud(
                        cloud.presets.map { p ->
                            PenPresetEntity(p.id, p.label, p.toolType, p.colorArgb, p.strokeWidth, p.opacity, p.pressureSensitivity, p.smoothing, p.sortOrder)
                        }
                    )
                    prefsRepo.setPenPresetsUpdatedAt(cloud.updatedAt)
                    prefsRepo.setPenPresetsLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (appliedCloud) return
        }
        if (localDirty && localPresets.isNotEmpty()) {
            val uploadTs = maxOf(localUpdatedAt, now)
            val payload = AccountPresetsPayload(
                updatedAt = uploadTs,
                presets = localPresets.map { p ->
                    PenPresetBundle(p.id, p.label, p.toolType, p.colorArgb, p.strokeWidth, p.opacity, p.pressureSensitivity, p.smoothing, p.sortOrder)
                }
            )
            val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8))
            val uploaded = runCatching {
                apiClient.uploadAppDataFile(
                    token = token,
                    existingFileId = remoteMeta?.id,
                    name = PEN_PRESETS_GZ_FILE,
                    mimeType = MIME_GZIP,
                    bytes = compressed,
                    appProperties = mapOf("noteit_id" to "account-pen-presets", "noteit_kind" to DriveSyncPlanner.KIND_PEN_PRESETS)
                )
            }.getOrNull()
            if (uploaded != null) {
                prefsRepo.setPenPresetsUpdatedAt(uploadTs)
                prefsRepo.setPenPresetsLastSyncedAt(maxOf(uploadTs, uploaded.modifiedTimeMs))
            }
        } else if (remoteChanged && remoteMeta != null) {
            prefsRepo.setPenPresetsLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
        }
    }

    private suspend fun syncUserDatabases(token: String, appDataItems: List<RemoteDriveItem>) {
        val localDatabases = plannerRepository.getAllDatabasesIncludingDeleted()
        val remoteDatabases = appDataItems.filter { item ->
            !item.trashed && (
                item.itemKind == DriveSyncPlanner.KIND_USER_DATABASE ||
                    item.name.startsWith(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                )
        }
        val remoteById = remoteDatabases.associateBy { it.id }
        val remoteByLocalId = remoteDatabases.mapNotNull { r -> r.noteItId?.let { it to r } }.toMap()
        val matchedRemoteIds = mutableSetOf<String>()

        for (initialDb in localDatabases) {
            val db = plannerRepository.getDatabaseById(initialDb.id) ?: continue
            val remote = db.driveFileId?.let { remoteById[it] } ?: remoteByLocalId[db.id]
            if (remote != null) matchedRemoteIds.add(remote.id)

            // Purge deleted databases from Drive and local SQLite instead of keeping tombstones forever.
            if (db.isDeleted) {
                if (remote != null) {
                    val deletedRemotely = runCatching {
                        apiClient.deleteFilePermanently(token, remote.id)
                        true
                    }.getOrElse { err ->
                        err.message?.contains("404") == true
                    }
                    if (deletedRemotely) {
                        plannerRepository.hardDeleteDatabaseAndRows(db.id)
                    }
                } else {
                    plannerRepository.hardDeleteDatabaseAndRows(db.id)
                }
                continue
            }

            val localDirty = db.syncStatus == SyncStatus.DIRTY.name ||
                db.syncStatus == SyncStatus.LOCAL_ONLY.name ||
                db.updatedAt > db.lastSyncedAt
            val remoteChanged = remote != null && remote.modifiedTimeMs > db.lastSyncedAt + 2000L

            if (!localDirty && !remoteChanged && remote != null) continue

            val localBundle = plannerRepository.exportDatabaseBundle(db.id) ?: continue
            val finalBundle = if (remote != null && remoteChanged) {
                val remoteBundle = runCatching {
                    val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remote.id)).toString(Charsets.UTF_8)
                    PlannerSerializer.json.decodeFromString<UserDatabaseExportBundle>(raw)
                }.getOrNull()
                if (remoteBundle != null) {
                    val merged = PlannerEngine.mergeDatabaseBundles(localBundle, remoteBundle)
                    UserDatabaseExportBundle(
                        id = merged.id,
                        name = merged.name,
                        icon = merged.icon,
                        colorHex = merged.colorHex,
                        folderId = merged.folderId,
                        schema = merged.schema,
                        views = merged.views,
                        showInCalendar = merged.showInCalendar,
                        isDeleted = merged.isDeleted,
                        createdAt = merged.createdAt,
                        updatedAt = merged.updatedAt,
                        rows = merged.rows
                    )
                } else localBundle
            } else localBundle

            val now = System.currentTimeMillis()
            val shouldUpload = localDirty || remote == null
            var remoteId = remote?.id
            var syncedTs = maxOf(now, remote?.modifiedTimeMs ?: 0L)
            if (shouldUpload) {
                val compressed = GzipCodec.compress(
                    PlannerSerializer.json.encodeToString(finalBundle).toByteArray(Charsets.UTF_8)
                )
                val uploaded = apiClient.uploadAppDataFile(
                    token = token,
                    existingFileId = remote?.id,
                    name = "${DriveSyncPlanner.DATABASE_GZ_PREFIX}${db.id}${DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX}",
                    mimeType = MIME_GZIP,
                    bytes = compressed,
                    appProperties = mapOf(
                        "noteit_id" to db.id,
                        "noteit_kind" to DriveSyncPlanner.KIND_USER_DATABASE
                    )
                )
                remoteId = uploaded.id
                syncedTs = maxOf(now, uploaded.modifiedTimeMs)
            }

            val latestDb = plannerRepository.getDatabaseById(db.id)
            if (latestDb == null || latestDb.isDeleted) continue
            plannerRepository.applyMergedDatabase(
                merged = PlannerEngine.mergeDatabaseBundles(null, finalBundle),
                driveFileId = remoteId,
                syncedAt = syncedTs
            )
        }

        // Pull brand-new databases from Drive
        for (remote in remoteDatabases) {
            if (remote.id in matchedRemoteIds) continue
            runCatching {
                val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remote.id)).toString(Charsets.UTF_8)
                val bundle = PlannerSerializer.json.decodeFromString<UserDatabaseExportBundle>(raw)
                val merged = PlannerEngine.mergeDatabaseBundles(null, bundle)
                val syncedTs = maxOf(System.currentTimeMillis(), remote.modifiedTimeMs)
                plannerRepository.applyMergedDatabase(merged, remote.id, syncedTs)
            }
        }
    }

    private suspend fun syncCalendarEvents(token: String, appDataItems: List<RemoteDriveItem>) {
        val localRecords = plannerRepository.getAllCalendarEventsIncludingDeleted().map {
            with(plannerRepository) { it.toSyncRecord() }
        }
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (
                it.itemKind == DriveSyncPlanner.KIND_CALENDAR_EVENTS ||
                    it.name == DriveSyncPlanner.CALENDAR_EVENTS_GZ_FILE
                )
        }
        val lastSyncedAt = prefsRepo.current().calendarEventsLastSyncedAtMs
        val localMaxUpdated = localRecords.maxOfOrNull { it.updatedAt } ?: 0L
        val localDirty = localMaxUpdated > lastSyncedAt || (localRecords.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null && remoteMeta.modifiedTimeMs > lastSyncedAt + 2000L

        // Skip completely when neither local nor remote calendar events changed.
        if (!localDirty && !remoteChanged) return

        val remoteRecords = if (remoteMeta != null && (remoteChanged || localDirty)) {
            runCatching {
                val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id)).toString(Charsets.UTF_8)
                PlannerSerializer.json.decodeFromString<CalendarEventsPayload>(raw).events
            }.getOrDefault(emptyList())
        } else emptyList()

        val merged = PlannerEngine.mergeCalendarEvents(localRecords, remoteRecords)
        val now = System.currentTimeMillis()
        if (merged.isNotEmpty() && (remoteChanged || localDirty)) {
            plannerRepository.upsertSyncedCalendarEvents(merged)
        }

        if (localDirty && merged.isNotEmpty()) {
            val payload = CalendarEventsPayload(updatedAt = now, events = merged)
            val compressed = GzipCodec.compress(
                PlannerSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8)
            )
            val uploaded = runCatching {
                apiClient.uploadAppDataFile(
                    token = token,
                    existingFileId = remoteMeta?.id,
                    name = DriveSyncPlanner.CALENDAR_EVENTS_GZ_FILE,
                    mimeType = MIME_GZIP,
                    bytes = compressed,
                    appProperties = mapOf(
                        "noteit_id" to "account-calendar-events",
                        "noteit_kind" to DriveSyncPlanner.KIND_CALENDAR_EVENTS
                    )
                )
            }.getOrNull()
            if (uploaded != null) {
                prefsRepo.setCalendarEventsLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
            }
        } else if (remoteChanged && remoteMeta != null) {
            prefsRepo.setCalendarEventsLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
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

package com.noteit.app.sync

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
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
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PenPresetBundle
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.SyncedBlockRecord
import com.noteit.app.model.UserDatabaseExportBundle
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
import kotlinx.serialization.encodeToString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
 * - Imports legacy visible notebooks without deleting unverified originals.
 * - Visible Drive files are scanned for legacy migration and purge cleanup only.
 */
class DriveSyncManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val plannerRepository: PlannerRepository,
    private val prefsRepo: UserPreferencesRepository,
    private val authManager: GoogleDriveAuthManager,
    private val apiClient: GoogleDriveApiClient,
    private val pdfPageCache: PdfPageCache,
    private val documentStore: com.noteit.app.documents.DocumentStore,
    private val syncMeta: SyncMetadataStore,
    private val documentFolderStore: com.noteit.app.documents.DocumentFolderStore? = null
) {
    private val syncMutex = Mutex()
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var debouncedSyncJob: Job? = null
    private var activeSyncJob: Job? = null
    private var activeManualSyncJob: Deferred<Boolean>? = null
    private val manualSyncQueued = AtomicBoolean(false)
    private val backgroundSyncQueued = AtomicBoolean(false)
    @Volatile private var editorActive = false
    @Volatile private var pendingManual = false
    @Volatile private var lastForegroundCheck = -30_000L
    @Volatile private var sessionGeneration = 0L
    private var passGeneration = 0L

    private fun canApply() = !editorActive && passGeneration == sessionGeneration
    private fun checkpoint() = check(canApply()) { "Sync paused while writing." }

    fun requestForegroundSync() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastForegroundCheck < 30_000L) return
        lastForegroundCheck = now
        requestHistorySync()
    }

    fun markFoldersDirty() {
        syncMeta.markFoldersDirty()
    }

    fun requestHistorySync() {
        if (editorActive) pendingSyncAfterEdit = true
        else scheduleDeferredSync(500L)
    }

    fun disconnect() {
        sessionGeneration++
        pendingManual = false
        debouncedSyncJob?.cancel()
        activeSyncJob?.cancel()
        activeManualSyncJob?.cancel()
        schedulePeriodicSync(false)
    }

    @Volatile private var plannerActive = false
    @Volatile private var pendingSyncAfterEdit = false

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    companion object {
        private const val PERIODIC_WORK_NAME = "noteit_periodic_drive_sync"
        private const val MIME_GZIP = "application/gzip"
        private const val FOLDERS_INDEX_FILE = DriveSyncPlanner.FOLDERS_INDEX_GZ_FILE
        private const val KIND_FOLDERS_INDEX = DriveSyncPlanner.KIND_FOLDERS_INDEX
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
                    local != null && local.isDeleted -> {
                        val base = existing ?: local.let { f ->
                            FolderSyncRecord(
                                id = f.id,
                                name = f.name,
                                parentFolderId = f.parentFolderId,
                                colorHex = f.colorHex,
                                iconName = f.iconName,
                                isDeleted = true,
                                createdAt = f.createdAt,
                                updatedAt = f.updatedAt
                            )
                        }
                        merged[rec.id] = base.copy(
                            isDeleted = true,
                            updatedAt = maxOf(base.updatedAt, rec.updatedAt)
                        )
                    }
                    rec.isDeleted -> {
                        merged[rec.id] = rec.copy(
                            isDeleted = true,
                            updatedAt = maxOf(existing?.updatedAt ?: 0L, rec.updatedAt)
                        )
                    }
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
            sessionGeneration++
            if (debouncedSyncJob?.isActive == true || _uiState.value.isSyncing) pendingSyncAfterEdit = true
            debouncedSyncJob?.cancel()
        }
    }

    fun setPlannerActive(active: Boolean) {
        // Databases and Calendar sync normally while open; only Notebooks, PDFs, and Documents pause sync.
        plannerActive = false
    }

    fun markEditedInEditor() {
        pendingSyncAfterEdit = true
    }

    fun markPlannerDataChanged() {
        if (editorActive) {
            pendingSyncAfterEdit = true
            return
        }
        requestDebouncedSync()
    }

    fun requestSyncAfterEditorExit() {
        editorActive = false
        if (pendingManual) {
            pendingManual = false
            startManualSync()
        }
        if (pendingSyncAfterEdit) {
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

    fun requestSyncOnAppBackground() {
        val hasPendingWork = pendingSyncAfterEdit ||
            debouncedSyncJob?.isActive == true ||
            activeSyncJob?.isActive == true ||
            syncMeta.isFoldersDirty() ||
            syncMeta.isCalendarDirty() ||
            syncMeta.isSyncedBlocksDirty() ||
            syncMeta.getPurgedDatabaseIds().isNotEmpty()
        plannerActive = false
        requestSyncAfterEditorExit()
        if (hasPendingWork) {
            enqueueImmediateSync()
        }
    }

    fun requestDebouncedSync() {
        if (editorActive) {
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
                if (editorActive) pendingSyncAfterEdit = true
                else launchBackgroundSync()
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
                if (!syncNow() && !editorActive && !_uiState.value.needsSignIn) enqueueImmediateSync()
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
    fun startManualSync(): Deferred<Boolean> {
        debouncedSyncJob?.cancel()
        if (syncMutex.isLocked && !manualSyncQueued.compareAndSet(false, true)) {
            return activeManualSyncJob ?: syncScope.async { true }
        }
        val job = syncScope.async {
            runSyncInternal(manual = true)
        }
        activeManualSyncJob = job
        return job
    }

    fun schedulePeriodicSync(enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork("noteit_retry_sync")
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
        val builder = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(constraints)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
            "noteit_retry_sync", androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build()
        )
    }

    suspend fun syncNow(manual: Boolean = false): Boolean {
        return if (manual) {
            startManualSync().await()
        } else {
            withContext(Dispatchers.IO) {
                runSyncInternal(manual = false)
            }
        }
    }

    private suspend fun runSyncInternal(manual: Boolean): Boolean {
        if (!manual && syncMutex.isLocked) return false
        return syncMutex.withLock {
            if (manual) {
                manualSyncQueued.set(false)
            }
            val prefs = prefsRepo.current()
            if (!manual && !prefs.autoSyncEnabled) return@withLock true
            passGeneration = sessionGeneration
            if (editorActive) {
                pendingSyncAfterEdit = true
                if (manual) {
                    pendingManual = true
                    _uiState.value = SyncUiState(progressMessage = "Sync queued until you leave the editor")
                }
                return@withLock false
            }
            val account = authManager.getLastSignedInAccount()
            if (account == null || prefs.googleAccountEmail.isNullOrBlank()) {
                _uiState.value = SyncUiState(
                    isSyncing = false,
                    progressMessage = "Sign in to Google Drive to sync",
                    needsSignIn = true
                )
                return@withLock false
            }

            if (!account.email.equals(prefs.googleAccountEmail, ignoreCase = true) ||
                !prefsRepo.bindSyncAccount(prefs.googleAccountEmail)) {
                _uiState.value = SyncUiState(lastError = "Reconnect the original Google account for this library.", needsSignIn = true)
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
                val initialToken = authManager.getAccessToken(prefs.googleAccountEmail)
                token = initialToken
                if (initialToken.isNullOrBlank()) {
                    _uiState.value = SyncUiState(
                        isSyncing = false,
                        lastError = "Unable to obtain Google Drive access token. Please reconnect in Settings.",
                        needsSignIn = true
                    )
                    finishedCleanly = true
                    return@withLock false
                }

                var currentToken: String = initialToken
                var ok = false
                var attempts = 0
                while (true) {
                    try {
                        ok = executeSyncPass(currentToken)
                        break
                    } catch (e: DriveApiException) {
                        if (e.code == 401 && attempts < 3) {
                            attempts++
                            authManager.invalidateToken(currentToken)
                            val refreshed = authManager.getAccessToken(prefs.googleAccountEmail)
                            if (refreshed.isNullOrBlank()) {
                                throw e
                            }
                            currentToken = refreshed
                            token = refreshed
                            _uiState.value = _uiState.value.copy(progressMessage = "Refreshing Google Drive session…")
                        } else {
                            throw e
                        }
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
                if (!canApply()) {
                    pendingSyncAfterEdit = true
                    if (manual) pendingManual = true
                    _uiState.value = SyncUiState(progressMessage = "Sync paused — will resume")
                    finishedCleanly = true
                    return@withLock false
                }
                val msg = "Sync failed: ${e.localizedMessage ?: "Check network connection"}"
                prefsRepo.setLastSync(System.currentTimeMillis(), msg)
                _uiState.value = SyncUiState(isSyncing = false, lastError = msg)
                finishedCleanly = true
                false
            } catch (_: OutOfMemoryError) {
                pdfPageCache.clear()
                val msg = "Sync stopped: low memory on device"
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

    private suspend fun executeSyncPass(token: String): Boolean {
        // 1. Scan hidden compressed appDataFolder
        runCatching {
            val syncTmpDir = java.io.File(context.cacheDir, "sync_tmp")
            if (syncTmpDir.isDirectory) {
                syncTmpDir.listFiles()?.forEach { file ->
                    if (file.isFile) runCatching { file.delete() }
                }
            }
        }
        _uiState.value = _uiState.value.copy(progressMessage = "Scanning hidden cloud storage…")
        repository.awaitPendingSaves()
        val appDataItems = apiClient.listAppDataFiles(token)
        val notebooks = NotebookSync(context, repository, apiClient, pdfPageCache, token, ::canApply)
        notebooks.reconcileHistory(appDataItems)

        // Migrate older visible files once. Never export flattened PDFs during sync.
        if (!prefsRepo.current().legacyDriveMigrationDone) {
            val visibleItems = try {
                val root = apiClient.findOrCreateRootFolder(token, "NoteIt")
                prefsRepo.setDriveRootFolderId(root.id)
                apiClient.listChildrenRecursive(token, root.id)
            } catch (e: DriveApiException) {
                if (e.code == 401) throw e
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null // Retry migration on the next pass without blocking editable data.
            }
            if (visibleItems != null) {
                notebooks.cleanVisibleBackups(visibleItems)
                notebooks.importLegacy(visibleItems)
                prefsRepo.setLegacyDriveMigrationDone(true)
            }
        } else if (notebooks.hasPurges) {
            notebooks.cleanVisibleBackups(apiClient.listPdfBackups(token))
        }

        checkpoint()
        var syncedCount = syncFoldersIndex(token, appDataItems)
        syncedCount += notebooks.reconcileContent { msg ->
            _uiState.value = _uiState.value.copy(progressMessage = msg)
        }
        checkpoint()

        // 5. Sync account-level Live Synced Blocks, Pen Presets, Custom Databases & Calendar Events (compressed in appDataFolder)
        syncAccountSyncedBlocks(token, appDataItems)
        syncAccountPenPresets(token, appDataItems)
        checkpoint()
        syncUserDatabases(token, appDataItems)
        syncCalendarEvents(token, appDataItems)
        checkpoint()
        syncedCount += com.noteit.app.documents.DocumentSync(documentStore, apiClient, documentFolderStore).sync(token, appDataItems, ::canApply)
        checkpoint()
        if (canApply()) {
            runCatching { repository.cleanupOrphanedPageFiles() }
        }

        val now = System.currentTimeMillis()
        var summary = if (syncedCount == 0) "Up to date" else "Synced $syncedCount item(s)"

        if (notebooks.recovered > 0) summary += " • Offline edits saved in Trash. Restore to keep separately."
        if (notebooks.conflicts > 0) summary += " • ${notebooks.conflicts} conflicting versions preserved"
        if (notebooks.missing.isNotEmpty() || notebooks.failed.isNotEmpty()) {
            val parts = mutableListOf<String>()
            if (notebooks.missing.isNotEmpty()) {
                parts.add("Drive copy missing or ambiguous. Local changes kept for: " + notebooks.missing.take(3).joinToString())
            }
            if (notebooks.failed.isNotEmpty()) {
                parts.add("Some notebooks could not sync and will retry: " + notebooks.failed.take(3).joinToString())
            }
            val error = parts.joinToString(" • ")
            prefsRepo.setLastSync(now, error)
            _uiState.value = SyncUiState(lastError = error, progressMessage = summary)
            return false
        }
        prefsRepo.setLastSync(now, summary)
        _uiState.value = SyncUiState(
            isSyncing = false,
            progressMessage = summary,
            lastSyncedCount = syncedCount
        )
        return true
    }

    private suspend fun syncFoldersIndex(token: String, appDataItems: List<RemoteDriveItem>): Int {
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (it.itemKind == KIND_FOLDERS_INDEX || it.name == FOLDERS_INDEX_FILE)
        }
        val remoteRev = remoteMeta?.revision
        val lastRev = syncMeta.getFoldersRevision()
        val initialLocalFolders = repository.getAllFoldersIncludingDeleted()
        val hasDirtyLocalFolder = initialLocalFolders.any { it.syncStatus != SyncStatus.SYNCED.name || it.isDeleted }
        val localDirty = syncMeta.isFoldersDirty() || hasDirtyLocalFolder || (initialLocalFolders.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null &&
            SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = true)

        if (!localDirty && !remoteChanged) {
            if (remoteMeta != null && lastRev == null) {
                syncMeta.setFoldersRevision(remoteRev)
            }
            return 0
        }

        val remote = remoteMeta?.let {
            val bytes = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, it.id))
            PageContentSerializer.json.decodeFromString<FoldersIndexPayload>(bytes.toString(Charsets.UTF_8))
        }

        // Re-read fresh local folders AFTER the network download so concurrent local deletions are never overwritten.
        val freshLocalFolders = repository.getAllFoldersIncludingDeleted()
        val merged = mergeFolderSyncRecords(freshLocalFolders, remote?.folders.orEmpty())
        if (merged.isEmpty()) {
            if (remoteMeta != null) syncMeta.setFoldersRevision(remoteRev)
            return 0
        }

        val now = System.currentTimeMillis()
        // Apply non-deleted folders parent-first, skipping any folder deleted mid-loop.
        val sortedRecords = merged.values.sortedWith(compareBy({ if (it.parentFolderId == null) 0 else 1 }, { it.name.lowercase() }))
        sortedRecords.forEach { rec ->
            checkpoint()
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
                        updatedAt = maxOf(currentLocal.updatedAt, rec.updatedAt)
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

        val orders = prefsRepo.library.mergeOrders(remote?.orders.orEmpty())
        val mergedList = merged.values.toList()
        val needsUpload = localDirty ||
            remoteMeta == null ||
            mergedList != remote?.folders.orEmpty() ||
            orders != remote?.orders.orEmpty()

        if (needsUpload) {
            val payload = FoldersIndexPayload(updatedAt = now, folders = mergedList, orders = orders)
            val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8))
            val uploaded = apiClient.uploadAppDataFile(
                token = token,
                existingFileId = remoteMeta?.id,
                name = FOLDERS_INDEX_FILE,
                mimeType = MIME_GZIP,
                bytes = compressed,
                appProperties = mapOf("noteit_id" to "account-folders-index", "noteit_kind" to KIND_FOLDERS_INDEX)
            )
            syncMeta.clearFoldersDirty()
            syncMeta.setFoldersRevision(uploaded.revision)
            // Only purge local deletion tombstones AFTER the updated folders index is safely persisted in Drive.
            merged.values.forEach { rec ->
                if (rec.isDeleted) {
                    repository.hardDeleteFolder(rec.id)
                }
            }
        } else if (remoteMeta != null) {
            syncMeta.setFoldersRevision(remoteRev)
            merged.values.forEach { rec ->
                if (rec.isDeleted) {
                    repository.hardDeleteFolder(rec.id)
                }
            }
        }
        return if (remoteMeta == null) 1 else 0
    }

    private suspend fun syncAccountSyncedBlocks(token: String, appDataItems: List<RemoteDriveItem>) {
        val localRows = repository.getAllSyncedBlockEntities()
        val remoteMeta = appDataItems.firstOrNull {
            !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_SYNCED_BLOCKS || it.name == SYNCED_BLOCKS_GZ_FILE)
        }
        val lastSyncedAt = prefsRepo.current().syncedBlocksLastSyncedAtMs
        val localMaxUpdated = localRows.maxOfOrNull { it.updatedAt } ?: 0L
        val remoteRev = remoteMeta?.revision
        val lastRev = syncMeta.getSyncedBlocksRevision()
        val localDirty = syncMeta.isSyncedBlocksDirty() || localMaxUpdated > lastSyncedAt || (localRows.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null &&
            SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = remoteMeta.modifiedTimeMs > lastSyncedAt)
        if (!localDirty && !remoteChanged) {
            if (remoteMeta != null && lastRev == null) {
                syncMeta.setSyncedBlocksRevision(remoteRev)
            }
            return
        }

        val mergedById = mutableMapOf<String, SyncedBlockRecord>()
        localRows.forEach { row ->
            val payload = PageContentSerializer.json.decodeFromString<SyncedBlockPayload>(row.payloadJson)
            mergedById[row.syncGroupId] = SyncedBlockRecord(row.syncGroupId, payload, row.updatedAt)
        }
        val remoteItems = if (remoteMeta != null) {
            val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id)).toString(Charsets.UTF_8)
            val remotePayload = PageContentSerializer.json.decodeFromString<AccountSyncedBlocksPayload>(raw)
            remotePayload.items.forEach { rec ->
                val existing = mergedById[rec.syncGroupId]
                if (existing == null || rec.updatedAt > existing.updatedAt) mergedById[rec.syncGroupId] = rec
            }
            remotePayload.items
        } else {
            emptyList()
        }
        if (mergedById.isEmpty()) {
            if (remoteMeta != null) syncMeta.setSyncedBlocksRevision(remoteRev)
            return
        }

        val mergedList = mergedById.values.toList()
        repository.upsertSyncedBlockEntities(
            mergedList.map { rec ->
                SyncedBlockEntity(rec.syncGroupId, PageContentSerializer.json.encodeToString(rec.payload), rec.updatedAt)
            }
        )
        val now = System.currentTimeMillis()
        val shouldUpload = localDirty || remoteMeta == null || mergedList != remoteItems
        if (shouldUpload) {
            val outPayload = AccountSyncedBlocksPayload(now, mergedList)
            val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(outPayload).toByteArray(Charsets.UTF_8))
            val uploaded = apiClient.uploadAppDataFile(
                token = token,
                existingFileId = remoteMeta?.id,
                name = SYNCED_BLOCKS_GZ_FILE,
                mimeType = MIME_GZIP,
                bytes = compressed,
                appProperties = mapOf("noteit_id" to "account-synced-blocks", "noteit_kind" to DriveSyncPlanner.KIND_SYNCED_BLOCKS)
            )
            syncMeta.clearSyncedBlocksDirty()
            syncMeta.setSyncedBlocksRevision(uploaded.revision)
            prefsRepo.setSyncedBlocksLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
        } else if (remoteMeta != null) {
            syncMeta.setSyncedBlocksRevision(remoteRev)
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
        val localById = localDatabases.associateBy { it.id }
        val remoteDatabases = appDataItems.filter { item ->
            !item.trashed && (
                item.itemKind == DriveSyncPlanner.KIND_USER_DATABASE ||
                    item.name.startsWith(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                )
        }
        val remotePurged = appDataItems.mapNotNull { DriveSyncPlanner.parseDatabasePurgeId(it) }.toSet()
        val localDeletedIds = localDatabases.filter { it.isDeleted }.mapTo(mutableSetOf()) { it.id }
        val localPurged = syncMeta.getPurgedDatabaseIds() + localDeletedIds

        // 1. Publish missing database purge tombstones before removing remote/local data.
        for (id in localPurged - remotePurged) {
            apiClient.uploadAppDataFile(
                token = token,
                existingFileId = null,
                name = DriveSyncPlanner.databasePurgeFileName(id),
                mimeType = "application/json",
                bytes = "{}".toByteArray(Charsets.UTF_8),
                appProperties = mapOf(
                    "noteit_id" to id,
                    "noteit_kind" to DriveSyncPlanner.KIND_DATABASE_PURGE
                )
            )
            syncMeta.markDatabasePurged(id)
        }

        val allPurged = localPurged + remotePurged
        for (id in allPurged) {
            syncMeta.markDatabasePurged(id)
            val expectedName = "${DriveSyncPlanner.DATABASE_GZ_PREFIX}$id${DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX}"
            remoteDatabases
                .filter { it.noteItId == id || it.name == expectedName }
                .forEach { apiClient.deleteFilePermanently(token, it.id) }
            if (id in localById) {
                plannerRepository.hardDeleteDatabaseAndRows(id)
                syncMeta.clearDatabaseRevision(id)
                syncMeta.clearDatabaseMetaUpdatedAt(id)
            }
        }

        val remoteById = remoteDatabases.associateBy { it.id }
        val remoteByLocalId = remoteDatabases.mapNotNull { r -> r.noteItId?.let { it to r } }.toMap()
        val matchedRemoteIds = mutableSetOf<String>()

        // 2. Reconcile active local databases.
        for (initialDb in localDatabases) {
            if (initialDb.id in allPurged) continue
            val db = plannerRepository.getDatabaseById(initialDb.id) ?: continue
            if (db.isDeleted) continue
            val remote = db.driveFileId?.let { remoteById[it] } ?: remoteByLocalId[db.id]
            if (remote != null) matchedRemoteIds.add(remote.id)

            val remoteRev = remote?.revision
            val lastRev = syncMeta.getDatabaseRevision(db.id)
            val localDirty = db.syncStatus == SyncStatus.DIRTY.name ||
                db.syncStatus == SyncStatus.LOCAL_ONLY.name ||
                db.updatedAt > db.lastSyncedAt
            val remoteChanged = remote != null && SyncMetadataStore.hasRemoteRevisionChanged(
                lastRev,
                remoteRev!!,
                fallbackChanged = db.driveFileId != remote.id || remote.modifiedTimeMs > db.lastSyncedAt
            )

            if (!localDirty && !remoteChanged && remote != null) {
                if (lastRev == null) syncMeta.setDatabaseRevision(db.id, remoteRev)
                continue
            }

            val remoteBundle = if (remote != null && (remoteChanged || localDirty)) {
                val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remote.id)).toString(Charsets.UTF_8)
                PlannerSerializer.json.decodeFromString<UserDatabaseExportBundle>(raw)
            } else {
                null
            }
            val localBundle = plannerRepository.exportDatabaseBundle(db.id) ?: continue
            if (localBundle.isDeleted) continue
            val finalBundle = if (remoteBundle != null) {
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
                    rows = merged.rows,
                    metaUpdatedAt = merged.metaUpdatedAt
                )
            } else {
                localBundle
            }

            val now = System.currentTimeMillis()
            val effectiveLocalDirty = localDirty || localBundle.updatedAt > db.updatedAt
            val shouldUpload = effectiveLocalDirty || remote == null || (remoteBundle != null && finalBundle != remoteBundle)
            var remoteId = remote?.id
            var syncedRev = remoteRev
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
                syncedRev = uploaded.revision
                syncedTs = maxOf(now, uploaded.modifiedTimeMs)
            }

            val latestDb = plannerRepository.getDatabaseById(db.id)
            if (latestDb == null || latestDb.isDeleted) continue
            if (syncedRev != null) {
                syncMeta.setDatabaseRevision(db.id, syncedRev)
            }
            plannerRepository.applyMergedDatabase(
                merged = PlannerEngine.mergeDatabaseBundles(null, finalBundle),
                driveFileId = remoteId,
                syncedAt = syncedTs
            )
        }

        // 3. Pull brand-new databases from Drive (skipping purged IDs).
        for (remote in remoteDatabases) {
            if (remote.id in matchedRemoteIds) continue
            val inferredId = remote.noteItId ?: remote.name
                .removePrefix(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
            if (inferredId in allPurged) continue
            val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remote.id)).toString(Charsets.UTF_8)
            val bundle = PlannerSerializer.json.decodeFromString<UserDatabaseExportBundle>(raw)
            if (bundle.id in allPurged) continue
            val merged = PlannerEngine.mergeDatabaseBundles(null, bundle)
            val syncedTs = maxOf(System.currentTimeMillis(), remote.modifiedTimeMs)
            plannerRepository.applyMergedDatabase(merged, remote.id, syncedTs)
            syncMeta.setDatabaseRevision(bundle.id, remote.revision)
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
        val remoteRev = remoteMeta?.revision
        val lastRev = syncMeta.getCalendarRevision()
        val localDirty = syncMeta.isCalendarDirty() || localMaxUpdated > lastSyncedAt || (localRecords.isNotEmpty() && remoteMeta == null)
        val remoteChanged = remoteMeta != null &&
            SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = remoteMeta.modifiedTimeMs > lastSyncedAt)

        // Skip completely when neither local nor remote calendar events changed.
        if (!localDirty && !remoteChanged) {
            if (remoteMeta != null && lastRev == null) {
                syncMeta.setCalendarRevision(remoteRev)
            }
            return
        }

        val remoteRecords = if (remoteMeta != null) {
            val raw = GzipCodec.decompressIfGzipped(apiClient.downloadFileBytes(token, remoteMeta.id)).toString(Charsets.UTF_8)
            PlannerSerializer.json.decodeFromString<CalendarEventsPayload>(raw).events
        } else {
            emptyList()
        }

        val snapshotGen = syncMeta.getCalendarDirtyGeneration()
        val freshLocalRecords = plannerRepository.getAllCalendarEventsIncludingDeleted().map {
            with(plannerRepository) { it.toSyncRecord() }
        }
        val effectiveLocalDirty = localDirty || syncMeta.isCalendarDirty() || freshLocalRecords != localRecords
        val merged = PlannerEngine.mergeCalendarEvents(freshLocalRecords, remoteRecords)
        val now = System.currentTimeMillis()
        val hasNewerLocalEvents = if (merged.isNotEmpty()) {
            plannerRepository.upsertSyncedCalendarEvents(merged)
        } else {
            false
        }

        val shouldUpload = merged.isNotEmpty() && (effectiveLocalDirty || remoteMeta == null || merged != remoteRecords)
        if (shouldUpload) {
            val payload = CalendarEventsPayload(updatedAt = now, events = merged)
            val compressed = GzipCodec.compress(
                PlannerSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8)
            )
            val uploaded = apiClient.uploadAppDataFile(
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
            syncMeta.setCalendarRevision(uploaded.revision)
            if (hasNewerLocalEvents) {
                syncMeta.markCalendarDirty()
            } else {
                syncMeta.clearCalendarDirtyIfUnchanged(snapshotGen)
            }
            prefsRepo.setCalendarEventsLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
        } else if (remoteMeta != null) {
            syncMeta.setCalendarRevision(remoteRev)
            if (hasNewerLocalEvents) {
                syncMeta.markCalendarDirty()
            } else {
                syncMeta.clearCalendarDirtyIfUnchanged(snapshotGen)
            }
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

    private fun parseSyncStatus(raw: String): SyncStatus {
        return runCatching { SyncStatus.valueOf(raw) }.getOrDefault(SyncStatus.LOCAL_ONLY)
    }
}

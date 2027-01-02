package com.noteit.app.sync

import android.content.Context
import android.content.Intent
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
import com.noteit.app.model.FolderTreeSanitizer
import com.noteit.app.model.FoldersIndexPayload
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PenPresetBundle
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.SyncedBlockRecord
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.model.mergeFolderOrders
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
    val lastSyncedCount: Int = 0,
    val recoveryIntent: Intent? = null
)

/**
 * Clean, space-efficient Google Drive sync engine:
 * - ALL editable data (folders index, notebooks, strokes, Notion blocks, source PDFs, synced blocks, pen presets)
 *   is GZIP-compressed (~85-90% smaller) and stored privately in Drive's hidden `appDataFolder` — zero clutter!
 * - Imports legacy visible notebooks without deleting unverified originals.
 * - Visible Drive files are scanned for legacy migration and purge cleanup only.
 */
internal class EditorSyncGate {
    private val lock = Any()
    private val activeHolders = LinkedHashSet<String>()
    private var appInBackground = false

    val isActive: Boolean
        get() = synchronized(lock) { !appInBackground && activeHolders.isNotEmpty() }

    fun acquire(holderId: String): Boolean = synchronized(lock) {
        val wasActive = !appInBackground && activeHolders.isNotEmpty()
        activeHolders.add(holderId)
        appInBackground = false
        !wasActive
    }

    fun release(holderId: String): Boolean = synchronized(lock) {
        val wasActive = !appInBackground && activeHolders.isNotEmpty()
        activeHolders.remove(holderId)
        val nowActive = !appInBackground && activeHolders.isNotEmpty()
        wasActive && !nowActive
    }

    fun onAppBackground(): Boolean = synchronized(lock) {
        val wasActive = !appInBackground && activeHolders.isNotEmpty()
        appInBackground = true
        wasActive
    }

    fun onAppForeground(): Boolean = synchronized(lock) {
        val wasActive = !appInBackground && activeHolders.isNotEmpty()
        appInBackground = false
        val nowActive = activeHolders.isNotEmpty()
        !wasActive && nowActive
    }
}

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
    @Volatile private var debouncedSyncJob: Job? = null
    @Volatile private var activeSyncJob: Job? = null
    @Volatile private var activeManualSyncJob: Deferred<Boolean>? = null
    private val manualSyncQueued = AtomicBoolean(false)
    private val backgroundSyncQueued = AtomicBoolean(false)
    private val editorGate = EditorSyncGate()
    @Volatile private var pendingManual = false
    @Volatile private var lastForegroundCheck = -30_000L
    @Volatile private var sessionGeneration = 0L
    private var passGeneration = 0L

    val isEditorActive: Boolean get() = editorGate.isActive

    private fun canApply() = !editorGate.isActive && passGeneration == sessionGeneration
    private fun checkpoint() = check(canApply()) { "Sync paused while writing." }

    fun onAppForeground() {
        if (editorGate.onAppForeground()) {
            sessionGeneration++
            if (debouncedSyncJob?.isActive == true || _uiState.value.isSyncing) pendingSyncAfterEdit = true
            debouncedSyncJob?.cancel()
        }
    }

    fun requestForegroundSync() {
        onAppForeground()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastForegroundCheck < 30_000L) return
        lastForegroundCheck = now
        requestHistorySync()
    }

    suspend fun markFoldersDirty() {
        syncMeta.markFoldersDirty()
    }

    fun requestHistorySync() {
        if (editorGate.isActive) pendingSyncAfterEdit = true
        else scheduleDeferredSync(500L)
    }

    suspend fun disconnect(clearAllForAccountSwitch: Boolean = false) {
        sessionGeneration++
        pendingManual = false
        manualSyncQueued.set(false)
        backgroundSyncQueued.set(false)
        debouncedSyncJob?.cancel()
        debouncedSyncJob = null
        val prevActive = activeSyncJob
        val prevManual = activeManualSyncJob
        activeSyncJob = null
        activeManualSyncJob = null
        prevActive?.cancel()
        prevManual?.cancel()
        apiClient.cancelAllCalls()
        schedulePeriodicSync(false)
        syncMutex.withLock {
            clearAppDataCache()
            authManager.clearCachedToken()
            RestoreStagingCache(context.filesDir).clearAll()
            historyArchiveStore.delete()
            context.getSharedPreferences("notebook_sync_pending", Context.MODE_PRIVATE)
                .edit().clear().commit()
            if (clearAllForAccountSwitch) {
                syncMeta.clearAll()
                documentStore.clearSyncState()
                repository.clearSyncBindings()
                plannerRepository.clearSyncBindings()
            } else {
                syncMeta.clearSessionCaches()
            }
            _uiState.value = SyncUiState()
        }
    }

    @Volatile private var pendingSyncAfterEdit = false
    private val appDataCacheLock = Any()
    private var cachedAppDataAccount: String? = null
    private var cachedAppDataStartToken: String? = null
    private val cachedAppDataById = LinkedHashMap<String, RemoteDriveItem>()

    private fun clearAppDataCache() = synchronized(appDataCacheLock) {
        cachedAppDataAccount = null
        cachedAppDataStartToken = null
        cachedAppDataById.clear()
    }

    private suspend fun fetchAppDataFilesIncremental(token: String, accountEmail: String?): List<RemoteDriveItem> {
        val (savedAccount, savedToken) = synchronized(appDataCacheLock) {
            cachedAppDataAccount to cachedAppDataStartToken
        }
        if (savedAccount != null && savedAccount == accountEmail && !savedToken.isNullOrBlank()) {
            val deltaResult = runCatching { apiClient.listAppDataChanges(token, savedToken) }
            if (deltaResult.isSuccess) {
                val page = deltaResult.getOrThrow()
                return synchronized(appDataCacheLock) {
                    for (change in page.changes) {
                        val file = change.file
                        if (change.removed || file == null || file.trashed) {
                            cachedAppDataById.remove(change.fileId)
                        } else {
                            cachedAppDataById[file.id] = file
                        }
                    }
                    if (!page.newStartPageToken.isNullOrBlank()) {
                        cachedAppDataStartToken = page.newStartPageToken
                    }
                    cachedAppDataById.values.toList()
                }
            }
        }
        val startToken = runCatching { apiClient.getAppDataStartPageToken(token) }.getOrNull()
        val full = apiClient.listAppDataFiles(token)
        synchronized(appDataCacheLock) {
            cachedAppDataAccount = accountEmail
            cachedAppDataStartToken = startToken
            cachedAppDataById.clear()
            for (item in full) {
                if (!item.trashed) cachedAppDataById[item.id] = item
            }
        }
        return full
    }
    private val historyArchiveStore by lazy { SyncHistoryArchiveStore(context.filesDir) }

    private data class LoadedHistoryArchive(
        val payload: SyncHistoryArchivePayload,
        val primaryItem: RemoteDriveItem?,
        val duplicateItems: List<RemoteDriveItem>,
        val effectiveRevision: String?
    )

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    companion object {
        const val DEFAULT_EDITOR_HOLDER = "editor-default"
        const val NOTEBOOK_EDITOR_HOLDER = "notebook-editor"
        const val DOCUMENTS_EDITOR_HOLDER = "documents-editor"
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

    fun setEditorActive(active: Boolean, holderId: String = DEFAULT_EDITOR_HOLDER) {
        if (active) {
            editorGate.acquire(holderId)
            sessionGeneration++
            if (debouncedSyncJob?.isActive == true || _uiState.value.isSyncing) pendingSyncAfterEdit = true
            debouncedSyncJob?.cancel()
        } else {
            editorGate.release(holderId)
        }
    }

    fun setPlannerActive(active: Boolean) {
        // Databases and Calendar sync normally while open; only Notebooks, PDFs, and Documents pause sync.
    }

    fun markEditedInEditor() {
        pendingSyncAfterEdit = true
    }

    fun markPlannerDataChanged() {
        if (editorGate.isActive) {
            pendingSyncAfterEdit = true
            return
        }
        requestDebouncedSync()
    }

    fun requestSyncAfterEditorExit(holderId: String = DEFAULT_EDITOR_HOLDER) {
        editorGate.release(holderId)
        if (!editorGate.isActive) {
            if (pendingManual) {
                pendingManual = false
                startManualSync()
            }
            if (pendingSyncAfterEdit) {
                pendingSyncAfterEdit = false
                scheduleDeferredSync(1_500L)
            }
        }
    }

    fun requestSyncAfterPlannerExit() {
        if (pendingSyncAfterEdit && !editorGate.isActive) {
            pendingSyncAfterEdit = false
            scheduleDeferredSync(1_500L)
        }
    }

    fun requestSyncOnAppBackground() {
        val hasSyncWork = pendingSyncAfterEdit ||
            pendingManual ||
            debouncedSyncJob?.isActive == true ||
            activeSyncJob?.isActive == true
        editorGate.onAppBackground()
        if (pendingManual) {
            pendingManual = false
            pendingSyncAfterEdit = false
            enqueueImmediateSync()
            return
        }
        if (hasSyncWork) {
            pendingSyncAfterEdit = false
            enqueueImmediateSync()
            return
        }
        syncScope.launch {
            val hasMetaDirty = runCatching {
                syncMeta.isFoldersDirty() ||
                    syncMeta.isDocumentFoldersDirty() ||
                    syncMeta.isCalendarDirty() ||
                    syncMeta.isSyncedBlocksDirty() ||
                    syncMeta.getPurgedDatabaseIds().isNotEmpty()
            }.getOrDefault(false)
            if (hasMetaDirty) {
                enqueueImmediateSync()
            }
        }
    }

    fun requestDebouncedSync() {
        if (editorGate.isActive) {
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
                if (editorGate.isActive) pendingSyncAfterEdit = true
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
                if (!syncNow() && !editorGate.isActive && !_uiState.value.needsSignIn) enqueueImmediateSync()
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
        var claimedQueueSlot = false
        if (syncMutex.isLocked) {
            if (!manualSyncQueued.compareAndSet(false, true)) {
                val existing = activeManualSyncJob
                if (existing != null && existing.isActive) {
                    return existing
                }
                manualSyncQueued.set(true)
            }
            claimedQueueSlot = true
        }
        val job = syncScope.async {
            try {
                runSyncInternal(manual = true, claimedManualQueue = claimedQueueSlot)
            } catch (e: CancellationException) {
                if (claimedQueueSlot) manualSyncQueued.set(false)
                throw e
            }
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

    private suspend fun runSyncInternal(manual: Boolean, claimedManualQueue: Boolean = false): Boolean {
        if (!manual && syncMutex.isLocked) return false
        return syncMutex.withLock {
            if (claimedManualQueue || manual) {
                manualSyncQueued.set(false)
            }
            val prefs = prefsRepo.current()
            if (!manual && !prefs.autoSyncEnabled) return@withLock true
            passGeneration = sessionGeneration
            if (editorGate.isActive) {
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
                val initialToken = when (val tokenResult = authManager.requestAccessToken(prefs.googleAccountEmail)) {
                    is TokenResult.Success -> tokenResult.token
                    is TokenResult.TransientNetworkError -> {
                        prefsRepo.setLastSync(System.currentTimeMillis(), tokenResult.message)
                        _uiState.value = SyncUiState(isSyncing = false, lastError = tokenResult.message, needsSignIn = false)
                        finishedCleanly = true
                        return@withLock false
                    }
                    is TokenResult.RecoverableError -> {
                        _uiState.value = SyncUiState(
                            isSyncing = false,
                            lastError = tokenResult.message,
                            needsSignIn = true,
                            recoveryIntent = tokenResult.intent
                        )
                        finishedCleanly = true
                        return@withLock false
                    }
                    is TokenResult.SignInRequired -> {
                        _uiState.value = SyncUiState(
                            isSyncing = false,
                            lastError = tokenResult.message,
                            needsSignIn = true
                        )
                        finishedCleanly = true
                        return@withLock false
                    }
                }
                token = initialToken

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
                            when (val refreshResult = authManager.requestAccessToken(prefs.googleAccountEmail)) {
                                is TokenResult.Success -> {
                                    currentToken = refreshResult.token
                                    token = refreshResult.token
                                    _uiState.value = _uiState.value.copy(progressMessage = "Refreshing Google Drive session…")
                                }
                                is TokenResult.TransientNetworkError -> {
                                    prefsRepo.setLastSync(System.currentTimeMillis(), refreshResult.message)
                                    _uiState.value = SyncUiState(isSyncing = false, lastError = refreshResult.message, needsSignIn = false)
                                    finishedCleanly = true
                                    return@withLock false
                                }
                                is TokenResult.RecoverableError -> {
                                    _uiState.value = SyncUiState(
                                        isSyncing = false,
                                        lastError = refreshResult.message,
                                        needsSignIn = true,
                                        recoveryIntent = refreshResult.intent
                                    )
                                    finishedCleanly = true
                                    return@withLock false
                                }
                                is TokenResult.SignInRequired -> {
                                    _uiState.value = SyncUiState(
                                        isSyncing = false,
                                        lastError = refreshResult.message,
                                        needsSignIn = true
                                    )
                                    finishedCleanly = true
                                    return@withLock false
                                }
                            }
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
        val appDataItems = fetchAppDataFilesIncremental(token, authManager.getLastSignedInAccount()?.email)
        val loadedArchive = loadHistoryArchive(token, appDataItems)
        val notebooks = NotebookSync(context, repository, apiClient, pdfPageCache, token, ::canApply)
        notebooks.reconcileHistory(appDataItems, loadedArchive.payload)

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
                syncMeta.markVisibleBackupPurgeIdsCleaned(notebooks.loosePurgedNotebookIds)
                loadedArchive.effectiveRevision?.let { syncMeta.setCleanedVisibleBackupArchiveRev(it) }
                notebooks.importLegacy(visibleItems)
                prefsRepo.setLegacyDriveMigrationDone(true)
            }
        } else {
            val hasUncleanedLoosePurges =
                (notebooks.loosePurgedNotebookIds - syncMeta.getCleanedVisibleBackupPurgeIds()).isNotEmpty()
            val hasUncleanedArchivedPurges =
                loadedArchive.payload.purgedNotebookIds.isNotEmpty() &&
                    (loadedArchive.effectiveRevision == null ||
                        syncMeta.getCleanedVisibleBackupArchiveRev() != loadedArchive.effectiveRevision)
            if (hasUncleanedLoosePurges || hasUncleanedArchivedPurges) {
                notebooks.cleanVisibleBackups(apiClient.listPdfBackups(token))
                syncMeta.markVisibleBackupPurgeIdsCleaned(notebooks.loosePurgedNotebookIds)
                loadedArchive.effectiveRevision?.let { syncMeta.setCleanedVisibleBackupArchiveRev(it) }
            }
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
        syncUserDatabases(token, appDataItems, loadedArchive.payload.purgedDatabaseIds)
        syncCalendarEvents(token, appDataItems)
        checkpoint()
        val docSync = com.noteit.app.documents.DocumentSync(documentStore, apiClient, documentFolderStore, syncMeta)
        syncedCount += docSync.sync(token, appDataItems, ::canApply, loadedArchive.payload.purgedDocumentIds)
        if (canApply()) {
            runCatching {
                com.noteit.app.data.repository.UnifiedFolderMigrator.migrateIfNeeded(
                    repository,
                    prefsRepo,
                    documentFolderStore
                )
            }
        }
        checkpoint()
        compactHistoryArchiveIfNeeded(token, appDataItems, loadedArchive)
        if (canApply()) {
            runCatching { repository.cleanupOrphanedPageFiles() }
        }

        val now = System.currentTimeMillis()
        var summary = if (syncedCount == 0) "Up to date" else "Synced $syncedCount item(s)"

        if (notebooks.recovered > 0) summary += " • Offline edits saved in Trash. Restore to keep separately."
        if (notebooks.conflicts > 0) summary += " • ${notebooks.conflicts} conflicting versions preserved"
        if (notebooks.missing.isNotEmpty() || notebooks.failed.isNotEmpty() || docSync.failedDocuments.isNotEmpty()) {
            val parts = mutableListOf<String>()
            if (notebooks.missing.isNotEmpty()) {
                parts.add("Drive copy missing or ambiguous. Local changes kept for: " + notebooks.missing.take(3).joinToString())
            }
            if (notebooks.failed.isNotEmpty()) {
                parts.add("Some notebooks could not sync and will retry: " + notebooks.failed.take(3).joinToString())
            }
            if (docSync.failedDocuments.isNotEmpty()) {
                parts.add("Some documents could not sync and will retry: " + docSync.failedDocuments.take(3).joinToString())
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

    private suspend fun syncFoldersIndex(token: String, initialItems: List<RemoteDriveItem>): Int {
        var appDataItems = initialItems
        for (attempt in 0..2) {
            val remoteMatches = appDataItems.filter {
                !it.trashed && (it.itemKind == KIND_FOLDERS_INDEX || it.name == FOLDERS_INDEX_FILE)
            }.sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            val remoteMeta = remoteMatches.firstOrNull()
            val duplicates = remoteMatches.drop(1)
            val remoteRev = remoteMeta?.revision
            val lastRev = syncMeta.getFoldersRevision()
            val snapshotGen = syncMeta.getFoldersDirtyGeneration()
            val initialLocalFolders = repository.getAllFoldersIncludingDeleted()
            val hasDirtyLocalFolder = initialLocalFolders.any { it.syncStatus != SyncStatus.SYNCED.name || it.isDeleted }
            val localDirty = syncMeta.isFoldersDirty() || hasDirtyLocalFolder || (initialLocalFolders.isNotEmpty() && remoteMeta == null)
            val remoteChanged = remoteMeta != null &&
                (duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = true))

            if (!localDirty && !remoteChanged) {
                if (remoteMeta != null && lastRev == null) {
                    syncMeta.setFoldersRevision(remoteRev)
                }
                return 0
            }

            val remoteRecordsAll = mutableListOf<FolderSyncRecord>()
            var remoteOrders = emptyList<com.noteit.app.model.FolderOrder>()
            var primaryPayload: FoldersIndexPayload? = null
            for ((idx, item) in remoteMatches.withIndex()) {
                val raw = apiClient.downloadAndDecompressToString(token, item.id)
                val decoded = PageContentSerializer.json.decodeFromString<FoldersIndexPayload>(raw)
                if (idx == 0) primaryPayload = decoded
                remoteRecordsAll.addAll(decoded.folders)
                remoteOrders = mergeFolderOrders(remoteOrders, decoded.orders)
            }

            // Re-read fresh local folders AFTER the network download so concurrent local deletions are never overwritten.
            val freshLocalFolders = repository.getAllFoldersIncludingDeleted()
            val merged = mergeFolderSyncRecords(freshLocalFolders, remoteRecordsAll)
            if (merged.isEmpty()) {
                if (remoteMeta != null) syncMeta.setFoldersRevision(remoteRev)
                return 0
            }

            // Break any cross-device folder cycles and rescue dangling parents before applying or uploading.
            val activeRecords = merged.values.filterNot { it.isDeleted }
            val sanitizedParents = FolderTreeSanitizer.sanitizeFolderParents(
                activeRecords,
                idOf = { it.id },
                parentIdOf = { it.parentFolderId }
            )
            var healedAnyParent = false
            val sanitizedActive = activeRecords.map { rec ->
                val safeParent = sanitizedParents[rec.id]
                if (safeParent != rec.parentFolderId) {
                    healedAnyParent = true
                    rec.copy(parentFolderId = safeParent).also { merged[rec.id] = it }
                } else rec
            }

            val now = System.currentTimeMillis()
            // Apply non-deleted folders topologically parent-first across arbitrary depth inside one transaction.
            val sortedRecords = FolderTreeSanitizer.topologicalParentFirst(
                sanitizedActive,
                idOf = { it.id },
                parentIdOf = { it.parentFolderId },
                tieBreaker = compareBy { it.name.lowercase() }
            )
            checkpoint()
            val incomingEntities = sortedRecords.map { rec ->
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
            }
            val applyResult = repository.applySyncedFolders(incomingEntities)
            applyResult.locallyDeleted.forEach { currentLocal ->
                val rec = merged[currentLocal.id]
                merged[currentLocal.id] = FolderSyncRecord(
                    id = currentLocal.id,
                    name = currentLocal.name,
                    parentFolderId = currentLocal.parentFolderId,
                    colorHex = currentLocal.colorHex,
                    iconName = currentLocal.iconName,
                    isDeleted = true,
                    createdAt = currentLocal.createdAt,
                    updatedAt = maxOf(currentLocal.updatedAt, rec?.updatedAt ?: 0L)
                )
            }

            val orders = prefsRepo.library.mergeOrders(remoteOrders)
            val mergedList = merged.values.toList()
            val needsUpload = localDirty ||
                applyResult.hasNewerLocal ||
                applyResult.locallyDeleted.isNotEmpty() ||
                healedAnyParent ||
                remoteMeta == null ||
                duplicates.isNotEmpty() ||
                mergedList != primaryPayload?.folders.orEmpty() ||
                orders != primaryPayload?.orders.orEmpty()

            if (needsUpload) {
                checkpoint()
                val payload = FoldersIndexPayload(updatedAt = now, folders = mergedList, orders = orders)
                val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8))
                val uploaded = try {
                    apiClient.uploadAppDataFile(
                        token = token,
                        existingFileId = remoteMeta?.id,
                        name = FOLDERS_INDEX_FILE,
                        mimeType = MIME_GZIP,
                        bytes = compressed,
                        appProperties = mapOf("noteit_id" to "account-folders-index", "noteit_kind" to KIND_FOLDERS_INDEX),
                        expectedRevision = remoteMeta?.revision
                    )
                } catch (e: DriveRevisionConflictException) {
                    if (attempt < 2) {
                        appDataItems = apiClient.listAppDataFiles(token)
                        continue
                    }
                    throw e
                }
                if (applyResult.hasNewerLocal) {
                    syncMeta.markFoldersDirty()
                } else {
                    syncMeta.clearFoldersDirtyIfUnchanged(snapshotGen)
                }
                syncMeta.setFoldersRevision(uploaded.revision)
                duplicates.forEach { dup ->
                    checkpoint()
                    runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                }
                // Only purge local deletion tombstones AFTER the updated folders index is safely persisted in Drive.
                merged.values.forEach { rec ->
                    if (rec.isDeleted) {
                        checkpoint()
                        repository.hardDeleteFolder(rec.id)
                    }
                }
            } else if (remoteMeta != null) {
                syncMeta.setFoldersRevision(remoteRev)
                merged.values.forEach { rec ->
                    if (rec.isDeleted) {
                        checkpoint()
                        repository.hardDeleteFolder(rec.id)
                    }
                }
            }
            return if (needsUpload || remoteChanged) 1 else 0
        }
        return 0
    }

    private suspend fun syncAccountSyncedBlocks(token: String, initialItems: List<RemoteDriveItem>) {
        var appDataItems = initialItems
        for (attempt in 0..2) {
            checkpoint()
            val localRows = repository.getAllSyncedBlockEntities()
            val remoteMatches = appDataItems.filter {
                !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_SYNCED_BLOCKS || it.name == SYNCED_BLOCKS_GZ_FILE)
            }.sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            val remoteMeta = remoteMatches.firstOrNull()
            val duplicates = remoteMatches.drop(1)
            val lastSyncedAt = prefsRepo.current().syncedBlocksLastSyncedAtMs
            val localMaxUpdated = localRows.maxOfOrNull { it.updatedAt } ?: 0L
            val remoteRev = remoteMeta?.revision
            val lastRev = syncMeta.getSyncedBlocksRevision()
            val snapshotGen = syncMeta.getSyncedBlocksDirtyGeneration()
            val localDirty = syncMeta.isSyncedBlocksDirty() || localMaxUpdated > lastSyncedAt || (localRows.isNotEmpty() && remoteMeta == null)
            val remoteChanged = remoteMeta != null &&
                (duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = remoteMeta.modifiedTimeMs > lastSyncedAt))
            if (!localDirty && !remoteChanged) {
                if (remoteMeta != null && lastRev == null) {
                    syncMeta.setSyncedBlocksRevision(remoteRev)
                }
                return
            }

            val remoteAll = mutableListOf<SyncedBlockRecord>()
            var primaryItems = emptyList<SyncedBlockRecord>()
            for ((idx, item) in remoteMatches.withIndex()) {
                val raw = apiClient.downloadAndDecompressToString(token, item.id)
                val remotePayload = PageContentSerializer.json.decodeFromString<AccountSyncedBlocksPayload>(raw)
                if (idx == 0) primaryItems = remotePayload.items
                remoteAll.addAll(remotePayload.items)
            }

            // Re-read fresh local rows AFTER download so concurrent local edits are never overwritten.
            val mergedById = mutableMapOf<String, SyncedBlockRecord>()
            val freshLocalRows = repository.getAllSyncedBlockEntities()
            freshLocalRows.forEach { row ->
                val payload = PageContentSerializer.json.decodeFromString<SyncedBlockPayload>(row.payloadJson)
                mergedById[row.syncGroupId] = SyncedBlockRecord(row.syncGroupId, payload, row.updatedAt)
            }
            remoteAll.forEach { rec ->
                val existing = mergedById[rec.syncGroupId]
                if (existing == null || rec.updatedAt > existing.updatedAt) mergedById[rec.syncGroupId] = rec
            }
            if (mergedById.isEmpty()) {
                if (remoteMeta != null) syncMeta.setSyncedBlocksRevision(remoteRev)
                return
            }

            val mergedList = mergedById.values.toList()
            checkpoint()
            val hasNewerLocal = repository.upsertSyncedBlockEntities(
                mergedList.map { rec ->
                    SyncedBlockEntity(rec.syncGroupId, PageContentSerializer.json.encodeToString(rec.payload), rec.updatedAt)
                }
            )
            val now = System.currentTimeMillis()
            val shouldUpload = localDirty || hasNewerLocal || remoteMeta == null || duplicates.isNotEmpty() || mergedList != primaryItems
            if (shouldUpload) {
                checkpoint()
                val outPayload = AccountSyncedBlocksPayload(now, mergedList)
                val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(outPayload).toByteArray(Charsets.UTF_8))
                val uploaded = try {
                    apiClient.uploadAppDataFile(
                        token = token,
                        existingFileId = remoteMeta?.id,
                        name = SYNCED_BLOCKS_GZ_FILE,
                        mimeType = MIME_GZIP,
                        bytes = compressed,
                        appProperties = mapOf("noteit_id" to "account-synced-blocks", "noteit_kind" to DriveSyncPlanner.KIND_SYNCED_BLOCKS),
                        expectedRevision = remoteMeta?.revision
                    )
                } catch (e: DriveRevisionConflictException) {
                    if (attempt < 2) {
                        appDataItems = apiClient.listAppDataFiles(token)
                        continue
                    }
                    throw e
                }
                if (hasNewerLocal) {
                    syncMeta.markSyncedBlocksDirty()
                } else {
                    syncMeta.clearSyncedBlocksDirtyIfUnchanged(snapshotGen)
                }
                syncMeta.setSyncedBlocksRevision(uploaded.revision)
                prefsRepo.setSyncedBlocksLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
                duplicates.forEach { dup ->
                    checkpoint()
                    runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                }
            } else if (remoteMeta != null) {
                syncMeta.setSyncedBlocksRevision(remoteRev)
                prefsRepo.setSyncedBlocksLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
            }
            return
        }
    }

    private suspend fun syncAccountPenPresets(token: String, initialItems: List<RemoteDriveItem>) {
        var appDataItems = initialItems
        for (attempt in 0..2) {
            checkpoint()
            val localPresets = repository.getAllPenPresets()
            val prefs = prefsRepo.current()
            val localUpdatedAt = prefs.penPresetsUpdatedAtMs
            val lastSyncedAt = prefs.penPresetsLastSyncedAtMs
            val remoteMatches = appDataItems.filter {
                !it.trashed && (it.itemKind == DriveSyncPlanner.KIND_PEN_PRESETS || it.name == PEN_PRESETS_GZ_FILE)
            }.sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            val remoteMeta = remoteMatches.firstOrNull()
            val duplicates = remoteMatches.drop(1)
            val remoteRev = remoteMeta?.revision
            val lastRev = syncMeta.getPenPresetsRevision()
            val localDirty = localUpdatedAt > lastSyncedAt || (localPresets.isNotEmpty() && remoteMeta == null)
            val remoteChanged = remoteMeta != null &&
                (duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(
                    lastRev,
                    remoteRev!!,
                    fallbackChanged = remoteMeta.modifiedTimeMs > lastSyncedAt
                ))
            if (!localDirty && !remoteChanged) {
                if (remoteMeta != null && lastRev == null) {
                    syncMeta.setPenPresetsRevision(remoteRev)
                }
                return
            }

            val now = System.currentTimeMillis()
            var newestCloud: AccountPresetsPayload? = null
            for (item in remoteMatches) {
                val decoded = runCatching {
                    val raw = apiClient.downloadAndDecompressToString(token, item.id)
                    PageContentSerializer.json.decodeFromString<AccountPresetsPayload>(raw)
                }.getOrNull()
                if (decoded != null && (newestCloud == null || decoded.updatedAt > newestCloud.updatedAt)) {
                    newestCloud = decoded
                }
            }

            val freshLocalPresets = repository.getAllPenPresets()
            val freshLocalUpdatedAt = prefsRepo.current().penPresetsUpdatedAtMs
            val shouldApplyCloud = newestCloud != null && (
                (freshLocalUpdatedAt == 0L && freshLocalPresets.size <= 5 && newestCloud.presets.isNotEmpty()) ||
                    (newestCloud.updatedAt > freshLocalUpdatedAt && (newestCloud.presets.isNotEmpty() || freshLocalUpdatedAt > 0L))
                )
            if (shouldApplyCloud && newestCloud != null) {
                checkpoint()
                if (prefsRepo.current().penPresetsUpdatedAtMs != freshLocalUpdatedAt) {
                    return
                }
                repository.replacePenPresetsFromCloud(
                    newestCloud.presets.map { p ->
                        PenPresetEntity(p.id, p.label, p.toolType, p.colorArgb, p.strokeWidth, p.opacity, p.pressureSensitivity, p.smoothing, p.sortOrder)
                    }
                )
                prefsRepo.advancePenPresetsUpdatedAt(newestCloud.updatedAt)
                prefsRepo.setPenPresetsLastSyncedAt(maxOf(now, remoteMeta?.modifiedTimeMs ?: now))
                if (duplicates.isEmpty()) {
                    if (remoteMeta != null) syncMeta.setPenPresetsRevision(remoteMeta.revision)
                    return
                }
            }

            val uploadNeeded = (localDirty && (freshLocalPresets.isNotEmpty() || freshLocalUpdatedAt > lastSyncedAt)) ||
                duplicates.isNotEmpty()
            if (uploadNeeded) {
                checkpoint()
                val sourcePresets = if (shouldApplyCloud && newestCloud != null) newestCloud.presets else {
                    freshLocalPresets.map { p ->
                        PenPresetBundle(p.id, p.label, p.toolType, p.colorArgb, p.strokeWidth, p.opacity, p.pressureSensitivity, p.smoothing, p.sortOrder)
                    }
                }
                val uploadTs = maxOf(freshLocalUpdatedAt, newestCloud?.updatedAt ?: 0L, now)
                val payload = AccountPresetsPayload(updatedAt = uploadTs, presets = sourcePresets)
                val compressed = GzipCodec.compress(PageContentSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8))
                val uploaded = try {
                    apiClient.uploadAppDataFile(
                        token = token,
                        existingFileId = remoteMeta?.id,
                        name = PEN_PRESETS_GZ_FILE,
                        mimeType = MIME_GZIP,
                        bytes = compressed,
                        appProperties = mapOf("noteit_id" to "account-pen-presets", "noteit_kind" to DriveSyncPlanner.KIND_PEN_PRESETS),
                        expectedRevision = remoteMeta?.revision
                    )
                } catch (e: DriveRevisionConflictException) {
                    if (attempt < 2) {
                        appDataItems = apiClient.listAppDataFiles(token)
                        continue
                    }
                    throw e
                }
                val postUploadLocalUpdatedAt = prefsRepo.current().penPresetsUpdatedAtMs
                if (postUploadLocalUpdatedAt <= freshLocalUpdatedAt) {
                    prefsRepo.advancePenPresetsUpdatedAt(uploadTs)
                    prefsRepo.setPenPresetsLastSyncedAt(maxOf(uploadTs, uploaded.modifiedTimeMs))
                }
                syncMeta.setPenPresetsRevision(uploaded.revision)
                duplicates.forEach { dup ->
                    checkpoint()
                    runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                }
            } else if (remoteChanged && remoteMeta != null) {
                syncMeta.setPenPresetsRevision(remoteRev)
                prefsRepo.setPenPresetsLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
            }
            return
        }
    }

    private suspend fun downloadHistoryArchivePayload(
        token: String,
        item: RemoteDriveItem
    ): SyncHistoryArchivePayload {
        val syncTmpDir = java.io.File(context.cacheDir, "sync_tmp").apply { mkdirs() }
        val tempFile = java.io.File(syncTmpDir, "archive-${java.util.UUID.randomUUID()}.tmp")
        return try {
            check(
                apiClient.downloadFileToFile(
                    token,
                    item.id,
                    tempFile,
                    canContinue = ::canApply,
                    maxBytes = GoogleDriveApiClient.DEFAULT_MAX_DOWNLOAD_BYTES
                )
            ) {
                "Sync history archive download interrupted."
            }
            SyncHistoryArchive.decodeGzip(tempFile.readBytes())
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private suspend fun loadHistoryArchive(
        token: String,
        appDataItems: List<RemoteDriveItem>
    ): LoadedHistoryArchive {
        val remoteArchives = appDataItems.filter(SyncHistoryArchive::isArchiveItem)
        if (remoteArchives.isEmpty()) {
            if (syncMeta.getHistoryArchiveRevision() != null || historyArchiveStore.file.exists()) {
                historyArchiveStore.delete()
                syncMeta.setHistoryArchiveRevision(null)
            }
            return LoadedHistoryArchive(SyncHistoryArchivePayload.EMPTY, null, emptyList(), null)
        }
        if (remoteArchives.size == 1) {
            val remote = remoteArchives.single()
            if (syncMeta.getHistoryArchiveRevision() == remote.revision) {
                historyArchiveStore.readOrNull()?.let { cached ->
                    return LoadedHistoryArchive(cached, remote, emptyList(), remote.revision)
                }
            }
            val decoded = downloadHistoryArchivePayload(token, remote)
            historyArchiveStore.write(decoded)
            syncMeta.setHistoryArchiveRevision(remote.revision)
            return LoadedHistoryArchive(decoded, remote, emptyList(), remote.revision)
        }
        val sorted = remoteArchives.sortedWith(
            compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id }
        )
        val winner = sorted.first()
        val duplicates = sorted.drop(1)
        var merged = SyncHistoryArchivePayload.EMPTY
        for (item in sorted) {
            checkpoint()
            val decoded = downloadHistoryArchivePayload(token, item)
            merged = SyncHistoryArchive.merge(merged, decoded)
        }
        return LoadedHistoryArchive(merged, winner, duplicates, effectiveRevision = null)
    }

    private suspend fun compactHistoryArchiveIfNeeded(
        token: String,
        appDataItems: List<RemoteDriveItem>,
        loaded: LoadedHistoryArchive
    ) {
        val plan = SyncHistoryArchive.planCompaction(
            currentArchive = loaded.payload,
            appDataItems = appDataItems,
            hasDuplicateRemoteArchives = loaded.duplicateItems.isNotEmpty(),
            minLooseDeleteAgeMs = SyncHistoryArchive.DEFAULT_LOOSE_DELETE_GRACE_MS
        )
        var effectiveArchive = loaded.payload
        try {
            if (plan.shouldUploadArchive && plan.mergedArchive != null) {
                checkpoint()
                val syncTmpDir = java.io.File(context.cacheDir, "sync_tmp").apply { mkdirs() }
                val tmpGz = java.io.File(syncTmpDir, "sync_history_archive.${System.nanoTime()}.gz")
                val uploaded = try {
                    val encoded = SyncHistoryArchive.encodeGzip(plan.mergedArchive)
                    com.noteit.app.model.PageContentStorage.writeAtomically(tmpGz) { out ->
                        out.write(encoded)
                    }
                    checkpoint()
                    apiClient.uploadAppDataFileFromFile(
                        token = token,
                        existingFileId = loaded.primaryItem?.id,
                        expectedRevision = loaded.primaryItem?.revision,
                        canContinue = ::canApply,
                        name = DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_GZ_FILE,
                        mimeType = MIME_GZIP,
                        file = tmpGz,
                        appProperties = mapOf(
                            "noteit_id" to DriveSyncPlanner.SYNC_HISTORY_ARCHIVE_NOTEIT_ID,
                            "noteit_kind" to DriveSyncPlanner.KIND_SYNC_HISTORY_ARCHIVE
                        )
                    )
                } finally {
                    runCatching { tmpGz.delete() }
                }
                historyArchiveStore.write(plan.mergedArchive)
                syncMeta.setHistoryArchiveRevision(uploaded.revision)
                val newlyArchivedPurges = plan.mergedArchive.purgedNotebookIds - loaded.payload.purgedNotebookIds
                val cleanedLocalPurges = syncMeta.getCleanedVisibleBackupPurgeIds()
                val priorArchiveCleaned = loaded.payload.purgedNotebookIds.isEmpty() ||
                    (loaded.effectiveRevision != null &&
                        syncMeta.getCleanedVisibleBackupArchiveRev() == loaded.effectiveRevision)
                if (priorArchiveCleaned && (newlyArchivedPurges - cleanedLocalPurges).isEmpty()) {
                    syncMeta.setCleanedVisibleBackupArchiveRev(uploaded.revision)
                }
                effectiveArchive = plan.mergedArchive
                for (dup in loaded.duplicateItems) {
                    checkpoint()
                    apiClient.deleteFilePermanently(token, dup.id)
                }
            }
            for (item in plan.looseItemsToDelete) {
                if (!canApply()) break
                apiClient.deleteFilePermanently(token, item.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Compaction is best-effort; never fail a completed sync pass or delete loose tombstones after upload failure.
        } finally {
            if (canApply() && !effectiveArchive.isEmpty) {
                runCatching { repository.pruneArchivedNotebookEvents(effectiveArchive) }
                runCatching { documentStore.prunePurgedIds(effectiveArchive.purgedDocumentIds) }
                runCatching { syncMeta.removePurgedDatabaseIds(effectiveArchive.purgedDatabaseIds) }
                runCatching { syncMeta.removeCleanedVisibleBackupPurgeIds(effectiveArchive.purgedNotebookIds) }
            }
        }
    }

    private suspend fun syncUserDatabases(
        token: String,
        appDataItems: List<RemoteDriveItem>,
        archivedPurgedDatabaseIds: Set<String> = emptySet()
    ) {
        val localDatabases = plannerRepository.getAllDatabasesIncludingDeleted()
        val localById = localDatabases.associateBy { it.id }
        val remoteDatabases = appDataItems.filter { item ->
            !item.trashed && (
                item.itemKind == DriveSyncPlanner.KIND_USER_DATABASE ||
                    item.name.startsWith(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                )
        }
        val remoteLoosePurged = appDataItems.mapNotNull { DriveSyncPlanner.parseDatabasePurgeId(it) }.toSet()
        val remotePurged = remoteLoosePurged + archivedPurgedDatabaseIds
        val localDeletedIds = localDatabases.filter { it.isDeleted }.mapTo(mutableSetOf()) { it.id }
        val existingMetaPurged = syncMeta.getPurgedDatabaseIds()
        val localPurged = existingMetaPurged + localDeletedIds

        // 1. Publish missing database purge tombstones before removing remote/local data.
        for (id in localPurged - remotePurged) {
            checkpoint()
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

        val remoteDatabasesByDbId = HashMap<String, MutableList<RemoteDriveItem>>()
        for (item in remoteDatabases) {
            val inferredId = item.noteItId?.takeIf { it.isNotBlank() }
                ?: item.name
                    .removePrefix(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                    .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
            remoteDatabasesByDbId.getOrPut(inferredId) { mutableListOf() }.add(item)
            if (item.name.startsWith(DriveSyncPlanner.DATABASE_GZ_PREFIX) &&
                item.name.endsWith(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
            ) {
                val fileId = item.name
                    .removePrefix(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                    .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
                if (fileId != inferredId) {
                    remoteDatabasesByDbId.getOrPut(fileId) { mutableListOf() }.add(item)
                }
            }
        }

        val allPurged = localPurged + remotePurged
        val activeDbPurgeTargets = allPurged.filter { id ->
            id in localById ||
                id in remoteDatabasesByDbId ||
                (id !in archivedPurgedDatabaseIds && id !in existingMetaPurged)
        }
        for (id in activeDbPurgeTargets) {
            checkpoint()
            if (id !in archivedPurgedDatabaseIds && id !in existingMetaPurged) {
                syncMeta.markDatabasePurged(id)
            }
            remoteDatabasesByDbId[id].orEmpty()
                .distinctBy { it.id }
                .forEach {
                    checkpoint()
                    apiClient.deleteFilePermanently(token, it.id)
                }
            if (id in localById) {
                checkpoint()
                plannerRepository.hardDeleteDatabaseAndRows(id)
                syncMeta.clearDatabaseRevision(id)
                syncMeta.clearDatabaseMetaUpdatedAt(id)
            }
        }

        val remoteById = remoteDatabases.associateBy { it.id }
        val matchedRemoteIds = mutableSetOf<String>()

        suspend fun downloadAndMergeRemoteDatabases(items: List<RemoteDriveItem>): Pair<UserDatabaseExportBundle?, UserDatabaseExportBundle?> {
            var primaryBundle: UserDatabaseExportBundle? = null
            var mergedRemote: UserDatabaseExportBundle? = null
            for ((idx, item) in items.withIndex()) {
                val raw = apiClient.downloadAndDecompressToString(token, item.id)
                val bundle = PlannerSerializer.json.decodeFromString<UserDatabaseExportBundle>(raw)
                if (idx == 0) primaryBundle = bundle
                mergedRemote = if (mergedRemote == null) bundle else {
                    val m = PlannerEngine.mergeDatabaseBundles(mergedRemote, bundle)
                    UserDatabaseExportBundle(
                        id = m.id,
                        name = m.name,
                        icon = m.icon,
                        colorHex = m.colorHex,
                        folderId = m.folderId,
                        schema = m.schema,
                        views = m.views,
                        showInCalendar = m.showInCalendar,
                        isDeleted = m.isDeleted,
                        createdAt = m.createdAt,
                        updatedAt = m.updatedAt,
                        rows = m.rows,
                        metaUpdatedAt = m.metaUpdatedAt,
                        deletedViewIds = m.deletedViewIds
                    )
                }
            }
            return primaryBundle to mergedRemote
        }

        // 2. Reconcile active local databases (merging any duplicate remote files safely).
        for (initialDb in localDatabases) {
            if (initialDb.id in allPurged) continue
            val db = plannerRepository.getDatabaseById(initialDb.id) ?: continue
            if (db.isDeleted) continue
            var candidates = remoteDatabasesByDbId[db.id].orEmpty()
                .distinctBy { it.id }
                .sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            if (candidates.isEmpty() && db.driveFileId != null) {
                candidates = remoteById[db.driveFileId]?.let { listOf(it) } ?: emptyList()
            }
            candidates.forEach { matchedRemoteIds.add(it.id) }

            for (attempt in 0..2) {
                checkpoint()
                val remote = candidates.firstOrNull()
                val duplicates = candidates.drop(1)
                val remoteRev = remote?.revision
                val lastRev = syncMeta.getDatabaseRevision(db.id)
                val localDirty = db.syncStatus == SyncStatus.DIRTY.name ||
                    db.syncStatus == SyncStatus.LOCAL_ONLY.name ||
                    db.updatedAt > db.lastSyncedAt
                val remoteChanged = remote != null && (
                    duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(
                        lastRev,
                        remoteRev!!,
                        fallbackChanged = db.driveFileId != remote.id || remote.modifiedTimeMs > db.lastSyncedAt
                    )
                    )

                if (!localDirty && !remoteChanged && remote != null) {
                    if (lastRev == null) syncMeta.setDatabaseRevision(db.id, remoteRev)
                    break
                }

                val (primaryRemoteBundle, remoteBundle) = if (candidates.isNotEmpty() && (remoteChanged || localDirty)) {
                    checkpoint()
                    downloadAndMergeRemoteDatabases(candidates)
                } else {
                    null to null
                }
                val localBundle = plannerRepository.exportDatabaseBundle(db.id) ?: break
                if (localBundle.isDeleted) break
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
                        metaUpdatedAt = merged.metaUpdatedAt,
                        deletedViewIds = merged.deletedViewIds
                    )
                } else {
                    localBundle
                }

                val now = System.currentTimeMillis()
                val effectiveLocalDirty = localDirty || localBundle.updatedAt > db.updatedAt
                val shouldUpload = effectiveLocalDirty ||
                    remote == null ||
                    duplicates.isNotEmpty() ||
                    (primaryRemoteBundle != null && finalBundle != primaryRemoteBundle)
                var remoteId = remote?.id
                var syncedRev = remoteRev
                var syncedTs = maxOf(now, remote?.modifiedTimeMs ?: 0L)
                if (shouldUpload) {
                    checkpoint()
                    val compressed = GzipCodec.compress(
                        PlannerSerializer.json.encodeToString(finalBundle).toByteArray(Charsets.UTF_8)
                    )
                    val uploaded = try {
                        apiClient.uploadAppDataFile(
                            token = token,
                            existingFileId = remote?.id,
                            name = "${DriveSyncPlanner.DATABASE_GZ_PREFIX}${db.id}${DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX}",
                            mimeType = MIME_GZIP,
                            bytes = compressed,
                            appProperties = mapOf(
                                "noteit_id" to db.id,
                                "noteit_kind" to DriveSyncPlanner.KIND_USER_DATABASE
                            ),
                            expectedRevision = remote?.revision
                        )
                    } catch (e: DriveRevisionConflictException) {
                        if (attempt < 2) {
                            val refreshed = apiClient.listAppDataFiles(token).filter { item ->
                                !item.trashed && (
                                    item.itemKind == DriveSyncPlanner.KIND_USER_DATABASE ||
                                        item.name.startsWith(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                                    )
                            }
                            candidates = refreshed.filter { item ->
                                val itemDbId = item.noteItId?.takeIf { it.isNotBlank() }
                                    ?: item.name.removePrefix(DriveSyncPlanner.DATABASE_GZ_PREFIX)
                                        .removeSuffix(DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX)
                                itemDbId == db.id
                            }.distinctBy { it.id }
                                .sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
                            candidates.forEach { matchedRemoteIds.add(it.id) }
                            continue
                        }
                        throw e
                    }
                    remoteId = uploaded.id
                    syncedRev = uploaded.revision
                    syncedTs = maxOf(now, uploaded.modifiedTimeMs)
                    duplicates.forEach { dup ->
                        runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                    }
                }

                val latestDb = plannerRepository.getDatabaseById(db.id)
                if (latestDb == null || latestDb.isDeleted) break
                checkpoint()
                if (syncedRev != null) {
                    syncMeta.setDatabaseRevision(db.id, syncedRev)
                }
                plannerRepository.applyMergedDatabase(
                    merged = PlannerEngine.mergeDatabaseBundles(null, finalBundle),
                    driveFileId = remoteId,
                    syncedAt = syncedTs
                )
                break
            }
        }

        // 3. Pull brand-new databases from Drive (skipping purged IDs and reconciling duplicates).
        val seenNewDbIds = mutableSetOf<String>()
        for ((dbId, rawItems) in remoteDatabasesByDbId) {
            if (dbId in allPurged || dbId in seenNewDbIds) continue
            val group = rawItems.distinctBy { it.id }
                .filter { it.id !in matchedRemoteIds }
                .sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            if (group.isEmpty()) continue
            seenNewDbIds.add(dbId)
            checkpoint()
            val (_, remoteBundle) = downloadAndMergeRemoteDatabases(group)
            val bundle = remoteBundle ?: continue
            if (bundle.id in allPurged) continue
            val primary = group.first()
            val duplicates = group.drop(1)
            val merged = PlannerEngine.mergeDatabaseBundles(null, bundle)
            var finalRemoteId = primary.id
            var finalRev = primary.revision
            var syncedTs = maxOf(System.currentTimeMillis(), primary.modifiedTimeMs)
            if (duplicates.isNotEmpty()) {
                val compressed = GzipCodec.compress(
                    PlannerSerializer.json.encodeToString(bundle).toByteArray(Charsets.UTF_8)
                )
                val uploaded = runCatching {
                    apiClient.uploadAppDataFile(
                        token = token,
                        existingFileId = primary.id,
                        name = "${DriveSyncPlanner.DATABASE_GZ_PREFIX}${bundle.id}${DriveSyncPlanner.NOTEBOOK_GZ_SUFFIX}",
                        mimeType = MIME_GZIP,
                        bytes = compressed,
                        appProperties = mapOf(
                            "noteit_id" to bundle.id,
                            "noteit_kind" to DriveSyncPlanner.KIND_USER_DATABASE
                        ),
                        expectedRevision = primary.revision
                    )
                }.getOrNull()
                if (uploaded != null) {
                    finalRemoteId = uploaded.id
                    finalRev = uploaded.revision
                    syncedTs = maxOf(System.currentTimeMillis(), uploaded.modifiedTimeMs)
                    duplicates.forEach { dup ->
                        runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                    }
                }
            }
            checkpoint()
            plannerRepository.applyMergedDatabase(merged, finalRemoteId, syncedTs)
            syncMeta.setDatabaseRevision(bundle.id, finalRev)
        }
    }

    private suspend fun syncCalendarEvents(token: String, initialItems: List<RemoteDriveItem>) {
        var appDataItems = initialItems
        for (attempt in 0..2) {
            checkpoint()
            val localRecords = plannerRepository.getAllCalendarEventsIncludingDeleted().map {
                with(plannerRepository) { it.toSyncRecord() }
            }
            val remoteMatches = appDataItems.filter {
                !it.trashed && (
                    it.itemKind == DriveSyncPlanner.KIND_CALENDAR_EVENTS ||
                        it.name == DriveSyncPlanner.CALENDAR_EVENTS_GZ_FILE
                    )
            }.sortedWith(compareByDescending<RemoteDriveItem> { it.modifiedTimeMs }.thenBy { it.id })
            val remoteMeta = remoteMatches.firstOrNull()
            val duplicates = remoteMatches.drop(1)
            val lastSyncedAt = prefsRepo.current().calendarEventsLastSyncedAtMs
            val localMaxUpdated = localRecords.maxOfOrNull { it.updatedAt } ?: 0L
            val remoteRev = remoteMeta?.revision
            val lastRev = syncMeta.getCalendarRevision()
            val localDirty = syncMeta.isCalendarDirty() || localMaxUpdated > lastSyncedAt || (localRecords.isNotEmpty() && remoteMeta == null)
            val remoteChanged = remoteMeta != null &&
                (duplicates.isNotEmpty() || SyncMetadataStore.hasRemoteRevisionChanged(lastRev, remoteRev!!, fallbackChanged = remoteMeta.modifiedTimeMs > lastSyncedAt))

            // Skip completely when neither local nor remote calendar events changed.
            if (!localDirty && !remoteChanged) {
                if (remoteMeta != null && lastRev == null) {
                    syncMeta.setCalendarRevision(remoteRev)
                }
                return
            }

            var remoteRecords = emptyList<com.noteit.app.model.CalendarEventSyncRecord>()
            var primaryRecords = emptyList<com.noteit.app.model.CalendarEventSyncRecord>()
            for ((idx, item) in remoteMatches.withIndex()) {
                val raw = apiClient.downloadAndDecompressToString(token, item.id)
                val decoded = PlannerSerializer.json.decodeFromString<CalendarEventsPayload>(raw).events
                if (idx == 0) primaryRecords = decoded
                remoteRecords = if (remoteRecords.isEmpty()) decoded else PlannerEngine.mergeCalendarEvents(remoteRecords, decoded)
            }

            val snapshotGen = syncMeta.getCalendarDirtyGeneration()
            val freshLocalRecords = plannerRepository.getAllCalendarEventsIncludingDeleted().map {
                with(plannerRepository) { it.toSyncRecord() }
            }
            val effectiveLocalDirty = localDirty || syncMeta.isCalendarDirty() || freshLocalRecords != localRecords
            val merged = PlannerEngine.mergeCalendarEvents(freshLocalRecords, remoteRecords)
            val now = System.currentTimeMillis()
            checkpoint()
            val hasNewerLocalEvents = if (merged.isNotEmpty()) {
                plannerRepository.upsertSyncedCalendarEvents(merged)
            } else {
                false
            }

            val shouldUpload = merged.isNotEmpty() && (effectiveLocalDirty || remoteMeta == null || duplicates.isNotEmpty() || merged != primaryRecords)
            if (shouldUpload) {
                checkpoint()
                val payload = CalendarEventsPayload(updatedAt = now, events = merged)
                val compressed = GzipCodec.compress(
                    PlannerSerializer.json.encodeToString(payload).toByteArray(Charsets.UTF_8)
                )
                val uploaded = try {
                    apiClient.uploadAppDataFile(
                        token = token,
                        existingFileId = remoteMeta?.id,
                        name = DriveSyncPlanner.CALENDAR_EVENTS_GZ_FILE,
                        mimeType = MIME_GZIP,
                        bytes = compressed,
                        appProperties = mapOf(
                            "noteit_id" to "account-calendar-events",
                            "noteit_kind" to DriveSyncPlanner.KIND_CALENDAR_EVENTS
                        ),
                        expectedRevision = remoteMeta?.revision
                    )
                } catch (e: DriveRevisionConflictException) {
                    if (attempt < 2) {
                        appDataItems = apiClient.listAppDataFiles(token)
                        continue
                    }
                    throw e
                }
                syncMeta.setCalendarRevision(uploaded.revision)
                if (hasNewerLocalEvents) {
                    syncMeta.markCalendarDirty()
                } else {
                    syncMeta.clearCalendarDirtyIfUnchanged(snapshotGen)
                }
                prefsRepo.setCalendarEventsLastSyncedAt(maxOf(now, uploaded.modifiedTimeMs))
                duplicates.forEach { dup ->
                    checkpoint()
                    runCatching { apiClient.deleteFilePermanently(token, dup.id) }
                }
            } else if (remoteMeta != null) {
                syncMeta.setCalendarRevision(remoteRev)
                if (hasNewerLocalEvents) {
                    syncMeta.markCalendarDirty()
                } else {
                    syncMeta.clearCalendarDirtyIfUnchanged(snapshotGen)
                }
                prefsRepo.setCalendarEventsLastSyncedAt(maxOf(now, remoteMeta.modifiedTimeMs))
            }
            return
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

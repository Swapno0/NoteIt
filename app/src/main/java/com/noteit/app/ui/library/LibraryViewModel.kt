package com.noteit.app.ui.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.local.isHiddenFromHome
import com.noteit.app.data.preferences.SidebarPreferences
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.DatabaseStarterTemplate
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PaperTemplate
import com.noteit.app.pdf.BatchExportDestination
import com.noteit.app.pdf.BatchExportNaming
import com.noteit.app.pdf.BatchExportProgress
import com.noteit.app.pdf.BatchFileExporter
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.pdf.PdfImportResult
import com.noteit.app.sync.SyncUiState
import com.noteit.app.update.UpdateCheckState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

enum class LibraryFilter(val label: String) {
    HOME("Home"),
    ALL_NOTES("All Notes"),
    FAVORITES("Favorites"),
    RECENT("Recent"),
    PDFS("PDFs"),
    TRASH("Trash")
}

internal fun effectiveFolderIdForItem(folderId: String?, activeFolderIds: Set<String>): String? =
    folderId?.takeIf { it in activeFolderIds }

enum class SortOption(val label: String) {
    UPDATED("Recently Modified"),
    OPENED("Recently Opened"),
    TITLE("Title A–Z"),
    PAGES("Page Count");

    companion object {
        fun fromStoredName(raw: String?): SortOption =
            raw?.let { runCatching { valueOf(it) }.getOrNull() } ?: UPDATED
    }
}

data class LibraryUiState(
    val filter: LibraryFilter = LibraryFilter.HOME,
    val selectedFolderId: String? = null,
    val searchQuery: String = "",
    val sortOption: SortOption = SortOption.UPDATED,
    val isGridView: Boolean = true,
    val folders: List<FolderEntity> = emptyList(),
    val childFolders: List<FolderEntity> = emptyList(),
    val breadcrumbs: List<FolderEntity> = emptyList(),
    val databases: List<UserDatabaseEntity> = emptyList(),
    val childDatabases: List<UserDatabaseEntity> = emptyList(),
    val notebooks: List<NotebookEntity> = emptyList(),
    val allNotebooks: List<NotebookEntity> = emptyList(),
    val trashCount: Int = 0,
    val hasOfflineEdits: Boolean = false,
    val homeCount: Int = 0,
    val allCount: Int = 0,
    val favCount: Int = 0,
    val pdfCount: Int = 0,
    val preferences: UserPreferences = UserPreferences(),
    val syncState: SyncUiState = SyncUiState(),
    val statusMessage: String? = null,
    val todayEpochDay: Long = java.time.LocalDate.now().toEpochDay()
)

class LibraryViewModel(private val container: AppContainer) : ViewModel() {

    private val repo = container.noteRepository
    private val prefsRepo = container.preferencesRepository
    private val syncManager = container.driveSyncManager

    private val _filter = MutableStateFlow(LibraryFilter.HOME)
    private val _selectedFolderId = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")
    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()
    private val _batchExportProgress = MutableStateFlow<BatchExportProgress?>(null)
    val batchExportProgress: StateFlow<BatchExportProgress?> = _batchExportProgress.asStateFlow()
    private var batchExportJob: Job? = null
    val updateState: StateFlow<UpdateCheckState> = container.appUpdateManager.state

    init {
        viewModelScope.launch {
            container.appUpdateManager.checkForUpdates(silentIfNoRelease = true)
        }
    }

    private val plannerRepo = container.plannerRepository
    private val library = prefsRepo.library
    private val sortOptionFlow = library.sortOptionName.map(SortOption::fromStoredName)
    val sidebar = library.sidebar.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SidebarPreferences())

    fun toggleSidebar() {
        viewModelScope.launch { library.toggleSidebar() }
    }

    fun setHiddenSidebarItems(items: Set<String>) {
        viewModelScope.launch { library.setHidden(items) }
    }

    fun reorderFolder(parentId: String?, from: String, to: String) {
        val siblings = uiState.value.folders.filter { it.parentFolderId == parentId }
        val ids = reorderedIds(siblings, from, to) ?: return
        viewModelScope.launch {
            library.reorder(parentId, ids)
            syncManager.markFoldersDirty()
            syncManager.requestDebouncedSync()
        }
    }

    fun moveAndReorderFolder(folderId: String, targetParentId: String?, insertIndex: Int?) {
        val allFolders = uiState.value.folders
        val folder = allFolders.firstOrNull { it.id == folderId } ?: return
        if (!NoteRepository.canMoveFolder(folderId, targetParentId, allFolders)) return
        val newIds = computeDroppedSiblingIds(allFolders, folderId, targetParentId, insertIndex)
        val oldIds = allFolders.filter { it.parentFolderId == targetParentId }.map { it.id }
        if (folder.parentFolderId == targetParentId && newIds == oldIds) return
        viewModelScope.launch {
            if (folder.parentFolderId != targetParentId) {
                if (!repo.moveFolderToFolder(folderId, targetParentId)) return@launch
                val remainingOldSiblings = allFolders
                    .filter { it.parentFolderId == folder.parentFolderId && it.id != folderId }
                    .map { it.id }
                library.reorder(folder.parentFolderId, remainingOldSiblings)
            }
            library.reorder(targetParentId, newIds)
            syncManager.markFoldersDirty()
            syncManager.requestDebouncedSync()
        }
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        combine(_filter, _selectedFolderId, _searchQuery, sortOptionFlow, library.gridView) { f, fid, q, s, g ->
            FilterParams(f, fid, q, s, g)
        },
        combine(repo.observeFolders(), library.orders, ::orderedFolders).flowOn(Dispatchers.Default),
        repo.observeNotebooks(),
        repo.observeTrash(),
        plannerRepo.observeDatabases(),
        prefsRepo.preferencesFlow,
        syncManager.uiState,
        container.todayEpochDay
    ) { arr ->
        val params = arr[0] as FilterParams
        @Suppress("UNCHECKED_CAST")
        val allFolders = arr[1] as List<FolderEntity>
        @Suppress("UNCHECKED_CAST")
        val allNotebooks = arr[2] as List<NotebookEntity>
        @Suppress("UNCHECKED_CAST")
        val trash = arr[3] as List<NotebookEntity>
        @Suppress("UNCHECKED_CAST")
        val databases = arr[4] as List<UserDatabaseEntity>
        val prefs = arr[5] as UserPreferences
        val syncState = arr[6] as SyncUiState
        val todayEpochDay = arr[7] as Long

        val folderMap = allFolders.associateBy { it.id }
        val effectiveFolderId = params.folderId?.takeIf { it in folderMap }
        val breadcrumbs = buildBreadcrumbs(effectiveFolderId, folderMap)

        val childFolders = if (params.filter == LibraryFilter.HOME && params.query.isBlank()) {
            allFolders.filter { effectiveFolderIdForItem(it.parentFolderId, folderMap.keys) == effectiveFolderId }
        } else emptyList()

        val source = when (params.filter) {
            LibraryFilter.TRASH -> trash
            LibraryFilter.FAVORITES -> allNotebooks.filter { it.isFavorite }
            LibraryFilter.PDFS -> allNotebooks.filter { it.pdfFileName != null }
            LibraryFilter.RECENT -> allNotebooks.sortedByDescending { it.lastOpenedAt }.take(20)
            LibraryFilter.ALL_NOTES -> allNotebooks
            LibraryFilter.HOME -> {
                if (effectiveFolderId != null) {
                    allNotebooks.filter { it.folderId == effectiveFolderId && !it.isDatabaseNotebook }
                } else if (params.query.isNotBlank()) {
                    allNotebooks
                } else {
                    allNotebooks.filter { effectiveFolderIdForItem(it.folderId, folderMap.keys) == null && !it.isHiddenFromHome() }
                }
            }
        }

        val filtered = if (params.query.isNotBlank()) {
            val q = params.query.trim().lowercase()
            source.filter { it.title.lowercase().contains(q) }
        } else source

        val sorted = when (params.sort) {
            SortOption.UPDATED -> filtered.sortedByDescending { it.updatedAt }
            SortOption.OPENED -> filtered.sortedByDescending { it.lastOpenedAt }
            SortOption.TITLE -> filtered.sortedBy { it.title.lowercase() }
            SortOption.PAGES -> filtered.sortedByDescending { it.pageCount }
        }

        LibraryUiState(
            filter = params.filter,
            selectedFolderId = effectiveFolderId,
            searchQuery = params.query,
            sortOption = params.sort,
            isGridView = params.isGrid,
            folders = allFolders,
            childFolders = childFolders,
            breadcrumbs = breadcrumbs,
            databases = databases,
            childDatabases = if (params.filter == LibraryFilter.HOME) {
                databases.filter { database ->
                    val folder = database.folderId?.takeIf { it in folderMap }
                    (folder == effectiveFolderId || (effectiveFolderId == null && params.query.isNotBlank())) &&
                        database.name.contains(params.query.trim(), ignoreCase = true)
                }
            } else emptyList(),
            notebooks = sorted,
            allNotebooks = allNotebooks,
            trashCount = trash.size,
            hasOfflineEdits = trash.any { it.syncStatus == NoteRepository.RECOVERY },
            homeCount = allNotebooks.count { effectiveFolderIdForItem(it.folderId, folderMap.keys) == null && !it.isHiddenFromHome() },
            allCount = allNotebooks.size,
            favCount = allNotebooks.count { it.isFavorite },
            pdfCount = allNotebooks.count { it.pdfFileName != null },
            preferences = prefs,
            syncState = syncState,
            todayEpochDay = todayEpochDay
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryUiState())

    private data class FilterParams(
        val filter: LibraryFilter,
        val folderId: String?,
        val query: String,
        val sort: SortOption,
        val isGrid: Boolean
    )

    private fun buildBreadcrumbs(folderId: String?, map: Map<String, FolderEntity>): List<FolderEntity> {
        val list = mutableListOf<FolderEntity>()
        var currId = folderId
        val visited = mutableSetOf<String>()
        while (currId != null && visited.add(currId)) {
            val f = map[currId] ?: break
            list.add(f)
            currId = f.parentFolderId
        }
        return list.reversed()
    }

    fun selectFilter(filter: LibraryFilter) {
        _filter.value = filter
        _selectedFolderId.value = null
    }

    fun selectFolder(folderId: String?) {
        _filter.value = LibraryFilter.HOME
        _selectedFolderId.value = folderId
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortOption(option: SortOption) {
        viewModelScope.launch { library.setSortOptionName(option.name) }
    }

    fun toggleViewMode() {
        viewModelScope.launch { library.toggleGridView() }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun createFolder(name: String, colorHex: String, parentFolderId: String? = _selectedFolderId.value) {
        viewModelScope.launch {
            repo.createFolder(name, parentFolderId, colorHex)
            _statusMessage.value = "Folder created"
        }
    }

    fun setSavedColor(color: Long, saved: Boolean) {
        viewModelScope.launch { prefsRepo.setInkColorSaved(color, saved) }
    }

    fun updateFolderAppearance(folderId: String, newName: String, color: String) {
        viewModelScope.launch {
            repo.updateFolderAppearance(folderId, newName, color)
        }
    }

    fun moveFolder(folderId: String, targetParentId: String?) {
        viewModelScope.launch {
            val moved = repo.moveFolderToFolder(folderId, targetParentId)
            _statusMessage.value = if (moved) "Folder moved" else "Cannot move folder there"
        }
    }

    fun moveSelectedItems(
        notebookIds: Set<String>,
        folderIds: Set<String>,
        targetFolderId: String?
    ) {
        if (notebookIds.isEmpty() && folderIds.isEmpty()) return
        viewModelScope.launch {
            val nbById = uiState.value.allNotebooks.associateBy { it.id }
            var movedCount = 0
            var skippedDbCount = 0
            for (id in notebookIds) {
                val nb = nbById[id]
                if (nb?.isDatabaseNotebook == true) {
                    skippedDbCount++
                    continue
                }
                repo.moveNotebookToFolder(id, targetFolderId)
                movedCount++
            }
            for (id in folderIds) {
                if (repo.moveFolderToFolder(id, targetFolderId)) {
                    movedCount++
                }
            }
            _statusMessage.value = when {
                movedCount > 0 && skippedDbCount > 0 ->
                    "Moved $movedCount item(s) ($skippedDbCount database note(s) kept in database)"
                movedCount > 0 ->
                    "Moved $movedCount item(s)"
                skippedDbCount > 0 ->
                    "Database notes cannot be moved into folders"
                else ->
                    "No items moved"
            }
        }
    }

    fun trashSelectedItems(notebookIds: Set<String>, folderIds: Set<String>) {
        if (notebookIds.isEmpty() && folderIds.isEmpty()) return
        viewModelScope.launch {
            // Trash selected notebooks FIRST so selected notes inside a selected folder stay in Trash
            // instead of being rescued to Home when the folder is removed.
            notebookIds.forEach { repo.moveToTrash(it) }
            folderIds.forEach { folderId ->
                if (_selectedFolderId.value == folderId) _selectedFolderId.value = null
                repo.deleteFolder(folderId)
            }
            val parts = mutableListOf<String>()
            if (notebookIds.isNotEmpty()) parts.add("${notebookIds.size} note(s) moved to Trash")
            if (folderIds.isNotEmpty()) parts.add("${folderIds.size} folder(s) removed")
            _statusMessage.value = parts.joinToString(", ")
        }
    }

    fun setFavoriteForNotebooks(notebookIds: Set<String>, favorite: Boolean) {
        if (notebookIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.setFavorite(it, favorite) }
            _statusMessage.value = if (favorite) {
                "Added ${notebookIds.size} note(s) to Favorites"
            } else {
                "Removed ${notebookIds.size} note(s) from Favorites"
            }
        }
    }

    fun duplicateNotebooks(notebookIds: Set<String>) {
        if (notebookIds.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            notebookIds.forEach { id ->
                if (repo.duplicateNotebook(id) != null) count++
            }
            if (count > 0) _statusMessage.value = "Duplicated $count note(s)"
        }
    }

    fun restoreSelectedFromTrash(notebookIds: Set<String>) {
        if (notebookIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.restoreFromTrash(it) }
            _statusMessage.value = "Restored ${notebookIds.size} note(s)"
        }
    }

    fun deleteSelectedPermanently(notebookIds: Set<String>) {
        if (notebookIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.deletePermanently(it, keepCloudTombstone = true) }
            _statusMessage.value = "Deleted ${notebookIds.size} note(s) permanently"
        }
    }

    fun deleteFolder(folderId: String) {
        viewModelScope.launch {
            if (_selectedFolderId.value == folderId) _selectedFolderId.value = null
            repo.deleteFolder(folderId)
            _statusMessage.value = "Folder removed (notes moved to root)"
        }
    }

    fun createDatabase(
        name: String,
        icon: String,
        colorHex: String,
        template: DatabaseStarterTemplate,
        folderId: String?,
        onCreated: (String) -> Unit
    ) {
        viewModelScope.launch {
            val db = plannerRepo.createDatabase(name, icon, colorHex, template, folderId)
            onCreated(db.id)
        }
    }

    fun moveDatabase(id: String, folderId: String?) {
        viewModelScope.launch { plannerRepo.moveDatabase(id, folderId) }
    }

    fun updateDatabaseAppearance(id: String, name: String, icon: String, colorHex: String) {
        viewModelScope.launch {
            plannerRepo.updateDatabaseAppearance(id, name, icon, colorHex)
        }
    }

    fun toggleDatabaseShowInCalendar(id: String, currentShow: Boolean) {
        viewModelScope.launch {
            plannerRepo.setDatabaseShowInCalendar(id, !currentShow)
        }
    }

    fun deleteDatabase(id: String) {
        viewModelScope.launch {
            plannerRepo.deleteDatabase(id)
            _statusMessage.value = "Database deleted"
        }
    }

    fun createNotebook(
        title: String,
        coverColorHex: String,
        coverStyle: CoverStyle,
        template: PaperTemplate,
        paperColorHex: String,
        isLandscape: Boolean,
        pageCount: Int,
        notionStarter: NotionPageTemplate? = null,
        onCreated: (String) -> Unit
    ) {
        viewModelScope.launch {
            val nb = repo.createNotebook(
                title = title,
                folderId = _selectedFolderId.value,
                coverColorHex = coverColorHex,
                coverStyle = coverStyle,
                template = template,
                paperColorHex = paperColorHex,
                widthPt = if (isLandscape) PageSizes.A4_LANDSCAPE_WIDTH else PageSizes.A4_WIDTH,
                heightPt = if (isLandscape) PageSizes.A4_LANDSCAPE_HEIGHT else PageSizes.A4_HEIGHT,
                initialPageCount = pageCount,
                notionStarter = notionStarter
            )
            onCreated(nb.id)
        }
    }

    fun importPdf(uri: Uri, onImported: (String) -> Unit) {
        viewModelScope.launch {
            _statusMessage.value = "Importing PDF…"
            when (val result = container.pdfImportManager.importPdf(uri, _selectedFolderId.value)) {
                is PdfImportResult.Success -> {
                    val nb = result.value
                    _statusMessage.value = "Imported \"${nb.title}\" (${nb.pageCount} pages)"
                    onImported(nb.id)
                }
                is PdfImportResult.Failure -> {
                    _statusMessage.value = result.errorMessage
                }
            }
        }
    }

    fun toggleFavorite(notebook: NotebookEntity) {
        viewModelScope.launch {
            repo.setFavorite(notebook.id, !notebook.isFavorite)
        }
    }

    fun updateNotebookAppearance(id: String, title: String, color: String) {
        viewModelScope.launch {
            repo.updateNotebookAppearance(id, title, color)
        }
    }

    fun moveNotebook(id: String, folderId: String?) {
        viewModelScope.launch {
            repo.moveNotebookToFolder(id, folderId)
            _statusMessage.value = "Notebook moved"
        }
    }

    fun duplicateNotebook(id: String) {
        viewModelScope.launch {
            repo.duplicateNotebook(id)
            _statusMessage.value = "Notebook duplicated"
        }
    }

    fun moveToTrash(id: String) {
        viewModelScope.launch {
            repo.moveToTrash(id)
            _statusMessage.value = "Moved to Trash"
        }
    }

    fun restoreFromTrash(id: String) {
        viewModelScope.launch {
            repo.restoreFromTrash(id)
            _statusMessage.value = "Restored from Trash"
        }
    }

    fun deletePermanently(id: String) {
        viewModelScope.launch {
            repo.deletePermanently(id, keepCloudTombstone = true)
            _statusMessage.value = "Deleted permanently"
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            repo.emptyTrash()
            _statusMessage.value = "Trash emptied"
        }
    }

    fun exportPdfToCache(notebookId: String, onReady: (File) -> Unit) {
        viewModelScope.launch {
            val nb = repo.getNotebookById(notebookId) ?: return@launch
            val pages = repo.getPages(notebookId)
            val file = container.pdfExportManager.exportToCacheFile(nb, pages)
            if (file != null) onReady(file) else _statusMessage.value = "PDF export failed"
        }
    }

    fun saveNotebookPdfToUri(notebookId: String, uri: Uri) {
        viewModelScope.launch {
            _statusMessage.value = "Saving PDF…"
            val nb = repo.getNotebookById(notebookId)
            if (nb == null) {
                _statusMessage.value = "Could not save PDF"
                return@launch
            }
            val pages = repo.getPages(notebookId)
            val ok = container.pdfExportManager.exportToUri(nb, pages, uri)
            _statusMessage.value = if (ok) "Saved as PDF" else "Could not save PDF"
        }
    }

    fun cancelBatchExport() {
        batchExportJob?.cancel()
    }

    fun downloadNotebooksPdfToDownloads(notebookIds: List<String>) {
        startBatchPdfExport(notebookIds, BatchExportDestination.DOWNLOADS, treeUri = null)
    }

    fun downloadNotebooksPdfToTree(notebookIds: List<String>, treeUri: Uri) {
        startBatchPdfExport(notebookIds, BatchExportDestination.FOLDER, treeUri = treeUri)
    }

    private fun startBatchPdfExport(
        notebookIds: List<String>,
        destination: BatchExportDestination,
        treeUri: Uri?
    ) {
        if (notebookIds.isEmpty()) return
        if (batchExportJob?.isActive == true) {
            _statusMessage.value = "PDF download already in progress"
            return
        }
        val orderedIds = notebookIds.distinct()
        batchExportJob = viewModelScope.launch {
            val usedNames = HashSet<String>()
            var succeeded = 0
            var cancelled = false
            try {
                for ((index, id) in orderedIds.withIndex()) {
                    ensureActive()
                    val nb = repo.getNotebookById(id) ?: continue
                    val displayTitle = nb.title.ifBlank { "Untitled" }
                    _batchExportProgress.value = BatchExportProgress(
                        completed = index,
                        total = orderedIds.size,
                        currentTitle = displayTitle,
                        formatLabel = "PDF"
                    )
                    val pages = repo.getPages(id)
                    val suggested = PdfExportManager.suggestedPdfFileName(nb.title, fallback = "note")
                    val fileName = BatchExportNaming.uniqueFileName(suggested, usedNames)
                    val ok = when (destination) {
                        BatchExportDestination.DOWNLOADS ->
                            BatchFileExporter.writeToDownloadsSubfolder(
                                context = container.appContext,
                                fileName = fileName,
                                mimeType = "application/pdf"
                            ) { out ->
                                container.pdfExportManager.exportToStream(nb, pages, out, canContinue = { isActive })
                            }
                        BatchExportDestination.FOLDER -> {
                            val targetTree = treeUri ?: continue
                            BatchFileExporter.writeToTreeUri(
                                context = container.appContext,
                                treeUri = targetTree,
                                fileName = fileName,
                                mimeType = "application/pdf"
                            ) { out ->
                                container.pdfExportManager.exportToStream(nb, pages, out, canContinue = { isActive })
                            }
                        }
                    }
                    if (ok) succeeded++
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                _batchExportProgress.value = null
                _statusMessage.value = BatchExportNaming.formatSummary(
                    succeeded = succeeded,
                    total = orderedIds.size,
                    formatLabel = "PDF",
                    destination = destination,
                    cancelled = cancelled
                )
            }
        }
    }

    fun syncNow() {
        syncManager.startManualSync()
    }
}

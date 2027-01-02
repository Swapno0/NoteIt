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
import com.noteit.app.data.repository.UnifiedFolderMigrator
import com.noteit.app.documents.DocumentIndexSnapshot
import com.noteit.app.documents.DocumentSummary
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
import java.util.UUID

sealed interface LibraryShelfEntry {
    val key: String
    val id: String
    val title: String
    val updatedAt: Long
    val sortOpenedAt: Long

    data class NotebookEntry(val notebook: NotebookEntity) : LibraryShelfEntry {
        override val key: String get() = "nb-${notebook.id}"
        override val id: String get() = notebook.id
        override val title: String get() = notebook.title
        override val updatedAt: Long get() = notebook.updatedAt
        override val sortOpenedAt: Long get() = notebook.lastOpenedAt
    }

    data class DocumentEntry(val document: DocumentSummary) : LibraryShelfEntry {
        override val key: String get() = "doc-${document.id}"
        override val id: String get() = document.id
        override val title: String get() = document.title.ifBlank { "Untitled document" }
        override val updatedAt: Long get() = document.updatedAt
        override val sortOpenedAt: Long get() = document.updatedAt
    }
}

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
    val documents: List<DocumentSummary> = emptyList(),
    val allDocuments: List<DocumentSummary> = emptyList(),
    val trashedDocuments: List<DocumentSummary> = emptyList(),
    val shelfEntries: List<LibraryShelfEntry> = emptyList(),
    val docIndex: DocumentIndexSnapshot = DocumentIndexSnapshot.EMPTY,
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
    private val documentStore = container.documentStore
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
        viewModelScope.launch {
            runCatching { documentStore.refresh() }
            runCatching {
                UnifiedFolderMigrator.migrateIfNeeded(repo, prefsRepo, container.documentFolderStore)
            }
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

    private data class DocumentFeed(
        val summaries: List<DocumentSummary>,
        val index: DocumentIndexSnapshot
    )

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
        container.todayEpochDay,
        combine(documentStore.summaries, documentStore.index, ::DocumentFeed)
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
        val docFeed = arr[8] as DocumentFeed

        val activeDocs = docFeed.summaries.filterNot { it.deleted }
        val trashedDocs = docFeed.summaries.filter { it.deleted }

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

        val docSource = when (params.filter) {
            LibraryFilter.TRASH -> trashedDocs
            LibraryFilter.FAVORITES -> activeDocs.filter { it.favorite }
            LibraryFilter.PDFS -> emptyList()
            LibraryFilter.RECENT -> activeDocs.sortedByDescending { it.updatedAt }.take(20)
            LibraryFilter.ALL_NOTES -> activeDocs
            LibraryFilter.HOME -> {
                if (effectiveFolderId != null) {
                    activeDocs.filter { it.folderId == effectiveFolderId }
                } else if (params.query.isNotBlank()) {
                    activeDocs
                } else {
                    activeDocs.filter { effectiveFolderIdForItem(it.folderId, folderMap.keys) == null }
                }
            }
        }

        val queryLower = params.query.trim().lowercase()
        val filtered = if (queryLower.isNotEmpty()) {
            source.filter { it.title.lowercase().contains(queryLower) }
        } else source

        val filteredDocs = if (queryLower.isNotEmpty()) {
            docSource.filter { doc ->
                doc.title.lowercase().contains(queryLower) ||
                    doc.tags.any { it.lowercase().contains(queryLower) }
            }
        } else docSource

        val sorted = when (params.sort) {
            SortOption.UPDATED -> filtered.sortedByDescending { it.updatedAt }
            SortOption.OPENED -> filtered.sortedByDescending { it.lastOpenedAt }
            SortOption.TITLE -> filtered.sortedBy { it.title.lowercase() }
            SortOption.PAGES -> filtered.sortedByDescending { it.pageCount }
        }

        val sortedDocs = when (params.sort) {
            SortOption.UPDATED, SortOption.OPENED, SortOption.PAGES ->
                filteredDocs.sortedByDescending { it.updatedAt }
            SortOption.TITLE ->
                filteredDocs.sortedBy { it.title.ifBlank { "Untitled document" }.lowercase() }
        }

        val combinedRaw: List<LibraryShelfEntry> =
            sorted.map { LibraryShelfEntry.NotebookEntry(it) } +
                sortedDocs.map { LibraryShelfEntry.DocumentEntry(it) }

        val shelfEntries = when (params.sort) {
            SortOption.UPDATED -> combinedRaw.sortedByDescending { it.updatedAt }
            SortOption.OPENED -> combinedRaw.sortedByDescending { it.sortOpenedAt }
            SortOption.TITLE -> combinedRaw.sortedBy { it.title.lowercase() }
            SortOption.PAGES -> combinedRaw
        }.let { list ->
            if (params.filter == LibraryFilter.RECENT) list.take(20) else list
        }

        val homeNotebookCount = allNotebooks.count {
            effectiveFolderIdForItem(it.folderId, folderMap.keys) == null && !it.isHiddenFromHome()
        }
        val homeDocCount = activeDocs.count {
            effectiveFolderIdForItem(it.folderId, folderMap.keys) == null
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
            documents = sortedDocs,
            allDocuments = activeDocs,
            trashedDocuments = trashedDocs,
            shelfEntries = shelfEntries,
            docIndex = docFeed.index,
            trashCount = trash.size + trashedDocs.size,
            hasOfflineEdits = trash.any { it.syncStatus == NoteRepository.RECOVERY },
            homeCount = homeNotebookCount + homeDocCount,
            allCount = allNotebooks.size + activeDocs.size,
            favCount = allNotebooks.count { it.isFavorite } + activeDocs.count { it.favorite },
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
        targetFolderId: String?,
        documentIds: Set<String> = emptySet()
    ) {
        if (notebookIds.isEmpty() && folderIds.isEmpty() && documentIds.isEmpty()) return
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
            if (documentIds.isNotEmpty()) {
                movedCount += documentStore.moveDocuments(documentIds, targetFolderId)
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

    fun trashSelectedItems(
        notebookIds: Set<String>,
        folderIds: Set<String>,
        documentIds: Set<String> = emptySet()
    ) {
        if (notebookIds.isEmpty() && folderIds.isEmpty() && documentIds.isEmpty()) return
        viewModelScope.launch {
            // Trash selected notebooks and documents FIRST so items inside a selected folder stay in Trash
            // instead of being rescued to Home when the folder is removed.
            notebookIds.forEach { repo.moveToTrash(it) }
            if (documentIds.isNotEmpty()) {
                documentIds.forEach { container.tabsManager.closeTab(it) }
                documentStore.deleteDocuments(documentIds)
            }
            folderIds.forEach { folderId ->
                if (_selectedFolderId.value == folderId) _selectedFolderId.value = null
                repo.deleteFolder(folderId)
            }
            val parts = mutableListOf<String>()
            if (notebookIds.isNotEmpty()) parts.add("${notebookIds.size} note(s) moved to Trash")
            if (documentIds.isNotEmpty()) parts.add("${documentIds.size} document(s) moved to Trash")
            if (folderIds.isNotEmpty()) parts.add("${folderIds.size} folder(s) removed")
            _statusMessage.value = parts.joinToString(", ")
        }
    }

    fun setFavoriteForNotebooks(notebookIds: Set<String>, favorite: Boolean) {
        setFavoriteForSelected(notebookIds, emptySet(), favorite)
    }

    fun setFavoriteForSelected(
        notebookIds: Set<String>,
        documentIds: Set<String>,
        favorite: Boolean
    ) {
        if (notebookIds.isEmpty() && documentIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.setFavorite(it, favorite) }
            for (docId in documentIds) {
                documentStore.updateDocument(docId) { existing ->
                    if (existing.favorite == favorite) null
                    else existing.copy(
                        favorite = favorite,
                        revision = UUID.randomUUID().toString(),
                        updatedAt = System.currentTimeMillis()
                    )
                }
            }
            val total = notebookIds.size + documentIds.size
            _statusMessage.value = if (favorite) {
                "Added $total item(s) to Favorites"
            } else {
                "Removed $total item(s) from Favorites"
            }
        }
    }

    fun duplicateNotebooks(notebookIds: Set<String>) {
        duplicateSelected(notebookIds, emptySet())
    }

    fun duplicateSelected(notebookIds: Set<String>, documentIds: Set<String>) {
        if (notebookIds.isEmpty() && documentIds.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            notebookIds.forEach { id ->
                if (repo.duplicateNotebook(id) != null) count++
            }
            documentIds.forEach { id ->
                if (runCatching { documentStore.duplicateDocument(id) }.isSuccess) count++
            }
            if (count > 0) _statusMessage.value = "Duplicated $count item(s)"
        }
    }

    fun restoreSelectedFromTrash(notebookIds: Set<String>, documentIds: Set<String> = emptySet()) {
        if (notebookIds.isEmpty() && documentIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.restoreFromTrash(it) }
            val validFolderIds = uiState.value.folders.mapTo(HashSet()) { it.id }
            documentIds.forEach { runCatching { documentStore.restoreDocument(it, validFolderIds) } }
            val total = notebookIds.size + documentIds.size
            _statusMessage.value = "Restored $total item(s)"
        }
    }

    fun deleteSelectedPermanently(notebookIds: Set<String>, documentIds: Set<String> = emptySet()) {
        if (notebookIds.isEmpty() && documentIds.isEmpty()) return
        viewModelScope.launch {
            notebookIds.forEach { repo.deletePermanently(it, keepCloudTombstone = true) }
            documentIds.forEach {
                container.tabsManager.closeTab(it)
                runCatching { documentStore.deleteDocumentPermanently(it) }
            }
            val total = notebookIds.size + documentIds.size
            _statusMessage.value = "Deleted $total item(s) permanently"
        }
    }

    // --- Unified Document Actions ---

    fun createDocument(
        title: String = "Untitled document",
        folderId: String? = _selectedFolderId.value,
        onCreated: (String) -> Unit
    ) {
        viewModelScope.launch {
            runCatching { documentStore.createDocument(folderId = folderId, title = title) }
                .onSuccess { onCreated(it.id) }
                .onFailure { _statusMessage.value = "Could not create document" }
        }
    }

    fun importMarkdown(uri: Uri, onImported: (String) -> Unit) {
        viewModelScope.launch {
            _statusMessage.value = "Importing Markdown…"
            val titleToId = documentStore.summaries.value
                .filterNot { it.deleted }
                .associate { it.title.trim().lowercase() to it.id }
            val imported = container.documentMarkdownImporter.importFromUri(
                uri = uri,
                folderId = _selectedFolderId.value,
                titleToDocId = titleToId,
                attachmentExists = { name ->
                    runCatching { documentStore.attachment(name).let { it.isFile && it.length() > 0L } }.getOrDefault(false)
                }
            )
            if (imported == null) {
                _statusMessage.value = "Could not import Markdown file"
                return@launch
            }
            runCatching { documentStore.save(imported) }
                .onSuccess {
                    _statusMessage.value = "Imported \"${imported.title}\""
                    onImported(imported.id)
                }
                .onFailure { _statusMessage.value = "Could not save imported document" }
        }
    }

    fun toggleDocumentFavorite(docId: String) {
        viewModelScope.launch {
            runCatching { documentStore.toggleFavorite(docId) }
                .onFailure { _statusMessage.value = "Could not update favorite" }
        }
    }

    fun updateDocumentAppearance(docId: String, title: String, coverColor: String) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        viewModelScope.launch {
            documentStore.updateDocument(docId) { existing ->
                existing.copy(
                    title = cleanTitle,
                    coverColor = coverColor,
                    revision = UUID.randomUUID().toString(),
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun moveDocument(docId: String, folderId: String?) {
        viewModelScope.launch {
            runCatching { documentStore.moveDocument(docId, folderId) }
                .onSuccess { _statusMessage.value = "Document moved" }
                .onFailure { _statusMessage.value = "Could not move document" }
        }
    }

    fun duplicateDocument(docId: String) {
        viewModelScope.launch {
            runCatching { documentStore.duplicateDocument(docId) }
                .onSuccess { _statusMessage.value = "Document duplicated" }
                .onFailure { _statusMessage.value = "Could not duplicate document" }
        }
    }

    fun moveDocumentToTrash(docId: String) {
        viewModelScope.launch {
            container.tabsManager.closeTab(docId)
            runCatching { documentStore.deleteDocument(docId) }
                .onSuccess { _statusMessage.value = "Moved to Trash" }
                .onFailure { _statusMessage.value = "Could not move document to Trash" }
        }
    }

    fun restoreDocumentFromTrash(docId: String) {
        viewModelScope.launch {
            val validFolderIds = uiState.value.folders.mapTo(HashSet()) { it.id }
            runCatching { documentStore.restoreDocument(docId, validFolderIds) }
                .onSuccess { _statusMessage.value = "Restored from Trash" }
                .onFailure { _statusMessage.value = "Could not restore document" }
        }
    }

    fun deleteDocumentPermanently(docId: String) {
        viewModelScope.launch {
            container.tabsManager.closeTab(docId)
            runCatching { documentStore.deleteDocumentPermanently(docId) }
                .onSuccess { _statusMessage.value = "Deleted permanently" }
                .onFailure { _statusMessage.value = "Could not delete document" }
        }
    }

    fun exportDocumentPdfToCache(docId: String, onReady: (File) -> Unit) {
        viewModelScope.launch {
            val doc = runCatching { documentStore.load(docId) }.getOrNull()
            val file = doc?.let { container.documentPdfExporter.exportToCacheFile(it) }
            if (file != null) onReady(file) else _statusMessage.value = "PDF export failed"
        }
    }

    fun saveDocumentPdfToUri(docId: String, uri: Uri) {
        viewModelScope.launch {
            _statusMessage.value = "Saving PDF…"
            val doc = runCatching { documentStore.load(docId) }.getOrNull()
            val ok = doc != null && container.documentPdfExporter.exportToUri(doc, uri)
            _statusMessage.value = if (ok) "Saved as PDF" else "Could not save PDF"
        }
    }

    fun exportDocumentMarkdownToCache(docId: String, onReady: (File) -> Unit) {
        viewModelScope.launch {
            val doc = runCatching { documentStore.load(docId) }.getOrNull()
            val file = doc?.let { container.documentMarkdownExporter.exportToCacheFile(it) }
            if (file != null) onReady(file) else _statusMessage.value = "Markdown export failed"
        }
    }

    fun saveDocumentMarkdownToUri(docId: String, uri: Uri) {
        viewModelScope.launch {
            _statusMessage.value = "Saving Markdown…"
            val doc = runCatching { documentStore.load(docId) }.getOrNull()
            val ok = doc != null && container.documentMarkdownExporter.exportToUri(doc, uri)
            _statusMessage.value = if (ok) "Saved as Markdown" else "Could not save Markdown"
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
            runCatching { documentStore.emptyTrash() }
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
        startBatchPdfExport(notebookIds, emptyList(), BatchExportDestination.DOWNLOADS, treeUri = null)
    }

    fun downloadNotebooksPdfToTree(notebookIds: List<String>, treeUri: Uri) {
        startBatchPdfExport(notebookIds, emptyList(), BatchExportDestination.FOLDER, treeUri = treeUri)
    }

    fun downloadSelectedPdfToDownloads(notebookIds: List<String>, documentIds: List<String>) {
        startBatchPdfExport(notebookIds, documentIds, BatchExportDestination.DOWNLOADS, treeUri = null)
    }

    fun downloadSelectedPdfToTree(notebookIds: List<String>, documentIds: List<String>, treeUri: Uri) {
        startBatchPdfExport(notebookIds, documentIds, BatchExportDestination.FOLDER, treeUri = treeUri)
    }

    private fun startBatchPdfExport(
        notebookIds: List<String>,
        documentIds: List<String>,
        destination: BatchExportDestination,
        treeUri: Uri?
    ) {
        val orderedNbIds = notebookIds.distinct()
        val orderedDocIds = documentIds.distinct()
        val totalCount = orderedNbIds.size + orderedDocIds.size
        if (totalCount == 0) return
        if (batchExportJob?.isActive == true) {
            _statusMessage.value = "PDF download already in progress"
            return
        }
        batchExportJob = viewModelScope.launch {
            val usedNames = HashSet<String>()
            var completed = 0
            var succeeded = 0
            var cancelled = false
            try {
                for (id in orderedNbIds) {
                    ensureActive()
                    val nb = repo.getNotebookById(id) ?: continue
                    val displayTitle = nb.title.ifBlank { "Untitled" }
                    _batchExportProgress.value = BatchExportProgress(
                        completed = completed,
                        total = totalCount,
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
                    completed++
                }
                for (docId in orderedDocIds) {
                    ensureActive()
                    val doc = runCatching { documentStore.load(docId) }.getOrNull() ?: continue
                    val displayTitle = doc.title.ifBlank { "Untitled document" }
                    _batchExportProgress.value = BatchExportProgress(
                        completed = completed,
                        total = totalCount,
                        currentTitle = displayTitle,
                        formatLabel = "PDF"
                    )
                    val suggested = PdfExportManager.suggestedPdfFileName(doc.title, fallback = "document")
                    val fileName = BatchExportNaming.uniqueFileName(suggested, usedNames)
                    val ok = when (destination) {
                        BatchExportDestination.DOWNLOADS ->
                            BatchFileExporter.writeToDownloadsSubfolder(
                                context = container.appContext,
                                fileName = fileName,
                                mimeType = "application/pdf"
                            ) { out ->
                                container.documentPdfExporter.exportToStream(doc, out)
                            }
                        BatchExportDestination.FOLDER -> {
                            val targetTree = treeUri ?: continue
                            BatchFileExporter.writeToTreeUri(
                                context = container.appContext,
                                treeUri = targetTree,
                                fileName = fileName,
                                mimeType = "application/pdf"
                            ) { out ->
                                container.documentPdfExporter.exportToStream(doc, out)
                            }
                        }
                    }
                    if (ok) succeeded++
                    completed++
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                _batchExportProgress.value = null
                _statusMessage.value = BatchExportNaming.formatSummary(
                    succeeded = succeeded,
                    total = totalCount,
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

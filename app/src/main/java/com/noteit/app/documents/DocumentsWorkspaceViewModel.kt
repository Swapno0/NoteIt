package com.noteit.app.documents

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DocumentSidebarMode(val label: String) {
    FILES("Files"),
    FAVORITES("Favorites"),
    TRASH("Trash")
}

enum class DocumentSortOption(val label: String) {
    MODIFIED("Modified"),
    TITLE("Title")
}

/**
 * Dedicated workspace ViewModel for the isolated Documents section.
 * Disposed when leaving Documents so no document body remains loaded and normal Drive sync resumes.
 */
class DocumentsWorkspaceViewModel(
    appContext: Context,
    val container: AppContainer
) : ViewModel() {
    val store: DocumentStore = container.documentStore
    val folderStore: DocumentFolderStore = container.documentFolderStore
    val tabsManager: DocumentTabsManager = container.documentTabsManager
    val documentVm: DocumentViewModel = DocumentViewModel(appContext, store)

    val documentAutoCorrectEnabled: StateFlow<Boolean> =
        container.preferencesRepository.preferencesFlow
            .map { it.documentAutoCorrectEnabled }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun setDocumentAutoCorrect(enabled: Boolean) {
        viewModelScope.launch {
            container.preferencesRepository.setDocumentAutoCorrectEnabled(enabled)
            showToast(if (enabled) "Autocorrect on" else "Autocorrect off")
        }
    }

    var sidebarMode by mutableStateOf(DocumentSidebarMode.FILES)
    var searchQuery by mutableStateOf("")
    var sortOption by mutableStateOf(DocumentSortOption.MODIFIED)
    var expandedFolderIds by mutableStateOf<Set<String>>(emptySet())
    var sidebarVisible by mutableStateOf(true)
    var activeDocId by mutableStateOf<String?>(null)
        private set
    var toastMessage by mutableStateOf<String?>(null)
        private set

    private val backStack = mutableListOf<String>()
    private val forwardStack = mutableListOf<String>()
    var canGoBack by mutableStateOf(false)
        private set
    var canGoForward by mutableStateOf(false)
        private set

    private var toastJob: Job? = null

    init {
        viewModelScope.launch {
            store.refresh()
            folderStore.refresh()
        }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        toastMessage = message
        toastJob = viewModelScope.launch {
            delay(2_400L)
            toastMessage = null
        }
    }

    fun openDocument(id: String, recordHistory: Boolean = true) {
        if (id == activeDocId && documentVm.document?.id == id) return
        val previous = activeDocId
        if (recordHistory && previous != null && previous != id) {
            backStack.add(previous)
            if (backStack.size > 30) backStack.removeAt(0)
            forwardStack.clear()
            syncHistoryFlags()
        }
        activeDocId = id
        tabsManager.openTab(id)
        container.driveSyncManager.setEditorActive(true)
        documentVm.open(id)
    }

    fun resumeOpenTabs() {
        val id = tabsManager.resumeDocId() ?: return
        openDocument(id)
    }

    fun closeDocumentView() {
        documentVm.leave()
        documentVm.showLibrary()
        activeDocId = null
        container.driveSyncManager.requestSyncAfterEditorExit()
    }

    fun closeTab(docId: String) {
        if (docId == activeDocId) {
            documentVm.leave()
        }
        val nextId = tabsManager.closeTab(docId)
        if (docId == activeDocId) {
            if (nextId == null) {
                documentVm.showLibrary()
                activeDocId = null
                container.driveSyncManager.requestSyncAfterEditorExit()
            } else {
                openDocument(nextId, recordHistory = false)
            }
        }
    }

    fun goBack() {
        if (backStack.isEmpty()) return
        val current = activeDocId
        val target = backStack.removeAt(backStack.lastIndex)
        if (current != null) forwardStack.add(current)
        syncHistoryFlags()
        openDocument(target, recordHistory = false)
    }

    fun goForward() {
        if (forwardStack.isEmpty()) return
        val current = activeDocId
        val target = forwardStack.removeAt(forwardStack.lastIndex)
        if (current != null) backStack.add(current)
        syncHistoryFlags()
        openDocument(target, recordHistory = false)
    }

    private fun syncHistoryFlags() {
        canGoBack = backStack.isNotEmpty()
        canGoForward = forwardStack.isNotEmpty()
    }

    fun toggleFolderExpanded(folderId: String) {
        expandedFolderIds = if (folderId in expandedFolderIds) {
            expandedFolderIds - folderId
        } else {
            expandedFolderIds + folderId
        }
    }

    fun expandOrCollapseAll(allFolderIds: Set<String>) {
        expandedFolderIds = if (expandedFolderIds.size >= allFolderIds.size && allFolderIds.isNotEmpty()) {
            emptySet()
        } else {
            allFolderIds
        }
    }

    fun toggleSort() {
        sortOption = if (sortOption == DocumentSortOption.MODIFIED) {
            DocumentSortOption.TITLE
        } else {
            DocumentSortOption.MODIFIED
        }
    }

    fun createDocument(folderId: String? = null) {
        viewModelScope.launch {
            runCatching {
                val safeFolder = folderId?.takeIf { id -> folderStore.folders.value.any { it.id == id } }
                if (safeFolder != null) expandedFolderIds = expandedFolderIds + safeFolder
                store.createDocument(folderId = safeFolder)
            }.onSuccess { doc ->
                sidebarMode = DocumentSidebarMode.FILES
                openDocument(doc.id)
            }.onFailure {
                showToast("Could not create document")
            }
        }
    }

    fun toggleFavorite(docId: String) {
        viewModelScope.launch {
            if (documentVm.document?.id == docId) {
                val next = !(documentVm.document?.favorite ?: false)
                documentVm.change { it.copy(favorite = next) }
                showToast(if (next) "Added to favorites" else "Removed from favorites")
            } else {
                runCatching { store.toggleFavorite(docId) }
                    .onSuccess { fav -> showToast(if (fav) "Added to favorites" else "Removed from favorites") }
                    .onFailure { showToast("Could not update favorite") }
            }
        }
    }

    fun moveDocument(docId: String, folderId: String?) {
        viewModelScope.launch {
            if (documentVm.document?.id == docId) {
                documentVm.change { it.copy(folderId = folderId) }
            }
            runCatching { store.moveDocument(docId, folderId) }
                .onSuccess {
                    if (folderId != null) expandedFolderIds = expandedFolderIds + folderId
                    showToast("Moved document")
                }
                .onFailure { showToast("Could not move document") }
        }
    }

    fun duplicateDocument(docId: String) {
        viewModelScope.launch {
            if (documentVm.document?.id == docId) {
                documentVm.leave()
                store.scope.async { }.await()
            }
            runCatching { store.duplicateDocument(docId) }
                .onSuccess { copy ->
                    showToast("Duplicated \"${copy.title}\"")
                    openDocument(copy.id)
                }
                .onFailure { showToast("Could not duplicate document") }
        }
    }

    fun trashDocument(docId: String, title: String) {
        viewModelScope.launch {
            val isOpen = docId == activeDocId
            if (isOpen) {
                documentVm.leave()
                documentVm.showLibrary()
                activeDocId = null
                container.driveSyncManager.requestSyncAfterEditorExit()
            }
            tabsManager.closeTab(docId)
            backStack.removeAll { it == docId }
            forwardStack.removeAll { it == docId }
            syncHistoryFlags()
            runCatching { store.deleteDocument(docId) }
                .onSuccess {
                    val label = title.ifBlank { "Untitled document" }
                    showToast("Moved \"$label\" to trash")
                }
                .onFailure { showToast("Could not move to trash") }
        }
    }

    fun restoreDocument(docId: String, title: String) {
        viewModelScope.launch {
            val validFolderIds = folderStore.folders.value.mapTo(HashSet()) { it.id }
            runCatching { store.restoreDocument(docId, validFolderIds) }
                .onSuccess {
                    val label = title.ifBlank { "Untitled document" }
                    showToast("Restored \"$label\" from trash")
                }
                .onFailure { showToast("Could not restore document") }
        }
    }

    fun deleteDocumentPermanently(docId: String, title: String) {
        viewModelScope.launch {
            tabsManager.closeTab(docId)
            runCatching { store.deleteDocumentPermanently(docId) }
                .onSuccess {
                    val label = title.ifBlank { "Untitled document" }
                    showToast("Deleted \"$label\" permanently")
                }
                .onFailure { showToast("Could not delete document") }
        }
    }

    fun emptyDocumentTrash() {
        viewModelScope.launch {
            runCatching { store.emptyTrash() }
                .onSuccess { showToast("Document trash emptied") }
                .onFailure { showToast("Could not empty trash") }
        }
    }

    fun createFolder(name: String, parentFolderId: String?, colorHex: String) {
        viewModelScope.launch {
            runCatching { folderStore.createFolder(name, parentFolderId, colorHex) }
                .onSuccess { created ->
                    if (parentFolderId != null) expandedFolderIds = expandedFolderIds + parentFolderId
                    expandedFolderIds = expandedFolderIds + created.id
                    showToast("Created folder \"${created.name}\"")
                }
                .onFailure { showToast("Could not create folder") }
        }
    }

    fun renameFolder(id: String, name: String, colorHex: String) {
        viewModelScope.launch {
            runCatching { folderStore.renameFolder(id, name, colorHex) }
                .onSuccess { showToast("Updated folder") }
        }
    }

    fun moveFolder(id: String, newParentId: String?) {
        viewModelScope.launch {
            runCatching { folderStore.moveFolder(id, newParentId) }
                .onSuccess { moved ->
                    if (moved && newParentId != null) expandedFolderIds = expandedFolderIds + newParentId
                }
        }
    }

    fun reorderFolder(parentId: String?, fromId: String, toId: String) {
        viewModelScope.launch {
            folderStore.reorderSibling(parentId, fromId, toId)
        }
    }

    fun deleteFolder(folder: DocumentFolder) {
        viewModelScope.launch {
            val replacementParent = runCatching { folderStore.deleteFolder(folder.id) }.getOrNull()
            store.reparentDocumentsFromFolder(folder.id, replacementParent)
            expandedFolderIds = expandedFolderIds - folder.id
            showToast("Deleted folder \"${folder.name}\"")
        }
    }

    fun importMarkdown(uri: Uri, targetFolderId: String? = null) {
        viewModelScope.launch {
            val imported = container.documentMarkdownImporter.importFromUri(uri, targetFolderId)
            if (imported == null) {
                showToast("Could not import Markdown file")
                return@launch
            }
            runCatching { store.save(imported) }
                .onSuccess {
                    sidebarMode = DocumentSidebarMode.FILES
                    showToast("Imported \"${imported.title}\"")
                    openDocument(imported.id)
                }
                .onFailure { showToast("Could not save imported note") }
        }
    }

    fun saveDocumentAsMarkdown(docId: String, uri: Uri) {
        viewModelScope.launch {
            val targetDoc = documentVm.document?.takeIf { it.id == docId }
                ?: runCatching { store.scope.async { store.load(docId) }.await() }.getOrNull()
            val ok = targetDoc != null && container.documentMarkdownExporter.exportToUri(targetDoc, uri)
            showToast(if (ok) "Saved as Markdown" else "Could not save Markdown")
        }
    }

    fun saveDocumentAsPdf(docId: String, uri: Uri) {
        viewModelScope.launch {
            val targetDoc = documentVm.document?.takeIf { it.id == docId }
                ?: runCatching { store.scope.async { store.load(docId) }.await() }.getOrNull()
            val ok = targetDoc != null && container.documentPdfExporter.exportToUri(targetDoc, uri)
            showToast(if (ok) "Saved as PDF" else "Could not save PDF")
        }
    }

    suspend fun loadDocumentForExport(docId: String): TextDocument? =
        documentVm.document?.takeIf { it.id == docId }
            ?: runCatching { store.scope.async { store.load(docId) }.await() }.getOrNull()

    override fun onCleared() {
        documentVm.leave()
        container.driveSyncManager.requestSyncAfterEditorExit()
    }
}

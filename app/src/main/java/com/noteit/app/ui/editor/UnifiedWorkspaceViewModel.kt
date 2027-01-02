package com.noteit.app.ui.editor

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.documents.DocumentStore
import com.noteit.app.documents.DocumentViewModel
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.TabSplitConfig
import com.noteit.app.sync.DriveSyncManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

enum class UnifiedPaneSlot {
    PRIMARY,
    SECONDARY
}

/**
 * Single workspace ViewModel backing the unified Notebook + PDF + Typed Document tab system.
 * Supports all split combinations (N+N, N+D, D+N, D+D) and remembers each tab's own split
 * configuration across tab switches, Library visits, and app restarts.
 */
class UnifiedWorkspaceViewModel(
    appContext: Context,
    val container: AppContainer,
    initialId: String,
    initialKind: EditorTabKind
) : ViewModel() {

    val documentStore: DocumentStore = container.documentStore
    private val tabsManager: EditorTabsManager = container.tabsManager

    private val primaryEditorStore = ViewModelStore()
    private val secondaryEditorStore = ViewModelStore()

    var activeId by mutableStateOf(initialId)
        private set
    var activeKind by mutableStateOf(initialKind)
        private set
    var activeSplit by mutableStateOf<TabSplitConfig?>(null)
        private set

    var primaryEditorVm by mutableStateOf<EditorViewModel?>(null)
        private set
    var secondaryEditorVm by mutableStateOf<EditorViewModel?>(null)
        private set

    val primaryDocVm: DocumentViewModel = DocumentViewModel(appContext, documentStore)
    val secondaryDocVm: DocumentViewModel = DocumentViewModel(appContext, documentStore)

    var toastMessage by mutableStateOf<String?>(null)
        private set
    private var toastJob: Job? = null
    private var docGateHeld = false

    val documentAutoCorrectEnabled: StateFlow<Boolean> =
        container.preferencesRepository.preferencesFlow
            .map { it.documentAutoCorrectEnabled }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    init {
        // Mutual audio exclusion across both document split slots.
        primaryDocVm.onAudioWillStart = {
            secondaryDocVm.stopRecording()
            secondaryDocVm.stopPlayback()
        }
        secondaryDocVm.onAudioWillStart = {
            primaryDocVm.stopRecording()
            primaryDocVm.stopPlayback()
        }
        primaryDocVm.onLocalEdit = { container.driveSyncManager.markEditedInEditor() }
        secondaryDocVm.onLocalEdit = { container.driveSyncManager.markEditedInEditor() }

        viewModelScope.launch {
            if (!documentStore.loaded.value) {
                runCatching { documentStore.refresh() }
            }
            // After document summaries finish loading, re-check if a remembered document split is still valid.
            val split = activeSplit
            if (split != null && split.secondaryKind == EditorTabKind.DOCUMENT) {
                val valid = documentStore.summaries.value.any { it.id == split.secondaryId && !it.deleted }
                if (!valid) closeSplit()
            }
        }

        // Open initial tab and restore its remembered split (from EditorTabsState or TabSplitMemoryStore).
        tabsManager.openTab(initialId, initialKind)
        val restoredSplit = resolveInitialSplit(initialId, initialKind)
        activateTab(initialId, initialKind, restoredSplit, previousPrimaryEditor = null)
    }

    private fun resolveInitialSplit(id: String, kind: EditorTabKind): TabSplitConfig? {
        val raw = tabsManager.splitFor(id)
            ?: container.tabSplitMemoryStore.get(id, kind)
            ?: return null
        // Never allow editing the exact same document in two DocumentViewModel slots simultaneously.
        if (kind == EditorTabKind.DOCUMENT && raw.secondaryKind == EditorTabKind.DOCUMENT && raw.secondaryId == id) {
            container.tabSplitMemoryStore.clear(id, kind)
            tabsManager.updateSplit(id, kind, null)
            return null
        }
        if (raw.secondaryKind == EditorTabKind.DOCUMENT && documentStore.loaded.value) {
            val docExists = documentStore.summaries.value.any { it.id == raw.secondaryId && !it.deleted }
            if (!docExists) {
                container.tabSplitMemoryStore.clear(id, kind)
                tabsManager.updateSplit(id, kind, null)
                return null
            }
        }
        return raw.copy(splitRatio = raw.splitRatio.coerceIn(0.25f, 0.75f))
    }

    private fun updateDocumentSyncGate() {
        val needsDocGate = activeKind == EditorTabKind.DOCUMENT ||
            activeSplit?.secondaryKind == EditorTabKind.DOCUMENT
        if (needsDocGate && !docGateHeld) {
            docGateHeld = true
            container.driveSyncManager.setEditorActive(true, DriveSyncManager.DOCUMENTS_EDITOR_HOLDER)
        } else if (!needsDocGate && docGateHeld) {
            docGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit(DriveSyncManager.DOCUMENTS_EDITOR_HOLDER)
        }
    }

    private fun createPrimaryEditor(
        notebookId: String,
        splitNotebookId: String?,
        previous: EditorViewModel?
    ): EditorViewModel {
        val pageIndex = tabsManager.pageIndexFor(notebookId)
        val splitPageIndex = splitNotebookId?.let { container.notebookSessionStore.get(it).lastPageIndex } ?: 0
        val initial = previous?.state?.value?.forPrimaryTab(
            pageIndex = pageIndex,
            initialSecondaryNotebookId = splitNotebookId,
            initialSecondaryPageIndex = splitPageIndex
        ) ?: EditorUiState(
            currentPageIndex = pageIndex,
            secondaryNotebookId = splitNotebookId,
            secondaryCurrentPageIndex = splitPageIndex,
            isSecondarySplitMode = splitNotebookId != null,
            isSecondaryMinimized = false
        )
        return ViewModelProvider(primaryEditorStore, factory {
            EditorViewModel(container, notebookId, initial)
        })[EditorViewModel::class.java]
    }

    private fun createSecondaryEditorForDocSplit(notebookId: String): EditorViewModel {
        val pageIndex = container.notebookSessionStore.get(notebookId).lastPageIndex
        return ViewModelProvider(secondaryEditorStore, factory {
            EditorViewModel(
                container = container,
                notebookId = notebookId,
                initialState = EditorUiState(
                    currentPageIndex = pageIndex,
                    toolConfig = CanvasToolConfig(toolType = SecondaryTools.pen)
                ),
                initialPaneRole = EditorPaneRole.SPLIT_SECONDARY
            )
        })[EditorViewModel::class.java]
    }

    private fun clearSecondaryEditor() {
        secondaryEditorVm?.prepareTabSwitch()
        secondaryEditorStore.clear()
        secondaryEditorVm = null
    }

    private fun activateTab(
        id: String,
        kind: EditorTabKind,
        split: TabSplitConfig?,
        previousPrimaryEditor: EditorViewModel?
    ) {
        activeId = id
        activeKind = kind
        activeSplit = split

        if (kind == EditorTabKind.NOTEBOOK) {
            primaryDocVm.leave()
            primaryDocVm.showLibrary()
            clearSecondaryEditor()

            val splitNotebookId = split?.takeIf { it.secondaryKind == EditorTabKind.NOTEBOOK }?.secondaryId
            primaryEditorVm = createPrimaryEditor(id, splitNotebookId, previousPrimaryEditor)

            if (split != null && split.secondaryKind == EditorTabKind.DOCUMENT) {
                secondaryDocVm.open(split.secondaryId)
            } else {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
            }
        } else {
            // Document primary
            if (previousPrimaryEditor != null) {
                primaryEditorStore.clear()
                primaryEditorVm = null
            }
            primaryDocVm.open(id)

            if (split != null && split.secondaryKind == EditorTabKind.DOCUMENT) {
                clearSecondaryEditor()
                secondaryDocVm.open(split.secondaryId)
            } else if (split != null && split.secondaryKind == EditorTabKind.NOTEBOOK) {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
                clearSecondaryEditor()
                secondaryEditorVm = createSecondaryEditorForDocSplit(split.secondaryId)
            } else {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
                clearSecondaryEditor()
            }
        }
        updateDocumentSyncGate()
    }

    fun switchTo(id: String, kind: EditorTabKind) {
        if (id == activeId && kind == activeKind) return
        val prevPrimary = primaryEditorVm
        if (prevPrimary != null) {
            prevPrimary.prepareTabSwitch()
            primaryEditorStore.clear()
            primaryEditorVm = null
        }
        clearSecondaryEditor()
        primaryDocVm.leave()
        secondaryDocVm.leave()

        tabsManager.openTab(id, kind)
        val restoredSplit = resolveInitialSplit(id, kind)
        activateTab(id, kind, restoredSplit, prevPrimary)
    }

    fun closeTab(closedId: String): Pair<String, EditorTabKind>? {
        val wasActive = closedId == activeId
        val wasSplitTarget = activeSplit?.secondaryId == closedId
        val closedKind = tabsManager.tabKindFor(closedId)

        val nextActiveId = tabsManager.closeTab(closedId)
        if (wasActive) {
            if (nextActiveId == null) return null
            val nextKind = tabsManager.tabKindFor(nextActiveId)
            switchTo(nextActiveId, nextKind)
            return nextActiveId to nextKind
        }
        if (wasSplitTarget && activeSplit?.secondaryKind == closedKind) {
            // Closed tab is still allowed to remain remembered only if it wasn't deleted.
        }
        return activeId to activeKind
    }

    fun openSplit(secondaryId: String, secondaryKind: EditorTabKind) {
        if (activeKind == EditorTabKind.DOCUMENT && secondaryKind == EditorTabKind.DOCUMENT && secondaryId == activeId) {
            showToast("That document is already open")
            return
        }
        val existingRatio = activeSplit?.splitRatio ?: 0.54f
        val existingSwapped = activeSplit?.swapped ?: false
        val nextSplit = TabSplitConfig(
            secondaryId = secondaryId,
            secondaryKind = secondaryKind,
            splitRatio = existingRatio.coerceIn(0.25f, 0.75f),
            swapped = existingSwapped
        )
        activeSplit = nextSplit
        tabsManager.updateSplit(activeId, activeKind, nextSplit, debounce = false)

        if (activeKind == EditorTabKind.NOTEBOOK) {
            if (secondaryKind == EditorTabKind.NOTEBOOK) {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
                primaryEditorVm?.openSecondaryNote(secondaryId, splitMode = true)
            } else {
                primaryEditorVm?.closeSecondaryNote()
                secondaryDocVm.open(secondaryId)
            }
        } else {
            if (secondaryKind == EditorTabKind.DOCUMENT) {
                clearSecondaryEditor()
                secondaryDocVm.open(secondaryId)
            } else {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
                if (secondaryEditorVm?.notebookId != secondaryId) {
                    clearSecondaryEditor()
                    secondaryEditorVm = createSecondaryEditorForDocSplit(secondaryId)
                }
            }
        }
        updateDocumentSyncGate()
    }

    fun closeSplit() {
        val prevSplit = activeSplit ?: return
        activeSplit = null
        tabsManager.updateSplit(activeId, activeKind, null, debounce = false)

        if (activeKind == EditorTabKind.NOTEBOOK) {
            if (prevSplit.secondaryKind == EditorTabKind.NOTEBOOK) {
                primaryEditorVm?.closeSecondaryNote()
            } else {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
            }
        } else {
            if (prevSplit.secondaryKind == EditorTabKind.DOCUMENT) {
                secondaryDocVm.leave()
                secondaryDocVm.showLibrary()
            } else {
                clearSecondaryEditor()
            }
        }
        updateDocumentSyncGate()
    }

    fun updateSplitRatio(ratio: Float) {
        val current = activeSplit ?: return
        val clamped = ratio.coerceIn(0.25f, 0.75f)
        if (current.splitRatio == clamped) return
        val updated = current.copy(splitRatio = clamped)
        activeSplit = updated
        tabsManager.updateSplit(activeId, activeKind, updated, debounce = true)
    }

    fun swapSplitSides() {
        val current = activeSplit ?: return
        val updated = current.copy(swapped = !current.swapped)
        activeSplit = updated
        tabsManager.updateSplit(activeId, activeKind, updated, debounce = false)
    }

    fun createNotebookInNewTab(onCreated: (String) -> Unit = {}) {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.current()
            val created = container.noteRepository.createNotebook(
                title = "Untitled Note",
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex
            )
            tabsManager.openTab(created.id, EditorTabKind.NOTEBOOK)
            switchTo(created.id, EditorTabKind.NOTEBOOK)
            onCreated(created.id)
        }
    }

    fun createDocumentInNewTab(title: String = "Untitled document", folderId: String? = null, onCreated: (String) -> Unit = {}) {
        viewModelScope.launch {
            runCatching { documentStore.createDocument(folderId = folderId, title = title) }
                .onSuccess { doc ->
                    tabsManager.openTab(doc.id, EditorTabKind.DOCUMENT)
                    switchTo(doc.id, EditorTabKind.DOCUMENT)
                    onCreated(doc.id)
                }
                .onFailure { showToast("Could not create document") }
        }
    }

    fun createSplitNotebook() {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.current()
            val parentTitle = when (activeKind) {
                EditorTabKind.NOTEBOOK -> primaryEditorVm?.state?.value?.notebook?.title ?: "Note"
                EditorTabKind.DOCUMENT -> primaryDocVm.document?.title?.ifBlank { "Document" } ?: "Document"
            }
            val parentFolder = when (activeKind) {
                EditorTabKind.NOTEBOOK -> primaryEditorVm?.state?.value?.notebook?.folderId
                EditorTabKind.DOCUMENT -> primaryDocVm.document?.folderId
            }
            val created = container.noteRepository.createNotebook(
                title = "$parentTitle — Study Note",
                folderId = parentFolder,
                coverColorHex = "#0EA5E9",
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex,
                initialPageCount = 2
            )
            openSplit(created.id, EditorTabKind.NOTEBOOK)
        }
    }

    fun createSplitDocument(title: String = "Untitled document") {
        viewModelScope.launch {
            val parentFolder = when (activeKind) {
                EditorTabKind.NOTEBOOK -> primaryEditorVm?.state?.value?.notebook?.folderId
                EditorTabKind.DOCUMENT -> primaryDocVm.document?.folderId
            }
            runCatching { documentStore.createDocument(folderId = parentFolder, title = title) }
                .onSuccess { doc -> openSplit(doc.id, EditorTabKind.DOCUMENT) }
                .onFailure { showToast("Could not create document") }
        }
    }

    fun createLinkedDocument(title: String, folderId: String?, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { documentStore.createDocument(folderId = folderId, title = title) }
                .onSuccess { onCreated(it.id) }
                .onFailure { showToast("Could not create linked document") }
        }
    }

    fun toggleDocumentFavorite(docId: String) {
        viewModelScope.launch {
            val matchingVm = when (docId) {
                primaryDocVm.document?.id -> primaryDocVm
                secondaryDocVm.document?.id -> secondaryDocVm
                else -> null
            }
            if (matchingVm != null) {
                val next = !(matchingVm.document?.favorite ?: false)
                matchingVm.change { it.copy(favorite = next) }
                showToast(if (next) "Added to favorites" else "Removed from favorites")
            } else {
                runCatching { documentStore.toggleFavorite(docId) }
                    .onSuccess { fav -> showToast(if (fav) "Added to favorites" else "Removed from favorites") }
                    .onFailure { showToast("Could not update favorite") }
            }
        }
    }

    fun moveDocument(docId: String, folderId: String?) {
        viewModelScope.launch {
            runCatching {
                var savedOpen = false
                if (primaryDocVm.document?.id == docId) {
                    if (primaryDocVm.applyExternalFolderChange(folderId)) savedOpen = true
                }
                if (secondaryDocVm.document?.id == docId) {
                    if (secondaryDocVm.applyExternalFolderChange(folderId)) savedOpen = true
                }
                if (!savedOpen && primaryDocVm.document?.id != docId && secondaryDocVm.document?.id != docId) {
                    documentStore.moveDocument(docId, folderId)
                } else if (savedOpen) {
                    documentStore.onChanged()
                }
            }.onSuccess { showToast("Document moved") }
                .onFailure { showToast("Could not move document") }
        }
    }

    fun duplicateDocument(docId: String) {
        viewModelScope.launch {
            if (primaryDocVm.document?.id == docId) {
                primaryDocVm.leave()
                documentStore.flushPendingSaves()
            } else if (secondaryDocVm.document?.id == docId) {
                secondaryDocVm.leave()
                documentStore.flushPendingSaves()
            }
            runCatching { documentStore.duplicateDocument(docId) }
                .onSuccess { copy ->
                    showToast("Duplicated \"${copy.title}\"")
                    switchTo(copy.id, EditorTabKind.DOCUMENT)
                }
                .onFailure { showToast("Could not duplicate document") }
        }
    }

    fun trashDocument(docId: String, onAllTabsClosed: () -> Unit) {
        viewModelScope.launch {
            val wasPrimary = activeKind == EditorTabKind.DOCUMENT && activeId == docId
            val wasSecondary = activeSplit?.secondaryKind == EditorTabKind.DOCUMENT && activeSplit?.secondaryId == docId
            if (wasPrimary) {
                primaryDocVm.leave()
                primaryDocVm.showLibrary()
            }
            if (wasSecondary) {
                closeSplit()
            }
            val next = tabsManager.closeTab(docId)
            container.tabSplitMemoryStore.clearReferencesTo(docId, EditorTabKind.DOCUMENT)
            runCatching { documentStore.deleteDocument(docId) }
            showToast("Moved to Trash")
            if (wasPrimary) {
                if (next == null) onAllTabsClosed()
                else switchTo(next, tabsManager.tabKindFor(next))
            }
        }
    }

    suspend fun loadDocumentForExport(docId: String): com.noteit.app.documents.TextDocument? {
        val openDoc = when (docId) {
            primaryDocVm.document?.id -> primaryDocVm.document
            secondaryDocVm.document?.id -> secondaryDocVm.document
            else -> null
        }
        return openDoc ?: runCatching {
            documentStore.flushPendingSaves()
            documentStore.load(docId)
        }.getOrNull()
    }

    fun setDocumentAutoCorrect(enabled: Boolean) {
        viewModelScope.launch {
            container.preferencesRepository.setDocumentAutoCorrectEnabled(enabled)
            showToast(if (enabled) "Autocorrect on" else "Autocorrect off")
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

    fun onForeground() {
        updateDocumentSyncGate()
        if (activeKind == EditorTabKind.NOTEBOOK) {
            primaryEditorVm?.onEditorForegrounded()
        } else {
            viewModelScope.launch {
                val id = activeId
                if (!primaryDocVm.reloadFromDiskIfUpdated() && activeKind == EditorTabKind.DOCUMENT && activeId == id) {
                    showToast("Document is no longer available")
                }
            }
        }
        val split = activeSplit
        if (split?.secondaryKind == EditorTabKind.DOCUMENT) {
            viewModelScope.launch {
                if (!secondaryDocVm.reloadFromDiskIfUpdated() && activeSplit?.secondaryId == split.secondaryId) {
                    closeSplit()
                }
            }
        }
    }

    fun onBackground() {
        primaryEditorVm?.flushSaveImmediately(triggerSyncOnComplete = true)
        secondaryEditorVm?.flushSaveImmediately(triggerSyncOnComplete = true)
        primaryDocVm.leave()
        secondaryDocVm.leave()
        if (docGateHeld) {
            docGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit(DriveSyncManager.DOCUMENTS_EDITOR_HOLDER)
        }
    }

    override fun onCleared() {
        primaryDocVm.leave()
        secondaryDocVm.leave()
        primaryEditorStore.clear()
        secondaryEditorStore.clear()
        if (docGateHeld) {
            docGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit(DriveSyncManager.DOCUMENTS_EDITOR_HOLDER)
        }
    }

    private fun <T : ViewModel> factory(creator: () -> T): ViewModelProvider.Factory =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
}

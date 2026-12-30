package com.noteit.app.documents

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.pdf.BatchExportDestination
import com.noteit.app.pdf.BatchExportNaming
import com.noteit.app.pdf.BatchExportProgress
import com.noteit.app.pdf.BatchFileExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DocumentSidebarMode(val label: String) {
    FILES("Files"),
    FAVORITES("Favorites"),
    TAGS("Tags"),
    TRASH("Trash")
}

enum class DocumentSortOption(val label: String) {
    MODIFIED("Modified"),
    TITLE("Title")
}

enum class DocumentPaneSlot {
    PRIMARY,
    SECONDARY
}

/**
 * Dedicated workspace ViewModel for the isolated Documents section.
 * Supports side-by-side split panes with a single shared tab bar following the active pane,
 * undo/redo-safe focused Drive sync while editing, and full cleanup on exit.
 */
class DocumentsWorkspaceViewModel(
    appContext: Context,
    val container: AppContainer
) : ViewModel() {
    val store: DocumentStore = container.documentStore
    val folderStore: DocumentFolderStore = container.documentFolderStore
    val tabsManager: DocumentTabsManager = container.documentTabsManager
    private val vmSlotA: DocumentViewModel = DocumentViewModel(appContext, store)
    private val vmSlotB: DocumentViewModel = DocumentViewModel(appContext, store)
    var documentVm by mutableStateOf(vmSlotA)
        private set
    var secondaryDocumentVm by mutableStateOf(vmSlotB)
        private set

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
    var selectedSidebarTag by mutableStateOf<String?>(null)
    var searchQuery by mutableStateOf("")
    var sortOption by mutableStateOf(DocumentSortOption.MODIFIED)
    var expandedFolderIds by mutableStateOf<Set<String>>(emptySet())
    var sidebarVisible by mutableStateOf(true)

    var activeDocId by mutableStateOf<String?>(null)
        private set
    var secondaryDocId by mutableStateOf<String?>(null)
        private set
    var activePane by mutableStateOf(DocumentPaneSlot.PRIMARY)
        private set
    var panesSwapped by mutableStateOf(false)
        private set
    var splitRatio by mutableFloatStateOf(
        store.syncPrefs.getFloat("split_ratio", 0.5f).coerceIn(0.28f, 0.72f)
    )
        private set

    val isSplitOpen: Boolean
        get() = activeDocId != null && secondaryDocId != null

    val focusedDocId: String?
        get() = when {
            activePane == DocumentPaneSlot.SECONDARY && secondaryDocId != null -> secondaryDocId
            else -> activeDocId
        }

    val secondaryVisibleDocId: String?
        get() = when {
            !isSplitOpen -> null
            activePane == DocumentPaneSlot.SECONDARY -> activeDocId
            else -> secondaryDocId
        }

    val openDocIds: Set<String>
        get() = buildSet {
            activeDocId?.let(::add)
            secondaryDocId?.let(::add)
        }

    var toastMessage by mutableStateOf<String?>(null)
        private set

    var selectionMode by mutableStateOf(false)
    var selectedDocIds by mutableStateOf<Set<String>>(emptySet())
    var batchExportProgress by mutableStateOf<BatchExportProgress?>(null)
        private set
    private var batchExportJob: Job? = null

    fun enterSelectionMode(initialDocId: String? = null) {
        selectionMode = true
        if (initialDocId != null) {
            selectedDocIds = selectedDocIds + initialDocId
        }
    }

    fun exitSelectionMode() {
        selectionMode = false
        selectedDocIds = emptySet()
    }

    fun toggleDocSelection(docId: String) {
        selectedDocIds = if (docId in selectedDocIds) selectedDocIds - docId else selectedDocIds + docId
    }

    fun selectDocs(docIds: Set<String>) {
        selectedDocIds = docIds
    }

    fun toggleFolderDocsSelection(docIds: Collection<String>) {
        if (docIds.isEmpty()) return
        val idSet = docIds.toSet()
        selectedDocIds = if (idSet.all { it in selectedDocIds }) {
            selectedDocIds - idSet
        } else {
            selectedDocIds + idSet
        }
    }

    fun pruneSelection(validActiveIds: Set<String>) {
        if (selectedDocIds.isEmpty()) return
        val pruned = selectedDocIds.intersect(validActiveIds)
        if (pruned.size != selectedDocIds.size) {
            selectedDocIds = pruned
        }
    }

    fun cancelBatchExport() {
        batchExportJob?.cancel()
    }

    private val backStack = mutableListOf<String>()
    private val forwardStack = mutableListOf<String>()
    var canGoBack by mutableStateOf(false)
        private set
    var canGoForward by mutableStateOf(false)
        private set

    private var toastJob: Job? = null
    private var editorGateHeld = false

    init {
        // Enforce single active audio recording/playback across both split panes.
        vmSlotA.onAudioWillStart = {
            vmSlotB.stopRecording()
            vmSlotB.stopPlayback()
        }
        vmSlotB.onAudioWillStart = {
            vmSlotA.stopRecording()
            vmSlotA.stopPlayback()
        }
        // Mark pending sync immediately on local edit/undo/redo (same protocol as Notebooks).
        vmSlotA.onLocalEdit = {
            container.driveSyncManager.markEditedInEditor()
        }
        vmSlotB.onLocalEdit = {
            container.driveSyncManager.markEditedInEditor()
        }

        viewModelScope.launch {
            store.refresh()
            folderStore.refresh()
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val dir = store.attachment("cleanup.tmp").parentFile ?: return@runCatching
                val cutoff = System.currentTimeMillis() - 10L * 60L * 1000L
                dir.listFiles { f -> f.isFile && f.name.endsWith(".recording") && f.lastModified() < cutoff }
                    ?.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun vmFor(slot: DocumentPaneSlot): DocumentViewModel =
        if (slot == DocumentPaneSlot.SECONDARY) secondaryDocumentVm else documentVm

    fun docIdFor(slot: DocumentPaneSlot): String? =
        if (slot == DocumentPaneSlot.SECONDARY) secondaryDocId else activeDocId

    private fun updateEditorSyncGate() {
        val shouldHold = openDocIds.isNotEmpty()
        if (shouldHold && !editorGateHeld) {
            editorGateHeld = true
            container.driveSyncManager.setEditorActive(true)
        } else if (!shouldHold && editorGateHeld) {
            editorGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit()
        }
    }

    fun onForeground() {
        updateEditorSyncGate()
        if (openDocIds.isNotEmpty()) {
            viewModelScope.launch {
                val primaryId = activeDocId
                if (primaryId != null && !documentVm.reloadFromDiskIfUpdated() && activeDocId == primaryId) {
                    closeTab(primaryId)
                }
                val secondaryId = secondaryDocId
                if (secondaryId != null && !secondaryDocumentVm.reloadFromDiskIfUpdated() && secondaryDocId == secondaryId) {
                    closeTab(secondaryId)
                }
            }
        }
    }

    fun onBackground() {
        documentVm.leave()
        secondaryDocumentVm.leave()
        if (editorGateHeld) {
            editorGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit()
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

    fun focusPane(slot: DocumentPaneSlot) {
        val targetId = docIdFor(slot) ?: return
        activePane = slot
        tabsManager.selectTab(targetId)
    }

    fun updateSplitRatio(ratio: Float) {
        val clamped = ratio.coerceIn(0.28f, 0.72f)
        splitRatio = clamped
        store.syncPrefs.edit().putFloat("split_ratio", clamped).apply()
    }

    fun swapSplitPanes() {
        if (!isSplitOpen) return
        panesSwapped = !panesSwapped
    }

    fun openDocument(
        id: String,
        recordHistory: Boolean = true,
        targetPane: DocumentPaneSlot? = null
    ) {
        val summary = store.summaries.value.firstOrNull { it.id == id }
        if (summary?.deleted == true) {
            showToast("That document is in Trash. Restore it to open.")
            return
        }
        val effectiveSlot = targetPane ?: if (isSplitOpen) activePane else DocumentPaneSlot.PRIMARY

        // If the tapped doc is already visible in the opposite split pane, just focus that pane.
        val otherSlot = if (effectiveSlot == DocumentPaneSlot.PRIMARY) DocumentPaneSlot.SECONDARY else DocumentPaneSlot.PRIMARY
        if (isSplitOpen && docIdFor(otherSlot) == id) {
            focusPane(otherSlot)
            return
        }

        val currentInSlot = docIdFor(effectiveSlot)
        val slotVm = vmFor(effectiveSlot)
        if (currentInSlot == id && slotVm.document?.id == id) {
            activePane = effectiveSlot
            tabsManager.selectTab(id)
            return
        }

        if (recordHistory && currentInSlot != null && currentInSlot != id) {
            backStack.add(currentInSlot)
            if (backStack.size > 30) backStack.removeAt(0)
            forwardStack.clear()
            syncHistoryFlags()
        }

        if (effectiveSlot == DocumentPaneSlot.SECONDARY) {
            secondaryDocId = id
        } else {
            activeDocId = id
        }
        activePane = effectiveSlot
        tabsManager.openTab(id)
        slotVm.open(id)
        updateEditorSyncGate()
    }

    fun openInSplitPane(id: String) {
        val summary = store.summaries.value.firstOrNull { it.id == id }
        if (summary?.deleted == true) {
            showToast("That document is in Trash. Restore it to open.")
            return
        }
        if (activeDocId == null) {
            openDocument(id, targetPane = DocumentPaneSlot.PRIMARY)
            return
        }
        if (id == activeDocId && !isSplitOpen) {
            showToast("Already open in active pane")
            return
        }
        if (isSplitOpen && id == activeDocId) {
            focusPane(DocumentPaneSlot.PRIMARY)
            return
        }
        if (isSplitOpen && id == secondaryDocId) {
            focusPane(DocumentPaneSlot.SECONDARY)
            return
        }
        secondaryDocId = id
        activePane = DocumentPaneSlot.SECONDARY
        tabsManager.openTab(id)
        secondaryDocumentVm.open(id)
        updateEditorSyncGate()
    }

    fun toggleSplitPane() {
        if (isSplitOpen) {
            closeSplitPane(DocumentPaneSlot.SECONDARY)
            return
        }
        val currentId = activeDocId ?: return
        val tabs = tabsManager.state.value.tabs
        val candidate = tabs.firstOrNull { it.docId != currentId }?.docId
            ?: store.summaries.value.firstOrNull { !it.deleted && it.id != currentId }?.id
        if (candidate != null) {
            openInSplitPane(candidate)
        } else {
            showToast("Create or open another document to split")
        }
    }

    fun closeSplitPane(slot: DocumentPaneSlot) {
        if (!isSplitOpen) {
            closeDocumentView()
            return
        }
        if (slot == DocumentPaneSlot.SECONDARY) {
            secondaryDocumentVm.leave()
            secondaryDocumentVm.showLibrary()
            secondaryDocId = null
            activePane = DocumentPaneSlot.PRIMARY
            panesSwapped = false
            activeDocId?.let { tabsManager.selectTab(it) }
        } else {
            // Closing primary promotes secondary seamlessly into primary, preserving its undo/redo stack and state.
            val promotedId = secondaryDocId
            val oldPrimary = documentVm
            oldPrimary.leave()
            oldPrimary.showLibrary()
            documentVm = secondaryDocumentVm
            secondaryDocumentVm = oldPrimary
            secondaryDocId = null
            activeDocId = promotedId
            activePane = DocumentPaneSlot.PRIMARY
            panesSwapped = false
            if (promotedId != null) {
                tabsManager.selectTab(promotedId)
            }
        }
        updateEditorSyncGate()
    }

    fun resumeOpenTabs() {
        val id = tabsManager.resumeDocId() ?: return
        openDocument(id, targetPane = DocumentPaneSlot.PRIMARY)
    }

    fun closeDocumentView() {
        documentVm.leave()
        documentVm.showLibrary()
        secondaryDocumentVm.leave()
        secondaryDocumentVm.showLibrary()
        activeDocId = null
        secondaryDocId = null
        activePane = DocumentPaneSlot.PRIMARY
        panesSwapped = false
        updateEditorSyncGate()
    }

    fun closeTab(docId: String) {
        val wasPrimary = docId == activeDocId
        val wasSecondary = docId == secondaryDocId
        val nextId = tabsManager.closeTab(docId)

        when {
            wasSecondary && isSplitOpen -> {
                closeSplitPane(DocumentPaneSlot.SECONDARY)
            }
            wasPrimary && isSplitOpen -> {
                closeSplitPane(DocumentPaneSlot.PRIMARY)
            }
            wasPrimary -> {
                documentVm.leave()
                if (nextId == null) {
                    documentVm.showLibrary()
                    activeDocId = null
                    updateEditorSyncGate()
                } else {
                    openDocument(nextId, recordHistory = false, targetPane = DocumentPaneSlot.PRIMARY)
                }
            }
        }
    }

    fun goBack() {
        if (backStack.isEmpty()) return
        val current = focusedDocId
        val target = backStack.removeAt(backStack.lastIndex)
        if (current != null) forwardStack.add(current)
        syncHistoryFlags()
        openDocument(target, recordHistory = false)
    }

    fun goForward() {
        if (forwardStack.isEmpty()) return
        val current = focusedDocId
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

    fun createDocument(folderId: String? = null, title: String = "Untitled document", openAfter: Boolean = true, onCreated: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            runCatching {
                val safeFolder = folderId?.takeIf { id -> folderStore.folders.value.any { it.id == id } }
                if (safeFolder != null) expandedFolderIds = expandedFolderIds + safeFolder
                store.createDocument(folderId = safeFolder, title = title)
            }.onSuccess { doc ->
                if (openAfter) {
                    sidebarMode = DocumentSidebarMode.FILES
                    openDocument(doc.id)
                }
                onCreated?.invoke(doc.id)
            }.onFailure {
                showToast("Could not create document")
            }
        }
    }

    fun toggleFavorite(docId: String) {
        viewModelScope.launch {
            val matchingVm = when (docId) {
                documentVm.document?.id -> documentVm
                secondaryDocumentVm.document?.id -> secondaryDocumentVm
                else -> null
            }
            if (matchingVm != null) {
                val next = !(matchingVm.document?.favorite ?: false)
                matchingVm.change { it.copy(favorite = next) }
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
            val handledOpen = runCatching {
                var savedOpen = false
                if (documentVm.document?.id == docId) {
                    if (documentVm.applyExternalFolderChange(folderId)) savedOpen = true
                }
                if (secondaryDocumentVm.document?.id == docId) {
                    if (secondaryDocumentVm.applyExternalFolderChange(folderId)) savedOpen = true
                }
                if (!savedOpen && documentVm.document?.id != docId && secondaryDocumentVm.document?.id != docId) {
                    store.moveDocument(docId, folderId)
                } else if (savedOpen) {
                    store.onChanged()
                }
            }
            handledOpen
                .onSuccess {
                    if (folderId != null) expandedFolderIds = expandedFolderIds + folderId
                    showToast("Moved document")
                }
                .onFailure { showToast("Could not move document") }
        }
    }

    fun moveDocuments(docIds: Set<String>, folderId: String?) {
        if (docIds.isEmpty()) return
        val targetIds = docIds.toSet()
        exitSelectionMode()
        viewModelScope.launch {
            val openMovedIds = HashSet<String>()
            val primaryDocId = documentVm.document?.id
            if (primaryDocId != null && primaryDocId in targetIds) {
                documentVm.change { it.copy(folderId = folderId) }
                val snap = documentVm.document
                if (snap != null) {
                    runCatching { store.save(snap, notify = false) }
                    openMovedIds.add(primaryDocId)
                }
            }
            val secondaryDocIdOpen = secondaryDocumentVm.document?.id
            if (secondaryDocIdOpen != null && secondaryDocIdOpen in targetIds && secondaryDocIdOpen !in openMovedIds) {
                secondaryDocumentVm.change { it.copy(folderId = folderId) }
                val snap = secondaryDocumentVm.document
                if (snap != null) {
                    runCatching { store.save(snap, notify = false) }
                    openMovedIds.add(secondaryDocIdOpen)
                }
            }
            val remaining = targetIds - openMovedIds
            val movedRemaining = if (remaining.isNotEmpty()) {
                runCatching { store.moveDocuments(remaining, folderId) }.getOrDefault(0)
            } else 0
            if (openMovedIds.isNotEmpty() && movedRemaining == 0) {
                store.onChanged()
            }
            if (folderId != null) expandedFolderIds = expandedFolderIds + folderId
            val count = targetIds.size
            showToast("Moved $count document${if (count == 1) "" else "s"}")
        }
    }

    fun duplicateDocument(docId: String) {
        viewModelScope.launch {
            if (documentVm.document?.id == docId) {
                documentVm.leave()
                store.flushPendingSaves()
            } else if (secondaryDocumentVm.document?.id == docId) {
                secondaryDocumentVm.leave()
                store.flushPendingSaves()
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
            if (docId == secondaryDocId && isSplitOpen) {
                closeSplitPane(DocumentPaneSlot.SECONDARY)
            } else if (docId == activeDocId && isSplitOpen) {
                closeSplitPane(DocumentPaneSlot.PRIMARY)
            } else if (docId == activeDocId) {
                documentVm.leave()
                documentVm.showLibrary()
                activeDocId = null
                updateEditorSyncGate()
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

    fun trashDocuments(docIds: Set<String>) {
        if (docIds.isEmpty()) return
        val targetIds = docIds.toSet()
        exitSelectionMode()
        viewModelScope.launch {
            val primaryOpen = activeDocId != null && activeDocId in targetIds
            val secondaryOpen = secondaryDocId != null && secondaryDocId in targetIds
            when {
                primaryOpen && secondaryOpen -> closeDocumentView()
                secondaryOpen && isSplitOpen -> closeSplitPane(DocumentPaneSlot.SECONDARY)
                primaryOpen && isSplitOpen -> closeSplitPane(DocumentPaneSlot.PRIMARY)
                primaryOpen -> {
                    documentVm.leave()
                    documentVm.showLibrary()
                    activeDocId = null
                    updateEditorSyncGate()
                }
            }
            for (id in targetIds) {
                tabsManager.closeTab(id)
            }
            backStack.removeAll { it in targetIds }
            forwardStack.removeAll { it in targetIds }
            syncHistoryFlags()
            val count = targetIds.size
            runCatching { store.deleteDocuments(targetIds) }
                .onSuccess {
                    showToast("Moved $count document${if (count == 1) "" else "s"} to trash")
                }
                .onFailure { showToast("Could not move documents to trash") }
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
            val replacementParent = runCatching { folderStore.deleteFolder(folder.id) }
                .getOrElse {
                    showToast("Could not delete folder")
                    return@launch
                }
            var updatedOpen = false
            runCatching {
                if (documentVm.applyExternalFolderChange(replacementParent, expectedOldFolderId = folder.id)) {
                    updatedOpen = true
                }
                if (secondaryDocumentVm.applyExternalFolderChange(replacementParent, expectedOldFolderId = folder.id)) {
                    updatedOpen = true
                }
            }
            store.reparentDocumentsFromFolder(folder.id, replacementParent)
            if (updatedOpen) store.onChanged()
            expandedFolderIds = expandedFolderIds - folder.id
            showToast("Deleted folder \"${folder.name}\"")
        }
    }

    fun importMarkdown(uri: Uri, targetFolderId: String? = null) {
        viewModelScope.launch {
            val titleToId = store.summaries.value
                .filterNot { it.deleted }
                .associate { it.title.trim().lowercase() to it.id }
            val imported = container.documentMarkdownImporter.importFromUri(
                uri = uri,
                folderId = targetFolderId,
                titleToDocId = titleToId,
                attachmentExists = { name ->
                    runCatching { store.attachment(name).let { it.isFile && it.length() > 0L } }.getOrDefault(false)
                }
            )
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
            val targetDoc = loadDocumentForExport(docId)
            val ok = targetDoc != null && container.documentMarkdownExporter.exportToUri(targetDoc, uri)
            showToast(if (ok) "Saved as Markdown" else "Could not save Markdown")
        }
    }

    fun saveDocumentAsPdf(docId: String, uri: Uri) {
        viewModelScope.launch {
            val targetDoc = loadDocumentForExport(docId)
            val ok = targetDoc != null && container.documentPdfExporter.exportToUri(targetDoc, uri)
            showToast(if (ok) "Saved as PDF" else "Could not save PDF")
        }
    }

    fun downloadDocumentsAsPdfToDownloads(docIds: List<String>) {
        startBatchDocumentExport(docIds, asPdf = true, destination = BatchExportDestination.DOWNLOADS, treeUri = null)
    }

    fun downloadDocumentsAsPdfToTree(docIds: List<String>, treeUri: Uri) {
        startBatchDocumentExport(docIds, asPdf = true, destination = BatchExportDestination.FOLDER, treeUri = treeUri)
    }

    fun downloadDocumentsAsMarkdownToDownloads(docIds: List<String>) {
        startBatchDocumentExport(docIds, asPdf = false, destination = BatchExportDestination.DOWNLOADS, treeUri = null)
    }

    fun downloadDocumentsAsMarkdownToTree(docIds: List<String>, treeUri: Uri) {
        startBatchDocumentExport(docIds, asPdf = false, destination = BatchExportDestination.FOLDER, treeUri = treeUri)
    }

    private fun startBatchDocumentExport(
        docIds: List<String>,
        asPdf: Boolean,
        destination: BatchExportDestination,
        treeUri: Uri?
    ) {
        if (docIds.isEmpty()) return
        if (batchExportJob?.isActive == true) {
            showToast("Export already in progress")
            return
        }
        val orderedIds = docIds.distinct()
        val formatLabel = if (asPdf) "PDF" else "Markdown"
        val mimeType = if (asPdf) "application/pdf" else "text/markdown"
        batchExportJob = viewModelScope.launch {
            val usedNames = HashSet<String>()
            var succeeded = 0
            var cancelled = false
            try {
                for ((index, id) in orderedIds.withIndex()) {
                    ensureActive()
                    val doc = loadDocumentForExport(id) ?: continue
                    val displayTitle = doc.title.ifBlank { "Untitled document" }
                    batchExportProgress = BatchExportProgress(
                        completed = index,
                        total = orderedIds.size,
                        currentTitle = displayTitle,
                        formatLabel = formatLabel
                    )
                    val suggested = if (asPdf) {
                        com.noteit.app.pdf.PdfExportManager.suggestedPdfFileName(doc.title, fallback = "document")
                    } else {
                        DocumentMarkdownExporter.suggestedMarkdownFileName(doc.title, fallback = "document")
                    }
                    val fileName = BatchExportNaming.uniqueFileName(suggested, usedNames)
                    val ok = when (destination) {
                        BatchExportDestination.DOWNLOADS ->
                            BatchFileExporter.writeToDownloadsSubfolder(
                                context = container.appContext,
                                fileName = fileName,
                                mimeType = mimeType
                            ) { out ->
                                if (asPdf) container.documentPdfExporter.exportToStream(doc, out)
                                else container.documentMarkdownExporter.exportToStream(doc, out)
                            }
                        BatchExportDestination.FOLDER -> {
                            val targetTree = treeUri ?: continue
                            BatchFileExporter.writeToTreeUri(
                                context = container.appContext,
                                treeUri = targetTree,
                                fileName = fileName,
                                mimeType = mimeType
                            ) { out ->
                                if (asPdf) container.documentPdfExporter.exportToStream(doc, out)
                                else container.documentMarkdownExporter.exportToStream(doc, out)
                            }
                        }
                    }
                    if (ok) succeeded++
                }
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                batchExportProgress = null
                showToast(
                    BatchExportNaming.formatSummary(
                        succeeded = succeeded,
                        total = orderedIds.size,
                        formatLabel = formatLabel,
                        destination = destination,
                        cancelled = cancelled
                    )
                )
            }
        }
    }

    suspend fun loadDocumentForExport(docId: String): TextDocument? =
        documentVm.document?.takeIf { it.id == docId }
            ?: secondaryDocumentVm.document?.takeIf { it.id == docId }
            ?: runCatching {
                store.flushPendingSaves()
                store.load(docId)
            }.getOrNull()

    override fun onCleared() {
        vmSlotA.dispose()
        vmSlotB.dispose()
        if (editorGateHeld) {
            editorGateHeld = false
            container.driveSyncManager.requestSyncAfterEditorExit()
        }
    }
}

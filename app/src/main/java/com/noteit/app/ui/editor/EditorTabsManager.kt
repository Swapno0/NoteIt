package com.noteit.app.ui.editor

import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.documents.DocumentStore
import com.noteit.app.model.EditorTab
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.EditorTabsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Lightweight app-level manager for Flexcil-style editor document tabs.
 * Stores only tiny metadata (notebookId + kind + lastPageIndex) — never pages, strokes, or bitmaps —
 * so keeping many tabs open across restarts uses virtually zero RAM.
 */
class EditorTabsManager(
    private val prefsRepo: UserPreferencesRepository,
    private val noteRepository: NoteRepository,
    private val documentStore: DocumentStore? = null,
    private val sessionStore: NotebookUiSessionStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(EditorTabsState())
    val state: StateFlow<EditorTabsState> = _state.asStateFlow()

    @Volatile private var hydrated = false
    private var pageIndexPersistJob: Job? = null

    init {
        scope.launch {
            val restored = runCatching { prefsRepo.current().editorTabs }.getOrDefault(EditorTabsState())
            synchronized(this@EditorTabsManager) {
                val current = _state.value
                val existingIds = current.tabs.mapTo(HashSet()) { it.notebookId }
                val mergedTabs = restored.tabs.filterNot { it.notebookId in existingIds } + current.tabs
                val mergedActive = current.activeNotebookId ?: restored.activeNotebookId ?: mergedTabs.lastOrNull()?.notebookId
                val next = EditorTabsState(tabs = mergedTabs, activeNotebookId = mergedActive)
                hydrated = true
                if (next != current) {
                    _state.value = next
                }
            }

            if (documentStore != null) {
                runCatching { documentStore.refresh() }
                combine(
                    noteRepository.observeNotebooks(),
                    documentStore.summaries,
                    documentStore.loaded
                ) { activeNotebooks, docSummaries, docsLoaded ->
                    val validNotebookIds = activeNotebooks.mapTo(HashSet()) { it.id }
                    val validDocIds = if (docsLoaded) {
                        docSummaries.filterNot { it.deleted }.mapTo(HashSet()) { it.id }
                    } else null
                    validNotebookIds to validDocIds
                }.collect { (validNotebookIds, validDocIds) ->
                    pruneAndPersist(validNotebookIds, validDocIds)
                }
            } else {
                noteRepository.observeNotebooks().collect { activeNotebooks ->
                    val validIds = activeNotebooks.mapTo(HashSet()) { it.id }
                    pruneAndPersist(validIds, null)
                }
            }
        }
    }

    private suspend fun pruneAndPersist(validNotebookIds: Set<String>, validDocumentIds: Set<String>?) {
        val updated = synchronized(this@EditorTabsManager) {
            val cur = _state.value
            val pruned = cur.pruneMissing(validNotebookIds, validDocumentIds)
            if (pruned != cur) {
                _state.value = pruned
                pruned
            } else null
        }
        if (updated != null) {
            runCatching { prefsRepo.setEditorTabs(updated) }
        }
    }

    fun openTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        updateAndPersist { current ->
            val alreadyOpen = current.tabs.any { it.notebookId == notebookId }
            val opened = current.openTab(notebookId, kind)
            if (!alreadyOpen && kind == EditorTabKind.NOTEBOOK) {
                val savedPage = sessionStore?.get(notebookId)?.lastPageIndex ?: 0
                if (savedPage > 0) opened.updatePageIndex(notebookId, savedPage) else opened
            } else {
                opened
            }
        }
    }

    fun openDocumentTab(documentId: String) = openTab(documentId, EditorTabKind.DOCUMENT)

    fun selectTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        updateAndPersist { it.selectTab(notebookId, kind) }
    }

    fun tabKindFor(id: String): EditorTabKind = _state.value.tabKindFor(id)

    fun updatePageIndex(notebookId: String, pageIndex: Int) {
        val changed = synchronized(this) {
            val cur = _state.value
            val updated = cur.updatePageIndex(notebookId, pageIndex)
            if (updated != cur) {
                _state.value = updated
                true
            } else {
                false
            }
        }
        if (changed && hydrated) {
            pageIndexPersistJob?.cancel()
            pageIndexPersistJob = scope.launch {
                delay(250L)
                val latest = synchronized(this@EditorTabsManager) { _state.value }
                runCatching { prefsRepo.setEditorTabs(latest) }
            }
        }
    }

    fun closeTab(notebookId: String): String? {
        val next = updateAndPersist { it.closeTab(notebookId) }
        return next.activeNotebookId
    }

    fun reorderTab(fromIndex: Int, toIndex: Int) {
        updateAndPersist { it.reorderTab(fromIndex, toIndex) }
    }

    fun pageIndexFor(notebookId: String): Int {
        val hasTab = _state.value.tabs.any { it.notebookId == notebookId }
        return if (hasTab) {
            _state.value.pageIndexFor(notebookId)
        } else {
            sessionStore?.get(notebookId)?.lastPageIndex ?: 0
        }
    }

    fun resumeTab(): EditorTab? = _state.value.activeTab()

    fun resumeNotebookId(): String? {
        val cur = _state.value
        return cur.activeNotebookId ?: cur.tabs.lastOrNull()?.notebookId
    }

    private fun updateAndPersist(transform: (EditorTabsState) -> EditorTabsState): EditorTabsState {
        val (changed, next) = synchronized(this) {
            val cur = _state.value
            val updated = transform(cur)
            if (updated != cur) {
                _state.value = updated
                true to updated
            } else {
                false to cur
            }
        }
        if (changed && hydrated) {
            pageIndexPersistJob?.cancel()
            scope.launch {
                runCatching { prefsRepo.setEditorTabs(next) }
            }
        }
        return next
    }
}

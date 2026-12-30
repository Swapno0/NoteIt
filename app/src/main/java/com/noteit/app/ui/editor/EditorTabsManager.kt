package com.noteit.app.ui.editor

import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lightweight app-level manager for Flexcil-style notebook & PDF editor tabs.
 * Stores only tiny metadata (notebookId + lastPageIndex) — never pages, strokes, or bitmaps —
 * and is strictly isolated from typed Document tabs.
 */
class EditorTabsManager(
    private val prefsRepo: UserPreferencesRepository,
    private val noteRepository: NoteRepository,
    private val sessionStore: NotebookUiSessionStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistMutex = Mutex()
    private val _state = MutableStateFlow(EditorTabsState())
    val state: StateFlow<EditorTabsState> = _state.asStateFlow()

    @Volatile private var hydrated = false
    @Volatile private var lastPersisted: EditorTabsState? = null
    private var pageIndexPersistJob: Job? = null

    private suspend fun persistLatest() {
        persistMutex.withLock {
            val latest = _state.value
            if (latest != lastPersisted) {
                runCatching {
                    prefsRepo.setEditorTabs(latest)
                    lastPersisted = latest
                }
            }
        }
    }

    init {
        scope.launch {
            val rawRestored = runCatching { prefsRepo.current().editorTabs }.getOrDefault(EditorTabsState())
            val restored = rawRestored.notebooksOnly()
            val strippedLegacyDocs = restored != rawRestored
            val toPersistAfterHydration = synchronized(this@EditorTabsManager) {
                val current = _state.value
                val existingIds = current.tabs.mapTo(HashSet()) { it.notebookId }
                val mergedTabs = restored.tabs.filterNot { it.notebookId in existingIds } + current.tabs
                val mergedActive = current.activeNotebookId ?: restored.activeNotebookId ?: mergedTabs.lastOrNull()?.notebookId
                val next = EditorTabsState(tabs = mergedTabs, activeNotebookId = mergedActive).notebooksOnly()
                hydrated = true
                if (next != current) {
                    _state.value = next
                }
                if (strippedLegacyDocs || next != restored) next else null
            }
            if (toPersistAfterHydration != null) {
                persistLatest()
            } else {
                persistMutex.withLock { lastPersisted = restored }
            }

            noteRepository.observeNotebooks().collect { activeNotebooks ->
                val validIds = activeNotebooks.mapTo(HashSet()) { it.id }
                pruneAndPersist(validIds)
            }
        }
    }

    private suspend fun pruneAndPersist(validNotebookIds: Set<String>) {
        val updated = synchronized(this@EditorTabsManager) {
            val cur = _state.value
            val pruned = cur.notebooksOnly().pruneMissing(validNotebookIds, validDocumentIds = emptySet())
            if (pruned != cur) {
                _state.value = pruned
                pruned
            } else null
        }
        if (updated != null) {
            persistLatest()
        }
    }

    fun openTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        if (kind != EditorTabKind.NOTEBOOK) return
        updateAndPersist { current ->
            val alreadyOpen = current.tabs.any { it.notebookId == notebookId && it.kind == EditorTabKind.NOTEBOOK }
            val opened = current.openTab(notebookId, EditorTabKind.NOTEBOOK)
            if (!alreadyOpen) {
                val savedPage = sessionStore?.get(notebookId)?.lastPageIndex ?: 0
                if (savedPage > 0) opened.updatePageIndex(notebookId, savedPage) else opened
            } else {
                opened
            }
        }
    }

    fun selectTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        if (kind != EditorTabKind.NOTEBOOK) return
        updateAndPersist { it.selectTab(notebookId, EditorTabKind.NOTEBOOK) }
    }

    fun tabKindFor(id: String): EditorTabKind = EditorTabKind.NOTEBOOK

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
                persistLatest()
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
                persistLatest()
            }
        }
        return next
    }
}

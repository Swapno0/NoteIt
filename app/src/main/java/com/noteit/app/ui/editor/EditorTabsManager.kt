package com.noteit.app.ui.editor

import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.EditorTabsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Lightweight app-level manager for Flexcil-style editor document tabs.
 * Stores only tiny metadata (notebookId + lastPageIndex) — never pages, strokes, or bitmaps —
 * so keeping many tabs open across restarts uses virtually zero RAM.
 */
class EditorTabsManager(
    private val prefsRepo: UserPreferencesRepository,
    private val noteRepository: NoteRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(EditorTabsState())
    val state: StateFlow<EditorTabsState> = _state.asStateFlow()

    @Volatile private var hydrated = false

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

            noteRepository.observeNotebooks().collect { activeNotebooks ->
                val validIds = activeNotebooks.mapTo(HashSet()) { it.id }
                val updated = synchronized(this@EditorTabsManager) {
                    val cur = _state.value
                    val pruned = cur.pruneMissing(validIds)
                    if (pruned != cur) {
                        _state.value = pruned
                        pruned
                    } else null
                }
                if (updated != null) {
                    runCatching { prefsRepo.setEditorTabs(updated) }
                }
            }
        }
    }

    fun openTab(notebookId: String) {
        updateAndPersist { it.openTab(notebookId) }
    }

    fun selectTab(notebookId: String) {
        updateAndPersist { it.selectTab(notebookId) }
    }

    fun updatePageIndex(notebookId: String, pageIndex: Int) {
        updateAndPersist { it.updatePageIndex(notebookId, pageIndex) }
    }

    fun closeTab(notebookId: String): String? {
        val next = updateAndPersist { it.closeTab(notebookId) }
        return next.activeNotebookId
    }

    fun reorderTab(fromIndex: Int, toIndex: Int) {
        updateAndPersist { it.reorderTab(fromIndex, toIndex) }
    }

    fun pageIndexFor(notebookId: String): Int {
        return _state.value.pageIndexFor(notebookId)
    }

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
            scope.launch {
                runCatching { prefsRepo.setEditorTabs(next) }
            }
        }
        return next
    }
}

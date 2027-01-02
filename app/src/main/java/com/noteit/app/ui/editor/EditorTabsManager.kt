package com.noteit.app.ui.editor

import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.documents.DocumentStore
import com.noteit.app.documents.DocumentTabsState
import com.noteit.app.model.EditorTab
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.EditorTabsState
import com.noteit.app.model.TabSplitConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Unified app-level manager for notebook, PDF, and typed Document editor tabs,
 * plus per-tab remembered split-screen configurations.
 * Stores only tiny metadata — never pages, strokes, bodies, or bitmaps.
 */
class EditorTabsManager(
    private val prefsRepo: UserPreferencesRepository,
    private val noteRepository: NoteRepository,
    private val sessionStore: NotebookUiSessionStore? = null,
    private val documentStore: DocumentStore? = null,
    private val splitMemoryStore: TabSplitMemoryStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistMutex = Mutex()
    private val _state = MutableStateFlow(EditorTabsState())
    val state: StateFlow<EditorTabsState> = _state.asStateFlow()

    @Volatile private var hydrated = false
    @Volatile private var lastPersisted: EditorTabsState? = null
    private var deferredPersistJob: Job? = null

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
            val prefs = runCatching { prefsRepo.current() }.getOrNull()
            val restored = prefs?.editorTabs ?: EditorTabsState()
            val legacyDocs = prefs?.documentTabs?.tabs.orEmpty().map { it.docId }.distinct()
            val legacyActiveDoc = prefs?.documentTabs?.activeDocId
            var migratedLegacyDocs = false

            val toPersistAfterHydration = synchronized(this@EditorTabsManager) {
                val current = _state.value
                val existingIds = current.tabs.mapTo(HashSet()) { it.notebookId }
                val mergedBase = restored.tabs.filterNot { it.notebookId in existingIds } + current.tabs
                val baseIds = mergedBase.mapTo(HashSet()) { it.notebookId }
                val migratedTabs = legacyDocs
                    .filterNot { it in baseIds }
                    .map { docId ->
                        EditorTab(
                            notebookId = docId,
                            kind = EditorTabKind.DOCUMENT,
                            split = splitMemoryStore?.get(docId, EditorTabKind.DOCUMENT)
                        )
                    }
                if (legacyDocs.isNotEmpty()) migratedLegacyDocs = true

                // Backfill remembered splits for any hydrated tabs missing an inline split.
                val combinedTabs = (mergedBase + migratedTabs).map { tab ->
                    if (tab.split == null) {
                        val remembered = splitMemoryStore?.get(tab.notebookId, tab.kind)
                        if (remembered != null) tab.copy(split = remembered) else tab
                    } else tab
                }
                val mergedActive = current.activeNotebookId
                    ?: restored.activeNotebookId
                    ?: legacyActiveDoc?.takeIf { id -> combinedTabs.any { it.notebookId == id } }
                    ?: combinedTabs.lastOrNull()?.notebookId
                val next = EditorTabsState(tabs = combinedTabs, activeNotebookId = mergedActive)
                hydrated = true
                if (next != current) {
                    _state.value = next
                }
                if (migratedLegacyDocs || next != restored) next else null
            }

            if (migratedLegacyDocs) {
                runCatching { prefsRepo.setDocumentTabs(DocumentTabsState()) }
            }
            if (toPersistAfterHydration != null) {
                persistLatest()
            } else {
                persistMutex.withLock { lastPersisted = restored }
            }

            if (documentStore != null) {
                if (!documentStore.loaded.value) {
                    runCatching { documentStore.refresh() }
                }
                combine(
                    noteRepository.observeNotebooks(),
                    documentStore.summaries,
                    documentStore.loaded
                ) { activeNotebooks, docSummaries, docsLoaded ->
                    val validNbIds = activeNotebooks.mapTo(HashSet()) { it.id }
                    val validDocIds = if (docsLoaded) {
                        docSummaries.filterNot { it.deleted }.mapTo(HashSet()) { it.id }
                    } else null
                    validNbIds to validDocIds
                }.collect { (validNbIds, validDocIds) ->
                    pruneAndPersist(validNbIds, validDocIds)
                }
            } else {
                combine(
                    noteRepository.observeNotebooks(),
                    flowOf(null as Set<String>?)
                ) { activeNotebooks, validDocIds ->
                    activeNotebooks.mapTo(HashSet()) { it.id } to validDocIds
                }.collect { (validNbIds, validDocIds) ->
                    pruneAndPersist(validNbIds, validDocIds)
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
            persistLatest()
        }
    }

    fun openTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        updateAndPersist { current ->
            val alreadyOpen = current.tabs.any { it.notebookId == notebookId }
            val initialSplit = if (!alreadyOpen) splitMemoryStore?.get(notebookId, kind) else null
            val opened = current.openTab(notebookId, kind, initialSplit = initialSplit)
            if (!alreadyOpen && kind == EditorTabKind.NOTEBOOK) {
                val savedPage = sessionStore?.get(notebookId)?.lastPageIndex ?: 0
                if (savedPage > 0) opened.updatePageIndex(notebookId, savedPage) else opened
            } else {
                opened
            }
        }
    }

    fun selectTab(notebookId: String, kind: EditorTabKind = EditorTabKind.NOTEBOOK) {
        updateAndPersist { current ->
            val alreadyOpen = current.tabs.any { it.notebookId == notebookId }
            if (alreadyOpen) {
                current.selectTab(notebookId, kind)
            } else {
                current.openTab(notebookId, kind, initialSplit = splitMemoryStore?.get(notebookId, kind))
            }
        }
    }

    fun tabKindFor(id: String): EditorTabKind = _state.value.tabKindFor(id)

    fun splitFor(tabId: String): TabSplitConfig? = _state.value.splitFor(tabId)

    fun updateSplit(
        tabId: String,
        kind: EditorTabKind,
        split: TabSplitConfig?,
        debounce: Boolean = false
    ) {
        if (split != null) {
            splitMemoryStore?.set(tabId, kind, split)
        } else {
            splitMemoryStore?.clear(tabId, kind)
        }
        val normalized = split?.copy(splitRatio = split.splitRatio.coerceIn(0.25f, 0.75f))
        val changed = synchronized(this) {
            val cur = _state.value
            val updated = cur.updateSplit(tabId, normalized)
            if (updated != cur) {
                _state.value = updated
                true
            } else false
        }
        if (changed && hydrated) {
            deferredPersistJob?.cancel()
            if (debounce) {
                deferredPersistJob = scope.launch {
                    delay(250L)
                    persistLatest()
                }
            } else {
                scope.launch { persistLatest() }
            }
        }
    }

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
            deferredPersistJob?.cancel()
            deferredPersistJob = scope.launch {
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
            deferredPersistJob?.cancel()
            scope.launch {
                persistLatest()
            }
        }
        return next
    }
}

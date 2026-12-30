package com.noteit.app.documents

import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.model.EditorTabKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
data class DocumentTab(val docId: String)

@Serializable
data class DocumentTabsState(
    val tabs: List<DocumentTab> = emptyList(),
    val activeDocId: String? = null
) {
    fun openTab(docId: String): DocumentTabsState {
        val existing = tabs.any { it.docId == docId }
        val nextTabs = if (existing) tabs else tabs + DocumentTab(docId = docId)
        return DocumentTabsState(tabs = nextTabs, activeDocId = docId)
    }

    fun selectTab(docId: String): DocumentTabsState {
        if (tabs.none { it.docId == docId }) return openTab(docId)
        return copy(activeDocId = docId)
    }

    fun activeTab(): DocumentTab? =
        activeDocId?.let { id -> tabs.firstOrNull { it.docId == id } } ?: tabs.lastOrNull()

    fun closeTab(docId: String): DocumentTabsState {
        val idx = tabs.indexOfFirst { it.docId == docId }
        if (idx < 0) return this
        val remaining = tabs.filterNot { it.docId == docId }
        val nextActive = when {
            remaining.isEmpty() -> null
            activeDocId == docId -> remaining[idx.coerceAtMost(remaining.lastIndex)].docId
            else -> activeDocId
        }
        return DocumentTabsState(tabs = remaining, activeDocId = nextActive)
    }

    fun pruneMissing(validDocIds: Set<String>): DocumentTabsState {
        val remaining = tabs.filter { it.docId in validDocIds }
        if (remaining.size == tabs.size && (activeDocId == null || remaining.any { it.docId == activeDocId })) {
            return this
        }
        val nextActive = activeDocId?.takeIf { id -> remaining.any { it.docId == id } }
            ?: remaining.lastOrNull()?.docId
        return DocumentTabsState(tabs = remaining, activeDocId = nextActive)
    }

    fun reorderTab(fromIndex: Int, toIndex: Int): DocumentTabsState {
        if (fromIndex == toIndex || fromIndex !in tabs.indices || toIndex !in tabs.indices) {
            return this
        }
        val reordered = tabs.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        return copy(tabs = reordered)
    }
}

/**
 * Lightweight app-level manager for document-only tabs.
 * Stores only docIds — never document bodies or media — and is completely isolated from notebook tabs.
 */
class DocumentTabsManager(
    private val prefsRepo: UserPreferencesRepository,
    private val documentStore: DocumentStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistMutex = Mutex()
    private val _state = MutableStateFlow(DocumentTabsState())
    val state: StateFlow<DocumentTabsState> = _state.asStateFlow()

    @Volatile private var hydrated = false
    @Volatile private var lastPersisted: DocumentTabsState? = null

    private suspend fun persistLatest() {
        persistMutex.withLock {
            val latest = _state.value
            if (latest != lastPersisted) {
                runCatching {
                    prefsRepo.setDocumentTabs(latest)
                    lastPersisted = latest
                }
            }
        }
    }

    init {
        scope.launch {
            val prefs = runCatching { prefsRepo.current() }.getOrNull()
            var restored = prefs?.documentTabs ?: DocumentTabsState()
            var migrated = false
            // One-time migration: move any legacy DOCUMENT tabs out of notebook EditorTabsState.
            if (restored.tabs.isEmpty() && prefs != null) {
                val legacyDocIds = prefs.editorTabs.tabs
                    .filter { it.kind == EditorTabKind.DOCUMENT }
                    .map { it.notebookId }
                    .distinct()
                if (legacyDocIds.isNotEmpty()) {
                    val legacyActive = prefs.editorTabs.activeNotebookId
                        ?.takeIf { it in legacyDocIds }
                        ?: legacyDocIds.last()
                    restored = DocumentTabsState(
                        tabs = legacyDocIds.map(::DocumentTab),
                        activeDocId = legacyActive
                    )
                    migrated = true
                }
            }
            val seedToPersist = synchronized(this@DocumentTabsManager) {
                val current = _state.value
                val existingIds = current.tabs.mapTo(HashSet()) { it.docId }
                val mergedTabs = restored.tabs.filterNot { it.docId in existingIds } + current.tabs
                val mergedActive = current.activeDocId ?: restored.activeDocId ?: mergedTabs.lastOrNull()?.docId
                val next = DocumentTabsState(tabs = mergedTabs, activeDocId = mergedActive)
                hydrated = true
                if (next != current) _state.value = next
                if (migrated || next != restored) next else null
            }
            if (seedToPersist != null) {
                persistLatest()
            } else {
                persistMutex.withLock { lastPersisted = restored }
            }

            runCatching { documentStore.refresh() }
            combine(documentStore.summaries, documentStore.loaded) { docSummaries, docsLoaded ->
                if (docsLoaded) docSummaries.filterNot { it.deleted }.mapTo(HashSet()) { it.id } else null
            }.collect { validIds ->
                if (validIds != null) {
                    val updated = synchronized(this@DocumentTabsManager) {
                        val cur = _state.value
                        val pruned = cur.pruneMissing(validIds)
                        if (pruned != cur) {
                            _state.value = pruned
                            pruned
                        } else null
                    }
                    if (updated != null) {
                        persistLatest()
                    }
                }
            }
        }
    }

    fun openTab(docId: String) {
        updateAndPersist { it.openTab(docId) }
    }

    fun selectTab(docId: String) {
        updateAndPersist { it.selectTab(docId) }
    }

    fun closeTab(docId: String): String? {
        val next = updateAndPersist { it.closeTab(docId) }
        return next.activeDocId
    }

    fun reorderTab(fromIndex: Int, toIndex: Int) {
        updateAndPersist { it.reorderTab(fromIndex, toIndex) }
    }

    fun resumeDocId(): String? {
        val cur = _state.value
        return cur.activeDocId ?: cur.tabs.lastOrNull()?.docId
    }

    private fun updateAndPersist(transform: (DocumentTabsState) -> DocumentTabsState): DocumentTabsState {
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
                persistLatest()
            }
        }
        return next
    }
}

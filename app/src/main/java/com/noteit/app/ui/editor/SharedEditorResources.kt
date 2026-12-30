package com.noteit.app.ui.editor

import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Single app-wide editor memory, IO dispatcher, dirty-page tracking, and live mutation bus shared
 * by Primary, Split-Screen, and Floating Popup [EditorViewModel] instances.
 */
class SharedEditorResources(
    maxContentBytes: Int,
    private val onEvictDirtyPage: (notebookId: String, pageId: String, content: PageContent) -> Unit
) {
    data class DirtyPageEntry(
        val notebookId: String,
        val pageId: String,
        val content: PageContent,
        val revision: Long
    )

    val registry = SharedPaneRegistry()

    private val revisionGen = AtomicLong(0L)
    private val dirtyPages = ConcurrentHashMap<String, DirtyPageEntry>()
    private val inFlightDetachedSaves = ConcurrentHashMap<String, AtomicInteger>()
    private val lastSavedRevisions = ConcurrentHashMap<String, Long>()
    private val contentStamps = ConcurrentHashMap<String, String>()
    private val supersededStamps = ConcurrentHashMap<String, MutableSet<String>>()
    private val lastSavedFingerprints = ConcurrentHashMap<String, String>()
    val inFlightRasterLoads: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @OptIn(ExperimentalCoroutinesApi::class)
    val decodeDispatcher = Dispatchers.Default.limitedParallelism(2)

    @OptIn(ExperimentalCoroutinesApi::class)
    val rasterIoDispatcher = Dispatchers.IO.limitedParallelism(2)

    @OptIn(ExperimentalCoroutinesApi::class)
    val idleWarmupDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val _liveUpdates = MutableSharedFlow<LivePageUpdate>(extraBufferCapacity = 64)
    val liveUpdates: SharedFlow<LivePageUpdate> = _liveUpdates.asSharedFlow()

    val contentCache = WeightedPageContentCache(
        maxBytes = maxContentBytes,
        onEvicted = { pageId, _ ->
            val dirty = dirtyPages.remove(pageId)
            if (dirty != null) {
                beginDetachedSave(pageId)
                onEvictDirtyPage(dirty.notebookId, pageId, dirty.content)
            }
        },
        isProtectedOnPut = ::isDirtyOrSaving
    )

    fun getCached(pageId: String): PageContent? =
        dirtyPages[pageId]?.content ?: contentCache.get(pageId)

    fun isSupersededStamp(pageId: String, rawContentJson: String): Boolean {
        val stamp = PageBinaryCache.computeContentStamp(rawContentJson)
        return supersededStamps[pageId]?.contains(stamp) == true
    }

    fun hasSupersededStamps(): Boolean = supersededStamps.isNotEmpty()

    fun confirmPersistedStamp(pageId: String, rawContentJson: String) {
        if (isDirtyOrSaving(pageId)) return
        val stamp = PageBinaryCache.computeContentStamp(rawContentJson)
        if (contentStamps[pageId] == stamp) {
            supersededStamps.remove(pageId)
        }
    }

    fun getCleanIfStampMatches(pageId: String, rawContentJson: String): PageContent? {
        if (isDirtyOrSaving(pageId)) return getCached(pageId)
        val expectedStamp = PageBinaryCache.computeContentStamp(rawContentJson)
        if (contentStamps[pageId] == expectedStamp ||
            supersededStamps[pageId]?.contains(expectedStamp) == true
        ) {
            return contentCache.get(pageId)
        }
        return null
    }

    fun putClean(
        pageId: String,
        rawContentJson: String,
        content: PageContent,
        fingerprint: String? = null
    ) {
        if (isDirtyOrSaving(pageId) || isSupersededStamp(pageId, rawContentJson)) return
        contentStamps[pageId] = PageBinaryCache.computeContentStamp(rawContentJson)
        if (fingerprint != null) {
            lastSavedFingerprints[pageId] = fingerprint
        }
        contentCache.put(pageId, content)
    }

    /**
     * Records a live edit from [sourcePaneId], marks [pageId] dirty with a monotonic revision,
     * caches the content immediately, and broadcasts it to any sibling pane displaying the same notebook.
     */
    fun putLiveEdit(
        notebookId: String,
        pageId: String,
        content: PageContent,
        sourcePaneId: String,
        previousContentJson: String? = null
    ): Long {
        if (previousContentJson != null) {
            contentStamps.putIfAbsent(pageId, PageBinaryCache.computeContentStamp(previousContentJson))
        }
        val revision = revisionGen.incrementAndGet()
        dirtyPages[pageId] = DirtyPageEntry(notebookId, pageId, content, revision)
        contentCache.put(pageId, content)
        _liveUpdates.tryEmit(
            LivePageUpdate(
                notebookId = notebookId,
                pageId = pageId,
                content = content,
                sourcePaneId = sourcePaneId,
                revision = revision
            )
        )
        return revision
    }

    /**
     * Stores an already-committed external mutation (e.g. cross-page move), marks it dirty with
     * a monotonic revision, and notifies sibling panes. Returns the allocated revision.
     */
    fun putExternalContent(
        notebookId: String,
        pageId: String,
        content: PageContent,
        sourcePaneId: String
    ): Long {
        val revision = revisionGen.incrementAndGet()
        dirtyPages[pageId] = DirtyPageEntry(notebookId, pageId, content, revision)
        contentCache.put(pageId, content)
        _liveUpdates.tryEmit(
            LivePageUpdate(
                notebookId = notebookId,
                pageId = pageId,
                content = content,
                sourcePaneId = sourcePaneId,
                revision = revision
            )
        )
        return revision
    }

    /**
     * Records a completed persistence write. Uses [ConcurrentHashMap.compute] so a newer edit
     * made on any pane while the save was in flight is NEVER erroneously cleared, and ignores
     * older out-of-order writes whose [savedRevision] is not newer than the last saved revision.
     */
    fun markSaved(
        pageId: String,
        storedJson: String,
        savedContent: PageContent,
        savedRevision: Long?,
        fingerprint: String
    ) {
        if (savedRevision != null) {
            var isStale = false
            lastSavedRevisions.compute(pageId) { _, prev ->
                if (prev != null && prev >= savedRevision) {
                    isStale = true
                    prev
                } else {
                    savedRevision
                }
            }
            if (isStale) return
        }
        val newStamp = PageBinaryCache.computeContentStamp(storedJson)
        val previousStamp = contentStamps.put(pageId, newStamp)
        supersededStamps.compute(pageId) { _, existing ->
            val set = existing ?: ConcurrentHashMap.newKeySet()
            if (previousStamp != null && previousStamp != newStamp) {
                set.add(previousStamp)
            } else if (previousStamp == null && newStamp != "empty") {
                set.add("empty")
            }
            set.remove(newStamp)
            set.takeIf { it.isNotEmpty() }
        }
        lastSavedFingerprints[pageId] = fingerprint
        var superseded = false
        dirtyPages.compute(pageId) { _, existing ->
            when {
                existing == null -> null
                savedRevision == null || existing.revision == savedRevision -> null
                else -> {
                    superseded = true
                    existing
                }
            }
        }
        if (!superseded) {
            contentCache.put(pageId, savedContent)
        }
    }

    fun snapshotDirtyForNotebook(notebookId: String): List<DirtyPageEntry> =
        dirtyPages.values.filter { it.notebookId == notebookId }

    fun clearDirtyIfRevisionMatches(pageId: String, revision: Long) {
        dirtyPages.computeIfPresent(pageId) { _, existing ->
            if (existing.revision == revision) null else existing
        }
    }

    fun beginDetachedSave(pageId: String) {
        inFlightDetachedSaves.computeIfAbsent(pageId) { AtomicInteger(0) }.incrementAndGet()
    }

    fun endDetachedSave(pageId: String) {
        inFlightDetachedSaves.computeIfPresent(pageId) { _, count ->
            if (count.decrementAndGet() <= 0) null else count
        }
    }

    fun isDirty(pageId: String): Boolean = dirtyPages.containsKey(pageId)

    fun hasInFlightSave(pageId: String): Boolean = (inFlightDetachedSaves[pageId]?.get() ?: 0) > 0

    fun isDirtyOrSaving(pageId: String): Boolean = isDirty(pageId) || hasInFlightSave(pageId)

    fun lastSavedFingerprint(pageId: String): String? = lastSavedFingerprints[pageId]

    fun setLastSavedFingerprint(pageId: String, fingerprint: String) {
        lastSavedFingerprints[pageId] = fingerprint
    }

    fun removePage(pageId: String) {
        dirtyPages.remove(pageId)
        lastSavedRevisions.remove(pageId)
        contentStamps.remove(pageId)
        supersededStamps.remove(pageId)
        lastSavedFingerprints.remove(pageId)
        contentCache.remove(pageId)
    }

    fun isProtectedFromEviction(pageId: String): Boolean =
        registry.isActiveInAnyPane(pageId) || isDirtyOrSaving(pageId)

    fun trimCleanEntries(targetBytes: Int) {
        contentCache.trimCleanEntries(targetBytes, ::isProtectedFromEviction)
    }

    fun trimCleanEntriesForLowMemory() {
        trimCleanEntries(0)
    }
}

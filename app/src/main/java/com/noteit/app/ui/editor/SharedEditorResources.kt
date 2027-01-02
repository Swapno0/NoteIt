package com.noteit.app.ui.editor

import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Single app-wide editor memory, IO dispatcher, dirty-page tracking, and live mutation bus shared
 * by Primary, Split-Screen, and Floating Popup [EditorViewModel] instances.
 */
class SharedEditorResources(
    maxContentBytes: Int,
    private val onEvictDirtyPage: (notebookId: String, pageId: String, content: PageContent, revision: Long) -> Unit
) {
    companion object {
        fun computeContentFingerprint(raw: String): String {
            if (raw.isEmpty()) return "0:"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2 + 12)
            sb.append(raw.length).append(':')
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }
    }

    data class DirtyPageEntry(
        val notebookId: String,
        val pageId: String,
        val content: PageContent,
        val revision: Long
    )

    val registry = SharedPaneRegistry()

    private val revisionGen = AtomicLong(0L)
    private val dirtyPages = ConcurrentHashMap<String, DirtyPageEntry>()
    private val inFlightSaveRevisions = ConcurrentHashMap<String, MutableSet<Long>>()
    private val lastSavedRevisions = ConcurrentHashMap<String, Long>()
    private val latestStoredRefs = ConcurrentHashMap<String, String>()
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

    private val _liveUpdates = MutableSharedFlow<LivePageUpdate>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val liveUpdates: SharedFlow<LivePageUpdate> = _liveUpdates.asSharedFlow()

    val contentCache = WeightedPageContentCache(
        maxBytes = maxContentBytes,
        onEvicted = { pageId, _ ->
            val dirty = dirtyPages[pageId]
            if (dirty != null && beginSave(pageId, dirty.revision)) {
                onEvictDirtyPage(dirty.notebookId, pageId, dirty.content, dirty.revision)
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
     * Records a completed persistence write. Uses [ConcurrentHashMap.compute] so a newer edit
     * made on any pane while the save was in flight is NEVER erroneously cleared, and ignores
     * older out-of-order writes whose [savedRevision] is not newer than the last saved revision.
     */
    fun markSaved(
        pageId: String,
        storedJson: String,
        savedContent: PageContent,
        savedRevision: Long,
        fingerprint: String
    ) {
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
        latestStoredRefs[pageId] = storedJson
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
                existing.revision == savedRevision -> null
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

    fun latestPersistedContentJson(pageId: String): String? = latestStoredRefs[pageId]

    fun clearSupersededStamps(pageId: String) {
        supersededStamps.remove(pageId)
    }

    fun snapshotDirtyForNotebook(notebookId: String): List<DirtyPageEntry> =
        dirtyPages.values.filter { it.notebookId == notebookId }

    fun clearDirtyIfRevisionMatches(pageId: String, revision: Long) {
        dirtyPages.computeIfPresent(pageId) { _, existing ->
            if (existing.revision == revision) null else existing
        }
    }

    fun beginSave(pageId: String, revision: Long): Boolean {
        var claimed = false
        inFlightSaveRevisions.compute(pageId) { _, existing ->
            val lastSaved = lastSavedRevisions[pageId]
            if (lastSaved != null && revision <= lastSaved) {
                claimed = false
                existing
            } else if (existing != null && existing.any { it >= revision }) {
                claimed = false
                existing
            } else {
                val set = existing ?: ConcurrentHashMap.newKeySet()
                set.add(revision)
                claimed = true
                set
            }
        }
        return claimed
    }

    fun endSave(pageId: String, revision: Long) {
        inFlightSaveRevisions.computeIfPresent(pageId) { _, set ->
            set.remove(revision)
            set.takeIf { it.isNotEmpty() }
        }
    }

    fun isDirty(pageId: String): Boolean = dirtyPages.containsKey(pageId)

    fun hasInFlightSave(pageId: String): Boolean = inFlightSaveRevisions[pageId]?.isNotEmpty() == true

    fun isDirtyOrSaving(pageId: String): Boolean = isDirty(pageId) || hasInFlightSave(pageId)

    fun lastSavedFingerprint(pageId: String): String? = lastSavedFingerprints[pageId]

    fun setLastSavedFingerprint(pageId: String, fingerprint: String) {
        lastSavedFingerprints[pageId] = fingerprint
    }

    fun removePage(pageId: String) {
        dirtyPages.remove(pageId)
        inFlightSaveRevisions.remove(pageId)
        lastSavedRevisions.remove(pageId)
        latestStoredRefs.remove(pageId)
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

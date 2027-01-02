package com.noteit.app.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.DeviceMemoryBudgets
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.PageRasterKey
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.ink.SyncedBlockMerger
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.EraserMode
import com.noteit.app.model.InkStroke
import com.noteit.app.model.NotionColor
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.NotionTemplates
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ShapeType
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.pdf.PdfImportResult
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

internal fun computeContentFingerprint(raw: String): String =
    SharedEditorResources.computeContentFingerprint(raw)

data class EditorUiState(
    val notebook: NotebookEntity? = null,
    val pages: List<PageEntity> = emptyList(),
    val currentPageIndex: Int = 0,
    val currentContent: PageContent = PageContent(),
    val pageRead: PageRead = PageRead.LOADING,
    val contentVersion: Long = 0L,
    val discardPendingStrokesToken: Long = 0L,
    val toolConfig: CanvasToolConfig = CanvasToolConfig(),
    val activeSelection: SelectionSet = SelectionSet(),
    val selectedBlockId: String? = null,
    val selectedImageId: String? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasClipboard: Boolean = false,
    val zoomPercent: Int = 100,
    val resetZoomTrigger: Int = 0,
    val pageJumpToken: Int = 0,
    val isFullscreen: Boolean = false,
    val toolbarDock: ToolbarDockPosition = ToolbarDockPosition.FLOATING,
    val toolbarConfig: ToolbarConfig = ToolbarConfig(),
    val openPopoverTool: ToolType? = null,
    val secondaryNotebookId: String? = null,
    val secondaryCurrentPageIndex: Int = 0,
    val secondaryTargetPageIndex: Int? = null,
    val secondaryJumpToken: Int = 0,
    val isSecondarySplitMode: Boolean = false,
    val isSecondaryMinimized: Boolean = false,
    val statusMessage: String? = null
) {
    // Carry only workspace settings. The primary page, ink and selection belong to the old tab.
    fun forPrimaryTab(pageIndex: Int) = EditorUiState(
        currentPageIndex = pageIndex,
        toolbarDock = toolbarDock,
        toolbarConfig = toolbarConfig,
        isFullscreen = isFullscreen,
        toolConfig = CanvasToolConfig(pageScrollDirection = toolConfig.pageScrollDirection),
        secondaryNotebookId = secondaryNotebookId,
        secondaryCurrentPageIndex = secondaryCurrentPageIndex,
        secondaryTargetPageIndex = secondaryTargetPageIndex,
        secondaryJumpToken = secondaryJumpToken,
        isSecondarySplitMode = isSecondarySplitMode,
        isSecondaryMinimized = isSecondaryMinimized
    )
}

class EditorViewModel(
    private val container: AppContainer,
    val notebookId: String,
    initialState: EditorUiState? = null,
    initialPaneRole: EditorPaneRole = EditorPaneRole.PRIMARY
) : ViewModel() {

    companion object {
        private const val TAB_PAGE_INDEX_DEBOUNCE_MS = 250L
    }

    private val repo = container.noteRepository
    private val prefsRepo = container.preferencesRepository
    private val shared = container.sharedEditorResources

    private val paneId = "${initialPaneRole.name}-${UUID.randomUUID()}"
    @Volatile private var currentPaneRole: EditorPaneRole = initialPaneRole
    private val isPrimary: Boolean get() = currentPaneRole == EditorPaneRole.PRIMARY
    @Volatile private var prefetchPriority: PanePrefetchPriority =
        if (initialPaneRole == EditorPaneRole.PRIMARY) PanePrefetchPriority.ACTIVE
        else PanePrefetchPriority.RESTING
    private val _prefetchBudget = MutableStateFlow(
        EditorPanePolicy.prefetchBudget(initialPaneRole, prefetchPriority)
    )
    val prefetchBudget: StateFlow<PanePrefetchBudget> = _prefetchBudget.asStateFlow()

    private val _isNotebookUnavailable = MutableStateFlow(false)
    val isNotebookUnavailable: StateFlow<Boolean> = _isNotebookUnavailable.asStateFlow()

    private val memoryProfile = container.memoryProfile
    private val undoBudgetBytesPerPage = DeviceMemoryBudgets.undoBudgetBytesPerPage(memoryProfile)
    private val undoMaxSteps = DeviceMemoryBudgets.undoMaxSteps(memoryProfile)
    private var idleWarmupJob: Job? = null
    private val cacheUpdatedListeners = CopyOnWriteArraySet<() -> Unit>()
    private val undoManagers = LruCache<String, UndoRedoManager>(DeviceMemoryBudgets.maxUndoPages(memoryProfile))
    private val failedReads = mutableSetOf<String>()
    private val decodeTracker = PageDecodeJobTracker()
    private var latestSyncedBlocks: Map<String, SyncedBlockPayload> = emptyMap()
    @Volatile private var latestSyncedBlocksHash: Int = 0
    @Volatile private var pendingJumpPageIndex: Int? = null
    private data class CachedRasterKey(
        val contentJson: String,
        val template: String,
        val paperColorHex: String,
        val widthPt: Float,
        val heightPt: Float,
        val syncedBlocksHash: Int,
        val themeFontTag: String,
        val key: PageRasterKey
    )
    private val rasterKeyCache = ConcurrentHashMap<String, CachedRasterKey>()
    private var saveJob: Job? = null
    private var tabIndexDebounceJob: Job? = null
    private var zoomPersistJob: Job? = null
    private var versionCounter = 1L

    private val _state = MutableStateFlow(run {
        val saved = container.notebookSessionStore.get(notebookId)
        val allowedTools: Set<ToolType>? = if (isPrimary) null else ToolbarConfig.SECONDARY_ALLOWED_TOOLS
        val fallbackTool = if (isPrimary) null else SecondaryTools.pen
        val base = initialState ?: EditorUiState(
            currentPageIndex = if (isPrimary) {
                container.tabsManager.pageIndexFor(notebookId)
            } else {
                saved.lastPageIndex
            }
        )
        base.copy(
            zoomPercent = NotebookUiSessionCodec.clampZoomPercent(saved.zoomPercent),
            toolConfig = NotebookUiSessionCodec.applyToToolConfig(
                base = base.toolConfig,
                saved = saved,
                allowedTools = allowedTools,
                fallbackTool = fallbackTool
            )
        )
    })
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    private var lastFocusedPageIndex = _state.value.currentPageIndex
    private var scrollDirection = ScrollDirection.NONE

    private val _cachedPageVersion = MutableStateFlow(0L)
    val cachedPageVersion: StateFlow<Long> = _cachedPageVersion.asStateFlow()

    private val _scrollDisplayPageIndex = MutableStateFlow(_state.value.currentPageIndex)
    val scrollDisplayPageIndex: StateFlow<Int> = _scrollDisplayPageIndex.asStateFlow()

    fun registerCacheInvalidator(listener: () -> Unit): () -> Unit {
        cacheUpdatedListeners.add(listener)
        return { cacheUpdatedListeners.remove(listener) }
    }

    private fun notifyCacheUpdated() {
        for (listener in cacheUpdatedListeners) {
            listener()
        }
    }

    private inline fun <T> withBackgroundThreadPriority(block: () -> T): T {
        val prev = runCatching { android.os.Process.getThreadPriority(android.os.Process.myTid()) }.getOrNull()
        if (prev != null) {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        }
        return try {
            block()
        } finally {
            if (prev != null) {
                runCatching { android.os.Process.setThreadPriority(prev) }
            }
        }
    }

    /**
     * Lightweight scroll-seam hint from HandwritingCanvasView during active drags/flings:
     * updates live page badge and streams cached disk rasters ONLY (defers heavy decode and
     * C++ tessellation until the scroll settles so 120 Hz flinging stays uncontended).
     */
    fun onScrollPageHint(index: Int) {
        val pages = _state.value.pages
        if (pages.isEmpty()) return
        val safe = index.coerceIn(pages.indices)
        _scrollDisplayPageIndex.value = safe
        scrollDirection = PagePrefetchPlanner.computeDirection(lastFocusedPageIndex, safe)
        lastFocusedPageIndex = safe
        prefetchRastersFromDisk(pages, safe, allowDecodeFallback = false)
    }

    fun setPaneRole(role: EditorPaneRole) {
        if (role == currentPaneRole) return
        currentPaneRole = role
        val nextBudget = EditorPanePolicy.prefetchBudget(role, prefetchPriority)
        _prefetchBudget.value = nextBudget
        if (!nextBudget.allowIdleNotebookWarmup) {
            idleWarmupJob?.cancel()
        }
        val pages = _state.value.pages
        if (pages.isNotEmpty()) {
            if (prefetchPriority == PanePrefetchPriority.ACTIVE) {
                prefetchNeighbors(pages, _state.value.currentPageIndex)
            } else {
                trimDecodeWindowToCurrentBudget(pages, _state.value.currentPageIndex)
            }
        }
    }

    fun setPrefetchPriority(priority: PanePrefetchPriority) {
        if (priority == prefetchPriority) return
        prefetchPriority = priority
        val nextBudget = EditorPanePolicy.prefetchBudget(currentPaneRole, priority)
        _prefetchBudget.value = nextBudget
        val pages = _state.value.pages
        if (priority == PanePrefetchPriority.RESTING) {
            idleWarmupJob?.cancel()
            if (pages.isNotEmpty()) {
                trimDecodeWindowToCurrentBudget(pages, _state.value.currentPageIndex)
            }
        } else if (pages.isNotEmpty()) {
            prefetchNeighbors(pages, _state.value.currentPageIndex)
            if (nextBudget.allowIdleNotebookWarmup) {
                scheduleNotebookWarmup(pages)
            }
        }
    }

    private fun trimDecodeWindowToCurrentBudget(pages: List<PageEntity>, centerIndex: Int) {
        val budget = _prefetchBudget.value
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = pages.size,
            activeIndex = centerIndex,
            direction = scrollDirection,
            aheadRadius = budget.decodeAhead,
            behindRadius = budget.decodeBehind
        )
        val keepIds = HashSet<String>(window.size)
        for (idx in window) {
            pages.getOrNull(idx)?.let { keepIds.add(it.id) }
        }
        decodeTracker.cancelOutsideWindow(keepIds)
    }

    private fun updateRegistryPdfs(notebook: NotebookEntity?, pages: List<PageEntity>) {
        val pdfNames = buildSet {
            notebook?.pdfFileName?.let { add(it) }
            pages.forEach { p -> p.pdfFileName?.let { add(it) } }
        }
        shared.registry.setOpenPdfs(paneId, pdfNames)
    }

    val penPresets: StateFlow<List<PenPresetEntity>> = repo.observePenPresets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allNotebooks: StateFlow<List<NotebookEntity>> by lazy {
        repo.observeNotebooks()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    }

    val imageDir: File get() = repo.imageDir

    init {
        if (isPrimary) {
            container.tabsManager.openTab(notebookId)
            container.driveSyncManager.setEditorActive(true, com.noteit.app.sync.DriveSyncManager.NOTEBOOK_EDITOR_HOLDER)
        }
        viewModelScope.launch {
            _state.map { it.currentPageIndex }.distinctUntilChanged().collect { idx ->
                _scrollDisplayPageIndex.value = idx
            }
        }
        viewModelScope.launch {
            ThemeTypefaces.fontTagFlow.drop(1).collect {
                rasterKeyCache.clear()
                val cur = _state.value
                if (cur.pages.isNotEmpty()) {
                    prefetchNeighbors(cur.pages, cur.currentPageIndex)
                }
            }
        }
        viewModelScope.launch {
            shared.liveUpdates.collect { update ->
                if (!update.shouldDeliverTo(notebookId, paneId)) return@collect
                notifyCacheUpdated()
                val cur = _state.value
                val activePage = cur.pages.getOrNull(cur.currentPageIndex)
                undoManagers.remove(update.pageId)
                if (activePage?.id == update.pageId) {
                    val latestContent = shared.getCached(update.pageId) ?: update.content
                    val merged = SyncedBlockMerger.mergeIntoPage(latestContent, latestSyncedBlocks)
                    if (merged != cur.currentContent || cur.pageRead != PageRead.READY) {
                        val validBlockId = cur.selectedBlockId?.takeIf { id -> merged.blocks.any { it.id == id } }
                        val validImageId = cur.selectedImageId?.takeIf { id -> merged.images.any { it.id == id } }
                        _state.value = cur.copy(
                            pageRead = PageRead.READY,
                            currentContent = merged,
                            contentVersion = ++versionCounter,
                            discardPendingStrokesToken = cur.discardPendingStrokesToken + 1L,
                            selectedBlockId = validBlockId,
                            selectedImageId = validImageId,
                            canUndo = false,
                            canRedo = false
                        )
                    } else if (cur.canUndo || cur.canRedo) {
                        _state.value = cur.copy(canUndo = false, canRedo = false)
                    }
                }
            }
        }
        viewModelScope.launch {
            if (isPrimary) {
                repo.touchOpened(notebookId)
            }
            val prefs = prefsRepo.current()
            _state.value = _state.value.copy(
                toolbarDock = if (isPrimary) prefs.toolbarDockPosition else _state.value.toolbarDock,
                toolbarConfig = if (isPrimary) prefs.toolbarConfig else _state.value.toolbarConfig,
                toolConfig = _state.value.toolConfig.copy(
                    palmRejectionMode = prefs.palmRejectionMode,
                    pageScrollDirection = prefs.pageScrollDirection,
                    motionPredictionEnabled = prefs.motionPredictionEnabled,
                    autoShapeSnapEnabled = prefs.autoShapeSnapEnabled
                )
            )
            prefsRepo.preferencesFlow.collect { updated ->
                val cur = _state.value
                val toolChanged = cur.toolConfig.palmRejectionMode != updated.palmRejectionMode ||
                    cur.toolConfig.pageScrollDirection != updated.pageScrollDirection ||
                    cur.toolConfig.motionPredictionEnabled != updated.motionPredictionEnabled ||
                    cur.toolConfig.autoShapeSnapEnabled != updated.autoShapeSnapEnabled
                val dockOrBarChanged = isPrimary &&
                    (cur.toolbarDock != updated.toolbarDockPosition || cur.toolbarConfig != updated.toolbarConfig)
                if (toolChanged || dockOrBarChanged) {
                    _state.value = cur.copy(
                        toolbarDock = if (isPrimary) updated.toolbarDockPosition else cur.toolbarDock,
                        toolbarConfig = if (isPrimary) updated.toolbarConfig else cur.toolbarConfig,
                        toolConfig = cur.toolConfig.copy(
                            palmRejectionMode = updated.palmRejectionMode,
                            pageScrollDirection = updated.pageScrollDirection,
                            motionPredictionEnabled = updated.motionPredictionEnabled,
                            autoShapeSnapEnabled = updated.autoShapeSnapEnabled
                        )
                    )
                }
            }
        }

        viewModelScope.launch {
            container.clipboard.collect { item ->
                _state.value = _state.value.copy(hasClipboard = item != null)
            }
        }

        viewModelScope.launch {
            repo.observeNotebook(notebookId).collect { nb ->
                if (!isPrimary && (nb == null || nb.isDeleted)) {
                    _isNotebookUnavailable.value = true
                }
                _state.value = _state.value.copy(notebook = nb)
                updateRegistryPdfs(nb, _state.value.pages)
            }
        }

        viewModelScope.launch {
            container.memoryTrimGeneration.collect { gen ->
                if (gen > 0) {
                    shared.trimCleanEntries(DeviceMemoryBudgets.sharedPageContentBudgetBytes(memoryProfile) / 4)
                    val trimmedUndoBudget = undoBudgetBytesPerPage / 4
                    undoManagers.snapshot().values.forEach { it.trimToBytes(trimmedUndoBudget) }
                }
            }
        }

        viewModelScope.launch {
            combine(repo.observePages(notebookId), repo.observeSyncedBlocks()) { pages, syncedMap ->
                pages to syncedMap
            }.collect { (pages, syncedMap) ->
                latestSyncedBlocks = syncedMap
                latestSyncedBlocksHash = syncedMap.hashCode()
                updateRegistryPdfs(_state.value.notebook, pages)
                if (shared.hasSupersededStamps()) {
                    for (p in pages) {
                        shared.confirmPersistedStamp(p.id, p.contentJson)
                    }
                }
                val curBefore = _state.value
                // Compute fingerprints off the Main thread so Room updates never stall active scrolling.
                val changedNeighbors = ArrayList<PageEntity>()
                pages.forEachIndexed { index, page ->
                    val before = curBefore.pages.getOrNull(index)
                    if (before?.id == page.id && before.contentJson != page.contentJson &&
                        !shared.isDirtyOrSaving(page.id) &&
                        !shared.isSupersededStamp(page.id, page.contentJson)
                    ) {
                        changedNeighbors.add(page)
                    }
                }
                val requestedIdx = pendingJumpPageIndex?.also { pendingJumpPageIndex = null }
                    ?: curBefore.currentPageIndex
                val safeIdxBefore = requestedIdx.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                val page = pages.getOrNull(safeIdxBefore)
                shared.registry.setActivePage(paneId, page?.id)

                // Publish the page list immediately on notebook entry so cached L1/L2 page rasters
                // paint on frame 1-2 (~8-12 ms) instead of waiting behind JSON/binary decoding.
                if (curBefore.pages.isEmpty() && pages.isNotEmpty()) {
                    _state.value = curBefore.copy(
                        pages = pages,
                        currentPageIndex = safeIdxBefore,
                        pageJumpToken = if (safeIdxBefore != curBefore.currentPageIndex) curBefore.pageJumpToken + 1 else curBefore.pageJumpToken
                    )
                    prefetchRastersFromDisk(pages, safeIdxBefore)
                }

                val (neighborFingerprints, pageFingerprint) = withContext(Dispatchers.Default) {
                    val map = if (changedNeighbors.isNotEmpty()) {
                        changedNeighbors.associate { it.id to computeContentFingerprint(it.contentJson) }
                    } else emptyMap()
                    val activeFp = page?.let { map[it.id] ?: computeContentFingerprint(it.contentJson) }
                    map to activeFp
                }
                // Discard stale cached ink when another writer edits a neighboring page on disk.
                for (changed in changedNeighbors) {
                    if (!shared.isDirtyOrSaving(changed.id) &&
                        !shared.isSupersededStamp(changed.id, changed.contentJson) &&
                        neighborFingerprints[changed.id] != shared.lastSavedFingerprint(changed.id)
                    ) {
                        failedReads.remove(changed.id)
                        shared.removePage(changed.id)
                    }
                }
                val isNewPage = page?.id != curBefore.pages.getOrNull(curBefore.currentPageIndex)?.id
                var isSuperseded = page != null && shared.isSupersededStamp(page.id, page.contentJson)
                var recoveredSuperseded = false
                if (page != null && isSuperseded && shared.getCached(page.id) == null) {
                    val latestRef = shared.latestPersistedContentJson(page.id)
                    if (latestRef != null) {
                        val decodedLatest = withContext(shared.decodeDispatcher) {
                            PageContentSerializer.decodeFast(page.id, latestRef)
                        }
                        if (decodedLatest != null) {
                            shared.putClean(page.id, latestRef, decodedLatest, computeContentFingerprint(latestRef))
                            recoveredSuperseded = true
                        }
                    }
                    if (!recoveredSuperseded) {
                        shared.clearSupersededStamps(page.id)
                        isSuperseded = false
                    }
                }

                val needsDecode = page != null &&
                    !shared.isDirtyOrSaving(page.id) &&
                    !isSuperseded &&
                    !recoveredSuperseded &&
                    (isNewPage || (saveJob?.isActive != true && pageFingerprint != shared.lastSavedFingerprint(page.id)))
                val decodedBase = if (page == null) {
                    PageContent()
                } else if (needsDecode) {
                    // Check app-wide shared L1 content cache first (0 ms hit across tabs & split panes),
                    // otherwise use PageBinaryCache (~15 ms) falling back to canonical JSON.
                    val sharedHit = shared.getCleanIfStampMatches(page.id, page.contentJson)
                    val decoded = sharedHit ?: withContext(shared.decodeDispatcher) {
                        PageContentSerializer.decodeFast(page.id, page.contentJson)
                    }
                    if (decoded == null) {
                        val latest = _state.value
                        if (latest.currentPageIndex == curBefore.currentPageIndex && latest.contentVersion == curBefore.contentVersion &&
                            !shared.isDirtyOrSaving(page.id)
                        ) {
                            failedReads.add(page.id)
                            _state.value = latest.copy(pages = pages, currentPageIndex = safeIdxBefore,
                                pageRead = PageRead.FAILED, canUndo = false, canRedo = false)
                        } else {
                            _state.value = latest.copy(pages = pages)
                        }
                        return@collect
                    }
                    failedReads.remove(page.id)
                    if (!shared.isDirtyOrSaving(page.id)) {
                        shared.putClean(page.id, page.contentJson, decoded, pageFingerprint)
                        if (page.strokeCount != decoded.strokes.size) {
                            launch(Dispatchers.IO) {
                                repo.updatePageStrokeCount(page.id, decoded.strokes.size)
                            }
                        }
                        decoded
                    } else {
                        null
                    }
                } else if (page != null && (shared.isDirtyOrSaving(page.id) || isSuperseded || recoveredSuperseded)) {
                    shared.getCached(page.id)
                } else {
                    curBefore.currentContent
                }

                val mergedDecoded = decodedBase?.let { SyncedBlockMerger.mergeIntoPage(it, syncedMap) }
                if (page != null && mergedDecoded != null && needsDecode && !shared.isDirtyOrSaving(page.id)) {
                    if (mergedDecoded.images.isNotEmpty()) {
                        StrokeCanvasRenderer.preloadImages(imageDir, mergedDecoded.images)
                    }
                    // Pre-warm native Jetpack Ink strokes + raster bitmap off-thread so the Main thread
                    // never stalls building 900+ strokes on entry or scroll.
                    val isDark = page.pdfPageIndex == null &&
                        PaperColorPalette.isDarkPaper(page.paperColorHex)
                    if (page.pdfPageIndex == null && !mergedDecoded.isEmpty) {
                        val key = rasterKeyFor(page)
                        if (container.pageRasterCache.getMemoryCached(key) == null) {
                            withContext(shared.decodeDispatcher) {
                                container.pageRasterCache.loadFromDisk(key)
                                    ?: container.pageRasterCache.renderAndCache(key, mergedDecoded, imageDir)
                            }
                            notifyCacheUpdated()
                        }
                    }
                    if (mergedDecoded.strokes.isNotEmpty()) {
                        scheduleNativeWarm(page.id, mergedDecoded, isDark)
                    }
                }

                // Re-read state after off-thread suspensions so concurrent focusPage / stroke commits are never clobbered.
                val cur = _state.value
                val safeIdx = (if (requestedIdx != curBefore.currentPageIndex) requestedIdx else cur.currentPageIndex)
                    .coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                val activePage = pages.getOrNull(safeIdx)
                shared.registry.setActivePage(paneId, activePage?.id)
                val canApplyDecoded = activePage != null &&
                    activePage.id == page?.id &&
                    mergedDecoded != null &&
                    cur.contentVersion == curBefore.contentVersion &&
                    !shared.isDirtyOrSaving(activePage.id)
                val canHydrateLiveOrSuperseded = activePage != null &&
                    activePage.id == page?.id &&
                    mergedDecoded != null &&
                    cur.contentVersion == curBefore.contentVersion &&
                    (shared.isDirtyOrSaving(activePage.id) || isSuperseded || recoveredSuperseded) &&
                    (isNewPage || cur.pageRead != PageRead.READY)
                val canApplyToActive = canApplyDecoded || canHydrateLiveOrSuperseded
                val contentChanged = canApplyToActive && (isNewPage || mergedDecoded != cur.currentContent)
                val nextPageRead = when {
                    activePage == null -> PageRead.READY
                    canApplyDecoded && needsDecode -> PageRead.READY
                    canHydrateLiveOrSuperseded -> PageRead.READY
                    else -> cur.pageRead
                }
                val nextVersion = if (contentChanged) ++versionCounter else cur.contentVersion
                val indexClamped = safeIdx != cur.currentPageIndex

                _state.value = cur.copy(
                    pages = pages,
                    currentPageIndex = safeIdx,
                    pageJumpToken = if (indexClamped) cur.pageJumpToken + 1 else cur.pageJumpToken,
                    pageRead = nextPageRead,
                    currentContent = if (contentChanged) mergedDecoded!! else cur.currentContent,
                    contentVersion = nextVersion,
                    canUndo = activePage?.let { undoManager(it.id).canUndo } ?: false,
                    canRedo = activePage?.let { undoManager(it.id).canRedo } ?: false
                )

                // Pre-decode neighboring pages & rasters off-thread according to pane focus priority.
                prefetchNeighbors(pages, safeIdx)
                if (_prefetchBudget.value.allowIdleNotebookWarmup) {
                    scheduleNotebookWarmup(pages)
                }
            }
        }
    }

    private fun undoManager(pageId: String): UndoRedoManager {
        return undoManagers.get(pageId) ?: UndoRedoManager(
            maxHistory = undoMaxSteps,
            maxBudgetBytes = undoBudgetBytesPerPage
        ).also {
            undoManagers.put(pageId, it)
        }
    }

    private fun currentPage(): PageEntity? = _state.value.pages.getOrNull(_state.value.currentPageIndex)

    private fun rasterKeyFor(page: PageEntity, contentJsonOverride: String = page.contentJson): PageRasterKey {
        val syncHash = latestSyncedBlocksHash
        val fontTag = ThemeTypefaces.currentFontTag
        if (contentJsonOverride === page.contentJson) {
            val cached = rasterKeyCache[page.id]
            if (cached != null &&
                cached.contentJson == page.contentJson &&
                cached.template == page.template &&
                cached.paperColorHex == page.paperColorHex &&
                cached.widthPt == page.widthPt &&
                cached.heightPt == page.heightPt &&
                cached.syncedBlocksHash == syncHash &&
                cached.themeFontTag == fontTag
            ) {
                return cached.key
            }
        }
        val template = PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED
        val key = PageRasterKey.create(
            pageId = page.id,
            contentStamp = contentJsonOverride,
            template = template,
            paperColorHex = page.paperColorHex,
            widthPt = page.widthPt,
            heightPt = page.heightPt,
            targetWidthPx = EditorPanePolicy.SHARED_RASTER_WIDTH_PX,
            syncedBlocksHash = syncHash,
            themeFontTag = fontTag
        )
        if (contentJsonOverride === page.contentJson) {
            rasterKeyCache[page.id] = CachedRasterKey(
                contentJson = page.contentJson,
                template = page.template,
                paperColorHex = page.paperColorHex,
                widthPt = page.widthPt,
                heightPt = page.heightPt,
                syncedBlocksHash = syncHash,
                themeFontTag = fontTag,
                key = key
            )
        }
        return key
    }

    /**
     * Non-blocking O(1) L1 raster bitmap lookup safe inside `onDraw()`.
     * Never returns a stale raster when the page has local uncommitted edits.
     */
    fun pageRasterOrSchedule(page: PageEntity): Bitmap? {
        if (page.pdfPageIndex != null) return null
        if (shared.isDirtyOrSaving(page.id)) return null
        if (page.contentJson.isEmpty() || page.contentJson == "{}") return null
        val key = rasterKeyFor(page)
        container.pageRasterCache.getMemoryCached(key)?.let { return it }
        scheduleRasterDiskLoad(page, key, allowDecodeFallback = true)
        return null
    }

    private fun scheduleRasterDiskLoad(
        page: PageEntity,
        key: PageRasterKey,
        allowDecodeFallback: Boolean = true
    ) {
        if (!shared.inFlightRasterLoads.add(key.memoryKey)) return
        viewModelScope.launch(shared.rasterIoDispatcher) {
            try {
                val loaded = container.pageRasterCache.loadFromDisk(key)
                if (loaded != null) {
                    notifyCacheUpdated()
                } else if (allowDecodeFallback) {
                    // Not rasterized on disk yet — trigger binary/JSON decode + off-thread rasterize.
                    withContext(Dispatchers.Main) {
                        schedulePageDecode(page)
                    }
                }
            } finally {
                shared.inFlightRasterLoads.remove(key.memoryKey)
            }
        }
    }

    private fun prefetchRastersFromDisk(
        pages: List<PageEntity>,
        centerIndex: Int,
        allowDecodeFallback: Boolean = true
    ) {
        if (pages.isEmpty()) return
        val budget = _prefetchBudget.value
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = pages.size,
            activeIndex = centerIndex,
            direction = scrollDirection,
            aheadRadius = budget.rasterAhead,
            behindRadius = budget.rasterBehind
        )
        for (idx in window) {
            val p = pages.getOrNull(idx) ?: continue
            if (p.pdfPageIndex != null || shared.isDirtyOrSaving(p.id)) continue
            if (p.contentJson.isEmpty() || p.contentJson == "{}") continue
            val key = rasterKeyFor(p)
            if (container.pageRasterCache.getMemoryCached(key) == null) {
                scheduleRasterDiskLoad(p, key, allowDecodeFallback = allowDecodeFallback)
            }
        }
    }

    private fun schedulePostSaveRasterRefresh(pageId: String, storedJson: String, content: PageContent) {
        if (!viewModelScope.isActive) return
        val page = _state.value.pages.firstOrNull { it.id == pageId } ?: return
        if (page.pdfPageIndex != null || content.isEmpty) return
        val key = rasterKeyFor(page, contentJsonOverride = storedJson)
        val merged = SyncedBlockMerger.mergeIntoPage(content, latestSyncedBlocks)
        viewModelScope.launch(shared.decodeDispatcher) {
            withBackgroundThreadPriority {
                container.pageRasterCache.renderAndCache(key, merged, imageDir, persistToDisk = true)
            }
            notifyCacheUpdated()
        }
    }

    private fun scheduleNotebookWarmup(pages: List<PageEntity>) {
        if (pages.isEmpty() || !_prefetchBudget.value.allowIdleNotebookWarmup || idleWarmupJob?.isActive == true) return
        val snapshot = pages.toList()
        idleWarmupJob = viewModelScope.launch(shared.idleWarmupDispatcher) {
            delay(650L)
            withBackgroundThreadPriority {
                for (p in snapshot) {
                    ensureActive()
                    if (p.pdfPageIndex != null || p.contentJson.isEmpty() || p.contentJson == "{}") continue
                    if (shared.isDirtyOrSaving(p.id)) continue
                    val key = rasterKeyFor(p)
                    if (container.pageRasterCache.hasDiskCache(key)) continue
                    val decoded = shared.getCleanIfStampMatches(p.id, p.contentJson)
                        ?: PageContentSerializer.decodeFast(p.id, p.contentJson)
                        ?: continue
                    ensureActive()
                    if (!decoded.isEmpty) {
                        val merged = SyncedBlockMerger.mergeIntoPage(decoded, latestSyncedBlocks)
                        container.pageRasterCache.renderAndCache(
                            key = key,
                            content = merged,
                            imageDir = imageDir,
                            persistToDisk = true,
                            storeInMemory = false
                        )
                    }
                }
            }
        }
    }

    /**
     * Non-blocking page content accessor safe to call from `onDraw()`:
     * returns cached content immediately, or schedules background decode and returns empty placeholder.
     */
    fun pageContentOrSchedule(page: PageEntity): PageContent {
        val cached = shared.getCleanIfStampMatches(page.id, page.contentJson)
        if (cached != null) {
            return SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
        }
        if (page.contentJson.isEmpty() || page.contentJson == "{}") {
            val empty = PageContent()
            shared.putClean(page.id, page.contentJson, empty)
            return empty
        }
        schedulePageDecode(page)
        return PageContent()
    }

    private fun scheduleNativeWarm(pageId: String, content: PageContent, isDark: Boolean) {
        if (content.strokes.isEmpty()) return
        val warmJob = viewModelScope.launch(shared.decodeDispatcher) {
            var warmedAny = false
            withBackgroundThreadPriority {
                for (stroke in content.strokes) {
                    ensureActive()
                    if (InkStrokeBridge.getCachedNativeStroke(stroke, isDark) == null) {
                        InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                        warmedAny = true
                    }
                }
            }
            if (warmedAny) {
                notifyCacheUpdated()
            }
        }
        decodeTracker.registerWarm(pageId, warmJob)
    }

    private fun schedulePageDecode(page: PageEntity) {
        if (page.id in failedReads) return
        if (shared.isDirtyOrSaving(page.id)) {
            if (currentPage()?.id == page.id && _state.value.pageRead != PageRead.READY) {
                val cached = shared.getCached(page.id)
                if (cached != null) {
                    val merged = SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
                    _state.value = _state.value.copy(
                        pageRead = PageRead.READY,
                        currentContent = merged,
                        contentVersion = ++versionCounter
                    )
                }
            }
            return
        }
        val usingLatestPersisted: Boolean
        val effectiveJson: String
        if (shared.isSupersededStamp(page.id, page.contentJson)) {
            val cached = shared.getCached(page.id)
            if (cached != null) {
                if (currentPage()?.id == page.id && _state.value.pageRead != PageRead.READY) {
                    val merged = SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
                    _state.value = _state.value.copy(
                        pageRead = PageRead.READY,
                        currentContent = merged,
                        contentVersion = ++versionCounter
                    )
                }
                return
            }
            val latestRef = shared.latestPersistedContentJson(page.id)
            if (latestRef != null) {
                effectiveJson = latestRef
                usingLatestPersisted = true
            } else {
                shared.clearSupersededStamps(page.id)
                effectiveJson = page.contentJson
                usingLatestPersisted = false
            }
        } else {
            effectiveJson = page.contentJson
            usingLatestPersisted = false
        }
        if (shared.getCleanIfStampMatches(page.id, effectiveJson) != null) return
        if (effectiveJson.isEmpty() || effectiveJson == "{}") {
            shared.putClean(page.id, effectiveJson, PageContent())
            return
        }
        if (decodeTracker.isDecoding(page.id)) return
        val isDark = page.pdfPageIndex == null &&
            PaperColorPalette.isDarkPaper(page.paperColorHex)
        val rasterKey = if (page.pdfPageIndex == null) rasterKeyFor(page, contentJsonOverride = effectiveJson) else null
        val job = viewModelScope.launch(shared.decodeDispatcher) {
            val decoded = shared.getCleanIfStampMatches(page.id, effectiveJson)
                ?: PageContentSerializer.decodeFast(page.id, effectiveJson)
            ensureActive()
            val fingerprint = computeContentFingerprint(effectiveJson)
            if (decoded != null) {
                shared.putClean(page.id, effectiveJson, decoded, fingerprint)
                if (decoded.images.isNotEmpty()) {
                    StrokeCanvasRenderer.preloadImages(imageDir, decoded.images)
                }
                // Render & persist crisp raster bitmap off-thread (simultaneously warms Jetpack Ink
                // native C++ strokes via offscreenInkRenderer so Main thread never tessellates).
                if (rasterKey != null && !decoded.isEmpty &&
                    container.pageRasterCache.getMemoryCached(rasterKey) == null
                ) {
                    val merged = SyncedBlockMerger.mergeIntoPage(decoded, latestSyncedBlocks)
                    container.pageRasterCache.loadFromDisk(rasterKey)
                        ?: container.pageRasterCache.renderAndCache(rasterKey, merged, imageDir, persistToDisk = true)
                    notifyCacheUpdated()
                } else if (decoded.strokes.isNotEmpty()) {
                    for (stroke in decoded.strokes) {
                        ensureActive()
                        if (InkStrokeBridge.getCachedNativeStroke(stroke, isDark) == null) {
                            InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                        }
                    }
                }
                if (page.strokeCount != decoded.strokes.size) {
                    runCatching { repo.updatePageStrokeCount(page.id, decoded.strokes.size) }
                }
            }
            ensureActive()
            withContext(Dispatchers.Main) {
                val cur = _state.value
                val supersededMismatch = !usingLatestPersisted && shared.isSupersededStamp(page.id, page.contentJson)
                if (shared.isDirtyOrSaving(page.id) ||
                    supersededMismatch ||
                    cur.pages.getOrNull(page.pageIndex)?.contentJson != page.contentJson ||
                    cur.pages.getOrNull(page.pageIndex)?.id != page.id
                ) return@withContext
                if (decoded == null) {
                    failedReads.add(page.id)
                    if (currentPage()?.id == page.id && cur.pageRead != PageRead.READY) {
                        _state.value = cur.copy(pageRead = PageRead.FAILED)
                    }
                    return@withContext
                }
                failedReads.remove(page.id)
                shared.putClean(page.id, effectiveJson, decoded, fingerprint)
                notifyCacheUpdated()
                val activePage = cur.pages.getOrNull(cur.currentPageIndex)
                if (activePage?.id == page.id && !shared.isDirtyOrSaving(page.id)) {
                    val merged = SyncedBlockMerger.mergeIntoPage(decoded, latestSyncedBlocks)
                    if (merged != cur.currentContent || cur.pageRead != PageRead.READY) {
                        _state.value = cur.copy(
                            pageRead = PageRead.READY,
                            currentContent = merged,
                            contentVersion = ++versionCounter
                        )
                    }
                }
            }
        }
        decodeTracker.registerDecode(page.id, job)
    }

    private fun prefetchNeighbors(pages: List<PageEntity>, centerIndex: Int) {
        if (pages.isEmpty()) return
        val budget = _prefetchBudget.value
        // Stage 1: Load disk PNG rasters across the pane's priority-scaled directional window.
        prefetchRastersFromDisk(pages, centerIndex, allowDecodeFallback = true)
        // Stage 2: Decode vector content & warm native strokes for nearby pages.
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = pages.size,
            activeIndex = centerIndex,
            direction = scrollDirection,
            aheadRadius = budget.decodeAhead,
            behindRadius = budget.decodeBehind
        )
        val keepIds = HashSet<String>(window.size)
        for (idx in window) {
            pages.getOrNull(idx)?.let { keepIds.add(it.id) }
        }
        decodeTracker.cancelOutsideWindow(keepIds)
        for (idx in window) {
            pages.getOrNull(idx)?.let { page ->
                val cached = shared.getCleanIfStampMatches(page.id, page.contentJson)
                if (cached == null) {
                    schedulePageDecode(page)
                } else if (cached.strokes.isNotEmpty() && !decodeTracker.isWarming(page.id)) {
                    val isDark = page.pdfPageIndex == null &&
                        PaperColorPalette.isDarkPaper(page.paperColorHex)
                    scheduleNativeWarm(page.id, cached, isDark)
                }
            }
        }
    }

    fun retryPageRead() {
        val page = currentPage() ?: return
        failedReads.remove(page.id)
        shared.removePage(page.id)
        _state.value = _state.value.copy(pageRead = PageRead.LOADING)
        schedulePageDecode(page)
    }

    private suspend fun loadForEdit(page: PageEntity): PageContent? {
        val cached = shared.getCleanIfStampMatches(page.id, page.contentJson)
        if (cached != null) return SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
        val decoded = withContext(shared.decodeDispatcher) { PageContentSerializer.decodeFast(page.id, page.contentJson) }
        if (decoded == null) {
            _state.value = _state.value.copy(statusMessage = "Could not read page ${page.pageIndex + 1}. Edit cancelled.")
            return null
        }
        val row = _state.value.pages.getOrNull(page.pageIndex)
        if (row?.id != page.id) return null
        val latest = shared.getCached(page.id) ?: run {
            if (row.contentJson != page.contentJson) return null
            shared.putClean(page.id, page.contentJson, decoded)
            decoded
        }
        return SyncedBlockMerger.mergeIntoPage(latest, latestSyncedBlocks)
    }

    fun goToPageWhenReady(index: Int) {
        if (_state.value.pages.isNotEmpty()) {
            goToPage(index)
        } else {
            pendingJumpPageIndex = index
        }
    }

    fun goToPage(index: Int) {
        val pages = _state.value.pages
        if (pages.isEmpty()) return
        val target = index.coerceIn(pages.indices)
        focusPage(target, pageContentOrSchedule(pages[target]), isProgrammaticJump = true)
    }

    // Scrolling changes the editing target without moving the viewport.
    fun focusPage(index: Int, content: PageContent) {
        focusPage(index, content, isProgrammaticJump = false)
    }

    private fun focusPage(index: Int, content: PageContent, isProgrammaticJump: Boolean) {
        val pages = _state.value.pages
        val page = pages.getOrNull(index) ?: return
        scrollDirection = if (isProgrammaticJump) {
            ScrollDirection.NONE
        } else {
            PagePrefetchPlanner.computeDirection(lastFocusedPageIndex, index)
        }
        lastFocusedPageIndex = index
        flushSaveImmediately()
        shared.registry.setActivePage(paneId, page.id)
        val um = undoManager(page.id)
        val cachedPage = shared.getCleanIfStampMatches(page.id, page.contentJson)
        val effectiveContent = cachedPage?.let {
            SyncedBlockMerger.mergeIntoPage(it, latestSyncedBlocks)
        } ?: if (content.isEmpty && !shared.isDirtyOrSaving(page.id) &&
            page.contentJson.isNotEmpty() && page.contentJson != "{}"
        ) {
            schedulePageDecode(page)
            content
        } else {
            content
        }
        val cur = _state.value
        _state.value = cur.copy(
            currentPageIndex = index,
            pageJumpToken = if (isProgrammaticJump) cur.pageJumpToken + 1 else cur.pageJumpToken,
            currentContent = effectiveContent,
            pageRead = when {
                cachedPage != null || page.contentJson.isBlank() || page.contentJson == "{}" -> PageRead.READY
                page.id in failedReads -> PageRead.FAILED
                else -> PageRead.LOADING
            },
            contentVersion = ++versionCounter,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        tabIndexDebounceJob?.cancel()
        if (isProgrammaticJump) {
            container.notebookSessionStore.updatePageIndex(notebookId, index)
            if (isPrimary) {
                container.tabsManager.updatePageIndex(notebookId, index)
            }
        } else {
            tabIndexDebounceJob = viewModelScope.launch {
                delay(TAB_PAGE_INDEX_DEBOUNCE_MS)
                container.notebookSessionStore.updatePageIndex(notebookId, index)
                if (isPrimary) {
                    container.tabsManager.updatePageIndex(notebookId, index)
                }
            }
        }
        prefetchNeighbors(pages, index)
    }

    private suspend fun openInsertedPage(page: PageEntity, content: PageContent) {
        // Room may publish the new list before or after the insert call returns.
        val updated = state.first { value -> value.pages.any { it.id == page.id } }
        shared.putClean(page.id, page.contentJson, content)
        focusPage(updated.pages.indexOfFirst { it.id == page.id }, content, isProgrammaticJump = true)
    }

    fun setPageScrollDirection(direction: PageScrollDirection) {
        _state.value = _state.value.copy(
            toolConfig = _state.value.toolConfig.copy(pageScrollDirection = direction)
        )
        viewModelScope.launch { prefsRepo.setPageScrollDirection(direction) }
    }

    fun onEditorForegrounded() {
        container.driveSyncManager.setEditorActive(true, com.noteit.app.sync.DriveSyncManager.NOTEBOOK_EDITOR_HOLDER)
    }

    fun addPage(template: PaperTemplate? = null, paperColorHex: String? = null) {
        viewModelScope.launch {
            flushSaveSuspending()
            val prefs = prefsRepo.current()
            val curIdx = _state.value.currentPageIndex
            val created = repo.addPage(
                notebookId = notebookId,
                afterIndex = curIdx,
                template = template ?: prefs.defaultTemplate,
                paperColorHex = paperColorHex ?: prefs.defaultPaperColorHex
            )
            container.driveSyncManager.markEditedInEditor()
            openInsertedPage(created, PageContent())
            _state.value = _state.value.copy(
                statusMessage = "Added page ${created.pageIndex + 1}"
            )
        }
    }

    fun insertPdfAfterCurrentPage(uri: Uri) {
        viewModelScope.launch {
            _state.value = _state.value.copy(statusMessage = "Importing PDF…")
            flushSaveSuspending()
            val curIdx = _state.value.currentPageIndex
            val inserted = when (val result = container.pdfImportManager.insertPdfIntoNotebook(notebookId, uri, curIdx)) {
                is PdfImportResult.Failure -> {
                    _state.value = _state.value.copy(statusMessage = result.errorMessage)
                    return@launch
                }
                is PdfImportResult.Success -> result.value
            }
            container.driveSyncManager.markEditedInEditor()
            openInsertedPage(inserted.first(), PageContent())
            _state.value = _state.value.copy(
                statusMessage = "Inserted ${inserted.size} PDF page${if (inserted.size == 1) "" else "s"}"
            )
        }
    }

    fun duplicateCurrentPage(pageId: String) {
        viewModelScope.launch {
            flushSaveSuspending()
            val copy = repo.duplicatePage(notebookId, pageId)
            if (copy != null) {
                container.driveSyncManager.markEditedInEditor()
                val decoded = withContext(Dispatchers.Default) {
                    PageContentSerializer.decodeOrNull(copy.contentJson)
                } ?: return@launch
                openInsertedPage(copy, decoded)
                _state.value = _state.value.copy(
                    statusMessage = "Page duplicated"
                )
            }
        }
    }

    fun deletePage(pageId: String) {
        viewModelScope.launch {
            val ok = repo.deletePage(notebookId, pageId)
            if (!ok) {
                _state.value = _state.value.copy(statusMessage = "A notebook needs at least 1 page")
            } else {
                container.driveSyncManager.markEditedInEditor()
                shared.removePage(pageId)
                container.pageRasterCache.deletePage(pageId)
                undoManagers.remove(pageId)
            }
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            repo.reorderPage(notebookId, fromIndex, toIndex)
            container.driveSyncManager.markEditedInEditor()
            if (_state.value.currentPageIndex == fromIndex) {
                val cur = _state.value
                _state.value = cur.copy(
                    currentPageIndex = toIndex,
                    pageJumpToken = cur.pageJumpToken + 1
                )
            }
        }
    }

    fun updateCurrentPageStyle(template: PaperTemplate, paperColorHex: String) {
        val page = currentPage() ?: return
        viewModelScope.launch {
            repo.updatePageStyle(notebookId, page.id, template, paperColorHex)
            container.driveSyncManager.markEditedInEditor()
        }
    }

    internal fun applyAlignment(request: AlignmentRequest, updated: PageContent): Boolean {
        val current = _state.value
        if (current.pageRead != PageRead.READY ||
            !request.matches(currentPage(), current.currentContent, current.contentVersion)) return false
        onContentMutated(current.currentContent, updated, authoritativeReset = true)
        return true
    }

    fun onContentMutated(
        previous: PageContent,
        updated: PageContent,
        authoritativeReset: Boolean = false
    ) {
        val page = currentPage() ?: return
        if (_state.value.pageRead != PageRead.READY) {
            // A pen can land on a neighboring sheet before its decode completes.
            if (_state.value.pageRead == PageRead.LOADING && updated.strokes.size > previous.strokes.size) {
                onStrokesCommittedToPage(page.pageIndex, page.id, updated.strokes.drop(previous.strokes.size))
            }
            return
        }
        val um = undoManager(page.id)
        um.recordTransition(previous, updated)
        shared.putLiveEdit(notebookId, page.id, updated, paneId, previousContentJson = page.contentJson)
        val cur = _state.value
        _state.value = cur.copy(
            currentContent = updated,
            contentVersion = ++versionCounter,
            discardPendingStrokesToken = if (authoritativeReset) cur.discardPendingStrokesToken + 1L else cur.discardPendingStrokesToken,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave()
    }

    fun onStrokesCommittedToPage(pageIndex: Int, pageId: String?, strokes: List<InkStroke>) {
        if (strokes.isEmpty()) return
        val cur = _state.value
        val targetPage = if (pageId != null) cur.pages.firstOrNull { it.id == pageId } else cur.pages.getOrNull(pageIndex)
        if (targetPage == null) return
        val isCurrent = targetPage.id == cur.pages.getOrNull(cur.currentPageIndex)?.id
        val base = shared.getCached(targetPage.id)
            ?: if (isCurrent && cur.pageRead == PageRead.READY) cur.currentContent else null
        if (base != null) {
            commitStrokes(targetPage, SyncedBlockMerger.mergeIntoPage(base, latestSyncedBlocks), strokes)
        } else {
            viewModelScope.launch {
                val loaded = loadForEdit(targetPage) ?: return@launch
                commitStrokes(targetPage, loaded, strokes)
            }
        }
    }

    private fun commitStrokes(targetPage: PageEntity, previous: PageContent, strokes: List<InkStroke>) {
        val existingIds = previous.strokes.mapTo(HashSet(previous.strokes.size)) { it.id }
        val fresh = strokes.filter { it.id !in existingIds }
        if (fresh.isEmpty()) return

        val updated = previous.copy(strokes = previous.strokes + fresh)
        val um = undoManager(targetPage.id)
        um.recordTransition(previous, updated)
        val rev = shared.putLiveEdit(notebookId, targetPage.id, updated, paneId, previousContentJson = targetPage.contentJson)
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave()
        _cachedPageVersion.value = _cachedPageVersion.value + 1L

        val latestCur = _state.value
        if (latestCur.pages.getOrNull(latestCur.currentPageIndex)?.id == targetPage.id) {
            _state.value = latestCur.copy(
                pageRead = PageRead.READY,
                currentContent = updated,
                contentVersion = ++versionCounter,
                canUndo = um.canUndo,
                canRedo = um.canRedo
            )
        }
    }

    fun undo() {
        if (_state.value.pageRead != PageRead.READY) return
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        val restored = um.undo(_state.value.currentContent) ?: return
        shared.putLiveEdit(notebookId, page.id, restored, paneId, previousContentJson = page.contentJson)
        val cur = _state.value
        _state.value = cur.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            discardPendingStrokesToken = cur.discardPendingStrokesToken + 1L,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave()
    }

    fun redo() {
        if (_state.value.pageRead != PageRead.READY) return
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        val restored = um.redo(_state.value.currentContent) ?: return
        shared.putLiveEdit(notebookId, page.id, restored, paneId, previousContentJson = page.contentJson)
        val cur = _state.value
        _state.value = cur.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            discardPendingStrokesToken = cur.discardPendingStrokesToken + 1L,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave()
    }

    fun clearCurrentPage() {
        val prev = _state.value.currentContent
        if (prev.isEmpty) return
        onContentMutated(prev, PageContent(), authoritativeReset = true)
    }

    private fun persistToolConfig(config: CanvasToolConfig) {
        container.notebookSessionStore.updateToolConfig(notebookId, config)
    }

    // Tool configuration helpers
    fun selectTool(tool: ToolType) {
        val current = _state.value.toolConfig
        val adjusted = when {
            tool == ToolType.CHANGE_STYLE -> current.copy(
                toolType = tool,
                stylePen = current.toolType.takeIf { it.isInkPen } ?: current.stylePen,
                strokeWidth = if (current.toolType == ToolType.HIGHLIGHTER) 4.5f else current.strokeWidth.coerceIn(1.5f, 22f),
                opacity = if (current.toolType == ToolType.HIGHLIGHTER) 1f else current.opacity
            )
            tool == ToolType.HIGHLIGHTER && current.toolType != ToolType.HIGHLIGHTER ->
                current.copy(toolType = tool, colorArgb = 0xFFFDE047, strokeWidth = 28f, opacity = 0.42f)
            tool.isInkPen && current.toolType == ToolType.HIGHLIGHTER ->
                current.copy(toolType = tool, colorArgb = 0xFF1E293B, strokeWidth = 4.5f, opacity = 1f)
            else -> current.copy(toolType = tool)
        }
        val togglePopover = if (tool == ToolType.CHANGE_STYLE && current.toolType != tool) {
            tool
        } else if (current.toolType == tool && tool != ToolType.HAND && tool != ToolType.LASER && tool != ToolType.IMAGE && tool != ToolType.BLOCK) {
            if (_state.value.openPopoverTool == tool) null else tool
        } else null
        val clearBlock = if (tool != ToolType.BLOCK) null else _state.value.selectedBlockId
        _state.value = _state.value.copy(
            toolConfig = adjusted,
            openPopoverTool = togglePopover,
            selectedBlockId = clearBlock
        )
        persistToolConfig(adjusted)
    }

    // Notion-style structured blocks & page templates
    fun selectBlock(blockId: String?) {
        _state.value = _state.value.copy(
            selectedBlockId = blockId,
            selectedImageId = if (blockId != null) null else _state.value.selectedImageId
        )
    }

    fun insertBlock(type: BlockType, color: NotionColor, columnCount: Int = 2, prefix: String? = null) {
        val prev = _state.value.currentContent
        val yOffset = (90f + prev.blocks.size * 52f).coerceAtMost(1120f)
        val created = NotionTemplates.createSingleBlock(type, color, x = 80f, y = yOffset, columnCount = columnCount, prefix = prefix)
        _state.value = _state.value.copy(
            selectedBlockId = created.id,
            toolConfig = _state.value.toolConfig.copy(toolType = ToolType.BLOCK)
        )
        onContentMutated(prev, prev.copy(blocks = prev.blocks + created))
    }

    private fun propagateIfSynced(block: CanvasBlock) {
        val groupId = block.syncGroupId ?: return
        val payload = SyncedBlockMerger.extractPayload(block)
        viewModelScope.launch {
            repo.upsertSyncedBlock(groupId, payload)
        }
    }

    fun updateBlock(updatedBlock: CanvasBlock) {
        val prev = _state.value.currentContent
        val nextBlocks = prev.blocks.map { if (it.id == updatedBlock.id) updatedBlock else it }
        onContentMutated(prev, prev.copy(blocks = nextBlocks))
        propagateIfSynced(updatedBlock)
    }

    fun recolorBlock(blockId: String, color: NotionColor) {
        val prev = _state.value.currentContent
        var changedBlock: CanvasBlock? = null
        val nextBlocks = prev.blocks.map {
            if (it.id == blockId) it.copy(color = color).also { b -> changedBlock = b } else it
        }
        onContentMutated(prev, prev.copy(blocks = nextBlocks))
        changedBlock?.let { propagateIfSynced(it) }
    }

    fun duplicateBlock(blockId: String) {
        val prev = _state.value.currentContent
        val src = prev.blocks.firstOrNull { it.id == blockId } ?: return
        val copy = src.copy(
            id = UUID.randomUUID().toString(),
            x = (src.x + 28f).coerceAtMost(800f),
            y = (src.y + 36f).coerceAtMost(1400f)
        )
        _state.value = _state.value.copy(selectedBlockId = copy.id)
        onContentMutated(prev, prev.copy(blocks = prev.blocks + copy))
    }

    fun deleteBlock(blockId: String) {
        val prev = _state.value.currentContent
        val nextBlocks = prev.blocks.filterNot { it.id == blockId }
        if (_state.value.selectedBlockId == blockId) {
            _state.value = _state.value.copy(selectedBlockId = null)
        }
        onContentMutated(prev, prev.copy(blocks = nextBlocks))
    }

    fun switchBlockTab(blockId: String, tabIndex: Int) {
        val prev = _state.value.currentContent
        var changedBlock: CanvasBlock? = null
        val nextBlocks = prev.blocks.map { b ->
            if (b.id == blockId && b.tabs.isNotEmpty()) {
                b.copy(activeTabIndex = tabIndex.coerceIn(0, b.tabs.lastIndex)).also { changedBlock = it }
            } else b
        }
        onContentMutated(prev, prev.copy(blocks = nextBlocks))
        changedBlock?.let { propagateIfSynced(it) }
    }

    fun toggleBlockExpanded(blockId: String) {
        val prev = _state.value.currentContent
        var changedBlock: CanvasBlock? = null
        val nextBlocks = prev.blocks.map { b ->
            if (b.id == blockId) b.copy(isExpanded = !b.isExpanded).also { changedBlock = it } else b
        }
        onContentMutated(prev, prev.copy(blocks = nextBlocks))
        changedBlock?.let { propagateIfSynced(it) }
    }

    /**
     * Flexcil + Notion cross-file Live Synced Block:
     * Promotes [blockId] into a shared synced block and inserts a linked mirror into the open secondary file.
     */
    fun appendExternalBlock(block: CanvasBlock, select: Boolean = false) {
        val page = currentPage() ?: return
        viewModelScope.launch {
            val base = if (_state.value.pageRead == PageRead.READY) {
                _state.value.currentContent
            } else {
                loadForEdit(page) ?: return@launch
            }
            val updated = base.copy(blocks = base.blocks + block)
            if (select) {
                _state.value = _state.value.copy(selectedBlockId = block.id, selectedImageId = null)
            }
            val um = undoManager(page.id)
            um.recordTransition(base, updated)
            shared.putLiveEdit(notebookId, page.id, updated, paneId, previousContentJson = page.contentJson)
            _state.value = _state.value.copy(
                pageRead = PageRead.READY,
                currentContent = updated,
                contentVersion = ++versionCounter,
                canUndo = um.canUndo,
                canRedo = um.canRedo
            )
            container.driveSyncManager.markEditedInEditor()
            scheduleDebouncedSave()
        }
    }

    fun attachSyncGroupToBlockOnCurrentPage(blockId: String, syncGroupId: String): Boolean {
        val cur = _state.value
        if (cur.pageRead != PageRead.READY) return false
        val prev = cur.currentContent
        val existing = prev.blocks.firstOrNull { it.id == blockId } ?: return false
        if (existing.syncGroupId == syncGroupId) return true
        val updatedBlocks = prev.blocks.map { b ->
            if (b.id == blockId) b.copy(syncGroupId = syncGroupId) else b
        }
        onContentMutated(prev, prev.copy(blocks = updatedBlocks))
        return true
    }

    private suspend fun mutateExternalPage(
        targetNotebookId: String,
        targetPageIndex: Int,
        transform: (PageContent) -> PageContent?
    ): Boolean {
        val targetPages = repo.getPages(targetNotebookId)
        if (targetPages.isEmpty()) return false
        val targetPage = targetPages.getOrNull(targetPageIndex.coerceIn(0, targetPages.lastIndex)) ?: return false
        val base = shared.getCached(targetPage.id)
            ?: withContext(shared.decodeDispatcher) {
                PageContentSerializer.decodeFast(targetPage.id, targetPage.contentJson)
            }
            ?: return false
        val updated = transform(base) ?: return false
        val rev = shared.putExternalContent(
            notebookId = targetNotebookId,
            pageId = targetPage.id,
            content = updated,
            sourcePaneId = paneId,
            previousContentJson = targetPage.contentJson
        )
        if (shared.beginSave(targetPage.id, rev)) {
            try {
                val stored = repo.savePageContent(targetNotebookId, targetPage.id, updated, revision = rev)
                if (stored != null) {
                    shared.markSaved(
                        pageId = targetPage.id,
                        storedJson = stored,
                        savedContent = updated,
                        savedRevision = rev,
                        fingerprint = computeContentFingerprint(stored)
                    )
                }
            } finally {
                shared.endSave(targetPage.id, rev)
            }
        }
        return true
    }

    fun mirrorBlockToSecondary(
        blockId: String,
        onDeliverToSecondary: ((CanvasBlock) -> Unit)? = null
    ) {
        val secId = _state.value.secondaryNotebookId ?: run {
            _state.value = _state.value.copy(statusMessage = "Open a second note first to mirror a block")
            return
        }
        val primaryNb = _state.value.notebook ?: return
        val prev = _state.value.currentContent
        val src = prev.blocks.firstOrNull { it.id == blockId } ?: return
        val groupId = src.syncGroupId ?: UUID.randomUUID().toString()
        val updatedPrimaryBlock = src.copy(syncGroupId = groupId)
        val updatedPrimaryContent = prev.copy(
            blocks = prev.blocks.map { if (it.id == blockId) updatedPrimaryBlock else it }
        )
        onContentMutated(prev, updatedPrimaryContent)

        val mirroredCopy = updatedPrimaryBlock.copy(
            id = UUID.randomUUID().toString(),
            syncGroupId = groupId,
            sourceNotebookId = notebookId,
            sourceNotebookTitle = primaryNb.title,
            sourcePageIndex = _state.value.currentPageIndex
        )
        val targetSecPage = _state.value.secondaryCurrentPageIndex

        viewModelScope.launch {
            repo.upsertSyncedBlock(groupId, SyncedBlockMerger.extractPayload(updatedPrimaryBlock))
            if (onDeliverToSecondary != null) {
                onDeliverToSecondary(mirroredCopy)
                _state.value = _state.value.copy(statusMessage = "Mirrored live synced block to the other pane!")
            } else {
                val ok = mutateExternalPage(secId, targetSecPage) { current ->
                    val yOffset = (90f + current.blocks.size * 52f).coerceAtMost(1120f)
                    val placed = mirroredCopy.copy(
                        id = UUID.randomUUID().toString(),
                        x = 70f,
                        y = yOffset
                    )
                    current.copy(blocks = current.blocks + placed)
                }
                _state.value = _state.value.copy(
                    statusMessage = if (ok) "Mirrored live synced block to the other pane!" else "Could not mirror block"
                )
            }
        }
    }

    fun createPageReferenceBlock(): CanvasBlock? {
        val nb = _state.value.notebook ?: return null
        val pageIdx = _state.value.currentPageIndex
        return CanvasBlock(
            id = UUID.randomUUID().toString(),
            blockType = BlockType.CALLOUT,
            x = 70f,
            y = 120f,
            width = 1040f,
            height = 148f,
            title = "Reference from ${nb.title}",
            body = "Tap the ↗ badge in the top-right corner anytime to jump straight back to page ${pageIdx + 1}.",
            icon = "🔗",
            color = NotionColor.BLUE,
            sourceNotebookId = notebookId,
            sourceNotebookTitle = nb.title,
            sourcePageIndex = pageIdx
        )
    }

    fun showStatusMessage(message: String) {
        _state.value = _state.value.copy(statusMessage = message)
    }

    /**
     * Flexcil-style Study Link: drops a clickable jump-back reference callout into the secondary pane
     * pointing directly back to this notebook and page.
     */
    fun sendPageReferenceToSecondary(
        onDeliverToSecondary: ((CanvasBlock) -> Unit)? = null
    ) {
        val secId = _state.value.secondaryNotebookId ?: run {
            _state.value = _state.value.copy(statusMessage = "Open a second note first to send a link")
            return
        }
        val refBlock = createPageReferenceBlock() ?: return
        val pageIdx = refBlock.sourcePageIndex ?: _state.value.currentPageIndex
        val targetSecPage = _state.value.secondaryCurrentPageIndex
        if (onDeliverToSecondary != null) {
            onDeliverToSecondary(refBlock)
            _state.value = _state.value.copy(statusMessage = "Sent reference link to p.${pageIdx + 1}")
        } else {
            viewModelScope.launch {
                val ok = mutateExternalPage(secId, targetSecPage) { current ->
                    val yOffset = (90f + current.blocks.size * 52f).coerceAtMost(1120f)
                    val placed = refBlock.copy(
                        id = UUID.randomUUID().toString(),
                        x = 70f,
                        y = yOffset
                    )
                    current.copy(blocks = current.blocks + placed)
                }
                _state.value = _state.value.copy(
                    statusMessage = if (ok) "Sent reference link to p.${pageIdx + 1}" else "Could not send reference"
                )
            }
        }
    }

    fun mirrorBlockFromSecondaryToPrimary(
        block: CanvasBlock,
        onAttachSyncGroupInSecondary: ((blockId: String, syncGroupId: String) -> Boolean)? = null
    ) {
        val secId = _state.value.secondaryNotebookId ?: return
        val secPageIdx = _state.value.secondaryCurrentPageIndex
        val groupId = block.syncGroupId ?: UUID.randomUUID().toString()
        viewModelScope.launch {
            repo.upsertSyncedBlock(groupId, SyncedBlockMerger.extractPayload(block))
            if (block.syncGroupId == null) {
                val attachedLive = onAttachSyncGroupInSecondary?.invoke(block.id, groupId) == true
                if (!attachedLive) {
                    mutateExternalPage(secId, secPageIdx) { current ->
                        var changed = false
                        val updatedBlocks = current.blocks.map { b ->
                            if (b.id == block.id && b.syncGroupId != groupId) {
                                changed = true
                                b.copy(syncGroupId = groupId)
                            } else b
                        }
                        if (changed) current.copy(blocks = updatedBlocks) else null
                    }
                }
            }
            val latestPrev = _state.value.currentContent
            val mirroredCopy = block.copy(
                id = UUID.randomUUID().toString(),
                x = 70f,
                y = (90f + latestPrev.blocks.size * 52f).coerceAtMost(1120f),
                syncGroupId = groupId,
                sourceNotebookId = secId,
                sourceNotebookTitle = "Linked Note",
                sourcePageIndex = secPageIdx
            )
            onContentMutated(latestPrev, latestPrev.copy(blocks = latestPrev.blocks + mirroredCopy))
            _state.value = _state.value.copy(statusMessage = "Synced block added to primary note!")
        }
    }

    fun applyNotionTemplateToCurrentPage(template: NotionPageTemplate) {
        val page = currentPage() ?: return
        val templateContent = NotionTemplates.createTemplateContent(template)
        val prev = _state.value.currentContent
        // Keep any existing ink/images and place structured template blocks underneath cleanly
        val merged = prev.copy(blocks = templateContent.blocks)
        onContentMutated(prev, merged)
        viewModelScope.launch {
            val paperTpl = runCatching { PaperTemplate.valueOf(page.template) }.getOrDefault(PaperTemplate.BLANK)
            repo.updatePageStyle(notebookId, page.id, if (paperTpl == PaperTemplate.RULED) PaperTemplate.BLANK else paperTpl, template.paperColorHex)
        }
        _state.value = _state.value.copy(
            selectedBlockId = null,
            toolConfig = _state.value.toolConfig.copy(toolType = ToolType.BLOCK),
            statusMessage = "Applied ${template.displayName} template"
        )
    }

    fun addPageFromNotionTemplate(template: NotionPageTemplate) {
        viewModelScope.launch {
            flushSaveSuspending()
            val curIdx = _state.value.currentPageIndex
            val created = repo.addPage(
                notebookId = notebookId,
                afterIndex = curIdx,
                template = PaperTemplate.BLANK,
                paperColorHex = template.paperColorHex
            )
            val content = NotionTemplates.createTemplateContent(template)
            repo.savePageContent(notebookId, created.id, content)
            container.driveSyncManager.markEditedInEditor()
            openInsertedPage(created, content)
            _state.value = _state.value.copy(
                toolConfig = _state.value.toolConfig.copy(toolType = ToolType.BLOCK),
                statusMessage = "Created ${template.displayName} page"
            )
        }
    }

    fun dismissPopover() {
        _state.value = _state.value.copy(openPopoverTool = null)
    }

    fun applyPreset(preset: PenPresetEntity) {
        val tool = runCatching { ToolType.valueOf(preset.toolType) }.getOrDefault(ToolType.FOUNTAIN)
        val current = _state.value.toolConfig
        val styling = current.toolType == ToolType.CHANGE_STYLE && tool.isInkPen
        val nextConfig = current.copy(
            toolType = if (styling) ToolType.CHANGE_STYLE else tool,
            stylePen = if (styling) tool else current.stylePen,
            colorArgb = preset.colorArgb,
            strokeWidth = preset.strokeWidth,
            opacity = preset.opacity,
            pressureSensitivity = preset.pressureSensitivity,
            smoothing = preset.smoothing
        )
        _state.value = _state.value.copy(
            toolConfig = nextConfig,
            openPopoverTool = null
        )
        persistToolConfig(nextConfig)
    }

    fun saveCurrentAsPreset() {
        val cfg = _state.value.toolConfig
        if (!cfg.toolType.isDrawingTool) return
        viewModelScope.launch {
            repo.savePenPreset(
                label = cfg.toolType.displayName,
                toolType = cfg.toolType,
                colorArgb = cfg.colorArgb,
                strokeWidth = cfg.strokeWidth,
                opacity = cfg.opacity,
                pressureSensitivity = cfg.pressureSensitivity,
                smoothing = cfg.smoothing
            )
            prefsRepo.setPenPresetsUpdatedAt(System.currentTimeMillis())
            _state.value = _state.value.copy(statusMessage = "Saved to pen favorites")
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch {
            repo.deletePenPreset(id)
            prefsRepo.setPenPresetsUpdatedAt(System.currentTimeMillis())
        }
    }

    fun reorderPresets(orderedIds: List<String>) {
        viewModelScope.launch {
            repo.reorderPenPresets(orderedIds)
            prefsRepo.setPenPresetsUpdatedAt(System.currentTimeMillis())
        }
    }

    fun updateToolbarConfig(config: ToolbarConfig) {
        _state.value = _state.value.copy(toolbarConfig = config)
        viewModelScope.launch { prefsRepo.setToolbarConfig(config) }
    }

    fun resetToolbarConfig() {
        val defaults = ToolbarConfig()
        _state.value = _state.value.copy(toolbarConfig = defaults)
        viewModelScope.launch { prefsRepo.setToolbarConfig(defaults) }
    }

    fun setInkColor(argb: Long) {
        val nextConfig = _state.value.toolConfig.copy(colorArgb = argb)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setStylePen(pen: ToolType) {
        if (!pen.isInkPen) return
        val next = _state.value.toolConfig.copy(stylePen = pen)
        _state.value = _state.value.copy(toolConfig = next)
        persistToolConfig(next)
    }

    fun setToolWidth(width: Float) {
        val nextConfig = _state.value.toolConfig.withToolWidth(width)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setOpacity(opacity: Float) {
        val nextConfig = _state.value.toolConfig.copy(opacity = opacity)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setPressureSensitivity(value: Float) {
        val nextConfig = _state.value.toolConfig.copy(pressureSensitivity = value)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setSmoothing(value: Float) {
        val nextConfig = _state.value.toolConfig.copy(smoothing = value)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setEraserMode(mode: EraserMode) {
        val nextConfig = _state.value.toolConfig.copy(eraserMode = mode)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setEraseHighlighterOnly(only: Boolean) {
        val nextConfig = _state.value.toolConfig.copy(eraseHighlighterOnly = only)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setShapeType(shapeType: ShapeType) {
        val nextConfig = _state.value.toolConfig.copy(shapeType = shapeType)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setShapeFill(enabled: Boolean) {
        val nextConfig = _state.value.toolConfig.copy(shapeFillEnabled = enabled)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setShapeDashed(dashed: Boolean) {
        val nextConfig = _state.value.toolConfig.copy(shapeDashed = dashed)
        _state.value = _state.value.copy(toolConfig = nextConfig)
        persistToolConfig(nextConfig)
    }

    fun setAutoShapeSnap(enabled: Boolean) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(autoShapeSnapEnabled = enabled))
        viewModelScope.launch { prefsRepo.setAutoShapeSnap(enabled) }
    }

    fun setToolbarDock(dock: ToolbarDockPosition) {
        _state.value = _state.value.copy(toolbarDock = dock)
        viewModelScope.launch { prefsRepo.setToolbarDockPosition(dock) }
    }

    fun renameNotebook(title: String) {
        if (!isPrimary) return
        val notebook = _state.value.notebook ?: return
        val name = title.trim()
        if (name.isEmpty() || name == notebook.title) return
        viewModelScope.launch {
            repo.updateNotebookAppearance(notebook.id, name, notebook.coverColorHex)
        }
    }

    fun toggleFullscreen() {
        _state.value = _state.value.copy(isFullscreen = !_state.value.isFullscreen, openPopoverTool = null)
    }

    fun setZoomPercent(percent: Int) {
        val clamped = NotebookUiSessionCodec.clampZoomPercent(percent)
        _state.value = _state.value.copy(zoomPercent = clamped)
        zoomPersistJob?.cancel()
        zoomPersistJob = viewModelScope.launch {
            delay(TAB_PAGE_INDEX_DEBOUNCE_MS)
            container.notebookSessionStore.updateZoomPercent(notebookId, clamped)
        }
    }

    fun resetZoom() {
        zoomPersistJob?.cancel()
        container.notebookSessionStore.updateZoomPercent(notebookId, 100)
        _state.value = _state.value.copy(resetZoomTrigger = _state.value.resetZoomTrigger + 1, zoomPercent = 100)
    }

    // Lasso actions
    fun setSelection(selection: SelectionSet) {
        _state.value = _state.value.copy(activeSelection = selection)
    }

    fun recolorSelection(argb: Long) {
        val sel = _state.value.activeSelection
        if (sel.isEmpty) return
        val prev = _state.value.currentContent
        val updated = LassoGeometry.transformSelection(prev, sel, recolorArgb = argb)
        onContentMutated(prev, updated)
    }

    fun duplicateSelection() {
        val sel = _state.value.activeSelection
        if (sel.isEmpty) return
        val prev = _state.value.currentContent
        val (updated, newSel) = LassoGeometry.duplicateSelection(prev, sel)
        _state.value = _state.value.copy(activeSelection = newSel)
        onContentMutated(prev, updated)
    }

    fun copySelection() {
        val sel = _state.value.activeSelection
        if (sel.isEmpty) return
        container.clipboard.value = AppClipboardItem.Selection(
            LassoGeometry.extractClipboard(_state.value.currentContent, sel)
        )
        _state.value = _state.value.copy(hasClipboard = true, statusMessage = "Copied ${sel.totalCount} item(s) — paste in any notebook")
    }

    fun copyCapturedRegion(region: CapturedRegion) {
        viewModelScope.launch {
            val fileName = repo.saveBitmapAsImage(region.bitmap)
            if (fileName == null) {
                _state.value = _state.value.copy(statusMessage = "Could not copy captured image")
                return@launch
            }
            container.clipboard.value = AppClipboardItem.CapturedImage(
                fileName = fileName,
                widthPt = region.widthPt,
                heightPt = region.heightPt
            )
            _state.value = _state.value.copy(
                hasClipboard = true,
                statusMessage = "Copied image — paste in any notebook"
            )
        }
    }

    fun pasteClipboard() {
        when (val clip = container.clipboard.value ?: return) {
            is AppClipboardItem.Selection -> {
                val prev = _state.value.currentContent
                val (updated, newSel) = LassoGeometry.pasteClipboard(prev, clip.content)
                _state.value = _state.value.copy(
                    activeSelection = newSel,
                    toolConfig = _state.value.toolConfig.copy(toolType = ToolType.LASSO)
                )
                onContentMutated(prev, updated)
            }
            is AppClipboardItem.CapturedImage -> {
                val page = currentPage() ?: return
                viewModelScope.launch {
                    val clonedName = repo.cloneImageFile(clip.fileName)
                    if (clonedName == null) {
                        _state.value = _state.value.copy(statusMessage = "Could not paste image")
                        return@launch
                    }
                    val bounds = LassoGeometry.fitCapturedImageBounds(
                        srcWidthPt = clip.widthPt,
                        srcHeightPt = clip.heightPt,
                        pageWidthPt = page.widthPt,
                        pageHeightPt = page.heightPt
                    )
                    val img = CanvasImage(
                        id = UUID.randomUUID().toString(),
                        fileName = clonedName,
                        x = bounds.left,
                        y = bounds.top,
                        width = bounds.width,
                        height = bounds.height
                    )
                    val prev = _state.value.currentContent
                    _state.value = _state.value.copy(
                        selectedImageId = img.id,
                        selectedBlockId = null,
                        activeSelection = SelectionSet(),
                        statusMessage = "Pasted captured image"
                    )
                    onContentMutated(prev, prev.copy(images = prev.images + img))
                }
            }
        }
    }

    fun insertCapturedImageOnPrimary(
        region: CapturedRegion,
        centerNormX: Float = 0.5f,
        centerNormY: Float = 0.42f,
        statusLabel: String = "Inserted captured image"
    ) = insertCapturedImage(region, centerNormX, centerNormY, statusLabel)

    fun insertCapturedImage(
        region: CapturedRegion,
        centerNormX: Float = 0.5f,
        centerNormY: Float = 0.42f,
        statusLabel: String = "Inserted captured image"
    ) {
        val page = currentPage() ?: return
        viewModelScope.launch {
            val fileName = repo.saveBitmapAsImage(region.bitmap)
            if (fileName == null) {
                _state.value = _state.value.copy(statusMessage = "Could not insert captured image")
                return@launch
            }
            val bounds = LassoGeometry.fitCapturedImageBounds(
                srcWidthPt = region.widthPt,
                srcHeightPt = region.heightPt,
                pageWidthPt = page.widthPt,
                pageHeightPt = page.heightPt,
                centerNormX = centerNormX,
                centerNormY = centerNormY
            )
            val img = CanvasImage(
                id = UUID.randomUUID().toString(),
                fileName = fileName,
                x = bounds.left,
                y = bounds.top,
                width = bounds.width,
                height = bounds.height
            )
            val prev = _state.value.currentContent
            _state.value = _state.value.copy(
                selectedImageId = img.id,
                selectedBlockId = null,
                activeSelection = SelectionSet(),
                statusMessage = statusLabel
            )
            onContentMutated(prev, prev.copy(images = prev.images + img))
        }
    }

    fun sendCapturedImageToSecondary(
        region: CapturedRegion,
        centerNormX: Float = 0.5f,
        centerNormY: Float = 0.42f
    ) {
        val secId = _state.value.secondaryNotebookId ?: return
        viewModelScope.launch {
            val fileName = repo.saveBitmapAsImage(region.bitmap)
            if (fileName == null) {
                _state.value = _state.value.copy(statusMessage = "Could not send captured image")
                return@launch
            }
            val secPages = repo.getPages(secId)
            if (secPages.isEmpty()) return@launch
            val targetIdx = _state.value.secondaryCurrentPageIndex.coerceIn(0, secPages.lastIndex)
            val targetPage = secPages[targetIdx]
            val bounds = LassoGeometry.fitCapturedImageBounds(
                srcWidthPt = region.widthPt,
                srcHeightPt = region.heightPt,
                pageWidthPt = targetPage.widthPt,
                pageHeightPt = targetPage.heightPt,
                centerNormX = centerNormX,
                centerNormY = centerNormY
            )
            val img = CanvasImage(
                id = UUID.randomUUID().toString(),
                fileName = fileName,
                x = bounds.left,
                y = bounds.top,
                width = bounds.width,
                height = bounds.height
            )
            val ok = mutateExternalPage(secId, targetIdx) { current ->
                current.copy(images = current.images + img)
            }
            if (ok) {
                container.driveSyncManager.markEditedInEditor()
                _state.value = _state.value.copy(statusMessage = "Dropped captured image onto second pane")
            }
        }
    }

    /**
     * Moves the lassoed items from [sourceIndex] directly onto [targetIndex] at page offset ([dx], [dy]),
     * updating undo stacks and persisting both pages off the main thread.
     */
    fun moveSelectionToPage(
        sourceIndex: Int,
        targetIndex: Int,
        selection: SelectionSet,
        dx: Float,
        dy: Float
    ) {
        if (selection.isEmpty || sourceIndex == targetIndex) return
        val pages = _state.value.pages
        val sourcePage = pages.getOrNull(sourceIndex) ?: return
        val targetPage = pages.getOrNull(targetIndex) ?: return

        viewModelScope.launch {
            val sourceBefore = loadForEdit(sourcePage) ?: return@launch
            val extracted = LassoGeometry.extractClipboard(sourceBefore, selection)
            if (extracted.isEmpty) return@launch

            val sourceAfter = LassoGeometry.deleteSelection(sourceBefore, selection)
            val targetBefore = loadForEdit(targetPage) ?: return@launch
            val (targetAfter, newSel) = LassoGeometry.pasteClipboard(targetBefore, extracted, offsetX = dx, offsetY = dy)

            undoManager(sourcePage.id).recordTransition(sourceBefore, sourceAfter)
            undoManager(targetPage.id).recordTransition(targetBefore, targetAfter)
            val sourceRev = shared.putExternalContent(notebookId, sourcePage.id, sourceAfter, paneId, previousContentJson = sourcePage.contentJson)
            val targetRev = shared.putExternalContent(notebookId, targetPage.id, targetAfter, paneId, previousContentJson = targetPage.contentJson)

            if (shared.beginSave(sourcePage.id, sourceRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = sourcePage.id,
                    content = sourceAfter,
                    revision = sourceRev,
                    onStored = { stored ->
                        shared.markSaved(sourcePage.id, stored, sourceAfter, sourceRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(sourcePage.id, sourceRev) }
                )
            }
            if (shared.beginSave(targetPage.id, targetRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = targetPage.id,
                    content = targetAfter,
                    revision = targetRev,
                    onStored = { stored ->
                        shared.markSaved(targetPage.id, stored, targetAfter, targetRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(targetPage.id, targetRev) }
                )
            }
            container.driveSyncManager.markEditedInEditor()

            val targetUm = undoManager(targetPage.id)
            container.notebookSessionStore.updatePageIndex(notebookId, targetIndex)
            if (isPrimary) container.tabsManager.updatePageIndex(notebookId, targetIndex)
            shared.registry.setActivePage(paneId, targetPage.id)
            val curState = _state.value
            _state.value = curState.copy(
                currentPageIndex = targetIndex,
                pageJumpToken = curState.pageJumpToken + 1,
                pageRead = PageRead.READY,
                currentContent = targetAfter,
                contentVersion = ++versionCounter,
                activeSelection = newSel,
                selectedBlockId = null,
                selectedImageId = null,
                canUndo = targetUm.canUndo,
                canRedo = targetUm.canRedo,
                statusMessage = "Moved ${selection.totalCount} item(s) to page ${targetIndex + 1}"
            )
        }
    }

    /**
     * Moves a Notion block from [sourceIndex] onto [targetIndex] at ([targetX], [targetY]),
     * updating undo stacks, cache, tab page index, and persisting both pages off the main thread.
     */
    fun moveBlockToPage(
        sourceIndex: Int,
        targetIndex: Int,
        blockId: String,
        targetX: Float,
        targetY: Float
    ) {
        if (sourceIndex == targetIndex) return
        val pages = _state.value.pages
        val sourcePage = pages.getOrNull(sourceIndex) ?: return
        val targetPage = pages.getOrNull(targetIndex) ?: return

        viewModelScope.launch {
            val sourceBefore = loadForEdit(sourcePage) ?: return@launch
            val block = sourceBefore.blocks.firstOrNull { it.id == blockId } ?: return@launch
            val sourceAfter = sourceBefore.copy(blocks = sourceBefore.blocks.filterNot { it.id == blockId })

            val targetBefore = loadForEdit(targetPage) ?: return@launch
            val movedBlock = block.copy(x = targetX, y = targetY)
            val targetAfter = targetBefore.copy(
                blocks = targetBefore.blocks.filterNot { it.id == blockId } + movedBlock
            )

            undoManager(sourcePage.id).recordTransition(sourceBefore, sourceAfter)
            undoManager(targetPage.id).recordTransition(targetBefore, targetAfter)
            val sourceRev = shared.putExternalContent(notebookId, sourcePage.id, sourceAfter, paneId, previousContentJson = sourcePage.contentJson)
            val targetRev = shared.putExternalContent(notebookId, targetPage.id, targetAfter, paneId, previousContentJson = targetPage.contentJson)

            if (shared.beginSave(sourcePage.id, sourceRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = sourcePage.id,
                    content = sourceAfter,
                    revision = sourceRev,
                    onStored = { stored ->
                        shared.markSaved(sourcePage.id, stored, sourceAfter, sourceRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(sourcePage.id, sourceRev) }
                )
            }
            if (shared.beginSave(targetPage.id, targetRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = targetPage.id,
                    content = targetAfter,
                    revision = targetRev,
                    onStored = { stored ->
                        shared.markSaved(targetPage.id, stored, targetAfter, targetRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(targetPage.id, targetRev) }
                )
            }
            container.driveSyncManager.markEditedInEditor()
            container.notebookSessionStore.updatePageIndex(notebookId, targetIndex)
            if (isPrimary) container.tabsManager.updatePageIndex(notebookId, targetIndex)
            shared.registry.setActivePage(paneId, targetPage.id)

            val targetUm = undoManager(targetPage.id)
            val curState = _state.value
            _state.value = curState.copy(
                currentPageIndex = targetIndex,
                pageJumpToken = curState.pageJumpToken + 1,
                pageRead = PageRead.READY,
                currentContent = targetAfter,
                contentVersion = ++versionCounter,
                activeSelection = SelectionSet(),
                selectedBlockId = movedBlock.id,
                selectedImageId = null,
                canUndo = targetUm.canUndo,
                canRedo = targetUm.canRedo,
                statusMessage = "Moved block to page ${targetIndex + 1}"
            )
        }
    }

    /**
     * Moves an image from [sourceIndex] onto [targetIndex] at ([targetX], [targetY]),
     * updating undo stacks, cache, tab page index, and persisting both pages off the main thread.
     */
    fun moveImageToPage(
        sourceIndex: Int,
        targetIndex: Int,
        imageId: String,
        targetX: Float,
        targetY: Float
    ) {
        if (sourceIndex == targetIndex) return
        val pages = _state.value.pages
        val sourcePage = pages.getOrNull(sourceIndex) ?: return
        val targetPage = pages.getOrNull(targetIndex) ?: return

        viewModelScope.launch {
            val sourceBefore = loadForEdit(sourcePage) ?: return@launch
            val image = sourceBefore.images.firstOrNull { it.id == imageId } ?: return@launch
            val sourceAfter = sourceBefore.copy(images = sourceBefore.images.filterNot { it.id == imageId })

            val targetBefore = loadForEdit(targetPage) ?: return@launch
            val movedImage = image.copy(x = targetX, y = targetY)
            val targetAfter = targetBefore.copy(
                images = targetBefore.images.filterNot { it.id == imageId } + movedImage
            )

            undoManager(sourcePage.id).recordTransition(sourceBefore, sourceAfter)
            undoManager(targetPage.id).recordTransition(targetBefore, targetAfter)
            val sourceRev = shared.putExternalContent(notebookId, sourcePage.id, sourceAfter, paneId, previousContentJson = sourcePage.contentJson)
            val targetRev = shared.putExternalContent(notebookId, targetPage.id, targetAfter, paneId, previousContentJson = targetPage.contentJson)

            if (shared.beginSave(sourcePage.id, sourceRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = sourcePage.id,
                    content = sourceAfter,
                    revision = sourceRev,
                    onStored = { stored ->
                        shared.markSaved(sourcePage.id, stored, sourceAfter, sourceRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(sourcePage.id, sourceRev) }
                )
            }
            if (shared.beginSave(targetPage.id, targetRev)) {
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = targetPage.id,
                    content = targetAfter,
                    revision = targetRev,
                    onStored = { stored ->
                        shared.markSaved(targetPage.id, stored, targetAfter, targetRev, computeContentFingerprint(stored))
                    },
                    onComplete = { shared.endSave(targetPage.id, targetRev) }
                )
            }
            container.driveSyncManager.markEditedInEditor()
            container.notebookSessionStore.updatePageIndex(notebookId, targetIndex)
            if (isPrimary) container.tabsManager.updatePageIndex(notebookId, targetIndex)
            shared.registry.setActivePage(paneId, targetPage.id)

            val targetUm = undoManager(targetPage.id)
            val curState = _state.value
            _state.value = curState.copy(
                currentPageIndex = targetIndex,
                pageJumpToken = curState.pageJumpToken + 1,
                pageRead = PageRead.READY,
                currentContent = targetAfter,
                contentVersion = ++versionCounter,
                activeSelection = SelectionSet(),
                selectedBlockId = null,
                selectedImageId = movedImage.id,
                canUndo = targetUm.canUndo,
                canRedo = targetUm.canRedo,
                statusMessage = "Moved image to page ${targetIndex + 1}"
            )
        }
    }

    fun deleteSelection() {
        val sel = _state.value.activeSelection
        if (sel.isEmpty) return
        val prev = _state.value.currentContent
        val updated = LassoGeometry.deleteSelection(prev, sel)
        _state.value = _state.value.copy(activeSelection = SelectionSet())
        onContentMutated(prev, updated, authoritativeReset = true)
    }

    // Text box & image insertion
    fun upsertTextBox(
        existingId: String?,
        x: Float,
        y: Float,
        text: String,
        fontSizeSp: Float,
        colorArgb: Long,
        backgroundColorArgb: Long?,
        isBold: Boolean,
        isItalic: Boolean
    ) {
        val prev = _state.value.currentContent
        val trimmed = text.trim()
        val updatedList = if (existingId != null) {
            if (trimmed.isEmpty()) {
                prev.textBoxes.filterNot { it.id == existingId }
            } else {
                prev.textBoxes.map {
                    if (it.id == existingId) it.copy(
                        text = trimmed,
                        fontSizeSp = fontSizeSp,
                        colorArgb = colorArgb,
                        backgroundColorArgb = backgroundColorArgb,
                        isBold = isBold,
                        isItalic = isItalic
                    ) else it
                }
            }
        } else {
            if (trimmed.isEmpty()) return
            val page = currentPage() ?: return
            prev.textBoxes + page.newTextBox(x, y, trimmed).copy(
                fontSizeSp = fontSizeSp,
                colorArgb = colorArgb,
                backgroundColorArgb = backgroundColorArgb,
                isBold = isBold,
                isItalic = isItalic
            )
        }
        onContentMutated(prev, prev.copy(textBoxes = updatedList))
    }

    fun selectImage(imageId: String?) {
        _state.value = _state.value.copy(
            selectedImageId = imageId,
            selectedBlockId = if (imageId != null) null else _state.value.selectedBlockId,
            activeSelection = if (imageId != null) SelectionSet() else _state.value.activeSelection
        )
    }

    fun copySelectedImage() {
        val imgId = _state.value.selectedImageId ?: return
        val img = _state.value.currentContent.images.firstOrNull { it.id == imgId } ?: return
        container.clipboard.value = AppClipboardItem.CapturedImage(
            fileName = img.fileName,
            widthPt = img.width,
            heightPt = img.height
        )
        _state.value = _state.value.copy(
            hasClipboard = true,
            statusMessage = "Image copied — paste in any notebook"
        )
    }

    fun duplicateSelectedImage() {
        val imgId = _state.value.selectedImageId ?: return
        val img = _state.value.currentContent.images.firstOrNull { it.id == imgId } ?: return
        viewModelScope.launch {
            val clonedName = repo.cloneImageFile(img.fileName) ?: return@launch
            val page = currentPage()
            val maxX = ((page?.widthPt ?: 1200f) - img.width).coerceAtLeast(0f)
            val maxY = ((page?.heightPt ?: 1600f) - img.height).coerceAtLeast(0f)
            val copy = img.copy(
                id = UUID.randomUUID().toString(),
                fileName = clonedName,
                x = (img.x + 28f).coerceIn(0f, maxX),
                y = (img.y + 28f).coerceIn(0f, maxY)
            )
            val prev = _state.value.currentContent
            _state.value = _state.value.copy(selectedImageId = copy.id)
            onContentMutated(prev, prev.copy(images = prev.images + copy))
        }
    }

    fun deleteSelectedImage() {
        val imgId = _state.value.selectedImageId ?: return
        val prev = _state.value.currentContent
        val nextImages = prev.images.filterNot { it.id == imgId }
        if (nextImages.size == prev.images.size) return
        _state.value = _state.value.copy(selectedImageId = null)
        onContentMutated(prev, prev.copy(images = nextImages))
    }

    fun insertImage(image: CanvasImage) {
        val content = _state.value.currentContent
        applyPageAction(content.copy(images = content.images + image), SelectionSet(imageIds = setOf(image.id)))
    }

    fun applyPageAction(updated: PageContent, selected: SelectionSet) {
        val state = _state.value
        if (state.pageRead != PageRead.READY || updated === state.currentContent) return
        val imageId = selected.imageIds.singleOrNull()?.takeIf { selected.totalCount == 1 }
        val lasso = if (imageId == null) selected else SelectionSet()
        _state.value = state.copy(
            selectedImageId = imageId, selectedBlockId = null, activeSelection = lasso,
            toolConfig = if (lasso.isEmpty) state.toolConfig else state.toolConfig.copy(toolType = ToolType.LASSO)
        )
        onContentMutated(state.currentContent, updated)
    }

    // Flexcil-style Split / Popup Note controls
    fun openSecondaryNote(secondaryId: String, splitMode: Boolean = false, targetPageIndex: Int? = null) {
        val nextPageIndex = when {
            targetPageIndex != null -> targetPageIndex
            secondaryId == _state.value.secondaryNotebookId -> _state.value.secondaryCurrentPageIndex
            else -> container.notebookSessionStore.get(secondaryId).lastPageIndex
        }
        _state.value = _state.value.copy(
            secondaryNotebookId = secondaryId,
            secondaryCurrentPageIndex = nextPageIndex,
            secondaryTargetPageIndex = targetPageIndex,
            secondaryJumpToken = if (targetPageIndex != null) _state.value.secondaryJumpToken + 1 else _state.value.secondaryJumpToken,
            isSecondarySplitMode = splitMode,
            isSecondaryMinimized = false
        )
    }

    fun onSecondaryPageChanged(pageIndex: Int) {
        _state.value = _state.value.copy(secondaryCurrentPageIndex = pageIndex)
    }

    fun jumpToReference(targetNotebookId: String, targetPageIndex: Int) {
        if (targetNotebookId == notebookId) {
            goToPage(targetPageIndex)
            _state.value = _state.value.copy(statusMessage = "Jumped to page ${targetPageIndex + 1}")
        } else {
            openSecondaryNote(
                secondaryId = targetNotebookId,
                splitMode = _state.value.isSecondarySplitMode,
                targetPageIndex = targetPageIndex
            )
            _state.value = _state.value.copy(statusMessage = "Opened linked source at page ${targetPageIndex + 1}")
        }
    }

    fun createNotebookInNewTab(onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val prefs = prefsRepo.current()
            val created = repo.createNotebook(
                title = "Untitled Note",
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex
            )
            container.tabsManager.openTab(created.id)
            onCreated(created.id)
        }
    }

    fun createAndOpenPopupStudyNote() {
        viewModelScope.launch {
            val prefs = prefsRepo.current()
            val parentTitle = _state.value.notebook?.title ?: "Note"
            val created = repo.createNotebook(
                title = "$parentTitle — Study Note",
                folderId = _state.value.notebook?.folderId,
                coverColorHex = "#0EA5E9",
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex,
                initialPageCount = 2
            )
            openSecondaryNote(created.id, splitMode = false)
        }
    }

    fun toggleSecondaryMode() {
        _state.value = _state.value.copy(
            isSecondarySplitMode = !_state.value.isSecondarySplitMode,
            isSecondaryMinimized = false
        )
    }

    fun toggleSecondaryMinimized() {
        _state.value = _state.value.copy(isSecondaryMinimized = !_state.value.isSecondaryMinimized)
    }

    fun closeSecondaryNote() {
        _state.value = _state.value.copy(
            secondaryNotebookId = null,
            secondaryCurrentPageIndex = 0,
            secondaryTargetPageIndex = null,
            isSecondarySplitMode = false,
            isSecondaryMinimized = false
        )
    }

    fun exportPdf(onReady: (File) -> Unit) {
        val nb = _state.value.notebook ?: return
        viewModelScope.launch {
            flushSaveSuspending()
            val pages = repo.getPages(nb.id)
            val file = container.pdfExportManager.exportToCacheFile(nb, pages)
            if (file != null) onReady(file) else _state.value = _state.value.copy(statusMessage = "PDF export failed")
        }
    }

    fun savePdfToUri(uri: Uri) {
        val nb = _state.value.notebook ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(statusMessage = "Saving PDF…")
            flushSaveSuspending()
            val pages = repo.getPages(nb.id)
            val ok = container.pdfExportManager.exportToUri(nb, pages, uri)
            _state.value = _state.value.copy(
                statusMessage = if (ok) "Saved as PDF" else "Could not save PDF"
            )
        }
    }

    fun clearStatusMessage() {
        _state.value = _state.value.copy(statusMessage = null)
    }

    private fun scheduleDebouncedSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400L)
            flushAllDirtyPagesDetached(refreshRaster = true)
        }
    }

    private suspend fun flushSaveSuspending() {
        saveJob?.cancel()
        flushAllDirtyPagesDetached(refreshRaster = true)
        repo.awaitPendingSaves()
    }

    private fun flushAllDirtyPagesDetached(refreshRaster: Boolean = true): Boolean {
        val toSave = shared.snapshotDirtyForNotebook(notebookId)
        if (toSave.isEmpty()) return false
        val sharedRef = shared
        val nbId = notebookId
        toSave.forEach { entry ->
            if (!sharedRef.beginSave(entry.pageId, entry.revision)) return@forEach
            val onStored: (String) -> Unit = if (refreshRaster) {
                { stored ->
                    sharedRef.markSaved(
                        pageId = entry.pageId,
                        storedJson = stored,
                        savedContent = entry.content,
                        savedRevision = entry.revision,
                        fingerprint = SharedEditorResources.computeContentFingerprint(stored)
                    )
                    schedulePostSaveRasterRefresh(entry.pageId, stored, entry.content)
                }
            } else {
                { stored ->
                    sharedRef.markSaved(
                        pageId = entry.pageId,
                        storedJson = stored,
                        savedContent = entry.content,
                        savedRevision = entry.revision,
                        fingerprint = SharedEditorResources.computeContentFingerprint(stored)
                    )
                }
            }
            repo.savePageContentDetached(
                notebookId = nbId,
                pageId = entry.pageId,
                content = entry.content,
                revision = entry.revision,
                onStored = onStored,
                onComplete = {
                    sharedRef.endSave(entry.pageId, entry.revision)
                }
            )
        }
        return true
    }

    fun flushSaveImmediately(triggerSyncOnComplete: Boolean = false, refreshRaster: Boolean = true) {
        saveJob?.cancel()
        if (flushAllDirtyPagesDetached(refreshRaster = refreshRaster) && triggerSyncOnComplete) {
            // MainActivity.onStop releases the editor gate. Sync joins detached saves.
            container.driveSyncManager.markEditedInEditor()
        }
    }

    private var switchingTabs = false

    fun prepareTabSwitch() {
        switchingTabs = true
        tabIndexDebounceJob?.cancel()
        zoomPersistJob?.cancel()
        container.notebookSessionStore.updatePageIndex(notebookId, _state.value.currentPageIndex)
        container.notebookSessionStore.updateZoomPercent(notebookId, _state.value.zoomPercent)
        if (isPrimary) {
            container.tabsManager.updatePageIndex(notebookId, _state.value.currentPageIndex)
        }
        flushSaveImmediately(refreshRaster = false)
    }

    override fun onCleared() {
        saveJob?.cancel()
        tabIndexDebounceJob?.cancel()
        zoomPersistJob?.cancel()
        idleWarmupJob?.cancel()
        decodeTracker.cancelAll()
        container.notebookSessionStore.updatePageIndex(notebookId, _state.value.currentPageIndex)
        container.notebookSessionStore.updateZoomPercent(notebookId, _state.value.zoomPercent)
        if (isPrimary) {
            container.tabsManager.updatePageIndex(notebookId, _state.value.currentPageIndex)
        }
        flushAllDirtyPagesDetached(refreshRaster = false)
        val pdfsToEvict = shared.registry.unregisterPane(paneId)
        if (!(isPrimary && switchingTabs)) {
            pdfsToEvict.forEach {
                container.pdfPageCache.evictNotebook(it)
                container.pdfTextService.evictNotebook(it)
            }
        }
        if (isPrimary && !switchingTabs) {
            container.driveSyncManager.requestSyncAfterEditorExit(com.noteit.app.sync.DriveSyncManager.NOTEBOOK_EDITOR_HOLDER)
        }
        super.onCleared()
    }
}

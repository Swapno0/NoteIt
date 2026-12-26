package com.noteit.app.ui.editor

import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.HandwritingCanvas
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.PageRasterKey
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.ink.SyncedBlockMerger
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.InkStroke
import com.noteit.app.model.NotionTemplates
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.ToolType
import com.noteit.app.ui.components.ConfirmDeleteDialog
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt

/**
 * Flexcil-style live-reactive secondary study note pane supporting:
 * - Instant real-time sync with Room (edits to the same file or shared Live Synced Blocks reflect live!)
 * - Clickable Flexcil jump-back reference links
 * - Floating draggable & resizable popup window OR docked side-by-side split view
 */
@Composable
fun SecondaryNotePane(
    container: AppContainer,
    notebookId: String,
    isSplitMode: Boolean,
    isMinimized: Boolean,
    direction: PageScrollDirection,
    targetPageIndex: Int? = null,
    jumpToken: Int = 0,
    onCurrentPageChanged: (Int) -> Unit = {},
    onReferenceLinkClicked: (String, Int) -> Unit = { _, _ -> },
    onMirrorBlockToPrimary: (CanvasBlock) -> Unit = {},
    onToggleMode: () -> Unit,
    onToggleMinimize: () -> Unit,
    onClose: () -> Unit,
    workspaceWidthPx: Float = 0f,
    workspaceHeightPx: Float = 0f,
    isDropTargetHighlighted: Boolean = false,
    clearCaptureToken: Int = 0,
    onBoundsInWindowChanged: (Rect) -> Unit = {},
    onCopyCapturedRegion: (CapturedRegion) -> Unit = {},
    onSendCapturedToPrimary: (CapturedRegion) -> Unit = {},
    onCaptureDragStart: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragMove: (Float, Float) -> Unit = { _, _ -> },
    onCaptureDragEnd: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragCancel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val repo = container.noteRepository
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val clipboardItem by container.clipboard.collectAsState()
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val savedPresets by remember(repo) { repo.observePenPresets() }.collectAsState(initial = emptyList())
    val presets = remember(savedPresets) {
        savedPresets.mapNotNull { preset ->
            SecondaryTools.presetTool(preset.toolType)?.let { preset to it }
        }
    }

    var notebook by remember(notebookId) { mutableStateOf<NotebookEntity?>(null) }
    var pages by remember(notebookId) { mutableStateOf<List<PageEntity>>(emptyList()) }
    var pageIndex by remember(notebookId) { mutableIntStateOf(0) }
    var pageRead by remember(notebookId) { mutableStateOf(PageRead.LOADING) }
    val failedReads = remember(notebookId) { mutableSetOf<String>() }
    var currentContent by remember(notebookId) { mutableStateOf(PageContent()) }
    var contentVersion by remember(notebookId) { mutableLongStateOf(1L) }
    var syncedBlocks by remember(notebookId) { mutableStateOf(emptyMap<String, SyncedBlockPayload>()) }
    var selectedBlockId by remember(notebookId) { mutableStateOf<String?>(null) }
    var selectedImageId by remember(notebookId) { mutableStateOf<String?>(null) }
    var activeSelection by remember(notebookId) { mutableStateOf(SelectionSet()) }
    var openPopoverTool by remember(notebookId) { mutableStateOf<ToolType?>(null) }
    var showPalette by remember(notebookId) { mutableStateOf(false) }
    val openPalette = {
        openPopoverTool = null
        showPalette = true
    }
    var showInsertBlockDialog by remember(notebookId) { mutableStateOf(false) }
    var textEditRequest by remember(notebookId) { mutableStateOf<Triple<Float, Float, CanvasTextBox?>?>(null) }
    var editingBlock by remember(notebookId) { mutableStateOf<CanvasBlock?>(null) }
    var confirmClearPage by remember(notebookId) { mutableStateOf(false) }
    var confirmDeleteImage by remember(notebookId) { mutableStateOf<CanvasImage?>(null) }
    var confirmDeleteSelection by remember(notebookId) { mutableStateOf(false) }
    var lastLocalJson by remember(notebookId) { mutableStateOf("") }
    var hasUnsavedEdits by remember(notebookId) { mutableStateOf(false) }
    var saveJob by remember(notebookId) { mutableStateOf<Job?>(null) }
    var pendingSavePageId by remember(notebookId) { mutableStateOf<String?>(null) }
    var pendingSaveContent by remember(notebookId) { mutableStateOf<PageContent?>(null) }
    val undoManager = remember(notebookId) { UndoRedoManager(40) }
    var canUndo by remember(notebookId) { mutableStateOf(false) }
    var canRedo by remember(notebookId) { mutableStateOf(false) }
    val secondaryBudgetBytes = remember(container.memoryClassMb) {
        PageContentCacheBudgets.secondaryBudgetBytes(container.memoryClassMb)
    }
    val secondaryContentCache = remember(notebookId, secondaryBudgetBytes) {
        WeightedPageContentCache(
            maxBytes = secondaryBudgetBytes,
            onEvicted = { evictedId, evictedContent ->
                if (hasUnsavedEdits && pendingSavePageId == evictedId) {
                    hasUnsavedEdits = false
                    pendingSavePageId = null
                    pendingSaveContent = null
                    repo.savePageContentDetached(
                        notebookId = notebookId,
                        pageId = evictedId,
                        content = evictedContent
                    )
                }
            }
        )
    }
    val secondaryLastJson = remember(notebookId) { LruCache<String, String>(128) }
    val secondaryDecodeTracker = remember(notebookId) { PageDecodeJobTracker() }
    @OptIn(ExperimentalCoroutinesApi::class)
    val secondaryDecodeDispatcher = remember(notebookId) { Dispatchers.Default.limitedParallelism(2) }
    @OptIn(ExperimentalCoroutinesApi::class)
    val secondaryRasterIoDispatcher = remember(notebookId) { Dispatchers.IO.limitedParallelism(2) }
    val secondaryInFlightRasters = remember(notebookId) { java.util.concurrent.ConcurrentHashMap.newKeySet<String>() }
    val secondaryCacheListeners = remember(notebookId) { CopyOnWriteArraySet<() -> Unit>() }
    val registerSecondaryInvalidator = remember(notebookId) {
        { listener: () -> Unit ->
            secondaryCacheListeners.add(listener)
            val unregister: () -> Unit = { secondaryCacheListeners.remove(listener) }
            unregister
        }
    }
    fun notifySecondaryCacheUpdated() {
        for (listener in secondaryCacheListeners) {
            listener()
        }
    }
    var secondaryCanvasJumpToken by remember(notebookId) { mutableIntStateOf(0) }
    var secondaryLastFocusedIdx by remember(notebookId) { mutableIntStateOf(0) }
    var secondaryScrollDir by remember(notebookId) { mutableStateOf(ScrollDirection.NONE) }
    val memoryTrimGen by container.memoryTrimGeneration.collectAsState()
    var secondaryCapturedRegion by remember(notebookId) { mutableStateOf<CapturedRegion?>(null) }
    var localClearCaptureToken by remember(notebookId) { mutableIntStateOf(0) }
    val effectiveClearCaptureToken = clearCaptureToken + localClearCaptureToken

    LaunchedEffect(memoryTrimGen) {
        if (memoryTrimGen > 0) {
            val activeId = pages.getOrNull(pageIndex)?.id
            secondaryContentCache.trimCleanEntries(secondaryBudgetBytes / 4) { id ->
                id == activeId || id == pendingSavePageId
            }
        }
    }

    LaunchedEffect(clearCaptureToken) {
        secondaryCapturedRegion = null
    }

    var toolConfig by remember {
        mutableStateOf(
            CanvasToolConfig(
                toolType = SecondaryTools.pen,
                colorArgb = 0xFF1E293B,
                strokeWidth = 4.2f
            )
        )
    }

    val effectiveToolConfig = remember(
        toolConfig,
        direction,
        prefs.palmRejectionMode,
        prefs.motionPredictionEnabled,
        prefs.autoShapeSnapEnabled
    ) {
        toolConfig.copy(
            pageScrollDirection = direction,
            palmRejectionMode = prefs.palmRejectionMode,
            motionPredictionEnabled = prefs.motionPredictionEnabled,
            autoShapeSnapEnabled = prefs.autoShapeSnapEnabled
        )
    }

    // Popup drag/resize state
    var offsetX by remember { mutableFloatStateOf(40f) }
    var offsetY by remember { mutableFloatStateOf(140f) }
    var popupWidthPx by remember { mutableFloatStateOf(with(density) { 350.dp.toPx() }) }
    var popupHeightPx by remember { mutableFloatStateOf(with(density) { 470.dp.toPx() }) }

    fun flushPendingSaveDetached() {
        saveJob?.cancel()
        saveJob = null
        val pid = pendingSavePageId
        val content = pendingSaveContent
        if (hasUnsavedEdits && pid != null && content != null) {
            hasUnsavedEdits = false
            pendingSavePageId = null
            pendingSaveContent = null
            repo.savePageContentDetached(
                notebookId = notebookId,
                pageId = pid,
                content = content,
                onStored = { stored -> secondaryLastJson.put(pid, stored) }
            )
        }
    }

    fun saveAndPropagate(updated: PageContent) {
        if (pageRead != PageRead.READY) return
        val page = pages.getOrNull(pageIndex) ?: return
        hasUnsavedEdits = true
        pendingSavePageId = page.id
        pendingSaveContent = updated
        secondaryContentCache.put(page.id, updated)
        container.driveSyncManager.markEditedInEditor()
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(400L)
            val stored = repo.savePageContent(notebookId, page.id, updated)
            lastLocalJson = stored
            secondaryLastJson.put(page.id, stored)
            container.putSharedPageContent(page.id, stored, updated)
            if (pendingSavePageId == page.id && pendingSaveContent === updated) {
                hasUnsavedEdits = false
                pendingSavePageId = null
                pendingSaveContent = null
            }
            if (page.pdfPageIndex == null && !updated.isEmpty) {
                val tpl = PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED
                val key = PageRasterKey.create(
                    pageId = page.id,
                    contentStamp = stored,
                    template = tpl,
                    paperColorHex = page.paperColorHex,
                    widthPt = page.widthPt,
                    heightPt = page.heightPt,
                    targetWidthPx = 900,
                    syncedBlocksHash = syncedBlocks.hashCode()
                )
                val merged = SyncedBlockMerger.mergeIntoPage(updated, syncedBlocks)
                scope.launch(secondaryDecodeDispatcher) {
                    container.pageRasterCache.renderAndCache(key, merged, repo.imageDir, persistToDisk = true)
                    notifySecondaryCacheUpdated()
                }
            }
        }
    }

    fun propagateSyncedBlock(block: CanvasBlock) {
        val groupId = block.syncGroupId ?: return
        scope.launch {
            repo.upsertSyncedBlock(groupId, SyncedBlockMerger.extractPayload(block))
        }
    }

    fun scheduleSecondaryNativeWarm(page: PageEntity, content: PageContent) {
        if (content.strokes.isEmpty()) return
        val isDark = page.pdfPageIndex == null && PaperColorPalette.isDarkPaper(page.paperColorHex)
        val warmJob = scope.launch(secondaryDecodeDispatcher) {
            var warmedAny = false
            for (stroke in content.strokes) {
                ensureActive()
                if (InkStrokeBridge.getCachedNativeStroke(stroke, isDark) == null) {
                    InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                    warmedAny = true
                }
            }
            if (warmedAny) {
                notifySecondaryCacheUpdated()
            }
        }
        secondaryDecodeTracker.registerWarm(page.id, warmJob)
    }

    fun secondaryRasterKeyFor(page: PageEntity): PageRasterKey {
        val tpl = PaperTemplate.entries.find { it.name == page.template } ?: PaperTemplate.RULED
        return PageRasterKey.create(
            pageId = page.id,
            contentStamp = page.contentJson,
            template = tpl,
            paperColorHex = page.paperColorHex,
            widthPt = page.widthPt,
            heightPt = page.heightPt,
            targetWidthPx = 900,
            syncedBlocksHash = syncedBlocks.hashCode()
        )
    }

    fun scheduleSecondaryRasterDiskLoad(page: PageEntity, key: PageRasterKey) {
        if (!secondaryInFlightRasters.add(key.memoryKey)) return
        scope.launch(secondaryRasterIoDispatcher) {
            try {
                val loaded = container.pageRasterCache.loadFromDisk(key)
                if (loaded != null) {
                    notifySecondaryCacheUpdated()
                }
            } finally {
                secondaryInFlightRasters.remove(key.memoryKey)
            }
        }
    }

    suspend fun loadPage(page: PageEntity, refreshing: Boolean = false): PageContent? {
        val cached = secondaryContentCache.get(page.id)
        if (cached != null && (secondaryLastJson.get(page.id) == page.contentJson || pendingSavePageId == page.id)) {
            return cached
        }
        val sharedHit = container.getSharedPageContent(page.id, page.contentJson)
        val isDark = page.pdfPageIndex == null && PaperColorPalette.isDarkPaper(page.paperColorHex)
        val live = if (refreshing) repo.recentlyWrittenContent(page) else null
        val rasterKey = if (page.pdfPageIndex == null) secondaryRasterKeyFor(page) else null
        val decoded = live ?: sharedHit ?: withContext(secondaryDecodeDispatcher) {
            val parsed = PageContentSerializer.decodeFast(page.id, page.contentJson) ?: return@withContext null
            container.putSharedPageContent(page.id, page.contentJson, parsed)
            if (rasterKey != null && !parsed.isEmpty &&
                container.pageRasterCache.getMemoryCached(rasterKey) == null
            ) {
                val merged = SyncedBlockMerger.mergeIntoPage(parsed, syncedBlocks)
                container.pageRasterCache.loadFromDisk(rasterKey)
                    ?: container.pageRasterCache.renderAndCache(rasterKey, merged, repo.imageDir, persistToDisk = true)
                notifySecondaryCacheUpdated()
            } else if (parsed.strokes.isNotEmpty()) {
                for (stroke in parsed.strokes) {
                    ensureActive()
                    if (InkStrokeBridge.getCachedNativeStroke(stroke, isDark) == null) {
                        InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                    }
                }
            }
            parsed
        }
        val latest = pages.getOrNull(page.pageIndex)
        if (latest?.id != page.id || latest.contentJson != page.contentJson) return null
        if (pendingSavePageId == page.id) return pendingSaveContent
        val concurrent = secondaryContentCache.get(page.id)
        if (concurrent != null && concurrent !== cached) return concurrent
        if (decoded == null) {
            failedReads.add(page.id)
            if (pages.getOrNull(pageIndex)?.id == page.id) pageRead = PageRead.FAILED
            return null
        }
        failedReads.remove(page.id)
        secondaryContentCache.put(page.id, decoded)
        secondaryLastJson.put(page.id, page.contentJson)
        if (decoded.images.isNotEmpty()) {
            StrokeCanvasRenderer.preloadImages(repo.imageDir, decoded.images)
        }
        if (rasterKey != null && !decoded.isEmpty && container.pageRasterCache.getMemoryCached(rasterKey) == null) {
            val merged = SyncedBlockMerger.mergeIntoPage(decoded, syncedBlocks)
            scope.launch(secondaryDecodeDispatcher) {
                container.pageRasterCache.loadFromDisk(rasterKey)
                    ?: container.pageRasterCache.renderAndCache(rasterKey, merged, repo.imageDir, persistToDisk = true)
                notifySecondaryCacheUpdated()
            }
        }
        return decoded
    }

    fun scheduleSecondaryPageDecode(page: PageEntity) {
        if (page.id in failedReads) return
        val cached = secondaryContentCache.get(page.id)
        if (cached != null && secondaryLastJson.get(page.id) == page.contentJson) {
            if (cached.strokes.isNotEmpty() && !secondaryDecodeTracker.isWarming(page.id)) {
                val isDark = page.pdfPageIndex == null && PaperColorPalette.isDarkPaper(page.paperColorHex)
                if (cached.strokes.any { InkStrokeBridge.getCachedNativeStroke(it, isDark) == null }) {
                    scheduleSecondaryNativeWarm(page, cached)
                }
            }
            return
        }
        if (page.contentJson.isEmpty() || page.contentJson == "{}") {
            secondaryContentCache.put(page.id, PageContent())
            secondaryLastJson.put(page.id, page.contentJson)
            return
        }
        if (secondaryDecodeTracker.isDecoding(page.id)) return
        val job = scope.launch {
            val decoded = loadPage(page) ?: return@launch
            notifySecondaryCacheUpdated()
            if (pages.getOrNull(pageIndex)?.id == page.id && pageRead == PageRead.LOADING) {
                currentContent = SyncedBlockMerger.mergeIntoPage(decoded, syncedBlocks)
                contentVersion++
                pageRead = PageRead.READY
            }
        }
        secondaryDecodeTracker.registerDecode(page.id, job)
    }

    fun prefetchSecondaryNeighbors(loadedPages: List<PageEntity>, centerIndex: Int, direction: ScrollDirection) {
        if (loadedPages.isEmpty()) return
        val rasterWindow = PagePrefetchPlanner.planDecodeWindow(
            totalPages = loadedPages.size,
            activeIndex = centerIndex,
            direction = direction,
            aheadRadius = 6,
            behindRadius = 3
        )
        for (idx in rasterWindow) {
            val p = loadedPages.getOrNull(idx) ?: continue
            if (p.pdfPageIndex != null || p.id == pendingSavePageId) continue
            if (p.contentJson.isEmpty() || p.contentJson == "{}") continue
            val key = secondaryRasterKeyFor(p)
            if (container.pageRasterCache.getMemoryCached(key) == null) {
                scheduleSecondaryRasterDiskLoad(p, key)
            }
        }
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = loadedPages.size,
            activeIndex = centerIndex,
            direction = direction,
            aheadRadius = 4,
            behindRadius = 2
        )
        val keepIds = HashSet<String>(window.size)
        for (idx in window) {
            loadedPages.getOrNull(idx)?.let { keepIds.add(it.id) }
        }
        secondaryDecodeTracker.cancelOutsideWindow(keepIds)
        for (idx in window) {
            loadedPages.getOrNull(idx)?.let(::scheduleSecondaryPageDecode)
        }
    }

    // Collectors outlive primary tab changes. Always dispatch to the current editor.
    val reportPage by rememberUpdatedState(onCurrentPageChanged)
    val closePane by rememberUpdatedState(onClose)
    // Observe notebook metadata reactively
    LaunchedEffect(notebookId) {
        repo.observeNotebook(notebookId).collect { nb ->
            if (nb == null || nb.isDeleted) closePane() else notebook = nb
        }
    }

    // Live reactive observation of BOTH pages (same-file mirroring) AND synced_blocks (cross-file Notion blocks!)
    LaunchedEffect(notebookId) {
        combine(repo.observePages(notebookId), repo.observeSyncedBlocks()) { loadedPages, syncedMap ->
            loadedPages to syncedMap
        }.collect { (loadedPages, syncedMap) ->
            syncedBlocks = syncedMap
            val previousId = pages.getOrNull(pageIndex)?.id
            pages = loadedPages
            if (loadedPages.isEmpty()) return@collect
            val safeIdx = pageIndex.coerceIn(0, loadedPages.lastIndex)
            if (safeIdx != pageIndex) {
                pageIndex = safeIdx
                secondaryCanvasJumpToken++
                reportPage(safeIdx)
            }
            val page = loadedPages[safeIdx]
            val jsonChangedRemotely = page.id != previousId ||
                (page.contentJson != lastLocalJson && saveJob?.isActive != true && !hasUnsavedEdits)
            val base = if (jsonChangedRemotely) {
                pageRead = pageRead.beginRead(samePage = page.id == previousId)
                loadPage(page, refreshing = pageRead == PageRead.REFRESHING) ?: return@collect
            } else {
                currentContent
            }
            val stillOnSamePage = pages.getOrNull(pageIndex)?.id == page.id
            if (jsonChangedRemotely && (!stillOnSamePage || pendingSavePageId == page.id)) {
                return@collect
            }
            if (jsonChangedRemotely) {
                pageRead = PageRead.READY
                lastLocalJson = page.contentJson
            }
            val merged = SyncedBlockMerger.mergeIntoPage(base, syncedMap)
            if (merged != currentContent) {
                val prevImageIds = currentContent.images.mapTo(HashSet()) { it.id }
                val newlyDroppedImage = if (jsonChangedRemotely) {
                    merged.images.firstOrNull { it.id !in prevImageIds }
                } else null
                currentContent = merged
                contentVersion++
                if (newlyDroppedImage != null) {
                    selectedImageId = newlyDroppedImage.id
                    selectedBlockId = null
                    activeSelection = SelectionSet()
                }
            }
            prefetchSecondaryNeighbors(loadedPages, safeIdx, secondaryScrollDir)
        }
    }

    DisposableEffect(notebookId) {
        onDispose {
            secondaryDecodeTracker.cancelAll()
            flushPendingSaveDetached()
        }
    }

    fun switchPage(newIdx: Int, content: PageContent? = null, isProgrammaticJump: Boolean = true) {
        if (pages.isEmpty()) return
        val safe = newIdx.coerceIn(0, pages.lastIndex)
        secondaryScrollDir = if (isProgrammaticJump) {
            ScrollDirection.NONE
        } else {
            PagePrefetchPlanner.computeDirection(secondaryLastFocusedIdx, safe)
        }
        secondaryLastFocusedIdx = safe
        flushPendingSaveDetached()
        pageIndex = safe
        if (isProgrammaticJump) {
            secondaryCanvasJumpToken++
        }
        onCurrentPageChanged(safe)
        val page = pages[safe]
        val cached = content ?: secondaryContentCache.get(page.id)?.takeIf { secondaryLastJson.get(page.id) == page.contentJson }
        lastLocalJson = page.contentJson
        if (cached != null) {
            currentContent = SyncedBlockMerger.mergeIntoPage(cached, syncedBlocks)
            pageRead = PageRead.READY
            contentVersion++
        } else if (page.contentJson.isBlank() || page.contentJson == "{}") {
            val empty = PageContent()
            secondaryContentCache.put(page.id, empty)
            secondaryLastJson.put(page.id, page.contentJson)
            currentContent = SyncedBlockMerger.mergeIntoPage(empty, syncedBlocks)
            pageRead = PageRead.READY
            contentVersion++
        } else {
            pageRead = if (page.id in failedReads) PageRead.FAILED else PageRead.LOADING
            currentContent = PageContent()
            contentVersion++
        }
        prefetchSecondaryNeighbors(pages, safe, secondaryScrollDir)
        selectedBlockId = null
        selectedImageId = null
        activeSelection = SelectionSet()
        openPopoverTool = null
        undoManager.clear()
        canUndo = false
        canRedo = false
    }

    val pdfText = rememberPdfTextTools(container, notebookId, pages, notebook?.pdfFileName) { switchPage(it) }

    LaunchedEffect(notebookId, jumpToken, pages.isEmpty()) {
        if (targetPageIndex != null && pages.isNotEmpty()) switchPage(targetPageIndex)
    }

    fun applySecondaryMutation(updated: PageContent, prev: PageContent = currentContent) {
        if (pageRead != PageRead.READY) return
        undoManager.record(prev)
        canUndo = undoManager.canUndo
        canRedo = undoManager.canRedo
        currentContent = updated
        contentVersion++
        saveAndPropagate(updated)
    }

    // A pen can land on a neighboring sheet before its decode completes. Keep the page ID
    // even if the user scrolls again while the file is being read.
    fun commitSecondaryStrokes(target: PageEntity, strokes: List<InkStroke>) {
        scope.launch {
            val decoded = loadPage(target) ?: return@launch
            val focused = pages.getOrNull(pageIndex)?.id == target.id
            val base = if (focused && pageRead == PageRead.READY) currentContent
                else SyncedBlockMerger.mergeIntoPage(decoded, syncedBlocks)
            val existingIds = base.strokes.mapTo(HashSet(base.strokes.size)) { it.id }
            val fresh = strokes.filter { it.id !in existingIds }
            if (fresh.isEmpty()) return@launch
            val updated = base.copy(strokes = base.strokes + fresh)
            if (focused) {
                pageRead = PageRead.READY
                applySecondaryMutation(updated, base)
            } else {
                secondaryContentCache.put(target.id, updated)
                container.driveSyncManager.markEditedInEditor()
                repo.savePageContentDetached(
                    notebookId = notebookId,
                    pageId = target.id,
                    content = updated,
                    onStored = { stored -> secondaryLastJson.put(target.id, stored) }
                )
                notifySecondaryCacheUpdated()
            }
        }
    }

    fun applyPageAction(updated: PageContent, selected: SelectionSet) {
        if (pageRead != PageRead.READY || updated === currentContent) return
        selectedImageId = selected.imageIds.singleOrNull()?.takeIf { selected.totalCount == 1 }
        selectedBlockId = null
        activeSelection = if (selectedImageId == null) selected else SelectionSet()
        if (!activeSelection.isEmpty) toolConfig = toolConfig.copy(toolType = ToolType.LASSO)
        applySecondaryMutation(updated)
    }

    val alignmentPage = pages.getOrNull(pageIndex)
    var pagePress by remember(notebookId, alignmentPage?.id, pageRead) { mutableStateOf<PagePress?>(null) }
    val pageImages = rememberPageImageActions(repo, alignmentPage, pageRead == PageRead.READY) { image ->
        applyPageAction(currentContent.copy(images = currentContent.images + image), SelectionSet(imageIds = setOf(image.id)))
    }
    val alignment = remember(notebookId, alignmentPage?.id, pageRead, toolConfig.toolType) {
        AlignmentPicker()
    }
    fun openAlignment() {
        if (alignmentPage == null || pageRead != PageRead.READY) return
        openPopoverTool = null
        showPalette = false
        alignment.start(alignmentPage, currentContent, contentVersion, activeSelection.strokeIds)
        if (alignment.selecting) activeSelection = SelectionSet()
    }
    alignment.request?.let { request ->
        HandwritingAlignmentDialog(request, onDismiss = alignment::cancel, onReselect = {
            activeSelection = SelectionSet()
            alignment.reselect()
        }) { updated ->
            if (pageRead != PageRead.READY || !request.matches(pages.getOrNull(pageIndex), currentContent, contentVersion)) {
                false
            } else {
                applySecondaryMutation(updated)
                true
            }
        }
    }

    fun selectSecondaryTool(t: ToolType) {
        alignment.cancel()
        val cur = toolConfig
        if (cur.toolType == t && t != ToolType.HAND && t != ToolType.LASER && t != ToolType.IMAGE && t != ToolType.BLOCK && t != ToolType.CAPTURE && t != ToolType.TEXT) {
            openPopoverTool = if (openPopoverTool == t) null else t
            return
        }
        openPopoverTool = null
        toolConfig = when {
            t == ToolType.HIGHLIGHTER && cur.toolType != ToolType.HIGHLIGHTER ->
                cur.copy(toolType = t, colorArgb = 0xFFFDE047, strokeWidth = 24f, opacity = 0.42f)
            t.isInkPen && cur.toolType == ToolType.HIGHLIGHTER ->
                cur.copy(toolType = t, colorArgb = 0xFF1E293B, strokeWidth = 4.2f, opacity = 1f)
            else -> cur.copy(toolType = t)
        }
        if (t != ToolType.BLOCK) selectedBlockId = null
        if (t != ToolType.LASSO) activeSelection = SelectionSet()
    }

    PdfTextErrorDialog(pdfText)
    LaunchedEffect(pages.getOrNull(pageIndex)?.id) {
        pdfText.onActivePageChanged(pages.getOrNull(pageIndex)?.id)
    }

    var showAddPage by remember(notebookId) { mutableStateOf(false) }
    var showPageOverview by remember(notebookId) { mutableStateOf(false) }
    val secondaryPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                flushPendingSaveDetached()
                val inserted = container.pdfImportManager.insertPdfIntoNotebook(notebookId, uri, pageIndex)
                if (inserted.isNotEmpty()) {
                    container.driveSyncManager.markEditedInEditor()
                    val firstId = inserted.first().id
                    val updated = snapshotFlow { pages }.first { list -> list.any { it.id == firstId } }
                    switchPage(updated.indexOfFirst { it.id == firstId }, PageContent())
                }
            }
        }
    }
    if (showAddPage) {
        AddPageDialog(
            defaultTemplate = prefs.defaultTemplate,
            defaultPaperColorHex = prefs.defaultPaperColorHex,
            pageIndex = pageIndex,
            onDismiss = { showAddPage = false },
            onAdd = { template, color ->
                showAddPage = false
                showPageOverview = false
                scope.launch {
                    flushPendingSaveDetached()
                    val added = repo.addPage(notebookId, pageIndex, template, color)
                    container.driveSyncManager.markEditedInEditor()
                    val updated = snapshotFlow { pages }.first { list -> list.any { it.id == added.id } }
                    switchPage(updated.indexOfFirst { it.id == added.id })
                }
            }
        )
    }

    if (showPageOverview && !showAddPage) {
        PageOverviewDialog(
            container = container,
            notebookPdfFileName = notebook?.pdfFileName,
            pages = pages,
            currentPageIndex = pageIndex,
            onDismiss = { showPageOverview = false },
            onSelectPage = { idx -> switchPage(idx) },
            onAddPage = { showAddPage = true },
            onInsertPdf = {
                showPageOverview = false
                secondaryPdfPicker.launch(arrayOf("application/pdf"))
            },
            onDuplicatePage = { targetPageId ->
                scope.launch {
                    flushPendingSaveDetached()
                    val copy = repo.duplicatePage(notebookId, targetPageId)
                    if (copy != null) {
                        container.driveSyncManager.markEditedInEditor()
                        val decoded = withContext(Dispatchers.Default) {
                            PageContentSerializer.decodeOrNull(copy.contentJson)
                        } ?: return@launch
                        val updated = snapshotFlow { pages }.first { list -> list.any { it.id == copy.id } }
                        switchPage(updated.indexOfFirst { it.id == copy.id }, decoded)
                    }
                }
            },
            onDeletePage = { targetPageId ->
                scope.launch {
                    flushPendingSaveDetached()
                    val ok = repo.deletePage(notebookId, targetPageId)
                    if (ok) {
                        container.driveSyncManager.markEditedInEditor()
                        secondaryContentCache.remove(targetPageId)
                        secondaryLastJson.remove(targetPageId)
                    }
                }
            },
            onMovePage = { fromIndex, toIndex ->
                scope.launch {
                    flushPendingSaveDetached()
                    repo.reorderPage(notebookId, fromIndex, toIndex)
                    container.driveSyncManager.markEditedInEditor()
                    if (pageIndex == fromIndex) {
                        pageIndex = toIndex
                        secondaryCanvasJumpToken++
                        onCurrentPageChanged(toIndex)
                    }
                }
            },
            notebookTitle = notebook?.title
        )
    }

    if (isMinimized && !isSplitMode) {
        Surface(
            modifier = modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        offsetX += drag.x
                        offsetY += drag.y
                    }
                }
                .clickable { onToggleMinimize() },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            shadowElevation = 8.dp
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Default.Create, contentDescription = "Restore popup note", tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    notebook?.title?.take(14) ?: "Study Note",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1
                )
            }
        }
        return
    }

    val minWidthPx = with(density) { 260.dp.toPx() }
    val maxWidthPx = if (workspaceWidthPx > 0f) (workspaceWidthPx * 0.92f).coerceAtLeast(minWidthPx) else with(density) { 960.dp.toPx() }
    val minHeightPx = with(density) { 280.dp.toPx() }
    val maxHeightPx = if (workspaceHeightPx > 0f) (workspaceHeightPx * 0.92f).coerceAtLeast(minHeightPx) else with(density) { 900.dp.toPx() }

    val clampedWidthPx = popupWidthPx.coerceIn(minWidthPx, maxWidthPx)
    val clampedHeightPx = popupHeightPx.coerceIn(minHeightPx, maxHeightPx)
    val maxOffsetX = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedWidthPx).coerceAtLeast(0f) else Float.MAX_VALUE
    val maxOffsetY = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedHeightPx).coerceAtLeast(0f) else Float.MAX_VALUE
    val clampedOffsetX = if (workspaceWidthPx > 0f) offsetX.coerceIn(0f, maxOffsetX) else offsetX
    val clampedOffsetY = if (workspaceHeightPx > 0f) offsetY.coerceIn(0f, maxOffsetY) else offsetY

    val widthDp = with(density) { clampedWidthPx.toDp() }
    val heightDp = with(density) { clampedHeightPx.toDp() }

    val containerMod = if (isSplitMode) {
        modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> onBoundsInWindowChanged(coords.boundsInWindow()) }
            .border(
                width = if (isDropTargetHighlighted) 3.dp else 1.dp,
                color = if (isDropTargetHighlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            )
    } else {
        modifier
            .offset { IntOffset(clampedOffsetX.roundToInt(), clampedOffsetY.roundToInt()) }
            .width(widthDp)
            .height(heightDp)
            .onGloballyPositioned { coords -> onBoundsInWindowChanged(coords.boundsInWindow()) }
    }

    val outlineBorder = when {
        isSplitMode -> null
        isDropTargetHighlighted -> androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        else -> androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

    Surface(
        modifier = containerMod,
        shape = if (isSplitMode) RoundedCornerShape(0.dp) else MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = if (isSplitMode) 0.dp else 14.dp,
        border = outlineBorder
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header bar (draggable in popup mode)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(
                            if (!isSplitMode) {
                                Modifier.pointerInput(workspaceWidthPx, workspaceHeightPx) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        val curMaxX = if (workspaceWidthPx > 0f) (workspaceWidthPx - popupWidthPx.coerceIn(minWidthPx, maxWidthPx)).coerceAtLeast(0f) else Float.MAX_VALUE
                                        val curMaxY = if (workspaceHeightPx > 0f) (workspaceHeightPx - popupHeightPx.coerceIn(minHeightPx, maxHeightPx)).coerceAtLeast(0f) else Float.MAX_VALUE
                                        offsetX = if (workspaceWidthPx > 0f) (offsetX + drag.x).coerceIn(0f, curMaxX) else offsetX + drag.x
                                        offsetY = if (workspaceHeightPx > 0f) (offsetY + drag.y).coerceIn(0f, curMaxY) else offsetY + drag.y
                                    }
                                }
                            } else Modifier
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                Text(
                    notebook?.title ?: "Study Note",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    enabled = pageIndex > 0,
                    onClick = { switchPage(pageIndex - 1) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Prev", modifier = Modifier.size(15.dp))
                }
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable { showPageOverview = true }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            Icons.Default.GridView,
                            contentDescription = "Page overview",
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            "${if (pages.isEmpty()) 0 else pageIndex + 1}/${pages.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                IconButton(
                    enabled = pageIndex < pages.lastIndex,
                    onClick = { switchPage(pageIndex + 1) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next", modifier = Modifier.size(15.dp))
                }
                IconButton(
                    onClick = { showAddPage = true },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add page", modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = onToggleMode, modifier = Modifier.size(28.dp)) {
                    Icon(
                        if (isSplitMode) Icons.Default.OpenInFull else Icons.Default.VerticalSplit,
                        contentDescription = if (isSplitMode) "Float as Popup" else "Dock Split Screen",
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!isSplitMode) {
                    IconButton(onClick = onToggleMinimize, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Minimize, contentDescription = "Minimize", modifier = Modifier.size(16.dp))
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                }
            }

            // Secondary toolbar shared by split and pop-up notes.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                PageBookmarkButton(pages.getOrNull(pageIndex), repo, Modifier.size(30.dp))
                BookmarkListButton(pages, repo, Modifier.size(30.dp)) { switchPage(it) }
                if (prefs.toolbarConfig.showColorPalette) {
                    InkPaletteButton(toolConfig.colorArgb, openPalette)
                }
                if (prefs.toolbarConfig.showHandwritingAlignment) {
                    AlignInkButton(::openAlignment)
                }
                val displayedTool = alignment.tool(toolConfig).toolType
                SecondaryTools.toolbar.forEach { t ->
                    val selected = displayedTool == t
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable {
                                if (t == ToolType.IMAGE) pageImages.pick(null)
                                else selectSecondaryTool(t)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            toolIconFor(t),
                            contentDescription = t.displayName,
                            tint = if (t.isDrawingTool && selected) {
                                Color(toolConfig.colorArgb.toInt())
                            } else if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                PdfSearchButton(pdfText, compact = true)
                // Insert Notion Block / Template button
                IconButton(
                    onClick = { showInsertBlockDialog = true },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = "Insert Block or Template",
                        tint = if (toolConfig.toolType == ToolType.BLOCK) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Paste from app-wide clipboard
                if (clipboardItem != null) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .clickable {
                                val page = pages.getOrNull(pageIndex) ?: return@clickable
                                when (val clip = clipboardItem) {
                                    is AppClipboardItem.CapturedImage -> {
                                        scope.launch {
                                            val clonedName = repo.cloneImageFile(clip.fileName) ?: return@launch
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
                                            selectedImageId = img.id
                                            selectedBlockId = null
                                            activeSelection = SelectionSet()
                                            applySecondaryMutation(currentContent.copy(images = currentContent.images + img))
                                        }
                                    }
                                    is AppClipboardItem.Selection -> {
                                        val (updated, newSel) = LassoGeometry.pasteClipboard(currentContent, clip.content)
                                        activeSelection = newSel
                                        selectedImageId = null
                                        selectedBlockId = null
                                        toolConfig = toolConfig.copy(toolType = ToolType.LASSO)
                                        applySecondaryMutation(updated)
                                    }
                                    null -> Unit
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.ContentPaste,
                            contentDescription = "Paste copied item",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (prefs.toolbarConfig.showQuickColors) {
                    VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))
                    val swatches = InkColorPalette.quickSwatches(toolConfig.toolType, prefs.savedInkColors)
                    InkSwatches(swatches, toolConfig.colorArgb, 20.dp) { argb ->
                        toolConfig = toolConfig.copy(colorArgb = argb)
                    }
                }

                VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))

                QuickWidthButtons(toolConfig, compact = true) { width ->
                    toolConfig = toolConfig.withToolWidth(width)
                }

                // Saved Pen Presets
                if (presets.isNotEmpty()) {
                    VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))
                    presets.forEach { (preset, presetTool) ->
                        val isActive = preset.toolType == toolConfig.toolType.name &&
                            preset.colorArgb == toolConfig.colorArgb &&
                            abs(preset.strokeWidth - toolConfig.strokeWidth) < 0.4f
                        PresetBadge(
                            preset = preset,
                            isActive = isActive,
                            isDragging = false,
                            modifier = Modifier.clickable {
                                toolConfig = toolConfig.copy(
                                    toolType = presetTool,
                                    colorArgb = preset.colorArgb,
                                    strokeWidth = preset.strokeWidth,
                                    opacity = preset.opacity,
                                    pressureSensitivity = preset.pressureSensitivity,
                                    smoothing = preset.smoothing
                                )
                                openPopoverTool = null
                            }
                        )
                    }
                }

                VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))

                // Mirror selected block back to primary pane as a live synced block
                val selBlk = selectedBlockId?.let { id -> currentContent.blocks.firstOrNull { it.id == id } }
                if (selBlk != null) {
                    IconButton(
                        onClick = { onMirrorBlockToPrimary(selBlk) },
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            Icons.Default.SyncAlt,
                            contentDescription = "Mirror block to primary pane",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                IconButton(
                    enabled = canUndo && pageRead == PageRead.READY,
                    onClick = {
                        undoManager.undo(currentContent)?.let { prev ->
                            currentContent = prev
                            contentVersion++
                            selectedImageId = null
                            selectedBlockId = null
                            activeSelection = SelectionSet()
                            canUndo = undoManager.canUndo
                            canRedo = undoManager.canRedo
                            saveAndPropagate(prev)
                        }
                    },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", modifier = Modifier.size(16.dp))
                }
                IconButton(
                    enabled = canRedo && pageRead == PageRead.READY,
                    onClick = {
                        undoManager.redo(currentContent)?.let { next ->
                            currentContent = next
                            contentVersion++
                            selectedImageId = null
                            selectedBlockId = null
                            activeSelection = SelectionSet()
                            canUndo = undoManager.canUndo
                            canRedo = undoManager.canRedo
                            saveAndPropagate(next)
                        }
                    },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", modifier = Modifier.size(16.dp))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Secondary live handwriting canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(PaperColorPalette.NOTEBOOK_CANVAS_BG_ARGB))
            ) {
                val pageContentLookup = remember(notebookId, syncedBlocks) {
                    { page: PageEntity ->
                        val cached = secondaryContentCache.get(page.id)
                        if (page.id == pages.getOrNull(pageIndex)?.id) {
                            // The active sheet has its own reader. Don't start a second
                            // decode from the canvas's neighboring-page lookup.
                            currentContent
                        } else if (cached != null && secondaryLastJson.get(page.id) == page.contentJson) {
                            SyncedBlockMerger.mergeIntoPage(cached, syncedBlocks)
                        } else if (page.contentJson.isEmpty() || page.contentJson == "{}") {
                            val empty = PageContent()
                            secondaryContentCache.put(page.id, empty)
                            secondaryLastJson.put(page.id, page.contentJson)
                            empty
                        } else {
                            scheduleSecondaryPageDecode(page)
                            cached?.let { SyncedBlockMerger.mergeIntoPage(it, syncedBlocks) } ?: PageContent()
                        }
                    }
                }
                val secondaryRasterLookup = remember(notebookId, syncedBlocks) {
                    { page: PageEntity ->
                        if (page.pdfPageIndex != null || page.id == pendingSavePageId ||
                            (page.id == pages.getOrNull(pageIndex)?.id && hasUnsavedEdits) ||
                            page.contentJson.isEmpty() || page.contentJson == "{}"
                        ) {
                            null
                        } else {
                            val key = secondaryRasterKeyFor(page)
                            container.pageRasterCache.getMemoryCached(key) ?: run {
                                scheduleSecondaryRasterDiskLoad(page, key)
                                null
                            }
                        }
                    }
                }
                HandwritingCanvas(
                    modifier = Modifier.fillMaxSize(),
                    currentPageIndex = pageIndex,
                    pageJumpToken = secondaryCanvasJumpToken,
                    memoryTrimGeneration = memoryTrimGen,
                    onScrollPageHint = { hintIdx ->
                        if (pages.isNotEmpty()) {
                            val safe = hintIdx.coerceIn(pages.indices)
                            val dir = PagePrefetchPlanner.computeDirection(secondaryLastFocusedIdx, safe)
                            secondaryScrollDir = dir
                            secondaryLastFocusedIdx = safe
                            prefetchSecondaryNeighbors(pages, safe, dir)
                        }
                    },
                    registerCacheInvalidator = registerSecondaryInvalidator,
                    pageAt = rememberPageLookup(
                        container,
                        notebook?.pdfFileName,
                        pages,
                        pageIndex,
                        900,
                        0L,
                        prefetchRadius = 2,
                        rasterAt = secondaryRasterLookup,
                        content = pageContentLookup
                    ),
                    onFocusPage = { index, content ->
                        val page = pages.getOrNull(index)
                        val ready = page != null && secondaryLastJson.get(page.id) == page.contentJson &&
                            secondaryContentCache.get(page.id) != null
                        switchPage(index, content.takeIf { ready }, isProgrammaticJump = false)
                    },
                    imageDir = repo.imageDir,
                    content = currentContent,
                    contentVersion = contentVersion,
                    toolConfig = alignment.tool(effectiveToolConfig),
                    selection = activeSelection,
                    selectedBlockId = selectedBlockId,
                    selectedImageId = selectedImageId,
                    enableFrontBuffer = false,
                    pdfTextOverlay = pdfText.overlay,
                    onPdfSelectionHandleDrag = pdfText::onHandleDrag,
                    onPdfLongPressDrag = pdfText::onLongPressDrag,
                    onPdfSelectionDragStateChanged = pdfText::onDragStateChanged,
                    onPdfSelectionDismiss = pdfText::clearSelection,
                    onPdfSelectionAnchorChanged = { pdfText.selectionAnchorRect = it },
                    onContentMutated = { previous, updated ->
                        if (pageRead == PageRead.READY) {
                            applySecondaryMutation(updated, previous)
                        } else if ((pageRead == PageRead.LOADING || pageRead == PageRead.REFRESHING) &&
                            updated.strokes.size > previous.strokes.size
                        ) {
                            val target = pages.getOrNull(pageIndex) ?: return@HandwritingCanvas
                            commitSecondaryStrokes(target, updated.strokes.drop(previous.strokes.size))
                        }
                    },
                    onStrokesCommittedToPage = { targetIdx, targetPageId, strokes ->
                        val targetPage = if (targetPageId != null) {
                            pages.firstOrNull { it.id == targetPageId }
                        } else pages.getOrNull(targetIdx)
                        if (targetPage != null) commitSecondaryStrokes(targetPage, strokes)
                    },
                    onSelectionChanged = { activeSelection = it },
                    onAlignmentLasso = if (alignment.selecting) alignment::capture else null,
                    onPageHold = if (pageRead == PageRead.READY && !alignment.selecting) {
                        { press ->
                            if (press.selection(currentContent, activeSelection).isEmpty) pdfText.hold(press) { pagePress = press }
                            else {
                                pdfText.clearSelection()
                                pagePress = press
                            }
                        }
                    } else null,
                    onRequestTextInput = { px, py, existing ->
                        textEditRequest = Triple(px, py, existing)
                    },
                    onZoomChanged = {},
                    onBlockSelected = {
                        selectedBlockId = it
                        if (it != null) {
                            selectedImageId = null
                            activeSelection = SelectionSet()
                        }
                    },
                    onImageSelected = {
                        selectedImageId = it
                        if (it != null) {
                            selectedBlockId = null
                            activeSelection = SelectionSet()
                        }
                    },
                    onRequestEditBlock = { editingBlock = it },
                    onToggleBlockTab = { blkId, tabIdx ->
                        val prev = currentContent
                        var changed: CanvasBlock? = null
                        val updated = prev.copy(
                            blocks = prev.blocks.map { b ->
                                if (b.id == blkId && b.tabs.isNotEmpty()) {
                                    b.copy(activeTabIndex = tabIdx.coerceIn(0, b.tabs.lastIndex)).also { changed = it }
                                } else b
                            }
                        )
                        undoManager.record(prev)
                        currentContent = updated
                        contentVersion++
                        saveAndPropagate(updated)
                        changed?.let { propagateSyncedBlock(it) }
                    },
                    onToggleBlockExpand = { blkId ->
                        val prev = currentContent
                        var changed: CanvasBlock? = null
                        val updated = prev.copy(
                            blocks = prev.blocks.map { b ->
                                if (b.id == blkId) b.copy(isExpanded = !b.isExpanded).also { changed = it } else b
                            }
                        )
                        undoManager.record(prev)
                        currentContent = updated
                        contentVersion++
                        saveAndPropagate(updated)
                        changed?.let { propagateSyncedBlock(it) }
                    },
                    onReferenceLinkClicked = onReferenceLinkClicked,
                    onPullAddPage = { template, color ->
                        scope.launch {
                            val added = repo.addPage(notebookId, pageIndex, template, color)
                            val updated = snapshotFlow { pages }.first { list -> list.any { it.id == added.id } }
                            switchPage(updated.indexOfFirst { it.id == added.id })
                        }
                    },
                    onMoveSelectionToPage = { sourceIdx, targetIdx, selection, dx, dy ->
                        if (selection.isEmpty || sourceIdx == targetIdx) return@HandwritingCanvas
                        val sourcePage = pages.getOrNull(sourceIdx) ?: return@HandwritingCanvas
                        val targetPage = pages.getOrNull(targetIdx) ?: return@HandwritingCanvas
                        flushPendingSaveDetached()
                        scope.launch {
                            val sourceBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(sourcePage.id) ?: loadPage(sourcePage) ?: return@launch, syncedBlocks
                            )
                            val extracted = LassoGeometry.extractClipboard(sourceBefore, selection)
                            if (extracted.isEmpty) return@launch
                            val sourceAfter = LassoGeometry.deleteSelection(sourceBefore, selection)

                            val targetBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(targetPage.id) ?: loadPage(targetPage) ?: return@launch, syncedBlocks
                            )
                            val (targetAfter, newSel) = LassoGeometry.pasteClipboard(targetBefore, extracted, offsetX = dx, offsetY = dy)

                            secondaryContentCache.put(sourcePage.id, sourceAfter)
                            secondaryContentCache.put(targetPage.id, targetAfter)
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = sourcePage.id,
                                content = sourceAfter,
                                onStored = { stored -> secondaryLastJson.put(sourcePage.id, stored) }
                            )
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = targetPage.id,
                                content = targetAfter,
                                onStored = { stored ->
                                    secondaryLastJson.put(targetPage.id, stored)
                                    if (pageIndex == targetIdx) lastLocalJson = stored
                                }
                            )
                            container.driveSyncManager.markEditedInEditor()
                            notifySecondaryCacheUpdated()
                            pageIndex = targetIdx
                            secondaryCanvasJumpToken++
                            onCurrentPageChanged(targetIdx)
                            undoManager.clear()
                            undoManager.record(targetBefore)
                            canUndo = undoManager.canUndo
                            canRedo = undoManager.canRedo
                            pageRead = PageRead.READY
                            currentContent = targetAfter
                            contentVersion++
                            activeSelection = newSel
                            selectedBlockId = null
                            selectedImageId = null
                        }
                    },
                    onMoveBlockToPage = { sourceIdx, targetIdx, blockId, targetX, targetY ->
                        if (sourceIdx == targetIdx) return@HandwritingCanvas
                        val sourcePage = pages.getOrNull(sourceIdx) ?: return@HandwritingCanvas
                        val targetPage = pages.getOrNull(targetIdx) ?: return@HandwritingCanvas
                        flushPendingSaveDetached()
                        scope.launch {
                            val sourceBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(sourcePage.id) ?: loadPage(sourcePage) ?: return@launch, syncedBlocks
                            )
                            val block = sourceBefore.blocks.firstOrNull { it.id == blockId } ?: return@launch
                            val sourceAfter = sourceBefore.copy(blocks = sourceBefore.blocks.filterNot { it.id == blockId })

                            val targetBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(targetPage.id) ?: loadPage(targetPage) ?: return@launch, syncedBlocks
                            )
                            val movedBlock = block.copy(x = targetX, y = targetY)
                            val targetAfter = targetBefore.copy(
                                blocks = targetBefore.blocks.filterNot { it.id == blockId } + movedBlock
                            )

                            secondaryContentCache.put(sourcePage.id, sourceAfter)
                            secondaryContentCache.put(targetPage.id, targetAfter)
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = sourcePage.id,
                                content = sourceAfter,
                                onStored = { stored -> secondaryLastJson.put(sourcePage.id, stored) }
                            )
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = targetPage.id,
                                content = targetAfter,
                                onStored = { stored ->
                                    secondaryLastJson.put(targetPage.id, stored)
                                    if (pageIndex == targetIdx) lastLocalJson = stored
                                }
                            )
                            container.driveSyncManager.markEditedInEditor()
                            notifySecondaryCacheUpdated()
                            pageIndex = targetIdx
                            secondaryCanvasJumpToken++
                            onCurrentPageChanged(targetIdx)
                            undoManager.clear()
                            undoManager.record(targetBefore)
                            canUndo = undoManager.canUndo
                            canRedo = undoManager.canRedo
                            pageRead = PageRead.READY
                            currentContent = targetAfter
                            contentVersion++
                            activeSelection = SelectionSet()
                            selectedBlockId = movedBlock.id
                            selectedImageId = null
                        }
                    },
                    onMoveImageToPage = { sourceIdx, targetIdx, imageId, targetX, targetY ->
                        if (sourceIdx == targetIdx) return@HandwritingCanvas
                        val sourcePage = pages.getOrNull(sourceIdx) ?: return@HandwritingCanvas
                        val targetPage = pages.getOrNull(targetIdx) ?: return@HandwritingCanvas
                        flushPendingSaveDetached()
                        scope.launch {
                            val sourceBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(sourcePage.id) ?: loadPage(sourcePage) ?: return@launch, syncedBlocks
                            )
                            val image = sourceBefore.images.firstOrNull { it.id == imageId } ?: return@launch
                            val sourceAfter = sourceBefore.copy(images = sourceBefore.images.filterNot { it.id == imageId })

                            val targetBefore = SyncedBlockMerger.mergeIntoPage(
                                secondaryContentCache.get(targetPage.id) ?: loadPage(targetPage) ?: return@launch, syncedBlocks
                            )
                            val movedImage = image.copy(x = targetX, y = targetY)
                            val targetAfter = targetBefore.copy(
                                images = targetBefore.images.filterNot { it.id == imageId } + movedImage
                            )

                            secondaryContentCache.put(sourcePage.id, sourceAfter)
                            secondaryContentCache.put(targetPage.id, targetAfter)
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = sourcePage.id,
                                content = sourceAfter,
                                onStored = { stored -> secondaryLastJson.put(sourcePage.id, stored) }
                            )
                            repo.savePageContentDetached(
                                notebookId = notebookId,
                                pageId = targetPage.id,
                                content = targetAfter,
                                onStored = { stored ->
                                    secondaryLastJson.put(targetPage.id, stored)
                                    if (pageIndex == targetIdx) lastLocalJson = stored
                                }
                            )
                            container.driveSyncManager.markEditedInEditor()
                            notifySecondaryCacheUpdated()
                            pageIndex = targetIdx
                            secondaryCanvasJumpToken++
                            onCurrentPageChanged(targetIdx)
                            undoManager.clear()
                            undoManager.record(targetBefore)
                            canUndo = undoManager.canUndo
                            canRedo = undoManager.canRedo
                            pageRead = PageRead.READY
                            currentContent = targetAfter
                            contentVersion++
                            activeSelection = SelectionSet()
                            selectedBlockId = null
                            selectedImageId = movedImage.id
                        }
                    },
                    clearCaptureToken = effectiveClearCaptureToken,
                    onCapturedRegionChanged = { secondaryCapturedRegion = it },
                    onCaptureDragStart = onCaptureDragStart,
                    onCaptureDragMove = onCaptureDragMove,
                    onCaptureDragEnd = onCaptureDragEnd,
                    onCaptureDragCancel = onCaptureDragCancel
                )

                PageScrubberOverlay(
                    currentPageIndex = pageIndex,
                    pageCount = pages.size,
                    direction = direction,
                    onJumpToPage = { idx -> switchPage(idx) },
                    avoidPopupResizeCorners = !isSplitMode,
                    modifier = Modifier.zIndex(15f)
                )

                if (alignment.selecting && alignmentPage != null) {
                    AlignmentLassoHint(alignment, alignmentPage, currentContent, contentVersion,
                        Modifier.align(Alignment.BottomCenter))
                }
                if (alignmentPage != null) pagePress?.let { press ->
                    PageContextMenu(
                        container, press, alignmentPage, currentContent, activeSelection,
                        onDismiss = { pagePress = null },
                        onText = { x, y, box -> textEditRequest = Triple(x, y, box) },
                        images = pageImages,
                        onChange = ::applyPageAction
                    )
                }
                PdfSelectionContextMenu(
                    tools = pdfText,
                    currentPageId = alignmentPage?.id,
                    onHighlight = { selected, colorArgb ->
                        if (pages.getOrNull(pageIndex)?.id == selected.page.id && pageRead == PageRead.READY) {
                            applySecondaryMutation(selected.highlight(currentContent, colorArgb))
                        }
                    },
                    onUnderline = { selected, colorArgb ->
                        if (pages.getOrNull(pageIndex)?.id == selected.page.id && pageRead == PageRead.READY) {
                            applySecondaryMutation(selected.underline(currentContent, colorArgb))
                        }
                    },
                    modifier = Modifier.fillMaxSize().zIndex(25f)
                )
                PdfSearchBar(
                    tools = pdfText,
                    modifier = Modifier.align(Alignment.TopCenter).zIndex(30f)
                )
                PageReadOverlay(pageRead) {
                    pages.getOrNull(pageIndex)?.let {
                        failedReads.remove(it.id)
                        secondaryContentCache.remove(it.id)
                        switchPage(pageIndex)
                    }
                }
                if (showPalette) {
                    InkPalettePicker(
                        initialColor = toolConfig.colorArgb,
                        savedColors = prefs.savedInkColors,
                        onSetSaved = { color, saved ->
                            scope.launch { container.preferencesRepository.setInkColorSaved(color, saved) }
                        },
                        onApply = { toolConfig = toolConfig.copy(colorArgb = it) },
                        onDismiss = { showPalette = false }
                    )
                }

                // Active Tool Settings Popover inside secondary pane
                openPopoverTool?.let { popTool ->
                    ToolSettingsPopover(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp),
                        tool = popTool,
                        config = toolConfig,
                        onDismiss = { openPopoverTool = null },
                        onOpenPalette = openPalette,
                        onSetColor = { toolConfig = toolConfig.copy(colorArgb = it) },
                        onSetWidth = { toolConfig = toolConfig.withToolWidth(it) },
                        onSetOpacity = { toolConfig = toolConfig.copy(opacity = it) },
                        onSetPressure = { toolConfig = toolConfig.copy(pressureSensitivity = it) },
                        onSetSmoothing = { toolConfig = toolConfig.copy(smoothing = it) },
                        onSetAutoSnap = { toolConfig = toolConfig.copy(autoShapeSnapEnabled = it) },
                        onSetEraserMode = { toolConfig = toolConfig.copy(eraserMode = it) },
                        onSetHighlighterOnly = { toolConfig = toolConfig.copy(eraseHighlighterOnly = it) },
                        onClearPage = {
                            if (!currentContent.isEmpty) {
                                confirmClearPage = true
                            }
                            openPopoverTool = null
                        },
                        onSetShapeType = { toolConfig = toolConfig.copy(shapeType = it) },
                        onSetShapeFill = { toolConfig = toolConfig.copy(shapeFillEnabled = it) },
                        onSetShapeDashed = { toolConfig = toolConfig.copy(shapeDashed = it) }
                    )
                }

                // Selected Image action pill inside secondary pane
                val selImg = selectedImageId?.let { id -> currentContent.images.firstOrNull { it.id == id } }
                if (selImg != null && secondaryCapturedRegion == null && activeSelection.isEmpty) {
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            TextButton(
                                onClick = {
                                    container.clipboard.value = AppClipboardItem.CapturedImage(
                                        fileName = selImg.fileName,
                                        widthPt = selImg.width,
                                        heightPt = selImg.height
                                    )
                                }
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Copy", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    val page = pages.getOrNull(pageIndex) ?: return@TextButton
                                    scope.launch {
                                        val cloned = repo.cloneImageFile(selImg.fileName) ?: return@launch
                                        val copy = selImg.copy(
                                            id = UUID.randomUUID().toString(),
                                            fileName = cloned,
                                            x = (selImg.x + 28f).coerceIn(0f, (page.widthPt - selImg.width).coerceAtLeast(0f)),
                                            y = (selImg.y + 28f).coerceIn(0f, (page.heightPt - selImg.height).coerceAtLeast(0f))
                                        )
                                        selectedImageId = copy.id
                                        applySecondaryMutation(currentContent.copy(images = currentContent.images + copy))
                                    }
                                }
                            ) {
                                Text("Dup", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(
                                onClick = { confirmDeleteImage = selImg },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete image", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                            }
                            IconButton(
                                onClick = { selectedImageId = null },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Done", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                } else if (!activeSelection.isEmpty && secondaryCapturedRegion == null) {
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            if (activeSelection.strokeIds.isNotEmpty()) {
                                AlignInkButton(::openAlignment)
                            }
                            Text(
                                "${activeSelection.totalCount} sel",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(end = 4.dp)
                            )
                            InkColorPalette.quickColors.take(3).forEach { c ->
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(Color(c.toInt()))
                                        .clickable {
                                            applySecondaryMutation(
                                                LassoGeometry.transformSelection(currentContent, activeSelection, recolorArgb = c)
                                            )
                                        }
                                )
                            }
                            IconButton(
                                onClick = {
                                    container.clipboard.value = AppClipboardItem.Selection(
                                        LassoGeometry.extractClipboard(currentContent, activeSelection)
                                    )
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(15.dp))
                            }
                            IconButton(
                                onClick = { confirmDeleteSelection = true },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                // Compact action pill when a region is captured inside the secondary pane
                secondaryCapturedRegion?.let { cap ->
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    onCopyCapturedRegion(cap)
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy image", modifier = Modifier.size(16.dp))
                            }
                            TextButton(
                                onClick = {
                                    onSendCapturedToPrimary(cap)
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                }
                            ) {
                                Text("To Main", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    val targetPage = pages.getOrNull(pageIndex) ?: return@TextButton
                                    scope.launch {
                                        val fileName = repo.saveBitmapAsImage(cap.bitmap) ?: return@launch
                                        val bounds = LassoGeometry.fitCapturedImageBounds(
                                            srcWidthPt = cap.widthPt,
                                            srcHeightPt = cap.heightPt,
                                            pageWidthPt = targetPage.widthPt,
                                            pageHeightPt = targetPage.heightPt
                                        )
                                        val img = CanvasImage(
                                            id = UUID.randomUUID().toString(),
                                            fileName = fileName,
                                            x = bounds.left,
                                            y = bounds.top,
                                            width = bounds.width,
                                            height = bounds.height
                                        )
                                        val prev = currentContent
                                        val updated = prev.copy(images = prev.images + img)
                                        undoManager.record(prev)
                                        canUndo = undoManager.canUndo
                                        currentContent = updated
                                        contentVersion++
                                        saveAndPropagate(updated)
                                    }
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                }
                            ) {
                                Text("Here", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(
                                onClick = {
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Cancel capture", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }
        }

            // Floating popup resize handles (edges + bottom corners)
            if (!isSplitMode) {
                val handleColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                // Right edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 44.dp, bottom = 36.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                        .pointerInput(minWidthPx, maxWidthPx, workspaceWidthPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limit = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedOffsetX).coerceAtLeast(minWidthPx) else maxWidthPx
                                popupWidthPx = (popupWidthPx + drag.x).coerceIn(minWidthPx, minOf(maxWidthPx, limit))
                            }
                        }
                )
                // Left edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(top = 44.dp, bottom = 36.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                        .pointerInput(minWidthPx, maxWidthPx, workspaceWidthPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val proposedW = (popupWidthPx - drag.x).coerceIn(minWidthPx, maxWidthPx)
                                val deltaW = popupWidthPx - proposedW
                                val nextX = if (workspaceWidthPx > 0f) (offsetX + deltaW).coerceAtLeast(0f) else offsetX + deltaW
                                val appliedDelta = nextX - offsetX
                                offsetX = nextX
                                popupWidthPx = (popupWidthPx - appliedDelta).coerceIn(minWidthPx, maxWidthPx)
                            }
                        }
                )
                // Bottom edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 36.dp)
                        .height(12.dp)
                        .fillMaxWidth()
                        .pointerInput(minHeightPx, maxHeightPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limit = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limit))
                            }
                        }
                )
                // Bottom-left corner grip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .size(36.dp)
                        .pointerInput(minWidthPx, maxWidthPx, minHeightPx, maxHeightPx, workspaceWidthPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val proposedW = (popupWidthPx - drag.x).coerceIn(minWidthPx, maxWidthPx)
                                val deltaW = popupWidthPx - proposedW
                                val nextX = if (workspaceWidthPx > 0f) (offsetX + deltaW).coerceAtLeast(0f) else offsetX + deltaW
                                val appliedDelta = nextX - offsetX
                                offsetX = nextX
                                popupWidthPx = (popupWidthPx - appliedDelta).coerceIn(minWidthPx, maxWidthPx)
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limitH))
                            }
                        },
                    contentAlignment = Alignment.BottomStart
                ) {
                    Canvas(modifier = Modifier.size(18.dp).padding(start = 4.dp, bottom = 4.dp)) {
                        drawLine(handleColor, Offset(0f, size.height * 0.45f), Offset(size.width * 0.55f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                        drawLine(handleColor, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                    }
                }
                // Bottom-right corner grip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(36.dp)
                        .pointerInput(minWidthPx, maxWidthPx, minHeightPx, maxHeightPx, workspaceWidthPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limitW = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedOffsetX).coerceAtLeast(minWidthPx) else maxWidthPx
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupWidthPx = (popupWidthPx + drag.x).coerceIn(minWidthPx, minOf(maxWidthPx, limitW))
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limitH))
                            }
                        },
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Canvas(modifier = Modifier.size(18.dp).padding(end = 4.dp, bottom = 4.dp)) {
                        drawLine(handleColor, Offset(size.width, size.height * 0.45f), Offset(size.width * 0.45f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                        drawLine(handleColor, Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                    }
                }
            }
        }
    }

    if (showInsertBlockDialog) {
        InsertBlockAndTemplateDialog(
            onDismiss = { showInsertBlockDialog = false },
            onInsertBlock = { type, color, cols, prefix ->
                val yOffset = (90f + currentContent.blocks.size * 52f).coerceAtMost(1120f)
                val created = NotionTemplates.createSingleBlock(type, color, x = 80f, y = yOffset, columnCount = cols, prefix = prefix)
                selectedBlockId = created.id
                selectedImageId = null
                toolConfig = toolConfig.copy(toolType = ToolType.BLOCK)
                applySecondaryMutation(currentContent.copy(blocks = currentContent.blocks + created))
            },
            onApplyTemplateToCurrentPage = { tpl ->
                val page = pages.getOrNull(pageIndex) ?: return@InsertBlockAndTemplateDialog
                val tplContent = NotionTemplates.createTemplateContent(tpl)
                applySecondaryMutation(currentContent.copy(blocks = tplContent.blocks))
                scope.launch {
                    val paperTpl = runCatching { PaperTemplate.valueOf(page.template) }.getOrDefault(PaperTemplate.BLANK)
                    repo.updatePageStyle(notebookId, page.id, if (paperTpl == PaperTemplate.RULED) PaperTemplate.BLANK else paperTpl, tpl.paperColorHex)
                }
                selectedBlockId = null
                toolConfig = toolConfig.copy(toolType = ToolType.BLOCK)
            },
            onNewPageFromTemplate = { tpl ->
                scope.launch {
                    val created = repo.addPage(notebookId, pageIndex, PaperTemplate.BLANK, tpl.paperColorHex)
                    val content = NotionTemplates.createTemplateContent(tpl)
                    repo.savePageContent(notebookId, created.id, content)
                    val updatedList = snapshotFlow { pages }.first { list -> list.any { it.id == created.id } }
                    switchPage(updatedList.indexOfFirst { it.id == created.id }, content)
                    toolConfig = toolConfig.copy(toolType = ToolType.BLOCK)
                }
            }
        )
    }

    textEditRequest?.let { (tx, ty, existing) ->
        TextBoxEditorDialog(
            existing = existing,
            defaultColorArgb = toolConfig.colorArgb,
            onDismiss = { textEditRequest = null },
            onConfirm = { text, fontSize, colorArgb, bgArgb, bold, italic ->
                val trimmed = text.trim()
                val updatedList = if (existing != null) {
                    if (trimmed.isEmpty()) currentContent.textBoxes.filterNot { it.id == existing.id }
                    else currentContent.textBoxes.map { tb ->
                        if (tb.id == existing.id) {
                            tb.copy(
                                text = trimmed,
                                fontSizeSp = fontSize,
                                colorArgb = colorArgb,
                                backgroundColorArgb = bgArgb,
                                isBold = bold,
                                isItalic = italic
                            )
                        } else tb
                    }
                } else {
                    if (trimmed.isEmpty()) currentContent.textBoxes
                    else if (alignmentPage == null) currentContent.textBoxes
                    else currentContent.textBoxes + alignmentPage.newTextBox(tx, ty, trimmed).copy(
                        fontSizeSp = fontSize,
                        colorArgb = colorArgb,
                        backgroundColorArgb = bgArgb,
                        isBold = bold,
                        isItalic = italic
                    )
                }
                applySecondaryMutation(currentContent.copy(textBoxes = updatedList))
                textEditRequest = null
            }
        )
    }

    editingBlock?.let { blk ->
        BlockEditorDialog(
            block = blk,
            onDismiss = { editingBlock = null },
            onSave = { updatedBlk ->
                val prev = currentContent
                val updated = prev.copy(
                    blocks = prev.blocks.map { if (it.id == updatedBlk.id) updatedBlk else it }
                )
                undoManager.record(prev)
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
                propagateSyncedBlock(updatedBlk)
            },
            onDuplicate = { id ->
                val prev = currentContent
                val src = prev.blocks.firstOrNull { it.id == id } ?: return@BlockEditorDialog
                val copy = src.copy(id = java.util.UUID.randomUUID().toString(), x = src.x + 28f, y = src.y + 32f)
                val updated = prev.copy(blocks = prev.blocks + copy)
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
            },
            onDelete = { id ->
                val prev = currentContent
                val updated = prev.copy(blocks = prev.blocks.filterNot { it.id == id })
                if (selectedBlockId == id) selectedBlockId = null
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
            }
        )
    }

    if (confirmClearPage) {
        ConfirmDeleteDialog(
            title = "Clear Current Page?",
            message = "Clear all handwriting, shapes, text, images, and blocks on this page?",
            confirmLabel = "Clear Page",
            onConfirm = {
                if (!currentContent.isEmpty) {
                    applySecondaryMutation(PageContent())
                }
                confirmClearPage = false
            },
            onDismiss = { confirmClearPage = false }
        )
    }

    confirmDeleteImage?.let { targetImg ->
        ConfirmDeleteDialog(
            title = "Delete Image?",
            message = "Delete this image from the page?",
            onConfirm = {
                if (selectedImageId == targetImg.id) selectedImageId = null
                applySecondaryMutation(
                    currentContent.copy(images = currentContent.images.filterNot { it.id == targetImg.id })
                )
                confirmDeleteImage = null
            },
            onDismiss = { confirmDeleteImage = null }
        )
    }

    if (confirmDeleteSelection) {
        ConfirmDeleteDialog(
            title = "Delete Selection?",
            message = "Delete ${activeSelection.totalCount} selected item(s)?",
            onConfirm = {
                val updated = LassoGeometry.deleteSelection(currentContent, activeSelection)
                activeSelection = SelectionSet()
                applySecondaryMutation(updated)
                confirmDeleteSelection = false
            },
            onDismiss = { confirmDeleteSelection = false }
        )
    }
}

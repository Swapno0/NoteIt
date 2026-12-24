package com.noteit.app.ui.editor

import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.LassoGeometry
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal fun computeContentFingerprint(raw: String): String {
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

data class EditorUiState(
    val notebook: NotebookEntity? = null,
    val pages: List<PageEntity> = emptyList(),
    val currentPageIndex: Int = 0,
    val currentContent: PageContent = PageContent(),
    val pageRead: PageRead = PageRead.LOADING,
    val contentVersion: Long = 0L,
    val toolConfig: CanvasToolConfig = CanvasToolConfig(),
    val activeSelection: SelectionSet = SelectionSet(),
    val selectedBlockId: String? = null,
    val selectedImageId: String? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasClipboard: Boolean = false,
    val zoomPercent: Int = 100,
    val resetZoomTrigger: Int = 0,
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
    private val notebookId: String,
    initialState: EditorUiState? = null
) : ViewModel() {

    companion object {
        private const val MAX_CACHED_PAGES = 16
        private const val MAX_UNDO_PAGES = 8
        private const val UNDO_STACK_LIMIT = 40
        private const val MAX_SAVED_JSON_ENTRIES = 32
        private const val PREFETCH_RADIUS = 3
    }

    private val repo = container.noteRepository
    private val prefsRepo = container.preferencesRepository

    private val undoManagers = LruCache<String, UndoRedoManager>(MAX_UNDO_PAGES)
    private val dirtyPageIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val inFlightDetachedSaves = mutableMapOf<String, Int>()
    private val failedReads = mutableSetOf<String>()
    private val inFlightDecodes: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val pageContentCache = object : LruCache<String, PageContent>(MAX_CACHED_PAGES) {
        override fun entryRemoved(
            evicted: Boolean,
            key: String?,
            oldValue: PageContent?,
            newValue: PageContent?
        ) {
            if (evicted && key != null && oldValue != null && dirtyPageIds.remove(key)) {
                repo.savePageContentDetached(notebookId, key, oldValue)
            }
        }
    }

    private fun hasInFlightSave(pageId: String): Boolean =
        synchronized(inFlightDetachedSaves) { (inFlightDetachedSaves[pageId] ?: 0) > 0 }
    private var latestSyncedBlocks: Map<String, SyncedBlockPayload> = emptyMap()
    private val lastSavedFingerprintByPage = LruCache<String, String>(MAX_SAVED_JSON_ENTRIES)
    private var saveJob: Job? = null
    private var versionCounter = 1L

    private val _state = MutableStateFlow(
        initialState ?: EditorUiState(currentPageIndex = container.tabsManager.pageIndexFor(notebookId))
    )
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    private val _cachedPageVersion = MutableStateFlow(0L)
    val cachedPageVersion: StateFlow<Long> = _cachedPageVersion.asStateFlow()

    val penPresets: StateFlow<List<PenPresetEntity>> = repo.observePenPresets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allNotebooks: StateFlow<List<NotebookEntity>> = repo.observeNotebooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val imageDir: File get() = repo.imageDir

    init {
        container.tabsManager.openTab(notebookId)
        container.driveSyncManager.setEditorActive(true)
        viewModelScope.launch {
            repo.touchOpened(notebookId)
            val prefs = prefsRepo.current()
            _state.value = _state.value.copy(
                toolbarDock = prefs.toolbarDockPosition,
                toolbarConfig = prefs.toolbarConfig,
                toolConfig = _state.value.toolConfig.copy(
                    palmRejectionMode = prefs.palmRejectionMode,
                    pageScrollDirection = prefs.pageScrollDirection,
                    motionPredictionEnabled = prefs.motionPredictionEnabled,
                    autoShapeSnapEnabled = prefs.autoShapeSnapEnabled
                )
            )
            prefsRepo.preferencesFlow.collect { updated ->
                val cur = _state.value
                if (cur.toolbarDock != updated.toolbarDockPosition || cur.toolbarConfig != updated.toolbarConfig) {
                    _state.value = cur.copy(
                        toolbarDock = updated.toolbarDockPosition,
                        toolbarConfig = updated.toolbarConfig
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
                _state.value = _state.value.copy(notebook = nb)
            }
        }

        viewModelScope.launch {
            // Recover any page whose inline JSON grew past SQLite's ~2 MB CursorWindow limit
            if (initialState == null) repo.externalizeOversizedPageRows()
            combine(repo.observePages(notebookId), repo.observeSyncedBlocks()) { pages, syncedMap ->
                pages to syncedMap
            }.collect { (pages, syncedMap) ->
                latestSyncedBlocks = syncedMap
                val curBefore = _state.value
                // Discard stale cached ink when another pane edits a neighboring page.
                pages.forEachIndexed { index, page ->
                    val before = curBefore.pages.getOrNull(index)
                    if (before?.id == page.id && before.contentJson != page.contentJson &&
                        page.id !in dirtyPageIds && !hasInFlightSave(page.id) &&
                        computeContentFingerprint(page.contentJson) != lastSavedFingerprintByPage.get(page.id)
                    ) {
                        failedReads.remove(page.id)
                        pageContentCache.remove(page.id)
                    }
                }
                val safeIdxBefore = curBefore.currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                val page = pages.getOrNull(safeIdxBefore)
                val isNewPage = page?.id != curBefore.pages.getOrNull(curBefore.currentPageIndex)?.id
                val pageFingerprint = page?.let { computeContentFingerprint(it.contentJson) }

                val needsDecode = page != null &&
                    page.id !in dirtyPageIds && !hasInFlightSave(page.id) &&
                    (isNewPage || (saveJob?.isActive != true && pageFingerprint != lastSavedFingerprintByPage.get(page.id)))
                val decodedBase = if (page == null) {
                    PageContent()
                } else if (needsDecode) {
                    // Decode large JSON off the Main Thread so opening a rich notebook never freezes or ANRs
                    val decoded = withContext(Dispatchers.Default) {
                        PageContentSerializer.decodeOrNull(page.contentJson)
                    }
                    if (decoded == null) {
                        val latest = _state.value
                        if (latest.currentPageIndex == curBefore.currentPageIndex && latest.contentVersion == curBefore.contentVersion &&
                            page.id !in dirtyPageIds && !hasInFlightSave(page.id)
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
                    if (page.id !in dirtyPageIds && !hasInFlightSave(page.id)) {
                        if (pageFingerprint != null) {
                            lastSavedFingerprintByPage.put(page.id, pageFingerprint)
                        }
                        if (page.strokeCount != decoded.strokes.size) {
                            launch(Dispatchers.IO) {
                                repo.updatePageStrokeCount(page.id, decoded.strokes.size)
                            }
                        }
                        decoded
                    } else {
                        null
                    }
                } else {
                    curBefore.currentContent
                }

                val mergedDecoded = decodedBase?.let { SyncedBlockMerger.mergeIntoPage(it, syncedMap) }
                if (page != null && mergedDecoded != null && needsDecode &&
                    page.id !in dirtyPageIds && !hasInFlightSave(page.id)
                ) {
                    pageContentCache.put(page.id, mergedDecoded)
                    if (mergedDecoded.images.isNotEmpty()) {
                        StrokeCanvasRenderer.preloadImages(imageDir, mergedDecoded.images)
                    }
                    // Pre-warm native Jetpack Ink stroke meshes off the Main Thread before the first onDraw()
                    val isDark = page.pdfPageIndex == null &&
                        PaperColorPalette.isDarkPaper(page.paperColorHex)
                    if (mergedDecoded.strokes.isNotEmpty()) {
                        withContext(Dispatchers.Default) {
                            mergedDecoded.strokes.forEach { stroke ->
                                InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                            }
                        }
                    }
                }

                // Re-read state after off-thread suspensions so concurrent focusPage / stroke commits are never clobbered.
                val cur = _state.value
                val safeIdx = cur.currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                val activePage = pages.getOrNull(safeIdx)
                val canApplyToActive = activePage != null &&
                    activePage.id == page?.id &&
                    mergedDecoded != null &&
                    activePage.id !in dirtyPageIds &&
                    !hasInFlightSave(activePage.id) &&
                    cur.contentVersion == curBefore.contentVersion
                val contentChanged = canApplyToActive && (isNewPage || mergedDecoded != cur.currentContent)
                val nextVersion = if (contentChanged) ++versionCounter else cur.contentVersion

                _state.value = cur.copy(
                    pages = pages,
                    currentPageIndex = safeIdx,
                    pageRead = if (canApplyToActive && needsDecode) PageRead.READY else cur.pageRead,
                    currentContent = if (contentChanged) mergedDecoded!! else cur.currentContent,
                    contentVersion = nextVersion,
                    canUndo = activePage?.let { undoManager(it.id).canUndo } ?: false,
                    canRedo = activePage?.let { undoManager(it.id).canRedo } ?: false
                )

                // Pre-decode neighboring pages off-thread so scrolling never decodes in onDraw()
                prefetchNeighbors(pages, safeIdx)
            }
        }
    }

    private fun undoManager(pageId: String): UndoRedoManager {
        return undoManagers.get(pageId) ?: UndoRedoManager(UNDO_STACK_LIMIT).also {
            undoManagers.put(pageId, it)
        }
    }

    private fun currentPage(): PageEntity? = _state.value.pages.getOrNull(_state.value.currentPageIndex)

    /**
     * Non-blocking page content accessor safe to call from `onDraw()`:
     * returns cached content immediately, or schedules background decode and returns empty placeholder.
     */
    fun pageContentOrSchedule(page: PageEntity): PageContent {
        val cached = pageContentCache.get(page.id)
        if (cached != null) {
            return SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
        }
        if (page.contentJson.isEmpty() || page.contentJson == "{}") {
            val empty = PageContent()
            pageContentCache.put(page.id, empty)
            return empty
        }
        schedulePageDecode(page)
        return PageContent()
    }

    private fun schedulePageDecode(page: PageEntity) {
        if (page.id in failedReads) return
        if (pageContentCache.get(page.id) != null) return
        if (page.contentJson.isEmpty() || page.contentJson == "{}") {
            pageContentCache.put(page.id, PageContent())
            return
        }
        if (!inFlightDecodes.add(page.id)) return
        val isDark = page.pdfPageIndex == null &&
            PaperColorPalette.isDarkPaper(page.paperColorHex)
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val decoded = PageContentSerializer.decodeOrNull(page.contentJson)
                val fingerprint = computeContentFingerprint(page.contentJson)
                val accepted = withContext(Dispatchers.Main) {
                    val cur = _state.value
                    if (page.id in dirtyPageIds || hasInFlightSave(page.id) ||
                        cur.pages.getOrNull(page.pageIndex)?.contentJson != page.contentJson ||
                        cur.pages.getOrNull(page.pageIndex)?.id != page.id
                    ) return@withContext false
                    if (decoded == null) {
                        failedReads.add(page.id)
                        if (currentPage()?.id == page.id && cur.pageRead != PageRead.READY) {
                            _state.value = cur.copy(pageRead = PageRead.FAILED)
                        }
                        return@withContext false
                    }
                    failedReads.remove(page.id)
                    pageContentCache.put(page.id, decoded)
                    lastSavedFingerprintByPage.put(page.id, fingerprint)
                    true
                }
                if (!accepted || decoded == null) return@launch
                if (decoded.images.isNotEmpty()) {
                    StrokeCanvasRenderer.preloadImages(imageDir, decoded.images)
                }
                if (page.strokeCount != decoded.strokes.size) {
                    runCatching { repo.updatePageStrokeCount(page.id, decoded.strokes.size) }
                }
                if (decoded.strokes.isNotEmpty()) {
                    decoded.strokes.forEach { stroke ->
                        InkStrokeBridge.getOrCreateNativeStroke(stroke, isDark)
                    }
                }
                withContext(Dispatchers.Main) {
                    _cachedPageVersion.value = _cachedPageVersion.value + 1L
                    val cur = _state.value
                    val activePage = cur.pages.getOrNull(cur.currentPageIndex)
                    if (activePage?.id == page.id && pageContentCache.get(page.id) === decoded &&
                        page.id !in dirtyPageIds && !hasInFlightSave(page.id)) {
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
            } finally {
                inFlightDecodes.remove(page.id)
            }
        }
    }

    private fun prefetchNeighbors(pages: List<PageEntity>, centerIndex: Int) {
        for (dist in 1..PREFETCH_RADIUS) {
            pages.getOrNull(centerIndex - dist)?.let(::schedulePageDecode)
            pages.getOrNull(centerIndex + dist)?.let(::schedulePageDecode)
        }
    }

    fun retryPageRead() {
        val page = currentPage() ?: return
        failedReads.remove(page.id)
        pageContentCache.remove(page.id)
        _state.value = _state.value.copy(pageRead = PageRead.LOADING)
        schedulePageDecode(page)
    }

    private suspend fun loadForEdit(page: PageEntity): PageContent? {
        val cached = pageContentCache.get(page.id)
        if (cached != null) return SyncedBlockMerger.mergeIntoPage(cached, latestSyncedBlocks)
        val decoded = withContext(Dispatchers.Default) { PageContentSerializer.decodeOrNull(page.contentJson) }
        if (decoded == null) {
            _state.value = _state.value.copy(statusMessage = "Could not read page ${page.pageIndex + 1}. Edit cancelled.")
            return null
        }
        val row = _state.value.pages.getOrNull(page.pageIndex)
        if (row?.id != page.id) return null
        val latest = pageContentCache.get(page.id) ?: run {
            if (row.contentJson != page.contentJson) return null
            pageContentCache.put(page.id, decoded)
            decoded
        }
        return SyncedBlockMerger.mergeIntoPage(latest, latestSyncedBlocks)
    }

    fun goToPage(index: Int) {
        val pages = _state.value.pages
        if (pages.isEmpty()) return
        val target = index.coerceIn(pages.indices)
        focusPage(target, pageContentOrSchedule(pages[target]))
        resetZoom()
    }

    // Scrolling changes the editing target without moving the viewport.
    fun focusPage(index: Int, content: PageContent) {
        val pages = _state.value.pages
        val page = pages.getOrNull(index) ?: return
        flushSaveImmediately()
        val um = undoManager(page.id)
        val effectiveContent = pageContentCache.get(page.id)?.let {
            SyncedBlockMerger.mergeIntoPage(it, latestSyncedBlocks)
        } ?: if (content.isEmpty && page.id !in dirtyPageIds &&
            page.contentJson.isNotEmpty() && page.contentJson != "{}"
        ) {
            schedulePageDecode(page)
            content
        } else {
            content
        }
        _state.value = _state.value.copy(
            currentPageIndex = index,
            currentContent = effectiveContent,
            pageRead = when {
                pageContentCache.get(page.id) != null || page.contentJson.isBlank() || page.contentJson == "{}" -> PageRead.READY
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
        container.tabsManager.updatePageIndex(notebookId, index)
        prefetchNeighbors(pages, index)
    }

    private suspend fun openInsertedPage(page: PageEntity, content: PageContent) {
        // Room may publish the new list before or after the insert call returns.
        val updated = state.first { value -> value.pages.any { it.id == page.id } }
        pageContentCache.put(page.id, content)
        focusPage(updated.pages.indexOfFirst { it.id == page.id }, content)
        resetZoom()
    }

    fun setPageScrollDirection(direction: PageScrollDirection) {
        _state.value = _state.value.copy(
            toolConfig = _state.value.toolConfig.copy(pageScrollDirection = direction)
        )
        viewModelScope.launch { prefsRepo.setPageScrollDirection(direction) }
    }

    fun onEditorForegrounded() {
        container.driveSyncManager.setEditorActive(true)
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
            val inserted = container.pdfImportManager.insertPdfIntoNotebook(notebookId, uri, curIdx)
            if (inserted.isEmpty()) {
                _state.value = _state.value.copy(statusMessage = "Could not import PDF")
                return@launch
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
                pageContentCache.remove(pageId)
                undoManagers.remove(pageId)
            }
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            repo.reorderPage(notebookId, fromIndex, toIndex)
            container.driveSyncManager.markEditedInEditor()
            if (_state.value.currentPageIndex == fromIndex) {
                _state.value = _state.value.copy(currentPageIndex = toIndex)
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
        onContentMutated(current.currentContent, updated)
        return true
    }

    fun onContentMutated(previous: PageContent, updated: PageContent) {
        val page = currentPage() ?: return
        if (_state.value.pageRead != PageRead.READY) {
            // A pen can land on a neighboring sheet before its decode completes.
            if (_state.value.pageRead == PageRead.LOADING && updated.strokes.size > previous.strokes.size) {
                onStrokesCommittedToPage(page.pageIndex, page.id, updated.strokes.drop(previous.strokes.size))
            }
            return
        }
        val um = undoManager(page.id)
        um.record(previous)
        pageContentCache.put(page.id, updated)
        _state.value = _state.value.copy(
            currentContent = updated,
            contentVersion = ++versionCounter,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave(page.id, updated)
    }

    fun onStrokesCommittedToPage(pageIndex: Int, pageId: String?, strokes: List<InkStroke>) {
        if (strokes.isEmpty()) return
        val cur = _state.value
        val targetPage = if (pageId != null) cur.pages.firstOrNull { it.id == pageId } else cur.pages.getOrNull(pageIndex)
        if (targetPage == null) return
        val isCurrent = targetPage.id == cur.pages.getOrNull(cur.currentPageIndex)?.id
        val base = pageContentCache.get(targetPage.id)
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
        um.record(previous)
        pageContentCache.put(targetPage.id, updated)
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave(targetPage.id, updated)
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
        pageContentCache.put(page.id, restored)
        _state.value = _state.value.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave(page.id, restored)
    }

    fun redo() {
        if (_state.value.pageRead != PageRead.READY) return
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        val restored = um.redo(_state.value.currentContent) ?: return
        pageContentCache.put(page.id, restored)
        _state.value = _state.value.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave(page.id, restored)
    }

    fun clearCurrentPage() {
        val prev = _state.value.currentContent
        if (prev.isEmpty) return
        onContentMutated(prev, PageContent())
    }

    // Tool configuration helpers
    fun selectTool(tool: ToolType) {
        val current = _state.value.toolConfig
        val adjusted = when {
            tool == ToolType.HIGHLIGHTER && current.toolType != ToolType.HIGHLIGHTER ->
                current.copy(toolType = tool, colorArgb = 0xFFFDE047, strokeWidth = 28f, opacity = 0.42f)
            tool.isInkPen && current.toolType == ToolType.HIGHLIGHTER ->
                current.copy(toolType = tool, colorArgb = 0xFF1E293B, strokeWidth = 4.5f, opacity = 1f)
            else -> current.copy(toolType = tool)
        }
        val togglePopover = if (current.toolType == tool && tool != ToolType.HAND && tool != ToolType.LASER && tool != ToolType.IMAGE && tool != ToolType.BLOCK) {
            if (_state.value.openPopoverTool == tool) null else tool
        } else null
        val clearBlock = if (tool != ToolType.BLOCK) null else _state.value.selectedBlockId
        _state.value = _state.value.copy(
            toolConfig = adjusted,
            openPopoverTool = togglePopover,
            selectedBlockId = clearBlock
        )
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
    fun mirrorBlockToSecondary(blockId: String) {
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
            val ok = repo.appendBlockToPage(secId, targetSecPage, mirroredCopy)
            _state.value = _state.value.copy(
                statusMessage = if (ok) "Mirrored live synced block to the other pane!" else "Could not mirror block"
            )
        }
    }

    /**
     * Flexcil-style Study Link: drops a clickable jump-back reference callout into the secondary pane
     * pointing directly back to this notebook and page.
     */
    fun sendPageReferenceToSecondary() {
        val secId = _state.value.secondaryNotebookId ?: run {
            _state.value = _state.value.copy(statusMessage = "Open a second note first to send a link")
            return
        }
        val nb = _state.value.notebook ?: return
        val pageIdx = _state.value.currentPageIndex
        val refBlock = CanvasBlock(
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
        val targetSecPage = _state.value.secondaryCurrentPageIndex
        viewModelScope.launch {
            val ok = repo.appendBlockToPage(secId, targetSecPage, refBlock)
            _state.value = _state.value.copy(
                statusMessage = if (ok) "Sent reference link to p.${pageIdx + 1}" else "Could not send reference"
            )
        }
    }

    fun mirrorBlockFromSecondaryToPrimary(block: CanvasBlock) {
        val secId = _state.value.secondaryNotebookId ?: return
        val groupId = block.syncGroupId ?: UUID.randomUUID().toString()
        val prev = _state.value.currentContent
        val mirroredCopy = block.copy(
            id = UUID.randomUUID().toString(),
            x = 70f,
            y = (90f + prev.blocks.size * 52f).coerceAtMost(1120f),
            syncGroupId = groupId,
            sourceNotebookId = secId,
            sourceNotebookTitle = "Linked Note",
            sourcePageIndex = _state.value.secondaryCurrentPageIndex
        )
        viewModelScope.launch {
            repo.upsertSyncedBlock(groupId, SyncedBlockMerger.extractPayload(block))
            onContentMutated(prev, prev.copy(blocks = prev.blocks + mirroredCopy))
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
        _state.value = _state.value.copy(
            toolConfig = _state.value.toolConfig.copy(
                toolType = tool,
                colorArgb = preset.colorArgb,
                strokeWidth = preset.strokeWidth,
                opacity = preset.opacity,
                pressureSensitivity = preset.pressureSensitivity,
                smoothing = preset.smoothing
            ),
            openPopoverTool = null
        )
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
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(colorArgb = argb))
    }

    fun setToolWidth(width: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.withToolWidth(width))
    }

    fun setOpacity(opacity: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(opacity = opacity))
    }

    fun setPressureSensitivity(value: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(pressureSensitivity = value))
    }

    fun setSmoothing(value: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(smoothing = value))
    }

    fun setEraserMode(mode: EraserMode) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(eraserMode = mode))
    }

    fun setEraseHighlighterOnly(only: Boolean) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(eraseHighlighterOnly = only))
    }

    fun setShapeType(shapeType: ShapeType) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(shapeType = shapeType))
    }

    fun setShapeFill(enabled: Boolean) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(shapeFillEnabled = enabled))
    }

    fun setShapeDashed(dashed: Boolean) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(shapeDashed = dashed))
    }

    fun setAutoShapeSnap(enabled: Boolean) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(autoShapeSnapEnabled = enabled))
        viewModelScope.launch { prefsRepo.setAutoShapeSnap(enabled) }
    }

    fun setToolbarDock(dock: ToolbarDockPosition) {
        _state.value = _state.value.copy(toolbarDock = dock)
        viewModelScope.launch { prefsRepo.setToolbarDockPosition(dock) }
    }

    fun toggleFullscreen() {
        _state.value = _state.value.copy(isFullscreen = !_state.value.isFullscreen, openPopoverTool = null)
    }

    fun setZoomPercent(percent: Int) {
        _state.value = _state.value.copy(zoomPercent = percent)
    }

    fun resetZoom() {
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
            val ok = repo.appendImageToPage(secId, targetIdx, img)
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

            undoManager(sourcePage.id).record(sourceBefore)
            undoManager(targetPage.id).record(targetBefore)
            pageContentCache.put(sourcePage.id, sourceAfter)
            pageContentCache.put(targetPage.id, targetAfter)
            dirtyPageIds.remove(sourcePage.id)
            dirtyPageIds.remove(targetPage.id)

            repo.savePageContentDetached(
                notebookId,
                sourcePage.id,
                sourceAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(sourcePage.id, computeContentFingerprint(stored)) }
            )
            repo.savePageContentDetached(
                notebookId,
                targetPage.id,
                targetAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(targetPage.id, computeContentFingerprint(stored)) }
            )
            container.driveSyncManager.markEditedInEditor()

            val targetUm = undoManager(targetPage.id)
            container.tabsManager.updatePageIndex(notebookId, targetIndex)
            _state.value = _state.value.copy(
                currentPageIndex = targetIndex,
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

            undoManager(sourcePage.id).record(sourceBefore)
            undoManager(targetPage.id).record(targetBefore)
            pageContentCache.put(sourcePage.id, sourceAfter)
            pageContentCache.put(targetPage.id, targetAfter)
            dirtyPageIds.remove(sourcePage.id)
            dirtyPageIds.remove(targetPage.id)

            repo.savePageContentDetached(
                notebookId,
                sourcePage.id,
                sourceAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(sourcePage.id, computeContentFingerprint(stored)) }
            )
            repo.savePageContentDetached(
                notebookId,
                targetPage.id,
                targetAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(targetPage.id, computeContentFingerprint(stored)) }
            )
            container.driveSyncManager.markEditedInEditor()
            container.tabsManager.updatePageIndex(notebookId, targetIndex)

            val targetUm = undoManager(targetPage.id)
            _state.value = _state.value.copy(
                currentPageIndex = targetIndex,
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

            undoManager(sourcePage.id).record(sourceBefore)
            undoManager(targetPage.id).record(targetBefore)
            pageContentCache.put(sourcePage.id, sourceAfter)
            pageContentCache.put(targetPage.id, targetAfter)
            dirtyPageIds.remove(sourcePage.id)
            dirtyPageIds.remove(targetPage.id)

            repo.savePageContentDetached(
                notebookId,
                sourcePage.id,
                sourceAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(sourcePage.id, computeContentFingerprint(stored)) }
            )
            repo.savePageContentDetached(
                notebookId,
                targetPage.id,
                targetAfter,
                onStored = { stored -> lastSavedFingerprintByPage.put(targetPage.id, computeContentFingerprint(stored)) }
            )
            container.driveSyncManager.markEditedInEditor()
            container.tabsManager.updatePageIndex(notebookId, targetIndex)

            val targetUm = undoManager(targetPage.id)
            _state.value = _state.value.copy(
                currentPageIndex = targetIndex,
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
        onContentMutated(prev, updated)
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
            prev.textBoxes + CanvasTextBox(
                id = UUID.randomUUID().toString(),
                x = x.coerceIn(20f, 920f),
                y = y.coerceIn(20f, 1500f),
                width = 460f,
                text = trimmed,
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

    fun insertImage(uri: Uri) {
        viewModelScope.launch {
            val fileName = repo.importImageFromUri(uri)
            if (fileName == null) {
                _state.value = _state.value.copy(statusMessage = "Could not insert image")
                return@launch
            }
            val prev = _state.value.currentContent
            val img = CanvasImage(
                id = UUID.randomUUID().toString(),
                fileName = fileName,
                x = 240f,
                y = 260f,
                width = 520f,
                height = 380f
            )
            _state.value = _state.value.copy(
                selectedImageId = img.id,
                selectedBlockId = null,
                activeSelection = SelectionSet(),
                statusMessage = "Image inserted — drag to move or resize"
            )
            onContentMutated(prev, prev.copy(images = prev.images + img))
        }
    }

    // Flexcil-style Split / Popup Note controls
    fun openSecondaryNote(secondaryId: String, splitMode: Boolean = false, targetPageIndex: Int? = null) {
        _state.value = _state.value.copy(
            secondaryNotebookId = secondaryId,
            secondaryCurrentPageIndex = if (secondaryId == _state.value.secondaryNotebookId) _state.value.secondaryCurrentPageIndex else 0,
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

    fun syncNow() {
        viewModelScope.launch {
            flushSaveSuspending()
            val ok = container.driveSyncManager.syncNow(allowPdfWhileEditing = true, manual = true)
            val ui = container.driveSyncManager.uiState.value
            _state.value = _state.value.copy(
                statusMessage = ui.lastError ?: ui.progressMessage.ifBlank {
                    if (ok) "Synced with Google Drive" else "Sync failed"
                }
            )
        }
    }

    fun clearStatusMessage() {
        _state.value = _state.value.copy(statusMessage = null)
    }

    private fun scheduleDebouncedSave(pageId: String, content: PageContent) {
        dirtyPageIds.add(pageId)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400L)
            val pendingIds = synchronized(dirtyPageIds) { dirtyPageIds.toList() }
            for (id in pendingIds) {
                val latest = pageContentCache.get(id) ?: if (id == pageId) content else continue
                val encoded = withContext(Dispatchers.Default) {
                    PageContentSerializer.encode(latest)
                }
                val stored = repo.savePageContentEncoded(notebookId, id, encoded, latest.strokes.size)
                lastSavedFingerprintByPage.put(id, computeContentFingerprint(stored))
                if (pageContentCache.get(id) === latest) {
                    dirtyPageIds.remove(id)
                }
            }
        }
    }

    private suspend fun flushSaveSuspending() {
        saveJob?.cancel()
        val pendingIds = synchronized(dirtyPageIds) {
            val copy = dirtyPageIds.toList()
            dirtyPageIds.clear()
            copy
        }
        for (pageId in pendingIds) {
            val content = pageContentCache.get(pageId) ?: continue
            val encoded = withContext(Dispatchers.Default) {
                PageContentSerializer.encode(content)
            }
            val stored = repo.savePageContentEncoded(notebookId, pageId, encoded, content.strokes.size)
            lastSavedFingerprintByPage.put(pageId, computeContentFingerprint(stored))
        }
    }

    private fun flushAllDirtyPagesDetached(onLastComplete: (() -> Unit)? = null): Boolean {
        val pendingIds = synchronized(dirtyPageIds) {
            val copy = dirtyPageIds.toList()
            dirtyPageIds.clear()
            copy
        }
        val toSave = pendingIds.mapNotNull { id ->
            pageContentCache.get(id)?.let { id to it }
        }
        if (toSave.isEmpty()) return false
        val remaining = AtomicInteger(toSave.size)
        toSave.forEach { (id, content) ->
            synchronized(inFlightDetachedSaves) {
                inFlightDetachedSaves[id] = (inFlightDetachedSaves[id] ?: 0) + 1
            }
            repo.savePageContentDetached(
                notebookId = notebookId,
                pageId = id,
                content = content,
                onStored = { stored -> lastSavedFingerprintByPage.put(id, computeContentFingerprint(stored)) },
                onComplete = {
                    synchronized(inFlightDetachedSaves) {
                        val next = (inFlightDetachedSaves[id] ?: 1) - 1
                        if (next <= 0) {
                            inFlightDetachedSaves.remove(id)
                        } else {
                            inFlightDetachedSaves[id] = next
                        }
                    }
                    if (remaining.decrementAndGet() == 0) {
                        onLastComplete?.invoke()
                    }
                }
            )
        }
        return true
    }

    fun flushSaveImmediately(triggerSyncOnComplete: Boolean = false) {
        saveJob?.cancel()
        val dispatched = flushAllDirtyPagesDetached {
            if (triggerSyncOnComplete) {
                container.driveSyncManager.requestSyncOnAppBackground(fromSaveFlush = true)
            }
        }
        if (!dispatched && triggerSyncOnComplete) {
            container.driveSyncManager.requestSyncOnAppBackground(fromSaveFlush = false)
        }
    }

    private var switchingTabs = false

    fun prepareTabSwitch() {
        switchingTabs = true
        flushSaveImmediately()
    }

    override fun onCleared() {
        saveJob?.cancel()
        if (switchingTabs) {
            // Shared PDF cache stays bounded and the workspace is still actively editing.
            // In particular, don't schedule a Drive sync between tabs.
            super.onCleared()
            return
        }
        val pdfNames = buildSet {
            _state.value.notebook?.pdfFileName?.let { add(it) }
            _state.value.pages.forEach { p -> p.pdfFileName?.let { add(it) } }
        }
        pdfNames.forEach { container.pdfPageCache.evictNotebook(it) }
        val dispatched = flushAllDirtyPagesDetached {
            container.driveSyncManager.requestSyncAfterEditorExit()
        }
        if (!dispatched) {
            container.driveSyncManager.requestSyncAfterEditorExit()
        }
        super.onCleared()
    }
}

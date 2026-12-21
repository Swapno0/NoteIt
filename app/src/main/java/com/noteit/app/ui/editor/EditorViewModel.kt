package com.noteit.app.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.PagePreviewData
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.SyncedBlockMerger
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.EraserMode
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
import com.noteit.app.model.ToolbarDockPosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class EditorUiState(
    val notebook: NotebookEntity? = null,
    val pages: List<PageEntity> = emptyList(),
    val currentPageIndex: Int = 0,
    val currentContent: PageContent = PageContent(),
    val contentVersion: Long = 0L,
    val currentPdfBitmap: Bitmap? = null,
    val prevPagePreview: PagePreviewData? = null,
    val nextPagePreview: PagePreviewData? = null,
    val toolConfig: CanvasToolConfig = CanvasToolConfig(),
    val activeSelection: SelectionSet = SelectionSet(),
    val selectedBlockId: String? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasClipboard: Boolean = false,
    val zoomPercent: Int = 100,
    val resetZoomTrigger: Int = 0,
    val isFullscreen: Boolean = false,
    val toolbarDock: ToolbarDockPosition = ToolbarDockPosition.FLOATING,
    val openPopoverTool: ToolType? = null,
    val secondaryNotebookId: String? = null,
    val secondaryCurrentPageIndex: Int = 0,
    val secondaryTargetPageIndex: Int? = null,
    val secondaryJumpToken: Int = 0,
    val isSecondarySplitMode: Boolean = false,
    val isSecondaryMinimized: Boolean = false,
    val statusMessage: String? = null
)

class EditorViewModel(
    private val container: AppContainer,
    private val notebookId: String
) : ViewModel() {

    private val repo = container.noteRepository
    private val prefsRepo = container.preferencesRepository

    private val undoManagers = mutableMapOf<String, UndoRedoManager>()
    private val pageContentCache = mutableMapOf<String, PageContent>()
    private var latestSyncedBlocks: Map<String, SyncedBlockPayload> = emptyMap()
    private var lastSavedJsonByPage = mutableMapOf<String, String>()
    private val dirtyPageIds = mutableSetOf<String>()
    private var clipboard: PageContent? = null
    private var saveJob: Job? = null
    private var versionCounter = 1L

    private val _state = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    val penPresets: StateFlow<List<PenPresetEntity>> = repo.observePenPresets()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allNotebooks: StateFlow<List<NotebookEntity>> = repo.observeNotebooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val imageDir: File get() = repo.imageDir

    init {
        viewModelScope.launch {
            repo.touchOpened(notebookId)
            val prefs = prefsRepo.current()
            _state.value = _state.value.copy(
                toolbarDock = prefs.toolbarDockPosition,
                toolConfig = _state.value.toolConfig.copy(
                    palmRejectionMode = prefs.palmRejectionMode,
                    pageScrollDirection = prefs.pageScrollDirection,
                    motionPredictionEnabled = prefs.motionPredictionEnabled,
                    autoShapeSnapEnabled = prefs.autoShapeSnapEnabled,
                    twoFingerUndoEnabled = prefs.twoFingerUndoEnabled,
                    threeFingerRedoEnabled = prefs.threeFingerRedoEnabled
                )
            )
        }

        viewModelScope.launch {
            repo.observeNotebook(notebookId).collect { nb ->
                _state.value = _state.value.copy(notebook = nb)
            }
        }

        viewModelScope.launch {
            combine(repo.observePages(notebookId), repo.observeSyncedBlocks()) { pages, syncedMap ->
                pages to syncedMap
            }.collect { (pages, syncedMap) ->
                latestSyncedBlocks = syncedMap
                val cur = _state.value
                val safeIdx = cur.currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                val page = pages.getOrNull(safeIdx)
                val isNewPage = page?.id != cur.pages.getOrNull(cur.currentPageIndex)?.id

                val decodedFromDb = page?.let { PageContentSerializer.decode(it.contentJson) } ?: PageContent()
                val baseContent = if (page == null) {
                    PageContent()
                } else if (isNewPage || (saveJob?.isActive != true && page.contentJson != lastSavedJsonByPage[page.id])) {
                    // Live update from Room (e.g. another pane edited this same notebook!)
                    lastSavedJsonByPage[page.id] = page.contentJson
                    decodedFromDb
                } else {
                    cur.currentContent
                }

                val mergedContent = SyncedBlockMerger.mergeIntoPage(baseContent, syncedMap)
                val contentChanged = isNewPage || mergedContent != cur.currentContent
                if (page != null && contentChanged) {
                    pageContentCache[page.id] = mergedContent
                }

                val nextVersion = if (contentChanged) ++versionCounter else cur.contentVersion

                _state.value = cur.copy(
                    pages = pages,
                    currentPageIndex = safeIdx,
                    currentContent = if (contentChanged) mergedContent else cur.currentContent,
                    contentVersion = nextVersion,
                    prevPagePreview = pages.getOrNull(safeIdx - 1)?.let { buildPagePreview(it, syncedMap) },
                    nextPagePreview = pages.getOrNull(safeIdx + 1)?.let { buildPagePreview(it, syncedMap) },
                    canUndo = page?.let { undoManager(it.id).canUndo } ?: false,
                    canRedo = page?.let { undoManager(it.id).canRedo } ?: false
                )
                if (isNewPage && page != null) {
                    loadPdfBitmapForPage(page)
                    loadAdjacentPdfBitmaps(pages, safeIdx, syncedMap)
                }
            }
        }
    }

    private fun undoManager(pageId: String): UndoRedoManager {
        return undoManagers.getOrPut(pageId) { UndoRedoManager(60) }
    }

    private fun currentPage(): PageEntity? = _state.value.pages.getOrNull(_state.value.currentPageIndex)

    private fun loadPdfBitmapForPage(page: PageEntity) {
        val nb = _state.value.notebook
        val pdfFileName = nb?.pdfFileName
        val pdfIdx = page.pdfPageIndex
        if (pdfFileName == null || pdfIdx == null) {
            _state.value = _state.value.copy(currentPdfBitmap = null)
            return
        }
        viewModelScope.launch {
            val bmp = container.pdfPageCache.renderPage(repo.pdfFile(pdfFileName), pdfIdx, targetWidthPx = 2000)
            if (currentPage()?.id == page.id) {
                _state.value = _state.value.copy(currentPdfBitmap = bmp)
            }
        }
    }

    private fun buildPagePreview(
        page: PageEntity,
        syncedMap: Map<String, SyncedBlockPayload>,
        pdfBitmap: Bitmap? = null
    ): PagePreviewData {
        val raw = pageContentCache[page.id] ?: PageContentSerializer.decode(page.contentJson)
        val merged = SyncedBlockMerger.mergeIntoPage(raw, syncedMap)
        val tpl = runCatching { PaperTemplate.valueOf(page.template) }.getOrDefault(PaperTemplate.RULED)
        return PagePreviewData(
            pageId = page.id,
            widthPt = page.widthPt,
            heightPt = page.heightPt,
            template = tpl,
            paperColorHex = page.paperColorHex,
            content = merged,
            pdfBitmap = pdfBitmap
        )
    }

    private fun loadAdjacentPdfBitmaps(
        pages: List<PageEntity>,
        currentIndex: Int,
        syncedMap: Map<String, SyncedBlockPayload>
    ) {
        val pdfFileName = _state.value.notebook?.pdfFileName ?: return
        val file = repo.pdfFile(pdfFileName)
        val prevPage = pages.getOrNull(currentIndex - 1)
        val nextPage = pages.getOrNull(currentIndex + 1)
        if (prevPage?.pdfPageIndex != null) {
            viewModelScope.launch {
                val bmp = container.pdfPageCache.renderPage(file, prevPage.pdfPageIndex, targetWidthPx = 2000)
                if (_state.value.currentPageIndex == currentIndex && bmp != null) {
                    _state.value = _state.value.copy(
                        prevPagePreview = buildPagePreview(prevPage, syncedMap, pdfBitmap = bmp)
                    )
                }
            }
        }
        if (nextPage?.pdfPageIndex != null) {
            viewModelScope.launch {
                val bmp = container.pdfPageCache.renderPage(file, nextPage.pdfPageIndex, targetWidthPx = 2000)
                if (_state.value.currentPageIndex == currentIndex && bmp != null) {
                    _state.value = _state.value.copy(
                        nextPagePreview = buildPagePreview(nextPage, syncedMap, pdfBitmap = bmp)
                    )
                }
            }
        }
    }

    fun goToPage(index: Int) {
        val pages = _state.value.pages
        if (pages.isEmpty()) return
        flushSaveImmediately()
        val safeIdx = index.coerceIn(0, pages.lastIndex)
        val page = pages[safeIdx]
        val content = pageContentCache.getOrPut(page.id) { PageContentSerializer.decode(page.contentJson) }
        val um = undoManager(page.id)
        _state.value = _state.value.copy(
            currentPageIndex = safeIdx,
            currentContent = content,
            contentVersion = ++versionCounter,
            prevPagePreview = pages.getOrNull(safeIdx - 1)?.let { buildPagePreview(it, latestSyncedBlocks) },
            nextPagePreview = pages.getOrNull(safeIdx + 1)?.let { buildPagePreview(it, latestSyncedBlocks) },
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo,
            resetZoomTrigger = _state.value.resetZoomTrigger + 1
        )
        loadPdfBitmapForPage(page)
        loadAdjacentPdfBitmaps(pages, safeIdx, latestSyncedBlocks)
    }

    fun swipeNextPage() {
        val cur = _state.value
        if (cur.pages.isEmpty()) return
        if (cur.currentPageIndex < cur.pages.lastIndex) {
            goToPage(cur.currentPageIndex + 1)
        } else {
            addPage()
        }
    }

    fun swipePrevPage() {
        val cur = _state.value
        if (cur.currentPageIndex > 0) {
            goToPage(cur.currentPageIndex - 1)
        }
    }

    fun setPageScrollDirection(direction: PageScrollDirection) {
        _state.value = _state.value.copy(
            toolConfig = _state.value.toolConfig.copy(pageScrollDirection = direction)
        )
        viewModelScope.launch { prefsRepo.setPageScrollDirection(direction) }
    }

    fun addPage(template: PaperTemplate? = null, paperColorHex: String? = null) {
        viewModelScope.launch {
            flushSaveSuspending()
            val curIdx = _state.value.currentPageIndex
            val created = repo.addPage(notebookId, afterIndex = curIdx, template = template, paperColorHex = paperColorHex)
            pageContentCache[created.id] = PageContent()
            _state.value = _state.value.copy(
                currentPageIndex = created.pageIndex,
                currentContent = PageContent(),
                contentVersion = ++versionCounter,
                activeSelection = SelectionSet(),
                statusMessage = "Added page ${created.pageIndex + 1}"
            )
        }
    }

    fun duplicateCurrentPage(pageId: String) {
        viewModelScope.launch {
            flushSaveSuspending()
            val copy = repo.duplicatePage(notebookId, pageId)
            if (copy != null) {
                pageContentCache[copy.id] = PageContentSerializer.decode(copy.contentJson)
                _state.value = _state.value.copy(
                    currentPageIndex = copy.pageIndex,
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
                pageContentCache.remove(pageId)
                undoManagers.remove(pageId)
            }
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            repo.reorderPage(notebookId, fromIndex, toIndex)
            if (_state.value.currentPageIndex == fromIndex) {
                _state.value = _state.value.copy(currentPageIndex = toIndex)
            }
        }
    }

    fun updateCurrentPageStyle(template: PaperTemplate, paperColorHex: String) {
        val page = currentPage() ?: return
        viewModelScope.launch {
            repo.updatePageStyle(notebookId, page.id, template, paperColorHex)
        }
    }

    fun onContentMutated(previous: PageContent, updated: PageContent) {
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        um.record(previous)
        pageContentCache[page.id] = updated
        _state.value = _state.value.copy(
            currentContent = updated,
            contentVersion = ++versionCounter,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        scheduleDebouncedSave(page.id, updated)
    }

    fun undo() {
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        val restored = um.undo(_state.value.currentContent) ?: return
        pageContentCache[page.id] = restored
        _state.value = _state.value.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        scheduleDebouncedSave(page.id, restored)
    }

    fun redo() {
        val page = currentPage() ?: return
        val um = undoManager(page.id)
        val restored = um.redo(_state.value.currentContent) ?: return
        pageContentCache[page.id] = restored
        _state.value = _state.value.copy(
            currentContent = restored,
            contentVersion = ++versionCounter,
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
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
        _state.value = _state.value.copy(selectedBlockId = blockId)
    }

    fun insertBlock(type: BlockType, color: NotionColor, columnCount: Int = 2) {
        val prev = _state.value.currentContent
        val yOffset = (90f + prev.blocks.size * 52f).coerceAtMost(1120f)
        val created = NotionTemplates.createSingleBlock(type, color, x = 80f, y = yOffset, columnCount = columnCount)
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
            pageContentCache[created.id] = content
            _state.value = _state.value.copy(
                currentPageIndex = created.pageIndex,
                currentContent = content,
                contentVersion = ++versionCounter,
                activeSelection = SelectionSet(),
                selectedBlockId = null,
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
            _state.value = _state.value.copy(statusMessage = "Saved to pen favorites")
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch { repo.deletePenPreset(id) }
    }

    fun setInkColor(argb: Long) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(colorArgb = argb))
    }

    fun setStrokeWidth(width: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(strokeWidth = width))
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

    fun setEraserRadius(radius: Float) {
        _state.value = _state.value.copy(toolConfig = _state.value.toolConfig.copy(eraserRadius = radius))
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
        clipboard = LassoGeometry.extractClipboard(_state.value.currentContent, sel)
        _state.value = _state.value.copy(hasClipboard = true, statusMessage = "Copied ${sel.totalCount} item(s)")
    }

    fun pasteClipboard() {
        val clip = clipboard ?: return
        val prev = _state.value.currentContent
        val (updated, newSel) = LassoGeometry.pasteClipboard(prev, clip)
        _state.value = _state.value.copy(activeSelection = newSel)
        onContentMutated(prev, updated)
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
            onContentMutated(prev, prev.copy(images = prev.images + img))
            _state.value = _state.value.copy(statusMessage = "Image inserted")
        }
    }

    // Flexcil-style Split / Popup Note controls
    fun openSecondaryNote(secondaryId: String, splitMode: Boolean = false, targetPageIndex: Int? = null) {
        _state.value = _state.value.copy(
            secondaryNotebookId = secondaryId,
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

    fun createAndOpenPopupStudyNote() {
        viewModelScope.launch {
            val parentTitle = _state.value.notebook?.title ?: "Note"
            val created = repo.createNotebook(
                title = "$parentTitle — Study Note",
                folderId = _state.value.notebook?.folderId,
                coverColorHex = "#0EA5E9",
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
            val ok = container.driveSyncManager.syncNow()
            _state.value = _state.value.copy(
                statusMessage = if (ok) "Synced with Google Drive" else container.driveSyncManager.uiState.value.lastError ?: "Connect Google Drive in Settings"
            )
        }
    }

    fun clearStatusMessage() {
        _state.value = _state.value.copy(statusMessage = null)
    }

    private fun scheduleDebouncedSave(pageId: String, content: PageContent) {
        val encoded = PageContentSerializer.encode(content)
        lastSavedJsonByPage[pageId] = encoded
        dirtyPageIds.add(pageId)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(300L)
            repo.savePageContent(notebookId, pageId, content)
            dirtyPageIds.remove(pageId)
        }
    }

    private suspend fun flushSaveSuspending() {
        saveJob?.cancel()
        val page = currentPage() ?: return
        if (!dirtyPageIds.remove(page.id)) return
        val content = pageContentCache[page.id] ?: return
        lastSavedJsonByPage[page.id] = PageContentSerializer.encode(content)
        repo.savePageContent(notebookId, page.id, content)
    }

    fun flushSaveImmediately() {
        saveJob?.cancel()
        val page = currentPage() ?: return
        if (!dirtyPageIds.remove(page.id)) return
        val content = pageContentCache[page.id] ?: return
        lastSavedJsonByPage[page.id] = PageContentSerializer.encode(content)
        repo.savePageContentDetached(notebookId, page.id, content)
    }

    override fun onCleared() {
        flushSaveImmediately()
        super.onCleared()
    }
}

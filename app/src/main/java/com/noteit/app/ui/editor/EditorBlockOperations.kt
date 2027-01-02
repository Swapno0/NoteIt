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

internal fun EditorViewModel.insertBlockImpl(type: BlockType, color: NotionColor, columnCount: Int = 2, prefix: String? = null) {
    val prev = _state.value.currentContent
    val yOffset = (90f + prev.blocks.size * 52f).coerceAtMost(1120f)
    val created = NotionTemplates.createSingleBlock(type, color, x = 80f, y = yOffset, columnCount = columnCount, prefix = prefix)
    _state.value = _state.value.copy(
        selectedBlockId = created.id,
        toolConfig = _state.value.toolConfig.copy(toolType = ToolType.BLOCK)
    )
    onContentMutated(prev, prev.copy(blocks = prev.blocks + created))
}

internal fun EditorViewModel.propagateIfSynced(block: CanvasBlock) {
    val groupId = block.syncGroupId ?: return
    val payload = SyncedBlockMerger.extractPayload(block)
    viewModelScope.launch {
        repo.upsertSyncedBlock(groupId, payload)
    }
}

internal fun EditorViewModel.updateBlockImpl(updatedBlock: CanvasBlock) {
    val prev = _state.value.currentContent
    val nextBlocks = prev.blocks.map { if (it.id == updatedBlock.id) updatedBlock else it }
    onContentMutated(prev, prev.copy(blocks = nextBlocks))
    propagateIfSynced(updatedBlock)
}

internal fun EditorViewModel.recolorBlockImpl(blockId: String, color: NotionColor) {
    val prev = _state.value.currentContent
    var changedBlock: CanvasBlock? = null
    val nextBlocks = prev.blocks.map {
        if (it.id == blockId) it.copy(color = color).also { b -> changedBlock = b } else it
    }
    onContentMutated(prev, prev.copy(blocks = nextBlocks))
    changedBlock?.let { propagateIfSynced(it) }
}

internal fun EditorViewModel.duplicateBlockImpl(blockId: String) {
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

internal fun EditorViewModel.deleteBlockImpl(blockId: String) {
    val prev = _state.value.currentContent
    val nextBlocks = prev.blocks.filterNot { it.id == blockId }
    if (_state.value.selectedBlockId == blockId) {
        _state.value = _state.value.copy(selectedBlockId = null)
    }
    onContentMutated(prev, prev.copy(blocks = nextBlocks))
}

internal fun EditorViewModel.switchBlockTabImpl(blockId: String, tabIndex: Int) {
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

internal fun EditorViewModel.toggleBlockExpandedImpl(blockId: String) {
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
internal fun EditorViewModel.appendExternalBlockImpl(block: CanvasBlock, select: Boolean = false) {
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
            contentVersion = nextVersionCounter(),
            canUndo = um.canUndo,
            canRedo = um.canRedo
        )
        container.driveSyncManager.markEditedInEditor()
        scheduleDebouncedSave()
    }
}

internal fun EditorViewModel.attachSyncGroupToBlockOnCurrentPageImpl(blockId: String, syncGroupId: String): Boolean {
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

internal suspend fun EditorViewModel.mutateExternalPage(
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

internal fun EditorViewModel.mirrorBlockToSecondaryImpl(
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

internal fun EditorViewModel.createPageReferenceBlockImpl(): CanvasBlock? {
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

/**
 * Flexcil-style Study Link: drops a clickable jump-back reference callout into the secondary pane
 * pointing directly back to this notebook and page.
 */
internal fun EditorViewModel.sendPageReferenceToSecondaryImpl(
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

internal fun EditorViewModel.mirrorBlockFromSecondaryToPrimaryImpl(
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

internal fun EditorViewModel.applyNotionTemplateToCurrentPageImpl(template: NotionPageTemplate) {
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

internal fun EditorViewModel.addPageFromNotionTemplateImpl(template: NotionPageTemplate) {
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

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

internal fun EditorViewModel.copyCapturedRegionImpl(region: CapturedRegion) {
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

internal fun EditorViewModel.pasteClipboardImpl() {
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

internal fun EditorViewModel.insertCapturedImageImpl(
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

internal fun EditorViewModel.sendCapturedImageToSecondaryImpl(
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
internal fun EditorViewModel.moveSelectionToPageImpl(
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
            contentVersion = nextVersionCounter(),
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
internal fun EditorViewModel.moveBlockToPageImpl(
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
            contentVersion = nextVersionCounter(),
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
internal fun EditorViewModel.moveImageToPageImpl(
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
            contentVersion = nextVersionCounter(),
            activeSelection = SelectionSet(),
            selectedBlockId = null,
            selectedImageId = movedImage.id,
            canUndo = targetUm.canUndo,
            canRedo = targetUm.canRedo,
            statusMessage = "Moved image to page ${targetIndex + 1}"
        )
    }
}

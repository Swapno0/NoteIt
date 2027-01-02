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
    // Carry only workspace settings. Each tab owns its own primary page, ink, selection, and split partner.
    fun forPrimaryTab(
        pageIndex: Int,
        initialSecondaryNotebookId: String? = null,
        initialSecondaryPageIndex: Int = 0
    ) = EditorUiState(
        currentPageIndex = pageIndex,
        toolbarDock = toolbarDock,
        toolbarConfig = toolbarConfig,
        isFullscreen = isFullscreen,
        toolConfig = CanvasToolConfig(pageScrollDirection = toolConfig.pageScrollDirection),
        secondaryNotebookId = initialSecondaryNotebookId,
        secondaryCurrentPageIndex = initialSecondaryPageIndex,
        secondaryTargetPageIndex = null,
        secondaryJumpToken = 0,
        isSecondarySplitMode = initialSecondaryNotebookId != null,
        isSecondaryMinimized = false
    )
}

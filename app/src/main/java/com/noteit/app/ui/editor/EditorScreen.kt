package com.noteit.app.ui.editor

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import com.noteit.app.ui.calendar.CalendarEventEditorDialog
import com.noteit.app.ui.components.ConfirmDeleteDialog
import java.time.LocalDate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.noteit.app.ui.components.dismissKeyboardOnOutsideTouch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.HandwritingCanvas
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.PageTemplateRenderer
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private data class TextEditRequest(val x: Float, val y: Float, val existing: CanvasTextBox?)

private data class ActiveCaptureDrag(
    val region: CapturedRegion,
    val fromPrimary: Boolean,
    val startWindowX: Float,
    val startWindowY: Float,
    val currentWindowX: Float,
    val currentWindowY: Float
)

@Composable
fun EditorScreen(
    container: AppContainer,
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    onSwitchTab: (String, com.noteit.app.model.EditorTabKind) -> Unit = { _, _ -> },
    onCloseTab: (String) -> Unit = {}
) {
    val state by key(viewModel) { viewModel.state.collectAsState() }
    val primaryBudget by key(viewModel) { viewModel.prefetchBudget.collectAsState() }
    val pdfText = rememberPdfTextTools(container, viewModel, state.pages, state.notebook?.pdfFileName, viewModel::goToPage)
    PdfTextErrorDialog(pdfText)
    LaunchedEffect(state.pages.getOrNull(state.currentPageIndex)?.id) {
        pdfText.onActivePageChanged(state.pages.getOrNull(state.currentPageIndex)?.id)
    }
    // Unified secondary EditorViewModel hoisted above Split/Popup layout so toggling modes keeps all state alive.
    val secId = state.secondaryNotebookId
    val secondaryRole = if (state.isSecondarySplitMode) {
        EditorPaneRole.SPLIT_SECONDARY
    } else {
        EditorPaneRole.POPUP_SECONDARY
    }
    val secondaryStore = remember(secId) { if (secId != null) ViewModelStore() else null }
    val secondaryVm = remember(secId, secondaryStore) {
        if (secId != null && secondaryStore != null) {
            ViewModelProvider(secondaryStore, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return EditorViewModel(
                        container = container,
                        notebookId = secId,
                        initialState = EditorUiState(
                            currentPageIndex = state.secondaryTargetPageIndex
                                ?: container.notebookSessionStore.get(secId).lastPageIndex,
                            toolConfig = CanvasToolConfig(toolType = SecondaryTools.pen)
                        ),
                        initialPaneRole = secondaryRole
                    ) as T
                }
            })[EditorViewModel::class.java]
        } else null
    }
    DisposableEffect(secondaryStore) {
        onDispose { secondaryStore?.clear() }
    }
    LaunchedEffect(secondaryVm, secondaryRole) {
        secondaryVm?.setPaneRole(secondaryRole)
    }
    LaunchedEffect(secondaryVm, state.secondaryJumpToken) {
        val target = state.secondaryTargetPageIndex
        if (secondaryVm != null && target != null && state.secondaryJumpToken > 0) {
            secondaryVm.goToPageWhenReady(target)
        }
    }
    LaunchedEffect(secondaryVm, viewModel) {
        secondaryVm?.state
            ?.map { it.currentPageIndex }
            ?.distinctUntilChanged()
            ?.collect { viewModel.onSecondaryPageChanged(it) }
    }
    LaunchedEffect(secondaryVm, viewModel) {
        secondaryVm?.isNotebookUnavailable?.collect { unavailable ->
            if (unavailable) viewModel.closeSecondaryNote()
        }
    }
    var focusedPane by remember { mutableStateOf(EditorPaneRole.PRIMARY) }
    val secondaryVisible = secondaryVm != null && (state.isSecondarySplitMode || !state.isSecondaryMinimized)
    LaunchedEffect(viewModel, secondaryVm, focusedPane, secondaryVisible, secondaryRole) {
        viewModel.setPrefetchPriority(
            if (!secondaryVisible || focusedPane == EditorPaneRole.PRIMARY) {
                PanePrefetchPriority.ACTIVE
            } else {
                PanePrefetchPriority.RESTING
            }
        )
        secondaryVm?.setPrefetchPriority(
            if (secondaryVisible && focusedPane != EditorPaneRole.PRIMARY) {
                PanePrefetchPriority.ACTIVE
            } else {
                PanePrefetchPriority.RESTING
            }
        )
    }
    val tabsState by container.tabsManager.state.collectAsState()
    val memoryTrimGen by container.memoryTrimGeneration.collectAsState()
    val presets by key(viewModel) { viewModel.penPresets.collectAsState() }
    val preferences by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val allNotebooks by key(viewModel) { viewModel.allNotebooks.collectAsState() }
    val notebooksById = remember(allNotebooks) { allNotebooks.associateBy { it.id } }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    DisposableEffect(lifecycleOwner, viewModel, secondaryVm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onEditorForegrounded()
                Lifecycle.Event.ON_STOP -> {
                    viewModel.flushSaveImmediately(triggerSyncOnComplete = true)
                    secondaryVm?.flushSaveImmediately(triggerSyncOnComplete = true)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var showAddPage by remember(viewModel) { mutableStateOf(false) }
    var showPageOverview by remember(viewModel) { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var showPalette by remember(viewModel) { mutableStateOf(false) }
    val openPalette = {
        viewModel.dismissPopover()
        showPalette = true
    }
    var showCustomizeToolbar by remember { mutableStateOf(false) }
    var showSecondaryPicker by remember { mutableStateOf(false) }
    var renameTitle by remember(viewModel) { mutableStateOf<String?>(null) }
    var showSecondaryTitlePicker by remember { mutableStateOf(false) }
    var showOpenTabPicker by remember { mutableStateOf(false) }
    var showInsertBlockDialog by remember(viewModel) { mutableStateOf(false) }
    var showAddToCalendarDialog by remember { mutableStateOf(false) }
    var editingBlock by remember(viewModel) { mutableStateOf<CanvasBlock?>(null) }
    var textEditRequest by remember(viewModel) { mutableStateOf<TextEditRequest?>(null) }
    var confirmClearPage by remember(viewModel) { mutableStateOf(false) }
    var confirmDeleteBlockId by remember(viewModel) { mutableStateOf<String?>(null) }
    var confirmDeleteSelection by remember(viewModel) { mutableStateOf(false) }
    var confirmDeleteImage by remember(viewModel) { mutableStateOf(false) }
    var zoomResizeToken by remember(viewModel) { mutableIntStateOf(0) }
    var showZoomPill by remember(viewModel) { mutableStateOf(false) }
    LaunchedEffect(viewModel, zoomResizeToken) {
        if (zoomResizeToken == 0) {
            showZoomPill = false
            return@LaunchedEffect
        }
        showZoomPill = true
        delay(1800L)
        showZoomPill = false
    }
    val uiScope = rememberCoroutineScope()

    // Floating toolbar drag offset
    var floatingToolbarX by remember { mutableFloatStateOf(24f) }
    var floatingToolbarY by remember { mutableFloatStateOf(24f) }

    // Split resize & Region Capture cross-pane drag state
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    var splitRatio by remember { mutableFloatStateOf(0.54f) }
    var isDraggingSplitDivider by remember { mutableStateOf(false) }
    var primaryCapturedRegion by remember(viewModel) { mutableStateOf<CapturedRegion?>(null) }
    var primaryClearCaptureToken by remember(viewModel) { mutableIntStateOf(0) }
    var secondaryClearCaptureToken by remember { mutableIntStateOf(0) }
    var workspaceOriginInWindow by remember { mutableStateOf(Offset.Zero) }
    var primaryBoundsInWindow by remember { mutableStateOf(Rect.Zero) }
    var secondaryBoundsInWindow by remember { mutableStateOf(Rect.Zero) }
    var activeCaptureDrag by remember(viewModel) { mutableStateOf<ActiveCaptureDrag?>(null) }

    fun handleCaptureDrop(drag: ActiveCaptureDrag, endWindowX: Float, endWindowY: Float) {
        activeCaptureDrag = null
        val dragDistPx = hypot(endWindowX - drag.startWindowX, endWindowY - drag.startWindowY)
        val tapThresholdPx = with(density) { 24.dp.toPx() }
        if (dragDistPx < tapThresholdPx) {
            return
        }
        val dropOffset = Offset(endWindowX, endWindowY)
        val secondaryVisible = state.secondaryNotebookId != null && (state.isSecondarySplitMode || !state.isSecondaryMinimized)
        when {
            secondaryVisible && secondaryBoundsInWindow.contains(dropOffset) -> {
                val normX = ((endWindowX - secondaryBoundsInWindow.left) / secondaryBoundsInWindow.width.coerceAtLeast(1f)).coerceIn(0.05f, 0.95f)
                val normY = ((endWindowY - secondaryBoundsInWindow.top) / secondaryBoundsInWindow.height.coerceAtLeast(1f)).coerceIn(0.05f, 0.95f)
                val sec = secondaryVm
                if (sec != null) {
                    sec.insertCapturedImage(drag.region, normX, normY, statusLabel = "Dropped captured image onto second pane")
                } else {
                    viewModel.sendCapturedImageToSecondary(drag.region, normX, normY)
                }
            }
            primaryBoundsInWindow.contains(dropOffset) -> {
                val normX = ((endWindowX - primaryBoundsInWindow.left) / primaryBoundsInWindow.width.coerceAtLeast(1f)).coerceIn(0.05f, 0.95f)
                val normY = ((endWindowY - primaryBoundsInWindow.top) / primaryBoundsInWindow.height.coerceAtLeast(1f)).coerceIn(0.05f, 0.95f)
                viewModel.insertCapturedImageOnPrimary(
                    region = drag.region,
                    centerNormX = normX,
                    centerNormY = normY,
                    statusLabel = if (!drag.fromPrimary) "Dropped captured image onto main note" else "Placed captured image on page"
                )
            }
            else -> return
        }
        if (drag.fromPrimary) {
            primaryCapturedRegion = null
            primaryClearCaptureToken++
        } else {
            secondaryClearCaptureToken++
        }
    }

    fun openReferenceInPrimary(targetNotebookId: String, targetPageIndex: Int) {
        if (targetNotebookId == viewModel.notebookId) {
            viewModel.goToPage(targetPageIndex)
            viewModel.showStatusMessage("Jumped to page ${targetPageIndex + 1}")
        } else {
            viewModel.flushSaveImmediately()
            container.notebookSessionStore.updatePageIndex(targetNotebookId, targetPageIndex)
            container.tabsManager.openTab(targetNotebookId, com.noteit.app.model.EditorTabKind.NOTEBOOK)
            container.tabsManager.updatePageIndex(targetNotebookId, targetPageIndex)
            onSwitchTab(targetNotebookId, com.noteit.app.model.EditorTabKind.NOTEBOOK)
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.insertPdfAfterCurrentPage(uri)
    }

    LaunchedEffect(viewModel, state.statusMessage) {
        state.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }

    val currentPage = state.pages.getOrNull(state.currentPageIndex)
    var pagePress by remember(viewModel, currentPage?.id, state.pageRead) { mutableStateOf<PagePress?>(null) }
    val pageImages = rememberPageImageActions(container.noteRepository, currentPage,
        state.pageRead == PageRead.READY, viewModel::insertImage)
    val currentTemplate = currentPage?.let {
        runCatching { PaperTemplate.valueOf(it.template) }.getOrDefault(PaperTemplate.RULED)
    } ?: PaperTemplate.RULED

    val alignment = remember(viewModel, currentPage?.id, state.pageRead, state.toolConfig.toolType) {
        AlignmentPicker()
    }
    fun openAlignment() {
        if (currentPage == null || state.pageRead != PageRead.READY) return
        viewModel.dismissPopover()
        showPalette = false
        alignment.start(currentPage, state.currentContent, state.contentVersion, state.activeSelection.strokeIds)
        if (alignment.selecting) viewModel.setSelection(SelectionSet())
    }
    fun selectEditorTool(tool: ToolType) {
        alignment.cancel()
        viewModel.selectTool(tool)
    }
    alignment.request?.let { request ->
        HandwritingAlignmentDialog(request, onDismiss = alignment::cancel, onReselect = {
            viewModel.setSelection(SelectionSet())
            alignment.reselect()
        }) { updated ->
            viewModel.applyAlignment(request, updated)
        }
    }

    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) viewModel.savePdfToUri(uri)
    }

    fun sharePdf(file: java.io.File) {
        PdfExportManager.sharePdfFile(context, file)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Browser-style document tab strip stays pinned at the top even in Fullscreen mode
            val activeTabId = state.notebook?.id ?: tabsState.activeNotebookId.orEmpty()
            if (tabsState.tabs.isNotEmpty()) {
                EditorTabBar(
                    tabs = tabsState.tabs,
                    activeNotebookId = activeTabId,
                    notebooksById = notebooksById,
                    onSelectTab = { id -> onSwitchTab(id, tabsState.tabKindFor(id)) },
                    onCloseTab = { closedId ->
                        if (closedId == state.notebook?.id) {
                            viewModel.flushSaveImmediately()
                        }
                        onCloseTab(closedId)
                    },
                    onOpenTabPicker = { showOpenTabPicker = true },
                    onReorderTab = container.tabsManager::reorderTab
                )
            }
            // Top bar (hidden in distraction-free fullscreen mode)
            if (!state.isFullscreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 2.dp
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        // Reserve a tappable title even when every PDF and split action is visible.
                        val actionWidth = (maxWidth - 176.dp).coerceAtLeast(64.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            IconButton(onClick = {
                                viewModel.flushSaveImmediately()
                                onBack()
                            }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }

                            Box(
                                modifier = Modifier.weight(1f)
                                    .clickable(enabled = state.notebook != null, onClickLabel = "Rename notebook") {
                                        renameTitle = state.notebook?.title
                                    }.padding(vertical = 12.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    state.notebook?.title ?: "Note",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier.widthIn(max = actionWidth).horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Page overview trigger pill
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .clickable { showPageOverview = true }
                                        .padding(horizontal = 2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        LivePageIndicatorText(
                                            pageIndexFlow = viewModel.scrollDisplayPageIndex,
                                            pageCount = state.pages.size
                                        )
                                    }
                                }

                                PdfOutlineButton(pdfText)
                                PdfSearchButton(pdfText)
                                if (pdfText.hasPdfPages) {
                                    IconButton(onClick = {
                                        uiScope.launch {
                                            container.preferencesRepository.setPdfDarkMode(!preferences.pdfDarkMode)
                                        }
                                    }) {
                                        Icon(
                                            imageVector = if (preferences.pdfDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                                            contentDescription = if (preferences.pdfDarkMode) "Switch PDF to light mode" else "Switch PDF to dark mode",
                                            tint = if (preferences.pdfDarkMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                if (state.hasClipboard) {
                                    IconButton(onClick = viewModel::pasteClipboard) {
                                        Icon(
                                            Icons.Default.ContentPaste,
                                            contentDescription = "Paste copied selection onto this page",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                IconButton(onClick = { showSecondaryPicker = true }) {
                                    Icon(
                                        Icons.Default.VerticalSplit,
                                        contentDescription = "Split / Popup Note",
                                        tint = if (state.secondaryNotebookId != null) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                if (state.secondaryNotebookId != null) {
                                    IconButton(onClick = {
                                        viewModel.sendPageReferenceToSecondary(
                                            onDeliverToSecondary = secondaryVm?.let { sec ->
                                                { block -> sec.appendExternalBlock(block) }
                                            }
                                        )
                                    }) {
                                        Icon(
                                            Icons.Default.Link,
                                            contentDescription = "Send Flexcil Page Link to Second Pane",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                IconButton(onClick = { viewModel.exportPdf { sharePdf(it) } }) {
                                    Icon(Icons.Default.Share, contentDescription = "Export PDF")
                                }
                                IconButton(onClick = {
                                    val title = state.notebook?.title ?: "note"
                                    savePdfLauncher.launch(PdfExportManager.suggestedPdfFileName(title))
                                }) {
                                    Icon(Icons.Default.Download, contentDescription = "Save as PDF")
                                }
                                IconButton(onClick = { viewModel.toggleFullscreen() }) {
                                    Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen")
                                }
                                IconButton(onClick = { showMoreSheet = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Page & Toolbar Options")
                                }
                            }
                        }
                    }
                }
            }

            // Docked Top Pen Toolbar (stays visible in fullscreen mode)
            if (state.toolbarDock == ToolbarDockPosition.TOP) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(PaperColorPalette.NOTEBOOK_CANVAS_BG_ARGB))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    FloatingPenToolbar(
                        isVertical = false,
                        isFloating = false,
                        toolConfig = alignment.tool(state.toolConfig),
                        toolbarConfig = state.toolbarConfig,
                        presets = presets,
                        onSelectTool = ::selectEditorTool,
                        onApplyPreset = viewModel::applyPreset,
                        onSavePreset = viewModel::saveCurrentAsPreset,
                        onDeletePreset = viewModel::deletePreset,
                        onReorderPresets = viewModel::reorderPresets,
                        onCustomizeToolbar = { showCustomizeToolbar = true },
                        onOpenPalette = openPalette,
                        onAlignHandwriting = ::openAlignment,
                        savedColors = preferences.savedInkColors,
                        onSelectColor = viewModel::setInkColor,
                        onSelectThickness = viewModel::setToolWidth,
                        onPickImage = { pageImages.pick(null) },
                        hasClipboard = state.hasClipboard,
                        onPasteClipboard = viewModel::pasteClipboard,
                        canUndo = state.canUndo && state.pageRead == PageRead.READY,
                        canRedo = state.canRedo && state.pageRead == PageRead.READY,
                        onUndo = viewModel::undo,
                        onRedo = viewModel::redo,
                        onOpenBlocks = { showInsertBlockDialog = true }
                    )
                }
            }

            // Main editing workspace (Left/Right docked toolbar lives inside primary pane so split divider sits properly)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(PaperColorPalette.NOTEBOOK_CANVAS_BG_ARGB))
                    .onGloballyPositioned { coords ->
                        workspaceOriginInWindow = coords.positionInWindow()
                    }
            ) {
                val workspaceWidthPx = constraints.maxWidth.toFloat()
                val workspaceHeightPx = constraints.maxHeight.toFloat()
                val isSplitActive = secondaryVm != null && state.isSecondarySplitMode
                val splitOrder = if (preferences.splitSidesSwapped) SplitPaneOrder.Swapped else SplitPaneOrder.Normal
                val primaryOnRight = splitOrder.primaryOnRight(layoutDirection)
                val secondaryVisibleNow = state.secondaryNotebookId != null && (state.isSecondarySplitMode || !state.isSecondaryMinimized)
                val dragPointer = activeCaptureDrag?.let { Offset(it.currentWindowX, it.currentWindowY) }
                val highlightSecondary = activeCaptureDrag != null && dragPointer != null &&
                    secondaryVisibleNow && secondaryBoundsInWindow.contains(dragPointer)
                val highlightPrimary = activeCaptureDrag != null && dragPointer != null &&
                    !highlightSecondary && primaryBoundsInWindow.contains(dragPointer) &&
                    !(activeCaptureDrag?.fromPrimary == true)

                val primaryContent: @Composable (Modifier) -> Unit = { mod ->
                    Row(modifier = mod) {
                        if (state.toolbarDock == ToolbarDockPosition.LEFT) {
                            val padStart = 6.dp
                            val padEnd = if (isSplitActive && primaryOnRight) 10.dp else 6.dp
                            FloatingPenToolbar(
                                modifier = Modifier.padding(start = padStart, top = 6.dp, end = padEnd, bottom = 6.dp),
                                isVertical = true,
                                isFloating = false,
                                toolConfig = alignment.tool(state.toolConfig),
                                toolbarConfig = state.toolbarConfig,
                                presets = presets,
                                onSelectTool = ::selectEditorTool,
                                onApplyPreset = viewModel::applyPreset,
                                onSavePreset = viewModel::saveCurrentAsPreset,
                                onDeletePreset = viewModel::deletePreset,
                                onReorderPresets = viewModel::reorderPresets,
                                onCustomizeToolbar = { showCustomizeToolbar = true },
                                onOpenPalette = openPalette,
                                onAlignHandwriting = ::openAlignment,
                                savedColors = preferences.savedInkColors,
                                onSelectColor = viewModel::setInkColor,
                                onSelectThickness = viewModel::setToolWidth,
                                onPickImage = { pageImages.pick(null) },
                                hasClipboard = state.hasClipboard,
                                onPasteClipboard = viewModel::pasteClipboard,
                                canUndo = state.canUndo && state.pageRead == PageRead.READY,
                                canRedo = state.canRedo && state.pageRead == PageRead.READY,
                                onUndo = viewModel::undo,
                                onRedo = viewModel::redo,
                                onOpenBlocks = { showInsertBlockDialog = true }
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .onGloballyPositioned { coords -> primaryBoundsInWindow = coords.boundsInWindow() }
                                .then(
                                    if (highlightPrimary) Modifier.border(3.dp, MaterialTheme.colorScheme.primary)
                                    else Modifier
                                )
                        ) {
                            HandwritingCanvas(
                                modifier = Modifier.fillMaxSize(),
                                enableFrontBuffer = EditorPanePolicy.enableFrontBuffer(EditorPaneRole.PRIMARY),
                                onPaneInteraction = { focusedPane = EditorPaneRole.PRIMARY },
                                pageTileCache = container.pageTileCache,
                                showTileGridOverlay = preferences.showTileGridOverlay,
                                pdfDarkMode = preferences.pdfDarkMode,
                                themeFontTag = ThemeTypefaces.fontTagFor(preferences.themeMode),
                                pdfTextOverlay = pdfText.overlay,
                                onPdfPageTap = { pageId, nx, ny ->
                                    pdfText.handlePageTap(pageId, nx, ny, state.currentPageIndex)
                                },
                                onPdfSelectionHandleDrag = pdfText::onHandleDrag,
                                onPdfLongPressDrag = pdfText::onLongPressDrag,
                                onPdfSelectionDragStateChanged = pdfText::onDragStateChanged,
                                onPdfSelectionDismiss = pdfText::clearSelection,
                                onPdfSelectionAnchorChanged = { pdfText.selectionAnchorRect = it },
                                pageAt = rememberPageLookup(
                                    container, state.notebook?.pdfFileName, state.pages,
                                    state.currentPageIndex, primaryBudget.pdfRenderWidthPx, 0L,
                                    prefetchRadius = primaryBudget.pdfBitmapRadius,
                                    previewAhead = primaryBudget.pdfPreviewAhead,
                                    previewBehind = primaryBudget.pdfPreviewBehind,
                                    previewWidth = primaryBudget.pdfPreviewWidthPx,
                                    scrollPageIndexFlow = viewModel.scrollDisplayPageIndex,
                                    rasterAt = viewModel::pageRasterOrSchedule,
                                    content = viewModel::pageContentOrSchedule
                                ),
                                imageDir = viewModel.imageDir,
                                content = state.currentContent,
                                contentVersion = state.contentVersion,
                                discardPendingStrokesToken = state.discardPendingStrokesToken,
                                toolConfig = alignment.tool(state.toolConfig),
                                selection = state.activeSelection,
                                selectedBlockId = state.selectedBlockId,
                                selectedImageId = state.selectedImageId,
                                resetZoomTrigger = state.resetZoomTrigger,
                                sessionKey = viewModel.notebookId,
                                initialZoomPercent = state.zoomPercent,
                                currentPageIndex = state.currentPageIndex,
                                pageJumpToken = state.pageJumpToken,
                                memoryTrimGeneration = memoryTrimGen,
                                onScrollPageHint = viewModel::onScrollPageHint,
                                registerCacheInvalidator = viewModel::registerCacheInvalidator,
                                onFocusPage = viewModel::focusPage,
                                onContentMutated = viewModel::onContentMutated,
                                onStrokesCommittedToPage = viewModel::onStrokesCommittedToPage,
                                onSelectionChanged = viewModel::setSelection,
                                onAlignmentLasso = if (alignment.selecting) alignment::capture else null,
                                onPageHold = if (state.pageRead == PageRead.READY && !alignment.selecting) {
                                    { press ->
                                        if (press.selection(state.currentContent, state.activeSelection).isEmpty) pdfText.hold(press) { pagePress = press }
                                        else {
                                            pdfText.clearSelection()
                                            pagePress = press
                                        }
                                    }
                                } else null,
                                onRequestTextInput = { px, py, existing ->
                                    textEditRequest = TextEditRequest(px, py, existing)
                                },
                                onZoomChanged = { pct ->
                                    viewModel.setZoomPercent(pct)
                                    zoomResizeToken++
                                },
                                onBlockSelected = viewModel::selectBlock,
                                onImageSelected = viewModel::selectImage,
                                onRequestEditBlock = { blk -> editingBlock = blk },
                                onToggleBlockTab = viewModel::switchBlockTab,
                                onToggleBlockExpand = viewModel::toggleBlockExpanded,
                                onReferenceLinkClicked = viewModel::jumpToReference,
                                onPullAddPage = { template, colorHex -> viewModel.addPage(template, colorHex) },
                                onMoveSelectionToPage = viewModel::moveSelectionToPage,
                                onMoveBlockToPage = viewModel::moveBlockToPage,
                                onMoveImageToPage = viewModel::moveImageToPage,
                                clearCaptureToken = primaryClearCaptureToken,
                                onCapturedRegionChanged = { primaryCapturedRegion = it },
                                onCaptureDragStart = { region, wx, wy ->
                                    activeCaptureDrag = ActiveCaptureDrag(region, fromPrimary = true, wx, wy, wx, wy)
                                },
                                onCaptureDragMove = { wx, wy ->
                                    activeCaptureDrag = activeCaptureDrag?.copy(currentWindowX = wx, currentWindowY = wy)
                                },
                                onCaptureDragEnd = { _, wx, wy ->
                                    activeCaptureDrag?.let { handleCaptureDrop(it, wx, wy) }
                                },
                                onCaptureDragCancel = {
                                    activeCaptureDrag = null
                                }
                            )

                            PageScrubberOverlay(
                                currentPageIndex = state.currentPageIndex,
                                pageCount = state.pages.size,
                                direction = state.toolConfig.pageScrollDirection,
                                onJumpToPage = viewModel::goToPage,
                                modifier = Modifier.zIndex(15f)
                            )

                            if (currentPage != null) pagePress?.let { press ->
                                PageContextMenu(
                                    container, press, currentPage, state.currentContent, state.activeSelection,
                                    onDismiss = { pagePress = null },
                                    onText = { x, y, box -> textEditRequest = TextEditRequest(x, y, box) },
                                    images = pageImages,
                                    onChange = viewModel::applyPageAction
                                )
                            }
                            PdfSelectionContextMenu(
                                tools = pdfText,
                                currentPageId = currentPage?.id,
                                onHighlight = { selected, colorArgb ->
                                    if (state.pages.getOrNull(state.currentPageIndex)?.id == selected.page.id && state.pageRead == PageRead.READY) {
                                        viewModel.onContentMutated(state.currentContent, selected.highlight(state.currentContent, colorArgb))
                                    }
                                },
                                onUnderline = { selected, colorArgb ->
                                    if (state.pages.getOrNull(state.currentPageIndex)?.id == selected.page.id && state.pageRead == PageRead.READY) {
                                        viewModel.onContentMutated(state.currentContent, selected.underline(state.currentContent, colorArgb))
                                    }
                                },
                                modifier = Modifier.fillMaxSize().zIndex(25f)
                            )
                            PdfSearchBar(
                                tools = pdfText,
                                modifier = Modifier.align(Alignment.TopCenter).zIndex(30f)
                            )
                            PdfJumpBackChip(
                                tools = pdfText,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 78.dp)
                                    .zIndex(28f)
                            )
                            PageReadOverlay(state.pageRead, viewModel::retryPageRead)
                            if (alignment.selecting && currentPage != null) {
                                AlignmentLassoHint(alignment, currentPage, state.currentContent, state.contentVersion,
                                    Modifier.align(Alignment.BottomCenter))
                            }
                            if (showPalette) {
                                InkPalettePicker(
                                    initialColor = state.toolConfig.colorArgb,
                                    savedColors = preferences.savedInkColors,
                                    onSetSaved = { color, saved ->
                                        uiScope.launch { container.preferencesRepository.setInkColorSaved(color, saved) }
                                    },
                                    onApply = viewModel::setInkColor,
                                    onDismiss = { showPalette = false }
                                )
                            }

                            // Exit Fullscreen floating pill
                            if (state.isFullscreen) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                                    shadowElevation = 6.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(14.dp)
                                        .zIndex(20f)
                                        .clickable { viewModel.toggleFullscreen() }
                                ) {
                                    Icon(
                                        Icons.Default.FullscreenExit,
                                        contentDescription = "Exit Fullscreen",
                                        modifier = Modifier.padding(10.dp).size(20.dp)
                                    )
                                }
                            }

                            // Floating draggable Pen Toolbar
                            if (state.toolbarDock == ToolbarDockPosition.FLOATING) {
                                FloatingPenToolbar(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .offset { IntOffset(floatingToolbarX.roundToInt(), floatingToolbarY.roundToInt()) },
                                    isVertical = false,
                                    isFloating = true,
                                    toolConfig = alignment.tool(state.toolConfig),
                                    toolbarConfig = state.toolbarConfig,
                                    presets = presets,
                                    onSelectTool = ::selectEditorTool,
                                    onApplyPreset = viewModel::applyPreset,
                                    onSavePreset = viewModel::saveCurrentAsPreset,
                                    onDeletePreset = viewModel::deletePreset,
                                    onReorderPresets = viewModel::reorderPresets,
                                    onCustomizeToolbar = { showCustomizeToolbar = true },
                                    onOpenPalette = openPalette,
                                    onAlignHandwriting = ::openAlignment,
                                    savedColors = preferences.savedInkColors,
                                    onSelectColor = viewModel::setInkColor,
                                    onSelectThickness = viewModel::setToolWidth,
                                    onPickImage = { pageImages.pick(null) },
                                    hasClipboard = state.hasClipboard,
                                    onPasteClipboard = viewModel::pasteClipboard,
                                    canUndo = state.canUndo && state.pageRead == PageRead.READY,
                                    canRedo = state.canRedo && state.pageRead == PageRead.READY,
                                    onUndo = viewModel::undo,
                                    onRedo = viewModel::redo,
                                    onOpenBlocks = { showInsertBlockDialog = true },
                                    onDragDelta = { dx, dy ->
                                        floatingToolbarX += dx
                                        floatingToolbarY = (floatingToolbarY + dy).coerceAtLeast(0f)
                                    }
                                )
                            }

                            // Active Tool Settings Popover
                            state.openPopoverTool?.let { popTool ->
                                ToolSettingsPopover(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 74.dp),
                                    tool = popTool,
                                    config = state.toolConfig,
                                    onDismiss = viewModel::dismissPopover,
                                    onSelectTool = ::selectEditorTool,
                                    onOpenPalette = openPalette,
                                    onSetColor = viewModel::setInkColor,
                                    onSetStylePen = viewModel::setStylePen,
                                    onSetWidth = viewModel::setToolWidth,
                                    onSetOpacity = viewModel::setOpacity,
                                    onSetPressure = viewModel::setPressureSensitivity,
                                    onSetSmoothing = viewModel::setSmoothing,
                                    onSetAutoSnap = viewModel::setAutoShapeSnap,
                                    onSetEraserMode = viewModel::setEraserMode,
                                    onSetHighlighterOnly = viewModel::setEraseHighlighterOnly,
                                    onClearPage = { confirmClearPage = true },
                                    onSetShapeType = viewModel::setShapeType,
                                    onSetShapeFill = viewModel::setShapeFill,
                                    onSetShapeDashed = viewModel::setShapeDashed
                                )
                            }

                            // Selected Notion Block quick action bar
                            val selectedBlk = state.selectedBlockId?.let { id ->
                                state.currentContent.blocks.firstOrNull { it.id == id }
                            }
                            if (selectedBlk != null && state.activeSelection.isEmpty) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surface,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 70.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        TextButton(onClick = { editingBlock = selectedBlk }) {
                                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Edit")
                                        }
                                        listOf(
                                            NotionColor.DEFAULT,
                                            NotionColor.YELLOW,
                                            NotionColor.GREEN,
                                            NotionColor.BLUE,
                                            NotionColor.PURPLE,
                                            NotionColor.PINK
                                        ).forEach { nc ->
                                            val isSel = selectedBlk.color == nc
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(nc.lightBgArgb))
                                                    .border(
                                                        width = if (isSel) 2.5.dp else 1.5.dp,
                                                        color = Color(nc.accentArgb),
                                                        shape = CircleShape
                                                    )
                                                    .clickable { viewModel.recolorBlock(selectedBlk.id, nc) }
                                            )
                                        }
                                        if (state.secondaryNotebookId != null) {
                                            IconButton(
                                                onClick = {
                                                    viewModel.mirrorBlockToSecondary(
                                                        blockId = selectedBlk.id,
                                                        onDeliverToSecondary = secondaryVm?.let { sec ->
                                                            { block -> sec.appendExternalBlock(block) }
                                                        }
                                                    )
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.SyncAlt,
                                                    contentDescription = "Mirror live synced block to other pane",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                        IconButton(onClick = { viewModel.duplicateBlock(selectedBlk.id) }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate block", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = { confirmDeleteBlockId = selectedBlk.id }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete block", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            } else if (state.toolConfig.toolType == ToolType.BLOCK && state.activeSelection.isEmpty) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shadowElevation = 6.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 70.dp)
                                        .clickable { showInsertBlockDialog = true }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Add Block / Template", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }

                            // Lasso floating action pill
                            if (!state.activeSelection.isEmpty) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surface,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 70.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.horizontalScroll(rememberScrollState())
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        if (state.activeSelection.strokeIds.isNotEmpty()) {
                                            AlignInkButton(::openAlignment)
                                        }
                                        Text(
                                            "${state.activeSelection.totalCount} selected",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(end = 6.dp)
                                        )
                                        InkColorPalette.quickColors.take(4).forEach { c ->
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(c.toInt()))
                                                    .clickable { viewModel.recolorSelection(c) }
                                            )
                                        }
                                        IconButton(onClick = viewModel::duplicateSelection, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = viewModel::copySelection, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Description, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = { confirmDeleteSelection = true }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            // Captured region action pill (Copy / To Split / Paste Here / Cancel)
                            val capRegion = primaryCapturedRegion
                            if (capRegion != null && activeCaptureDrag == null) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surface,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 70.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        TextButton(
                                            onClick = {
                                                viewModel.copyCapturedRegion(capRegion)
                                                primaryCapturedRegion = null
                                                primaryClearCaptureToken++
                                            }
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Copy")
                                        }
                                        if (state.secondaryNotebookId != null) {
                                            TextButton(
                                                onClick = {
                                                    val sec = secondaryVm
                                                    if (sec != null) {
                                                        sec.insertCapturedImage(capRegion, statusLabel = "Sent captured image to second pane")
                                                    } else {
                                                        viewModel.sendCapturedImageToSecondary(capRegion)
                                                    }
                                                    primaryCapturedRegion = null
                                                    primaryClearCaptureToken++
                                                }
                                            ) {
                                                Text("To Split")
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                viewModel.insertCapturedImageOnPrimary(capRegion)
                                                primaryCapturedRegion = null
                                                primaryClearCaptureToken++
                                            }
                                        ) {
                                            Text("Paste Here")
                                        }
                                        IconButton(
                                            onClick = {
                                                primaryCapturedRegion = null
                                                primaryClearCaptureToken++
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Cancel capture", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            } else if (state.selectedImageId != null && state.activeSelection.isEmpty) {
                                // Selected Image quick action pill (Copy / Duplicate / Delete / Done)
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surface,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 70.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        TextButton(onClick = viewModel::copySelectedImage) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Copy")
                                        }
                                        TextButton(onClick = viewModel::duplicateSelectedImage) {
                                            Text("Duplicate")
                                        }
                                        IconButton(onClick = { confirmDeleteImage = true }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete image", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(onClick = { viewModel.selectImage(null) }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Close, contentDescription = "Deselect image", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            // Briefly show the zoom percentage pill only after the user resizes or resets zoom.
                            androidx.compose.animation.AnimatedVisibility(
                                visible = showZoomPill && !alignment.selecting,
                                enter = fadeIn(tween(120)),
                                exit = fadeOut(tween(250)),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 14.dp)
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                    shadowElevation = 6.dp,
                                    modifier = Modifier.clickable(enabled = state.zoomPercent != 100) {
                                        viewModel.resetZoom()
                                    }
                                ) {
                                    Text(
                                        "${state.zoomPercent}%",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                    )
                                }
                            }
                        }

                        if (state.toolbarDock == ToolbarDockPosition.RIGHT) {
                            val padStart = if (isSplitActive && !primaryOnRight) 10.dp else 6.dp
                            val padEnd = 6.dp
                            FloatingPenToolbar(
                                modifier = Modifier.padding(start = padStart, top = 6.dp, end = padEnd, bottom = 6.dp),
                                isVertical = true,
                                isFloating = false,
                                toolConfig = alignment.tool(state.toolConfig),
                                toolbarConfig = state.toolbarConfig,
                                presets = presets,
                                onSelectTool = ::selectEditorTool,
                                onApplyPreset = viewModel::applyPreset,
                                onSavePreset = viewModel::saveCurrentAsPreset,
                                onDeletePreset = viewModel::deletePreset,
                                onReorderPresets = viewModel::reorderPresets,
                                onCustomizeToolbar = { showCustomizeToolbar = true },
                                onOpenPalette = openPalette,
                                onAlignHandwriting = ::openAlignment,
                                savedColors = preferences.savedInkColors,
                                onSelectColor = viewModel::setInkColor,
                                onSelectThickness = viewModel::setToolWidth,
                                onPickImage = { pageImages.pick(null) },
                                hasClipboard = state.hasClipboard,
                                onPasteClipboard = viewModel::pasteClipboard,
                                canUndo = state.canUndo && state.pageRead == PageRead.READY,
                                canRedo = state.canRedo && state.pageRead == PageRead.READY,
                                onUndo = viewModel::undo,
                                onRedo = viewModel::redo,
                                onOpenBlocks = { showInsertBlockDialog = true }
                            )
                        }
                    }
                }

                if (secondaryVm != null && state.isSecondarySplitMode) {
                    val dockedToolbarReservePx = if (
                        state.toolbarDock == ToolbarDockPosition.LEFT ||
                        state.toolbarDock == ToolbarDockPosition.RIGHT
                    ) with(density) { 64.dp.toPx() } else 0f
                    val minPrimaryRatio = if (workspaceWidthPx > 0f && dockedToolbarReservePx > 0f) {
                        max(0.25f, ((dockedToolbarReservePx + with(density) { 180.dp.toPx() }) / workspaceWidthPx).coerceAtMost(0.55f))
                    } else 0.25f
                    val effectiveSplitRatio = splitRatio.coerceIn(minPrimaryRatio, 0.75f)
                    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = splitOrder) {
                        key(viewModel) { primaryContent(Modifier.weight(effectiveSplitRatio).fillMaxHeight()) }
                        SplitDividerLine(isDragging = isDraggingSplitDivider)
                        SecondaryPaneHost(secondaryVm, preferences) {
                            UnifiedSecondaryPane(
                                container = container,
                                viewModel = secondaryVm,
                                role = EditorPaneRole.SPLIT_SECONDARY,
                                isMinimized = false,
                                onInteract = { focusedPane = EditorPaneRole.SPLIT_SECONDARY },
                                onTitleClick = { showSecondaryTitlePicker = true },
                                onSendPageReferenceToPrimary = {
                                    secondaryVm.createPageReferenceBlock()?.let { block ->
                                        viewModel.appendExternalBlock(block)
                                        viewModel.showStatusMessage("Sent reference link to main note (p.${(block.sourcePageIndex ?: 0) + 1})")
                                    }
                                },
                                onReferenceLinkClicked = ::openReferenceInPrimary,
                                onMirrorBlockToPrimary = { block ->
                                    viewModel.mirrorBlockFromSecondaryToPrimary(
                                        block = block,
                                        onAttachSyncGroupInSecondary = secondaryVm::attachSyncGroupToBlockOnCurrentPage
                                    )
                                },
                                onToggleMode = viewModel::toggleSecondaryMode,
                                onToggleMinimize = viewModel::toggleSecondaryMinimized,
                                onClose = viewModel::closeSecondaryNote,
                                workspaceWidthPx = workspaceWidthPx,
                                workspaceHeightPx = workspaceHeightPx,
                                isDropTargetHighlighted = highlightSecondary,
                                clearCaptureToken = secondaryClearCaptureToken,
                                onBoundsInWindowChanged = { secondaryBoundsInWindow = it },
                                onCopyCapturedRegion = viewModel::copyCapturedRegion,
                                onSendCapturedToPrimary = { region ->
                                    viewModel.insertCapturedImageOnPrimary(
                                        region = region,
                                        statusLabel = "Sent captured image to main note"
                                    )
                                },
                                onCaptureDragStart = { region, wx, wy ->
                                    activeCaptureDrag = ActiveCaptureDrag(region, fromPrimary = false, wx, wy, wx, wy)
                                },
                                onCaptureDragMove = { wx, wy ->
                                    activeCaptureDrag = activeCaptureDrag?.copy(currentWindowX = wx, currentWindowY = wy)
                                },
                                onCaptureDragEnd = { _, wx, wy ->
                                    activeCaptureDrag?.let { handleCaptureDrop(it, wx, wy) }
                                },
                                onCaptureDragCancel = {
                                    activeCaptureDrag = null
                                },
                                modifier = Modifier.weight(1f - effectiveSplitRatio).fillMaxHeight()
                            )
                        }
                    }
                    SplitDividerHandle(
                        order = splitOrder,
                        workspaceWidthPx = workspaceWidthPx,
                        primaryRatio = effectiveSplitRatio,
                        isDragging = isDraggingSplitDivider,
                        onDraggingChanged = { isDraggingSplitDivider = it },
                        onSwap = { uiScope.launch { container.preferencesRepository.swapSplitSides() } },
                        onReset = {
                            val seamPx = with(density) { SplitDividerSeamWidth.roundToPx().toFloat() }
                            val avail = (workspaceWidthPx - seamPx).coerceAtLeast(1f)
                            splitRatio = (0.5f + dockedToolbarReservePx / (2f * avail)).coerceIn(minPrimaryRatio, 0.62f)
                        },
                        onResize = { delta -> splitRatio = (splitRatio + delta).coerceIn(minPrimaryRatio, 0.75f) },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .zIndex(35f)
                    )
                } else {
                        key(viewModel) { primaryContent(Modifier.fillMaxSize()) }
                        if (secondaryVm != null) {
                            SecondaryPaneHost(secondaryVm, preferences) {
                                UnifiedSecondaryPane(
                                    container = container,
                                    viewModel = secondaryVm,
                                    role = EditorPaneRole.POPUP_SECONDARY,
                                    isMinimized = state.isSecondaryMinimized,
                                    onInteract = { focusedPane = EditorPaneRole.POPUP_SECONDARY },
                                    onTitleClick = { showSecondaryTitlePicker = true },
                                    onSendPageReferenceToPrimary = {
                                        secondaryVm.createPageReferenceBlock()?.let { block ->
                                            viewModel.appendExternalBlock(block)
                                            viewModel.showStatusMessage("Sent reference link to main note (p.${(block.sourcePageIndex ?: 0) + 1})")
                                        }
                                    },
                                    onReferenceLinkClicked = ::openReferenceInPrimary,
                                    onMirrorBlockToPrimary = { block ->
                                        viewModel.mirrorBlockFromSecondaryToPrimary(
                                            block = block,
                                            onAttachSyncGroupInSecondary = secondaryVm::attachSyncGroupToBlockOnCurrentPage
                                        )
                                    },
                                    onToggleMode = viewModel::toggleSecondaryMode,
                                    onToggleMinimize = viewModel::toggleSecondaryMinimized,
                                    onClose = viewModel::closeSecondaryNote,
                                    workspaceWidthPx = workspaceWidthPx,
                                    workspaceHeightPx = workspaceHeightPx,
                                    isDropTargetHighlighted = highlightSecondary,
                                    clearCaptureToken = secondaryClearCaptureToken,
                                    onBoundsInWindowChanged = { secondaryBoundsInWindow = it },
                                    onCopyCapturedRegion = viewModel::copyCapturedRegion,
                                    onSendCapturedToPrimary = { region ->
                                        viewModel.insertCapturedImageOnPrimary(
                                            region = region,
                                            statusLabel = "Sent captured image to main note"
                                        )
                                    },
                                    onCaptureDragStart = { region, wx, wy ->
                                        activeCaptureDrag = ActiveCaptureDrag(region, fromPrimary = false, wx, wy, wx, wy)
                                    },
                                    onCaptureDragMove = { wx, wy ->
                                        activeCaptureDrag = activeCaptureDrag?.copy(currentWindowX = wx, currentWindowY = wy)
                                    },
                                    onCaptureDragEnd = { _, wx, wy ->
                                        activeCaptureDrag?.let { handleCaptureDrop(it, wx, wy) }
                                    },
                                    onCaptureDragCancel = {
                                        activeCaptureDrag = null
                                    }
                                )
                            }
                        }
                    }

                    // Floating drag ghost preview when dragging a captured region across panes
                    activeCaptureDrag?.let { drag ->
                        val bmp = drag.region.bitmap
                        val maxSideDp = 156f
                        val aspect = bmp.width.coerceAtLeast(1).toFloat() / bmp.height.coerceAtLeast(1).toFloat()
                        val (previewW, previewH) = if (aspect >= 1f) {
                            maxSideDp to max(48f, maxSideDp / aspect)
                        } else {
                            max(48f, maxSideDp * aspect) to maxSideDp
                        }
                        val previewWPx = with(density) { previewW.dp.toPx() }
                        val previewHPx = with(density) { previewH.dp.toPx() }
                        val localX = drag.currentWindowX - workspaceOriginInWindow.x - previewWPx * 0.5f
                        val localY = drag.currentWindowY - workspaceOriginInWindow.y - previewHPx * 0.5f
                        val overTarget = highlightPrimary || highlightSecondary

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .zIndex(50f)
                                .offset { IntOffset(localX.roundToInt(), localY.roundToInt()) }
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                shadowElevation = 14.dp,
                                border = androidx.compose.foundation.BorderStroke(
                                    width = if (overTarget) 3.dp else 1.5.dp,
                                    color = if (overTarget) MaterialTheme.colorScheme.primary else Color(0xFF0EA5E9)
                                )
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Dragging captured image",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(previewW.dp, previewH.dp)
                                )
                            }
                            if (overTarget) {
                                Spacer(Modifier.height(4.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    shadowElevation = 6.dp
                                ) {
                                    Text(
                                        "Drop to insert",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
            }
        }
    }

    if (showAddPage) {
        AddPageDialog(
            defaultTemplate = preferences.defaultTemplate,
            defaultPaperColorHex = preferences.defaultPaperColorHex,
            pageIndex = state.currentPageIndex,
            onDismiss = { showAddPage = false },
            onInsertPdf = {
                showAddPage = false
                showPageOverview = false
                pdfPicker.launch(arrayOf("application/pdf"))
            },
            onAdd = { template, color ->
                showAddPage = false
                showPageOverview = false
                viewModel.addPage(template, color)
            }
        )
    }

    PdfOutlineDialog(
        tools = pdfText,
        currentPageIndex = state.currentPageIndex,
        onNavigate = viewModel::goToPage
    )

    pdfText.pendingExternalUrl?.let { url ->
        PdfExternalLinkDialog(
            url = url,
            onDismiss = { pdfText.pendingExternalUrl = null },
            onOpen = {
                pdfText.pendingExternalUrl = null
                runCatching {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(url)
                    ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
                    context.startActivity(intent)
                }.onFailure {
                    android.widget.Toast.makeText(context, "Could not open link", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onCopy = {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("PDF link", url))
                android.widget.Toast.makeText(context, "Link copied", android.widget.Toast.LENGTH_SHORT).show()
                pdfText.pendingExternalUrl = null
            }
        )
    }

    if (showPageOverview && !showAddPage) {
        PageOverviewDialog(
            container = container,
            notebookPdfFileName = state.notebook?.pdfFileName,
            pages = state.pages,
            currentPageIndex = state.currentPageIndex,
            onDismiss = { showPageOverview = false },
            onSelectPage = viewModel::goToPage,
            onAddPage = { showAddPage = true },
            onInsertPdf = {
                showPageOverview = false
                pdfPicker.launch(arrayOf("application/pdf"))
            },
            onDuplicatePage = viewModel::duplicateCurrentPage,
            onDeletePage = viewModel::deletePage,
            onMovePage = viewModel::movePage,
            notebookTitle = state.notebook?.title,
            pdfDarkMode = preferences.pdfDarkMode,
            onOpenPdfOutline = if (pdfText.hasPdfPages) {
                { pdfText.openOutline() }
            } else null
        )
    }

    if (showMoreSheet) {
        PageOptionsDialog(
            currentTemplate = currentTemplate,
            currentPaperColor = currentPage?.paperColorHex ?: "#FFFFFF",
            isPdfPage = currentPage?.pdfPageIndex != null,
            hasPdfPages = pdfText.hasPdfPages,
            pdfDarkMode = preferences.pdfDarkMode,
            currentDock = state.toolbarDock,
            currentScrollDirection = state.toolConfig.pageScrollDirection,
            onDismiss = { showMoreSheet = false },
            onUpdateStyle = { t, c -> viewModel.updateCurrentPageStyle(t, c) },
            onUpdateDock = viewModel::setToolbarDock,
            onUpdateScrollDirection = viewModel::setPageScrollDirection,
            onTogglePdfDarkMode = { enabled ->
                uiScope.launch { container.preferencesRepository.setPdfDarkMode(enabled) }
            },
            onCustomizeToolbar = {
                showMoreSheet = false
                showCustomizeToolbar = true
            },
            onAlignSelection = {
                showMoreSheet = false
                openAlignment()
            },
            onInsertPdf = {
                showMoreSheet = false
                pdfPicker.launch(arrayOf("application/pdf"))
            },
            onOpenPdfOutline = if (pdfText.hasPdfPages) {
                {
                    showMoreSheet = false
                    pdfText.openOutline()
                }
            } else null,
            onSearchPdfText = if (pdfText.hasPdfPages) {
                {
                    showMoreSheet = false
                    pdfText.openSearch()
                }
            } else null,
            onAddToCalendar = {
                showMoreSheet = false
                showAddToCalendarDialog = true
            },
            onClearPage = {
                showMoreSheet = false
                confirmClearPage = true
            }
        )
    }

    if (showAddToCalendarDialog) {
        CalendarEventEditorDialog(
            initial = null,
            defaultEpochDay = LocalDate.now().toEpochDay(),
            onDismiss = { showAddToCalendarDialog = false },
            onSave = { title, desc, loc, color, startDay, endDay, startMin, endMin, isAllDay, recurrence ->
                val nbId = state.notebook?.id
                val pageIdx = state.currentPageIndex
                showAddToCalendarDialog = false
                uiScope.launch {
                    container.plannerRepository.createCalendarEvent(
                        title = title.ifBlank { state.notebook?.title ?: "Study Session" },
                        description = desc,
                        location = loc,
                        colorHex = color,
                        startDateEpochDay = startDay,
                        endDateEpochDay = endDay,
                        startTimeMinutes = startMin,
                        endTimeMinutes = endMin,
                        isAllDay = isAllDay,
                        recurrenceRule = recurrence,
                        linkedNotebookId = nbId,
                        linkedPageIndex = pageIdx
                    )
                    snackbarHostState.showSnackbar("Added to Calendar")
                }
            }
        )
    }

    if (showCustomizeToolbar) {
        ToolbarCustomizationDialog(
            toolbarConfig = state.toolbarConfig,
            toolbarDock = state.toolbarDock,
            presets = presets,
            onUpdateConfig = viewModel::updateToolbarConfig,
            onResetConfig = viewModel::resetToolbarConfig,
            onUpdateDock = viewModel::setToolbarDock,
            onReorderPresets = viewModel::reorderPresets,
            onDeletePreset = viewModel::deletePreset,
            onDismiss = { showCustomizeToolbar = false }
        )
    }

    if (showOpenTabPicker) {
        OpenTabPickerDialog(
            notebooks = allNotebooks,
            openTabIds = tabsState.tabs.mapTo(HashSet()) { it.notebookId },
            onDismiss = { showOpenTabPicker = false },
            onCreateNewNote = {
                showOpenTabPicker = false
                viewModel.flushSaveImmediately()
                viewModel.createNotebookInNewTab { newId -> onSwitchTab(newId, com.noteit.app.model.EditorTabKind.NOTEBOOK) }
            },
            onSelectNotebook = { id ->
                showOpenTabPicker = false
                if (id != state.notebook?.id) {
                    onSwitchTab(id, com.noteit.app.model.EditorTabKind.NOTEBOOK)
                }
            }
        )
    }

    if (showSecondaryPicker) {
        SecondaryNotePickerDialog(
            currentNotebookId = state.notebook?.id,
            notebooks = allNotebooks,
            onDismiss = { showSecondaryPicker = false },
            onCreateStudyNote = {
                showSecondaryPicker = false
                viewModel.createAndOpenPopupStudyNote()
            },
            onSelectNotebook = { id, split ->
                showSecondaryPicker = false
                viewModel.openSecondaryNote(id, splitMode = split)
            }
        )
    }

    renameTitle?.let { title ->
        AlertDialog(
            modifier = Modifier.dismissKeyboardOnOutsideTouch(),
            onDismissRequest = { renameTitle = null },
            title = { Text("Rename notebook") },
            text = {
                OutlinedTextField(
                    value = title, onValueChange = { renameTitle = it },
                    label = { Text("Notebook title") }, singleLine = true
                )
            },
            confirmButton = {
                TextButton(enabled = title.isNotBlank(), onClick = {
                    viewModel.renameNotebook(title)
                    renameTitle = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTitle = null }) { Text("Cancel") } }
        )
    }

    if (showSecondaryTitlePicker) {
        AlertDialog(
            onDismissRequest = { showSecondaryTitlePicker = false },
            title = { Text("Switch Secondary Notebook") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            showSecondaryTitlePicker = false
                            viewModel.createAndOpenPopupStudyNote()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New Study Note")
                    }
                    allNotebooks.forEach { nb ->
                        val isSelected = nb.id == state.secondaryNotebookId
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showSecondaryTitlePicker = false
                                    viewModel.openSecondaryNote(nb.id, splitMode = state.isSecondarySplitMode)
                                }
                        ) {
                            Text(
                                nb.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showSecondaryTitlePicker = false }) { Text("Cancel") }
            }
        )
    }

    if (showInsertBlockDialog) {
        InsertBlockAndTemplateDialog(
            onDismiss = { showInsertBlockDialog = false },
            onInsertBlock = { type, color, cols, prefix ->
                viewModel.insertBlock(type, color, cols, prefix)
            },
            onApplyTemplateToCurrentPage = viewModel::applyNotionTemplateToCurrentPage,
            onNewPageFromTemplate = viewModel::addPageFromNotionTemplate
        )
    }

    editingBlock?.let { blk ->
        BlockEditorDialog(
            block = blk,
            onDismiss = { editingBlock = null },
            onSave = { updated -> viewModel.updateBlock(updated) },
            onDuplicate = viewModel::duplicateBlock,
            onDelete = viewModel::deleteBlock
        )
    }

    textEditRequest?.let { req ->
        TextBoxEditorDialog(
            existing = req.existing,
            defaultColorArgb = state.toolConfig.colorArgb,
            onDismiss = { textEditRequest = null },
            onConfirm = { text, fontSize, colorArgb, bgArgb, bold, italic ->
                viewModel.upsertTextBox(req.existing?.id, req.x, req.y, text, fontSize, colorArgb, bgArgb, bold, italic)
                textEditRequest = null
            }
        )
    }

    if (confirmClearPage) {
        ConfirmDeleteDialog(
            title = "Clear Current Page?",
            message = "Clear all handwriting, shapes, text, images, and blocks on this page?",
            confirmLabel = "Clear Page",
            onConfirm = {
                viewModel.clearCurrentPage()
                confirmClearPage = false
            },
            onDismiss = { confirmClearPage = false }
        )
    }

    confirmDeleteBlockId?.let { blkId ->
        ConfirmDeleteDialog(
            title = "Delete Block?",
            message = "Delete this Notion block from the page?",
            onConfirm = {
                viewModel.deleteBlock(blkId)
                confirmDeleteBlockId = null
            },
            onDismiss = { confirmDeleteBlockId = null }
        )
    }

    if (confirmDeleteSelection) {
        ConfirmDeleteDialog(
            title = "Delete Selection?",
            message = "Delete ${state.activeSelection.totalCount} selected item(s)?",
            onConfirm = {
                viewModel.deleteSelection()
                confirmDeleteSelection = false
            },
            onDismiss = { confirmDeleteSelection = false }
        )
    }

    if (confirmDeleteImage) {
        ConfirmDeleteDialog(
            title = "Delete Image?",
            message = "Delete this image from the page?",
            onConfirm = {
                viewModel.deleteSelectedImage()
                confirmDeleteImage = false
            },
            onDismiss = { confirmDeleteImage = false }
        )
    }
}

@Composable
internal fun AddPageDialog(
    defaultTemplate: PaperTemplate,
    defaultPaperColorHex: String,
    pageIndex: Int,
    onDismiss: () -> Unit,
    onInsertPdf: (() -> Unit)? = null,
    onAdd: (PaperTemplate, String) -> Unit
) {
    var template by remember(defaultTemplate) { mutableStateOf(defaultTemplate) }
    var color by remember(defaultPaperColorHex) {
        mutableStateOf(PaperColorPalette.normalizePaperColorHex(defaultPaperColorHex))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add after page ${pageIndex + 1}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (onInsertPdf != null) {
                    OutlinedButton(
                        onClick = onInsertPdf,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Insert PDF after page ${pageIndex + 1}…")
                    }
                    HorizontalDivider()
                }
                PaperPicker(template, color) { paper, hex ->
                    template = paper
                    color = hex
                }
            }
        },
        confirmButton = { Button(onClick = { onAdd(template, color) }) { Text("Add page") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PaperPicker(
    template: PaperTemplate,
    color: String,
    onSelect: (PaperTemplate, String) -> Unit
) {
    PaperTemplate.entries.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { paper ->
                val selected = template == paper
                Column(
                    modifier = Modifier.weight(1f)
                        .clip(MaterialTheme.shapes.small)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            MaterialTheme.shapes.small
                        )
                        .clickable { onSelect(paper, color) }
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                        val canvas = drawContext.canvas.nativeCanvas
                        canvas.save()
                        val scale = size.height / 720f
                        canvas.scale(scale, scale)
                        canvas.clipRect(0f, 0f, size.width / scale, 720f)
                        PageTemplateRenderer.drawTemplate(canvas, size.width / scale, 720f, paper, color)
                        canvas.restore()
                    }
                    Text(paper.displayName, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    Text("Paper color", style = MaterialTheme.typography.labelLarge)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        val normalizedColor = PaperColorPalette.normalizePaperColorHex(color)
        PaperColorPalette.options.forEach { (hex, name) ->
            val selected = hex.equals(normalizedColor, ignoreCase = true)
            Box(
                modifier = Modifier.size(34.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(parseHexColor(hex))
                    .border(
                        if (selected) 3.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        MaterialTheme.shapes.small
                    )
                    .semantics { contentDescription = name }
                    .clickable { onSelect(template, hex) }
            )
        }
    }
}

@Composable
private fun PageOptionsDialog(
    currentTemplate: PaperTemplate,
    currentPaperColor: String,
    isPdfPage: Boolean,
    hasPdfPages: Boolean = false,
    pdfDarkMode: Boolean = false,
    currentDock: ToolbarDockPosition,
    currentScrollDirection: PageScrollDirection,
    onDismiss: () -> Unit,
    onUpdateStyle: (PaperTemplate, String) -> Unit,
    onUpdateDock: (ToolbarDockPosition) -> Unit,
    onUpdateScrollDirection: (PageScrollDirection) -> Unit,
    onTogglePdfDarkMode: (Boolean) -> Unit = {},
    onCustomizeToolbar: () -> Unit,
    onAlignSelection: () -> Unit,
    onInsertPdf: () -> Unit,
    onOpenPdfOutline: (() -> Unit)? = null,
    onSearchPdfText: (() -> Unit)? = null,
    onAddToCalendar: () -> Unit,
    onClearPage: () -> Unit
) {
    var selectedTemplate by remember { mutableStateOf(currentTemplate) }
    var selectedColor by remember {
        mutableStateOf(PaperColorPalette.normalizePaperColorHex(currentPaperColor))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Page & Toolbar Options") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Page Scroll Direction", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageScrollDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = currentScrollDirection == dir,
                            onClick = { onUpdateScrollDirection(dir) },
                            label = { Text(dir.displayName) }
                        )
                    }
                }

                Text("Toolbar Position", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    ToolbarDockPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = currentDock == pos,
                            onClick = { onUpdateDock(pos) },
                            label = { Text(pos.displayName) }
                        )
                    }
                }

                OutlinedButton(
                    onClick = onCustomizeToolbar,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Customize Toolbar…")
                }

                OutlinedButton(onClick = onAlignSelection, modifier = Modifier.fillMaxWidth()) {
                    Text("Lasso handwriting to align…")
                }

                OutlinedButton(
                    onClick = onInsertPdf,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Insert PDF After This Page…")
                }

                if (onOpenPdfOutline != null) {
                    OutlinedButton(
                        onClick = onOpenPdfOutline,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Table of Contents…")
                    }
                }

                if (onSearchPdfText != null) {
                    OutlinedButton(
                        onClick = onSearchPdfText,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Search PDF Text…")
                    }
                }

                if (hasPdfPages) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Dark Mode PDF Reading",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Soft-inverts PDF pages only — keeps ink colors untouched",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = pdfDarkMode,
                            onCheckedChange = onTogglePdfDarkMode
                        )
                    }
                }

                OutlinedButton(
                    onClick = onAddToCalendar,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Add to Calendar…")
                }

                if (!isPdfPage) {
                    HorizontalDivider()
                    PaperPicker(selectedTemplate, selectedColor) { template, color ->
                        selectedTemplate = template
                        selectedColor = color
                        onUpdateStyle(template, color)
                    }
                }

                HorizontalDivider()
                OutlinedButton(onClick = onClearPage, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear All Ink on This Page", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun SecondaryNotePickerDialog(
    currentNotebookId: String?,
    notebooks: List<NotebookEntity>,
    onDismiss: () -> Unit,
    onCreateStudyNote: () -> Unit,
    onSelectNotebook: (String, Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Split / Floating Popup Note") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onCreateStudyNote, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Floating Study Note")
                }
                if (notebooks.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("Or open an existing notebook (live sync):", style = MaterialTheme.typography.labelMedium)
                    notebooks.forEach { nb ->
                        val isCurrent = nb.id == currentNotebookId
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    if (isCurrent) "${nb.title} (2-page live view)" else nb.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onSelectNotebook(nb.id, false) }) {
                                    Text("Popup")
                                }
                                TextButton(onClick = { onSelectNotebook(nb.id, true) }) {
                                    Text("Split")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun TextBoxEditorDialog(
    existing: CanvasTextBox?,
    defaultColorArgb: Long,
    onDismiss: () -> Unit,
    onConfirm: (String, Float, Long, Long?, Boolean, Boolean) -> Unit
) {
    var text by remember { mutableStateOf(existing?.text ?: "") }
    var fontSize by remember { mutableFloatStateOf(existing?.fontSizeSp ?: 24f) }
    var colorArgb by remember { mutableStateOf(existing?.colorArgb ?: defaultColorArgb) }
    var hasHighlight by remember { mutableStateOf(existing?.backgroundColorArgb != null) }
    var isBold by remember { mutableStateOf(existing?.isBold ?: false) }
    var isItalic by remember { mutableStateOf(existing?.isItalic ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dismissKeyboardOnOutsideTouch(),
        title = { Text(if (existing == null) "Add Text Box" else "Edit Text Box") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Text") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Size: ${fontSize.toInt()} pt", style = MaterialTheme.typography.labelMedium)
                Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 14f..56f)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = isBold, onClick = { isBold = !isBold }, label = { Text("Bold") })
                    FilterChip(selected = isItalic, onClick = { isItalic = !isItalic }, label = { Text("Italic") })
                    FilterChip(selected = hasHighlight, onClick = { hasHighlight = !hasHighlight }, label = { Text("Highlight") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InkColorPalette.quickColors.forEach { argb ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(argb.toInt()))
                                .border(
                                    if (argb == colorArgb) 2.5.dp else 1.dp,
                                    if (argb == colorArgb) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    CircleShape
                                )
                                .clickable { colorArgb = argb }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onConfirm(
                    text,
                    fontSize,
                    colorArgb,
                    if (hasHighlight) 0x80FEF08A else null,
                    isBold,
                    isItalic
                )
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun LivePageIndicatorText(
    pageIndexFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    pageCount: Int,
    prefix: String = "",
    separator: String = "/",
    modifier: Modifier = Modifier
) {
    val displayedIndex by pageIndexFlow.collectAsState()
    val shown = if (pageCount == 0) 0 else (displayedIndex + 1).coerceIn(1, pageCount)
    Text(
        "$prefix$shown$separator$pageCount",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
    )
}

package com.noteit.app.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.noteit.app.AppContainer
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.HandwritingCanvas
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.SelectionSet
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.ThemeMode
import com.noteit.app.model.ToolType
import com.noteit.app.ui.theme.NoteItTheme
import com.noteit.app.ui.theme.ThemeTypefaces
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarItem
import com.noteit.app.ui.components.ConfirmDeleteDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SecondaryPaneHost(
    viewModel: EditorViewModel,
    preferences: UserPreferences,
    content: @Composable () -> Unit
) {
    val theme = when (preferences.secondaryDarkMode) {
        true -> ThemeMode.DARK
        false -> ThemeMode.LIGHT
        null -> preferences.themeMode
    }
    key(viewModel) { NoteItTheme(theme, fontThemeMode = preferences.themeMode, content = content) }
}

/**
 * Unified Split-Screen and Floating Popup pane powered directly by the same [EditorViewModel]
 * engine and [SharedEditorResources] cache as the Primary editor.
 *
 * Option A: [enableFrontBuffer] is always false for [EditorPaneRole.SPLIT_SECONDARY] and
 * [EditorPaneRole.POPUP_SECONDARY] so only Primary owns the hardware front-buffered SurfaceView.
 */
@Composable
fun UnifiedSecondaryPane(
    container: AppContainer,
    viewModel: EditorViewModel,
    role: EditorPaneRole,
    isMinimized: Boolean,
    onInteract: () -> Unit = {},
    onTitleClick: () -> Unit = {},
    onSendPageReferenceToPrimary: () -> Unit = {},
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
    val isSplitMode = role == EditorPaneRole.SPLIT_SECONDARY
    val state by key(viewModel) { viewModel.state.collectAsState() }
    val budget by key(viewModel) { viewModel.prefetchBudget.collectAsState() }
    val presets by key(viewModel) { viewModel.penPresets.collectAsState() }
    val secondaryPresets = remember(presets) {
        presets.filter { SecondaryTools.presetTool(it.toolType) != null }
    }
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    // Until the first toggle, preserve the original page appearance.
    val pdfDarkMode = prefs.secondaryDarkMode ?: prefs.pdfDarkMode
    val previewPages = remember(state.pages, prefs.secondaryDarkMode) {
        EditorPanePolicy.secondaryPages(state.pages, prefs.secondaryDarkMode)
    }
    val memoryTrimGen by container.memoryTrimGeneration.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val repo = container.noteRepository

    val pdfText = rememberPdfTextTools(
        container = container,
        key = viewModel,
        pages = state.pages,
        fallback = state.notebook?.pdfFileName,
        onNavigate = viewModel::goToPage
    )
    PdfTextErrorDialog(pdfText)
    LaunchedEffect(state.pages.getOrNull(state.currentPageIndex)?.id) {
        pdfText.onActivePageChanged(state.pages.getOrNull(state.currentPageIndex)?.id)
    }

    var showPalette by remember(viewModel) { mutableStateOf(false) }
    val openPalette = {
        viewModel.dismissPopover()
        showPalette = true
    }
    var showInsertBlockDialog by remember(viewModel) { mutableStateOf(false) }
    var showCustomizeToolbar by remember(viewModel) { mutableStateOf(false) }
    var showAddPage by remember(viewModel) { mutableStateOf(false) }
    var showPageOverview by remember(viewModel) { mutableStateOf(false) }
    var textEditRequest by remember(viewModel) { mutableStateOf<Triple<Float, Float, CanvasTextBox?>?>(null) }
    var editingBlock by remember(viewModel) { mutableStateOf<CanvasBlock?>(null) }
    var confirmClearPage by remember(viewModel) { mutableStateOf(false) }
    var confirmDeleteImage by remember(viewModel) { mutableStateOf(false) }
    var confirmDeleteSelection by remember(viewModel) { mutableStateOf(false) }
    var confirmDeleteBlockId by remember(viewModel) { mutableStateOf<String?>(null) }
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

    var secondaryCapturedRegion by remember(viewModel) { mutableStateOf<CapturedRegion?>(null) }
    var localClearCaptureToken by remember(viewModel) { mutableIntStateOf(0) }
    val effectiveClearCaptureToken = clearCaptureToken + localClearCaptureToken
    LaunchedEffect(clearCaptureToken) {
        secondaryCapturedRegion = null
    }

    val currentPage = state.pages.getOrNull(state.currentPageIndex)
    val dark = if (currentPage?.pdfPageIndex != null) pdfDarkMode
        else prefs.secondaryDarkMode ?: PaperColorPalette.isDarkPaper(currentPage?.paperColorHex ?: "#FFFFFF")
    var pagePress by remember(viewModel, currentPage?.id, state.pageRead) { mutableStateOf<PagePress?>(null) }
    val pageImages = rememberPageImageActions(
        repo = repo,
        page = currentPage,
        ready = state.pageRead == PageRead.READY,
        onInsert = viewModel::insertImage
    )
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
    fun selectTool(tool: ToolType) {
        alignment.cancel()
        viewModel.selectTool(tool)
    }

    val secondaryPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.insertPdfAfterCurrentPage(uri)
        }
    }

    // Popup drag/resize state survives Split <-> Popup toggles while same notebook is open.
    var offsetX by remember(viewModel) { mutableFloatStateOf(40f) }
    var offsetY by remember(viewModel) { mutableFloatStateOf(140f) }
    var popupWidthPx by remember(viewModel) { mutableFloatStateOf(with(density) { 350.dp.toPx() }) }
    var popupHeightPx by remember(viewModel) { mutableFloatStateOf(with(density) { 470.dp.toPx() }) }

    alignment.request?.let { request ->
        HandwritingAlignmentDialog(
            request = request,
            onDismiss = alignment::cancel,
            onReselect = {
                viewModel.setSelection(SelectionSet())
                alignment.reselect()
            }
        ) { updated ->
            viewModel.applyAlignment(request, updated)
        }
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
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }.onFailure {
                    Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
                }
            },
            onCopy = {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("PDF link", url))
                Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                pdfText.pendingExternalUrl = null
            }
        )
    }

    if (showAddPage) {
        AddPageDialog(
            defaultTemplate = prefs.defaultTemplate,
            defaultPaperColorHex = prefs.defaultPaperColorHex,
            pageIndex = state.currentPageIndex,
            onDismiss = { showAddPage = false },
            onInsertPdf = {
                showAddPage = false
                showPageOverview = false
                secondaryPdfPicker.launch(arrayOf("application/pdf"))
            },
            onAdd = { template, color ->
                showAddPage = false
                showPageOverview = false
                viewModel.addPage(template, color)
            }
        )
    }

    if (showPageOverview && !showAddPage) {
        PageOverviewDialog(
            container = container,
            notebookPdfFileName = state.notebook?.pdfFileName,
            pages = previewPages,
            currentPageIndex = state.currentPageIndex,
            onDismiss = { showPageOverview = false },
            onSelectPage = viewModel::goToPage,
            onAddPage = { showAddPage = true },
            onInsertPdf = {
                showPageOverview = false
                secondaryPdfPicker.launch(arrayOf("application/pdf"))
            },
            onDuplicatePage = viewModel::duplicateCurrentPage,
            onDeletePage = viewModel::deletePage,
            onMovePage = viewModel::movePage,
            notebookTitle = state.notebook?.title,
            pdfDarkMode = pdfDarkMode,
            onOpenPdfOutline = if (pdfText.hasPdfPages) {
                { pdfText.openOutline() }
            } else null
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
                    state.notebook?.title?.take(14) ?: "Study Note",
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
            .then(
                if (isDropTargetHighlighted) Modifier.border(3.dp, MaterialTheme.colorScheme.primary)
                else Modifier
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
        isDropTargetHighlighted -> BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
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
                val displayedConfig = alignment.tool(state.toolConfig)
                // Header bar (draggable in popup mode; hidden independently in secondary fullscreen mode)
                if (!state.isFullscreen) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .then(
                                if (!isSplitMode) {
                                    val latestOnInteract by rememberUpdatedState(onInteract)
                                    Modifier.pointerInput(workspaceWidthPx, workspaceHeightPx) {
                                        detectDragGestures { change, drag ->
                                            change.consume()
                                            latestOnInteract()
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .weight(1f, fill = false)
                                .clickable { onInteract(); onTitleClick() }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Text(
                                state.notebook?.title ?: "Study Note",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = if (isSplitMode) 122.dp else 72.dp)
                            )
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = "Switch secondary notebook",
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                IconButton(
                                    enabled = state.currentPageIndex > 0,
                                    onClick = { onInteract(); viewModel.goToPage(state.currentPageIndex - 1) },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Prev", modifier = Modifier.size(15.dp))
                                }
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                                    modifier = Modifier
                                        .clip(MaterialTheme.shapes.extraSmall)
                                        .clickable { onInteract(); showPageOverview = true }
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
                                        LivePageIndicatorText(
                                            pageIndexFlow = viewModel.scrollDisplayPageIndex,
                                            pageCount = state.pages.size,
                                            prefix = "",
                                            separator = "/"
                                        )
                                    }
                                }
                                IconButton(
                                    enabled = state.currentPageIndex < state.pages.lastIndex,
                                    onClick = { onInteract(); viewModel.goToPage(state.currentPageIndex + 1) },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next", modifier = Modifier.size(15.dp))
                                }
                                IconButton(
                                    onClick = { onInteract(); showAddPage = true },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Add page", modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                        IconButton(
                            onClick = { onInteract(); onSendPageReferenceToPrimary() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Link,
                                contentDescription = "Send Page Link to Primary Pane",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                onInteract()
                                scope.launch { container.preferencesRepository.setSecondaryDarkMode(!dark) }
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                if (dark) Icons.Default.LightMode else Icons.Default.DarkMode,
                                if (dark) "Switch secondary pane to light mode" else "Switch secondary pane to dark mode",
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = { onInteract(); showPalette = false; viewModel.toggleFullscreen() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Fullscreen,
                                contentDescription = "Fullscreen secondary pane",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(onClick = { onInteract(); onToggleMode() }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                if (isSplitMode) Icons.Default.OpenInFull else Icons.Default.VerticalSplit,
                                contentDescription = if (isSplitMode) "Float as Popup" else "Dock Split Screen",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        if (!isSplitMode) {
                            IconButton(onClick = onToggleMinimize, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Minimize, contentDescription = "Minimize", modifier = Modifier.size(16.dp))
                            }
                        }
                        IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                        }
                    }

                    // Customizable compact secondary toolbar (split & popup)
                    val displayedTool = displayedConfig.toolType
                    val secondaryToolbarConfig = prefs.secondaryToolbarConfig
                    val visibleItems = secondaryToolbarConfig.visibleItems(ToolbarConfig.SECONDARY_ALLOWED_ITEMS)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        if (secondaryToolbarConfig.showColorPalette) {
                            InkPaletteButton(state.toolConfig.colorArgb) {
                                onInteract()
                                openPalette()
                            }
                        }
                        if (secondaryToolbarConfig.showHandwritingAlignment) {
                            AlignInkButton {
                                onInteract()
                                openAlignment()
                            }
                        }
                        val canUndoNow = state.canUndo && state.pageRead == PageRead.READY
                        val canRedoNow = state.canRedo && state.pageRead == PageRead.READY
                        visibleItems.forEach { item ->
                            when (item) {
                                ToolbarItem.UNDO -> Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(enabled = canUndoNow) {
                                            onInteract()
                                            viewModel.undo()
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Undo,
                                        contentDescription = "Undo",
                                        tint = if (canUndoNow) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                ToolbarItem.REDO -> Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable(enabled = canRedoNow) {
                                            onInteract()
                                            viewModel.redo()
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Redo,
                                        contentDescription = "Redo",
                                        tint = if (canRedoNow) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                ToolbarItem.NOTION_BLOCKS -> Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(
                                            if (state.toolConfig.toolType == ToolType.BLOCK) MaterialTheme.colorScheme.primaryContainer
                                            else Color.Transparent
                                        )
                                        .clickable {
                                            onInteract()
                                            showInsertBlockDialog = true
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = "Insert Block or Template",
                                        tint = if (state.toolConfig.toolType == ToolType.BLOCK) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                else -> {
                                    val slotTool = item.toolType ?: return@forEach
                                    val selected = displayedTool == slotTool
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(MaterialTheme.shapes.small)
                                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                            .clickable {
                                                onInteract()
                                                if (slotTool == ToolType.IMAGE) pageImages.pick(null)
                                                else selectTool(slotTool)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            toolIconFor(slotTool),
                                            contentDescription = slotTool.displayName,
                                            tint = if (slotTool.isDrawingTool && selected) {
                                                Color(state.toolConfig.colorArgb.toInt())
                                            } else if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        PdfOutlineButton(pdfText, compact = true)
                        PdfSearchButton(pdfText, compact = true)

                        if (state.hasClipboard) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .clickable {
                                        onInteract()
                                        viewModel.pasteClipboard()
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

                        if (secondaryToolbarConfig.showSavedPresets && secondaryPresets.isNotEmpty()) {
                            VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))
                            secondaryPresets.forEach { preset ->
                                val isActive = preset.toolType == state.toolConfig.toolType.name &&
                                    preset.colorArgb == state.toolConfig.colorArgb &&
                                    abs(preset.strokeWidth - state.toolConfig.strokeWidth) < 0.4f
                                PresetBadge(
                                    preset = preset,
                                    isActive = isActive,
                                    isDragging = false,
                                    modifier = Modifier.clickable {
                                        onInteract()
                                        viewModel.applyPreset(preset)
                                    }
                                )
                            }
                        }

                        val selBlk = state.selectedBlockId?.let { id ->
                            state.currentContent.blocks.firstOrNull { it.id == id }
                        }
                        if (selBlk != null) {
                            VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))
                            IconButton(
                                onClick = { onInteract(); onMirrorBlockToPrimary(selBlk) },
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

                        VerticalDivider(modifier = Modifier.height(22.dp).padding(horizontal = 3.dp))
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable {
                                    onInteract()
                                    showCustomizeToolbar = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = "Customize secondary toolbar",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                // Unified live handwriting canvas (enableFrontBuffer = false under Option A).
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(PaperColorPalette.NOTEBOOK_CANVAS_BG_ARGB))
                ) {
                    HandwritingCanvas(
                        modifier = Modifier.fillMaxSize(),
                        currentPageIndex = state.currentPageIndex,
                        pageJumpToken = state.pageJumpToken,
                        resetZoomTrigger = state.resetZoomTrigger,
                        sessionKey = viewModel.notebookId,
                        initialZoomPercent = state.zoomPercent,
                        memoryTrimGeneration = memoryTrimGen,
                        onScrollPageHint = viewModel::onScrollPageHint,
                        registerCacheInvalidator = viewModel::registerCacheInvalidator,
                        pageAt = rememberPageLookup(
                            container = container,
                            pdfName = state.notebook?.pdfFileName,
                            pages = previewPages,
                            index = state.currentPageIndex,
                            targetWidth = budget.pdfRenderWidthPx,
                            prefetchVersion = 0L,
                            prefetchRadius = budget.pdfBitmapRadius,
                            previewAhead = budget.pdfPreviewAhead,
                            previewBehind = budget.pdfPreviewBehind,
                            previewWidth = budget.pdfPreviewWidthPx,
                            scrollPageIndexFlow = viewModel.scrollDisplayPageIndex,
                            rasterAt = viewModel::pageRasterOrSchedule,
                            content = viewModel::pageContentOrSchedule
                        ),
                        onFocusPage = viewModel::focusPage,
                        imageDir = viewModel.imageDir,
                        content = state.currentContent,
                        contentVersion = state.contentVersion,
                        discardPendingStrokesToken = state.discardPendingStrokesToken,
                        toolConfig = displayedConfig,
                        selection = state.activeSelection,
                        selectedBlockId = state.selectedBlockId,
                        selectedImageId = state.selectedImageId,
                        enableFrontBuffer = EditorPanePolicy.enableFrontBuffer(role),
                        onPaneInteraction = onInteract,
                        pageTileCache = container.pageTileCache,
                        showTileGridOverlay = prefs.showTileGridOverlay,
                        pdfDarkMode = pdfDarkMode,
                        themeFontTag = ThemeTypefaces.fontTagFor(prefs.themeMode),
                        pdfTextOverlay = pdfText.overlay,
                        onPdfPageTap = { pageId, nx, ny ->
                            pdfText.handlePageTap(pageId, nx, ny, state.currentPageIndex)
                        },
                        onPdfSelectionHandleDrag = pdfText::onHandleDrag,
                        onPdfLongPressDrag = pdfText::onLongPressDrag,
                        onPdfSelectionDragStateChanged = pdfText::onDragStateChanged,
                        onPdfSelectionDismiss = pdfText::clearSelection,
                        onPdfSelectionAnchorChanged = { pdfText.selectionAnchorRect = it },
                        onContentMutated = viewModel::onContentMutated,
                        onStrokesCommittedToPage = viewModel::onStrokesCommittedToPage,
                        onSelectionChanged = viewModel::setSelection,
                        onAlignmentLasso = if (alignment.selecting) alignment::capture else null,
                        onPageHold = if (state.pageRead == PageRead.READY && !alignment.selecting) {
                            { press ->
                                if (press.selection(state.currentContent, state.activeSelection).isEmpty) {
                                    pdfText.hold(press) { pagePress = press }
                                } else {
                                    pdfText.clearSelection()
                                    pagePress = press
                                }
                            }
                        } else null,
                        onRequestTextInput = { px, py, existing ->
                            textEditRequest = Triple(px, py, existing)
                        },
                        onZoomChanged = { pct ->
                            viewModel.setZoomPercent(pct)
                            zoomResizeToken++
                        },
                        onBlockSelected = viewModel::selectBlock,
                        onImageSelected = viewModel::selectImage,
                        onRequestEditBlock = { editingBlock = it },
                        onToggleBlockTab = viewModel::switchBlockTab,
                        onToggleBlockExpand = viewModel::toggleBlockExpanded,
                        onReferenceLinkClicked = onReferenceLinkClicked,
                        onPullAddPage = { template, color -> viewModel.addPage(template, color) },
                        onMoveSelectionToPage = viewModel::moveSelectionToPage,
                        onMoveBlockToPage = viewModel::moveBlockToPage,
                        onMoveImageToPage = viewModel::moveImageToPage,
                        clearCaptureToken = effectiveClearCaptureToken,
                        onCapturedRegionChanged = { secondaryCapturedRegion = it },
                        onCaptureDragStart = onCaptureDragStart,
                        onCaptureDragMove = onCaptureDragMove,
                        onCaptureDragEnd = onCaptureDragEnd,
                        onCaptureDragCancel = onCaptureDragCancel
                    )

                    PageScrubberOverlay(
                        currentPageIndex = state.currentPageIndex,
                        pageCount = state.pages.size,
                        direction = state.toolConfig.pageScrollDirection,
                        onJumpToPage = { idx -> onInteract(); viewModel.goToPage(idx) },
                        avoidPopupResizeCorners = !isSplitMode,
                        modifier = Modifier.zIndex(15f)
                    )

                    if (alignment.selecting && currentPage != null) {
                        AlignmentLassoHint(
                            alignment,
                            currentPage,
                            state.currentContent,
                            state.contentVersion,
                            Modifier.align(Alignment.BottomCenter)
                        )
                    }
                    if (currentPage != null) pagePress?.let { press ->
                        PageContextMenu(
                            container,
                            press,
                            currentPage,
                            state.currentContent,
                            state.activeSelection,
                            onDismiss = { pagePress = null },
                            onText = { x, y, box -> textEditRequest = Triple(x, y, box) },
                            images = pageImages,
                            onChange = viewModel::applyPageAction
                        )
                    }
                    PdfSelectionContextMenu(
                        tools = pdfText,
                        currentPageId = currentPage?.id,
                        onHighlight = { selected, colorArgb ->
                            if (state.pages.getOrNull(state.currentPageIndex)?.id == selected.page.id &&
                                state.pageRead == PageRead.READY
                            ) {
                                viewModel.onContentMutated(
                                    state.currentContent,
                                    selected.highlight(state.currentContent, colorArgb)
                                )
                            }
                        },
                        onUnderline = { selected, colorArgb ->
                            if (state.pages.getOrNull(state.currentPageIndex)?.id == selected.page.id &&
                                state.pageRead == PageRead.READY
                            ) {
                                viewModel.onContentMutated(
                                    state.currentContent,
                                    selected.underline(state.currentContent, colorArgb)
                                )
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
                            .padding(bottom = 52.dp)
                            .zIndex(28f)
                    )
                    PageReadOverlay(state.pageRead, viewModel::retryPageRead)

                    if (state.isFullscreen) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .zIndex(35f)
                                .clickable { onInteract(); viewModel.toggleFullscreen() }
                        ) {
                            Icon(
                                Icons.Default.FullscreenExit,
                                contentDescription = "Exit Fullscreen",
                                modifier = Modifier.padding(8.dp).size(18.dp)
                            )
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showZoomPill && !alignment.selecting && secondaryCapturedRegion == null &&
                            state.activeSelection.isEmpty && state.selectedBlockId == null && state.selectedImageId == null,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(250)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 10.dp)
                            .zIndex(20f)
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                            shadowElevation = 6.dp,
                            modifier = Modifier.clickable(enabled = state.zoomPercent != 100) {
                                onInteract()
                                viewModel.resetZoom()
                            }
                        ) {
                            Text(
                                "${state.zoomPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    if (showPalette) {
                        InkPalettePicker(
                            initialColor = state.toolConfig.colorArgb,
                            savedColors = prefs.savedInkColors,
                            onSetSaved = { color, saved ->
                                scope.launch { container.preferencesRepository.setInkColorSaved(color, saved) }
                            },
                            onApply = viewModel::setInkColor,
                            onDismiss = { showPalette = false }
                        )
                    }

                    state.openPopoverTool?.let { popTool ->
                        ToolSettingsPopover(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp),
                            tool = popTool,
                            config = state.toolConfig,
                            onDismiss = viewModel::dismissPopover,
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
                            onClearPage = {
                                if (!state.currentContent.isEmpty) {
                                    confirmClearPage = true
                                }
                                viewModel.dismissPopover()
                            },
                            onSetShapeType = viewModel::setShapeType,
                            onSetShapeFill = viewModel::setShapeFill,
                            onSetShapeDashed = viewModel::setShapeDashed
                        )
                    }

                    val selectedBlk = state.selectedBlockId?.let { id ->
                        state.currentContent.blocks.firstOrNull { it.id == id }
                    }
                    if (selectedBlk != null && secondaryCapturedRegion == null && state.activeSelection.isEmpty) {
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
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                TextButton(onClick = { editingBlock = selectedBlk }) {
                                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("Edit", style = MaterialTheme.typography.labelSmall)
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
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(Color(nc.lightBgArgb))
                                            .border(
                                                width = if (isSel) 2.dp else 1.dp,
                                                color = Color(nc.accentArgb),
                                                shape = CircleShape
                                            )
                                            .clickable { viewModel.recolorBlock(selectedBlk.id, nc) }
                                    )
                                }
                                IconButton(
                                    onClick = { onMirrorBlockToPrimary(selectedBlk) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Default.SyncAlt,
                                        contentDescription = "Mirror block to primary pane",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.duplicateBlock(selectedBlk.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate block", modifier = Modifier.size(15.dp))
                                }
                                IconButton(
                                    onClick = { confirmDeleteBlockId = selectedBlk.id },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete block", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    } else if (state.selectedImageId != null && secondaryCapturedRegion == null && state.activeSelection.isEmpty) {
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
                                TextButton(onClick = viewModel::copySelectedImage) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("Copy", style = MaterialTheme.typography.labelSmall)
                                }
                                TextButton(onClick = viewModel::duplicateSelectedImage) {
                                    Text("Dup", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(
                                    onClick = { confirmDeleteImage = true },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete image", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                                }
                                IconButton(
                                    onClick = { viewModel.selectImage(null) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Done", modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    } else if (!state.activeSelection.isEmpty && secondaryCapturedRegion == null) {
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
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                if (state.activeSelection.strokeIds.isNotEmpty()) {
                                    AlignInkButton(::openAlignment)
                                }
                                Text(
                                    "${state.activeSelection.totalCount} sel",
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
                                            .clickable { viewModel.recolorSelection(c) }
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::copySelection,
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
                                        viewModel.insertCapturedImage(cap, statusLabel = "Inserted captured image")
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
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 44.dp, bottom = 36.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                        .pointerInput(minWidthPx, maxWidthPx, workspaceWidthPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val curX = if (workspaceWidthPx > 0f) offsetX.coerceIn(0f, (workspaceWidthPx - popupWidthPx).coerceAtLeast(0f)) else offsetX
                                val limit = if (workspaceWidthPx > 0f) (workspaceWidthPx - curX).coerceAtLeast(minWidthPx) else maxWidthPx
                                popupWidthPx = (popupWidthPx + drag.x).coerceIn(minWidthPx, minOf(maxWidthPx, limit))
                            }
                        }
                )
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
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 36.dp)
                        .height(12.dp)
                        .fillMaxWidth()
                        .pointerInput(minHeightPx, maxHeightPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val curY = if (workspaceHeightPx > 0f) offsetY.coerceIn(0f, (workspaceHeightPx - popupHeightPx).coerceAtLeast(0f)) else offsetY
                                val limit = if (workspaceHeightPx > 0f) (workspaceHeightPx - curY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limit))
                            }
                        }
                )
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
                                val curY = if (workspaceHeightPx > 0f) offsetY.coerceIn(0f, (workspaceHeightPx - popupHeightPx).coerceAtLeast(0f)) else offsetY
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - curY).coerceAtLeast(minHeightPx) else maxHeightPx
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
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(36.dp)
                        .pointerInput(minWidthPx, maxWidthPx, minHeightPx, maxHeightPx, workspaceWidthPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val curX = if (workspaceWidthPx > 0f) offsetX.coerceIn(0f, (workspaceWidthPx - popupWidthPx).coerceAtLeast(0f)) else offsetX
                                val curY = if (workspaceHeightPx > 0f) offsetY.coerceIn(0f, (workspaceHeightPx - popupHeightPx).coerceAtLeast(0f)) else offsetY
                                val limitW = if (workspaceWidthPx > 0f) (workspaceWidthPx - curX).coerceAtLeast(minWidthPx) else maxWidthPx
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - curY).coerceAtLeast(minHeightPx) else maxHeightPx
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

    if (showCustomizeToolbar) {
        val secondaryPresetIds = secondaryPresets.map { it.id }.toSet()
        ToolbarCustomizationDialog(
            title = "Customize Secondary Toolbar",
            showDockPosition = false,
            allowedItems = ToolbarConfig.SECONDARY_ALLOWED_ITEMS,
            showQuickColorsOption = false,
            showQuickThicknessesOption = false,
            toolbarConfig = prefs.secondaryToolbarConfig,
            presets = secondaryPresets,
            onUpdateConfig = { updated ->
                scope.launch { container.preferencesRepository.setSecondaryToolbarConfig(updated) }
            },
            onResetConfig = {
                scope.launch { container.preferencesRepository.setSecondaryToolbarConfig(ToolbarConfig.secondaryDefault()) }
            },
            onReorderPresets = { reorderedSecondaryIds ->
                val queue = ArrayDeque(reorderedSecondaryIds)
                val mergedIds = presets.map { preset ->
                    if (preset.id in secondaryPresetIds && queue.isNotEmpty()) queue.removeFirst()
                    else preset.id
                }
                viewModel.reorderPresets(mergedIds)
            },
            onDeletePreset = viewModel::deletePreset,
            onDismiss = { showCustomizeToolbar = false }
        )
    }

    if (showInsertBlockDialog) {
        InsertBlockAndTemplateDialog(
            onDismiss = { showInsertBlockDialog = false },
            onInsertBlock = { type, color, cols, prefix ->
                viewModel.insertBlock(type, color, columnCount = cols, prefix = prefix)
            },
            onApplyTemplateToCurrentPage = viewModel::applyNotionTemplateToCurrentPage,
            onNewPageFromTemplate = viewModel::addPageFromNotionTemplate
        )
    }

    textEditRequest?.let { (tx, ty, existing) ->
        TextBoxEditorDialog(
            existing = existing,
            defaultColorArgb = state.toolConfig.colorArgb,
            onDismiss = { textEditRequest = null },
            onConfirm = { text, fontSize, colorArgb, bgArgb, bold, italic ->
                viewModel.upsertTextBox(
                    existingId = existing?.id,
                    x = tx,
                    y = ty,
                    text = text,
                    fontSizeSp = fontSize,
                    colorArgb = colorArgb,
                    backgroundColorArgb = bgArgb,
                    isBold = bold,
                    isItalic = italic
                )
                textEditRequest = null
            }
        )
    }

    editingBlock?.let { blk ->
        BlockEditorDialog(
            block = blk,
            onDismiss = { editingBlock = null },
            onSave = viewModel::updateBlock,
            onDuplicate = viewModel::duplicateBlock,
            onDelete = viewModel::deleteBlock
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

    confirmDeleteBlockId?.let { targetId ->
        ConfirmDeleteDialog(
            title = "Delete Block?",
            message = "Delete this block from the page?",
            onConfirm = {
                viewModel.deleteBlock(targetId)
                confirmDeleteBlockId = null
            },
            onDismiss = { confirmDeleteBlockId = null }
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
}

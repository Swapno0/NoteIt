package com.noteit.app.documents

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Toc
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MenuOpen
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.noteit.app.pdf.BatchFileExporter
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.ui.components.SyncStatusDot
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.LocalDocumentTheme
import kotlinx.coroutines.launch

internal data class ActiveEditorArgs(
    val isWide: Boolean,
    val tabsState: DocumentTabsState,
    val documentsById: Map<String, DocumentSummary>,
    val foldersById: Map<String, DocumentFolder>,
    val docIndex: DocumentIndexSnapshot,
    val onOpenSidebarDrawer: () -> Unit,
    val paletteRequest: Pair<DocumentPaneSlot, String>?,
    val helpRequest: Boolean,
    val jumpToHeadingRequest: Pair<DocumentPaneSlot, String>?
)

internal data class PaneHostArgs(
    val slot: DocumentPaneSlot,
    val isWide: Boolean,
    val isSplitOpen: Boolean,
    val isFocusedPane: Boolean,
    val documentsById: Map<String, DocumentSummary>,
    val foldersById: Map<String, DocumentFolder>,
    val docIndex: DocumentIndexSnapshot,
    val autoCorrectEnabled: Boolean,
    val onOpenSidebarDrawer: () -> Unit,
    val paletteRequest: String?,
    val helpRequest: Boolean,
    val jumpToHeadingBlockId: String?
)

@Composable
internal fun DocumentActiveEditorArea(
    ws: DocumentsWorkspaceViewModel,
    isWide: Boolean,
    tabsState: DocumentTabsState,
    documentsById: Map<String, DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    docIndex: DocumentIndexSnapshot,
    onOpenSidebarDrawer: () -> Unit,
    onOpenTabPicker: () -> Unit,
    onOpenQuickSwitcher: () -> Unit,
    onOpenOutline: (DocumentPaneSlot) -> Unit,
    onOpenLocalGraph: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onMoveDocument: (DocumentSummary) -> Unit,
    onDuplicateDocument: (String) -> Unit,
    onShareMarkdown: (String) -> Unit,
    onSaveAsMarkdown: (String, String) -> Unit,
    onSharePdf: (String) -> Unit,
    onSaveAsPdf: (String, String) -> Unit,
    onTrashDocument: (DocumentSummary) -> Unit,
    onOpenPalette: (DocumentPaneSlot, String) -> Unit,
    onOpenHelp: () -> Unit,
    paletteRequest: Pair<DocumentPaneSlot, String>?,
    onPaletteHandled: () -> Unit,
    helpRequest: Boolean,
    onHelpHandled: () -> Unit,
    jumpToHeadingRequest: Pair<DocumentPaneSlot, String>?,
    onJumpToHeadingHandled: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val autoCorrectEnabled by ws.documentAutoCorrectEnabled.collectAsState()
    val density = LocalDensity.current

    val paneContents = remember(ws) { mutableMapOf<DocumentViewModel, @Composable (PaneHostArgs) -> Unit>() }
    fun paneContentFor(vm: DocumentViewModel): @Composable (PaneHostArgs) -> Unit =
        paneContents.getOrPut(vm) {
            movableContentOf { args ->
                DocumentPaneHost(
                    ws = ws,
                    vm = vm,
                    slot = args.slot,
                    isWide = args.isWide,
                    isSplitOpen = args.isSplitOpen,
                    isFocusedPane = args.isFocusedPane,
                    documentsById = args.documentsById,
                    foldersById = args.foldersById,
                    docIndex = args.docIndex,
                    autoCorrectEnabled = args.autoCorrectEnabled,
                    onOpenSidebarDrawer = args.onOpenSidebarDrawer,
                    onOpenQuickSwitcher = onOpenQuickSwitcher,
                    onOpenOutline = { onOpenOutline(args.slot) },
                    onOpenLocalGraph = onOpenLocalGraph,
                    onToggleFavorite = onToggleFavorite,
                    onMoveDocument = onMoveDocument,
                    onDuplicateDocument = onDuplicateDocument,
                    onShareMarkdown = onShareMarkdown,
                    onSaveAsMarkdown = onSaveAsMarkdown,
                    onSharePdf = onSharePdf,
                    onSaveAsPdf = onSaveAsPdf,
                    onTrashDocument = onTrashDocument,
                    onOpenPalette = { onOpenPalette(args.slot, it) },
                    onOpenHelp = onOpenHelp,
                    paletteRequest = args.paletteRequest,
                    onPaletteHandled = onPaletteHandled,
                    helpRequest = args.helpRequest,
                    onHelpHandled = onHelpHandled,
                    jumpToHeadingBlockId = args.jumpToHeadingBlockId,
                    onJumpToHeadingHandled = onJumpToHeadingHandled,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

    Column(Modifier.fillMaxSize().background(docTheme.editorCanvas)) {
        if (tabsState.tabs.isNotEmpty()) {
            DocumentTabBar(
                tabs = tabsState.tabs,
                activeDocId = ws.focusedDocId ?: tabsState.activeDocId,
                secondaryOpenDocId = ws.secondaryVisibleDocId,
                documentsById = documentsById,
                onSelectTab = { ws.openDocument(it) },
                onCloseTab = { ws.closeTab(it) },
                onOpenTabPicker = onOpenTabPicker,
                onReorderTab = ws.tabsManager::reorderTab
            )
        }

        if (!ws.isSplitOpen) {
            val primaryVm = ws.vmFor(DocumentPaneSlot.PRIMARY)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                paneContentFor(primaryVm)(
                    PaneHostArgs(
                        slot = DocumentPaneSlot.PRIMARY,
                        isWide = isWide,
                        isSplitOpen = false,
                        isFocusedPane = true,
                        documentsById = documentsById,
                        foldersById = foldersById,
                        docIndex = docIndex,
                        autoCorrectEnabled = autoCorrectEnabled,
                        onOpenSidebarDrawer = onOpenSidebarDrawer,
                        paletteRequest = paletteRequest?.takeIf { it.first == DocumentPaneSlot.PRIMARY }?.second,
                        helpRequest = helpRequest,
                        jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == DocumentPaneSlot.PRIMARY }?.second
                    )
                )
            }
        } else {
            val firstSlot = if (ws.panesSwapped) DocumentPaneSlot.SECONDARY else DocumentPaneSlot.PRIMARY
            val secondSlot = if (ws.panesSwapped) DocumentPaneSlot.PRIMARY else DocumentPaneSlot.SECONDARY
            val firstVm = ws.vmFor(firstSlot)
            val secondVm = ws.vmFor(secondSlot)
            val ratio = ws.splitRatio.coerceIn(0.28f, 0.72f)
            val firstArgs = PaneHostArgs(
                slot = firstSlot,
                isWide = isWide,
                isSplitOpen = true,
                isFocusedPane = ws.activePane == firstSlot,
                documentsById = documentsById,
                foldersById = foldersById,
                docIndex = docIndex,
                autoCorrectEnabled = autoCorrectEnabled,
                onOpenSidebarDrawer = onOpenSidebarDrawer,
                paletteRequest = paletteRequest?.takeIf { it.first == firstSlot }?.second,
                helpRequest = helpRequest && ws.activePane == firstSlot,
                jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == firstSlot }?.second
            )
            val secondArgs = PaneHostArgs(
                slot = secondSlot,
                isWide = isWide,
                isSplitOpen = true,
                isFocusedPane = ws.activePane == secondSlot,
                documentsById = documentsById,
                foldersById = foldersById,
                docIndex = docIndex,
                autoCorrectEnabled = autoCorrectEnabled,
                onOpenSidebarDrawer = onOpenSidebarDrawer,
                paletteRequest = paletteRequest?.takeIf { it.first == secondSlot }?.second,
                helpRequest = helpRequest && ws.activePane == secondSlot,
                jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == secondSlot }?.second
            )

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (isWide) {
                    val totalPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(ratio).fillMaxHeight()) {
                            paneContentFor(firstVm)(firstArgs)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .width(10.dp)
                                .fillMaxHeight()
                                .background(docTheme.railBackground)
                                .pointerInput(Unit) {
                                    detectTapGestures(onDoubleTap = { ws.updateSplitRatio(0.5f) })
                                }
                                .pointerInput(totalPx) {
                                    detectHorizontalDragGestures { change, dragAmount ->
                                        change.consume()
                                        ws.updateSplitRatio(ws.splitRatio + dragAmount / totalPx)
                                    }
                                }
                        ) {
                            Box(Modifier.width(2.dp).height(44.dp).clip(CircleShape).background(docTheme.hairlineBorder))
                        }
                        Box(Modifier.weight(1f - ratio).fillMaxHeight()) {
                            paneContentFor(secondVm)(secondArgs)
                        }
                    }
                } else {
                    val totalPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(ratio).fillMaxWidth()) {
                            paneContentFor(firstVm)(firstArgs)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(10.dp)
                                .fillMaxWidth()
                                .background(docTheme.railBackground)
                                .pointerInput(Unit) {
                                    detectTapGestures(onDoubleTap = { ws.updateSplitRatio(0.5f) })
                                }
                                .pointerInput(totalPx) {
                                    detectVerticalDragGestures { change, dragAmount ->
                                        change.consume()
                                        ws.updateSplitRatio(ws.splitRatio + dragAmount / totalPx)
                                    }
                                }
                        ) {
                            Box(Modifier.height(2.dp).width(44.dp).clip(CircleShape).background(docTheme.hairlineBorder))
                        }
                        Box(Modifier.weight(1f - ratio).fillMaxWidth()) {
                            paneContentFor(secondVm)(secondArgs)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DocumentPaneHost(
    ws: DocumentsWorkspaceViewModel,
    vm: DocumentViewModel,
    slot: DocumentPaneSlot,
    isWide: Boolean,
    isSplitOpen: Boolean,
    isFocusedPane: Boolean,
    documentsById: Map<String, DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    docIndex: DocumentIndexSnapshot,
    autoCorrectEnabled: Boolean,
    onOpenSidebarDrawer: () -> Unit,
    onOpenQuickSwitcher: () -> Unit,
    onOpenOutline: () -> Unit,
    onOpenLocalGraph: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onMoveDocument: (DocumentSummary) -> Unit,
    onDuplicateDocument: (String) -> Unit,
    onShareMarkdown: (String) -> Unit,
    onSaveAsMarkdown: (String, String) -> Unit,
    onSharePdf: (String) -> Unit,
    onSaveAsPdf: (String, String) -> Unit,
    onTrashDocument: (DocumentSummary) -> Unit,
    onOpenPalette: (String) -> Unit,
    onOpenHelp: () -> Unit,
    paletteRequest: String?,
    onPaletteHandled: () -> Unit,
    helpRequest: Boolean,
    onHelpHandled: () -> Unit,
    jumpToHeadingBlockId: String?,
    onJumpToHeadingHandled: () -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val doc = vm.document
    val docSummary = doc?.id?.let { documentsById[it] }
    var moreMenuOpen by remember(vm) { mutableStateOf(false) }
    var isReaderMode by remember(vm) { mutableStateOf(false) }
    var findBarOpen by remember(vm, doc?.id) { mutableStateOf(false) }
    var propertiesRequest by remember(vm) { mutableIntStateOf(0) }

    val breadcrumb = remember(doc?.folderId, doc?.title, foldersById) {
        val folderPath = doc?.folderId
            ?.let { DocumentFolderLogic.breadcrumbs(it, foldersById) }
            .orEmpty()
            .joinToString(" / ") { it.name }
        val title = doc?.title?.ifBlank { "Untitled document" } ?: "Document"
        if (folderPath.isNotEmpty()) "$folderPath / $title" else title
    }

    Column(
        modifier = modifier
            .background(docTheme.editorCanvas)
            .clickable(enabled = isSplitOpen && !isFocusedPane) { ws.focusPane(slot) }
    ) {
        if (isSplitOpen) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(if (isFocusedPane) docTheme.linkColor else Color.Transparent)
            )
        }

        // Document Breadcrumb Header Bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .background(docTheme.editorCanvas)
                .padding(horizontal = 4.dp)
        ) {
            if (!isWide && slot == DocumentPaneSlot.PRIMARY) {
                IconButton(onClick = onOpenSidebarDrawer, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Menu, "Documents sidebar", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
            }
            if (!isSplitOpen) {
                IconButton(
                    enabled = ws.canGoBack,
                    onClick = ws::goBack,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        "Previous document",
                        tint = if (ws.canGoBack) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f),
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    enabled = ws.canGoForward,
                    onClick = ws::goForward,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        "Next document",
                        tint = if (ws.canGoForward) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Text(
                text = breadcrumb,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = docTheme.chromeFontFamily,
                    fontWeight = if (isSplitOpen && isFocusedPane) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = if (isSplitOpen && isFocusedPane) docTheme.bodyTextColor else docTheme.mutedTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable { if (isSplitOpen) ws.focusPane(slot) }
                    .padding(horizontal = 8.dp)
            )
            if (doc != null) {
                if (!isReaderMode) {
                    IconButton(onClick = { ws.focusPane(slot); findBarOpen = !findBarOpen }, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Find and replace",
                            tint = if (findBarOpen) docTheme.linkColor else docTheme.mutedTextColor,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                IconButton(onClick = { ws.focusPane(slot); onOpenOutline() }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Default.Toc,
                        contentDescription = "Outline",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier.size(17.dp)
                    )
                }
                IconButton(
                    onClick = {
                        ws.focusPane(slot)
                        isReaderMode = !isReaderMode
                        if (isReaderMode) findBarOpen = false
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = if (isReaderMode) Icons.Default.Edit else Icons.Default.Visibility,
                        contentDescription = if (isReaderMode) "Switch to edit mode" else "Switch to reader mode",
                        tint = if (isReaderMode) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(17.dp)
                    )
                }
                if (!isSplitOpen) {
                    IconButton(onClick = ws::toggleSplitPane, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.VerticalSplit,
                            contentDescription = "Open split pane",
                            tint = docTheme.mutedTextColor,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                } else {
                    IconButton(onClick = ws::swapSplitPanes, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Default.SwapHoriz,
                            contentDescription = "Swap panes",
                            tint = docTheme.mutedTextColor,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    IconButton(onClick = { ws.closeSplitPane(slot) }, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close pane",
                            tint = docTheme.mutedTextColor,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                IconButton(onClick = { onToggleFavorite(doc.id) }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = if (doc.favorite) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = if (doc.favorite) "Remove from favorites" else "Add to favorites",
                        tint = if (doc.favorite) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Box {
                IconButton(
                    enabled = doc != null,
                    onClick = { ws.focusPane(slot); moreMenuOpen = true },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Default.MoreHoriz, "Document options", tint = docTheme.mutedTextColor, modifier = Modifier.size(17.dp))
                }
                DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                    val current = doc ?: return@DropdownMenu
                    DropdownMenuItem(
                        text = { Text("Quick Switcher") },
                        leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                        onClick = { moreMenuOpen = false; onOpenQuickSwitcher() }
                    )
                    DropdownMenuItem(
                        text = { Text("Local Graph") },
                        leadingIcon = { Icon(Icons.Outlined.Hub, null, modifier = Modifier.size(18.dp)) },
                        onClick = { moreMenuOpen = false; onOpenLocalGraph(current.id) }
                    )
                    DropdownMenuItem(
                        text = { Text(if (isSplitOpen) "Close this pane" else "Open split pane") },
                        leadingIcon = { Icon(Icons.Outlined.VerticalSplit, null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            moreMenuOpen = false
                            if (isSplitOpen) ws.closeSplitPane(slot) else ws.toggleSplitPane()
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Share Markdown") },
                        leadingIcon = { Icon(Icons.Outlined.Share, null, modifier = Modifier.size(18.dp)) },
                        onClick = { moreMenuOpen = false; onShareMarkdown(current.id) }
                    )
                    DropdownMenuItem(
                        text = { Text("Save as Markdown") },
                        onClick = { moreMenuOpen = false; onSaveAsMarkdown(current.id, current.title) }
                    )
                    DropdownMenuItem(
                        text = { Text("Share PDF") },
                        leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.size(18.dp)) },
                        onClick = { moreMenuOpen = false; onSharePdf(current.id) }
                    )
                    DropdownMenuItem(
                        text = { Text("Save as PDF") },
                        onClick = { moreMenuOpen = false; onSaveAsPdf(current.id, current.title) }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Move to folder") },
                        onClick = {
                            moreMenuOpen = false
                            onMoveDocument(docSummary ?: DocumentSummary(current.id, current.title, current.revision, current.deleted, current.folderId, current.coverColor, current.updatedAt, favorite = current.favorite))
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        onClick = { moreMenuOpen = false; onDuplicateDocument(current.id) }
                    )
                    DropdownMenuItem(
                        text = { Text("Cover color") },
                        onClick = { moreMenuOpen = false; onOpenPalette("cover") }
                    )
                    DropdownMenuItem(
                        text = { Text("Page background") },
                        onClick = { moreMenuOpen = false; onOpenPalette("page") }
                    )
                    DropdownMenuItem(
                        text = { Text("Properties") },
                        onClick = { moreMenuOpen = false; isReaderMode = false; propertiesRequest++ }
                    )
                    DropdownMenuItem(
                        text = { Text("Autocorrect") },
                        trailingIcon = {
                            Text(
                                text = if (autoCorrectEnabled) "On" else "Off",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (autoCorrectEnabled) docTheme.linkColor else docTheme.mutedTextColor
                            )
                        },
                        onClick = { moreMenuOpen = false; ws.setDocumentAutoCorrect(!autoCorrectEnabled) }
                    )
                    DropdownMenuItem(
                        text = { Text("Writing shortcuts") },
                        onClick = { moreMenuOpen = false; onOpenHelp() }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Move to Trash", color = docTheme.dangerColor) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = docTheme.dangerColor, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            moreMenuOpen = false
                            onTrashDocument(docSummary ?: DocumentSummary(current.id, current.title, current.revision, current.deleted, current.folderId, current.coverColor, current.updatedAt, favorite = current.favorite))
                        }
                    )
                }
            }
        }
        HorizontalDivider(color = docTheme.hairlineBorder)

        val currentDocId = doc?.id
        val backlinks = remember(docIndex, currentDocId) {
            if (currentDocId != null) docIndex.backlinksFor(currentDocId) else emptyList()
        }
        val outgoingLinks = remember(docIndex, currentDocId) {
            if (currentDocId != null) docIndex.outgoingFor(currentDocId) else emptyList()
        }

        DocumentEditorBody(
            vm = vm,
            paletteRequest = paletteRequest,
            onPaletteHandled = onPaletteHandled,
            helpRequest = helpRequest,
            onHelpHandled = onHelpHandled,
            isReaderMode = isReaderMode,
            findBarOpen = findBarOpen,
            onToggleFindBar = { if (!isReaderMode) findBarOpen = !findBarOpen },
            onCloseFindBar = { findBarOpen = false },
            propertiesRequest = propertiesRequest,
            onPropertiesRequestHandled = { propertiesRequest = 0 },
            jumpToHeadingBlockId = jumpToHeadingBlockId,
            onJumpToHeadingHandled = onJumpToHeadingHandled,
            documentsById = documentsById,
            backlinks = backlinks,
            outgoingLinks = outgoingLinks,
            onOpenLinkedDoc = { targetId ->
                ws.openDocument(targetId, targetPane = slot)
            },
            onOpenLinkedDocInSplit = { targetId ->
                ws.openInSplitPane(targetId)
            },
            onCreateLinkedDoc = { title, onCreated ->
                ws.createDocument(folderId = doc?.folderId, title = title, openAfter = false, onCreated = onCreated)
            },
            onOpenQuickSwitcher = onOpenQuickSwitcher,
            onPaneFocused = { if (isSplitOpen) ws.focusPane(slot) },
            autoCorrectEnabled = autoCorrectEnabled,
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
    }
}

@Composable
internal fun DocumentsLaunchPane(
    ws: DocumentsWorkspaceViewModel,
    activeDocs: List<DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    openTabCount: Int,
    onOpenDocument: (String) -> Unit,
    onResumeTabs: () -> Unit,
    onCreateDocument: () -> Unit,
    onImportMarkdown: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val recent = remember(activeDocs) { activeDocs.sortedByDescending { it.updatedAt }.take(8) }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(docTheme.editorCanvas)
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(24.dp))
            Text(
                "Documents",
                style = MaterialTheme.typography.headlineLarge.copy(fontFamily = docTheme.editorFontFamily),
                color = docTheme.headingPrimaryColor
            )
            Text(
                "Typed notes with separate tabs, folders, favorites, and trash. Select a document from the sidebar or start a new one.",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onCreateDocument) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Document")
                }
                FilledTonalButton(onClick = onImportMarkdown) {
                    Icon(Icons.Outlined.FileUpload, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import .md")
                }
                if (openTabCount > 0) {
                    OutlinedButton(onClick = onResumeTabs) {
                        Text("Resume Tabs ($openTabCount)")
                    }
                }
            }
            if (recent.isNotEmpty()) {
                HorizontalDivider(color = docTheme.hairlineBorder)
                Text(
                    "Recent",
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor
                )
                recent.forEach { doc ->
                    val folderName = doc.folderId?.let { foldersById[it]?.name } ?: "Documents"
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = docTheme.elevatedSurface.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, docTheme.hairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenDocument(doc.id) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Outlined.Article, null, tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    doc.title.ifBlank { "Untitled document" },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.editorFontFamily),
                                    color = docTheme.bodyTextColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    folderName,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                    color = docTheme.mutedTextColor
                                )
                            }
                            if (doc.favorite) {
                                Icon(Icons.Default.Star, null, tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

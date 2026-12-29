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

@Composable
fun DocumentsWorkspaceScreen(
    ws: DocumentsWorkspaceViewModel,
    onBackToLibrary: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val summaries by ws.store.summaries.collectAsState()
    val docIndex by ws.store.index.collectAsState()
    val folders by ws.folderStore.folders.collectAsState()
    val tabsState by ws.tabsManager.state.collectAsState()

    val activeDocs = remember(summaries) { summaries.filterNot { it.deleted } }
    val trashedDocs = remember(summaries) { summaries.filter { it.deleted } }
    val documentsById = remember(activeDocs) { activeDocs.associateBy { it.id } }
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val favoriteDocs = remember(activeDocs) { activeDocs.filter { it.favorite } }

    var showOpenTabPicker by remember { mutableStateOf(false) }
    var showQuickSwitcher by remember { mutableStateOf(false) }
    var outlineTargetSlot by remember { mutableStateOf<DocumentPaneSlot?>(null) }
    var showManageFolders by remember { mutableStateOf(false) }
    var createFolderParentId by remember { mutableStateOf<String?>(null) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var editFolderTarget by remember { mutableStateOf<DocumentFolder?>(null) }
    var moveFolderTarget by remember { mutableStateOf<DocumentFolder?>(null) }
    var deleteFolderTarget by remember { mutableStateOf<DocumentFolder?>(null) }
    var moveDocTarget by remember { mutableStateOf<DocumentSummary?>(null) }
    var trashDocTarget by remember { mutableStateOf<DocumentSummary?>(null) }
    var deleteForeverTarget by remember { mutableStateOf<DocumentSummary?>(null) }
    var showEmptyTrashConfirm by remember { mutableStateOf(false) }
    var pendingPaletteRequest by remember { mutableStateOf<Pair<DocumentPaneSlot, String>?>(null) }
    var showHelpRequest by remember { mutableStateOf(false) }
    var showWritingGuide by remember { mutableStateOf(false) }
    var jumpToHeadingRequest by remember { mutableStateOf<Pair<DocumentPaneSlot, String>?>(null) }
    var graphRequest by remember { mutableStateOf<Pair<GraphScopeMode, String?>?>(null) }
    var showBulkMoveDocsDialog by remember { mutableStateOf(false) }
    var showBulkTrashDocsConfirm by remember { mutableStateOf(false) }

    var pendingSaveMdDocId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSavePdfDocId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingImportFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBatchExportDocIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var pendingBatchExportAsPdf by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(activeDocs) {
        ws.pruneSelection(activeDocs.mapTo(HashSet()) { it.id })
    }
    LaunchedEffect(ws.sidebarMode) {
        if (ws.sidebarMode == DocumentSidebarMode.TRASH && ws.selectionMode) {
            ws.exitSelectionMode()
        }
    }

    val batchExportTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val ids = pendingBatchExportDocIds
        val asPdf = pendingBatchExportAsPdf
        pendingBatchExportDocIds = emptyList()
        if (treeUri != null && ids.isNotEmpty()) {
            if (asPdf) ws.downloadDocumentsAsPdfToTree(ids, treeUri)
            else ws.downloadDocumentsAsMarkdownToTree(ids, treeUri)
            ws.exitSelectionMode()
        }
    }

    val saveMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val id = pendingSaveMdDocId
        pendingSaveMdDocId = null
        if (uri != null && id != null) ws.saveDocumentAsMarkdown(id, uri)
    }
    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val id = pendingSavePdfDocId
        pendingSavePdfDocId = null
        if (uri != null && id != null) ws.saveDocumentAsPdf(id, uri)
    }
    val importMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val folderId = pendingImportFolderId
        pendingImportFolderId = null
        if (uri != null) ws.importMarkdown(uri, folderId)
    }

    fun shareMarkdown(docId: String) {
        scope.launch {
            val loaded = ws.loadDocumentForExport(docId)
            val file = loaded?.let { ws.container.documentMarkdownExporter.exportToCacheFile(it) }
            if (file != null) DocumentMarkdownExporter.shareMarkdownFile(context, file)
            else ws.showToast("Markdown export failed")
        }
    }

    fun saveAsMarkdown(docId: String, title: String) {
        pendingSaveMdDocId = docId
        saveMarkdownLauncher.launch(DocumentMarkdownExporter.suggestedMarkdownFileName(title, fallback = "document"))
    }

    fun sharePdf(docId: String) {
        scope.launch {
            val loaded = ws.loadDocumentForExport(docId)
            val file = loaded?.let { ws.container.documentPdfExporter.exportToCacheFile(it) }
            if (file != null) PdfExportManager.sharePdfFile(context, file)
            else ws.showToast("PDF export failed")
        }
    }

    fun saveAsPdf(docId: String, title: String) {
        pendingSavePdfDocId = docId
        savePdfLauncher.launch(PdfExportManager.suggestedPdfFileName(title, fallback = "document"))
    }

    fun launchImport(folderId: String? = null) {
        pendingImportFolderId = folderId
        importMarkdownLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream"))
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(ws) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> ws.onBackground()
                Lifecycle.Event.ON_START -> ws.onForeground()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            ws.onBackground()
        }
    }

    val sidebarContent: @Composable (onItemSelected: () -> Unit) -> Unit = { onItemSelected ->
        DocumentsSidebarPanel(
            ws = ws,
            activeDocs = activeDocs,
            favoriteDocs = favoriteDocs,
            trashedDocs = trashedDocs,
            docIndex = docIndex,
            folders = folders,
            foldersById = foldersById,
            onOpenDocument = { id ->
                graphRequest = null
                ws.openDocument(id)
                onItemSelected()
            },
            onOpenInSplit = { id ->
                graphRequest = null
                ws.openInSplitPane(id)
                onItemSelected()
            },
            onCreateDocument = { folderId ->
                graphRequest = null
                ws.createDocument(folderId)
                onItemSelected()
            },
            onCreateFolder = { parentId ->
                createFolderParentId = parentId
                showCreateFolderDialog = true
            },
            onManageFolders = { showManageFolders = true },
            onEditFolder = { editFolderTarget = it },
            onMoveFolder = { moveFolderTarget = it },
            onDeleteFolder = { deleteFolderTarget = it },
            onToggleFavorite = ws::toggleFavorite,
            onMoveDocument = { moveDocTarget = it },
            onDuplicateDocument = { id ->
                graphRequest = null
                ws.duplicateDocument(id)
                onItemSelected()
            },
            onShareMarkdown = ::shareMarkdown,
            onSaveAsMarkdown = ::saveAsMarkdown,
            onSharePdf = ::sharePdf,
            onSaveAsPdf = ::saveAsPdf,
            onTrashDocument = { trashDocTarget = it },
            onRestoreDocument = { ws.restoreDocument(it.id, it.title) },
            onDeleteForever = { deleteForeverTarget = it },
            onEmptyTrash = { showEmptyTrashConfirm = true },
            onBulkMoveDocuments = { showBulkMoveDocsDialog = true },
            onBulkDownloadPdfToDownloads = { ids ->
                ws.downloadDocumentsAsPdfToDownloads(ids)
                ws.exitSelectionMode()
            },
            onBulkDownloadPdfToFolder = { ids ->
                pendingBatchExportDocIds = ids
                pendingBatchExportAsPdf = true
                batchExportTreeLauncher.launch(null)
            },
            onBulkDownloadMarkdownToDownloads = { ids ->
                ws.downloadDocumentsAsMarkdownToDownloads(ids)
                ws.exitSelectionMode()
            },
            onBulkDownloadMarkdownToFolder = { ids ->
                pendingBatchExportDocIds = ids
                pendingBatchExportAsPdf = false
                batchExportTreeLauncher.launch(null)
            },
            onBulkTrashDocuments = { showBulkTrashDocsConfirm = true }
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(docTheme.editorCanvas)
            .safeDrawingPadding()
    ) {
        val isWide = maxWidth >= 720.dp

        if (isWide) {
            BackHandler(enabled = ws.selectionMode) {
                ws.exitSelectionMode()
            }
            BackHandler(enabled = !ws.selectionMode && graphRequest != null) {
                graphRequest = null
            }
            Row(Modifier.fillMaxSize()) {
                DocumentsIconRail(
                    sidebarVisible = ws.sidebarVisible,
                    mode = ws.sidebarMode,
                    trashCount = trashedDocs.size,
                    isGraphOpen = graphRequest != null,
                    onBackToLibrary = {
                        ws.onBackground()
                        onBackToLibrary()
                    },
                    onToggleSidebar = { ws.sidebarVisible = !ws.sidebarVisible },
                    onSelectMode = { mode ->
                        ws.sidebarMode = mode
                        if (!ws.sidebarVisible) ws.sidebarVisible = true
                    },
                    onToggleGraphView = {
                        graphRequest = if (graphRequest != null) null else GraphScopeMode.GLOBAL to ws.focusedDocId
                    },
                    onOpenQuickSwitcher = { showQuickSwitcher = true },
                    onImportMarkdown = { launchImport(null) },
                    onOpenWritingGuide = { showWritingGuide = true },
                    onManageFolders = { showManageFolders = true }
                )
                VerticalDivider(color = docTheme.hairlineBorder)

                if (ws.sidebarVisible) {
                    Box(
                        modifier = Modifier
                            .width(264.dp)
                            .fillMaxHeight()
                            .background(docTheme.sidebarBackground)
                    ) {
                        sidebarContent {}
                    }
                    VerticalDivider(color = docTheme.hairlineBorder)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(docTheme.editorCanvas)
                ) {
                    val activeGraph = graphRequest
                    if (activeGraph != null) {
                        DocumentGraphScreen(
                            activeDocs = activeDocs,
                            docIndex = docIndex,
                            foldersById = foldersById,
                            initialScope = activeGraph.first,
                            initialLocalDocId = activeGraph.second ?: ws.focusedDocId,
                            isWide = true,
                            onClose = { graphRequest = null },
                            onOpenDocument = { id ->
                                graphRequest = null
                                ws.openDocument(id)
                            },
                            onOpenInSplit = { id ->
                                graphRequest = null
                                ws.openInSplitPane(id)
                            },
                            onCreateDocument = { title ->
                                graphRequest = null
                                ws.createDocument(null, title = title)
                            }
                        )
                    } else if (ws.activeDocId != null) {
                        DocumentActiveEditorArea(
                            ws = ws,
                            isWide = true,
                            tabsState = tabsState,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            onOpenSidebarDrawer = { ws.sidebarVisible = !ws.sidebarVisible },
                            onOpenTabPicker = { showOpenTabPicker = true },
                            onOpenQuickSwitcher = { showQuickSwitcher = true },
                            onOpenOutline = { slot -> outlineTargetSlot = slot },
                            onOpenLocalGraph = { docId -> graphRequest = GraphScopeMode.LOCAL to docId },
                            onToggleFavorite = ws::toggleFavorite,
                            onMoveDocument = { moveDocTarget = it },
                            onDuplicateDocument = ws::duplicateDocument,
                            onShareMarkdown = ::shareMarkdown,
                            onSaveAsMarkdown = ::saveAsMarkdown,
                            onSharePdf = ::sharePdf,
                            onSaveAsPdf = ::saveAsPdf,
                            onTrashDocument = { trashDocTarget = it },
                            onOpenPalette = { slot, target -> pendingPaletteRequest = slot to target },
                            onOpenHelp = { showWritingGuide = true },
                            paletteRequest = pendingPaletteRequest,
                            onPaletteHandled = { pendingPaletteRequest = null },
                            helpRequest = showHelpRequest,
                            onHelpHandled = { showHelpRequest = false },
                            jumpToHeadingRequest = jumpToHeadingRequest,
                            onJumpToHeadingHandled = { jumpToHeadingRequest = null }
                        )
                    } else {
                        DocumentsLaunchPane(
                            ws = ws,
                            activeDocs = activeDocs,
                            foldersById = foldersById,
                            openTabCount = tabsState.tabs.size,
                            onOpenDocument = ws::openDocument,
                            onResumeTabs = ws::resumeOpenTabs,
                            onCreateDocument = { ws.createDocument(null) },
                            onImportMarkdown = { launchImport(null) }
                        )
                    }
                }
            }
        } else {
            val drawerState = rememberDrawerState(DrawerValue.Closed)
            BackHandler(enabled = ws.selectionMode) {
                ws.exitSelectionMode()
            }
            BackHandler(enabled = !ws.selectionMode && (drawerState.isOpen || graphRequest != null || ws.activeDocId != null)) {
                if (drawerState.isOpen) {
                    scope.launch { drawerState.close() }
                } else if (graphRequest != null) {
                    graphRequest = null
                } else if (ws.activeDocId != null) {
                    ws.closeDocumentView()
                }
            }
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = docTheme.sidebarBackground,
                        modifier = Modifier.width(304.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(docTheme.railBackground)
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            IconButton(onClick = {
                                scope.launch { drawerState.close() }
                                ws.onBackground()
                                onBackToLibrary()
                            }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Library", tint = docTheme.mutedTextColor)
                            }
                            Text(
                                "Library",
                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.mutedTextColor,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = {
                                scope.launch { drawerState.close() }
                                graphRequest = GraphScopeMode.GLOBAL to ws.focusedDocId
                            }) {
                                Icon(Icons.Outlined.Hub, contentDescription = "Graph view", tint = if (graphRequest != null) docTheme.linkColor else docTheme.mutedTextColor)
                            }
                            IconButton(onClick = {
                                scope.launch { drawerState.close() }
                                launchImport(null)
                            }) {
                                Icon(Icons.Outlined.FileUpload, contentDescription = "Import Markdown", tint = docTheme.linkColor)
                            }
                        }
                        HorizontalDivider(color = docTheme.hairlineBorder)
                        sidebarContent { scope.launch { drawerState.close() } }
                    }
                }
            ) {
                val activeGraph = graphRequest
                if (activeGraph != null) {
                    DocumentGraphScreen(
                        activeDocs = activeDocs,
                        docIndex = docIndex,
                        foldersById = foldersById,
                        initialScope = activeGraph.first,
                        initialLocalDocId = activeGraph.second ?: ws.focusedDocId,
                        isWide = false,
                        onClose = { graphRequest = null },
                        onOpenDocument = { id ->
                            graphRequest = null
                            ws.openDocument(id)
                        },
                        onOpenInSplit = { id ->
                            graphRequest = null
                            ws.openInSplitPane(id)
                        },
                        onCreateDocument = { title ->
                            graphRequest = null
                            ws.createDocument(null, title = title)
                        }
                    )
                } else if (ws.activeDocId != null) {
                    DocumentActiveEditorArea(
                        ws = ws,
                        isWide = false,
                        tabsState = tabsState,
                        documentsById = documentsById,
                        foldersById = foldersById,
                        docIndex = docIndex,
                        onOpenSidebarDrawer = { scope.launch { drawerState.open() } },
                        onOpenTabPicker = { showOpenTabPicker = true },
                        onOpenQuickSwitcher = { showQuickSwitcher = true },
                        onOpenOutline = { slot -> outlineTargetSlot = slot },
                        onOpenLocalGraph = { docId -> graphRequest = GraphScopeMode.LOCAL to docId },
                        onToggleFavorite = ws::toggleFavorite,
                        onMoveDocument = { moveDocTarget = it },
                        onDuplicateDocument = ws::duplicateDocument,
                        onShareMarkdown = ::shareMarkdown,
                        onSaveAsMarkdown = ::saveAsMarkdown,
                        onSharePdf = ::sharePdf,
                        onSaveAsPdf = ::saveAsPdf,
                        onTrashDocument = { trashDocTarget = it },
                        onOpenPalette = { slot, target -> pendingPaletteRequest = slot to target },
                        onOpenHelp = { showWritingGuide = true },
                        paletteRequest = pendingPaletteRequest,
                        onPaletteHandled = { pendingPaletteRequest = null },
                        helpRequest = showHelpRequest,
                        onHelpHandled = { showHelpRequest = false },
                        jumpToHeadingRequest = jumpToHeadingRequest,
                        onJumpToHeadingHandled = { jumpToHeadingRequest = null }
                    )
                } else {
                    Column(Modifier.fillMaxSize().background(docTheme.sidebarBackground)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(docTheme.railBackground)
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                        ) {
                            IconButton(onClick = {
                                ws.onBackground()
                                onBackToLibrary()
                            }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Library", tint = docTheme.bodyTextColor)
                            }
                            Text(
                                "Documents",
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                fontWeight = FontWeight.SemiBold,
                                color = docTheme.bodyTextColor,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { graphRequest = GraphScopeMode.GLOBAL to ws.focusedDocId }) {
                                Icon(Icons.Outlined.Hub, contentDescription = "Graph view", tint = docTheme.mutedTextColor)
                            }
                            IconButton(onClick = { showQuickSwitcher = true }) {
                                Icon(Icons.Default.Search, contentDescription = "Quick Switcher", tint = docTheme.mutedTextColor)
                            }
                            if (tabsState.tabs.isNotEmpty()) {
                                IconButton(onClick = ws::resumeOpenTabs) {
                                    BadgedBox(badge = { Badge { Text("${tabsState.tabs.size}") } }) {
                                        Icon(Icons.Outlined.Tab, contentDescription = "Resume document tabs", tint = docTheme.linkColor)
                                    }
                                }
                            }
                            IconButton(onClick = { launchImport(null) }) {
                                Icon(Icons.Outlined.FileUpload, contentDescription = "Import Markdown", tint = docTheme.linkColor)
                            }
                            IconButton(onClick = { ws.createDocument(null) }) {
                                Icon(Icons.Default.Add, contentDescription = "New document", tint = docTheme.linkColor)
                            }
                        }
                        HorizontalDivider(color = docTheme.hairlineBorder)
                        sidebarContent {}
                    }
                }
            }
        }

        // Top-right Obsidian-style floating toast pill
        AnimatedVisibility(
            visible = ws.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 48.dp, end = 16.dp)
        ) {
            Surface(
                color = docTheme.elevatedSurface,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                shadowElevation = 6.dp
            ) {
                Text(
                    text = ws.toastMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.bodyTextColor,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                )
            }
        }
        // Top-right Obsidian-style floating batch export progress card
        AnimatedVisibility(
            visible = ws.batchExportProgress != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = if (ws.toastMessage != null) 96.dp else 48.dp, end = 16.dp)
        ) {
            ws.batchExportProgress?.let { progress ->
                val currentIndex = (progress.completed + 1).coerceAtMost(progress.total)
                val fraction = if (progress.total > 0) {
                    (progress.completed.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Surface(
                    color = docTheme.elevatedSurface,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, docTheme.hairlineBorder),
                    shadowElevation = 6.dp,
                    modifier = Modifier.widthIn(min = 240.dp, max = 340.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (progress.formatLabel.equals("PDF", true)) Icons.Outlined.PictureAsPdf else Icons.Outlined.Description,
                                contentDescription = null,
                                tint = docTheme.linkColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Downloading ${progress.formatLabel} ($currentIndex/${progress.total})",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                fontWeight = FontWeight.SemiBold,
                                color = docTheme.bodyTextColor,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Cancel",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.dangerColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { ws.cancelBatchExport() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = progress.currentTitle,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.mutedTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { fraction },
                            color = docTheme.linkColor,
                            trackColor = docTheme.hairlineBorder,
                            modifier = Modifier.fillMaxWidth().height(3.dp)
                        )
                    }
                }
            }
        }
    }

    if (showBulkMoveDocsDialog) {
        MoveDocumentToFolderDialog(
            dialogTitle = "Move ${ws.selectedDocIds.size} document${if (ws.selectedDocIds.size == 1) "" else "s"}",
            folders = folders,
            currentFolderId = null,
            onDismiss = { showBulkMoveDocsDialog = false },
            onSelect = { folderId ->
                showBulkMoveDocsDialog = false
                ws.moveDocuments(ws.selectedDocIds, folderId)
            }
        )
    }

    if (showBulkTrashDocsConfirm) {
        val count = ws.selectedDocIds.size
        AlertDialog(
            onDismissRequest = { showBulkTrashDocsConfirm = false },
            containerColor = docTheme.editorCanvas,
            title = { Text("Move to Trash?") },
            text = { Text("Move $count selected document${if (count == 1) "" else "s"} to Document Trash? You can restore them anytime from Trash inside Documents.") },
            confirmButton = {
                TextButton(onClick = {
                    showBulkTrashDocsConfirm = false
                    ws.trashDocuments(ws.selectedDocIds)
                }) { Text("Move to Trash", color = docTheme.dangerColor) }
            },
            dismissButton = { TextButton(onClick = { showBulkTrashDocsConfirm = false }) { Text("Cancel") } }
        )
    }

    if (showQuickSwitcher) {
        DocumentQuickSwitcherDialog(
            documents = activeDocs,
            foldersById = foldersById,
            tagsByDocId = docIndex.tagsByDocId,
            onDismiss = { showQuickSwitcher = false },
            onOpenDocument = { id ->
                showQuickSwitcher = false
                graphRequest = null
                ws.openDocument(id)
            },
            onOpenInSplit = { id ->
                showQuickSwitcher = false
                graphRequest = null
                ws.openInSplitPane(id)
            },
            onCreateDocument = { title ->
                showQuickSwitcher = false
                graphRequest = null
                ws.createDocument(null, title = title)
            }
        )
    }

    outlineTargetSlot?.let { slot ->
        val slotDoc = ws.vmFor(slot).document
        val headings = remember(slotDoc?.blocks) {
            slotDoc?.blocks.orEmpty().filter { TextEditing.headingLevel(it.kind) != null }
        }
        DocumentOutlineDialog(
            docTitle = slotDoc?.title.orEmpty(),
            headings = headings,
            onDismiss = { outlineTargetSlot = null },
            onJumpToHeading = { blockId ->
                outlineTargetSlot = null
                ws.focusPane(slot)
                jumpToHeadingRequest = slot to blockId
            }
        )
    }

    if (showOpenTabPicker) {
        DocumentTabPickerDialog(
            documents = activeDocs,
            foldersById = foldersById,
            openTabIds = tabsState.tabs.mapTo(HashSet()) { it.docId },
            onDismiss = { showOpenTabPicker = false },
            onCreateNewDocument = {
                showOpenTabPicker = false
                ws.createDocument(null)
            },
            onSelectDocument = { id ->
                showOpenTabPicker = false
                ws.openDocument(id)
            }
        )
    }

    if (showCreateFolderDialog) {
        CreateOrEditDocumentFolderDialog(
            title = if (createFolderParentId == null) "New Document Folder" else "New Subfolder",
            confirmLabel = "Create",
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { name, color ->
                showCreateFolderDialog = false
                ws.createFolder(name, createFolderParentId, color)
            }
        )
    }

    editFolderTarget?.let { target ->
        CreateOrEditDocumentFolderDialog(
            initialName = target.name,
            initialColorHex = target.colorHex,
            title = "Edit Folder",
            confirmLabel = "Save",
            onDismiss = { editFolderTarget = null },
            onConfirm = { name, color ->
                editFolderTarget = null
                ws.renameFolder(target.id, name, color)
            }
        )
    }

    moveFolderTarget?.let { target ->
        MoveDocumentToFolderDialog(
            dialogTitle = "Move \"${target.name}\"",
            folders = folders,
            currentFolderId = target.parentFolderId,
            excludedFolderId = target.id,
            onDismiss = { moveFolderTarget = null },
            onSelect = { newParent ->
                moveFolderTarget = null
                ws.moveFolder(target.id, newParent)
            }
        )
    }

    if (showManageFolders) {
        ManageDocumentFoldersDialog(
            folders = folders,
            onDismiss = { showManageFolders = false },
            onCreate = { parentId ->
                createFolderParentId = parentId
                showCreateFolderDialog = true
            },
            onEdit = { editFolderTarget = it },
            onMove = { moveFolderTarget = it },
            onDelete = { deleteFolderTarget = it },
            onReorder = ws::reorderFolder
        )
    }

    deleteFolderTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteFolderTarget = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Delete folder?") },
            text = { Text("Delete \"${target.name}\"? Any documents or subfolders inside will move up one level — nothing will be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteFolderTarget = null
                    ws.deleteFolder(target)
                }) { Text("Delete", color = docTheme.dangerColor) }
            },
            dismissButton = { TextButton(onClick = { deleteFolderTarget = null }) { Text("Cancel") } }
        )
    }

    moveDocTarget?.let { target ->
        val effective = DocumentFolderLogic.effectiveFolderId(target.folderId, foldersById.keys)
        MoveDocumentToFolderDialog(
            dialogTitle = "Move \"${target.title.ifBlank { "Untitled document" }}\"",
            folders = folders,
            currentFolderId = effective,
            onDismiss = { moveDocTarget = null },
            onSelect = { folderId ->
                moveDocTarget = null
                ws.moveDocument(target.id, folderId)
            }
        )
    }

    trashDocTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { trashDocTarget = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Move to Trash?") },
            text = { Text("Move \"${target.title.ifBlank { "Untitled document" }}\" to Document Trash? You can restore it anytime from Trash inside Documents.") },
            confirmButton = {
                TextButton(onClick = {
                    trashDocTarget = null
                    ws.trashDocument(target.id, target.title)
                }) { Text("Move to Trash", color = docTheme.dangerColor) }
            },
            dismissButton = { TextButton(onClick = { trashDocTarget = null }) { Text("Cancel") } }
        )
    }

    deleteForeverTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteForeverTarget = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Delete Forever?") },
            text = { Text("Permanently delete \"${target.title.ifBlank { "Untitled document" }}\"? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteForeverTarget = null
                    ws.deleteDocumentPermanently(target.id, target.title)
                }) { Text("Delete Forever", color = docTheme.dangerColor) }
            },
            dismissButton = { TextButton(onClick = { deleteForeverTarget = null }) { Text("Cancel") } }
        )
    }

    if (showWritingGuide) {
        DocumentWritingGuideDialog(onDismiss = { showWritingGuide = false })
    }

    if (showEmptyTrashConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyTrashConfirm = false },
            containerColor = docTheme.editorCanvas,
            title = { Text("Empty Document Trash?") },
            text = { Text("Permanently delete all ${trashedDocs.size} trashed document(s)? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    showEmptyTrashConfirm = false
                    ws.emptyDocumentTrash()
                }) { Text("Empty Trash", color = docTheme.dangerColor) }
            },
            dismissButton = { TextButton(onClick = { showEmptyTrashConfirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DocumentsIconRail(
    sidebarVisible: Boolean,
    mode: DocumentSidebarMode,
    trashCount: Int,
    isGraphOpen: Boolean,
    onBackToLibrary: () -> Unit,
    onToggleSidebar: () -> Unit,
    onSelectMode: (DocumentSidebarMode) -> Unit,
    onToggleGraphView: () -> Unit,
    onOpenQuickSwitcher: () -> Unit,
    onImportMarkdown: () -> Unit,
    onOpenWritingGuide: () -> Unit,
    onManageFolders: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(44.dp)
            .fillMaxHeight()
            .background(docTheme.railBackground)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        RailIconButton(Icons.Outlined.LibraryBooks, "Back to Library", false, onBackToLibrary)
        RailIconButton(Icons.Outlined.MenuOpen, "Toggle sidebar", sidebarVisible, onToggleSidebar)
        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = docTheme.hairlineBorder)
        RailIconButton(
            Icons.Outlined.Folder,
            "Files",
            sidebarVisible && mode == DocumentSidebarMode.FILES
        ) { onSelectMode(DocumentSidebarMode.FILES) }
        RailIconButton(
            Icons.Default.StarOutline,
            "Favorites",
            sidebarVisible && mode == DocumentSidebarMode.FAVORITES
        ) { onSelectMode(DocumentSidebarMode.FAVORITES) }
        RailIconButton(
            Icons.Default.Tag,
            "Tags",
            sidebarVisible && mode == DocumentSidebarMode.TAGS
        ) { onSelectMode(DocumentSidebarMode.TAGS) }
        Box {
            RailIconButton(
                Icons.Default.DeleteOutline,
                "Trash",
                !isGraphOpen && sidebarVisible && mode == DocumentSidebarMode.TRASH
            ) { onSelectMode(DocumentSidebarMode.TRASH) }
            if (trashCount > 0) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(docTheme.dangerColor)
                )
            }
        }
        HorizontalDivider(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = docTheme.hairlineBorder)
        RailIconButton(Icons.Outlined.Hub, "Graph view", isGraphOpen, onToggleGraphView)
        Spacer(Modifier.weight(1f))
        RailIconButton(Icons.Default.Search, "Quick Switcher", false, onOpenQuickSwitcher)
        RailIconButton(Icons.Outlined.FileUpload, "Import Markdown", false, onImportMarkdown)
        RailIconButton(Icons.AutoMirrored.Outlined.HelpOutline, "Writing guide & shortcuts", false, onOpenWritingGuide)
        RailIconButton(Icons.Outlined.Settings, "Manage folders", false, onManageFolders)
    }
}

@Composable
private fun RailIconButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) docTheme.elevatedSurface else Color.Transparent)
            .clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) docTheme.linkColor else docTheme.mutedTextColor,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun DocumentsSidebarPanel(
    ws: DocumentsWorkspaceViewModel,
    activeDocs: List<DocumentSummary>,
    favoriteDocs: List<DocumentSummary>,
    trashedDocs: List<DocumentSummary>,
    docIndex: DocumentIndexSnapshot,
    folders: List<DocumentFolder>,
    foldersById: Map<String, DocumentFolder>,
    onOpenDocument: (String) -> Unit,
    onOpenInSplit: (String) -> Unit,
    onCreateDocument: (String?) -> Unit,
    onCreateFolder: (String?) -> Unit,
    onManageFolders: () -> Unit,
    onEditFolder: (DocumentFolder) -> Unit,
    onMoveFolder: (DocumentFolder) -> Unit,
    onDeleteFolder: (DocumentFolder) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onMoveDocument: (DocumentSummary) -> Unit,
    onDuplicateDocument: (String) -> Unit,
    onShareMarkdown: (String) -> Unit,
    onSaveAsMarkdown: (String, String) -> Unit,
    onSharePdf: (String) -> Unit,
    onSaveAsPdf: (String, String) -> Unit,
    onTrashDocument: (DocumentSummary) -> Unit,
    onRestoreDocument: (DocumentSummary) -> Unit,
    onDeleteForever: (DocumentSummary) -> Unit,
    onEmptyTrash: () -> Unit,
    onBulkMoveDocuments: () -> Unit,
    onBulkDownloadPdfToDownloads: (List<String>) -> Unit,
    onBulkDownloadPdfToFolder: (List<String>) -> Unit,
    onBulkDownloadMarkdownToDownloads: (List<String>) -> Unit,
    onBulkDownloadMarkdownToFolder: (List<String>) -> Unit,
    onBulkTrashDocuments: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val haptic = LocalHapticFeedback.current
    var modeMenuOpen by remember { mutableStateOf(false) }
    var batchPdfMenuOpen by remember { mutableStateOf(false) }
    var batchMdMenuOpen by remember { mutableStateOf(false) }

    val sortDocs: (List<DocumentSummary>) -> List<DocumentSummary> = { list ->
        when (ws.sortOption) {
            DocumentSortOption.MODIFIED -> list.sortedByDescending { it.updatedAt }
            DocumentSortOption.TITLE -> list.sortedBy { it.title.ifBlank { "Untitled document" }.lowercase() }
        }
    }

    val query = ws.searchQuery.trim().lowercase()
    val childFoldersByParent = remember(folders, foldersById) {
        folders.groupBy { DocumentFolderLogic.effectiveFolderId(it.parentFolderId, foldersById.keys) }
    }
    val docsByFolder = remember(activeDocs, foldersById, ws.sortOption) {
        activeDocs.groupBy { DocumentFolderLogic.effectiveFolderId(it.folderId, foldersById.keys) }
            .mapValues { sortDocs(it.value) }
    }
    val selectableDocIds = remember(ws.sidebarMode, ws.selectedSidebarTag, query, activeDocs, favoriteDocs, docIndex) {
        val base = when (ws.sidebarMode) {
            DocumentSidebarMode.FILES -> activeDocs
            DocumentSidebarMode.FAVORITES -> favoriteDocs
            DocumentSidebarMode.TAGS -> {
                val tag = ws.selectedSidebarTag
                if (tag != null) {
                    val matching = docIndex.docIdsForTagPrefix(tag)
                    activeDocs.filter { it.id in matching }
                } else {
                    emptyList()
                }
            }
            DocumentSidebarMode.TRASH -> emptyList()
        }
        val filtered = if (query.isEmpty()) base else base.filter { it.title.lowercase().contains(query) }
        filtered.mapTo(HashSet()) { it.id }
    }
    val orderedSelectedIds = remember(activeDocs, ws.selectedDocIds, ws.sortOption) {
        sortDocs(activeDocs).filter { it.id in ws.selectedDocIds }.map { it.id }
    }
    val allSelectableSelected = selectableDocIds.isNotEmpty() && selectableDocIds.all { it in ws.selectedDocIds }

    Column(Modifier.fillMaxSize()) {
        // Header: Title + counts (switches to selection bar when selectionMode is active)
        if (ws.selectionMode) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(docTheme.elevatedSurface)
                    .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            ) {
                IconButton(onClick = { ws.exitSelectionMode() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, "Cancel selection", tint = docTheme.bodyTextColor, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    "${ws.selectedDocIds.size} selected",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = docTheme.chromeFontFamily),
                    fontWeight = FontWeight.SemiBold,
                    color = docTheme.bodyTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selectableDocIds.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            if (allSelectableSelected) {
                                ws.selectDocs(ws.selectedDocIds - selectableDocIds)
                            } else {
                                ws.selectDocs(ws.selectedDocIds + selectableDocIds)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            if (allSelectableSelected) "Clear" else "All",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.linkColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            HorizontalDivider(color = docTheme.hairlineBorder)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Documents",
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = docTheme.chromeFontFamily),
                        fontWeight = FontWeight.SemiBold,
                        color = docTheme.bodyTextColor
                    )
                    Text(
                        "${activeDocs.size} files, ${folders.size} folders",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor
                    )
                }
                if (ws.sidebarMode != DocumentSidebarMode.TRASH && activeDocs.isNotEmpty()) {
                    IconButton(onClick = { ws.enterSelectionMode() }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Outlined.CheckBox, "Select documents", tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                    }
                }
                IconButton(onClick = onManageFolders, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Settings, "Manage folders", tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                }
            }
        }

        // Mode switcher pill: [Files ⌄] / [Favorites ⌄] / [Trash ⌄]
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = docTheme.elevatedSurface,
                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { modeMenuOpen = true }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    val modeIcon = when (ws.sidebarMode) {
                        DocumentSidebarMode.FILES -> Icons.Outlined.Folder
                        DocumentSidebarMode.FAVORITES -> Icons.Default.StarOutline
                        DocumentSidebarMode.TAGS -> Icons.Default.Tag
                        DocumentSidebarMode.TRASH -> Icons.Default.DeleteOutline
                    }
                    Icon(modeIcon, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (ws.sidebarMode) {
                            DocumentSidebarMode.FILES -> "Files"
                            DocumentSidebarMode.FAVORITES -> "Favorites (${favoriteDocs.size})"
                            DocumentSidebarMode.TAGS -> "Tags (${docIndex.docIdsByTag.size})"
                            DocumentSidebarMode.TRASH -> "Trash (${trashedDocs.size})"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.bodyTextColor,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Default.ExpandMore, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(16.dp))
                }
            }
            DropdownMenu(expanded = modeMenuOpen, onDismissRequest = { modeMenuOpen = false }) {
                DocumentSidebarMode.entries.forEach { entry ->
                    val count = when (entry) {
                        DocumentSidebarMode.FILES -> activeDocs.size
                        DocumentSidebarMode.FAVORITES -> favoriteDocs.size
                        DocumentSidebarMode.TAGS -> docIndex.docIdsByTag.size
                        DocumentSidebarMode.TRASH -> trashedDocs.size
                    }
                    DropdownMenuItem(
                        text = { Text("${entry.label} ($count)") },
                        leadingIcon = {
                            Icon(
                                when (entry) {
                                    DocumentSidebarMode.FILES -> Icons.Outlined.Folder
                                    DocumentSidebarMode.FAVORITES -> Icons.Default.StarOutline
                                    DocumentSidebarMode.TAGS -> Icons.Default.Tag
                                    DocumentSidebarMode.TRASH -> Icons.Default.DeleteOutline
                                },
                                null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            modeMenuOpen = false
                            ws.sidebarMode = entry
                        }
                    )
                }
            }
        }

        // Compact "Filter by name…" input
        Surface(
            shape = MaterialTheme.shapes.small,
            color = docTheme.elevatedSurface.copy(alpha = 0.65f),
            border = BorderStroke(1.dp, docTheme.hairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Search, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = ws.searchQuery,
                    onValueChange = { ws.searchQuery = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        color = docTheme.bodyTextColor
                    ),
                    cursorBrush = SolidColor(docTheme.linkColor),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (ws.searchQuery.isEmpty()) {
                                Text(
                                    "Filter by name…",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                    color = docTheme.mutedTextColor
                                )
                            }
                            inner()
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        // Tree / List Area
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            when (ws.sidebarMode) {
                DocumentSidebarMode.FILES -> {
                    if (query.isNotEmpty()) {
                        val matches = sortDocs(activeDocs.filter { it.title.lowercase().contains(query) })
                        if (matches.isEmpty()) {
                            item { SidebarEmptyText("No matching documents.") }
                        } else {
                            items(matches, key = { "search-${it.id}" }) { doc ->
                                SidebarDocRow(
                                    doc = doc,
                                    depth = 0,
                                    isActive = doc.id == ws.focusedDocId,
                                    subtitle = doc.folderId?.let { foldersById[it]?.name },
                                    selectionMode = ws.selectionMode,
                                    isSelected = doc.id in ws.selectedDocIds,
                                    onOpen = {
                                        if (ws.selectionMode) ws.toggleDocSelection(doc.id)
                                        else onOpenDocument(doc.id)
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (!ws.selectionMode) ws.enterSelectionMode(doc.id)
                                        else ws.toggleDocSelection(doc.id)
                                    },
                                    onOpenInSplit = { onOpenInSplit(doc.id) },
                                    onToggleFavorite = { onToggleFavorite(doc.id) },
                                    onMove = { onMoveDocument(doc) },
                                    onDuplicate = { onDuplicateDocument(doc.id) },
                                    onShareMarkdown = { onShareMarkdown(doc.id) },
                                    onSaveAsMarkdown = { onSaveAsMarkdown(doc.id, doc.title) },
                                    onSharePdf = { onSharePdf(doc.id) },
                                    onSaveAsPdf = { onSaveAsPdf(doc.id, doc.title) },
                                    onTrash = { onTrashDocument(doc) }
                                )
                            }
                        }
                    } else {
                        val folderRows = DocumentFolderLogic.treeRows(childFoldersByParent, ws.expandedFolderIds)
                        if (folderRows.isEmpty() && docsByFolder[null].isNullOrEmpty()) {
                            item { SidebarEmptyText("No documents yet.\nTap + below to create one.") }
                        } else {
                            folderRows.forEach { row ->
                                val folder = row.folder
                                val isExpanded = folder.id in ws.expandedFolderIds
                                val folderDocs = docsByFolder[folder.id].orEmpty()
                                val folderDocIds = folderDocs.map { it.id }
                                item(key = "folder-${folder.id}") {
                                    SidebarFolderRow(
                                        folder = folder,
                                        depth = row.depth,
                                        expanded = isExpanded,
                                        selectionMode = ws.selectionMode,
                                        folderDocCount = folderDocIds.size,
                                        allFolderDocsSelected = folderDocIds.isNotEmpty() && folderDocIds.all { it in ws.selectedDocIds },
                                        onToggleSelectFolderDocs = { ws.toggleFolderDocsSelection(folderDocIds) },
                                        onToggle = { ws.toggleFolderExpanded(folder.id) },
                                        onCreateDocInside = { onCreateDocument(folder.id) },
                                        onCreateSubfolder = { onCreateFolder(folder.id) },
                                        onEdit = { onEditFolder(folder) },
                                        onMove = { onMoveFolder(folder) },
                                        onDelete = { onDeleteFolder(folder) }
                                    )
                                }
                                if (isExpanded) {
                                    items(folderDocs, key = { "doc-${it.id}" }) { doc ->
                                        SidebarDocRow(
                                            doc = doc,
                                            depth = row.depth + 1,
                                            isActive = doc.id == ws.focusedDocId,
                                            selectionMode = ws.selectionMode,
                                            isSelected = doc.id in ws.selectedDocIds,
                                            onOpen = {
                                                if (ws.selectionMode) ws.toggleDocSelection(doc.id)
                                                else onOpenDocument(doc.id)
                                            },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                if (!ws.selectionMode) ws.enterSelectionMode(doc.id)
                                                else ws.toggleDocSelection(doc.id)
                                            },
                                            onOpenInSplit = { onOpenInSplit(doc.id) },
                                            onToggleFavorite = { onToggleFavorite(doc.id) },
                                            onMove = { onMoveDocument(doc) },
                                            onDuplicate = { onDuplicateDocument(doc.id) },
                                            onShareMarkdown = { onShareMarkdown(doc.id) },
                                            onSaveAsMarkdown = { onSaveAsMarkdown(doc.id, doc.title) },
                                            onSharePdf = { onSharePdf(doc.id) },
                                            onSaveAsPdf = { onSaveAsPdf(doc.id, doc.title) },
                                            onTrash = { onTrashDocument(doc) }
                                        )
                                    }
                                }
                            }
                            items(docsByFolder[null].orEmpty(), key = { "root-doc-${it.id}" }) { doc ->
                                SidebarDocRow(
                                    doc = doc,
                                    depth = 0,
                                    isActive = doc.id == ws.focusedDocId,
                                    selectionMode = ws.selectionMode,
                                    isSelected = doc.id in ws.selectedDocIds,
                                    onOpen = {
                                        if (ws.selectionMode) ws.toggleDocSelection(doc.id)
                                        else onOpenDocument(doc.id)
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (!ws.selectionMode) ws.enterSelectionMode(doc.id)
                                        else ws.toggleDocSelection(doc.id)
                                    },
                                    onOpenInSplit = { onOpenInSplit(doc.id) },
                                    onToggleFavorite = { onToggleFavorite(doc.id) },
                                    onMove = { onMoveDocument(doc) },
                                    onDuplicate = { onDuplicateDocument(doc.id) },
                                    onShareMarkdown = { onShareMarkdown(doc.id) },
                                    onSaveAsMarkdown = { onSaveAsMarkdown(doc.id, doc.title) },
                                    onSharePdf = { onSharePdf(doc.id) },
                                    onSaveAsPdf = { onSaveAsPdf(doc.id, doc.title) },
                                    onTrash = { onTrashDocument(doc) }
                                )
                            }
                        }
                    }
                }

                DocumentSidebarMode.FAVORITES -> {
                    val list = sortDocs(
                        if (query.isEmpty()) favoriteDocs
                        else favoriteDocs.filter { it.title.lowercase().contains(query) }
                    )
                    if (list.isEmpty()) {
                        item { SidebarEmptyText("No favorite documents yet.\nStar a document to keep it here.") }
                    } else {
                        items(list, key = { "fav-${it.id}" }) { doc ->
                            SidebarDocRow(
                                doc = doc,
                                depth = 0,
                                isActive = doc.id == ws.focusedDocId,
                                subtitle = doc.folderId?.let { foldersById[it]?.name },
                                selectionMode = ws.selectionMode,
                                isSelected = doc.id in ws.selectedDocIds,
                                onOpen = {
                                    if (ws.selectionMode) ws.toggleDocSelection(doc.id)
                                    else onOpenDocument(doc.id)
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (!ws.selectionMode) ws.enterSelectionMode(doc.id)
                                    else ws.toggleDocSelection(doc.id)
                                },
                                onOpenInSplit = { onOpenInSplit(doc.id) },
                                onToggleFavorite = { onToggleFavorite(doc.id) },
                                onMove = { onMoveDocument(doc) },
                                onDuplicate = { onDuplicateDocument(doc.id) },
                                onShareMarkdown = { onShareMarkdown(doc.id) },
                                onSaveAsMarkdown = { onSaveAsMarkdown(doc.id, doc.title) },
                                onSharePdf = { onSharePdf(doc.id) },
                                onSaveAsPdf = { onSaveAsPdf(doc.id, doc.title) },
                                onTrash = { onTrashDocument(doc) }
                            )
                        }
                    }
                }

                DocumentSidebarMode.TAGS -> {
                    val selectedTag = ws.selectedSidebarTag
                    if (selectedTag != null) {
                        item(key = "selected-tag-header") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(docTheme.activePillBackground.copy(alpha = 0.25f))
                                    .clickable { ws.selectedSidebarTag = null }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "#$selectedTag",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily, fontWeight = FontWeight.SemiBold),
                                    color = docTheme.linkColor,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "All tags",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                    color = docTheme.mutedTextColor
                                )
                            }
                        }
                        val matchingIds = docIndex.docIdsForTagPrefix(selectedTag)
                        val matchingDocs = sortDocs(
                            activeDocs.filter { it.id in matchingIds }
                                .filter { query.isEmpty() || it.title.lowercase().contains(query) }
                        )
                        if (matchingDocs.isEmpty()) {
                            item { SidebarEmptyText("No documents with #$selectedTag.") }
                        } else {
                            items(matchingDocs, key = { "tagdoc-${it.id}" }) { doc ->
                                SidebarDocRow(
                                    doc = doc,
                                    depth = 0,
                                    isActive = doc.id == ws.focusedDocId,
                                    subtitle = doc.folderId?.let { foldersById[it]?.name },
                                    selectionMode = ws.selectionMode,
                                    isSelected = doc.id in ws.selectedDocIds,
                                    onOpen = {
                                        if (ws.selectionMode) ws.toggleDocSelection(doc.id)
                                        else onOpenDocument(doc.id)
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (!ws.selectionMode) ws.enterSelectionMode(doc.id)
                                        else ws.toggleDocSelection(doc.id)
                                    },
                                    onOpenInSplit = { onOpenInSplit(doc.id) },
                                    onToggleFavorite = { onToggleFavorite(doc.id) },
                                    onMove = { onMoveDocument(doc) },
                                    onDuplicate = { onDuplicateDocument(doc.id) },
                                    onShareMarkdown = { onShareMarkdown(doc.id) },
                                    onSaveAsMarkdown = { onSaveAsMarkdown(doc.id, doc.title) },
                                    onSharePdf = { onSharePdf(doc.id) },
                                    onSaveAsPdf = { onSaveAsPdf(doc.id, doc.title) },
                                    onTrash = { onTrashDocument(doc) }
                                )
                            }
                        }
                    } else {
                        val tagCounts = docIndex.tagCounts().filter { (tag, _) ->
                            query.isEmpty() || tag.contains(query.removePrefix("#"))
                        }
                        if (tagCounts.isEmpty()) {
                            item { SidebarEmptyText("No tags yet.\nAdd #tags inline or inside Properties.") }
                        } else {
                            items(tagCounts, key = { "tag-${it.first}" }) { (tag, count) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { ws.selectedSidebarTag = tag }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.Tag, null, tint = docTheme.linkColor, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        tag,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily),
                                        color = docTheme.bodyTextColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        "$count",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                        color = docTheme.mutedTextColor
                                    )
                                }
                            }
                        }
                    }
                }

                DocumentSidebarMode.TRASH -> {
                    val list = sortDocs(
                        if (query.isEmpty()) trashedDocs
                        else trashedDocs.filter { it.title.lowercase().contains(query) }
                    )
                    if (list.any { it.title.endsWith(" (Offline edits)") }) {
                        item(key = "offline-banner") {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = docTheme.elevatedSurface,
                                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            ) {
                                Text(
                                    "Offline edits recovered here. Restore any note to keep it.",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                    color = docTheme.mutedTextColor,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                    if (trashedDocs.isNotEmpty()) {
                        item(key = "empty-trash-btn") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = onEmptyTrash, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                    Text(
                                        "Empty Trash",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                        color = docTheme.dangerColor
                                    )
                                }
                            }
                        }
                    }
                    if (list.isEmpty()) {
                        item { SidebarEmptyText("Document trash is empty.") }
                    } else {
                        items(list, key = { "trash-${it.id}" }) { doc ->
                            SidebarTrashRow(
                                doc = doc,
                                onRestore = { onRestoreDocument(doc) },
                                onDeleteForever = { onDeleteForever(doc) }
                            )
                        }
                    }
                }
            }
        }

        // Bottom action bar (switches to Move / PDF / MD / Trash when selectionMode is active)
        HorizontalDivider(color = docTheme.hairlineBorder)
        if (ws.selectionMode) {
            val hasSelection = orderedSelectedIds.isNotEmpty()
            val canExport = hasSelection && ws.batchExportProgress == null
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .background(docTheme.railBackground)
                    .padding(horizontal = 4.dp)
            ) {
                SidebarBulkActionButton(
                    icon = Icons.AutoMirrored.Filled.DriveFileMove,
                    label = "Move",
                    tint = docTheme.linkColor,
                    enabled = hasSelection,
                    onClick = onBulkMoveDocuments
                )
                Box {
                    SidebarBulkActionButton(
                        icon = Icons.Outlined.PictureAsPdf,
                        label = "PDF",
                        tint = docTheme.linkColor,
                        enabled = canExport,
                        onClick = {
                            if (BatchFileExporter.canSaveDirectlyToDownloads()) {
                                batchPdfMenuOpen = true
                            } else {
                                onBulkDownloadPdfToFolder(orderedSelectedIds)
                            }
                        }
                    )
                    DropdownMenu(
                        expanded = batchPdfMenuOpen,
                        onDismissRequest = { batchPdfMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Save to Downloads/NoteIt") },
                            leadingIcon = { Icon(Icons.Default.Download, null, Modifier.size(18.dp)) },
                            onClick = {
                                batchPdfMenuOpen = false
                                onBulkDownloadPdfToDownloads(orderedSelectedIds)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Choose folder…") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null, Modifier.size(18.dp)) },
                            onClick = {
                                batchPdfMenuOpen = false
                                onBulkDownloadPdfToFolder(orderedSelectedIds)
                            }
                        )
                    }
                }
                Box {
                    SidebarBulkActionButton(
                        icon = Icons.Outlined.Description,
                        label = "MD",
                        tint = docTheme.linkColor,
                        enabled = canExport,
                        onClick = {
                            if (BatchFileExporter.canSaveDirectlyToDownloads()) {
                                batchMdMenuOpen = true
                            } else {
                                onBulkDownloadMarkdownToFolder(orderedSelectedIds)
                            }
                        }
                    )
                    DropdownMenu(
                        expanded = batchMdMenuOpen,
                        onDismissRequest = { batchMdMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Save to Downloads/NoteIt") },
                            leadingIcon = { Icon(Icons.Default.Download, null, Modifier.size(18.dp)) },
                            onClick = {
                                batchMdMenuOpen = false
                                onBulkDownloadMarkdownToDownloads(orderedSelectedIds)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Choose folder…") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null, Modifier.size(18.dp)) },
                            onClick = {
                                batchMdMenuOpen = false
                                onBulkDownloadMarkdownToFolder(orderedSelectedIds)
                            }
                        )
                    }
                }
                SidebarBulkActionButton(
                    icon = Icons.Outlined.Delete,
                    label = "Trash",
                    tint = docTheme.dangerColor,
                    enabled = hasSelection,
                    onClick = onBulkTrashDocuments
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(docTheme.railBackground)
            ) {
                IconButton(onClick = { onCreateDocument(null) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.NoteAdd, "New document", tint = docTheme.linkColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { onCreateFolder(null) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.CreateNewFolder, "New folder", tint = docTheme.linkColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = ws::toggleSort, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Sort,
                        "Sort: ${ws.sortOption.label}",
                        tint = docTheme.linkColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                val allExpanded = folders.isNotEmpty() && ws.expandedFolderIds.size >= folders.size
                IconButton(
                    onClick = { ws.expandOrCollapseAll(folders.mapTo(HashSet()) { it.id }) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        if (allExpanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                        if (allExpanded) "Collapse all folders" else "Expand all folders",
                        tint = docTheme.linkColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarBulkActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val resolvedTint = if (enabled) tint else docTheme.mutedTextColor.copy(alpha = 0.45f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = label, tint = resolvedTint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontSize = 10.sp),
            color = resolvedTint,
            maxLines = 1
        )
    }
}

@Composable
private fun SidebarEmptyText(text: String) {
    val docTheme = LocalDocumentTheme.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
        color = docTheme.mutedTextColor,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 20.dp)
    )
}

@Composable
private fun SidebarFolderRow(
    folder: DocumentFolder,
    depth: Int,
    expanded: Boolean,
    selectionMode: Boolean = false,
    folderDocCount: Int = 0,
    allFolderDocsSelected: Boolean = false,
    onToggleSelectFolderDocs: () -> Unit = {},
    onToggle: () -> Unit,
    onCreateDocInside: () -> Unit,
    onCreateSubfolder: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onToggle)
            .padding(start = (4 + depth.coerceAtMost(6) * 14).dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
    ) {
        Icon(
            imageVector = if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
            contentDescription = null,
            tint = docTheme.mutedTextColor,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(2.dp))
        Icon(
            imageVector = if (expanded) Icons.Default.FolderOpen else Icons.Default.Folder,
            contentDescription = null,
            tint = parseHexColor(folder.colorHex),
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = folder.name,
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
            fontWeight = FontWeight.Medium,
            color = docTheme.bodyTextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selectionMode) {
            if (folderDocCount > 0) {
                IconButton(onClick = onToggleSelectFolderDocs, modifier = Modifier.size(24.dp)) {
                    Icon(
                        imageVector = if (allFolderDocsSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = if (allFolderDocsSelected) "Deselect folder documents" else "Select folder documents",
                        tint = if (allFolderDocsSelected) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        } else {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.MoreHoriz, "Folder options", tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("New document here") }, onClick = { menuOpen = false; onCreateDocInside() })
                    DropdownMenuItem(text = { Text("New subfolder") }, onClick = { menuOpen = false; onCreateSubfolder() })
                    DropdownMenuItem(text = { Text("Rename / Color") }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(text = { Text("Move folder") }, onClick = { menuOpen = false; onMove() })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Delete folder", color = docTheme.dangerColor) }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidebarDocRow(
    doc: DocumentSummary,
    depth: Int,
    isActive: Boolean,
    subtitle: String? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onOpen: () -> Unit,
    onLongClick: () -> Unit = {},
    onOpenInSplit: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onShareMarkdown: () -> Unit,
    onSaveAsMarkdown: () -> Unit,
    onSharePdf: () -> Unit,
    onSaveAsPdf: () -> Unit,
    onTrash: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var menuOpen by remember { mutableStateOf(false) }
    val bg = when {
        selectionMode && isSelected -> docTheme.linkColor.copy(alpha = 0.16f)
        !selectionMode && isActive -> docTheme.activePillBackground
        else -> Color.Transparent
    }
    val fg = if (!selectionMode && isActive) docTheme.activePillContent else docTheme.bodyTextColor
    val iconTint = if (!selectionMode && isActive) docTheme.activePillContent else docTheme.mutedTextColor

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .combinedClickable(onClick = onOpen, onLongClick = onLongClick)
            .padding(start = (18 + depth.coerceAtMost(6) * 14).dp, end = 2.dp, top = 5.dp, bottom = 5.dp)
    ) {
        if (selectionMode) {
            Icon(
                imageVector = if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                contentDescription = if (isSelected) "Selected" else "Not selected",
                tint = if (isSelected) docTheme.linkColor else docTheme.mutedTextColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Icon(
            imageVector = if (doc.favorite) Icons.Default.Star else Icons.Outlined.Article,
            contentDescription = null,
            tint = if (doc.favorite && (selectionMode || !isActive)) docTheme.linkColor else iconTint,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = doc.title.ifBlank { "Untitled document" },
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                fontWeight = if ((selectionMode && isSelected) || (!selectionMode && isActive)) FontWeight.SemiBold else FontWeight.Normal,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontSize = 10.sp),
                    color = if (!selectionMode && isActive) docTheme.activePillContent.copy(alpha = 0.8f) else docTheme.mutedTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SyncStatusDot(doc.isSynced, Modifier.padding(end = if (selectionMode) 6.dp else 2.dp))
        if (!selectionMode) {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.MoreHoriz, "Document options", tint = iconTint, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Open in Split Pane") },
                        leadingIcon = { Icon(Icons.Outlined.VerticalSplit, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onOpenInSplit() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (doc.favorite) "Remove from Favorites" else "Add to Favorites") },
                        leadingIcon = { Icon(if (doc.favorite) Icons.Default.Star else Icons.Default.StarOutline, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onToggleFavorite() }
                    )
                    DropdownMenuItem(
                        text = { Text("Move to folder") },
                        leadingIcon = { Icon(Icons.Outlined.Folder, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onMove() }
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        onClick = { menuOpen = false; onDuplicate() }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Share Markdown") },
                        leadingIcon = { Icon(Icons.Outlined.Share, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onShareMarkdown() }
                    )
                    DropdownMenuItem(
                        text = { Text("Save as Markdown") },
                        onClick = { menuOpen = false; onSaveAsMarkdown() }
                    )
                    DropdownMenuItem(
                        text = { Text("Share PDF") },
                        leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onSharePdf() }
                    )
                    DropdownMenuItem(
                        text = { Text("Save as PDF") },
                        onClick = { menuOpen = false; onSaveAsPdf() }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Move to Trash", color = docTheme.dangerColor) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = docTheme.dangerColor, modifier = Modifier.size(18.dp)) },
                        onClick = { menuOpen = false; onTrash() }
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarTrashRow(
    doc: DocumentSummary,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(docTheme.elevatedSurface.copy(alpha = 0.45f))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Icon(Icons.Outlined.Article, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(7.dp))
        Text(
            text = doc.title.ifBlank { "Untitled document" },
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
            color = docTheme.bodyTextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onRestore, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.Restore, "Restore document", tint = docTheme.mutedTextColor, modifier = Modifier.size(16.dp))
        }
        IconButton(onClick = onDeleteForever, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.DeleteForever, "Delete forever", tint = docTheme.dangerColor, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun DocumentActiveEditorArea(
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
            DocumentPaneHost(
                ws = ws,
                slot = DocumentPaneSlot.PRIMARY,
                isWide = isWide,
                isSplitOpen = false,
                isFocusedPane = true,
                documentsById = documentsById,
                foldersById = foldersById,
                docIndex = docIndex,
                autoCorrectEnabled = autoCorrectEnabled,
                onOpenSidebarDrawer = onOpenSidebarDrawer,
                onOpenQuickSwitcher = onOpenQuickSwitcher,
                onOpenOutline = { onOpenOutline(DocumentPaneSlot.PRIMARY) },
                onOpenLocalGraph = onOpenLocalGraph,
                onToggleFavorite = onToggleFavorite,
                onMoveDocument = onMoveDocument,
                onDuplicateDocument = onDuplicateDocument,
                onShareMarkdown = onShareMarkdown,
                onSaveAsMarkdown = onSaveAsMarkdown,
                onSharePdf = onSharePdf,
                onSaveAsPdf = onSaveAsPdf,
                onTrashDocument = onTrashDocument,
                onOpenPalette = { onOpenPalette(DocumentPaneSlot.PRIMARY, it) },
                onOpenHelp = onOpenHelp,
                paletteRequest = paletteRequest?.takeIf { it.first == DocumentPaneSlot.PRIMARY }?.second,
                onPaletteHandled = onPaletteHandled,
                helpRequest = helpRequest,
                onHelpHandled = onHelpHandled,
                jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == DocumentPaneSlot.PRIMARY }?.second,
                onJumpToHeadingHandled = onJumpToHeadingHandled,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else {
            val firstSlot = if (ws.panesSwapped) DocumentPaneSlot.SECONDARY else DocumentPaneSlot.PRIMARY
            val secondSlot = if (ws.panesSwapped) DocumentPaneSlot.PRIMARY else DocumentPaneSlot.SECONDARY
            val ratio = ws.splitRatio.coerceIn(0.28f, 0.72f)

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (isWide) {
                    val totalPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                    Row(Modifier.fillMaxSize()) {
                        DocumentPaneHost(
                            ws = ws,
                            slot = firstSlot,
                            isWide = true,
                            isSplitOpen = true,
                            isFocusedPane = ws.activePane == firstSlot,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            autoCorrectEnabled = autoCorrectEnabled,
                            onOpenSidebarDrawer = onOpenSidebarDrawer,
                            onOpenQuickSwitcher = onOpenQuickSwitcher,
                            onOpenOutline = { onOpenOutline(firstSlot) },
                            onOpenLocalGraph = onOpenLocalGraph,
                            onToggleFavorite = onToggleFavorite,
                            onMoveDocument = onMoveDocument,
                            onDuplicateDocument = onDuplicateDocument,
                            onShareMarkdown = onShareMarkdown,
                            onSaveAsMarkdown = onSaveAsMarkdown,
                            onSharePdf = onSharePdf,
                            onSaveAsPdf = onSaveAsPdf,
                            onTrashDocument = onTrashDocument,
                            onOpenPalette = { onOpenPalette(firstSlot, it) },
                            onOpenHelp = onOpenHelp,
                            paletteRequest = paletteRequest?.takeIf { it.first == firstSlot }?.second,
                            onPaletteHandled = onPaletteHandled,
                            helpRequest = helpRequest && ws.activePane == firstSlot,
                            onHelpHandled = onHelpHandled,
                            jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == firstSlot }?.second,
                            onJumpToHeadingHandled = onJumpToHeadingHandled,
                            modifier = Modifier.weight(ratio).fillMaxHeight()
                        )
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
                        DocumentPaneHost(
                            ws = ws,
                            slot = secondSlot,
                            isWide = true,
                            isSplitOpen = true,
                            isFocusedPane = ws.activePane == secondSlot,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            autoCorrectEnabled = autoCorrectEnabled,
                            onOpenSidebarDrawer = onOpenSidebarDrawer,
                            onOpenQuickSwitcher = onOpenQuickSwitcher,
                            onOpenOutline = { onOpenOutline(secondSlot) },
                            onOpenLocalGraph = onOpenLocalGraph,
                            onToggleFavorite = onToggleFavorite,
                            onMoveDocument = onMoveDocument,
                            onDuplicateDocument = onDuplicateDocument,
                            onShareMarkdown = onShareMarkdown,
                            onSaveAsMarkdown = onSaveAsMarkdown,
                            onSharePdf = onSharePdf,
                            onSaveAsPdf = onSaveAsPdf,
                            onTrashDocument = onTrashDocument,
                            onOpenPalette = { onOpenPalette(secondSlot, it) },
                            onOpenHelp = onOpenHelp,
                            paletteRequest = paletteRequest?.takeIf { it.first == secondSlot }?.second,
                            onPaletteHandled = onPaletteHandled,
                            helpRequest = helpRequest && ws.activePane == secondSlot,
                            onHelpHandled = onHelpHandled,
                            jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == secondSlot }?.second,
                            onJumpToHeadingHandled = onJumpToHeadingHandled,
                            modifier = Modifier.weight(1f - ratio).fillMaxHeight()
                        )
                    }
                } else {
                    val totalPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                    Column(Modifier.fillMaxSize()) {
                        DocumentPaneHost(
                            ws = ws,
                            slot = firstSlot,
                            isWide = false,
                            isSplitOpen = true,
                            isFocusedPane = ws.activePane == firstSlot,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            autoCorrectEnabled = autoCorrectEnabled,
                            onOpenSidebarDrawer = onOpenSidebarDrawer,
                            onOpenQuickSwitcher = onOpenQuickSwitcher,
                            onOpenOutline = { onOpenOutline(firstSlot) },
                            onOpenLocalGraph = onOpenLocalGraph,
                            onToggleFavorite = onToggleFavorite,
                            onMoveDocument = onMoveDocument,
                            onDuplicateDocument = onDuplicateDocument,
                            onShareMarkdown = onShareMarkdown,
                            onSaveAsMarkdown = onSaveAsMarkdown,
                            onSharePdf = onSharePdf,
                            onSaveAsPdf = onSaveAsPdf,
                            onTrashDocument = onTrashDocument,
                            onOpenPalette = { onOpenPalette(firstSlot, it) },
                            onOpenHelp = onOpenHelp,
                            paletteRequest = paletteRequest?.takeIf { it.first == firstSlot }?.second,
                            onPaletteHandled = onPaletteHandled,
                            helpRequest = helpRequest && ws.activePane == firstSlot,
                            onHelpHandled = onHelpHandled,
                            jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == firstSlot }?.second,
                            onJumpToHeadingHandled = onJumpToHeadingHandled,
                            modifier = Modifier.weight(ratio).fillMaxWidth()
                        )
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
                        DocumentPaneHost(
                            ws = ws,
                            slot = secondSlot,
                            isWide = false,
                            isSplitOpen = true,
                            isFocusedPane = ws.activePane == secondSlot,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            autoCorrectEnabled = autoCorrectEnabled,
                            onOpenSidebarDrawer = onOpenSidebarDrawer,
                            onOpenQuickSwitcher = onOpenQuickSwitcher,
                            onOpenOutline = { onOpenOutline(secondSlot) },
                            onOpenLocalGraph = onOpenLocalGraph,
                            onToggleFavorite = onToggleFavorite,
                            onMoveDocument = onMoveDocument,
                            onDuplicateDocument = onDuplicateDocument,
                            onShareMarkdown = onShareMarkdown,
                            onSaveAsMarkdown = onSaveAsMarkdown,
                            onSharePdf = onSharePdf,
                            onSaveAsPdf = onSaveAsPdf,
                            onTrashDocument = onTrashDocument,
                            onOpenPalette = { onOpenPalette(secondSlot, it) },
                            onOpenHelp = onOpenHelp,
                            paletteRequest = paletteRequest?.takeIf { it.first == secondSlot }?.second,
                            onPaletteHandled = onPaletteHandled,
                            helpRequest = helpRequest && ws.activePane == secondSlot,
                            onHelpHandled = onHelpHandled,
                            jumpToHeadingBlockId = jumpToHeadingRequest?.takeIf { it.first == secondSlot }?.second,
                            onJumpToHeadingHandled = onJumpToHeadingHandled,
                            modifier = Modifier.weight(1f - ratio).fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DocumentPaneHost(
    ws: DocumentsWorkspaceViewModel,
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
    val vm = ws.vmFor(slot)
    val doc = vm.document
    val docSummary = doc?.id?.let { documentsById[it] }
    var moreMenuOpen by remember(slot) { mutableStateOf(false) }
    var isReaderMode by remember(slot) { mutableStateOf(false) }
    var findBarOpen by remember(slot, doc?.id) { mutableStateOf(false) }
    var propertiesRequest by remember(slot) { mutableIntStateOf(0) }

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
private fun DocumentsLaunchPane(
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

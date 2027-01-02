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
    val folderError by ws.folderStore.error.collectAsState()
    val storeError by ws.store.error.collectAsState()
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

    val movableEditorArea = remember(ws) {
        movableContentOf<ActiveEditorArgs> { args ->
            DocumentActiveEditorArea(
                ws = ws,
                isWide = args.isWide,
                tabsState = args.tabsState,
                documentsById = args.documentsById,
                foldersById = args.foldersById,
                docIndex = args.docIndex,
                onOpenSidebarDrawer = args.onOpenSidebarDrawer,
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
                paletteRequest = args.paletteRequest,
                onPaletteHandled = { pendingPaletteRequest = null },
                helpRequest = args.helpRequest,
                onHelpHandled = { showHelpRequest = false },
                jumpToHeadingRequest = args.jumpToHeadingRequest,
                onJumpToHeadingHandled = { jumpToHeadingRequest = null }
            )
        }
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
                        movableEditorArea(
                            ActiveEditorArgs(
                                isWide = true,
                                tabsState = tabsState,
                                documentsById = documentsById,
                                foldersById = foldersById,
                                docIndex = docIndex,
                                onOpenSidebarDrawer = { ws.sidebarVisible = !ws.sidebarVisible },
                                paletteRequest = pendingPaletteRequest,
                                helpRequest = showHelpRequest,
                                jumpToHeadingRequest = jumpToHeadingRequest
                            )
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
                    movableEditorArea(
                        ActiveEditorArgs(
                            isWide = false,
                            tabsState = tabsState,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            docIndex = docIndex,
                            onOpenSidebarDrawer = { scope.launch { drawerState.open() } },
                            paletteRequest = pendingPaletteRequest,
                            helpRequest = showHelpRequest,
                            jumpToHeadingRequest = jumpToHeadingRequest
                        )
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

    folderError?.let { message ->
        AlertDialog(
            onDismissRequest = { ws.folderStore.error.value = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Document folders") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { ws.folderStore.error.value = null }) { Text("OK") }
            }
        )
    }

    if (folderError == null && ws.activeDocId == null) {
        storeError?.let { message ->
            AlertDialog(
                onDismissRequest = { ws.store.error.value = null },
                containerColor = docTheme.editorCanvas,
                title = { Text("Documents") },
                text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = { ws.store.error.value = null }) { Text("OK") }
                }
            )
        }
    }
}

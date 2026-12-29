package com.noteit.app.documents

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MenuOpen
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tab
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    val folders by ws.folderStore.folders.collectAsState()
    val tabsState by ws.tabsManager.state.collectAsState()

    val activeDocs = remember(summaries) { summaries.filterNot { it.deleted } }
    val trashedDocs = remember(summaries) { summaries.filter { it.deleted } }
    val documentsById = remember(activeDocs) { activeDocs.associateBy { it.id } }
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val favoriteDocs = remember(activeDocs) { activeDocs.filter { it.favorite } }

    var showOpenTabPicker by remember { mutableStateOf(false) }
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
    var pendingPaletteRequest by remember { mutableStateOf<String?>(null) }
    var showHelpRequest by remember { mutableStateOf(false) }
    var showWritingGuide by remember { mutableStateOf(false) }

    var pendingSaveMdDocId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSavePdfDocId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingImportFolderId by rememberSaveable { mutableStateOf<String?>(null) }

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
    DisposableEffect(ws.documentVm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> ws.documentVm.leave()
                Lifecycle.Event.ON_START -> {
                    if (ws.activeDocId != null) {
                        ws.container.driveSyncManager.setEditorActive(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            ws.documentVm.leave()
        }
    }

    val sidebarContent: @Composable (onItemSelected: () -> Unit) -> Unit = { onItemSelected ->
        DocumentsSidebarPanel(
            ws = ws,
            activeDocs = activeDocs,
            favoriteDocs = favoriteDocs,
            trashedDocs = trashedDocs,
            folders = folders,
            foldersById = foldersById,
            onOpenDocument = { id ->
                ws.openDocument(id)
                onItemSelected()
            },
            onCreateDocument = { folderId ->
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
            onOpenWritingGuide = { showWritingGuide = true }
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
            Row(Modifier.fillMaxSize()) {
                DocumentsIconRail(
                    sidebarVisible = ws.sidebarVisible,
                    mode = ws.sidebarMode,
                    trashCount = trashedDocs.size,
                    onBackToLibrary = {
                        ws.documentVm.leave()
                        onBackToLibrary()
                    },
                    onToggleSidebar = { ws.sidebarVisible = !ws.sidebarVisible },
                    onSelectMode = { mode ->
                        ws.sidebarMode = mode
                        if (!ws.sidebarVisible) ws.sidebarVisible = true
                    },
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
                    if (ws.activeDocId != null) {
                        DocumentActiveEditorPane(
                            ws = ws,
                            isWide = true,
                            tabsState = tabsState,
                            documentsById = documentsById,
                            foldersById = foldersById,
                            onOpenSidebarDrawer = { ws.sidebarVisible = !ws.sidebarVisible },
                            onOpenTabPicker = { showOpenTabPicker = true },
                            onToggleFavorite = ws::toggleFavorite,
                            onMoveDocument = { moveDocTarget = it },
                            onDuplicateDocument = ws::duplicateDocument,
                            onShareMarkdown = ::shareMarkdown,
                            onSaveAsMarkdown = ::saveAsMarkdown,
                            onSharePdf = ::sharePdf,
                            onSaveAsPdf = ::saveAsPdf,
                            onTrashDocument = { trashDocTarget = it },
                            onOpenPalette = { pendingPaletteRequest = it },
                            onOpenHelp = { showWritingGuide = true },
                            paletteRequest = pendingPaletteRequest,
                            onPaletteHandled = { pendingPaletteRequest = null },
                            helpRequest = showHelpRequest,
                            onHelpHandled = { showHelpRequest = false }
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
            BackHandler(enabled = drawerState.isOpen || ws.activeDocId != null) {
                if (drawerState.isOpen) {
                    scope.launch { drawerState.close() }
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
                                ws.documentVm.leave()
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
                if (ws.activeDocId != null) {
                    DocumentActiveEditorPane(
                        ws = ws,
                        isWide = false,
                        tabsState = tabsState,
                        documentsById = documentsById,
                        foldersById = foldersById,
                        onOpenSidebarDrawer = { scope.launch { drawerState.open() } },
                        onOpenTabPicker = { showOpenTabPicker = true },
                        onToggleFavorite = ws::toggleFavorite,
                        onMoveDocument = { moveDocTarget = it },
                        onDuplicateDocument = ws::duplicateDocument,
                        onShareMarkdown = ::shareMarkdown,
                        onSaveAsMarkdown = ::saveAsMarkdown,
                        onSharePdf = ::sharePdf,
                        onSaveAsPdf = ::saveAsPdf,
                        onTrashDocument = { trashDocTarget = it },
                        onOpenPalette = { pendingPaletteRequest = it },
                        onOpenHelp = { showWritingGuide = true },
                        paletteRequest = pendingPaletteRequest,
                        onPaletteHandled = { pendingPaletteRequest = null },
                        helpRequest = showHelpRequest,
                        onHelpHandled = { showHelpRequest = false }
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
                                ws.documentVm.leave()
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
    onBackToLibrary: () -> Unit,
    onToggleSidebar: () -> Unit,
    onSelectMode: (DocumentSidebarMode) -> Unit,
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
        Box {
            RailIconButton(
                Icons.Default.DeleteOutline,
                "Trash",
                sidebarVisible && mode == DocumentSidebarMode.TRASH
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
        Spacer(Modifier.weight(1f))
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
    folders: List<DocumentFolder>,
    foldersById: Map<String, DocumentFolder>,
    onOpenDocument: (String) -> Unit,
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
    onOpenWritingGuide: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var modeMenuOpen by remember { mutableStateOf(false) }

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

    Column(Modifier.fillMaxSize()) {
        // Header: Title + counts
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
            IconButton(onClick = onManageFolders, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Outlined.Settings, "Manage folders", tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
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
                        DocumentSidebarMode.TRASH -> Icons.Default.DeleteOutline
                    }
                    Icon(modeIcon, null, tint = docTheme.mutedTextColor, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (ws.sidebarMode) {
                            DocumentSidebarMode.FILES -> "Files"
                            DocumentSidebarMode.FAVORITES -> "Favorites (${favoriteDocs.size})"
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
                        DocumentSidebarMode.TRASH -> trashedDocs.size
                    }
                    DropdownMenuItem(
                        text = { Text("${entry.label} ($count)") },
                        leadingIcon = {
                            Icon(
                                when (entry) {
                                    DocumentSidebarMode.FILES -> Icons.Outlined.Folder
                                    DocumentSidebarMode.FAVORITES -> Icons.Default.StarOutline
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
                                    isActive = doc.id == ws.activeDocId,
                                    subtitle = doc.folderId?.let { foldersById[it]?.name },
                                    onOpen = { onOpenDocument(doc.id) },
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
                                item(key = "folder-${folder.id}") {
                                    SidebarFolderRow(
                                        folder = folder,
                                        depth = row.depth,
                                        expanded = isExpanded,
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
                                            isActive = doc.id == ws.activeDocId,
                                            onOpen = { onOpenDocument(doc.id) },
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
                                    isActive = doc.id == ws.activeDocId,
                                    onOpen = { onOpenDocument(doc.id) },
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
                                isActive = doc.id == ws.activeDocId,
                                subtitle = doc.folderId?.let { foldersById[it]?.name },
                                onOpen = { onOpenDocument(doc.id) },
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

        // Writing guide & shortcuts button
        HorizontalDivider(color = docTheme.hairlineBorder)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenWritingGuide)
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = null,
                tint = docTheme.linkColor,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Writing guide & shortcuts",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.bodyTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Bottom 4-icon action bar (New Doc, New Folder, Sort, Expand/Collapse All)
        HorizontalDivider(color = docTheme.hairlineBorder)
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

@Composable
private fun SidebarDocRow(
    doc: DocumentSummary,
    depth: Int,
    isActive: Boolean,
    subtitle: String? = null,
    onOpen: () -> Unit,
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
    val bg = if (isActive) docTheme.activePillBackground else Color.Transparent
    val fg = if (isActive) docTheme.activePillContent else docTheme.bodyTextColor
    val iconTint = if (isActive) docTheme.activePillContent else docTheme.mutedTextColor

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(onClick = onOpen)
            .padding(start = (18 + depth.coerceAtMost(6) * 14).dp, end = 2.dp, top = 5.dp, bottom = 5.dp)
    ) {
        Icon(
            imageVector = if (doc.favorite) Icons.Default.Star else Icons.Outlined.Article,
            contentDescription = null,
            tint = if (doc.favorite && !isActive) docTheme.linkColor else iconTint,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = doc.title.ifBlank { "Untitled document" },
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontSize = 10.sp),
                    color = if (isActive) docTheme.activePillContent.copy(alpha = 0.8f) else docTheme.mutedTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SyncStatusDot(doc.isSynced, Modifier.padding(end = 2.dp))
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Default.MoreHoriz, "Document options", tint = iconTint, modifier = Modifier.size(15.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
private fun DocumentActiveEditorPane(
    ws: DocumentsWorkspaceViewModel,
    isWide: Boolean,
    tabsState: DocumentTabsState,
    documentsById: Map<String, DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    onOpenSidebarDrawer: () -> Unit,
    onOpenTabPicker: () -> Unit,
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
    onHelpHandled: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val doc = ws.documentVm.document
    val docSummary = doc?.id?.let { documentsById[it] }
    val autoCorrectEnabled by ws.documentAutoCorrectEnabled.collectAsState()
    var moreMenuOpen by remember { mutableStateOf(false) }
    var isReaderMode by remember { mutableStateOf(false) }
    var findBarOpen by remember(doc?.id) { mutableStateOf(false) }
    var propertiesRequest by remember { mutableIntStateOf(0) }

    val breadcrumb = remember(doc?.folderId, doc?.title, foldersById) {
        val folderPath = doc?.folderId
            ?.let { DocumentFolderLogic.breadcrumbs(it, foldersById) }
            .orEmpty()
            .joinToString(" / ") { it.name }
        val title = doc?.title?.ifBlank { "Untitled document" } ?: "Document"
        if (folderPath.isNotEmpty()) "$folderPath / $title" else title
    }

    Column(Modifier.fillMaxSize().background(docTheme.editorCanvas)) {
        if (tabsState.tabs.isNotEmpty()) {
            DocumentTabBar(
                tabs = tabsState.tabs,
                activeDocId = ws.activeDocId ?: tabsState.activeDocId,
                documentsById = documentsById,
                onSelectTab = { ws.openDocument(it) },
                onCloseTab = { ws.closeTab(it) },
                onOpenTabPicker = onOpenTabPicker,
                onReorderTab = ws.tabsManager::reorderTab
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
            if (!isWide) {
                IconButton(onClick = onOpenSidebarDrawer, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Menu, "Documents sidebar", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
            }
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
            Text(
                text = breadcrumb,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
            if (doc != null) {
                if (!isReaderMode) {
                    IconButton(onClick = { findBarOpen = !findBarOpen }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Find and replace",
                            tint = if (findBarOpen) docTheme.linkColor else docTheme.mutedTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = {
                        isReaderMode = !isReaderMode
                        if (isReaderMode) findBarOpen = false
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (isReaderMode) Icons.Default.Edit else Icons.Default.Visibility,
                        contentDescription = if (isReaderMode) "Switch to edit mode" else "Switch to reader mode",
                        tint = if (isReaderMode) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { onToggleFavorite(doc.id) }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = if (doc.favorite) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = if (doc.favorite) "Remove from favorites" else "Add to favorites",
                        tint = if (doc.favorite) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Box {
                IconButton(
                    enabled = doc != null,
                    onClick = { moreMenuOpen = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.MoreHoriz, "Document options", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                    val current = doc ?: return@DropdownMenu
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

        DocumentEditorBody(
            vm = ws.documentVm,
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

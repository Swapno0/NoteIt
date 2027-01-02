package com.noteit.app.ui.library

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.noteit.app.ui.components.dismissKeyboardOnOutsideTouch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.core.content.FileProvider
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.local.isCalendarDailyNote
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.data.repository.toDocumentFolder
import com.noteit.app.documents.DocumentGraphScreen
import com.noteit.app.documents.DocumentMarkdownExporter
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.documents.GraphScopeMode
import com.noteit.app.documents.documentColors
import com.noteit.app.ui.databases.CreateDatabaseDialog
import com.noteit.app.model.ThemeMode
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.model.InkColorPalette
import com.noteit.app.ui.editor.InkPalettePicker
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncStatus
import com.noteit.app.pdf.BatchFileExporter
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.SyncStatusDot
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.WarningAmber
import com.noteit.app.update.UpdateCheckState
import kotlinx.coroutines.launch

sealed interface WorkspaceDestination {
    data object Notes : WorkspaceDestination
    data object Graph : WorkspaceDestination
    data object Calendar : WorkspaceDestination
    data class Database(val databaseId: String) : WorkspaceDestination
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    openTabCount: Int = 0,
    onResumeTabs: () -> Unit = {},
    onOpenNotebook: (String) -> Unit,
    onOpenDocument: (String) -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenDocuments: () -> Unit = {},
    databaseContent: @Composable (databaseId: String, isWideScreen: Boolean) -> Unit = { _, _ -> },
    calendarContent: @Composable (isWideScreen: Boolean, onOpenDatabase: (String) -> Unit) -> Unit = { _, _ -> }
) {
    val state by viewModel.uiState.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    var dismissUpdateBanner by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }

    var activeDestination by remember { mutableStateOf<WorkspaceDestination>(WorkspaceDestination.Notes) }
    var newDatabaseFolderId by remember { mutableStateOf<String?>(null) }
    var moveDatabaseTarget by remember { mutableStateOf<UserDatabaseEntity?>(null) }
    var showNewDatabaseDialog by remember { mutableStateOf(false) }
    var editDatabaseTarget by remember { mutableStateOf<UserDatabaseEntity?>(null) }

    var showNewNotebookDialog by remember { mutableStateOf(false) }
    var showCreateMenu by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderParentId by remember { mutableStateOf<String?>(null) }
    var renameNotebookTarget by remember { mutableStateOf<NotebookEntity?>(null) }
    var moveNotebookTarget by remember { mutableStateOf<NotebookEntity?>(null) }
    var renameDocumentTarget by remember { mutableStateOf<DocumentSummary?>(null) }
    var moveDocumentTarget by remember { mutableStateOf<DocumentSummary?>(null) }
    var renameFolderTarget by remember { mutableStateOf<FolderEntity?>(null) }
    var moveFolderTarget by remember { mutableStateOf<FolderEntity?>(null) }
    val sidebar by viewModel.sidebar.collectAsState()
    var customizeSidebar by remember { mutableStateOf(false) }
    var manageFolders by remember { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    var selectionMode by remember { mutableStateOf(false) }
    var selectedNotebookIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedDocumentIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedFolderIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkMoveDialog by remember { mutableStateOf(false) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }
    var showBulkPermanentDeleteConfirm by remember { mutableStateOf(false) }
    var confirmTrashNotebook by remember { mutableStateOf<NotebookEntity?>(null) }
    var confirmDeleteForeverNotebook by remember { mutableStateOf<NotebookEntity?>(null) }
    var confirmTrashDocument by remember { mutableStateOf<DocumentSummary?>(null) }
    var confirmDeleteForeverDocument by remember { mutableStateOf<DocumentSummary?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmDeleteFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var confirmDeleteDatabase by remember { mutableStateOf<UserDatabaseEntity?>(null) }

    fun exitSelectionMode() {
        selectionMode = false
        selectedNotebookIds = emptySet()
        selectedDocumentIds = emptySet()
        selectedFolderIds = emptySet()
    }

    fun toggleNotebookSelection(id: String) {
        selectedNotebookIds = if (id in selectedNotebookIds) selectedNotebookIds - id else selectedNotebookIds + id
    }

    fun toggleDocumentSelection(id: String) {
        selectedDocumentIds = if (id in selectedDocumentIds) selectedDocumentIds - id else selectedDocumentIds + id
    }

    fun toggleFolderSelection(id: String) {
        selectedFolderIds = if (id in selectedFolderIds) selectedFolderIds - id else selectedFolderIds + id
    }

    BackHandler(enabled = (activeDestination is WorkspaceDestination.Database || activeDestination == WorkspaceDestination.Graph) && drawerState.isClosed) {
        activeDestination = WorkspaceDestination.Notes
    }

    BackHandler(enabled = selectionMode) {
        exitSelectionMode()
    }

    LaunchedEffect(state.filter, state.selectedFolderId, activeDestination) {
        exitSelectionMode()
    }

    LaunchedEffect(state.notebooks, state.documents, state.childFolders) {
        if (selectionMode) {
            val validNbIds = state.notebooks.mapTo(HashSet()) { it.id }
            val validDocIds = state.documents.mapTo(HashSet()) { it.id }
            val validFolderIds = state.childFolders.mapTo(HashSet()) { it.id }
            val prunedNb = selectedNotebookIds.intersect(validNbIds)
            val prunedDocs = selectedDocumentIds.intersect(validDocIds)
            val prunedFolders = selectedFolderIds.intersect(validFolderIds)
            if (prunedNb.size != selectedNotebookIds.size) selectedNotebookIds = prunedNb
            if (prunedDocs.size != selectedDocumentIds.size) selectedDocumentIds = prunedDocs
            if (prunedFolders.size != selectedFolderIds.size) selectedFolderIds = prunedFolders
        }
    }

    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.importPdf(uri) { nbId -> onOpenNotebook(nbId) }
        }
    }

    val markdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importMarkdown(uri) { docId -> onOpenDocument(docId) }
        }
    }

    LaunchedEffect(state.hasOfflineEdits) {
        if (state.hasOfflineEdits) {
            snackbarHostState.showSnackbar("Offline edits saved in Trash. Restore them to keep a separate notebook.")
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }

    var pendingSavePdfId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveDocPdfId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveDocMdId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBatchPdfNbIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var pendingBatchPdfDocIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var showBatchPdfMenu by remember { mutableStateOf(false) }
    val batchExportProgress by viewModel.batchExportProgress.collectAsState()

    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val targetId = pendingSavePdfId
        pendingSavePdfId = null
        if (uri != null && targetId != null) {
            viewModel.saveNotebookPdfToUri(targetId, uri)
        }
    }

    val saveDocPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val targetId = pendingSaveDocPdfId
        pendingSaveDocPdfId = null
        if (uri != null && targetId != null) {
            viewModel.saveDocumentPdfToUri(targetId, uri)
        }
    }

    val saveDocMdLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val targetId = pendingSaveDocMdId
        pendingSaveDocMdId = null
        if (uri != null && targetId != null) {
            viewModel.saveDocumentMarkdownToUri(targetId, uri)
        }
    }

    val batchPdfTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val nbIds = pendingBatchPdfNbIds
        val docIds = pendingBatchPdfDocIds
        pendingBatchPdfNbIds = emptyList()
        pendingBatchPdfDocIds = emptyList()
        if (treeUri != null && (nbIds.isNotEmpty() || docIds.isNotEmpty())) {
            viewModel.downloadSelectedPdfToTree(nbIds, docIds, treeUri)
            exitSelectionMode()
        }
    }

    fun sharePdfFile(file: java.io.File) {
        PdfExportManager.sharePdfFile(context, file)
    }

    fun shareMarkdownFile(file: java.io.File) {
        DocumentMarkdownExporter.shareMarkdownFile(context, file)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().dismissKeyboardOnOutsideTouch()) {
        val isWideScreen = maxWidth >= 720.dp
        val railOnly = !isWideScreen || sidebar.collapsed
        val background = if (state.preferences.themeMode == ThemeMode.DARK) Color.Black
            else MaterialTheme.colorScheme.background
        val panel = libraryPanelColor(state.preferences.themeMode)
        val panelShape = MaterialTheme.shapes.extraLarge

        val toggleSidebar: () -> Unit = {
            if (isWideScreen) viewModel.toggleSidebar()
            else scope.launch { if (drawerState.isOpen) drawerState.close() else drawerState.open() }
        }
        val sidebarContent: @Composable (Boolean, Float) -> Unit = { collapsed, expandFraction ->
            LibrarySidebar(
                onOpenDocuments = {
                    if (!isWideScreen) scope.launch { drawerState.close() }
                    onOpenDocuments()
                },
                onNewDatabase = {
                    newDatabaseFolderId = null
                    showNewDatabaseDialog = true
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                state = state,
                activeDestination = activeDestination,
                hidden = sidebar.hidden,
                collapsed = collapsed,
                expandFraction = expandFraction,
                onToggleSidebar = toggleSidebar,
                onManage = {
                    if (!isWideScreen) scope.launch { drawerState.close() }
                    manageFolders = true
                },
                onSelectFilter = {
                    activeDestination = WorkspaceDestination.Notes
                    viewModel.selectFilter(it)
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                onSelectCalendar = {
                    activeDestination = WorkspaceDestination.Calendar
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                onSelectDatabase = { dbId ->
                    activeDestination = WorkspaceDestination.Database(dbId)
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                onEditDatabase = { editDatabaseTarget = it },
                onMoveDatabase = { moveDatabaseTarget = it },
                onToggleDatabaseCalendar = { viewModel.toggleDatabaseShowInCalendar(it.id, it.showInCalendar) },
                onDeleteDatabase = { target ->
                    confirmDeleteDatabase = target
                },
                onSelectFolder = {
                    activeDestination = WorkspaceDestination.Notes
                    viewModel.selectFolder(it)
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                onOpenNotebook = { id ->
                    if (!isWideScreen) scope.launch { drawerState.close() }
                    onOpenNotebook(id)
                },
                onOpenDocument = { id ->
                    if (!isWideScreen) scope.launch { drawerState.close() }
                    onOpenDocument(id)
                },
                onSelectGraph = {
                    activeDestination = WorkspaceDestination.Graph
                    if (!isWideScreen) scope.launch { drawerState.close() }
                },
                onNewSubfolder = { parentId ->
                    newFolderParentId = parentId
                    showNewFolderDialog = true
                },
                onRenameFolder = { renameFolderTarget = it },
                onDeleteFolder = { confirmDeleteFolder = it },
                onSyncNow = {
                    if (state.preferences.googleAccountEmail.isNullOrBlank()) {
                        onOpenSettings()
                    } else {
                        viewModel.syncNow()
                    }
                },
                onOpenSettings = {
                    if (!isWideScreen) scope.launch { drawerState.close() }
                    onOpenSettings()
                }
            )
        }

        val mainContent: @Composable () -> Unit = {
            val totalSelected = selectedNotebookIds.size + selectedDocumentIds.size + selectedFolderIds.size
            val selectedNotebooks = remember(state.notebooks, selectedNotebookIds) {
                state.notebooks.filter { it.id in selectedNotebookIds }
            }
            val selectedDocuments = remember(state.documents, selectedDocumentIds) {
                state.documents.filter { it.id in selectedDocumentIds }
            }
            val allVisibleSelected = (state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty() || state.documents.isNotEmpty()) &&
                state.childFolders.all { it.id in selectedFolderIds } &&
                state.notebooks.all { it.id in selectedNotebookIds } &&
                state.documents.all { it.id in selectedDocumentIds }

            Scaffold(
                containerColor = background,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                floatingActionButton = {
                    if (state.filter != LibraryFilter.TRASH && !selectionMode) {
                        Box {
                            FloatingActionButton(
                                onClick = { showCreateMenu = true },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                shape = MaterialTheme.shapes.large
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Create")
                            }
                            DropdownMenu(
                                expanded = showCreateMenu,
                                onDismissRequest = { showCreateMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("New Notebook") },
                                    leadingIcon = { Icon(Icons.Outlined.Description, null) },
                                    onClick = {
                                        showCreateMenu = false
                                        showNewNotebookDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("New Document") },
                                    leadingIcon = { Icon(Icons.Outlined.Article, null) },
                                    onClick = {
                                        showCreateMenu = false
                                        viewModel.createDocument { docId -> onOpenDocument(docId) }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("New Folder") },
                                    leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) },
                                    onClick = {
                                        showCreateMenu = false
                                        newFolderParentId = state.selectedFolderId
                                        showNewFolderDialog = true
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Import PDF") },
                                    leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) },
                                    onClick = {
                                        showCreateMenu = false
                                        pdfLauncher.launch(arrayOf("application/pdf"))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Import Markdown (.md)") },
                                    leadingIcon = { Icon(Icons.Default.UploadFile, null) },
                                    onClick = {
                                        showCreateMenu = false
                                        markdownLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream"))
                                    }
                                )
                            }
                        }
                    }
                },
                bottomBar = {
                    if (selectionMode && totalSelected > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            tonalElevation = 6.dp,
                            shadowElevation = 8.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.filter == LibraryFilter.TRASH) {
                                    TextButton(onClick = {
                                        viewModel.restoreSelectedFromTrash(selectedNotebookIds, selectedDocumentIds)
                                        exitSelectionMode()
                                    }) {
                                        Icon(Icons.Default.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Restore")
                                    }
                                    TextButton(onClick = { showBulkPermanentDeleteConfirm = true }) {
                                        Icon(
                                            Icons.Default.DeleteForever,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Delete Forever", color = MaterialTheme.colorScheme.error)
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (selectedNotebookIds.isEmpty() && selectedDocumentIds.isEmpty() && selectedFolderIds.size == 1) {
                                            TextButton(
                                                onClick = {
                                                    renameFolderTarget = state.childFolders.firstOrNull { it.id in selectedFolderIds }
                                                    exitSelectionMode()
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Icon(Icons.Default.DriveFileRenameOutline, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Rename", maxLines = 1)
                                            }
                                        }
                                        val canMoveAny = selectedFolderIds.isNotEmpty() ||
                                            selectedDocumentIds.isNotEmpty() ||
                                            selectedNotebooks.any { !it.isDatabaseNotebook }
                                        TextButton(
                                            enabled = canMoveAny,
                                            onClick = { showBulkMoveDialog = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Move", maxLines = 1)
                                        }
                                        val hasExportableItems = selectedNotebookIds.isNotEmpty() || selectedDocumentIds.isNotEmpty()
                                        if (hasExportableItems) {
                                            val pdfNbIds = selectedNotebooks.map { it.id }
                                            val pdfDocIds = selectedDocuments.map { it.id }
                                            val totalExport = pdfNbIds.size + pdfDocIds.size
                                            val pdfLabel = if (selectedFolderIds.isNotEmpty()) "PDF ($totalExport)" else "PDF"
                                            Box {
                                                TextButton(
                                                    enabled = batchExportProgress == null,
                                                    onClick = {
                                                        if (BatchFileExporter.canSaveDirectlyToDownloads()) {
                                                            showBatchPdfMenu = true
                                                        } else {
                                                            pendingBatchPdfNbIds = pdfNbIds
                                                            pendingBatchPdfDocIds = pdfDocIds
                                                            batchPdfTreeLauncher.launch(null)
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                                ) {
                                                    Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(pdfLabel, maxLines = 1)
                                                }
                                                DropdownMenu(
                                                    expanded = showBatchPdfMenu,
                                                    onDismissRequest = { showBatchPdfMenu = false }
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text("Save to Downloads/NoteIt") },
                                                        leadingIcon = { Icon(Icons.Default.Download, null, Modifier.size(18.dp)) },
                                                        onClick = {
                                                            showBatchPdfMenu = false
                                                            viewModel.downloadSelectedPdfToDownloads(pdfNbIds, pdfDocIds)
                                                            exitSelectionMode()
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Choose folder…") },
                                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null, Modifier.size(18.dp)) },
                                                        onClick = {
                                                            showBatchPdfMenu = false
                                                            pendingBatchPdfNbIds = pdfNbIds
                                                            pendingBatchPdfDocIds = pdfDocIds
                                                            batchPdfTreeLauncher.launch(null)
                                                        }
                                                    )
                                                }
                                            }
                                            val allFav = selectedNotebooks.all { it.isFavorite } &&
                                                selectedDocuments.all { it.favorite }
                                            TextButton(
                                                onClick = {
                                                    viewModel.setFavoriteForSelected(selectedNotebookIds, selectedDocumentIds, !allFav)
                                                    exitSelectionMode()
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Icon(
                                                    if (allFav) Icons.Default.Star else Icons.Default.StarOutline,
                                                    contentDescription = null,
                                                    tint = if (allFav) WarningAmber else MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(if (allFav) "Unstar" else "Star", maxLines = 1)
                                            }
                                            TextButton(
                                                onClick = {
                                                    viewModel.duplicateSelected(selectedNotebookIds, selectedDocumentIds)
                                                    exitSelectionMode()
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Duplicate", maxLines = 1)
                                            }
                                        }
                                        TextButton(
                                            onClick = { showBulkDeleteConfirm = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text("Delete", color = MaterialTheme.colorScheme.error, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    // Header / Toolbar (switches to contextual multi-select bar when selectionMode is active)
                    Surface(
                        color = if (selectionMode) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                    ) {
                        if (selectionMode) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                            ) {
                                IconButton(onClick = { exitSelectionMode() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Cancel selection")
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "$totalSelected selected",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    if ((selectedFolderIds.isNotEmpty() && (selectedNotebookIds.isNotEmpty() || selectedDocumentIds.isNotEmpty())) ||
                                        (selectedNotebookIds.isNotEmpty() && selectedDocumentIds.isNotEmpty())
                                    ) {
                                        val parts = buildList {
                                            if (selectedFolderIds.isNotEmpty()) add("${selectedFolderIds.size} folder(s)")
                                            if (selectedNotebookIds.isNotEmpty()) add("${selectedNotebookIds.size} note(s)")
                                            if (selectedDocumentIds.isNotEmpty()) add("${selectedDocumentIds.size} doc(s)")
                                        }
                                        Text(
                                            text = parts.joinToString(", "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                TextButton(onClick = {
                                    if (allVisibleSelected) {
                                        selectedFolderIds = emptySet()
                                        selectedNotebookIds = emptySet()
                                        selectedDocumentIds = emptySet()
                                    } else {
                                        selectedFolderIds = state.childFolders.mapTo(HashSet()) { it.id }
                                        selectedNotebookIds = state.notebooks.mapTo(HashSet()) { it.id }
                                        selectedDocumentIds = state.documents.mapTo(HashSet()) { it.id }
                                    }
                                }) {
                                    Text(
                                        if (allVisibleSelected) "Clear" else "Select All",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        } else {
                            LibraryTopBar(
                                state = state,
                                openTabCount = openTabCount,
                                onResumeTabs = onResumeTabs,
                                onSelectFolder = viewModel::selectFolder,
                                onQuery = viewModel::setSearchQuery,
                                onSelect = { selectionMode = true },
                                onNewFolder = {
                                    newFolderParentId = state.selectedFolderId
                                    showNewFolderDialog = true
                                },
                                onNewDatabase = {
                                    newDatabaseFolderId = state.selectedFolderId
                                    showNewDatabaseDialog = true
                                },
                                onManageFolders = { manageFolders = true },
                                onCustomize = { customizeSidebar = true },
                                onImport = { pdfLauncher.launch(arrayOf("application/pdf")) },
                                onImportMarkdown = {
                                    markdownLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream"))
                                },
                                onNewDocument = {
                                    viewModel.createDocument { docId -> onOpenDocument(docId) }
                                },
                                onSort = viewModel::setSortOption,
                                onToggleView = viewModel::toggleViewMode,
                                onSettings = onOpenSettings,
                                onEmptyTrash = { confirmEmptyTrash = true }
                            )
                        }
                    }

                    // Batch PDF export progress banner
                    batchExportProgress?.let { progress ->
                        val currentIndex = (progress.completed + 1).coerceAtMost(progress.total)
                        val fraction = if (progress.total > 0) {
                            (progress.completed.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Outlined.PictureAsPdf,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Downloading ${progress.formatLabel} ($currentIndex/${progress.total}): ${progress.currentTitle}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { viewModel.cancelBatchExport() },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                    ) {
                                        Text("Cancel")
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // Compact update notification pill when a newer GitHub Release is available
                    val availableUpdate = updateState as? UpdateCheckState.UpdateAvailable
                    if (availableUpdate != null && !dismissUpdateBanner) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    "New NoteIt update available (${availableUpdate.release.versionTag})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = onOpenSettings,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("Update")
                                }
                                TextButton(onClick = { dismissUpdateBanner = true }) {
                                    Text("Later")
                                }
                            }
                        }
                    }

                    val databaseItem: @Composable (UserDatabaseEntity) -> Unit = { database ->
                        DatabaseShelfItem(
                            database = database,
                            onOpen = { activeDestination = WorkspaceDestination.Database(database.id) },
                            onEdit = { editDatabaseTarget = database },
                            onMove = { moveDatabaseTarget = database },
                            onDelete = { confirmDeleteDatabase = database }
                        )
                    }

                    // Main shelf area
                    if (state.childFolders.isEmpty() && state.shelfEntries.isEmpty()) {
                        EmptyShelfState(
                            filter = state.filter,
                            hasSearch = state.searchQuery.isNotBlank(),
                            onCreateNotebook = { showNewNotebookDialog = true },
                            onCreateDocument = { viewModel.createDocument { docId -> onOpenDocument(docId) } },
                            onImportPdf = { pdfLauncher.launch(arrayOf("application/pdf")) }
                        )
                    } else {
                        val gridView = state.isGridView
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            // Folder rows have their own density, independent of notebook grid/list mode.
                            val inset = if (maxWidth >= 480.dp) 20.dp else 12.dp
                            val folderWidth = if (isWideScreen && railOnly) 120.dp else 112.dp
                            val gap = if (isWideScreen && railOnly) 26.dp else 16.dp
                            val perRow = ((maxWidth - inset * 2 + gap) / (folderWidth + gap)).toInt().coerceAtLeast(1)
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 165.dp),
                                contentPadding = PaddingValues(horizontal = inset, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                val folders = state.childFolders
                                items(
                                    count = (folders.size + perRow - 1) / perRow,
                                    key = { "folder-row-${folders[it * perRow].id}" },
                                    span = { GridItemSpan(maxLineSpan) }
                                ) { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                        val first = row * perRow
                                        for (i in first until minOf(first + perRow, folders.size)) {
                                            val folder = folders[i]
                                            FolderTile(
                                                folder = folder,
                                                width = folderWidth,
                                                selectionMode = selectionMode,
                                                isSelected = folder.id in selectedFolderIds,
                                                onClick = {
                                                    if (selectionMode) toggleFolderSelection(folder.id)
                                                    else viewModel.selectFolder(folder.id)
                                                },
                                                onLongClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    if (!selectionMode) selectionMode = true
                                                    toggleFolderSelection(folder.id)
                                                }
                                            )
                                        }
                                    }
                                }
                                if (state.shelfEntries.isNotEmpty()) {
                                    if (state.filter != LibraryFilter.HOME) {
                                        item(key = "hdr-items", span = { GridItemSpan(maxLineSpan) }) {
                                            ShelfSectionHeader(
                                                title = if (state.filter == LibraryFilter.PDFS) "PDFs" else "Notes & Documents",
                                                count = state.shelfEntries.size,
                                                topSpacing = state.childFolders.isNotEmpty()
                                            )
                                        }
                                    }
                                    items(
                                        state.shelfEntries,
                                        key = { it.key },
                                        span = { GridItemSpan(if (gridView) 1 else maxLineSpan) }
                                    ) { entry ->
                                        when (entry) {
                                            is LibraryShelfEntry.NotebookEntry -> {
                                                val nb = entry.notebook
                                                NotebookShelfItem(
                                                    grid = gridView,
                                                    notebook = nb,
                                                    isTrash = state.filter == LibraryFilter.TRASH,
                                                    selectionMode = selectionMode,
                                                    isSelected = nb.id in selectedNotebookIds,
                                                    onClick = {
                                                        if (selectionMode) toggleNotebookSelection(nb.id)
                                                        else if (state.filter != LibraryFilter.TRASH) onOpenNotebook(nb.id)
                                                    },
                                                    onLongClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        if (!selectionMode) selectionMode = true
                                                        toggleNotebookSelection(nb.id)
                                                    },
                                                    onFavorite = { viewModel.toggleFavorite(nb) },
                                                    onRename = { renameNotebookTarget = nb },
                                                    onMove = { moveNotebookTarget = nb },
                                                    onDuplicate = { viewModel.duplicateNotebook(nb.id) },
                                                    onExportPdf = { viewModel.exportPdfToCache(nb.id) { sharePdfFile(it) } },
                                                    onSaveAsPdf = {
                                                        pendingSavePdfId = nb.id
                                                        savePdfLauncher.launch(PdfExportManager.suggestedPdfFileName(nb.title))
                                                    },
                                                    onTrash = { confirmTrashNotebook = nb },
                                                    onRestore = { viewModel.restoreFromTrash(nb.id) },
                                                    onDeleteForever = { confirmDeleteForeverNotebook = nb }
                                                )
                                            }
                                            is LibraryShelfEntry.DocumentEntry -> {
                                                val doc = entry.document
                                                DocumentShelfItem(
                                                    grid = gridView,
                                                    document = doc,
                                                    isTrash = state.filter == LibraryFilter.TRASH,
                                                    selectionMode = selectionMode,
                                                    isSelected = doc.id in selectedDocumentIds,
                                                    onClick = {
                                                        if (selectionMode) toggleDocumentSelection(doc.id)
                                                        else if (state.filter != LibraryFilter.TRASH) onOpenDocument(doc.id)
                                                    },
                                                    onLongClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        if (!selectionMode) selectionMode = true
                                                        toggleDocumentSelection(doc.id)
                                                    },
                                                    onFavorite = { viewModel.toggleDocumentFavorite(doc.id) },
                                                    onRename = { renameDocumentTarget = doc },
                                                    onMove = { moveDocumentTarget = doc },
                                                    onDuplicate = { viewModel.duplicateDocument(doc.id) },
                                                    onExportPdf = { viewModel.exportDocumentPdfToCache(doc.id) { sharePdfFile(it) } },
                                                    onSaveAsPdf = {
                                                        pendingSaveDocPdfId = doc.id
                                                        saveDocPdfLauncher.launch(PdfExportManager.suggestedPdfFileName(doc.title, fallback = "document"))
                                                    },
                                                    onExportMarkdown = { viewModel.exportDocumentMarkdownToCache(doc.id) { shareMarkdownFile(it) } },
                                                    onSaveAsMarkdown = {
                                                        pendingSaveDocMdId = doc.id
                                                        saveDocMdLauncher.launch(DocumentMarkdownExporter.suggestedMarkdownFileName(doc.title, fallback = "document"))
                                                    },
                                                    onTrash = { confirmTrashDocument = doc },
                                                    onRestore = { viewModel.restoreDocumentFromTrash(doc.id) },
                                                    onDeleteForever = { confirmDeleteForeverDocument = doc }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val activeBody: @Composable () -> Unit = {
            when (val dest = activeDestination) {
                WorkspaceDestination.Notes -> mainContent()
                WorkspaceDestination.Graph -> {
                    val docFoldersById = remember(state.folders) {
                        state.folders.associate { it.id to it.toDocumentFolder() }
                    }
                    DocumentGraphScreen(
                        activeDocs = state.allDocuments,
                        docIndex = state.docIndex,
                        foldersById = docFoldersById,
                        initialScope = GraphScopeMode.GLOBAL,
                        initialLocalDocId = null,
                        isWide = isWideScreen,
                        onClose = { activeDestination = WorkspaceDestination.Notes },
                        onOpenDocument = { id -> onOpenDocument(id) },
                        onOpenInSplit = { id -> onOpenDocument(id) },
                        onCreateDocument = { title ->
                            viewModel.createDocument(title = title) { newId -> onOpenDocument(newId) }
                        }
                    )
                }
                WorkspaceDestination.Calendar -> calendarContent(isWideScreen) { dbId ->
                    activeDestination = WorkspaceDestination.Database(dbId)
                }
                is WorkspaceDestination.Database -> databaseContent(dest.databaseId, isWideScreen)
            }
        }

        val workspace: @Composable () -> Unit = {
            Row(Modifier.fillMaxSize().background(background)) {
                val safeArea = Modifier.windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                )
                if (!isWideScreen) {
                    Box(safeArea.width(56.dp).fillMaxHeight()) {
                        sidebarContent(true, 0f)
                    }
                } else {
                    val expandFraction by animateFloatAsState(
                        targetValue = if (sidebar.collapsed) 0f else 1f,
                        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                        label = "sidebarExpand"
                    )
                    val sidebarWidth = lerpDp(64.dp, 300.dp, expandFraction)
                    val panelColor = lerpColor(Color.Transparent, panel, expandFraction)
                    Surface(
                        modifier = safeArea.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)
                            .width(sidebarWidth).fillMaxHeight(),
                        shape = panelShape,
                        color = panelColor
                    ) { sidebarContent(sidebar.collapsed, expandFraction) }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) { activeBody() }
            }
        }
        if (isWideScreen) {
            workspace()
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 10.dp, vertical = 8.dp).width(300.dp),
                        drawerShape = panelShape,
                        drawerContainerColor = panel,
                        windowInsets = WindowInsets(0, 0, 0, 0)
                    ) { sidebarContent(false, 1f) }
                }
            ) { workspace() }
        }
    }

    if (customizeSidebar) {
        CustomizeSidebarDialog(
            hidden = sidebar.hidden,
            onDismiss = { customizeSidebar = false },
            onSave = {
                viewModel.setHiddenSidebarItems(it)
                customizeSidebar = false
            }
        )
    }

    if (manageFolders) {
        ManageFoldersDialog(
            folders = state.folders,
            onDismiss = { manageFolders = false },
            onCreate = { parentId ->
                newFolderParentId = parentId
                showNewFolderDialog = true
            },
            onRename = { renameFolderTarget = it },
            onMove = { moveFolderTarget = it },
            onDelete = { confirmDeleteFolder = it },
            onReorder = viewModel::reorderFolder,
            onMoveAndReorder = viewModel::moveAndReorderFolder
        )
    }

    if (showNewDatabaseDialog) {
        CreateDatabaseDialog(
            onDismiss = { showNewDatabaseDialog = false },
            onConfirm = { name, icon, colorHex, template ->
                showNewDatabaseDialog = false
                viewModel.createDatabase(name, icon, colorHex, template, newDatabaseFolderId) { dbId ->
                    activeDestination = WorkspaceDestination.Database(dbId)
                    if (drawerState.isOpen) scope.launch { drawerState.close() }
                }
            }
        )
    }

    editDatabaseTarget?.let { target ->
        CreateDatabaseDialog(
            dialogTitle = "Edit Database",
            initialName = target.name,
            initialIcon = target.icon,
            initialColor = target.colorHex,
            showTemplates = false,
            onDismiss = { editDatabaseTarget = null },
            onConfirm = { name, icon, colorHex, _ ->
                viewModel.updateDatabaseAppearance(target.id, name, icon, colorHex)
                editDatabaseTarget = null
            }
        )
    }

    if (showNewNotebookDialog) {
        NewNotebookDialog(
            defaultTemplate = state.preferences.defaultTemplate,
            defaultPaperColorHex = state.preferences.defaultPaperColorHex,
            onDismiss = { showNewNotebookDialog = false },
            onCreate = { title, coverHex, style, template, paperHex, isLandscape, pages, notionStarter ->
                showNewNotebookDialog = false
                viewModel.createNotebook(title, coverHex, style, template, paperHex, isLandscape, pages, notionStarter) { id ->
                    onOpenNotebook(id)
                }
            }
        )
    }

    if (showNewFolderDialog) {
        AppearanceDialog(
            savedColors = state.preferences.savedInkColors,
            onSetSaved = viewModel::setSavedColor,
            dialogTitle = if (newFolderParentId != null) "New Subfolder" else "New Folder",
            initialName = "",
            initialColor = "#4F46E5",
            onDismiss = {
                showNewFolderDialog = false
                newFolderParentId = null
            },
            onConfirm = { name, colorHex ->
                val parentId = newFolderParentId
                showNewFolderDialog = false
                newFolderParentId = null
                viewModel.createFolder(name, colorHex, parentId)
            }
        )
    }

    renameFolderTarget?.let { target ->
        AppearanceDialog(
            savedColors = state.preferences.savedInkColors,
            onSetSaved = viewModel::setSavedColor,
            dialogTitle = "Edit Folder",
            initialName = target.name,
            initialColor = target.colorHex,
            onDismiss = { renameFolderTarget = null },
            onConfirm = { newName, color ->
                viewModel.updateFolderAppearance(target.id, newName, color)
                renameFolderTarget = null
            }
        )
    }

    renameNotebookTarget?.let { target ->
        AppearanceDialog(
            savedColors = state.preferences.savedInkColors,
            onSetSaved = viewModel::setSavedColor,
            dialogTitle = "Edit Notebook",
            initialName = target.title,
            initialColor = target.coverColorHex,
            onDismiss = { renameNotebookTarget = null },
            onConfirm = { newName, color ->
                viewModel.updateNotebookAppearance(target.id, newName, color)
                renameNotebookTarget = null
            }
        )
    }

    renameDocumentTarget?.let { target ->
        var titleDraft by remember(target.id) { mutableStateOf(target.title) }
        var colorKey by remember(target.id) { mutableStateOf(target.coverColor) }
        val colorOptions = remember { documentColors.entries.filter { it.key != "default" } }
        AlertDialog(
            onDismissRequest = { renameDocumentTarget = null },
            title = { Text("Edit Document") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Accent Color", style = MaterialTheme.typography.labelMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        colorOptions.forEach { (key, color) ->
                            val selected = key == colorKey
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(
                                        width = if (selected) 3.dp else 0.dp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        shape = CircleShape
                                    )
                                    .clickable { colorKey = key }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = titleDraft.isNotBlank(),
                    onClick = {
                        viewModel.updateDocumentAppearance(target.id, titleDraft.trim(), colorKey)
                        renameDocumentTarget = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameDocumentTarget = null }) { Text("Cancel") }
            }
        )
    }

    moveDocumentTarget?.let { target ->
        MoveToFolderDialog(
            dialogTitle = "Move Document",
            folders = state.folders,
            currentFolderId = target.folderId,
            onDismiss = { moveDocumentTarget = null },
            onSelect = { folderId ->
                viewModel.moveDocument(target.id, folderId)
                moveDocumentTarget = null
            }
        )
    }

    moveDatabaseTarget?.let { target ->
        MoveToFolderDialog(
            dialogTitle = "Move Database",
            folders = state.folders,
            currentFolderId = target.folderId,
            onDismiss = { moveDatabaseTarget = null },
            onSelect = { folderId ->
                viewModel.moveDatabase(target.id, folderId)
                moveDatabaseTarget = null
            }
        )
    }

    moveNotebookTarget?.let { target ->
        MoveToFolderDialog(
            dialogTitle = "Move Notebook",
            folders = state.folders,
            currentFolderId = target.folderId,
            onDismiss = { moveNotebookTarget = null },
            onSelect = { folderId ->
                viewModel.moveNotebook(target.id, folderId)
                moveNotebookTarget = null
            }
        )
    }

    moveFolderTarget?.let { target ->
        val excluded = remember(target.id, state.folders) {
            NoteRepository.invalidMoveTargetFolderIds(setOf(target.id), state.folders)
        }
        MoveToFolderDialog(
            dialogTitle = "Move Folder",
            folders = state.folders,
            currentFolderId = target.parentFolderId,
            excludedFolderIds = excluded,
            onDismiss = { moveFolderTarget = null },
            onSelect = { parentId ->
                viewModel.moveFolder(target.id, parentId)
                moveFolderTarget = null
            }
        )
    }

    if (showBulkMoveDialog) {
        val excluded = remember(selectedFolderIds, state.folders) {
            NoteRepository.invalidMoveTargetFolderIds(selectedFolderIds, state.folders)
        }
        val count = selectedNotebookIds.size + selectedDocumentIds.size + selectedFolderIds.size
        MoveToFolderDialog(
            dialogTitle = "Move $count item(s)",
            folders = state.folders,
            currentFolderId = state.selectedFolderId,
            excludedFolderIds = excluded,
            onDismiss = { showBulkMoveDialog = false },
            onSelect = { targetId ->
                viewModel.moveSelectedItems(selectedNotebookIds, selectedFolderIds, targetId, selectedDocumentIds)
                showBulkMoveDialog = false
                exitSelectionMode()
            }
        )
    }

    if (showBulkDeleteConfirm) {
        val nbCount = selectedNotebookIds.size
        val docCount = selectedDocumentIds.size
        val folderCount = selectedFolderIds.size
        val message = buildString {
            val parts = mutableListOf<String>()
            if (nbCount > 0) parts.add("$nbCount notebook(s)")
            if (docCount > 0) parts.add("$docCount document(s)")
            if (parts.isNotEmpty()) append("${parts.joinToString(" and ")} will be moved to Trash.")
            if (parts.isNotEmpty() && folderCount > 0) append("\n")
            if (folderCount > 0) {
                append("$folderCount folder(s) will be removed (unselected items and subfolders inside them will safely move to Home).")
            }
        }
        ConfirmDeleteDialog(
            title = "Delete Selected Items?",
            message = message,
            confirmLabel = "Delete",
            onConfirm = {
                viewModel.trashSelectedItems(selectedNotebookIds, selectedFolderIds, selectedDocumentIds)
                showBulkDeleteConfirm = false
                exitSelectionMode()
            },
            onDismiss = { showBulkDeleteConfirm = false }
        )
    }

    if (showBulkPermanentDeleteConfirm) {
        val total = selectedNotebookIds.size + selectedDocumentIds.size
        ConfirmDeleteDialog(
            title = "Delete Forever?",
            message = "Permanently delete $total item(s)? This cannot be undone.",
            confirmLabel = "Delete Forever",
            onConfirm = {
                viewModel.deleteSelectedPermanently(selectedNotebookIds, selectedDocumentIds)
                showBulkPermanentDeleteConfirm = false
                exitSelectionMode()
            },
            onDismiss = { showBulkPermanentDeleteConfirm = false }
        )
    }

    confirmTrashDocument?.let { doc ->
        val label = doc.title.ifBlank { "Untitled document" }
        ConfirmDeleteDialog(
            title = "Move to Trash?",
            message = "Move \"$label\" to Trash?",
            confirmLabel = "Move to Trash",
            onConfirm = {
                viewModel.moveDocumentToTrash(doc.id)
                confirmTrashDocument = null
            },
            onDismiss = { confirmTrashDocument = null }
        )
    }

    confirmDeleteForeverDocument?.let { doc ->
        val label = doc.title.ifBlank { "Untitled document" }
        ConfirmDeleteDialog(
            title = "Delete Forever?",
            message = "Permanently delete \"$label\"? This cannot be undone.",
            confirmLabel = "Delete Forever",
            onConfirm = {
                viewModel.deleteDocumentPermanently(doc.id)
                confirmDeleteForeverDocument = null
            },
            onDismiss = { confirmDeleteForeverDocument = null }
        )
    }

    confirmTrashNotebook?.let { nb ->
        ConfirmDeleteDialog(
            title = "Move to Trash?",
            message = "Move \"${nb.title}\" to Trash?",
            confirmLabel = "Move to Trash",
            onConfirm = {
                viewModel.moveToTrash(nb.id)
                confirmTrashNotebook = null
            },
            onDismiss = { confirmTrashNotebook = null }
        )
    }

    confirmDeleteForeverNotebook?.let { nb ->
        ConfirmDeleteDialog(
            title = "Delete Forever?",
            message = "Permanently delete \"${nb.title}\"? This cannot be undone.",
            confirmLabel = "Delete Forever",
            onConfirm = {
                viewModel.deletePermanently(nb.id)
                confirmDeleteForeverNotebook = null
            },
            onDismiss = { confirmDeleteForeverNotebook = null }
        )
    }

    if (confirmEmptyTrash) {
        ConfirmDeleteDialog(
            title = "Empty Trash?",
            message = if (state.hasOfflineEdits) {
                "Trash includes offline edits saved only on this device. Permanently delete all ${state.trashCount} item(s)?"
            } else {
                "Permanently delete all ${state.trashCount} item(s) in Trash? This cannot be undone."
            },
            confirmLabel = "Empty Trash",
            onConfirm = {
                viewModel.emptyTrash()
                confirmEmptyTrash = false
            },
            onDismiss = { confirmEmptyTrash = false }
        )
    }

    confirmDeleteFolder?.let { folder ->
        ConfirmDeleteDialog(
            title = "Remove Folder?",
            message = "Remove folder \"${folder.name}\"? Any notes and subfolders inside it will safely move to Home.",
            confirmLabel = "Remove",
            onConfirm = {
                viewModel.deleteFolder(folder.id)
                confirmDeleteFolder = null
            },
            onDismiss = { confirmDeleteFolder = null }
        )
    }

    confirmDeleteDatabase?.let { target ->
        ConfirmDeleteDialog(
            title = "Delete Database?",
            message = "Delete \"${target.name}\"? All entries and database notebooks inside it will be deleted.",
            confirmLabel = "Delete",
            onConfirm = {
                if ((activeDestination as? WorkspaceDestination.Database)?.databaseId == target.id) {
                    activeDestination = WorkspaceDestination.Notes
                }
                viewModel.deleteDatabase(target.id)
                confirmDeleteDatabase = null
            },
            onDismiss = { confirmDeleteDatabase = null }
        )
    }
}

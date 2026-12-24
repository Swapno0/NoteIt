package com.noteit.app.ui.library

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.noteit.app.R
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.local.isCalendarDailyNote
import com.noteit.app.data.local.isHiddenFromHome
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.ui.databases.CreateDatabaseDialog
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.model.InkColorPalette
import com.noteit.app.ui.editor.InkPalettePicker
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncStatus
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.formatRelativeTime
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DriveBlue
import com.noteit.app.ui.theme.SuccessGreen
import com.noteit.app.ui.theme.WarningAmber
import com.noteit.app.update.UpdateCheckState
import kotlinx.coroutines.launch

sealed interface WorkspaceDestination {
    data object Notes : WorkspaceDestination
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
    onOpenSettings: () -> Unit,
    databaseContent: @Composable (databaseId: String, isWideScreen: Boolean, onOpenDrawer: () -> Unit) -> Unit = { _, _, _ -> },
    calendarContent: @Composable (isWideScreen: Boolean, onOpenDrawer: () -> Unit, onOpenDatabase: (String) -> Unit) -> Unit = { _, _, _ -> }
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
    var showCreateMenu by remember { mutableStateOf(false) }
    var showNewDatabaseDialog by remember { mutableStateOf(false) }
    var editDatabaseTarget by remember { mutableStateOf<UserDatabaseEntity?>(null) }

    var showNewNotebookDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderParentId by remember { mutableStateOf<String?>(null) }
    var renameNotebookTarget by remember { mutableStateOf<NotebookEntity?>(null) }
    var moveNotebookTarget by remember { mutableStateOf<NotebookEntity?>(null) }
    var renameFolderTarget by remember { mutableStateOf<FolderEntity?>(null) }
    var moveFolderTarget by remember { mutableStateOf<FolderEntity?>(null) }
    var showSortMenu by remember { mutableStateOf(false) }
    var dismissRestoreBanner by remember { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    var selectionMode by remember { mutableStateOf(false) }
    var selectedNotebookIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedFolderIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkMoveDialog by remember { mutableStateOf(false) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }
    var showBulkPermanentDeleteConfirm by remember { mutableStateOf(false) }
    var confirmTrashNotebook by remember { mutableStateOf<NotebookEntity?>(null) }
    var confirmDeleteForeverNotebook by remember { mutableStateOf<NotebookEntity?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmDeleteFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var confirmDeleteDatabase by remember { mutableStateOf<UserDatabaseEntity?>(null) }

    fun exitSelectionMode() {
        selectionMode = false
        selectedNotebookIds = emptySet()
        selectedFolderIds = emptySet()
    }

    fun toggleNotebookSelection(id: String) {
        selectedNotebookIds = if (id in selectedNotebookIds) selectedNotebookIds - id else selectedNotebookIds + id
    }

    fun toggleFolderSelection(id: String) {
        selectedFolderIds = if (id in selectedFolderIds) selectedFolderIds - id else selectedFolderIds + id
    }

    BackHandler(enabled = activeDestination is WorkspaceDestination.Database && drawerState.isClosed) {
        activeDestination = WorkspaceDestination.Notes
    }

    BackHandler(enabled = selectionMode) {
        exitSelectionMode()
    }

    LaunchedEffect(state.filter, state.selectedFolderId, activeDestination) {
        exitSelectionMode()
    }

    LaunchedEffect(state.notebooks, state.childFolders) {
        if (selectionMode) {
            val validNbIds = state.notebooks.mapTo(HashSet()) { it.id }
            val validFolderIds = state.childFolders.mapTo(HashSet()) { it.id }
            val prunedNb = selectedNotebookIds.intersect(validNbIds)
            val prunedFolders = selectedFolderIds.intersect(validFolderIds)
            if (prunedNb.size != selectedNotebookIds.size) selectedNotebookIds = prunedNb
            if (prunedFolders.size != selectedFolderIds.size) selectedFolderIds = prunedFolders
        }
    }

    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleGoogleSignInResult(result.data)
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

    fun sharePdfFile(file: java.io.File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export PDF"))
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 720.dp

        val sidebarContent: @Composable () -> Unit = {
            LibrarySidebar(
                state = state,
                activeDestination = activeDestination,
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
                onNewDatabase = {
                    newDatabaseFolderId = state.selectedFolderId
                    showNewDatabaseDialog = true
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
                onNewFolder = {
                    newFolderParentId = state.selectedFolderId
                    showNewFolderDialog = true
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
            val totalSelected = selectedNotebookIds.size + selectedFolderIds.size
            val selectedNotebooks = remember(state.notebooks, selectedNotebookIds) {
                state.notebooks.filter { it.id in selectedNotebookIds }
            }
            val allVisibleSelected = (state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty()) &&
                state.childFolders.all { it.id in selectedFolderIds } &&
                state.notebooks.all { it.id in selectedNotebookIds }

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                floatingActionButton = {
                    if (state.filter != LibraryFilter.TRASH && !selectionMode) {
                        Box {
                            FloatingActionButton(
                                onClick = {
                                    if (state.filter == LibraryFilter.HOME) showCreateMenu = true
                                    else showNewNotebookDialog = true
                                },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Create")
                            }
                            DropdownMenu(expanded = showCreateMenu, onDismissRequest = { showCreateMenu = false }) {
                                DropdownMenuItem(text = { Text("New folder") }, onClick = {
                                    showCreateMenu = false
                                    newFolderParentId = state.selectedFolderId
                                    showNewFolderDialog = true
                                })
                                DropdownMenuItem(text = { Text("New notebook") }, onClick = {
                                    showCreateMenu = false
                                    showNewNotebookDialog = true
                                })
                                DropdownMenuItem(text = { Text("New database") }, onClick = {
                                    showCreateMenu = false
                                    newDatabaseFolderId = state.selectedFolderId
                                    showNewDatabaseDialog = true
                                })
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
                                        viewModel.restoreSelectedFromTrash(selectedNotebookIds)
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
                                    val canMoveAny = selectedFolderIds.isNotEmpty() || selectedNotebooks.any { !it.isDatabaseNotebook }
                                    TextButton(
                                        enabled = canMoveAny,
                                        onClick = { showBulkMoveDialog = true }
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Move")
                                    }
                                    if (selectedNotebookIds.isNotEmpty()) {
                                        val allFav = selectedNotebooks.isNotEmpty() && selectedNotebooks.all { it.isFavorite }
                                        TextButton(onClick = {
                                            viewModel.setFavoriteForNotebooks(selectedNotebookIds, !allFav)
                                            exitSelectionMode()
                                        }) {
                                            Icon(
                                                if (allFav) Icons.Default.Star else Icons.Default.StarOutline,
                                                contentDescription = null,
                                                tint = if (allFav) WarningAmber else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(if (allFav) "Unstar" else "Star")
                                        }
                                        TextButton(onClick = {
                                            viewModel.duplicateNotebooks(selectedNotebookIds)
                                            exitSelectionMode()
                                        }) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Duplicate")
                                        }
                                    }
                                    TextButton(onClick = { showBulkDeleteConfirm = true }) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Delete", color = MaterialTheme.colorScheme.error)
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
                        color = if (selectionMode) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        shadowElevation = 1.dp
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
                                    if (selectedFolderIds.isNotEmpty() && selectedNotebookIds.isNotEmpty()) {
                                        Text(
                                            text = "${selectedFolderIds.size} folder(s), ${selectedNotebookIds.size} note(s)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                TextButton(onClick = {
                                    if (allVisibleSelected) {
                                        selectedFolderIds = emptySet()
                                        selectedNotebookIds = emptySet()
                                    } else {
                                        selectedFolderIds = state.childFolders.mapTo(HashSet()) { it.id }
                                        selectedNotebookIds = state.notebooks.mapTo(HashSet()) { it.id }
                                    }
                                }) {
                                    Text(
                                        if (allVisibleSelected) "Clear" else "Select All",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (!isWideScreen) {
                                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                        Icon(Icons.Default.Menu, contentDescription = "Menu")
                                    }
                                }
                                // Breadcrumb / Title
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (state.breadcrumbs.isEmpty()) state.filter.label else "Home",
                                        style = if (state.breadcrumbs.isEmpty()) MaterialTheme.typography.headlineSmall
                                        else MaterialTheme.typography.titleMedium,
                                        color = if (state.breadcrumbs.isEmpty()) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.clickable {
                                            viewModel.selectFolder(null)
                                        }
                                    )
                                    state.breadcrumbs.forEachIndexed { idx, folder ->
                                        Icon(
                                            Icons.Default.ChevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        val isLast = idx == state.breadcrumbs.lastIndex
                                        Text(
                                            text = folder.name,
                                            style = if (isLast) MaterialTheme.typography.headlineSmall
                                            else MaterialTheme.typography.titleMedium,
                                            color = if (isLast) MaterialTheme.colorScheme.onSurface
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.clickable { viewModel.selectFolder(folder.id) }
                                        )
                                    }
                                }

                                // Quick actions
                                if (openTabCount > 0) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier
                                            .padding(end = 6.dp)
                                            .clickable { onResumeTabs() }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Tab,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                "Tabs ($openTabCount)",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }
                                if (state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty()) {
                                    IconButton(onClick = { selectionMode = true }) {
                                        Icon(Icons.Default.Checklist, contentDescription = "Select multiple")
                                    }
                                }
                                IconButton(onClick = {
                                    newFolderParentId = state.selectedFolderId
                                    showNewFolderDialog = true
                                }) {
                                    Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder")
                                }
                                IconButton(onClick = { pdfLauncher.launch(arrayOf("application/pdf")) }) {
                                    Icon(Icons.Default.UploadFile, contentDescription = "Import PDF")
                                }
                                Box {
                                    IconButton(onClick = { showSortMenu = true }) {
                                        Icon(Icons.Default.Sort, contentDescription = "Sort")
                                    }
                                    DropdownMenu(
                                        expanded = showSortMenu,
                                        onDismissRequest = { showSortMenu = false }
                                    ) {
                                        SortOption.entries.forEach { opt ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        opt.label,
                                                        fontWeight = if (opt == state.sortOption) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                },
                                                onClick = {
                                                    viewModel.setSortOption(opt)
                                                    showSortMenu = false
                                                }
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { viewModel.toggleViewMode() }) {
                                    Icon(
                                        if (state.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                                        contentDescription = "Toggle Grid/List"
                                    )
                                }
                                IconButton(onClick = onOpenSettings) {
                                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.searchQuery,
                                    onValueChange = { viewModel.setSearchQuery(it) },
                                    placeholder = { Text("Search notes, PDFs and databases…") },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp)
                                )
                                if (state.filter == LibraryFilter.TRASH && state.notebooks.isNotEmpty()) {
                                    OutlinedButton(onClick = { confirmEmptyTrash = true }) {
                                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Empty")
                                    }
                                }
                            }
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

                    // One-tap Google Drive account restore & sync banner (like Samsung Notes)
                    if (state.preferences.googleAccountEmail.isNullOrBlank() && !dismissRestoreBanner && state.filter == LibraryFilter.HOME) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    Icons.Default.CloudSync,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Restore & sync your folders with Google Drive",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "Sign in once — your folders, notes, PDFs & presets stay safe even if you uninstall.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { googleSignInLauncher.launch(viewModel.getGoogleSignInIntent()) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("Sign In")
                                }
                                TextButton(onClick = { dismissRestoreBanner = true }) {
                                    Text("Later")
                                }
                            }
                        }
                    } else if (state.syncState.isSyncing) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                state.syncState.progressMessage.ifBlank { "Syncing with Google Drive…" },
                                style = MaterialTheme.typography.labelMedium
                            )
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
                    if (state.childFolders.isEmpty() && state.notebooks.isEmpty() && state.childDatabases.isEmpty()) {
                        EmptyShelfState(
                            filter = state.filter,
                            hasSearch = state.searchQuery.isNotBlank(),
                            onCreateNotebook = { showNewNotebookDialog = true },
                            onImportPdf = { pdfLauncher.launch(arrayOf("application/pdf")) }
                        )
                    } else if (state.isGridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 165.dp),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (state.childFolders.isNotEmpty()) {
                                item(key = "hdr-folders", span = { GridItemSpan(maxLineSpan) }) {
                                    ShelfSectionHeader(title = "Folders", count = state.childFolders.size)
                                }
                                items(state.childFolders, key = { "folder-${it.id}" }) { folder ->
                                    FolderGridCard(
                                        folder = folder,
                                        noteCount = state.allNotebooks.count { it.folderId == folder.id },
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
                                        },
                                        onRename = { renameFolderTarget = folder },
                                        onMove = { moveFolderTarget = folder },
                                        onDelete = { confirmDeleteFolder = folder }
                                    )
                                }
                            }
                            if (state.notebooks.isNotEmpty()) {
                                item(key = "hdr-notebooks", span = { GridItemSpan(maxLineSpan) }) {
                                    ShelfSectionHeader(
                                        title = if (state.filter == LibraryFilter.TRASH) "Trash" else "Notebooks",
                                        count = state.notebooks.size,
                                        topSpacing = state.childFolders.isNotEmpty()
                                    )
                                }
                                items(state.notebooks, key = { "nb-${it.id}" }) { nb ->
                                NotebookGridCard(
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
                                    onTrash = { confirmTrashNotebook = nb },
                                    onRestore = { viewModel.restoreFromTrash(nb.id) },
                                    onDeleteForever = { confirmDeleteForeverNotebook = nb }
                                )
                                }
                            }
                            if (state.childDatabases.isNotEmpty() && !selectionMode) {
                                item(key = "hdr-databases", span = { GridItemSpan(maxLineSpan) }) {
                                    ShelfSectionHeader(
                                        title = "Databases",
                                        count = state.childDatabases.size,
                                        topSpacing = state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty()
                                    )
                                }
                                items(state.childDatabases, key = { "database-${it.id}" }) { database ->
                                    databaseItem(database)
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (state.childFolders.isNotEmpty()) {
                                item(key = "hdr-folders") {
                                    ShelfSectionHeader(title = "Folders", count = state.childFolders.size)
                                }
                                items(state.childFolders, key = { "folder-${it.id}" }) { folder ->
                                    FolderListRow(
                                        folder = folder,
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
                                        },
                                        onRename = { renameFolderTarget = folder },
                                        onMove = { moveFolderTarget = folder },
                                        onDelete = { confirmDeleteFolder = folder }
                                    )
                                }
                            }
                            if (state.notebooks.isNotEmpty()) {
                                item(key = "hdr-notebooks") {
                                    ShelfSectionHeader(
                                        title = if (state.filter == LibraryFilter.TRASH) "Trash" else "Notebooks",
                                        count = state.notebooks.size,
                                        topSpacing = state.childFolders.isNotEmpty()
                                    )
                                }
                            }
                            items(state.notebooks, key = { "nb-${it.id}" }) { nb ->
                                NotebookListRow(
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
                                    onTrash = { confirmTrashNotebook = nb },
                                    onRestore = { viewModel.restoreFromTrash(nb.id) },
                                    onDeleteForever = { confirmDeleteForeverNotebook = nb }
                                )
                            }
                            if (state.childDatabases.isNotEmpty() && !selectionMode) {
                                item(key = "hdr-databases") {
                                    ShelfSectionHeader(
                                        title = "Databases",
                                        count = state.childDatabases.size,
                                        topSpacing = state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty()
                                    )
                                }
                                items(state.childDatabases, key = { "database-${it.id}" }) { database ->
                                    databaseItem(database)
                                }
                            }
                        }
                    }
                }
            }
        }

        val openDrawerAction: () -> Unit = { scope.launch { drawerState.open() } }
        val activeBody: @Composable () -> Unit = {
            when (val dest = activeDestination) {
                WorkspaceDestination.Notes -> mainContent()
                WorkspaceDestination.Calendar -> calendarContent(isWideScreen, openDrawerAction) { dbId ->
                    activeDestination = WorkspaceDestination.Database(dbId)
                }
                is WorkspaceDestination.Database -> databaseContent(dest.databaseId, isWideScreen, openDrawerAction)
            }
        }

        if (isWideScreen) {
            Row(modifier = Modifier.fillMaxSize()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .width(268.dp)
                        .fillMaxHeight()
                        .border(width = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                            )
                    ) {
                        sidebarContent()
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    activeBody()
                }
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(modifier = Modifier.width(290.dp)) {
                        sidebarContent()
                    }
                }
            ) {
                activeBody()
            }
        }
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
        val count = selectedNotebookIds.size + selectedFolderIds.size
        MoveToFolderDialog(
            dialogTitle = "Move $count item(s)",
            folders = state.folders,
            currentFolderId = state.selectedFolderId,
            excludedFolderIds = excluded,
            onDismiss = { showBulkMoveDialog = false },
            onSelect = { targetId ->
                viewModel.moveSelectedItems(selectedNotebookIds, selectedFolderIds, targetId)
                showBulkMoveDialog = false
                exitSelectionMode()
            }
        )
    }

    if (showBulkDeleteConfirm) {
        val nbCount = selectedNotebookIds.size
        val folderCount = selectedFolderIds.size
        val message = buildString {
            if (nbCount > 0) append("$nbCount notebook(s) will be moved to Trash.")
            if (nbCount > 0 && folderCount > 0) append("\n")
            if (folderCount > 0) {
                append("$folderCount folder(s) will be removed (unselected notes, databases and subfolders inside them will safely move to Home).")
            }
        }
        ConfirmDeleteDialog(
            title = "Delete Selected Items?",
            message = message,
            confirmLabel = "Delete",
            onConfirm = {
                viewModel.trashSelectedItems(selectedNotebookIds, selectedFolderIds)
                showBulkDeleteConfirm = false
                exitSelectionMode()
            },
            onDismiss = { showBulkDeleteConfirm = false }
        )
    }

    if (showBulkPermanentDeleteConfirm) {
        ConfirmDeleteDialog(
            title = "Delete Forever?",
            message = "Permanently delete ${selectedNotebookIds.size} notebook(s)? This cannot be undone.",
            confirmLabel = "Delete Forever",
            onConfirm = {
                viewModel.deleteSelectedPermanently(selectedNotebookIds)
                showBulkPermanentDeleteConfirm = false
                exitSelectionMode()
            },
            onDismiss = { showBulkPermanentDeleteConfirm = false }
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
                "Trash includes offline edits saved only on this device. Permanently delete all ${state.trashCount} notebooks?"
            } else {
                "Permanently delete all ${state.trashCount} notebook(s) in Trash? This cannot be undone."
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
            message = "Remove folder \"${folder.name}\"? Any notes, databases and subfolders inside it will safely move to Home.",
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

@Composable
private fun LibrarySidebar(
    state: LibraryUiState,
    activeDestination: WorkspaceDestination,
    onSelectFilter: (LibraryFilter) -> Unit,
    onSelectCalendar: () -> Unit,
    onSelectDatabase: (String) -> Unit,
    onNewDatabase: () -> Unit,
    onEditDatabase: (UserDatabaseEntity) -> Unit,
    onMoveDatabase: (UserDatabaseEntity) -> Unit,
    onToggleDatabaseCalendar: (UserDatabaseEntity) -> Unit,
    onDeleteDatabase: (UserDatabaseEntity) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onOpenNotebook: (String) -> Unit,
    onNewFolder: () -> Unit,
    onNewSubfolder: (String) -> Unit,
    onRenameFolder: (FolderEntity) -> Unit,
    onDeleteFolder: (FolderEntity) -> Unit,
    onSyncNow: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var expandedFolderIds by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(state.selectedFolderId, state.breadcrumbs) {
        if (state.breadcrumbs.isNotEmpty()) {
            expandedFolderIds = expandedFolderIds + state.breadcrumbs.map { it.id }
        }
    }

    val foldersByParent = remember(state.folders) {
        state.folders.groupBy { it.parentFolderId }
            .mapValues { (_, list) -> list.sortedBy { it.name.lowercase() } }
    }
    val databasesByFolder = remember(state.databases) { state.databases.groupBy { it.folderId } }
    val notebooksByFolder = remember(state.allNotebooks) {
        state.allNotebooks
            .filterNot { it.isHiddenFromHome() }
            .groupBy { it.folderId }
            .mapValues { (_, list) -> list.sortedBy { it.title.lowercase() } }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 16.dp)
    ) {
        // Brand header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(Color(0xFF10213E)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                    modifier = Modifier.requiredSize(52.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("NoteIt", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Handwritten Notes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(16.dp))

        val isNotes = activeDestination is WorkspaceDestination.Notes
        SidebarFilterItem(
            label = "Home",
            icon = Icons.Default.Home,
            count = state.homeCount,
            selected = isNotes && state.filter == LibraryFilter.HOME && state.selectedFolderId == null,
            onClick = { onSelectFilter(LibraryFilter.HOME) }
        )
        SidebarFilterItem(
            label = "All Notes",
            icon = Icons.Default.Description,
            count = state.allCount,
            selected = isNotes && state.filter == LibraryFilter.ALL_NOTES,
            onClick = { onSelectFilter(LibraryFilter.ALL_NOTES) }
        )
        SidebarFilterItem(
            label = "Favorites",
            icon = Icons.Default.Star,
            count = state.favCount,
            selected = isNotes && state.filter == LibraryFilter.FAVORITES,
            onClick = { onSelectFilter(LibraryFilter.FAVORITES) }
        )
        SidebarFilterItem(
            label = "Recent",
            icon = Icons.Default.Schedule,
            count = null,
            selected = isNotes && state.filter == LibraryFilter.RECENT,
            onClick = { onSelectFilter(LibraryFilter.RECENT) }
        )
        SidebarFilterItem(
            label = "PDFs",
            icon = Icons.Default.PictureAsPdf,
            count = state.pdfCount,
            selected = isNotes && state.filter == LibraryFilter.PDFS,
            onClick = { onSelectFilter(LibraryFilter.PDFS) }
        )
        SidebarFilterItem(
            label = "Trash",
            icon = Icons.Default.Delete,
            count = state.trashCount.takeIf { it > 0 },
            selected = isNotes && state.filter == LibraryFilter.TRASH,
            onClick = { onSelectFilter(LibraryFilter.TRASH) }
        )
        Spacer(Modifier.height(6.dp))
        SidebarFilterItem(
            label = "Calendar",
            icon = Icons.Default.CalendarMonth,
            count = remember { java.time.LocalDate.now().dayOfMonth },
            selected = activeDestination is WorkspaceDestination.Calendar,
            onClick = onSelectCalendar
        )

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "DATABASES",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onNewDatabase, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Add, contentDescription = "Add database", modifier = Modifier.size(18.dp))
            }
        }
        if (state.databases.isEmpty()) {
            Text(
                "Tap + to add a database",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                state.databases.forEach { db ->
                    val selected = (activeDestination as? WorkspaceDestination.Database)?.databaseId == db.id
                    var menuOpen by remember { mutableStateOf(false) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { onSelectDatabase(db.id) }
                            .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
                    ) {
                        Text(db.icon, fontSize = 15.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            db.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Box {
                            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(15.dp))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Rename / Style") },
                                    onClick = { menuOpen = false; onEditDatabase(db) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Move to folder") },
                                    onClick = { menuOpen = false; onMoveDatabase(db) }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (db.showInCalendar) "Hide from Calendar" else "Show on Calendar") },
                                    onClick = { menuOpen = false; onToggleDatabaseCalendar(db) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete") },
                                    onClick = { menuOpen = false; onDeleteDatabase(db) }
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "FOLDERS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            IconButton(onClick = onNewFolder, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Add, contentDescription = "Add folder", modifier = Modifier.size(18.dp))
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (state.folders.isEmpty()) {
                Text(
                    "No folders yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                )
            } else {
                val rootFolders = foldersByParent[null].orEmpty()
                rootFolders.forEach { folder ->
                    SidebarFolderTreeNode(
                        folder = folder,
                        depth = 0,
                        selectedFolderId = state.selectedFolderId,
                        expandedFolderIds = expandedFolderIds,
                        foldersByParent = foldersByParent,
                        notebooksByFolder = notebooksByFolder,
                        databasesByFolder = databasesByFolder,
                        onSelectDatabase = onSelectDatabase,
                        visited = emptySet(),
                        onToggleExpand = { id ->
                            expandedFolderIds = if (id in expandedFolderIds) expandedFolderIds - id else expandedFolderIds + id
                        },
                        onSelectFolder = onSelectFolder,
                        onOpenNotebook = onOpenNotebook,
                        onNewSubfolder = onNewSubfolder,
                        onRenameFolder = onRenameFolder,
                        onDeleteFolder = onDeleteFolder
                    )
                }
            }
        }
        }

        Spacer(Modifier.height(10.dp))

        // Google Drive Sync status card
        val connected = !state.preferences.googleAccountEmail.isNullOrBlank()
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenSettings() }
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = when {
                            state.syncState.isSyncing -> Icons.Default.CloudSync
                            connected -> Icons.Default.CloudDone
                            else -> Icons.Default.CloudOff
                        },
                        contentDescription = null,
                        tint = when {
                            state.syncState.isSyncing -> DriveBlue
                            connected -> SuccessGreen
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (connected) "Google Drive" else "Connect Drive",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.syncState.isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                val syncError = state.syncState.lastError
                Text(
                    text = when {
                        !connected -> "Sync folders & notes directly to Drive"
                        state.syncState.isSyncing -> state.syncState.progressMessage.ifBlank { "Syncing…" }
                        syncError != null -> syncError
                        else -> "My Drive / NoteIt • ${formatRelativeTime(state.preferences.lastSyncTimestampMs)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (connected && !state.syncState.isSyncing && syncError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = !connected || !state.syncState.isSyncing,
                    onClick = onSyncNow,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().height(34.dp)
                ) {
                    Text(
                        if (connected) (if (state.syncState.isSyncing) "Syncing…" else "Sync Now") else "Set Up",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfSectionHeader(
    title: String,
    count: Int,
    topSpacing: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (topSpacing) 12.dp else 0.dp, bottom = 2.dp)
    ) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 0.8.sp
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = CircleShape
        ) {
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
            )
        }
    }
}

@Composable
private fun SidebarFolderTreeNode(
    folder: FolderEntity,
    depth: Int,
    selectedFolderId: String?,
    expandedFolderIds: Set<String>,
    foldersByParent: Map<String?, List<FolderEntity>>,
    notebooksByFolder: Map<String?, List<NotebookEntity>>,
    databasesByFolder: Map<String?, List<UserDatabaseEntity>>,
    onSelectDatabase: (String) -> Unit,
    visited: Set<String>,
    onToggleExpand: (String) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onOpenNotebook: (String) -> Unit,
    onNewSubfolder: (String) -> Unit,
    onRenameFolder: (FolderEntity) -> Unit,
    onDeleteFolder: (FolderEntity) -> Unit
) {
    if (folder.id in visited) return
    val nextVisited = visited + folder.id
    val childFolders = foldersByParent[folder.id].orEmpty()
    val childNotebooks = notebooksByFolder[folder.id].orEmpty()
    val childDatabases = databasesByFolder[folder.id].orEmpty()
    val hasChildren = childFolders.isNotEmpty() || childNotebooks.isNotEmpty() || childDatabases.isNotEmpty()
    val isExpanded = folder.id in expandedFolderIds
    val selected = selectedFolderId == folder.id
    var menuOpen by remember { mutableStateOf(false) }
    val indentDp = (depth.coerceAtMost(5) * 14).dp
    val tint = parseHexColor(folder.colorHex)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable { onSelectFolder(folder.id) }
            .padding(start = indentDp + 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
    ) {
        IconButton(
            onClick = { onToggleExpand(folder.id) },
            modifier = Modifier.size(24.dp)
        ) {
            Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                contentDescription = if (isExpanded) "Collapse folder" else "Expand folder",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (hasChildren) 1f else 0.38f),
                modifier = Modifier.size(16.dp)
            )
        }
        Icon(
            imageVector = if (isExpanded) Icons.Default.FolderOpen else Icons.Default.Folder,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            folder.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (hasChildren) {
            Text(
                "${childFolders.size + childNotebooks.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 2.dp)
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(15.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("New Subfolder") },
                    onClick = { menuOpen = false; onNewSubfolder(folder.id) }
                )
                DropdownMenuItem(
                    text = { Text("Rename / Color") },
                    onClick = { menuOpen = false; onRenameFolder(folder) }
                )
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = { menuOpen = false; onDeleteFolder(folder) }
                )
            }
        }
    }

    if (isExpanded) {
        if (!hasChildren) {
            Text(
                "Empty",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.padding(start = indentDp + 44.dp, top = 3.dp, bottom = 5.dp)
            )
        } else {
            childFolders.forEach { child ->
                SidebarFolderTreeNode(
                    folder = child,
                    depth = depth + 1,
                    selectedFolderId = selectedFolderId,
                    expandedFolderIds = expandedFolderIds,
                    foldersByParent = foldersByParent,
                    notebooksByFolder = notebooksByFolder,
                    databasesByFolder = databasesByFolder,
                    onSelectDatabase = onSelectDatabase,
                    visited = nextVisited,
                    onToggleExpand = onToggleExpand,
                    onSelectFolder = onSelectFolder,
                    onOpenNotebook = onOpenNotebook,
                    onNewSubfolder = onNewSubfolder,
                    onRenameFolder = onRenameFolder,
                    onDeleteFolder = onDeleteFolder
                )
            }
            childDatabases.forEach { db ->
                Text(
                    "${db.icon}  ${db.name}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable { onSelectDatabase(db.id) }
                        .padding(start = indentDp + 38.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                )
            }
            childNotebooks.forEach { nb ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onOpenNotebook(nb.id) }
                        .padding(start = indentDp + 38.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                ) {
                    Icon(
                        imageVector = if (nb.pdfFileName != null) Icons.Default.PictureAsPdf else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (nb.pdfFileName != null) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        nb.title,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarFilterItem(
    label: String,
    icon: ImageVector,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (count != null) {
            Text(
                "$count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderGridCard(
    folder: FolderEntity,
    noteCount: Int,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val tint = parseHexColor(folder.colorHex)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.large
            )
            .clip(MaterialTheme.shapes.large)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(tint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
                }
                Spacer(Modifier.weight(1f))
                if (selectionMode) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                } else {
                    Box {
                        IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Options", modifier = Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(text = { Text("Rename / Color") }, onClick = { menuExpanded = false; onRename() })
                            DropdownMenuItem(text = { Text("Move") }, onClick = { menuExpanded = false; onMove() })
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menuExpanded = false; onDelete() })
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                folder.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                if (noteCount > 0) "$noteCount notes" else "Folder",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookGridCard(
    notebook: NotebookEntity,
    isTrash: Boolean,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onFavorite: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onExportPdf: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val coverColor = parseHexColor(notebook.coverColorHex)
    val coverStyle = runCatching { CoverStyle.valueOf(notebook.coverStyle) }.getOrDefault(CoverStyle.MINIMAL)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(if (isSelected) 4.dp else 0.dp)
    ) {
        // Stylized book cover
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.76f)
                .shadow(4.dp, MaterialTheme.shapes.medium)
                .clip(MaterialTheme.shapes.medium)
                .then(
                    if (isSelected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                    else Modifier
                )
                .background(
                    when (coverStyle) {
                        CoverStyle.GRADIENT -> Brush.linearGradient(
                            listOf(coverColor, coverColor.copy(alpha = 0.72f))
                        )
                        else -> Brush.linearGradient(listOf(coverColor, coverColor))
                    }
                )
        ) {
            // Left binding spine
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(12.dp)
                    .background(Color.Black.copy(alpha = 0.18f))
            )

            // Decorative inner label card
            Surface(
                color = Color.White.copy(alpha = 0.92f),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(start = 20.dp, end = 14.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        notebook.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF0F172A),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (notebook.pdfFileName != null) "PDF • ${notebook.pageCount}p" else "${notebook.pageCount}p",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF64748B)
                    )
                }
            }

            // PDF, Database, or Daily Note pill badge (selection checkbox overrides top-end while selecting)
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else Color(0xFF64748B),
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else if (notebook.pdfFileName != null || notebook.isDatabaseNotebook || notebook.isCalendarDailyNote()) {
                val badgeColor = when {
                    notebook.pdfFileName != null -> Color(0xFFDC2626)
                    notebook.isDatabaseNotebook -> MaterialTheme.colorScheme.secondary
                    else -> MaterialTheme.colorScheme.tertiary
                }
                val badgeText = when {
                    notebook.pdfFileName != null -> "PDF"
                    notebook.isDatabaseNotebook -> "DB"
                    else -> "Daily"
                }
                Surface(
                    color = badgeColor,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        badgeText,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Sync indicator dot
            val syncDotColor = when (notebook.syncStatus) {
                SyncStatus.SYNCED.name -> SuccessGreen
                SyncStatus.DIRTY.name -> WarningAmber
                else -> Color.White.copy(alpha = 0.6f)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(syncDotColor)
                    .border(1.dp, Color.White, CircleShape)
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    notebook.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    formatRelativeTime(notebook.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!selectionMode) {
                if (!isTrash) {
                    IconButton(onClick = onFavorite, modifier = Modifier.size(28.dp)) {
                        Icon(
                            if (notebook.isFavorite) Icons.Default.Star else Icons.Default.StarOutline,
                            contentDescription = "Favorite",
                            tint = if (notebook.isFavorite) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = Modifier.size(18.dp))
                    }
                    NotebookMenu(
                        expanded = menuExpanded,
                        isTrash = isTrash,
                        onDismiss = { menuExpanded = false },
                        onRename = onRename,
                        onMove = onMove,
                        onDuplicate = onDuplicate,
                        onExportPdf = onExportPdf,
                        onTrash = onTrash,
                        onRestore = onRestore,
                        onDeleteForever = onDeleteForever
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderListRow(
    folder: FolderEntity,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val tint = parseHexColor(folder.colorHex)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            )
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
            }
            Icon(Icons.Default.Folder, contentDescription = null, tint = tint)
            Spacer(Modifier.width(12.dp))
            Text(folder.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (!selectionMode) {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = null)
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(text = { Text("Rename / Color") }, onClick = { menuExpanded = false; onRename() })
                        DropdownMenuItem(text = { Text("Move") }, onClick = { menuExpanded = false; onMove() })
                        DropdownMenuItem(text = { Text("Delete") }, onClick = { menuExpanded = false; onDelete() })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookListRow(
    notebook: NotebookEntity,
    isTrash: Boolean,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onFavorite: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onExportPdf: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val coverColor = parseHexColor(notebook.coverColorHex)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            )
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
            }
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(coverColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (notebook.pdfFileName != null) Icons.Default.PictureAsPdf else Icons.Default.Description,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        notebook.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (notebook.isDatabaseNotebook || notebook.isCalendarDailyNote()) {
                        Surface(
                            color = if (notebook.isDatabaseNotebook) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.tertiaryContainer
                            },
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                if (notebook.isDatabaseNotebook) "Database" else "Calendar",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (notebook.isDatabaseNotebook) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                },
                                fontSize = 9.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    "${notebook.pageCount} pages • ${formatRelativeTime(notebook.updatedAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!selectionMode) {
                if (!isTrash) {
                    IconButton(onClick = onFavorite) {
                        Icon(
                            if (notebook.isFavorite) Icons.Default.Star else Icons.Default.StarOutline,
                            contentDescription = "Favorite",
                            tint = if (notebook.isFavorite) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = null)
                    }
                    NotebookMenu(
                        expanded = menuExpanded,
                        isTrash = isTrash,
                        onDismiss = { menuExpanded = false },
                        onRename = onRename,
                        onMove = onMove,
                        onDuplicate = onDuplicate,
                        onExportPdf = onExportPdf,
                        onTrash = onTrash,
                        onRestore = onRestore,
                        onDeleteForever = onDeleteForever
                    )
                }
            }
        }
    }
}

@Composable
private fun NotebookMenu(
    expanded: Boolean,
    isTrash: Boolean,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onExportPdf: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (isTrash) {
            DropdownMenuItem(
                text = { Text("Restore") },
                leadingIcon = { Icon(Icons.Default.RestoreFromTrash, null) },
                onClick = { onDismiss(); onRestore() }
            )
            DropdownMenuItem(
                text = { Text("Delete Forever") },
                leadingIcon = { Icon(Icons.Default.DeleteForever, null) },
                onClick = { onDismiss(); onDeleteForever() }
            )
        } else {
            DropdownMenuItem(
                text = { Text("Rename / Color") },
                leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) },
                onClick = { onDismiss(); onRename() }
            )
            DropdownMenuItem(
                text = { Text("Move to Folder") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                onClick = { onDismiss(); onMove() }
            )
            DropdownMenuItem(
                text = { Text("Duplicate") },
                leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                onClick = { onDismiss(); onDuplicate() }
            )
            DropdownMenuItem(
                text = { Text("Export PDF") },
                leadingIcon = { Icon(Icons.Default.Share, null) },
                onClick = { onDismiss(); onExportPdf() }
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { onDismiss(); onTrash() }
            )
        }
    }
}

@Composable
private fun EmptyShelfState(
    filter: LibraryFilter,
    hasSearch: Boolean,
    onCreateNotebook: () -> Unit,
    onImportPdf: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Default.NoteAdd,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = when {
                hasSearch -> "No matching notes found"
                filter == LibraryFilter.TRASH -> "Trash is empty"
                filter == LibraryFilter.FAVORITES -> "No favorite notes yet"
                filter == LibraryFilter.PDFS -> "No imported PDFs yet"
                else -> "Start your first notebook"
            },
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Create a handwritten notebook or import any PDF to annotate.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (filter != LibraryFilter.TRASH && !hasSearch) {
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onCreateNotebook) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Notebook")
                }
                OutlinedButton(onClick = onImportPdf) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import PDF")
                }
            }
        }
    }
}

@Composable
private fun NewNotebookDialog(
    defaultTemplate: PaperTemplate,
    defaultPaperColorHex: String,
    onDismiss: () -> Unit,
    onCreate: (String, String, CoverStyle, PaperTemplate, String, Boolean, Int, NotionPageTemplate?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var coverHex by remember { mutableStateOf(CoverColorPalette.options.first()) }
    var coverStyle by remember { mutableStateOf(CoverStyle.GRADIENT) }
    var template by remember(defaultTemplate) { mutableStateOf(defaultTemplate) }
    var paperHex by remember(defaultPaperColorHex) { mutableStateOf(defaultPaperColorHex) }
    var notionStarter by remember { mutableStateOf<NotionPageTemplate?>(null) }
    var isLandscape by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(3) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Notebook") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    placeholder = { Text("Lecture Notes, Journal…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Cover Color", style = MaterialTheme.typography.labelMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    CoverColorPalette.options.forEach { hex ->
                        val c = parseHexColor(hex)
                        val selected = hex == coverHex
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { coverHex = hex }
                        )
                    }
                }

                Text("Paper Template", style = MaterialTheme.typography.labelMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    PaperTemplate.entries.forEach { t ->
                        FilterChip(
                            selected = template == t,
                            onClick = { template = t },
                            label = { Text(t.displayName) }
                        )
                    }
                }

                Text("Paper Color", style = MaterialTheme.typography.labelMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    PaperColorPalette.options.forEach { (hex, _) ->
                        val c = parseHexColor(hex)
                        val selected = paperHex == hex
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(c)
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = MaterialTheme.shapes.small
                                )
                                .clickable { paperHex = hex }
                        )
                    }
                }

                Text("Notion Layout Starter (Optional)", style = MaterialTheme.typography.labelMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    FilterChip(
                        selected = notionStarter == null,
                        onClick = { notionStarter = null },
                        label = { Text("None") }
                    )
                    NotionPageTemplate.entries.forEach { nt ->
                        FilterChip(
                            selected = notionStarter == nt,
                            onClick = {
                                notionStarter = nt
                                paperHex = nt.paperColorHex
                            },
                            label = { Text(nt.displayName) }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !isLandscape,
                        onClick = { isLandscape = false },
                        label = { Text("Portrait") }
                    )
                    FilterChip(
                        selected = isLandscape,
                        onClick = { isLandscape = true },
                        label = { Text("Landscape") }
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Initial pages: $pages", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { if (pages > 1) pages-- }) { Text("–") }
                    TextButton(onClick = { if (pages < 30) pages++ }) { Text("+") }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onCreate(title.ifBlank { "Untitled Note" }, coverHex, coverStyle, template, paperHex, isLandscape, pages, notionStarter)
            }) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun AppearanceDialog(
    dialogTitle: String,
    initialName: String,
    savedColors: List<Long>,
    onSetSaved: (Long, Boolean) -> Unit,
    initialColor: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var colorHex by remember { mutableStateOf(initialColor) }

    var showSpectrum by remember { mutableStateOf(false) }
    if (showSpectrum) {
        InkPalettePicker(
            title = "Cover color",
            allowPageSampling = false,
            initialColor = InkColorPalette.parseHex(colorHex) ?: 0xFF4F46E5,
            savedColors = savedColors,
            onSetSaved = onSetSaved,
            onApply = { colorHex = "#" + InkColorPalette.hex(it) },
            onDismiss = { showSpectrum = false }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = { showSpectrum = true }, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(parseHexColor(colorHex)))
                    Spacer(Modifier.width(10.dp))
                    Text("Color spectrum  $colorHex")
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    CoverColorPalette.options.forEach { hex ->
                        val selected = hex == colorHex
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .border(
                                    width = if (selected) 3.dp else 0.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    shape = CircleShape
                                )
                                .clickable { colorHex = hex }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim(), colorHex) }
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun MoveToFolderDialog(
    dialogTitle: String = "Move to Folder",
    folders: List<FolderEntity>,
    currentFolderId: String?,
    excludedFolderIds: Set<String> = emptySet(),
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit
) {
    val visibleFolders = remember(folders, excludedFolderIds) {
        if (excludedFolderIds.isEmpty()) folders else folders.filterNot { it.id in excludedFolderIds }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(if (currentFolderId == null) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .clickable { onSelect(null) }
                        .padding(12.dp)
                ) {
                    Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Home (Root)")
                }
                visibleFolders.forEach { folder ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(if (currentFolderId == folder.id) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { onSelect(folder.id) }
                            .padding(12.dp)
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, tint = parseHexColor(folder.colorHex), modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(folder.name)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}


@Composable
private fun DatabaseShelfItem(
    database: UserDatabaseEntity,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val color = parseHexColor(database.colorHex)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = color.copy(alpha = 0.10f),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClick = onOpen)
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(database.icon, fontSize = 20.sp)
            Spacer(Modifier.width(10.dp))
            Text(database.name, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Database options")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Rename / Style") }, onClick = { menuOpen = false; onEdit() })
                    DropdownMenuItem(text = { Text("Move to folder") }, onClick = { menuOpen = false; onMove() })
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menuOpen = false; onDelete() })
                }
            }
        }
    }
}

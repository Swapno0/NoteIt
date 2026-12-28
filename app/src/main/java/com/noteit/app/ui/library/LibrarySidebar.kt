package com.noteit.app.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.model.ThemeMode
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.local.isHiddenFromHome
import com.noteit.app.ui.components.formatRelativeTime
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DriveBlue
import com.noteit.app.ui.theme.SuccessGreen
import com.noteit.app.ui.theme.WarningAmber

private const val CALENDAR = "calendar"
private const val DATABASES = "databases"
private const val FOLDERS = "folders"
private const val NOTEBOOKS = "nested_notes"
private const val SYNC = "drive"

@Composable
internal fun CustomizeSidebarDialog(hidden: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    var draft by remember { mutableStateOf(hidden) }
    val options = remember {
        LibraryFilter.entries.filterNot { it == LibraryFilter.HOME }.map { it.name to it.label } +
            listOf(CALENDAR to "Calendar", DATABASES to "Databases", FOLDERS to "Folders",
                NOTEBOOKS to "Notes inside folders", SYNC to "Google Drive")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Customize sidebar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (id, label) ->
                    val enabled = id != NOTEBOOKS || FOLDERS !in draft
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(id !in draft, enabled = enabled, role = Role.Checkbox) { visible ->
                                draft = if (visible) draft - id else draft + id
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(id !in draft, onCheckedChange = null, enabled = enabled)
                        Text(label, Modifier.padding(start = 14.dp), color = LocalContentColor.current.copy(
                            alpha = if (enabled) 1f else 0.4f
                        ))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(draft) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun libraryPanelColor(mode: ThemeMode) = when (mode) {
    ThemeMode.DARK -> Color(0xFF252527)
    ThemeMode.LIGHT -> MaterialTheme.colorScheme.surface
    else -> MaterialTheme.colorScheme.surfaceVariant
}

private fun LibraryFilter.iconAndCount(state: LibraryUiState) = when (this) {
    LibraryFilter.HOME -> Icons.Outlined.Home to state.homeCount
    LibraryFilter.ALL_NOTES -> Icons.Outlined.Description to state.allCount
    LibraryFilter.FAVORITES -> Icons.Default.StarOutline to state.favCount
    LibraryFilter.RECENT -> Icons.Outlined.Schedule to null
    LibraryFilter.PDFS -> Icons.Outlined.PictureAsPdf to state.pdfCount
    LibraryFilter.TRASH -> Icons.Outlined.Delete to state.trashCount.takeIf { it > 0 }
}

@Composable
private fun RailButton(label: String, icon: ImageVector, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(52.dp).clip(MaterialTheme.shapes.medium).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.size(42.dp).background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .16f) else Color.Transparent,
                MaterialTheme.shapes.small
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, label, Modifier.size(22.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
internal fun LibrarySidebar(
    state: LibraryUiState,
    activeDestination: WorkspaceDestination,
    hidden: Set<String>,
    collapsed: Boolean,
    onToggleSidebar: () -> Unit,
    onManage: () -> Unit,
    onSelectFilter: (LibraryFilter) -> Unit,
    onSelectCalendar: () -> Unit,
    onSelectDatabase: (String) -> Unit,
    onEditDatabase: (UserDatabaseEntity) -> Unit,
    onMoveDatabase: (UserDatabaseEntity) -> Unit,
    onToggleDatabaseCalendar: (UserDatabaseEntity) -> Unit,
    onDeleteDatabase: (UserDatabaseEntity) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onOpenNotebook: (String) -> Unit,
    onNewSubfolder: (String) -> Unit,
    onRenameFolder: (FolderEntity) -> Unit,
    onDeleteFolder: (FolderEntity) -> Unit,
    onSyncNow: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDocuments: () -> Unit = {}
) {
    var expandedFolderIds by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(state.selectedFolderId, state.breadcrumbs) {
        if (state.breadcrumbs.isNotEmpty()) {
            expandedFolderIds = expandedFolderIds + state.breadcrumbs.map { it.id }
        }
    }

    val showFolders = FOLDERS !in hidden
    val showNotes = showFolders && NOTEBOOKS !in hidden
    val showDatabases = DATABASES !in hidden
    val isNotes = activeDestination == WorkspaceDestination.Notes
    if (collapsed) {
        Column(
            Modifier.fillMaxSize().padding(top = 10.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RailButton("Expand sidebar", Icons.Default.Menu, onClick = onToggleSidebar)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                LibraryFilter.entries.forEach { filter ->
                    if (filter == LibraryFilter.HOME || filter.name !in hidden) {
                        RailButton(filter.label, filter.iconAndCount(state).first,
                            isNotes && state.filter == filter && state.selectedFolderId == null) {
                            onSelectFilter(filter)
                        }
                    }
                }
                RailButton("Documents", Icons.Outlined.Article, onClick = onOpenDocuments)
                if (CALENDAR !in hidden) {
                    RailButton("Calendar", Icons.Outlined.CalendarMonth,
                        activeDestination == WorkspaceDestination.Calendar, onSelectCalendar)
                }
                if (showDatabases || showFolders) {
                    HorizontalDivider(Modifier.width(52.dp).padding(horizontal = 6.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f))
                }
                if (showDatabases) {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        RailButton("Databases", Icons.Outlined.Storage,
                            activeDestination is WorkspaceDestination.Database) { open = true }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            if (state.databases.isEmpty()) SidebarHint("No databases yet")
                            state.databases.forEach { db ->
                                DropdownMenuItem(text = { Text(db.name) }, onClick = {
                                    open = false
                                    onSelectDatabase(db.id)
                                })
                            }
                        }
                    }
                }
                if (showFolders) {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        RailButton("Folders", if (isNotes && state.selectedFolderId != null) Icons.Default.Folder else Icons.Outlined.Folder,
                            isNotes && state.selectedFolderId != null) { open = true }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            DropdownMenuItem(text = { Text("Manage folders") }, onClick = {
                                open = false
                                onManage()
                            })
                            val rows = remember(state.folders) {
                                folderRows(state.folders.groupBy { it.parentFolderId })
                            }
                            rows.forEach { (folder, depth) ->
                                DropdownMenuItem(
                                    leadingIcon = {
                                        LibraryFolderIcon(parseHexColor(folder.colorHex), Modifier.size(22.dp))
                                    },
                                    text = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.padding(start = (depth.coerceAtMost(5) * 12).dp),
                                    onClick = {
                                        open = false
                                        onSelectFolder(folder.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (SYNC !in hidden) RailButton("Google Drive", Icons.Outlined.Cloud, onClick = onOpenSettings)
            RailButton("Settings", Icons.Outlined.Settings, onClick = onOpenSettings)
        }
        return
    }
    val foldersByParent = remember(state.folders, showFolders) {
        if (showFolders) state.folders.groupBy { it.parentFolderId } else emptyMap()
    }
    val databasesByFolder = remember(state.databases, showDatabases) {
        if (showDatabases) state.databases.groupBy { it.folderId } else emptyMap()
    }
    val notebooksByFolder = remember(state.allNotebooks, showNotes) {
        if (!showNotes) emptyMap()
        else state.allNotebooks.asSequence()
            .filter { it.folderId != null && !it.isHiddenFromHome() }
            .groupBy { it.folderId }
            .mapValues { (_, list) -> list.sortedBy { it.title.lowercase() } }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onToggleSidebar) { Icon(Icons.Default.Menu, "Toggle sidebar", Modifier.size(22.dp)) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Outlined.Settings, "Settings", Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .65f))
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            LibraryFilter.entries.forEach { filter ->
                if (filter != LibraryFilter.HOME && filter.name in hidden) return@forEach
                item(key = filter.name) {
                    val (icon, count) = filter.iconAndCount(state)
                    SidebarFilterItem(filter.label, icon, count,
                        isNotes && state.filter == filter && state.selectedFolderId == null) { onSelectFilter(filter) }
                }
            }
            item(key = "documents") { SidebarFilterItem("Documents", Icons.Outlined.Article, null, false, onOpenDocuments) }
            if (CALENDAR !in hidden) item(key = CALENDAR) {
                SidebarFilterItem("Calendar", Icons.Outlined.CalendarMonth, java.time.LocalDate.now().dayOfMonth,
                    activeDestination == WorkspaceDestination.Calendar, onSelectCalendar)
            }
            if (showFolders) {
                item(key = FOLDERS) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f))
                    SidebarFilterItem("Folders", Icons.Outlined.FolderCopy, foldersByParent[null].orEmpty().size,
                        false, onManage)
                }
                if (state.folders.isEmpty()) item { SidebarHint("No folders yet") }

                fun LazyListScope.branch(folder: FolderEntity, depth: Int) {
                    item(key = "folder-${folder.id}") {
                        SidebarFolderTreeNode(
                            folder, depth, state.selectedFolderId, expandedFolderIds,
                            foldersByParent, notebooksByFolder, databasesByFolder,
                            onToggleExpand = { id ->
                                expandedFolderIds = if (id in expandedFolderIds) expandedFolderIds - id else expandedFolderIds + id
                            },
                            onSelectFolder, onNewSubfolder, onRenameFolder, onDeleteFolder
                        )
                    }
                    if (folder.id !in expandedFolderIds) return
                    val indentDp = (depth.coerceAtMost(5) * 14).dp
                    val childDatabases = databasesByFolder[folder.id].orEmpty()
                    val childNotebooks = notebooksByFolder[folder.id].orEmpty()
                    val children = foldersByParent[folder.id].orEmpty()
                    if (children.isEmpty() && childDatabases.isEmpty() && childNotebooks.isEmpty()) {
                        item { SidebarHint("No visible items") }
                    }
                    children.forEach { branch(it, depth + 1) }
                    items(childDatabases, key = { "nested-db-${it.id}" }) { db ->
                        Text(
                            "${db.icon}  ${db.name}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clickable { onSelectDatabase(db.id) }
                                .padding(start = indentDp + 38.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                        )
                    }
                    items(childNotebooks, key = { "note-${it.id}" }) { nb ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .clickable { onOpenNotebook(nb.id) }
                                .padding(start = indentDp + 38.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                        ) {
                            Icon(
                                imageVector = if (nb.pdfFileName != null) Icons.Default.PictureAsPdf else Icons.Outlined.Description,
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
                foldersByParent[null].orEmpty().forEach { branch(it, 0) }
            }
            if (showDatabases) {
                item(key = DATABASES) { SidebarHeading("Databases") }
                if (state.databases.isEmpty()) item { SidebarHint("No databases yet") }
                items(state.databases, key = { "db-${it.id}" }) { db ->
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
        if (SYNC !in hidden) {
            Spacer(Modifier.height(8.dp))
            SyncCard(state, onOpenSettings, onSyncNow)
        }
    }
}

@Composable
private fun SidebarHeading(title: String) {
    HorizontalDivider(Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SidebarHint(text: String) {
    Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SyncCard(state: LibraryUiState, onOpenSettings: () -> Unit, onSyncNow: () -> Unit) {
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
                    else -> "Last sync • ${formatRelativeTime(state.preferences.lastSyncTimestampMs)}"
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidebarFolderTreeNode(
    folder: FolderEntity,
    depth: Int,
    selectedFolderId: String?,
    expandedFolderIds: Set<String>,
    foldersByParent: Map<String?, List<FolderEntity>>,
    notebooksByFolder: Map<String?, List<NotebookEntity>>,
    databasesByFolder: Map<String?, List<UserDatabaseEntity>>,
    onToggleExpand: (String) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onNewSubfolder: (String) -> Unit,
    onRenameFolder: (FolderEntity) -> Unit,
    onDeleteFolder: (FolderEntity) -> Unit
) {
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
            .padding(start = 14.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .16f) else Color.Transparent)
            .combinedClickable(
                onClick = { onSelectFolder(folder.id) },
                onLongClickLabel = "Folder options",
                onLongClick = { menuOpen = true }
            )
            .heightIn(min = 44.dp)
            .padding(start = indentDp + 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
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
        LibraryFolderIcon(tint, Modifier.size(21.dp), filled = selected)
        Spacer(Modifier.width(14.dp))
        Text(
            folder.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (hasChildren) {
            Text(
                "${childFolders.size + childNotebooks.size + childDatabases.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 2.dp)
            )
        }
        Box {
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
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .16f) else Color.Transparent)
            .clickable(onClick = onClick)
            .heightIn(min = 50.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(21.dp)
        )
        Spacer(Modifier.width(18.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface,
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

package com.noteit.app.ui.library

import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.R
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
internal fun LibrarySidebar(
    state: LibraryUiState,
    activeDestination: WorkspaceDestination,
    hidden: Set<String>,
    onCollapse: () -> Unit,
    onCustomize: () -> Unit,
    onManage: () -> Unit,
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
    val isNotes = activeDestination == WorkspaceDestination.Notes
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.padding(start = 6.dp).size(32.dp).clip(MaterialTheme.shapes.small)
                    .background(Color(0xFF10213E)),
                contentAlignment = Alignment.Center
            ) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(48.dp))
            }
            Text("NoteIt", Modifier.weight(1f).padding(start = 10.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            IconButton(onClick = onCustomize) { Icon(Icons.Default.Tune, "Customize sidebar") }
            IconButton(onClick = onCollapse) { Icon(Icons.AutoMirrored.Filled.MenuOpen, "Collapse sidebar") }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            LibraryFilter.entries.forEach { filter ->
                if (filter != LibraryFilter.HOME && filter.name in hidden) return@forEach
                item(key = filter.name) {
                    val (icon, count) = when (filter) {
                        LibraryFilter.HOME -> Icons.Default.Home to state.homeCount
                        LibraryFilter.ALL_NOTES -> Icons.Default.Description to state.allCount
                        LibraryFilter.FAVORITES -> Icons.Default.Star to state.favCount
                        LibraryFilter.RECENT -> Icons.Default.Schedule to null
                        LibraryFilter.PDFS -> Icons.Default.PictureAsPdf to state.pdfCount
                        LibraryFilter.TRASH -> Icons.Default.Delete to state.trashCount.takeIf { it > 0 }
                    }
                    SidebarFilterItem(filter.label, icon, count,
                        isNotes && state.filter == filter && state.selectedFolderId == null) { onSelectFilter(filter) }
                }
            }
            item(key = "documents") { SidebarFilterItem("Documents", Icons.Default.Article, null, false, onOpenDocuments) }
            if (CALENDAR !in hidden) item(key = CALENDAR) {
                SidebarFilterItem("Calendar", Icons.Default.CalendarMonth, java.time.LocalDate.now().dayOfMonth,
                    activeDestination == WorkspaceDestination.Calendar, onSelectCalendar)
            }
            if (showDatabases) {
                item(key = DATABASES) { SidebarHeading("Databases", "Add database", onNewDatabase) }
                if (state.databases.isEmpty()) item { SidebarHint("Tap + to add a database") }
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
            if (showFolders) {
                item(key = FOLDERS) {
                    SidebarHeading("Folders", "Add folder", onNewFolder)
                    SidebarFilterItem("Manage folders", Icons.Default.FolderOpen, null, false, onManage)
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
                foldersByParent[null].orEmpty().forEach { branch(it, 0) }
            }
            if (SYNC !in hidden) item(key = SYNC) {
                Spacer(Modifier.height(12.dp))
                SyncCard(state, onOpenSettings, onSyncNow)
            }
        }
    }
}

@Composable
private fun SidebarHeading(title: String, addLabel: String, onAdd: () -> Unit) {
    HorizontalDivider(Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        IconButton(onClick = onAdd) { Icon(Icons.Default.Add, addLabel, Modifier.size(20.dp)) }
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
        LibraryFolderIcon(tint, Modifier.size(22.dp))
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
                Icon(Icons.Default.MoreVert, contentDescription = "Folder options", modifier = Modifier.size(15.dp))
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

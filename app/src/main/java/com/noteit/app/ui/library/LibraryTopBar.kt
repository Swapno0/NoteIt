package com.noteit.app.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.data.local.FolderEntity

@Composable
internal fun LibraryTopBar(
    state: LibraryUiState,
    openTabCount: Int,
    onResumeTabs: () -> Unit,
    onToggleSidebar: () -> Unit,
    onSelectFolder: (String?) -> Unit,
    onQuery: (String) -> Unit,
    onSelect: () -> Unit,
    onNewFolder: () -> Unit,
    onManageFolders: () -> Unit,
    onCustomize: () -> Unit,
    onImport: () -> Unit,
    onSort: (SortOption) -> Unit,
    onToggleView: () -> Unit,
    onSettings: () -> Unit,
    onEmptyTrash: () -> Unit
) {
    var searching by rememberSaveable { mutableStateOf(state.searchQuery.isNotEmpty()) }
    var menu by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    fun closeSearch() {
        onQuery("")
        searching = false
    }
    BackHandler(enabled = searching) { closeSearch() }
    if (searching) {
        val focus = remember { FocusRequester() }
        TextField(
            value = state.searchQuery,
            onValueChange = onQuery,
            singleLine = true,
            placeholder = { Text("Search notes, PDFs and databases", maxLines = 1) },
            leadingIcon = {
                IconButton(onClick = ::closeSearch) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search")
                }
            },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) IconButton(onClick = { onQuery("") }) {
                    Icon(Icons.Default.Close, "Clear search")
                }
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(focus)
        )
        LaunchedEffect(Unit) { focus.requestFocus() }
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val roomy = maxWidth >= 560.dp
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onToggleSidebar) { Icon(Icons.Default.Menu, "Toggle sidebar") }
            if (state.breadcrumbs.isEmpty()) {
                Text(
                    state.filter.label,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).clickable { onSelectFolder(null) }
                )
            } else {
                FolderPath(state.breadcrumbs, onSelectFolder, Modifier.weight(1f))
            }
            if (openTabCount > 0) {
                IconButton(onClick = onResumeTabs) {
                    BadgedBox(badge = { Badge { Text("$openTabCount") } }) {
                        Icon(Icons.Default.Tab, "Resume tabs ($openTabCount)")
                    }
                }
            }
            if (roomy) {
                IconButton(onClick = onImport) { Icon(Icons.Default.UploadFile, "Import PDF") }
                IconButton(onClick = { sorting = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                IconButton(onClick = onToggleView) {
                    Icon(if (state.isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                        "Toggle Grid/List")
                }
            }
            IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun action(label: String, icon: ImageVector, click: () -> Unit) {
                        DropdownMenuItem(
                            text = { Text(label) },
                            leadingIcon = { Icon(icon, null) },
                            onClick = { menu = false; click() }
                        )
                    }
                    if (state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty()) {
                        action("Select multiple", Icons.Default.Checklist, onSelect)
                    }
                    if (!roomy) {
                        action("Sort", Icons.AutoMirrored.Filled.Sort) { sorting = true }
                        if (state.isGridView) action("List view", Icons.AutoMirrored.Filled.ViewList, onToggleView)
                        else action("Grid view", Icons.Default.GridView, onToggleView)
                        action("Import PDF", Icons.Default.UploadFile, onImport)
                    }
                    if (state.filter == LibraryFilter.TRASH && state.notebooks.isNotEmpty()) {
                        action("Empty trash", Icons.Default.DeleteForever, onEmptyTrash)
                    }
                    action("New folder", Icons.Default.CreateNewFolder, onNewFolder)
                    action("Manage folders", Icons.Default.FolderOpen, onManageFolders)
                    action("Customize sidebar", Icons.Default.Tune, onCustomize)
                    action("Settings", Icons.Default.Settings, onSettings)
                }
                DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                    SortOption.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            trailingIcon = { if (option == state.sortOption) Icon(Icons.Default.Check, "Selected") },
                            onClick = { sorting = false; onSort(option) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderPath(path: List<FolderEntity>, onSelect: (String?) -> Unit, modifier: Modifier) {
    // Keep the current folder visible on narrow screens, with ancestors a swipe away.
    key(path.last().id) {
        Row(
            modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Home", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable { onSelect(null) }.padding(vertical = 12.dp))
            path.forEachIndexed { index, folder ->
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                    Modifier.padding(horizontal = 3.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                val current = index == path.lastIndex
                Text(
                    folder.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clickable { onSelect(folder.id) }.padding(vertical = 12.dp)
                )
            }
        }
    }
}

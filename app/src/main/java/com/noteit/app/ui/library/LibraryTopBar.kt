package com.noteit.app.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.sp
import com.noteit.app.model.ThemeMode
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.data.local.FolderEntity

@Composable
internal fun LibraryTopBar(
    state: LibraryUiState,
    openTabCount: Int,
    onResumeTabs: () -> Unit,
    onSelectFolder: (String?) -> Unit,
    onQuery: (String) -> Unit,
    onSelect: () -> Unit,
    onNewFolder: () -> Unit,
    onNewDatabase: () -> Unit,
    onManageFolders: () -> Unit,
    onCustomize: () -> Unit,
    onImport: () -> Unit,
    onImportMarkdown: () -> Unit = {},
    onNewDocument: () -> Unit = {},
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
            placeholder = { Text("Search notes, docs & PDFs", maxLines = 1) },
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
        val roomy = maxWidth >= 480.dp
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.filter == LibraryFilter.HOME && state.breadcrumbs.isNotEmpty()) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = when (state.preferences.themeMode) {
                        ThemeMode.LIGHT, ThemeMode.DARK -> CircleShape
                        else -> MaterialTheme.shapes.medium
                    },
                    color = libraryPanelColor(state.preferences.themeMode)
                ) {
                    FolderPath(state.breadcrumbs, onSelectFolder)
                }
            } else {
                Text(
                    state.filter.label,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                        .then(if (state.filter == LibraryFilter.HOME) Modifier else Modifier.clickable { onSelectFolder(null) })
                        .padding(start = if (roomy) 20.dp else 12.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            if (roomy && openTabCount > 0) {
                IconButton(onClick = onResumeTabs) {
                    BadgedBox(badge = { Badge { Text("$openTabCount") } }) {
                        Icon(Icons.Default.Tab, "Resume tabs ($openTabCount)")
                    }
                }
            }
            if (roomy) {
                IconButton(onClick = onImport) { Icon(Icons.Default.UploadFile, "Import PDF") }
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
                    if (state.childFolders.isNotEmpty() || state.notebooks.isNotEmpty() || state.documents.isNotEmpty()) {
                        action("Select multiple", Icons.Default.Checklist, onSelect)
                    }
                    if (!roomy) {
                        if (openTabCount > 0) action("Resume tabs ($openTabCount)", Icons.Default.Tab, onResumeTabs)
                        action("Import PDF", Icons.Default.UploadFile, onImport)
                    }
                    if (state.filter != LibraryFilter.TRASH) {
                        action("New document", Icons.Default.Article, onNewDocument)
                        action("Import Markdown (.md)", Icons.Default.Description, onImportMarkdown)
                    }
                    action("Sort", Icons.AutoMirrored.Filled.Sort) { sorting = true }
                    if (state.isGridView) action("List view", Icons.AutoMirrored.Filled.ViewList, onToggleView)
                    else action("Grid view", Icons.Default.GridView, onToggleView)
                    if (state.filter == LibraryFilter.TRASH && state.trashCount > 0) {
                        action("Empty trash", Icons.Default.DeleteForever, onEmptyTrash)
                    }
                    if (state.filter != LibraryFilter.TRASH) {
                        action("Create folder", Icons.Default.CreateNewFolder, onNewFolder)
                    }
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
private fun FolderPath(path: List<FolderEntity>, onSelect: (String?) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f)
    // Scroll deep paths to the current folder, leaving the ancestors reachable by swiping.
    key(path.lastOrNull()?.id) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), reverseScrolling = true)
                .padding(end = 12.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onSelect(null) }) {
                Icon(Icons.Default.Home, "Home", Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
            }
            path.forEachIndexed { index, folder ->
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = muted)
                Row(
                    Modifier.clickable { onSelect(folder.id) }.heightIn(min = 48.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    LibraryFolderIcon(parseHexColor(folder.colorHex), Modifier.size(22.dp))
                    Text(
                        folder.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        color = if (index == path.lastIndex) MaterialTheme.colorScheme.onSurface else muted
                    )
                }
            }
        }
    }
}

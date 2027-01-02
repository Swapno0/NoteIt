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
internal fun DocumentsIconRail(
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
internal fun DocumentsSidebarPanel(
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
    val folderRows = remember(childFoldersByParent, ws.expandedFolderIds) {
        DocumentFolderLogic.treeRows(childFoldersByParent, ws.expandedFolderIds)
    }
    val filteredActiveMatches = remember(activeDocs, query, ws.sortOption) {
        if (query.isEmpty()) emptyList()
        else sortDocs(activeDocs.filter { it.title.lowercase().contains(query) })
    }
    val filteredFavoriteDocs = remember(favoriteDocs, query, ws.sortOption) {
        sortDocs(if (query.isEmpty()) favoriteDocs else favoriteDocs.filter { it.title.lowercase().contains(query) })
    }
    val filteredTrashedDocs = remember(trashedDocs, query, ws.sortOption) {
        sortDocs(if (query.isEmpty()) trashedDocs else trashedDocs.filter { it.title.lowercase().contains(query) })
    }
    val allTagCounts = remember(docIndex) { docIndex.tagCounts() }
    val filteredTagCounts = remember(allTagCounts, query) {
        if (query.isEmpty()) allTagCounts
        else {
            val tagQuery = query.removePrefix("#")
            allTagCounts.filter { (tag, _) -> tag.contains(tagQuery) }
        }
    }
    val tagFilteredDocs = remember(docIndex, ws.selectedSidebarTag, activeDocs, query, ws.sortOption) {
        val tag = ws.selectedSidebarTag ?: return@remember emptyList()
        val matchingIds = docIndex.docIdsForTagPrefix(tag)
        sortDocs(
            activeDocs.filter { it.id in matchingIds }
                .filter { query.isEmpty() || it.title.lowercase().contains(query) }
        )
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
                IconButton(onClick = { ws.exitSelectionMode() }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Icon(Icons.Default.Close, androidx.compose.ui.res.stringResource(com.noteit.app.R.string.cd_cancel_selection), tint = docTheme.bodyTextColor, modifier = Modifier.size(18.dp))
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
                        val matches = filteredActiveMatches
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
                    val list = filteredFavoriteDocs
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
                        val matchingDocs = tagFilteredDocs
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
                        val tagCounts = filteredTagCounts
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
                    val list = filteredTrashedDocs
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
                IconButton(onClick = { onCreateFolder(null) }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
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


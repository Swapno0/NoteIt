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
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.outlined.Article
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
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.documents.documentCoverColor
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

@Composable
internal fun ShelfSectionHeader(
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NotebookShelfItem(
    grid: Boolean,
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
    onSaveAsPdf: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val actions: @Composable () -> Unit = {
        if (!selectionMode) {
            var menuExpanded by remember { mutableStateOf(false) }
            val button = Modifier.size(if (grid) 28.dp else 48.dp)
            val icon = Modifier.size(if (grid) 18.dp else 24.dp)
            if (!isTrash) {
                IconButton(onClick = onFavorite, modifier = button) {
                    Icon(
                        if (notebook.isFavorite) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = "Favorite",
                        tint = if (notebook.isFavorite) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = icon
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = button) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = icon)
                }
                NotebookMenu(
                    expanded = menuExpanded,
                    isTrash = isTrash,
                    onDismiss = { menuExpanded = false },
                    onRename = onRename,
                    onMove = onMove,
                    onDuplicate = onDuplicate,
                    onExportPdf = onExportPdf,
                    onSaveAsPdf = onSaveAsPdf,
                    onTrash = onTrash,
                    onRestore = onRestore,
                    onDeleteForever = onDeleteForever
                )
            }
        }
    }
    if (grid) {
        NotebookGridCard(notebook, selectionMode, isSelected, onClick, onLongClick, actions)
    } else {
        NotebookListRow(notebook, selectionMode, isSelected, onClick, onLongClick, actions)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookGridCard(
    notebook: NotebookEntity,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: @Composable () -> Unit
) {
    val coverColor = parseHexColor(notebook.coverColorHex)
    val coverStyle = runCatching { CoverStyle.valueOf(notebook.coverStyle) }.getOrDefault(CoverStyle.MINIMAL)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Keep the caption and actions outside the rounded cover's clipping path.
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) else Color.Transparent,
                MaterialTheme.shapes.medium
            )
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
            SyncStatusDot(
                synced = notebook.syncStatus == SyncStatus.SYNCED.name,
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                notebook.title,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            actions()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotebookListRow(
    notebook: NotebookEntity,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: @Composable () -> Unit
) {
    val coverColor = parseHexColor(notebook.coverColorHex)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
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
                SyncStatusDot(
                    synced = notebook.syncStatus == SyncStatus.SYNCED.name,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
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
                    "${notebook.pageCount} pages",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            actions()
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
    onSaveAsPdf: () -> Unit,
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
            DropdownMenuItem(
                text = { Text("Save as PDF") },
                leadingIcon = { Icon(Icons.Default.Download, null) },
                onClick = { onDismiss(); onSaveAsPdf() }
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
internal fun EmptyShelfState(
    filter: LibraryFilter,
    hasSearch: Boolean,
    onCreateNotebook: () -> Unit,
    onCreateDocument: () -> Unit = {},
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
            Icons.AutoMirrored.Filled.NoteAdd,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = when {
                hasSearch -> "No matching items found"
                filter == LibraryFilter.TRASH -> "Trash is empty"
                filter == LibraryFilter.FAVORITES -> "No favorites yet"
                filter == LibraryFilter.PDFS -> "No imported PDFs yet"
                else -> "Start your first note or document"
            },
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Create a handwritten notebook, a typed document, or import any PDF.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (filter != LibraryFilter.TRASH && !hasSearch) {
            Spacer(Modifier.height(20.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                Button(onClick = onCreateNotebook) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Notebook")
                }
                OutlinedButton(onClick = onCreateDocument) {
                    Icon(Icons.Outlined.Article, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Document")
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentShelfItem(
    grid: Boolean,
    document: DocumentSummary,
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
    onSaveAsPdf: () -> Unit,
    onExportMarkdown: () -> Unit,
    onSaveAsMarkdown: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val actions: @Composable () -> Unit = {
        if (!selectionMode) {
            var menuExpanded by remember { mutableStateOf(false) }
            val button = Modifier.size(if (grid) 28.dp else 48.dp)
            val icon = Modifier.size(if (grid) 18.dp else 24.dp)
            if (!isTrash) {
                IconButton(onClick = onFavorite, modifier = button) {
                    Icon(
                        if (document.favorite) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = "Favorite",
                        tint = if (document.favorite) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = icon
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = button) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = icon)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    if (isTrash) {
                        DropdownMenuItem(
                            text = { Text("Restore") },
                            leadingIcon = { Icon(Icons.Default.RestoreFromTrash, null) },
                            onClick = { menuExpanded = false; onRestore() }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete Forever") },
                            leadingIcon = { Icon(Icons.Default.DeleteForever, null) },
                            onClick = { menuExpanded = false; onDeleteForever() }
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text("Rename / Color") },
                            leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) },
                            onClick = { menuExpanded = false; onRename() }
                        )
                        DropdownMenuItem(
                            text = { Text("Move to Folder") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                            onClick = { menuExpanded = false; onMove() }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                            onClick = { menuExpanded = false; onDuplicate() }
                        )
                        DropdownMenuItem(
                            text = { Text("Export PDF") },
                            leadingIcon = { Icon(Icons.Default.Share, null) },
                            onClick = { menuExpanded = false; onExportPdf() }
                        )
                        DropdownMenuItem(
                            text = { Text("Save as PDF") },
                            leadingIcon = { Icon(Icons.Default.Download, null) },
                            onClick = { menuExpanded = false; onSaveAsPdf() }
                        )
                        DropdownMenuItem(
                            text = { Text("Export Markdown") },
                            leadingIcon = { Icon(Icons.Default.Share, null) },
                            onClick = { menuExpanded = false; onExportMarkdown() }
                        )
                        DropdownMenuItem(
                            text = { Text("Save as Markdown") },
                            leadingIcon = { Icon(Icons.Default.Download, null) },
                            onClick = { menuExpanded = false; onSaveAsMarkdown() }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menuExpanded = false; onTrash() }
                        )
                    }
                }
            }
        }
    }
    if (grid) {
        DocumentGridCard(document, selectionMode, isSelected, onClick, onLongClick, actions)
    } else {
        DocumentListRow(document, selectionMode, isSelected, onClick, onLongClick, actions)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentGridCard(
    document: DocumentSummary,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: @Composable () -> Unit
) {
    val accent = documentCoverColor(document.coverColor)
    val title = document.title.ifBlank { "Untitled document" }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) else Color.Transparent,
                MaterialTheme.shapes.medium
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(if (isSelected) 4.dp else 0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.76f)
                .shadow(4.dp, MaterialTheme.shapes.medium)
                .clip(MaterialTheme.shapes.medium)
                .then(
                    if (isSelected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                    else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                )
                .background(MaterialTheme.colorScheme.surface)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .background(accent)
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 14.dp, end = 14.dp, top = 28.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Article,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (document.tags.isNotEmpty()) {
                    Text(
                        text = document.tags.take(3).joinToString(" ") { "#$it" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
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
            } else {
                Surface(
                    color = Color(0xFF0D9488),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 14.dp, end = 8.dp)
                ) {
                    Text(
                        "DOC",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            SyncStatusDot(
                synced = document.isSynced,
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                title,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            actions()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentListRow(
    document: DocumentSummary,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: @Composable () -> Unit
) {
    val accent = documentCoverColor(document.coverColor)
    val title = document.title.ifBlank { "Untitled document" }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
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
                    .background(accent.copy(alpha = 0.16f))
                    .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.Article,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                SyncStatusDot(
                    synced = document.isSynced,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        color = Color(0xFF0D9488).copy(alpha = 0.14f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            "Doc",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF0D9488),
                            fontSize = 9.sp,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    if (document.tags.isNotEmpty()) document.tags.take(3).joinToString(" ") { "#$it" } else "Document",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            actions()
        }
    }
}


@Composable
internal fun DatabaseShelfItem(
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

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
internal fun NewNotebookDialog(
    defaultTemplate: PaperTemplate,
    defaultPaperColorHex: String,
    onDismiss: () -> Unit,
    onCreate: (String, String, CoverStyle, PaperTemplate, String, Boolean, Int, NotionPageTemplate?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var coverHex by remember { mutableStateOf(CoverColorPalette.options.first()) }
    var coverStyle by remember { mutableStateOf(CoverStyle.GRADIENT) }
    var template by remember(defaultTemplate) { mutableStateOf(defaultTemplate) }
    var paperHex by remember(defaultPaperColorHex) {
        mutableStateOf(PaperColorPalette.normalizePaperColorHex(defaultPaperColorHex))
    }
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
                        val selected = paperHex.equals(hex, ignoreCase = true)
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
                onCreate(title.ifBlank { "Untitled Note" }, coverHex, coverStyle, template, paperHex, isLandscape, pages, null)
            }) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun AppearanceDialog(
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
fun MoveToFolderDialog(
    dialogTitle: String = "Move to Folder",
    folders: List<FolderEntity>,
    currentFolderId: String?,
    excludedFolderIds: Set<String> = emptySet(),
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit
) {
    val visibleFolders = remember(folders, excludedFolderIds) {
        folderRows(folders.groupBy { it.parentFolderId }).filterNot { it.folder.id in excludedFolderIds }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            LazyColumn {
                item {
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
                }
                items(visibleFolders, key = { it.folder.id }) { (folder, depth) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(if (currentFolderId == folder.id) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { onSelect(folder.id) }
                            .padding(12.dp)
                            .padding(start = (depth.coerceAtMost(6) * 14).dp)
                    ) {
                        LibraryFolderIcon(parseHexColor(folder.colorHex), Modifier.size(24.dp))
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



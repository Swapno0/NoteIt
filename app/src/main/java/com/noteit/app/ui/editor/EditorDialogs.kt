package com.noteit.app.ui.editor

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import com.noteit.app.ui.calendar.CalendarEventEditorDialog
import com.noteit.app.ui.components.ConfirmDeleteDialog
import java.time.LocalDate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.noteit.app.ui.components.dismissKeyboardOnOutsideTouch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.model.EditorTabKind
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.HandwritingCanvas
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.PageTemplateRenderer
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ToolType
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun AddPageDialog(
    defaultTemplate: PaperTemplate,
    defaultPaperColorHex: String,
    pageIndex: Int,
    onDismiss: () -> Unit,
    onInsertPdf: (() -> Unit)? = null,
    onAdd: (PaperTemplate, String) -> Unit
) {
    var template by remember(defaultTemplate) { mutableStateOf(defaultTemplate) }
    var color by remember(defaultPaperColorHex) {
        mutableStateOf(PaperColorPalette.normalizePaperColorHex(defaultPaperColorHex))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add after page ${pageIndex + 1}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (onInsertPdf != null) {
                    OutlinedButton(
                        onClick = onInsertPdf,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Insert PDF after page ${pageIndex + 1}…")
                    }
                    HorizontalDivider()
                }
                PaperPicker(template, color) { paper, hex ->
                    template = paper
                    color = hex
                }
            }
        },
        confirmButton = { Button(onClick = { onAdd(template, color) }) { Text("Add page") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PaperPicker(
    template: PaperTemplate,
    color: String,
    onSelect: (PaperTemplate, String) -> Unit
) {
    PaperTemplate.entries.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { paper ->
                val selected = template == paper
                Column(
                    modifier = Modifier.weight(1f)
                        .clip(MaterialTheme.shapes.small)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            MaterialTheme.shapes.small
                        )
                        .clickable { onSelect(paper, color) }
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                        val canvas = drawContext.canvas.nativeCanvas
                        canvas.save()
                        val scale = size.height / 720f
                        canvas.scale(scale, scale)
                        canvas.clipRect(0f, 0f, size.width / scale, 720f)
                        PageTemplateRenderer.drawTemplate(canvas, size.width / scale, 720f, paper, color)
                        canvas.restore()
                    }
                    Text(paper.displayName, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    Text("Paper color", style = MaterialTheme.typography.labelLarge)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        val normalizedColor = PaperColorPalette.normalizePaperColorHex(color)
        PaperColorPalette.options.forEach { (hex, name) ->
            val selected = hex.equals(normalizedColor, ignoreCase = true)
            Box(
                modifier = Modifier.size(34.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(parseHexColor(hex))
                    .border(
                        if (selected) 3.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        MaterialTheme.shapes.small
                    )
                    .semantics { contentDescription = name }
                    .clickable { onSelect(template, hex) }
            )
        }
    }
}

@Composable
internal fun PageOptionsDialog(
    currentTemplate: PaperTemplate,
    currentPaperColor: String,
    isPdfPage: Boolean,
    hasPdfPages: Boolean = false,
    pdfDarkMode: Boolean = false,
    currentDock: ToolbarDockPosition,
    currentScrollDirection: PageScrollDirection,
    onDismiss: () -> Unit,
    onUpdateStyle: (PaperTemplate, String) -> Unit,
    onUpdateDock: (ToolbarDockPosition) -> Unit,
    onUpdateScrollDirection: (PageScrollDirection) -> Unit,
    onTogglePdfDarkMode: (Boolean) -> Unit = {},
    onCustomizeToolbar: () -> Unit,
    onAlignSelection: () -> Unit,
    onInsertPdf: () -> Unit,
    onOpenPdfOutline: (() -> Unit)? = null,
    onSearchPdfText: (() -> Unit)? = null,
    onAddToCalendar: () -> Unit,
    onClearPage: () -> Unit
) {
    var selectedTemplate by remember { mutableStateOf(currentTemplate) }
    var selectedColor by remember {
        mutableStateOf(PaperColorPalette.normalizePaperColorHex(currentPaperColor))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Page & Toolbar Options") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Page Scroll Direction", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageScrollDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = currentScrollDirection == dir,
                            onClick = { onUpdateScrollDirection(dir) },
                            label = { Text(dir.displayName) }
                        )
                    }
                }

                Text("Toolbar Position", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    ToolbarDockPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = currentDock == pos,
                            onClick = { onUpdateDock(pos) },
                            label = { Text(pos.displayName) }
                        )
                    }
                }

                OutlinedButton(
                    onClick = onCustomizeToolbar,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Customize Toolbar…")
                }

                OutlinedButton(onClick = onAlignSelection, modifier = Modifier.fillMaxWidth()) {
                    Text("Lasso handwriting to align…")
                }

                OutlinedButton(
                    onClick = onInsertPdf,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Insert PDF After This Page…")
                }

                if (onOpenPdfOutline != null) {
                    OutlinedButton(
                        onClick = onOpenPdfOutline,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Table of Contents…")
                    }
                }

                if (onSearchPdfText != null) {
                    OutlinedButton(
                        onClick = onSearchPdfText,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Search PDF Text…")
                    }
                }

                if (hasPdfPages) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Dark Mode PDF Reading",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Soft-inverts PDF pages only — keeps ink colors untouched",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = pdfDarkMode,
                            onCheckedChange = onTogglePdfDarkMode
                        )
                    }
                }

                OutlinedButton(
                    onClick = onAddToCalendar,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Add to Calendar…")
                }

                if (!isPdfPage) {
                    HorizontalDivider()
                    PaperPicker(selectedTemplate, selectedColor) { template, color ->
                        selectedTemplate = template
                        selectedColor = color
                        onUpdateStyle(template, color)
                    }
                }

                HorizontalDivider()
                OutlinedButton(onClick = onClearPage, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear All Ink on This Page", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
internal fun SecondaryNotePickerDialog(
    currentNotebookId: String?,
    notebooks: List<NotebookEntity>,
    onDismiss: () -> Unit,
    onCreateStudyNote: () -> Unit,
    onSelectNotebook: (String, Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open in Split Screen") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onCreateStudyNote, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Split Study Note")
                }
                if (notebooks.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text("Or open an existing notebook (live sync):", style = MaterialTheme.typography.labelMedium)
                    notebooks.forEach { nb ->
                        val isCurrent = nb.id == currentNotebookId
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectNotebook(nb.id, true) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    if (isCurrent) "${nb.title} (2-page live view)" else nb.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onSelectNotebook(nb.id, true) }) {
                                    Text("Split")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun UnifiedSplitPickerDialog(
    primaryId: String,
    primaryKind: EditorTabKind,
    currentSecondaryId: String?,
    currentSecondaryKind: EditorTabKind?,
    notebooks: List<NotebookEntity>,
    documents: List<DocumentSummary>,
    onDismiss: () -> Unit,
    onCreateSplitNotebook: () -> Unit,
    onCreateSplitDocument: () -> Unit,
    onSelect: (id: String, kind: EditorTabKind) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filteredNotebooks = remember(notebooks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) notebooks
        else notebooks.filter { it.title.lowercase().contains(q) }
    }
    val filteredDocuments = remember(documents, query) {
        val q = query.trim().lowercase()
        documents.filterNot { it.deleted }.filter {
            q.isEmpty() || it.title.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open in Split Screen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onCreateSplitNotebook,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New Note", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onCreateSplitDocument,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New Doc", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search notebooks, PDFs & docs") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (filteredNotebooks.isEmpty() && filteredDocuments.isEmpty()) {
                        Text(
                            "No matching items found.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    filteredNotebooks.forEach { nb ->
                        val isPrimarySelf = primaryKind == EditorTabKind.NOTEBOOK && nb.id == primaryId
                        val isCurrentSplit = currentSecondaryKind == EditorTabKind.NOTEBOOK && nb.id == currentSecondaryId
                        val isPdf = nb.pdfFileName != null
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isCurrentSplit) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(nb.id, EditorTabKind.NOTEBOOK) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPdf) Icons.Default.PictureAsPdf else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = if (isPdf) Color(0xFFDC2626) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        if (isPrimarySelf) "${nb.title} (2-page live view)" else nb.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrentSplit) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${nb.pageCount} page(s)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    if (isCurrentSplit) "Open" else "Split",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    filteredDocuments.forEach { doc ->
                        val isPrimarySelf = primaryKind == EditorTabKind.DOCUMENT && doc.id == primaryId
                        val isCurrentSplit = currentSecondaryKind == EditorTabKind.DOCUMENT && doc.id == currentSecondaryId
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = when {
                                isCurrentSplit -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                isPrimarySelf -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isPrimarySelf) { onSelect(doc.id, EditorTabKind.DOCUMENT) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Article,
                                    contentDescription = null,
                                    tint = Color(0xFF0D9488).copy(alpha = if (isPrimarySelf) 0.45f else 1f),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        doc.title.ifBlank { "Untitled document" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrentSplit) FontWeight.SemiBold else FontWeight.Normal,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isPrimarySelf) 0.5f else 1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (isPrimarySelf) "Currently open" else "Document",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!isPrimarySelf) {
                                    Text(
                                        if (isCurrentSplit) "Open" else "Split",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color(0xFF0D9488),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun TextBoxEditorDialog(
    existing: CanvasTextBox?,
    defaultColorArgb: Long,
    onDismiss: () -> Unit,
    onConfirm: (String, Float, Long, Long?, Boolean, Boolean) -> Unit
) {
    var text by remember { mutableStateOf(existing?.text ?: "") }
    var fontSize by remember { mutableFloatStateOf(existing?.fontSizeSp ?: 24f) }
    var colorArgb by remember { mutableStateOf(existing?.colorArgb ?: defaultColorArgb) }
    var hasHighlight by remember { mutableStateOf(existing?.backgroundColorArgb != null) }
    var isBold by remember { mutableStateOf(existing?.isBold ?: false) }
    var isItalic by remember { mutableStateOf(existing?.isItalic ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dismissKeyboardOnOutsideTouch(),
        title = { Text(if (existing == null) "Add Text Box" else "Edit Text Box") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Text") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Size: ${fontSize.toInt()} pt", style = MaterialTheme.typography.labelMedium)
                Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 14f..56f)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = isBold, onClick = { isBold = !isBold }, label = { Text("Bold") })
                    FilterChip(selected = isItalic, onClick = { isItalic = !isItalic }, label = { Text("Italic") })
                    FilterChip(selected = hasHighlight, onClick = { hasHighlight = !hasHighlight }, label = { Text("Highlight") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InkColorPalette.quickColors.forEach { argb ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(argb.toInt()))
                                .border(
                                    if (argb == colorArgb) 2.5.dp else 1.dp,
                                    if (argb == colorArgb) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    CircleShape
                                )
                                .clickable { colorArgb = argb }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onConfirm(
                    text,
                    fontSize,
                    colorArgb,
                    if (hasHighlight) 0x80FEF08A else null,
                    isBold,
                    isItalic
                )
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun LivePageIndicatorText(
    pageIndexFlow: kotlinx.coroutines.flow.StateFlow<Int>,
    pageCount: Int,
    prefix: String = "",
    separator: String = "/",
    modifier: Modifier = Modifier
) {
    val displayedIndex by pageIndexFlow.collectAsState()
    val shown = if (pageCount == 0) 0 else (displayedIndex + 1).coerceIn(1, pageCount)
    Text(
        "$prefix$shown$separator$pageCount",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
    )
}

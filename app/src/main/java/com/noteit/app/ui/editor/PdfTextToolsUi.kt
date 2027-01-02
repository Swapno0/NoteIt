package com.noteit.app.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.ink.PagePress
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.pdf.PdfNavigationHelper
import com.noteit.app.pdf.PdfOutlineEntry
import com.noteit.app.pdf.PdfPageLinkTarget
import com.noteit.app.pdf.PdfTextOverlay
import com.noteit.app.pdf.PdfTextService
import com.noteit.app.pdf.PdfTextService.DragSelectionMode
import kotlinx.coroutines.*
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun PdfSearchButton(tools: PdfTextTools, compact: Boolean = false) {
    if (tools.hasPdfPages) {
        IconButton(
            onClick = { if (tools.searchOpen) tools.closeSearch() else tools.openSearch() },
            modifier = if (compact) Modifier.size(30.dp) else Modifier
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = "Search PDF text",
                tint = if (tools.searchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = if (compact) Modifier.size(16.dp) else Modifier.size(22.dp)
            )
        }
    }
}

@Composable
internal fun PdfSelectionContextMenu(
    tools: PdfTextTools,
    currentPageId: String?,
    onHighlight: (PdfTextService.Selection, Long) -> Unit,
    onUnderline: (PdfTextService.Selection, Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = tools.selection ?: return
    val anchor = tools.selectionAnchorRect ?: return
    if (tools.isDraggingSelection || selected.page.id != currentPageId) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val gapPx = with(density) { 12.dp.roundToPx() }
    val bottomClearancePx = with(density) { 40.dp.roundToPx() }
    val edgePadPx = with(density) { 8.dp.roundToPx() }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var menuSize by remember { mutableStateOf(IntSize.Zero) }

    val trimmedQuery = remember(selected.text) { selected.text.trim() }
    val canFind = trimmedQuery.length in 1..60

    Box(modifier = modifier.onSizeChanged { containerSize = it }) {
        val offset = if (containerSize.width > 0 && menuSize.width > 0) {
            computeSelectionMenuOffset(
                anchorLeft = anchor.left,
                anchorTop = anchor.top,
                anchorRight = anchor.right,
                anchorBottom = anchor.bottom,
                menuWidth = menuSize.width,
                menuHeight = menuSize.height,
                containerWidth = containerSize.width,
                containerHeight = containerSize.height,
                gapPx = gapPx,
                bottomClearancePx = bottomClearancePx,
                edgePadPx = edgePadPx
            )
        } else {
            (-10000) to (-10000)
        }

        Surface(
            modifier = Modifier
                .offset { IntOffset(offset.first, offset.second) }
                .onSizeChanged { menuSize = it },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    PdfMenuActionButton(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy",
                        tint = MaterialTheme.colorScheme.onSurface
                    ) {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("PDF text", selected.text))
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        tools.clearSelection()
                    }
                    PdfMenuActionButton(
                        icon = Icons.Default.AutoFixHigh,
                        label = "Highlight",
                        tint = Color(tools.highlightColorArgb.toInt())
                    ) {
                        onHighlight(selected, tools.highlightColorArgb)
                        tools.clearSelection()
                    }
                    PdfMenuActionButton(
                        icon = Icons.Default.FormatUnderlined,
                        label = "Underline",
                        tint = Color(PDF_UNDERLINE_DEFAULT_COLOR.toInt())
                    ) {
                        onUnderline(selected, PDF_UNDERLINE_DEFAULT_COLOR)
                        tools.clearSelection()
                    }
                    if (canFind) {
                        PdfMenuActionButton(
                            icon = Icons.Default.Search,
                            label = "Find",
                            tint = MaterialTheme.colorScheme.primary
                        ) {
                            tools.openSearch(trimmedQuery)
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    PDF_HIGHLIGHT_SWATCHES.forEach { colorArgb ->
                        val isActive = colorArgb == tools.highlightColorArgb
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(colorArgb.toInt()))
                                .border(
                                    width = if (isActive) 2.dp else 1.dp,
                                    color = if (isActive) MaterialTheme.colorScheme.onSurface else Color.Black.copy(alpha = 0.18f),
                                    shape = CircleShape
                                )
                                .clickable {
                                    tools.highlightColorArgb = colorArgb
                                    onHighlight(selected, colorArgb)
                                    tools.clearSelection()
                                }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfMenuActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
internal fun PdfSearchBar(
    tools: PdfTextTools,
    modifier: Modifier = Modifier
) {
    if (!tools.searchOpen) return

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    // Debounced auto-search for queries of 2+ characters (IME Search works for any non-blank query).
    LaunchedEffect(tools.query, tools.matchCase) {
        val q = tools.query.trim()
        if (q.length >= 2 && !tools.hasSearched && !tools.busy) {
            delay(400)
            tools.search()
        }
    }

    Column(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .widthIn(max = 520.dp)
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
            ) {
                if (tools.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (tools.query.isEmpty()) {
                        Text(
                            "Search PDF text…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = tools.query,
                        onValueChange = tools::onQueryChanged,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { tools.search() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                    )
                }

                val statusLabel = when {
                    tools.busy -> "p.${tools.progress}/${tools.pages.size}"
                    tools.results.isNotEmpty() -> {
                        val currentNum = tools.batchGlobalOffset + tools.activeMatchIndex + 1
                        val totalInWindow = tools.batchGlobalOffset + tools.results.size
                        val suffix = if (tools.nextCursor != null) "+" else ""
                        "$currentNum/$totalInWindow$suffix"
                    }
                    tools.hasSearched -> "0/0"
                    else -> ""
                }
                if (statusLabel.isNotEmpty()) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (tools.matchCase) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { tools.toggleMatchCase() }
                ) {
                    Text(
                        text = "Aa",
                        fontSize = 12.sp,
                        fontWeight = if (tools.matchCase) FontWeight.Bold else FontWeight.Normal,
                        color = if (tools.matchCase) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }

                IconButton(
                    enabled = !tools.busy && tools.results.isNotEmpty(),
                    onClick = tools::prevMatch,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Previous match", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    enabled = !tools.busy && tools.results.isNotEmpty(),
                    onClick = tools::nextMatch,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Next match", modifier = Modifier.size(18.dp))
                }
                if (tools.results.isNotEmpty()) {
                    IconButton(
                        onClick = { tools.showResultsList = !tools.showResultsList },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.FormatListBulleted,
                            contentDescription = "Show match list",
                            tint = if (tools.showResultsList) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = tools::closeSearch,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close search", modifier = Modifier.size(18.dp))
                }
            }
        }

        if (!tools.busy && tools.hasSearched && tools.results.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shadowElevation = 4.dp
            ) {
                Text(
                    "No matches (scanned images without text aren't searchable)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        if (tools.showResultsList && tools.results.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                tonalElevation = 3.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                    itemsIndexed(tools.results) { idx, match ->
                        val isActive = idx == tools.activeMatchIndex
                        ListItem(
                            headlineContent = {
                                Text(
                                    "Page ${match.pageIndex + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            supportingContent = {
                                Text(
                                    match.preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else Color.Transparent
                            ),
                            modifier = Modifier.clickable { tools.selectMatch(idx) }
                        )
                    }
                    if (tools.nextCursor != null) {
                        item {
                            TextButton(
                                onClick = tools::loadNextBatch,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("Next results")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PdfOutlineButton(tools: PdfTextTools, compact: Boolean = false) {
    if (tools.hasPdfPages) {
        IconButton(
            onClick = { if (tools.outlineOpen) tools.closeOutline() else tools.openOutline() },
            modifier = if (compact) Modifier.size(30.dp) else Modifier
        ) {
            Icon(
                Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = "Table of Contents",
                tint = if (tools.outlineOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = if (compact) Modifier.size(16.dp) else Modifier.size(22.dp)
            )
        }
    }
}

@Composable
internal fun PdfOutlineDialog(
    tools: PdfTextTools,
    currentPageIndex: Int,
    onNavigate: (Int) -> Unit
) {
    if (!tools.outlineOpen) return
    var filterQuery by remember { mutableStateOf("") }
    var expandedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var initializedExpansion by remember { mutableStateOf(false) }

    val activeId = remember(tools.outlineEntries, currentPageIndex) {
        PdfNavigationHelper.findActiveOutlineId(tools.outlineEntries, currentPageIndex)
    }

    LaunchedEffect(tools.outlineEntries, activeId) {
        if (!initializedExpansion && tools.outlineEntries.isNotEmpty()) {
            val initial = HashSet<String>()
            // Expand top-level chapters & ancestors of the current page
            for (root in tools.outlineEntries) {
                initial.add(root.id)
            }
            if (activeId != null) {
                initial.addAll(PdfNavigationHelper.findAncestorIds(tools.outlineEntries, activeId))
            }
            expandedIds = initial
            initializedExpansion = true
        }
    }

    val flatRows = remember(tools.outlineEntries, expandedIds, filterQuery) {
        PdfNavigationHelper.flattenOutline(tools.outlineEntries, expandedIds, filterQuery)
    }

    Dialog(
        onDismissRequest = tools::closeOutline,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 640.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.MenuBook,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Table of Contents",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = tools::closeOutline) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                if (tools.outlineEntries.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        singleLine = true,
                        placeholder = { Text("Filter chapters…") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = if (filterQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { filterQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear filter")
                                }
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(10.dp))
                when {
                    tools.outlineLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "Reading PDF outline…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    tools.outlineEntries.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "This PDF does not include a Table of Contents.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    flatRows.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "No chapters match \"$filterQuery\".",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 460.dp)
                        ) {
                            itemsIndexed(
                                items = flatRows,
                                key = { _, row -> row.entry.id }
                            ) { _, row ->
                                val entry = row.entry
                                val isActive = entry.id == activeId
                                val indent = (entry.depth * 14).coerceAtMost(84).dp
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                            else Color.Transparent
                                        )
                                        .clickable(enabled = entry.notebookPageIndex != null) {
                                            entry.notebookPageIndex?.let { target ->
                                                onNavigate(target)
                                                tools.closeOutline()
                                            }
                                        }
                                        .padding(start = 6.dp + indent, end = 10.dp, top = 8.dp, bottom = 8.dp)
                                ) {
                                    if (row.hasChildren) {
                                        IconButton(
                                            onClick = {
                                                expandedIds = if (entry.id in expandedIds) {
                                                    expandedIds - entry.id
                                                } else {
                                                    expandedIds + entry.id
                                                }
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                if (row.isExpanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                                                contentDescription = if (row.isExpanded) "Collapse" else "Expand",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else {
                                        Spacer(Modifier.width(28.dp))
                                    }
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isActive || entry.depth == 0) FontWeight.SemiBold else FontWeight.Normal,
                                        color = when {
                                            isActive -> MaterialTheme.colorScheme.primary
                                            entry.notebookPageIndex == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                            else -> MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (entry.notebookPageIndex != null) {
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Text(
                                                text = "p. ${entry.notebookPageIndex + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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
}

@Composable
internal fun PdfExternalLinkDialog(
    url: String,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.OpenInBrowser, contentDescription = null) },
        title = { Text("Open link?") },
        text = {
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis
            )
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = onCopy) { Text("Copy") }
            }
        },
        confirmButton = {
            Button(onClick = onOpen) { Text("Open") }
        }
    )
}

@Composable
internal fun PdfJumpBackChip(
    tools: PdfTextTools,
    modifier: Modifier = Modifier
) {
    val targetIdx = tools.jumpBackPageIndex ?: return
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        shadowElevation = 6.dp,
        tonalElevation = 4.dp
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable { tools.consumeJumpBack() }
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Undo,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Back to p. ${targetIdx + 1}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.inverseOnSurface
            )
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = tools::dismissJumpBack,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.8f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
internal fun PdfTextErrorDialog(tools: PdfTextTools) {
    tools.error?.let { message ->
        AlertDialog(
            onDismissRequest = { tools.error = null },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { tools.error = null }) { Text("OK") }
            }
        )
    }
}

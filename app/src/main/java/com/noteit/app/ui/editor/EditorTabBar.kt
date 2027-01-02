package com.noteit.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.model.EditorTab
import com.noteit.app.model.EditorTabKind
import kotlinx.coroutines.delay

@Composable
fun EditorTabBar(
    tabs: List<EditorTab>,
    activeNotebookId: String,
    notebooksById: Map<String, NotebookEntity>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onOpenTabPicker: () -> Unit,
    onReorderTab: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> },
    documentsById: Map<String, DocumentSummary> = emptyMap(),
    secondaryOpenId: String? = null,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val latestTabs by rememberUpdatedState(tabs)
    val latestOnReorderTab by rememberUpdatedState(onReorderTab)
    val edgeScrollThresholdPx = with(density) { 40.dp.toPx() }
    val edgeScrollStepPx = with(density) { 10.dp.toPx() }

    var localTabs by remember { mutableStateOf(tabs) }
    var draggingNotebookId by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableIntStateOf(-1) }
    var dragCurrentIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var pointerX by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(tabs, draggingNotebookId) {
        if (draggingNotebookId == null) {
            localTabs = tabs
        }
    }

    val activeIdx = localTabs.indexOfFirst { it.notebookId == activeNotebookId }

    LaunchedEffect(activeNotebookId, tabs.size) {
        if (draggingNotebookId == null && activeIdx >= 0) {
            listState.animateScrollToItem(activeIdx)
        }
    }

    LaunchedEffect(draggingNotebookId) {
        while (draggingNotebookId != null) {
            val viewportEnd = listState.layoutInfo.viewportEndOffset.toFloat()
            val scrollDelta = when {
                pointerX < edgeScrollThresholdPx && listState.canScrollBackward -> -edgeScrollStepPx
                pointerX > viewportEnd - edgeScrollThresholdPx && listState.canScrollForward -> edgeScrollStepPx
                else -> 0f
            }
            if (scrollDelta != 0f) {
                val consumed = listState.scrollBy(scrollDelta)
                if (consumed != 0f) {
                    dragOffsetX += consumed
                    val currentId = draggingNotebookId
                    if (currentId != null) {
                        val visible = listState.layoutInfo.visibleItemsInfo
                        val currentInfo = visible.firstOrNull { it.key == currentId }
                        if (currentInfo != null) {
                            val draggedCenter = currentInfo.offset + currentInfo.size / 2f + dragOffsetX
                            val targetInfo = visible.firstOrNull { item ->
                                if (item.key == currentId) return@firstOrNull false
                                val mid = item.offset + item.size / 2f
                                if (item.index > currentInfo.index) draggedCenter > mid
                                else draggedCenter < mid
                            }
                            if (targetInfo != null) {
                                val fromIdx = localTabs.indexOfFirst { it.notebookId == currentId }
                                val toIdx = targetInfo.index.coerceIn(0, localTabs.lastIndex)
                                if (fromIdx >= 0 && fromIdx != toIdx) {
                                    val mutable = localTabs.toMutableList()
                                    val moved = mutable.removeAt(fromIdx)
                                    mutable.add(toIdx, moved)
                                    localTabs = mutable
                                    dragCurrentIndex = toIdx
                                    dragOffsetX += (currentInfo.offset - targetInfo.offset).toFloat()
                                }
                            }
                        }
                    }
                }
            }
            delay(16L)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .padding(top = 4.dp, start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            LazyRow(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(tabs.size) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                    val x = offset.x.toInt()
                                    x in info.offset..(info.offset + info.size)
                                } ?: return@detectDragGesturesAfterLongPress
                                val id = item.key as? String ?: return@detectDragGesturesAfterLongPress
                                draggingNotebookId = id
                                dragStartIndex = item.index
                                dragCurrentIndex = item.index
                                dragOffsetX = 0f
                                pointerX = offset.x
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, dragAmount ->
                                val currentId = draggingNotebookId ?: return@detectDragGesturesAfterLongPress
                                change.consume()
                                dragOffsetX += dragAmount.x
                                pointerX = change.position.x

                                val visible = listState.layoutInfo.visibleItemsInfo
                                val currentInfo = visible.firstOrNull { it.key == currentId }
                                    ?: return@detectDragGesturesAfterLongPress
                                val draggedCenter = currentInfo.offset + currentInfo.size / 2f + dragOffsetX
                                val targetInfo = visible.firstOrNull { item ->
                                    if (item.key == currentId) return@firstOrNull false
                                    val mid = item.offset + item.size / 2f
                                    if (item.index > currentInfo.index) draggedCenter > mid
                                    else draggedCenter < mid
                                }
                                if (targetInfo != null) {
                                    val fromIdx = localTabs.indexOfFirst { it.notebookId == currentId }
                                    val toIdx = targetInfo.index.coerceIn(0, localTabs.lastIndex)
                                    if (fromIdx >= 0 && fromIdx != toIdx) {
                                        val mutable = localTabs.toMutableList()
                                        val moved = mutable.removeAt(fromIdx)
                                        mutable.add(toIdx, moved)
                                        localTabs = mutable
                                        dragCurrentIndex = toIdx
                                        dragOffsetX += (currentInfo.offset - targetInfo.offset).toFloat()
                                    }
                                }
                            },
                            onDragEnd = {
                                val from = dragStartIndex
                                val to = dragCurrentIndex
                                draggingNotebookId = null
                                dragStartIndex = -1
                                dragCurrentIndex = -1
                                dragOffsetX = 0f
                                if (from >= 0 && to >= 0 && from != to) {
                                    latestOnReorderTab(from, to)
                                } else {
                                    localTabs = latestTabs
                                }
                            },
                            onDragCancel = {
                                draggingNotebookId = null
                                dragStartIndex = -1
                                dragCurrentIndex = -1
                                dragOffsetX = 0f
                                localTabs = latestTabs
                            }
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(end = 4.dp)
            ) {
                items(localTabs, key = { it.notebookId }) { tab ->
                    val isDoc = tab.kind == EditorTabKind.DOCUMENT
                    val nb = if (!isDoc) notebooksById[tab.notebookId] else null
                    val doc = if (isDoc) documentsById[tab.notebookId] else null
                    val isActive = tab.notebookId == activeNotebookId
                    val isSecondaryOpen = !isActive && tab.notebookId == secondaryOpenId
                    val isDragging = tab.notebookId == draggingNotebookId
                    val isPdf = !isDoc && nb?.pdfFileName != null
                    val title = when {
                        isDoc -> doc?.title?.ifBlank { "Untitled document" } ?: "Document"
                        else -> nb?.title ?: "Note"
                    }
                    val tabIcon = when {
                        isDoc -> Icons.Default.Article
                        isPdf -> Icons.Default.PictureAsPdf
                        else -> Icons.Default.Description
                    }
                    val activeIconTint = when {
                        isDoc -> Color(0xFF0D9488)
                        isPdf -> Color(0xFFDC2626)
                        else -> MaterialTheme.colorScheme.primary
                    }

                    Surface(
                        shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
                        color = when {
                            isDragging -> MaterialTheme.colorScheme.surface
                            isActive -> MaterialTheme.colorScheme.surface
                            else -> Color.Transparent
                        },
                        border = when {
                            isDragging -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            isActive -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            else -> null
                        },
                        modifier = Modifier
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                translationX = if (isDragging) dragOffsetX else 0f
                                scaleX = if (isDragging) 1.04f else 1f
                                scaleY = if (isDragging) 1.04f else 1f
                                shadowElevation = if (isDragging) 12f else 0f
                            }
                            .fillMaxHeight()
                            .width(164.dp)
                            .clickable(enabled = draggingNotebookId == null) {
                                if (!isActive) onSelectTab(tab.notebookId)
                            }
                    ) {
                        Box(modifier = Modifier.fillMaxHeight()) {
                            if (isActive || isDragging) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(2.5.dp)
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                            } else if (isSecondaryOpen) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .padding(start = 10.dp, end = 6.dp)
                            ) {
                                Icon(
                                    imageVector = tabIcon,
                                    contentDescription = null,
                                    tint = if (isActive || isDragging || isSecondaryOpen) {
                                        activeIconTint
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isActive || isDragging) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isActive || isDragging) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = draggingNotebookId == null) { onCloseTab(tab.notebookId) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close tab",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                            if (!isActive && !isDragging) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(1.dp)
                                        .height(18.dp)
                                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                                )
                            }
                        }
                    }
                }
            }

            IconButton(
                onClick = onOpenTabPicker,
                modifier = Modifier
                    .size(32.dp)
                    .padding(bottom = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Open or create tab",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun OpenTabPickerDialog(
    notebooks: List<NotebookEntity>,
    openTabIds: Set<String>,
    onDismiss: () -> Unit,
    onCreateNewNote: () -> Unit,
    onSelectNotebook: (String) -> Unit,
    documents: List<DocumentSummary> = emptyList(),
    onCreateNewDocument: (() -> Unit)? = null,
    onSelectDocument: ((String) -> Unit)? = null
) {
    var query by remember { mutableStateOf("") }
    val filteredNotebooks = remember(notebooks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) notebooks
        else notebooks.filter { it.title.lowercase().contains(q) }
    }
    val filteredDocuments = remember(documents, query, onSelectDocument) {
        if (onSelectDocument == null) emptyList()
        else {
            val q = query.trim().lowercase()
            documents.filterNot { it.deleted }.filter {
                q.isEmpty() || it.title.lowercase().contains(q)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open in Tab") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onCreateNewDocument != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = onCreateNewNote,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Note", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = onCreateNewDocument,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Article, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Document", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else {
                    Button(
                        onClick = onCreateNewNote,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New Blank Note")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(if (onSelectDocument != null) "Search notes, PDFs & documents" else "Search notebooks & PDFs") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (filteredNotebooks.isEmpty() && filteredDocuments.isEmpty()) {
                    Text(
                        if (onSelectDocument != null) "No matching notebooks or documents found." else "No matching notebooks found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredNotebooks, key = { "nb-${it.id}" }) { nb ->
                            val isOpen = nb.id in openTabIds
                            val isPdf = nb.pdfFileName != null
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isOpen) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectNotebook(nb.id) }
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
                                            nb.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${nb.pageCount} page(s)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isOpen) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                "Open",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        items(filteredDocuments, key = { "doc-${it.id}" }) { doc ->
                            val isOpen = doc.id in openTabIds
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isOpen) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDocument?.invoke(doc.id) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Article,
                                        contentDescription = null,
                                        tint = Color(0xFF0D9488),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            doc.title.ifBlank { "Untitled document" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "Document",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isOpen) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                "Open",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

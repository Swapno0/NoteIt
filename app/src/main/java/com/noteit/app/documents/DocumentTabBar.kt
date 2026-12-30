package com.noteit.app.documents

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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import com.noteit.app.ui.theme.LocalDocumentTheme
import kotlinx.coroutines.delay

/** Compact, theme-driven tab strip strictly for typed Documents. */
@Composable
fun DocumentTabBar(
    tabs: List<DocumentTab>,
    activeDocId: String?,
    documentsById: Map<String, DocumentSummary>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onOpenTabPicker: () -> Unit,
    onReorderTab: (fromIndex: Int, toIndex: Int) -> Unit,
    secondaryOpenDocId: String? = null,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val latestTabs by rememberUpdatedState(tabs)
    val latestOnReorderTab by rememberUpdatedState(onReorderTab)
    val density = LocalDensity.current
    val edgeScrollThresholdPx = with(density) { 40.dp.toPx() }
    val edgeScrollStepPx = with(density) { 10.dp.toPx() }

    var localTabs by remember { mutableStateOf(tabs) }
    var draggingDocId by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableIntStateOf(-1) }
    var dragCurrentIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var pointerX by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(tabs, draggingDocId) {
        if (draggingDocId == null) localTabs = tabs
    }

    val activeIdx = localTabs.indexOfFirst { it.docId == activeDocId }
    LaunchedEffect(activeDocId, tabs.size) {
        if (draggingDocId == null && activeIdx >= 0) {
            listState.animateScrollToItem(activeIdx)
        }
    }

    LaunchedEffect(draggingDocId) {
        while (draggingDocId != null) {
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
                    val currentId = draggingDocId
                    if (currentId != null) {
                        val visible = listState.layoutInfo.visibleItemsInfo
                        val currentInfo = visible.firstOrNull { it.key == currentId }
                        if (currentInfo != null) {
                            val draggedCenter = currentInfo.offset + currentInfo.size / 2f + dragOffsetX
                            val targetInfo = visible.firstOrNull { item ->
                                if (item.key == currentId) return@firstOrNull false
                                val mid = item.offset + item.size / 2f
                                if (item.index > currentInfo.index) draggedCenter > mid else draggedCenter < mid
                            }
                            if (targetInfo != null) {
                                val fromIdx = localTabs.indexOfFirst { it.docId == currentId }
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
            .background(docTheme.railBackground)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(top = 4.dp, start = 6.dp, end = 4.dp),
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
                                draggingDocId = id
                                dragStartIndex = item.index
                                dragCurrentIndex = item.index
                                dragOffsetX = 0f
                                pointerX = offset.x
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, dragAmount ->
                                val currentId = draggingDocId ?: return@detectDragGesturesAfterLongPress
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
                                    if (item.index > currentInfo.index) draggedCenter > mid else draggedCenter < mid
                                }
                                if (targetInfo != null) {
                                    val fromIdx = localTabs.indexOfFirst { it.docId == currentId }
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
                                draggingDocId = null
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
                                draggingDocId = null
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
                items(localTabs, key = { it.docId }) { tab ->
                    val doc = documentsById[tab.docId]
                    val isActive = tab.docId == activeDocId
                    val isSecondaryOpen = !isActive && tab.docId == secondaryOpenDocId
                    val isDragging = tab.docId == draggingDocId
                    val title = doc?.title?.ifBlank { "Untitled document" } ?: "Document"

                    Surface(
                        shape = RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp),
                        color = when {
                            isDragging || isActive -> docTheme.editorCanvas
                            else -> Color.Transparent
                        },
                        border = when {
                            isDragging -> BorderStroke(1.dp, docTheme.linkColor)
                            isActive -> BorderStroke(1.dp, docTheme.hairlineBorder)
                            else -> null
                        },
                        modifier = Modifier
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                translationX = if (isDragging) dragOffsetX else 0f
                                scaleX = if (isDragging) 1.03f else 1f
                                scaleY = if (isDragging) 1.03f else 1f
                                shadowElevation = if (isDragging) 10f else 0f
                            }
                            .fillMaxHeight()
                            .width(168.dp)
                            .clickable(enabled = draggingDocId == null) {
                                if (!isActive) onSelectTab(tab.docId)
                            }
                    ) {
                        Box(modifier = Modifier.fillMaxHeight()) {
                            if (isActive || isDragging) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(docTheme.linkColor)
                                )
                            } else if (isSecondaryOpen) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(docTheme.linkColor.copy(alpha = 0.45f))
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
                                    imageVector = Icons.Outlined.Article,
                                    contentDescription = null,
                                    tint = if (isActive || isDragging || isSecondaryOpen) docTheme.linkColor else docTheme.mutedTextColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                    fontWeight = if (isActive || isDragging) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isActive || isDragging) docTheme.bodyTextColor else docTheme.mutedTextColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = draggingDocId == null) { onCloseTab(tab.docId) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close tab",
                                        tint = docTheme.mutedTextColor,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                            if (!isActive && !isDragging) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(1.dp)
                                        .height(16.dp)
                                        .background(docTheme.hairlineBorder)
                                )
                            }
                        }
                    }
                }
            }

            IconButton(
                onClick = onOpenTabPicker,
                modifier = Modifier
                    .size(30.dp)
                    .padding(bottom = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Open or create document tab",
                    tint = docTheme.mutedTextColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        HorizontalDivider(color = docTheme.hairlineBorder)
    }
}

/** Document-only dialog for opening an existing document or creating a new one in a tab. */
@Composable
fun DocumentTabPickerDialog(
    documents: List<DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    openTabIds: Set<String>,
    onDismiss: () -> Unit,
    onCreateNewDocument: () -> Unit,
    onSelectDocument: (String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(documents, query) {
        val q = query.trim().lowercase()
        documents.filterNot { it.deleted }
            .filter { q.isEmpty() || it.title.lowercase().contains(q) }
            .sortedByDescending { it.updatedAt }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Text(
                "Open Document Tab",
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onCreateNewDocument,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Document", style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily))
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search documents…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (filtered.isEmpty()) {
                    Text(
                        "No matching documents found.",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filtered, key = { it.id }) { doc ->
                            val isOpen = doc.id in openTabIds
                            val folderName = doc.folderId?.let { foldersById[it]?.name } ?: "Documents"
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isOpen) docTheme.activePillBackground.copy(alpha = 0.22f) else docTheme.elevatedSurface.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDocument(doc.id) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Article,
                                        contentDescription = null,
                                        tint = docTheme.linkColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            doc.title.ifBlank { "Untitled document" },
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.bodyTextColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            folderName,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.mutedTextColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (isOpen) {
                                        Surface(
                                            shape = MaterialTheme.shapes.extraSmall,
                                            color = docTheme.activePillBackground
                                        ) {
                                            Text(
                                                "Open",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                                color = docTheme.activePillContent,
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

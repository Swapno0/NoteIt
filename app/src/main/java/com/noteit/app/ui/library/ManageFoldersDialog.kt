package com.noteit.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.ui.components.parseHexColor
import kotlin.math.roundToInt

@Composable
internal fun ManageFoldersDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onCreate: (String?) -> Unit,
    onRename: (FolderEntity) -> Unit,
    onMove: (FolderEntity) -> Unit,
    onDelete: (FolderEntity) -> Unit,
    onReorder: (String?, String, String) -> Unit
) {
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    val children = remember(folders) { folders.groupBy { it.parentFolderId } }
    val rows = remember(children, expanded) { folderRows(children, expanded) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 620.dp).fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text("Manage folders", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = { onCreate(null) }) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(12.dp))
                    Text("Create folder")
                }
                HorizontalDivider()
                if (rows.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No folders yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    ReorderableFolderList(rows, children, onReorder) { row ->
                        val folder = row.folder
                        val siblings = children[folder.parentFolderId].orEmpty()
                        val hasChildren = !children[folder.id].isNullOrEmpty()
                        val open = folder.id in expanded
                        var menu by remember { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .padding(start = (row.depth.coerceAtMost(6) * 16).dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hasChildren) {
                                IconButton(onClick = {
                                    expanded = if (open) expanded - folder.id else expanded + folder.id
                                }) {
                                    Icon(
                                        if (open) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        if (open) "Collapse ${folder.name}" else "Expand ${folder.name}"
                                    )
                                }
                            } else Spacer(Modifier.width(48.dp))
                            Box(Modifier.weight(1f)) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { menu = true },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LibraryFolderIcon(parseHexColor(folder.colorHex), Modifier.size(32.dp))
                                    Text(folder.name, Modifier.padding(horizontal = 12.dp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    @Composable
                                    fun option(name: String, action: () -> Unit) {
                                        DropdownMenuItem(text = { Text(name) }, onClick = { menu = false; action() })
                                    }
                                    option("Create subfolder") {
                                        expanded = expanded + folder.id
                                        onCreate(folder.id)
                                    }
                                    option("Rename / Color") { onRename(folder) }
                                    option("Move") { onMove(folder) }
                                    val index = siblings.indexOf(folder)
                                    fun move(to: Int) = onReorder(folder.parentFolderId, folder.id, siblings[to].id)
                                    if (index > 0) option("Move up") { move(index - 1) }
                                    if (index in 0 until siblings.lastIndex) option("Move down") { move(index + 1) }
                                    option("Delete") { onDelete(folder) }
                                }
                            }
                            if (siblings.size > 1) {
                                Icon(Icons.Default.DragHandle, "Drag to reorder ${folder.name}",
                                    Modifier.size(56.dp).padding(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

private class FolderDrag(val from: Int, val siblings: List<Int>, initialY: Float) {
    var y by mutableFloatStateOf(initialY)
    var target by mutableIntStateOf(from)

    fun hover(index: Int) {
        // Hovering a descendant targets its entire branch. Never reparent via a drag.
        val hit = siblings.binarySearch(index)
        target = siblings[if (hit >= 0) hit else (-hit - 2).coerceAtLeast(0)]
    }
}

@Composable
private fun ReorderableFolderList(
    rows: List<FolderRow>,
    children: Map<String?, List<FolderEntity>>,
    onReorder: (String?, String, String) -> Unit,
    content: @Composable (FolderRow) -> Unit
) {
    val state = rememberLazyListState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var drag by remember(rows) { mutableStateOf<FolderDrag?>(null) }
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    val reorder by rememberUpdatedState(onReorder)

    fun FolderDrag.updateTarget() {
        val visible = state.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return
        val row = visible.firstOrNull { y < it.offset + it.size } ?: visible.last()
        hover(row.index)
    }

    LaunchedEffect(drag) {
        val active = drag ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val end = state.layoutInfo.viewportEndOffset
            val delta = when {
                active.y < edge -> active.y - edge
                active.y > end - edge -> active.y - (end - edge)
                else -> 0f
            }
            if (delta != 0f && state.scrollBy(delta.coerceIn(-edge, edge) * 0.16f) != 0f) {
                active.updateTarget()
            }
        }
    }

    // Listen on the viewport so scrolling the source row off screen cannot cancel a drag.
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(rows, rtl) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val distance = if (rtl) down.position.x else size.width - down.position.x
            if (distance > 56.dp.toPx()) return@awaitEachGesture
            val item = state.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.y >= it.offset && down.position.y < it.offset + it.size
            } ?: return@awaitEachGesture
            val folder = rows.getOrNull(item.index)?.folder ?: return@awaitEachGesture
            if (children[folder.parentFolderId].orEmpty().size < 2) return@awaitEachGesture
            val siblings = rows.indices.filter { rows[it].folder.parentFolderId == folder.parentFolderId }
            val active = FolderDrag(item.index, siblings, down.position.y)
            down.consume()
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull { it.id == down.id } ?: break
                    if (change.changedToUp()) {
                        if (active.from != active.target) {
                            reorder(folder.parentFolderId, folder.id, rows[active.target].folder.id)
                        }
                        break
                    }
                    if (!change.pressed || change.isConsumed || event.changes.size > 1) break
                    change.consume()
                    if (drag == null && kotlin.math.abs(change.position.y - down.position.y) < viewConfiguration.touchSlop) continue
                    active.y = change.position.y
                    active.updateTarget()
                    drag = active
                }
            } finally {
                drag = null
            }
        }
    }) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { _, row -> row.folder.id }) { index, row ->
                val active = drag
                val highlighted = active?.target == index
                Box(Modifier.background(if (highlighted) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)) {
                    content(row)
                    if (active != null && highlighted && active.from != index) {
                        HorizontalDivider(
                            Modifier.align(if (active.from < index) Alignment.BottomCenter else Alignment.TopCenter),
                            thickness = 2.dp, color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
        drag?.let { active ->
            Surface(
                modifier = Modifier.offset { IntOffset(0, active.y.roundToInt() - 24.dp.roundToPx()) }
                    .padding(start = 12.dp, end = 60.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                shadowElevation = 4.dp
            ) {
                Text(rows[active.from].folder.name, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

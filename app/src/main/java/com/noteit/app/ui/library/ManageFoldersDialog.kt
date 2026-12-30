package com.noteit.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import kotlin.math.abs
import kotlin.math.roundToInt

private const val ROOT_DROP_ZONE_KEY = "__root_drop_zone__"

@Composable
internal fun ManageFoldersDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onCreate: (String?) -> Unit,
    onRename: (FolderEntity) -> Unit,
    onMove: (FolderEntity) -> Unit,
    onDelete: (FolderEntity) -> Unit,
    onReorder: (String?, String, String) -> Unit,
    onMoveAndReorder: (folderId: String, targetParentId: String?, insertIndex: Int?) -> Unit
) {
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var draggingFolderId by remember { mutableStateOf<String?>(null) }
    val children = remember(folders) {
        com.noteit.app.model.FolderTreeSanitizer.buildSafeChildrenMap(folders, { it.id }, { it.parentFolderId })
    }
    val effectiveExpanded = remember(expanded, draggingFolderId) {
        draggingFolderId?.let { expanded - it } ?: expanded
    }
    val rows = remember(children, effectiveExpanded) { folderRows(children, effectiveExpanded) }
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
                    ReorderableFolderList(
                        rows = rows,
                        allFolders = folders,
                        onDraggingChanged = { draggingFolderId = it },
                        onDrop = { folderId, targetParentId, insertIndex, expandTarget ->
                            if (expandTarget != null) {
                                expanded = expanded + expandTarget
                            }
                            onMoveAndReorder(folderId, targetParentId, insertIndex)
                        }
                    ) { row ->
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
                            if (folders.size > 1) {
                                Icon(Icons.Default.DragHandle, "Drag to move or reorder ${folder.name}",
                                    Modifier.size(56.dp).padding(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

private class FolderDrag(val folder: FolderEntity, initialY: Float) {
    var y by mutableFloatStateOf(initialY)
    var outdentLevels by mutableIntStateOf(0)
    var target by mutableStateOf<FolderDropTarget?>(null)
}

@Composable
private fun ReorderableFolderList(
    rows: List<FolderRow>,
    allFolders: List<FolderEntity>,
    onDraggingChanged: (String?) -> Unit,
    onDrop: (folderId: String, targetParentId: String?, insertIndex: Int?, expandTarget: String?) -> Unit,
    content: @Composable (FolderRow) -> Unit
) {
    val state = rememberLazyListState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var drag by remember { mutableStateOf<FolderDrag?>(null) }
    val density = LocalDensity.current
    val edge = with(density) { 48.dp.toPx() }
    val outdentStepPx = with(density) { 40.dp.toPx() }
    val handleHitWidthPx = with(density) { 56.dp.toPx() }
    val currentRows by rememberUpdatedState(rows)
    val currentFolders by rememberUpdatedState(allFolders)
    val currentOnDraggingChanged by rememberUpdatedState(onDraggingChanged)
    val currentOnDrop by rememberUpdatedState(onDrop)
    val foldersById = remember(allFolders) { allFolders.associateBy { it.id } }

    fun FolderDrag.updateTarget() {
        val visible = state.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return
        val folderItems = visible.filter { it.key != ROOT_DROP_ZONE_KEY }
        if (folderItems.isEmpty()) return
        val rootZoneItem = visible.firstOrNull { it.key == ROOT_DROP_ZONE_KEY }
        val first = folderItems.first()
        val last = folderItems.last()
        val hoveredIndex: Int
        val fraction: Float
        when {
            first.index == 0 && y < first.offset -> {
                hoveredIndex = -1
                fraction = 0f
            }
            (rootZoneItem != null && y >= rootZoneItem.offset) || y >= last.offset + last.size -> {
                hoveredIndex = currentRows.size
                fraction = 1f
            }
            else -> {
                val item = folderItems.firstOrNull { y < it.offset + it.size } ?: last
                hoveredIndex = item.index
                fraction = ((y - item.offset) / item.size.toFloat()).coerceIn(0f, 1f)
            }
        }
        target = resolveFolderDropTarget(
            rows = currentRows,
            allFolders = currentFolders,
            draggedId = folder.id,
            hoveredRowIndex = hoveredIndex,
            fractionInRow = fraction,
            outdentLevels = outdentLevels
        )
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

    // Listen on the viewport and DO NOT key on `rows` so collapsing the dragged subtree never cancels the gesture.
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(rtl) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val distance = if (rtl) down.position.x else size.width - down.position.x
            if (distance > handleHitWidthPx) return@awaitEachGesture
            if (currentFolders.size < 2) return@awaitEachGesture
            val item = state.layoutInfo.visibleItemsInfo.firstOrNull {
                it.key != ROOT_DROP_ZONE_KEY &&
                    down.position.y >= it.offset && down.position.y < it.offset + it.size
            } ?: return@awaitEachGesture
            val folder = currentRows.getOrNull(item.index)?.folder ?: return@awaitEachGesture
            val active = FolderDrag(folder, down.position.y)
            down.consume()
            var started = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull { it.id == down.id } ?: break
                    if (change.changedToUp()) {
                        if (started) {
                            when (val resolved = active.target) {
                                is FolderDropTarget.Between ->
                                    currentOnDrop(active.folder.id, resolved.parentId, resolved.insertIndex, null)
                                is FolderDropTarget.IntoFolder ->
                                    currentOnDrop(active.folder.id, resolved.parentFolderId, null, resolved.parentFolderId)
                                FolderDropTarget.RootEnd ->
                                    currentOnDrop(active.folder.id, null, null, null)
                                null -> Unit
                            }
                        }
                        break
                    }
                    if (!change.pressed || change.isConsumed || event.changes.size > 1) break
                    change.consume()
                    val movedY = abs(change.position.y - down.position.y)
                    val movedX = abs(change.position.x - down.position.x)
                    if (!started && movedY < viewConfiguration.touchSlop && movedX < viewConfiguration.touchSlop) {
                        continue
                    }
                    if (!started) {
                        started = true
                        drag = active
                        currentOnDraggingChanged(active.folder.id)
                    }
                    val pullTowardStart = if (rtl) (change.position.x - down.position.x) else (down.position.x - change.position.x)
                    active.outdentLevels = (pullTowardStart / outdentStepPx).toInt().coerceAtLeast(0)
                    active.y = change.position.y
                    active.updateTarget()
                }
            } finally {
                if (started) {
                    drag = null
                    currentOnDraggingChanged(null)
                }
            }
        }
    }) {
        val active = drag
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { _, row -> row.folder.id }) { index, row ->
                val isSource = active?.folder?.id == row.folder.id
                val target = active?.target
                val isIntoTarget = target is FolderDropTarget.IntoFolder && target.rowIndex == index
                val rowModifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isIntoTarget) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f))
                                .border(1.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
                        } else {
                            Modifier
                        }
                    )
                Box(rowModifier) {
                    Box(Modifier.alpha(if (isSource) 0.35f else 1f)) {
                        content(row)
                    }
                    if (target is FolderDropTarget.Between && target.anchorRowIndex == index) {
                        val indentDp = (target.depth.coerceAtMost(6) * 16 + 12).dp
                        Row(
                            modifier = Modifier
                                .align(if (target.placeAfterAnchor) Alignment.BottomStart else Alignment.TopStart)
                                .fillMaxWidth()
                                .padding(start = indentDp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                            )
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(2.dp)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                    }
                }
            }
            if (active != null && active.folder.parentFolderId != null) {
                item(key = ROOT_DROP_ZONE_KEY) {
                    val isTarget = active.target == FolderDropTarget.RootEnd
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                            .heightIn(min = 56.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(
                                if (isTarget) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                            .border(
                                width = if (isTarget) 2.dp else 1.dp,
                                color = if (isTarget) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                shape = MaterialTheme.shapes.medium
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Drop here to move to top level",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isTarget) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isTarget) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        active?.let { current ->
            val hint = when (val resolved = current.target) {
                is FolderDropTarget.IntoFolder ->
                    foldersById[resolved.parentFolderId]?.let { "Move into ${it.name}" }
                FolderDropTarget.RootEnd ->
                    if (current.folder.parentFolderId != null) "Move to top level" else null
                is FolderDropTarget.Between ->
                    if (resolved.parentId != current.folder.parentFolderId) {
                        if (resolved.parentId == null) "Move to top level"
                        else foldersById[resolved.parentId]?.let { "Move into ${it.name}" }
                    } else null
                null -> null
            }
            Surface(
                modifier = Modifier
                    .offset { IntOffset(0, current.y.roundToInt() - 24.dp.roundToPx()) }
                    .padding(start = 12.dp, end = 60.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                shadowElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LibraryFolderIcon(parseHexColor(current.folder.colorHex), Modifier.size(24.dp))
                    Column {
                        Text(
                            current.folder.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (hint != null) {
                            Text(
                                hint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.noteit.app.ui.editor

import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Minimize
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.ink.CanvasToolConfig
import com.noteit.app.ink.CapturedRegion
import com.noteit.app.ink.HandwritingCanvas
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.SyncedBlockMerger
import com.noteit.app.ink.UndoRedoManager
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.ToolType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Flexcil-style live-reactive secondary study note pane supporting:
 * - Instant real-time sync with Room (edits to the same file or shared Live Synced Blocks reflect live!)
 * - Clickable Flexcil jump-back reference links
 * - Floating draggable & resizable popup window OR docked side-by-side split view
 */
@Composable
fun SecondaryNotePane(
    container: AppContainer,
    notebookId: String,
    isSplitMode: Boolean,
    isMinimized: Boolean,
    direction: PageScrollDirection,
    targetPageIndex: Int? = null,
    jumpToken: Int = 0,
    onCurrentPageChanged: (Int) -> Unit = {},
    onReferenceLinkClicked: (String, Int) -> Unit = { _, _ -> },
    onMirrorBlockToPrimary: (CanvasBlock) -> Unit = {},
    onToggleMode: () -> Unit,
    onToggleMinimize: () -> Unit,
    onClose: () -> Unit,
    workspaceWidthPx: Float = 0f,
    workspaceHeightPx: Float = 0f,
    isDropTargetHighlighted: Boolean = false,
    clearCaptureToken: Int = 0,
    onBoundsInWindowChanged: (Rect) -> Unit = {},
    onCopyCapturedRegion: (CapturedRegion) -> Unit = {},
    onSendCapturedToPrimary: (CapturedRegion) -> Unit = {},
    onCaptureDragStart: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragMove: (Float, Float) -> Unit = { _, _ -> },
    onCaptureDragEnd: (CapturedRegion, Float, Float) -> Unit = { _, _, _ -> },
    onCaptureDragCancel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val repo = container.noteRepository
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val clipboardItem by container.clipboard.collectAsState()
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())

    var notebook by remember(notebookId) { mutableStateOf<NotebookEntity?>(null) }
    var pages by remember(notebookId) { mutableStateOf<List<PageEntity>>(emptyList()) }
    var pageIndex by remember(notebookId) { mutableIntStateOf(0) }
    var currentContent by remember(notebookId) { mutableStateOf(PageContent()) }
    var contentVersion by remember(notebookId) { mutableLongStateOf(1L) }
    var syncedBlocks by remember(notebookId) { mutableStateOf(emptyMap<String, SyncedBlockPayload>()) }
    var selectedBlockId by remember(notebookId) { mutableStateOf<String?>(null) }
    var editingBlock by remember(notebookId) { mutableStateOf<CanvasBlock?>(null) }
    var lastLocalJson by remember(notebookId) { mutableStateOf("") }
    var hasUnsavedEdits by remember(notebookId) { mutableStateOf(false) }
    var saveJob by remember(notebookId) { mutableStateOf<Job?>(null) }
    var pendingSavePageId by remember(notebookId) { mutableStateOf<String?>(null) }
    var pendingSaveContent by remember(notebookId) { mutableStateOf<PageContent?>(null) }
    val undoManager = remember(notebookId) { UndoRedoManager(40) }
    var canUndo by remember(notebookId) { mutableStateOf(false) }
    val secondaryContentCache = remember(notebookId) { LruCache<String, PageContent>(8) }
    val secondaryLastJson = remember(notebookId) { LruCache<String, String>(16) }
    val secondaryInFlight = remember(notebookId) { Collections.synchronizedSet(mutableSetOf<String>()) }
    var secondaryCacheVersion by remember(notebookId) { mutableLongStateOf(0L) }
    var secondaryCapturedRegion by remember(notebookId) { mutableStateOf<CapturedRegion?>(null) }
    var localClearCaptureToken by remember(notebookId) { mutableIntStateOf(0) }
    val effectiveClearCaptureToken = clearCaptureToken + localClearCaptureToken

    LaunchedEffect(clearCaptureToken) {
        secondaryCapturedRegion = null
    }

    var toolConfig by remember {
        mutableStateOf(
            CanvasToolConfig(
                toolType = ToolType.FOUNTAIN,
                colorArgb = 0xFF1E293B,
                strokeWidth = 4.2f
            )
        )
    }

    val effectiveToolConfig = remember(
        toolConfig,
        direction,
        prefs.palmRejectionMode,
        prefs.motionPredictionEnabled,
        prefs.autoShapeSnapEnabled,
        prefs.twoFingerUndoEnabled,
        prefs.threeFingerRedoEnabled
    ) {
        toolConfig.copy(
            pageScrollDirection = direction,
            palmRejectionMode = prefs.palmRejectionMode,
            motionPredictionEnabled = prefs.motionPredictionEnabled,
            autoShapeSnapEnabled = prefs.autoShapeSnapEnabled,
            twoFingerUndoEnabled = prefs.twoFingerUndoEnabled,
            threeFingerRedoEnabled = prefs.threeFingerRedoEnabled
        )
    }

    // Popup drag/resize state
    var offsetX by remember { mutableFloatStateOf(40f) }
    var offsetY by remember { mutableFloatStateOf(140f) }
    var popupWidthPx by remember { mutableFloatStateOf(with(density) { 350.dp.toPx() }) }
    var popupHeightPx by remember { mutableFloatStateOf(with(density) { 470.dp.toPx() }) }

    fun flushPendingSaveDetached() {
        saveJob?.cancel()
        saveJob = null
        val pid = pendingSavePageId
        val content = pendingSaveContent
        if (hasUnsavedEdits && pid != null && content != null) {
            hasUnsavedEdits = false
            pendingSavePageId = null
            pendingSaveContent = null
            repo.savePageContentDetached(notebookId, pid, content)
        }
    }

    fun saveAndPropagate(updated: PageContent) {
        val page = pages.getOrNull(pageIndex) ?: return
        hasUnsavedEdits = true
        pendingSavePageId = page.id
        pendingSaveContent = updated
        secondaryContentCache.put(page.id, updated)
        container.driveSyncManager.markEditedInEditor()
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(400L)
            val encoded = withContext(Dispatchers.Default) {
                PageContentSerializer.encode(updated)
            }
            val stored = repo.savePageContentEncoded(notebookId, page.id, encoded, updated.strokes.size)
            lastLocalJson = stored
            secondaryLastJson.put(page.id, stored)
            if (pendingSavePageId == page.id && pendingSaveContent === updated) {
                hasUnsavedEdits = false
                pendingSavePageId = null
                pendingSaveContent = null
            }
        }
    }

    fun propagateSyncedBlock(block: CanvasBlock) {
        val groupId = block.syncGroupId ?: return
        scope.launch {
            repo.upsertSyncedBlock(groupId, SyncedBlockMerger.extractPayload(block))
        }
    }

    // Observe notebook metadata reactively
    LaunchedEffect(notebookId) {
        repo.observeNotebook(notebookId).collect { nb ->
            notebook = nb
        }
    }

    // Live reactive observation of BOTH pages (same-file mirroring) AND synced_blocks (cross-file Notion blocks!)
    LaunchedEffect(notebookId) {
        combine(repo.observePages(notebookId), repo.observeSyncedBlocks()) { loadedPages, syncedMap ->
            loadedPages to syncedMap
        }.collect { (loadedPages, syncedMap) ->
            syncedBlocks = syncedMap
            pages = loadedPages
            if (loadedPages.isEmpty()) return@collect
            val safeIdx = pageIndex.coerceIn(0, loadedPages.lastIndex)
            if (safeIdx != pageIndex) {
                pageIndex = safeIdx
                onCurrentPageChanged(safeIdx)
            }
            val page = loadedPages[safeIdx]
            val jsonChangedRemotely = page.contentJson != lastLocalJson && saveJob?.isActive != true && !hasUnsavedEdits
            val base = if (jsonChangedRemotely) {
                val decoded = withContext(Dispatchers.Default) {
                    PageContentSerializer.decode(page.contentJson)
                }
                lastLocalJson = page.contentJson
                secondaryContentCache.put(page.id, decoded)
                secondaryLastJson.put(page.id, page.contentJson)
                decoded
            } else {
                currentContent
            }
            val merged = SyncedBlockMerger.mergeIntoPage(base, syncedMap)
            if (merged != currentContent) {
                currentContent = merged
                contentVersion++
            }
        }
    }

    // Handle Flexcil jump-back reference links targeting this pane
    LaunchedEffect(jumpToken) {
        if (targetPageIndex != null && pages.isNotEmpty()) {
            flushPendingSaveDetached()
            val safe = targetPageIndex.coerceIn(0, pages.lastIndex)
            pageIndex = safe
            onCurrentPageChanged(safe)
            val p = pages[safe]
            val decoded = secondaryContentCache.get(p.id)?.takeIf { secondaryLastJson.get(p.id) == p.contentJson }
                ?: withContext(Dispatchers.Default) { PageContentSerializer.decode(p.contentJson) }.also {
                    secondaryContentCache.put(p.id, it)
                    secondaryLastJson.put(p.id, p.contentJson)
                }
            currentContent = SyncedBlockMerger.mergeIntoPage(decoded, syncedBlocks)
            lastLocalJson = p.contentJson
            contentVersion++
            undoManager.clear()
            canUndo = false
        }
    }

    DisposableEffect(notebookId) {
        onDispose {
            flushPendingSaveDetached()
        }
    }

    fun switchPage(newIdx: Int, content: PageContent? = null) {
        if (pages.isEmpty()) return
        val safe = newIdx.coerceIn(0, pages.lastIndex)
        flushPendingSaveDetached()
        pageIndex = safe
        onCurrentPageChanged(safe)
        val page = pages[safe]
        val cached = content ?: secondaryContentCache.get(page.id)?.takeIf { secondaryLastJson.get(page.id) == page.contentJson }
        if (cached != null) {
            currentContent = SyncedBlockMerger.mergeIntoPage(cached, syncedBlocks)
            lastLocalJson = page.contentJson
            contentVersion++
        } else {
            currentContent = PageContent()
            lastLocalJson = page.contentJson
            contentVersion++
            scope.launch {
                val decoded = withContext(Dispatchers.Default) {
                    PageContentSerializer.decode(page.contentJson)
                }
                secondaryContentCache.put(page.id, decoded)
                secondaryLastJson.put(page.id, page.contentJson)
                if (pageIndex == safe) {
                    currentContent = SyncedBlockMerger.mergeIntoPage(decoded, syncedBlocks)
                    contentVersion++
                }
            }
        }
        selectedBlockId = null
        undoManager.clear()
        canUndo = false
    }

    var showAddPage by remember(notebookId) { mutableStateOf(false) }
    if (showAddPage) {
        AddPageDialog(notebook, pageIndex, onDismiss = { showAddPage = false }) { template, color ->
            showAddPage = false
            scope.launch {
                val added = repo.addPage(notebookId, pageIndex, template, color)
                val updated = snapshotFlow { pages }.first { list -> list.any { it.id == added.id } }
                switchPage(updated.indexOfFirst { it.id == added.id })
            }
        }
    }

    if (isMinimized && !isSplitMode) {
        Surface(
            modifier = modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        offsetX += drag.x
                        offsetY += drag.y
                    }
                }
                .clickable { onToggleMinimize() },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            shadowElevation = 8.dp
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Default.Create, contentDescription = "Restore popup note", tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    notebook?.title?.take(14) ?: "Study Note",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1
                )
            }
        }
        return
    }

    val minWidthPx = with(density) { 260.dp.toPx() }
    val maxWidthPx = if (workspaceWidthPx > 0f) (workspaceWidthPx * 0.92f).coerceAtLeast(minWidthPx) else with(density) { 960.dp.toPx() }
    val minHeightPx = with(density) { 280.dp.toPx() }
    val maxHeightPx = if (workspaceHeightPx > 0f) (workspaceHeightPx * 0.92f).coerceAtLeast(minHeightPx) else with(density) { 900.dp.toPx() }

    val clampedWidthPx = popupWidthPx.coerceIn(minWidthPx, maxWidthPx)
    val clampedHeightPx = popupHeightPx.coerceIn(minHeightPx, maxHeightPx)
    val maxOffsetX = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedWidthPx).coerceAtLeast(0f) else Float.MAX_VALUE
    val maxOffsetY = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedHeightPx).coerceAtLeast(0f) else Float.MAX_VALUE
    val clampedOffsetX = if (workspaceWidthPx > 0f) offsetX.coerceIn(0f, maxOffsetX) else offsetX
    val clampedOffsetY = if (workspaceHeightPx > 0f) offsetY.coerceIn(0f, maxOffsetY) else offsetY

    val widthDp = with(density) { clampedWidthPx.toDp() }
    val heightDp = with(density) { clampedHeightPx.toDp() }

    val containerMod = if (isSplitMode) {
        modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> onBoundsInWindowChanged(coords.boundsInWindow()) }
            .border(
                width = if (isDropTargetHighlighted) 3.dp else 1.dp,
                color = if (isDropTargetHighlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            )
    } else {
        modifier
            .offset { IntOffset(clampedOffsetX.roundToInt(), clampedOffsetY.roundToInt()) }
            .width(widthDp)
            .height(heightDp)
            .onGloballyPositioned { coords -> onBoundsInWindowChanged(coords.boundsInWindow()) }
    }

    val outlineBorder = when {
        isSplitMode -> null
        isDropTargetHighlighted -> androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        else -> androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    }

    Surface(
        modifier = containerMod,
        shape = if (isSplitMode) RoundedCornerShape(0.dp) else MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = if (isSplitMode) 0.dp else 14.dp,
        border = outlineBorder
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header bar (draggable in popup mode)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(
                            if (!isSplitMode) {
                                Modifier.pointerInput(workspaceWidthPx, workspaceHeightPx) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        val curMaxX = if (workspaceWidthPx > 0f) (workspaceWidthPx - popupWidthPx.coerceIn(minWidthPx, maxWidthPx)).coerceAtLeast(0f) else Float.MAX_VALUE
                                        val curMaxY = if (workspaceHeightPx > 0f) (workspaceHeightPx - popupHeightPx.coerceIn(minHeightPx, maxHeightPx)).coerceAtLeast(0f) else Float.MAX_VALUE
                                        offsetX = if (workspaceWidthPx > 0f) (offsetX + drag.x).coerceIn(0f, curMaxX) else offsetX + drag.x
                                        offsetY = if (workspaceHeightPx > 0f) (offsetY + drag.y).coerceIn(0f, curMaxY) else offsetY + drag.y
                                    }
                                }
                            } else Modifier
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                Text(
                    notebook?.title ?: "Study Note",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onToggleMode, modifier = Modifier.size(30.dp)) {
                    Icon(
                        if (isSplitMode) Icons.Default.OpenInFull else Icons.Default.VerticalSplit,
                        contentDescription = if (isSplitMode) "Float as Popup" else "Dock Split Screen",
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!isSplitMode) {
                    IconButton(onClick = onToggleMinimize, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Minimize, contentDescription = "Minimize", modifier = Modifier.size(16.dp))
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                }
            }

            // Mini toolbar (includes live Synced Block tool & Mirror to Primary)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                val miniTools = listOf(
                    ToolType.FOUNTAIN to Icons.Default.Create,
                    ToolType.HIGHLIGHTER to Icons.Default.AutoFixHigh,
                    ToolType.ERASER to Icons.Default.CleaningServices,
                    ToolType.CAPTURE to Icons.Default.Crop,
                    ToolType.BLOCK to Icons.Default.DashboardCustomize
                )
                miniTools.forEach { (t, icon) ->
                    val selected = toolConfig.toolType == t
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable {
                                toolConfig = when (t) {
                                    ToolType.HIGHLIGHTER -> toolConfig.copy(toolType = t, colorArgb = 0xFFFDE047, strokeWidth = 24f, opacity = 0.42f)
                                    ToolType.FOUNTAIN -> toolConfig.copy(toolType = t, colorArgb = 0xFF1E293B, strokeWidth = 4.2f, opacity = 1f)
                                    else -> toolConfig.copy(toolType = t)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            icon,
                            contentDescription = t.displayName,
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // Mirror selected block back to primary pane as a live synced block
                val selBlk = selectedBlockId?.let { id -> currentContent.blocks.firstOrNull { it.id == id } }
                if (selBlk != null) {
                    IconButton(
                        onClick = { onMirrorBlockToPrimary(selBlk) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.SyncAlt,
                            contentDescription = "Mirror block to primary pane",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (clipboardItem != null) {
                    IconButton(
                        onClick = {
                            val page = pages.getOrNull(pageIndex) ?: return@IconButton
                            when (val clip = clipboardItem) {
                                is AppClipboardItem.CapturedImage -> {
                                    scope.launch {
                                        val clonedName = repo.cloneImageFile(clip.fileName) ?: return@launch
                                        val bounds = LassoGeometry.fitCapturedImageBounds(
                                            srcWidthPt = clip.widthPt,
                                            srcHeightPt = clip.heightPt,
                                            pageWidthPt = page.widthPt,
                                            pageHeightPt = page.heightPt
                                        )
                                        val img = CanvasImage(
                                            id = UUID.randomUUID().toString(),
                                            fileName = clonedName,
                                            x = bounds.left,
                                            y = bounds.top,
                                            width = bounds.width,
                                            height = bounds.height
                                        )
                                        val prev = currentContent
                                        val updated = prev.copy(images = prev.images + img)
                                        undoManager.record(prev)
                                        canUndo = undoManager.canUndo
                                        currentContent = updated
                                        contentVersion++
                                        saveAndPropagate(updated)
                                    }
                                }
                                is AppClipboardItem.Selection -> {
                                    val prev = currentContent
                                    val (updated, _) = LassoGeometry.pasteClipboard(prev, clip.content)
                                    undoManager.record(prev)
                                    canUndo = undoManager.canUndo
                                    currentContent = updated
                                    contentVersion++
                                    saveAndPropagate(updated)
                                }
                                null -> Unit
                            }
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentPaste,
                            contentDescription = "Paste copied item",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                IconButton(
                    enabled = canUndo,
                    onClick = {
                        undoManager.undo(currentContent)?.let { prev ->
                            currentContent = prev
                            contentVersion++
                            canUndo = undoManager.canUndo
                            saveAndPropagate(prev)
                        }
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", modifier = Modifier.size(16.dp))
                }

                Spacer(Modifier.weight(1f))

                IconButton(
                    enabled = pageIndex > 0,
                    onClick = { switchPage(pageIndex - 1) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Prev", modifier = Modifier.size(15.dp))
                }
                Text(
                    "${if (pages.isEmpty()) 0 else pageIndex + 1}/${pages.size}",
                    style = MaterialTheme.typography.labelSmall
                )
                IconButton(
                    enabled = pageIndex < pages.lastIndex,
                    onClick = { switchPage(pageIndex + 1) },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next", modifier = Modifier.size(15.dp))
                }
                IconButton(
                    onClick = { showAddPage = true },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add page", modifier = Modifier.size(15.dp))
                }
            }

            // Secondary live handwriting canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                val pageContentLookup = remember(notebookId, syncedBlocks) {
                    { page: PageEntity ->
                        val cached = secondaryContentCache.get(page.id)
                        if (cached != null && secondaryLastJson.get(page.id) == page.contentJson) {
                            SyncedBlockMerger.mergeIntoPage(cached, syncedBlocks)
                        } else if (page.contentJson.isEmpty() || page.contentJson == "{}") {
                            val empty = PageContent()
                            secondaryContentCache.put(page.id, empty)
                            secondaryLastJson.put(page.id, page.contentJson)
                            empty
                        } else {
                            if (secondaryInFlight.add(page.id)) {
                                scope.launch(Dispatchers.Default) {
                                    try {
                                        val decoded = PageContentSerializer.decode(page.contentJson)
                                        secondaryContentCache.put(page.id, decoded)
                                        secondaryLastJson.put(page.id, page.contentJson)
                                        withContext(Dispatchers.Main) {
                                            secondaryCacheVersion++
                                        }
                                    } finally {
                                        secondaryInFlight.remove(page.id)
                                    }
                                }
                            }
                            cached?.let { SyncedBlockMerger.mergeIntoPage(it, syncedBlocks) } ?: PageContent()
                        }
                    }
                }
                HandwritingCanvas(
                    modifier = Modifier.fillMaxSize(),
                    currentPageIndex = pageIndex,
                    pageAt = rememberPageLookup(
                        container,
                        notebook?.pdfFileName,
                        pages,
                        pageIndex,
                        900,
                        secondaryCacheVersion,
                        pageContentLookup
                    ),
                    onFocusPage = { index, content -> switchPage(index, content) },
                    imageDir = repo.imageDir,
                    content = currentContent,
                    contentVersion = contentVersion,
                    toolConfig = effectiveToolConfig,
                    selection = SelectionSet(),
                    selectedBlockId = selectedBlockId,
                    enableFrontBuffer = false,
                    onContentMutated = { prev, updated ->
                        undoManager.record(prev)
                        canUndo = undoManager.canUndo
                        currentContent = updated
                        contentVersion++
                        saveAndPropagate(updated)
                    },
                    onSelectionChanged = {},
                    onRequestTextInput = { _, _, _ -> },
                    onZoomChanged = {},
                    onTwoFingerUndo = {
                        undoManager.undo(currentContent)?.let { prev ->
                            currentContent = prev
                            contentVersion++
                            canUndo = undoManager.canUndo
                            saveAndPropagate(prev)
                        }
                    },
                    onThreeFingerRedo = {
                        undoManager.redo(currentContent)?.let { next ->
                            currentContent = next
                            contentVersion++
                            canUndo = undoManager.canUndo
                            saveAndPropagate(next)
                        }
                    },
                    onBlockSelected = { selectedBlockId = it },
                    onRequestEditBlock = { editingBlock = it },
                    onToggleBlockTab = { blkId, tabIdx ->
                        val prev = currentContent
                        var changed: CanvasBlock? = null
                        val updated = prev.copy(
                            blocks = prev.blocks.map { b ->
                                if (b.id == blkId && b.tabs.isNotEmpty()) {
                                    b.copy(activeTabIndex = tabIdx.coerceIn(0, b.tabs.lastIndex)).also { changed = it }
                                } else b
                            }
                        )
                        undoManager.record(prev)
                        currentContent = updated
                        contentVersion++
                        saveAndPropagate(updated)
                        changed?.let { propagateSyncedBlock(it) }
                    },
                    onToggleBlockExpand = { blkId ->
                        val prev = currentContent
                        var changed: CanvasBlock? = null
                        val updated = prev.copy(
                            blocks = prev.blocks.map { b ->
                                if (b.id == blkId) b.copy(isExpanded = !b.isExpanded).also { changed = it } else b
                            }
                        )
                        undoManager.record(prev)
                        currentContent = updated
                        contentVersion++
                        saveAndPropagate(updated)
                        changed?.let { propagateSyncedBlock(it) }
                    },
                    onReferenceLinkClicked = onReferenceLinkClicked,
                    onPullAddPage = { template, color ->
                        scope.launch {
                            val added = repo.addPage(notebookId, pageIndex, template, color)
                            val updated = snapshotFlow { pages }.first { list -> list.any { it.id == added.id } }
                            switchPage(updated.indexOfFirst { it.id == added.id })
                        }
                    },
                    clearCaptureToken = effectiveClearCaptureToken,
                    onCapturedRegionChanged = { secondaryCapturedRegion = it },
                    onCaptureDragStart = onCaptureDragStart,
                    onCaptureDragMove = onCaptureDragMove,
                    onCaptureDragEnd = onCaptureDragEnd,
                    onCaptureDragCancel = onCaptureDragCancel
                )

                // Compact action pill when a region is captured inside the secondary pane
                secondaryCapturedRegion?.let { cap ->
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    onCopyCapturedRegion(cap)
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy image", modifier = Modifier.size(16.dp))
                            }
                            TextButton(
                                onClick = {
                                    onSendCapturedToPrimary(cap)
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                }
                            ) {
                                Text("To Main", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    val targetPage = pages.getOrNull(pageIndex) ?: return@TextButton
                                    scope.launch {
                                        val fileName = repo.saveBitmapAsImage(cap.bitmap) ?: return@launch
                                        val bounds = LassoGeometry.fitCapturedImageBounds(
                                            srcWidthPt = cap.widthPt,
                                            srcHeightPt = cap.heightPt,
                                            pageWidthPt = targetPage.widthPt,
                                            pageHeightPt = targetPage.heightPt
                                        )
                                        val img = CanvasImage(
                                            id = UUID.randomUUID().toString(),
                                            fileName = fileName,
                                            x = bounds.left,
                                            y = bounds.top,
                                            width = bounds.width,
                                            height = bounds.height
                                        )
                                        val prev = currentContent
                                        val updated = prev.copy(images = prev.images + img)
                                        undoManager.record(prev)
                                        canUndo = undoManager.canUndo
                                        currentContent = updated
                                        contentVersion++
                                        saveAndPropagate(updated)
                                    }
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                }
                            ) {
                                Text("Here", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(
                                onClick = {
                                    secondaryCapturedRegion = null
                                    localClearCaptureToken++
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Cancel capture", modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }
        }

            // Floating popup resize handles (edges + bottom corners)
            if (!isSplitMode) {
                val handleColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                // Right edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 44.dp, bottom = 36.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                        .pointerInput(minWidthPx, maxWidthPx, workspaceWidthPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limit = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedOffsetX).coerceAtLeast(minWidthPx) else maxWidthPx
                                popupWidthPx = (popupWidthPx + drag.x).coerceIn(minWidthPx, minOf(maxWidthPx, limit))
                            }
                        }
                )
                // Left edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(top = 44.dp, bottom = 36.dp)
                        .width(12.dp)
                        .fillMaxHeight()
                        .pointerInput(minWidthPx, maxWidthPx, workspaceWidthPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val proposedW = (popupWidthPx - drag.x).coerceIn(minWidthPx, maxWidthPx)
                                val deltaW = popupWidthPx - proposedW
                                val nextX = if (workspaceWidthPx > 0f) (offsetX + deltaW).coerceAtLeast(0f) else offsetX + deltaW
                                val appliedDelta = nextX - offsetX
                                offsetX = nextX
                                popupWidthPx = (popupWidthPx - appliedDelta).coerceIn(minWidthPx, maxWidthPx)
                            }
                        }
                )
                // Bottom edge resize strip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 36.dp)
                        .height(12.dp)
                        .fillMaxWidth()
                        .pointerInput(minHeightPx, maxHeightPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limit = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limit))
                            }
                        }
                )
                // Bottom-left corner grip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .size(36.dp)
                        .pointerInput(minWidthPx, maxWidthPx, minHeightPx, maxHeightPx, workspaceWidthPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val proposedW = (popupWidthPx - drag.x).coerceIn(minWidthPx, maxWidthPx)
                                val deltaW = popupWidthPx - proposedW
                                val nextX = if (workspaceWidthPx > 0f) (offsetX + deltaW).coerceAtLeast(0f) else offsetX + deltaW
                                val appliedDelta = nextX - offsetX
                                offsetX = nextX
                                popupWidthPx = (popupWidthPx - appliedDelta).coerceIn(minWidthPx, maxWidthPx)
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limitH))
                            }
                        },
                    contentAlignment = Alignment.BottomStart
                ) {
                    Canvas(modifier = Modifier.size(18.dp).padding(start = 4.dp, bottom = 4.dp)) {
                        drawLine(handleColor, Offset(0f, size.height * 0.45f), Offset(size.width * 0.55f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                        drawLine(handleColor, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                    }
                }
                // Bottom-right corner grip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(36.dp)
                        .pointerInput(minWidthPx, maxWidthPx, minHeightPx, maxHeightPx, workspaceWidthPx, workspaceHeightPx) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                val limitW = if (workspaceWidthPx > 0f) (workspaceWidthPx - clampedOffsetX).coerceAtLeast(minWidthPx) else maxWidthPx
                                val limitH = if (workspaceHeightPx > 0f) (workspaceHeightPx - clampedOffsetY).coerceAtLeast(minHeightPx) else maxHeightPx
                                popupWidthPx = (popupWidthPx + drag.x).coerceIn(minWidthPx, minOf(maxWidthPx, limitW))
                                popupHeightPx = (popupHeightPx + drag.y).coerceIn(minHeightPx, minOf(maxHeightPx, limitH))
                            }
                        },
                    contentAlignment = Alignment.BottomEnd
                ) {
                    Canvas(modifier = Modifier.size(18.dp).padding(end = 4.dp, bottom = 4.dp)) {
                        drawLine(handleColor, Offset(size.width, size.height * 0.45f), Offset(size.width * 0.45f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                        drawLine(handleColor, Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = 3f, cap = StrokeCap.Round)
                    }
                }
            }
        }
    }

    editingBlock?.let { blk ->
        BlockEditorDialog(
            block = blk,
            onDismiss = { editingBlock = null },
            onSave = { updatedBlk ->
                val prev = currentContent
                val updated = prev.copy(
                    blocks = prev.blocks.map { if (it.id == updatedBlk.id) updatedBlk else it }
                )
                undoManager.record(prev)
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
                propagateSyncedBlock(updatedBlk)
            },
            onDuplicate = { id ->
                val prev = currentContent
                val src = prev.blocks.firstOrNull { it.id == id } ?: return@BlockEditorDialog
                val copy = src.copy(id = java.util.UUID.randomUUID().toString(), x = src.x + 28f, y = src.y + 32f)
                val updated = prev.copy(blocks = prev.blocks + copy)
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
            },
            onDelete = { id ->
                val prev = currentContent
                val updated = prev.copy(blocks = prev.blocks.filterNot { it.id == id })
                if (selectedBlockId == id) selectedBlockId = null
                currentContent = updated
                contentVersion++
                saveAndPropagate(updated)
            }
        )
    }
}

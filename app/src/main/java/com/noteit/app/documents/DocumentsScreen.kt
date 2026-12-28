package com.noteit.app.documents

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.noteit.app.ui.components.dismissKeyboardOnOutsideTouch
import com.noteit.app.ui.components.SyncStatusDot
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.noteit.app.AppContainer
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.EditorTabsState
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import com.noteit.app.ui.editor.EditorTabBar
import com.noteit.app.ui.editor.OpenTabPickerDialog
import com.noteit.app.ui.library.MoveToFolderDialog

private val BlockShape = RoundedCornerShape(14.dp)
private val CardShape = RoundedCornerShape(16.dp)
private val CoverBannerShape = RoundedCornerShape(18.dp)
private val ImageShape = RoundedCornerShape(12.dp)
private val ThumbShape = RoundedCornerShape(8.dp)
private val PillShape = CircleShape

private val colors = linkedMapOf("default" to Color.Transparent, "gray" to Color(0xFF64748B),
    "brown" to Color(0xFF966B4B), "orange" to Color(0xFFD66B19), "yellow" to Color(0xFFC39511),
    "green" to Color(0xFF31845B), "blue" to Color(0xFF397BC4), "purple" to Color(0xFF9062BC),
    "pink" to Color(0xFFC65E95), "red" to Color(0xFFCA5454))
internal fun documentCoverColor(name: String): Color = colors[name] ?: Color(0xFF397BC4)
@Composable private fun background(name: String): Color = if (name == "default") MaterialTheme.colorScheme.surface else (colors[name] ?: Color.Transparent).copy(alpha = .16f)

private data class FormatCommand(
    val targetKey: String,
    val kind: String,
    val color: String? = null,
    val range: TextRange? = null,
    val seq: Int = 0
)

private fun spansVisualTransformation(spans: List<InlineSpan>): VisualTransformation = VisualTransformation { original ->
    if (spans.isEmpty()) return@VisualTransformation TransformedText(original, OffsetMapping.Identity)
    val len = original.text.length
    val annotated = buildAnnotatedString {
        append(original.text)
        spans.forEach { span ->
            val s = span.start.coerceIn(0, len)
            val e = span.end.coerceIn(s, len)
            if (s < e) {
                addStyle(
                    SpanStyle(
                        fontWeight = if (span.bold) FontWeight.Bold else null,
                        fontStyle = if (span.italic) FontStyle.Italic else null,
                        color = span.color?.let { colors[it] } ?: Color.Unspecified,
                        fontFamily = FontFamily.SansSerif,
                        fontSynthesis = FontSynthesis.All
                    ),
                    s,
                    e
                )
            }
        }
    }
    TransformedText(annotated, OffsetMapping.Identity)
}

@Composable
internal fun DocumentShelfItem(
    grid: Boolean,
    document: DocumentSummary,
    folderLabel: String? = null,
    isTrash: Boolean = false,
    onOpen: () -> Unit,
    onMove: () -> Unit,
    onExportMarkdown: (() -> Unit)? = null,
    onSaveAsMarkdown: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onRestore: (() -> Unit)? = null,
    onDeleteForever: (() -> Unit)? = null
) {
    var menuOpen by remember { mutableStateOf(false) }
    val rawColor = documentCoverColor(document.coverColor)
    val accent = if (rawColor == Color.Transparent) MaterialTheme.colorScheme.primary else rawColor
    val displayTitle = document.title.ifBlank { "Untitled document" }
    val subtitle = folderLabel?.takeIf { it.isNotBlank() } ?: "Document"

    val menuBox: @Composable (Boolean) -> Unit = { compact ->
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(if (compact) 28.dp else 44.dp)) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "Document options",
                    modifier = Modifier.size(if (compact) 18.dp else 22.dp)
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (isTrash) {
                    DropdownMenuItem(
                        text = { Text("Restore") },
                        leadingIcon = { Icon(Icons.Default.RestoreFromTrash, null) },
                        onClick = { menuOpen = false; onRestore?.invoke() }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete Forever", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDeleteForever?.invoke() }
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text("Move to folder") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                        onClick = { menuOpen = false; onMove() }
                    )
                    if (onExportMarkdown != null) {
                        DropdownMenuItem(
                            text = { Text("Export Markdown") },
                            leadingIcon = { Icon(Icons.Default.Share, null) },
                            onClick = { menuOpen = false; onExportMarkdown() }
                        )
                    }
                    if (onSaveAsMarkdown != null) {
                        DropdownMenuItem(
                            text = { Text("Save as Markdown") },
                            leadingIcon = { Icon(Icons.Default.Download, null) },
                            onClick = { menuOpen = false; onSaveAsMarkdown() }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() }
                    )
                }
            }
        }
    }

    if (grid) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !isTrash, onClick = onOpen)
        ) {
            // Flat typed-page cover (no notebook spine or heavy shadow) to clearly distinguish from handwritten notebooks.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.76f)
                    .clip(CardShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.28f)
                        .background(accent)
                        .padding(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Article,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(18.dp).align(Alignment.TopStart)
                    )
                    Surface(
                        color = Color.Black.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.align(Alignment.TopEnd)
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.72f)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Box(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            val lineColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
                            Box(Modifier.fillMaxWidth(0.92f).height(4.dp).clip(PillShape).background(lineColor))
                            Box(Modifier.fillMaxWidth(0.78f).height(4.dp).clip(PillShape).background(lineColor))
                            Box(Modifier.fillMaxWidth(0.60f).height(4.dp).clip(PillShape).background(lineColor))
                        }
                        SyncStatusDot(document.isSynced, Modifier.align(Alignment.BottomEnd))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                menuBox(true)
            }
        }
    } else {
        Surface(
            shape = BlockShape,
            color = Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .clip(BlockShape)
                .clickable(enabled = !isTrash, onClick = onOpen)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                // Mini page thumbnail: white sheet with colored top band (vs solid notebook cover).
                Column(
                    modifier = Modifier
                        .width(34.dp)
                        .height(44.dp)
                        .clip(ThumbShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, ThumbShape)
                ) {
                    Box(Modifier.fillMaxWidth().height(10.dp).background(accent))
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Article,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        SyncStatusDot(document.isSynced, Modifier.align(Alignment.BottomEnd).padding(3.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                menuBox(false)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentsListScreen(
    isGridView: Boolean,
    onToggleView: () -> Unit,
    store: DocumentStore,
    markdownExporter: DocumentMarkdownExporter,
    folders: List<FolderEntity>,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onCreateDocument: () -> Unit,
    onMoveDocument: (String, String?) -> Unit,
    onDeleteDocument: (String) -> Unit
) {
    val summaries by store.summaries.collectAsState()
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var moveCandidate by remember { mutableStateOf<DocumentSummary?>(null) }
    var deleteCandidate by remember { mutableStateOf<DocumentSummary?>(null) }
    var pendingSaveDocId by rememberSaveable { mutableStateOf<String?>(null) }
    val saveMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val targetId = pendingSaveDocId
        pendingSaveDocId = null
        if (uri != null && targetId != null) {
            scope.launch {
                val loaded = runCatching { store.scope.async { store.load(targetId) }.await() }.getOrNull()
                val ok = loaded != null && markdownExporter.exportToUri(loaded, uri)
                snackbarHostState.showSnackbar(if (ok) "Saved as Markdown" else "Could not save Markdown")
            }
        }
    }
    LaunchedEffect(Unit) { store.refresh() }
    val activeDocs = remember(summaries) { summaries.filterNot { it.deleted } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Documents") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Library") }
                },
                actions = {
                    IconButton(onClick = onToggleView) {
                        Icon(
                            if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                            contentDescription = if (isGridView) "List view" else "Grid view"
                        )
                    }
                    IconButton(onClick = onCreateDocument) { Icon(Icons.Default.Add, "New document") }
                }
            )
        }
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 165.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("Typed notes", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Write with blocks, columns, images and audio. Open a document in a tab alongside your notebooks.",
                        Modifier.padding(top = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (activeDocs.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "No documents yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            } else {
                gridItems(
                    activeDocs,
                    key = { it.id },
                    span = { GridItemSpan(if (isGridView) 1 else maxLineSpan) }
                ) { summary ->
                    DocumentShelfItem(
                        grid = isGridView,
                        document = summary,
                        folderLabel = summary.folderId?.let { foldersById[it]?.name },
                        onOpen = { onOpenDocument(summary.id) },
                        onMove = { moveCandidate = summary },
                        onExportMarkdown = {
                            scope.launch {
                                val loaded = runCatching { store.scope.async { store.load(summary.id) }.await() }.getOrNull()
                                val file = loaded?.let { markdownExporter.exportToCacheFile(it) }
                                if (file != null) DocumentMarkdownExporter.shareMarkdownFile(context, file)
                                else snackbarHostState.showSnackbar("Markdown export failed")
                            }
                        },
                        onSaveAsMarkdown = {
                            pendingSaveDocId = summary.id
                            saveMarkdownLauncher.launch(
                                DocumentMarkdownExporter.suggestedMarkdownFileName(summary.title, fallback = "document")
                            )
                        },
                        onDelete = { deleteCandidate = summary }
                    )
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Spacer(Modifier.height(4.dp))
                Button(onClick = onCreateDocument, shape = BlockShape) { Text("New document") }
            }
        }
    }

    moveCandidate?.let { candidate ->
        MoveToFolderDialog(
            dialogTitle = "Move Document",
            folders = folders,
            currentFolderId = candidate.folderId,
            onDismiss = { moveCandidate = null },
            onSelect = { folderId ->
                onMoveDocument(candidate.id, folderId)
                moveCandidate = null
            }
        )
    }

    deleteCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Move to Trash?") },
            text = { Text("Move \"${candidate.title.ifBlank { "Untitled document" }}\" to Trash? You can restore it anytime from Trash.") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteDocument(candidate.id)
                    deleteCandidate = null
                }) { Text("Move to Trash", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentEditorPane(
    vm: DocumentViewModel,
    container: AppContainer,
    tabsState: EditorTabsState,
    notebooksById: Map<String, NotebookEntity>,
    allNotebooks: List<NotebookEntity>,
    onBack: () -> Unit,
    onSwitchTab: (String, EditorTabKind) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateNewNote: () -> Unit,
    onCreateNewDocument: () -> Unit
) {
    val summaries by vm.store.summaries.collectAsState()
    val saveError by vm.store.error.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val activeDocuments = remember(summaries) { summaries.filterNot { it.deleted } }
    val documentsById = remember(activeDocuments) { activeDocuments.associateBy { it.id } }
    LaunchedEffect(Unit) { vm.store.refresh() }
    val doc = vm.document
    var pendingSaveDocId by rememberSaveable { mutableStateOf<String?>(null) }
    val saveMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val targetId = pendingSaveDocId
        pendingSaveDocId = null
        if (uri != null && targetId != null) {
            scope.launch {
                val targetDoc = vm.document?.takeIf { it.id == targetId }
                    ?: runCatching { vm.store.scope.async { vm.store.load(targetId) }.await() }.getOrNull()
                val ok = targetDoc != null && container.documentMarkdownExporter.exportToUri(targetDoc, uri)
                snackbarHostState.showSnackbar(if (ok) "Saved as Markdown" else "Could not save Markdown")
            }
        }
    }
    var imageTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var audioTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var activeColumnKey by remember { mutableStateOf<String?>(null) }
    var activeSelection by remember { mutableStateOf(TextRange.Zero) }
    var activeStyle by remember { mutableStateOf(InlineStyle()) }
    var colorSelectionSnapshot by remember { mutableStateOf<Pair<String, TextRange>?>(null) }
    var showOpenTabPicker by remember { mutableStateOf(false) }
    var scrollRequest by remember { mutableIntStateOf(0) }
    var palette by remember { mutableStateOf<String?>(null) }
    var addMenu by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var formatCommand by remember { mutableStateOf(FormatCommand("", "", seq = 0)) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = imageTarget
        if (uri != null && target != null) vm.image(uri, target.first, target.second)
        imageTarget = null
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = audioTarget
        if (granted && target != null) vm.record(target.second, target.first)
        else if (!granted) vm.error = "Microphone permission is needed to record audio."
        audioTarget = null
    }
    fun insert(kind: TextBlockKind, existing: String? = null) {
        val docId = vm.document?.id ?: return
        val id = existing ?: vm.add(kind)
        if (existing != null) {
            val colCount = TextEditing.columnCount(kind)
            vm.update(id) {
                if (colCount > 0) {
                    it.copy(
                        kind = kind,
                        text = "",
                        spans = emptyList(),
                        columns = List(colCount) { "" },
                        columnSpans = List(colCount) { emptyList() },
                        columnWeights = TextEditing.defaultColumnWeights(colCount)
                    )
                } else {
                    it.copy(kind = kind, text = "", spans = emptyList())
                }
            }
        }
        when (kind) {
            TextBlockKind.IMAGE -> { imageTarget = docId to id; imagePicker.launch("image/*") }
            TextBlockKind.AUDIO -> { audioTarget = docId to id; audioPermission.launch(Manifest.permission.RECORD_AUDIO) }
            TextBlockKind.DIVIDER, TextBlockKind.TOC -> vm.ensureEditableAfter(id)
            else -> Unit
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm) {
        container.driveSyncManager.setEditorActive(true)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.background()
                Lifecycle.Event.ON_START -> { container.driveSyncManager.setEditorActive(true); vm.foreground() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.leave()
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(Modifier.fillMaxSize().dismissKeyboardOnOutsideTouch().padding(padding).imePadding()) {
            val activeTabId = doc?.id ?: tabsState.activeNotebookId.orEmpty()
            if (tabsState.tabs.isNotEmpty()) {
                EditorTabBar(
                    tabs = tabsState.tabs,
                    activeNotebookId = activeTabId,
                    notebooksById = notebooksById,
                    documentsById = documentsById,
                    onSelectTab = { id ->
                        val targetKind = tabsState.tabKindFor(id)
                        if (id != doc?.id || targetKind != EditorTabKind.DOCUMENT) {
                            vm.leave()
                            onSwitchTab(id, targetKind)
                        }
                    },
                    onCloseTab = { closedId ->
                        if (closedId == doc?.id) vm.leave()
                        onCloseTab(closedId)
                    },
                    onOpenTabPicker = { showOpenTabPicker = true },
                    onReorderTab = container.tabsManager::reorderTab
                )
            }
            Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    IconButton(onClick = { vm.leave(); onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            doc?.title?.ifBlank { "Untitled document" } ?: "Document",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Document",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        enabled = doc != null,
                        onClick = {
                            val currentDoc = doc ?: return@IconButton
                            scope.launch {
                                val file = container.documentMarkdownExporter.exportToCacheFile(currentDoc)
                                if (file != null) DocumentMarkdownExporter.shareMarkdownFile(context, file)
                                else snackbarHostState.showSnackbar("Markdown export failed")
                            }
                        }
                    ) {
                        Icon(Icons.Default.Share, "Export Markdown")
                    }
                    IconButton(
                        enabled = doc != null,
                        onClick = {
                            val currentDoc = doc ?: return@IconButton
                            pendingSaveDocId = currentDoc.id
                            saveMarkdownLauncher.launch(
                                DocumentMarkdownExporter.suggestedMarkdownFileName(currentDoc.title, fallback = "document")
                            )
                        }
                    ) {
                        Icon(Icons.Default.Download, "Save as Markdown")
                    }
                    IconButton(onClick = { showHelp = true }) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, "Editing shortcuts")
                    }
                }
            }
            if (vm.recordingId != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("● Recording • stops when you leave this tab", Modifier.weight(1f).padding(8.dp), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = vm::stopRecording) { Text("Stop") }
            }
            if (doc == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else key(doc.id) {
                val list = rememberLazyListState(vm.scrollIndex)
                val visible = remember(doc.blocks) { TextEditing.visible(doc.blocks) }
                val headings = remember(doc.blocks) { doc.blocks.filter { it.kind in listOf(TextBlockKind.H1, TextBlockKind.H2, TextBlockKind.H3) } }
                LaunchedEffect(list.firstVisibleItemIndex) { vm.scrollIndex = list.firstVisibleItemIndex }
                LaunchedEffect(vm.focusId, scrollRequest) {
                    val index = visible.indexOfFirst { it.id == vm.focusId }
                    if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index + 1 }) list.animateScrollToItem(index + 1)
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        TextButton(onClick = { addMenu = true }) { Text("+ Block") }
                        DropdownMenu(addMenu, { addMenu = false }) {
                            TextEditing.slashCommands.forEach { cmd ->
                                DropdownMenuItem(
                                    text = { Text("/${cmd.key}  ${cmd.label}") },
                                    onClick = { addMenu = false; insert(cmd.kind) }
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            formatCommand = FormatCommand(activeColumnKey ?: vm.focusId.orEmpty(), "bold", seq = formatCommand.seq + 1)
                        },
                        colors = if (activeStyle.bold) {
                            ButtonDefaults.textButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        } else ButtonDefaults.textButtonColors(),
                        shape = BlockShape
                    ) { Text("Bold", fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif) }
                    TextButton(
                        onClick = {
                            formatCommand = FormatCommand(activeColumnKey ?: vm.focusId.orEmpty(), "italic", seq = formatCommand.seq + 1)
                        },
                        colors = if (activeStyle.italic) {
                            ButtonDefaults.textButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        } else ButtonDefaults.textButtonColors(),
                        shape = BlockShape
                    ) { Text("Italic", fontStyle = FontStyle.Italic, fontFamily = FontFamily.SansSerif) }
                    TextButton(onClick = { vm.focusId?.let { vm.indent(it, false) } }) { Text("Indent") }
                    TextButton(onClick = { vm.focusId?.let { vm.indent(it, true) } }) { Text("Outdent") }
                    TextButton(onClick = {
                        colorSelectionSnapshot = if (!activeSelection.collapsed) {
                            (activeColumnKey ?: vm.focusId.orEmpty()) to activeSelection
                        } else null
                        palette = "text"
                    }) { Text("Text color") }
                    TextButton(onClick = { palette = "block" }) { Text("Block color") }
                    TextButton(onClick = { palette = "cover" }) { Text("Cover") }
                    TextButton(onClick = { palette = "page" }) { Text("Background") }
                    IconButton(onClick = { vm.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                    IconButton(onClick = { vm.undo(true) }) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                    TextButton(onClick = { activeColumnKey = null; vm.focusId?.let(vm::remove) }) { Text("Delete block") }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().background(background(doc.background)), state = list,
                    contentPadding = PaddingValues(bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "title") {
                        Column {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .height(96.dp)
                                    .clip(CoverBannerShape)
                                    .background(documentCoverColor(doc.coverColor))
                            )
                            BasicTextField(
                                value = doc.title,
                                onValueChange = { raw ->
                                    if (raw.contains('\n')) {
                                        val cleaned = raw.replace("\n", "")
                                        if (cleaned != doc.title) vm.change { it.copy(title = cleaned) }
                                        val firstEditable = visible.firstOrNull {
                                            it.kind != TextBlockKind.DIVIDER && it.kind != TextBlockKind.TOC
                                        } ?: doc.blocks.firstOrNull()
                                        if (firstEditable != null) vm.focusId = firstEditable.id
                                    } else {
                                        vm.change { it.copy(title = raw) }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                                textStyle = MaterialTheme.typography.headlineLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                                singleLine = true,
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorationBox = { inner ->
                                    Box {
                                        if (doc.title.isEmpty()) {
                                            Text(
                                                "Untitled document",
                                                style = MaterialTheme.typography.headlineLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f)
                                            )
                                        }
                                        inner()
                                    }
                                }
                            )
                        }
                    }
                    items(visible, key = { it.id }) { block ->
                        val hasBlockTint = block.background != "default"
                        val blockBg = if (hasBlockTint) background(block.background) else Color.Transparent
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = (12 + block.depth * 18).dp, end = 12.dp)
                                .clip(BlockShape)
                                .background(blockBg)
                                .then(
                                    if (hasBlockTint) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), BlockShape)
                                    else Modifier
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            when (block.kind) {
                                TextBlockKind.BULLET -> Text(TextEditing.bulletSymbol(block.depth), Modifier.padding(10.dp))
                                TextBlockKind.NUMBER -> Text("${TextEditing.number(doc.blocks, block.id)}.", Modifier.padding(10.dp))
                                TextBlockKind.TODO -> Checkbox(block.checked, { v -> vm.update(block.id) { it.copy(checked = v) } })
                                TextBlockKind.TOGGLE -> IconButton(onClick = { vm.update(block.id) { it.copy(collapsed = !it.collapsed) } }) {
                                    Icon(if (block.collapsed) Icons.Default.ChevronRight else Icons.Default.ExpandMore, "Expand or collapse toggle")
                                }
                                else -> Unit
                            }
                            Column(Modifier.weight(1f)) {
                                when (block.kind) {
                                    TextBlockKind.DIVIDER -> HorizontalDivider(Modifier.padding(vertical = 14.dp).clickable { activeColumnKey = null; vm.focusId = block.id })
                                    TextBlockKind.IMAGE -> {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(CardShape)
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f))
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
                                                .padding(8.dp)
                                        ) {
                                            if (block.attachment != null) {
                                                AsyncImage(
                                                    model = ImageRequest.Builder(LocalContext.current)
                                                        .data(vm.store.attachment(block.attachment))
                                                        .size(960, 720)
                                                        .memoryCachePolicy(CachePolicy.DISABLED)
                                                        .bitmapConfig(Bitmap.Config.RGB_565)
                                                        .build(),
                                                    contentDescription = block.text.ifBlank { "Note image" },
                                                    contentScale = ContentScale.Fit,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(max = 320.dp)
                                                        .clip(ImageShape)
                                                        .clickable { activeColumnKey = null; vm.focusId = block.id }
                                                )
                                            } else {
                                                FilledTonalButton(
                                                    onClick = { insert(TextBlockKind.IMAGE, block.id) },
                                                    shape = BlockShape,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(8.dp))
                                                    Text("Choose image")
                                                }
                                            }
                                            Spacer(Modifier.height(6.dp))
                                            BlockField(
                                                block = block,
                                                vm = vm,
                                                formatCommand = formatCommand,
                                                allowCommands = false,
                                                isCaption = true,
                                                centerText = true,
                                                onFocused = { activeColumnKey = null },
                                                onSelectionAndStyle = { sel, style ->
                                                    activeSelection = sel
                                                    activeStyle = style
                                                },
                                                onCommand = { insert(it, block.id) }
                                            )
                                        }
                                    }
                                    TextBlockKind.AUDIO -> {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(BlockShape)
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, BlockShape)
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                TextButton(onClick = {
                                                    activeColumnKey = null
                                                    vm.focusId = block.id
                                                    if (vm.recordingId == block.id) vm.stopRecording()
                                                    else if (block.attachment != null) vm.play(block)
                                                    else { audioTarget = doc.id to block.id; audioPermission.launch(Manifest.permission.RECORD_AUDIO) }
                                                }) { Text(if (vm.recordingId == block.id) "Stop recording" else if (vm.playingId == block.id) "Stop playback" else if (block.attachment == null) "Record audio" else "▶ Play") }
                                                if (block.attachment != null) Text("${block.durationMs / 60000}:${(block.durationMs / 1000 % 60).toString().padStart(2, '0')}")
                                            }
                                            BlockField(
                                                block = block,
                                                vm = vm,
                                                formatCommand = formatCommand,
                                                allowCommands = false,
                                                isCaption = true,
                                                onFocused = { activeColumnKey = null },
                                                onSelectionAndStyle = { sel, style ->
                                                    activeSelection = sel
                                                    activeStyle = style
                                                },
                                                onCommand = { insert(it, block.id) }
                                            )
                                        }
                                    }
                                    TextBlockKind.TOC -> {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(CardShape)
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
                                                .padding(10.dp)
                                        ) {
                                            Text("Table of contents", Modifier.padding(4.dp).clickable { activeColumnKey = null; vm.focusId = block.id }, fontWeight = FontWeight.Bold)
                                            if (headings.isEmpty()) Text("Headings will appear here.", Modifier.padding(4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            headings.forEach { heading -> TextButton(onClick = {
                                                // Expand hidden ancestors before navigating to a heading.
                                                activeColumnKey = null
                                                vm.change { it.copy(blocks = it.blocks.map { b -> if (b.kind == TextBlockKind.TOGGLE) b.copy(collapsed = false) else b }) }
                                                vm.focusId = heading.id
                                                scrollRequest++
                                            }) { Text(heading.text.ifBlank { "Untitled heading" }) } }
                                        }
                                    }
                                    TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> {
                                        ColumnsBlockRow(
                                            block = block,
                                            vm = vm,
                                            formatCommand = formatCommand,
                                            onColumnFocused = { cellKey ->
                                                activeColumnKey = cellKey
                                                vm.focusId = block.id
                                            },
                                            onSelectionAndStyle = { sel, style ->
                                                activeSelection = sel
                                                activeStyle = style
                                            }
                                        )
                                    }
                                    else -> BlockField(
                                        block = block,
                                        vm = vm,
                                        formatCommand = formatCommand,
                                        onFocused = { activeColumnKey = null },
                                        onSelectionAndStyle = { sel, style ->
                                            activeSelection = sel
                                            activeStyle = style
                                        },
                                        onCommand = { insert(it, block.id) }
                                    )
                                }
                            }
                        }
                    }
                    item { TextButton(onClick = { activeColumnKey = null; vm.continueWriting() }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("+ Continue writing") } }
                }
            }
        }
    }
    if (showOpenTabPicker) {
        OpenTabPickerDialog(
            notebooks = allNotebooks,
            documents = activeDocuments,
            openTabIds = tabsState.tabs.mapTo(HashSet()) { it.notebookId },
            onDismiss = { showOpenTabPicker = false },
            onCreateNewNote = {
                showOpenTabPicker = false
                vm.leave()
                onCreateNewNote()
            },
            onCreateNewDocument = {
                showOpenTabPicker = false
                vm.leave()
                onCreateNewDocument()
            },
            onSelectNotebook = { id ->
                showOpenTabPicker = false
                vm.leave()
                onSwitchTab(id, EditorTabKind.NOTEBOOK)
            },
            onSelectDocument = { id ->
                showOpenTabPicker = false
                if (id != doc?.id) {
                    vm.leave()
                    onSwitchTab(id, EditorTabKind.DOCUMENT)
                }
            }
        )
    }
    palette?.let { target ->
        val snapshot = if (target == "text") colorSelectionSnapshot else null
        val dialogTitle = when {
            target == "text" && snapshot != null -> "Selected text color"
            target == "text" -> "Block text color"
            else -> "Choose $target color"
        }
        AlertDialog(
            onDismissRequest = { palette = null; colorSelectionSnapshot = null },
            title = { Text(dialogTitle) },
            text = {
                Column {
                    colors.forEach { (name, color) ->
                        TextButton(onClick = {
                            when (target) {
                                "cover" -> vm.change { it.copy(coverColor = name) }
                                "page" -> vm.change { it.copy(background = name) }
                                "text" -> {
                                    if (snapshot != null) {
                                        formatCommand = FormatCommand(
                                            targetKey = snapshot.first,
                                            kind = "color",
                                            color = name,
                                            range = snapshot.second,
                                            seq = formatCommand.seq + 1
                                        )
                                    } else {
                                        vm.focusId?.let { id -> vm.update(id) { it.copy(textColor = name) } }
                                    }
                                }
                                "block" -> vm.focusId?.let { id -> vm.update(id) { it.copy(background = name) } }
                            }
                            colorSelectionSnapshot = null
                            palette = null
                        }) {
                            Box(Modifier.size(18.dp).background(if (name == "default") MaterialTheme.colorScheme.outline else color))
                            Text(name, Modifier.padding(start = 10.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { palette = null; colorSelectionSnapshot = null }) { Text("Cancel") }
            }
        )
    }
    if (showHelp) AlertDialog(onDismissRequest = { showHelp = false }, title = { Text("Writing shortcuts") }, text = {
        Text("Start an empty block with / to choose a block (including /2col and /3col). Drag column dividers to resize; double-tap a divider to reset. Markdown prefixes: #, ##, ###, -, 1., [], > followed by Space; --- inserts a divider.\n\nSelect text and tap Bold, Italic, or Text color to style just the selection. With no selection, Bold/Italic toggles typing style and Text color styles the whole block.\n\nCtrl/Cmd+B: bold\nCtrl/Cmd+I: italic\nCtrl/Cmd+Alt+0: text paragraph\nCtrl/Cmd+Alt+1/2/3: headings\nCtrl/Cmd+Shift+4: to-do list\nCtrl/Cmd+Shift+7/8: numbered/bulleted list\nCtrl/Cmd+Shift+9: toggle list\nTab / Shift+Tab: indent/outdent\nCtrl/Cmd+Z: undo; Shift+Z / Ctrl+Y: redo\n\nEnter continues lists. An empty list item + Enter returns to text. Enter after a toggle creates its first child. Audio stops when switching tabs or leaving the app.")
    }, confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Done") } })
    (vm.error ?: saveError)?.let { message -> AlertDialog(onDismissRequest = { vm.error = null; vm.store.error.value = null },
        title = { Text("Document") }, text = { Text(message) }, confirmButton = { TextButton(onClick = { vm.error = null; vm.store.error.value = null }) { Text("OK") } }) }
}

@Composable
private fun ColumnsBlockRow(
    block: TextBlock,
    vm: DocumentViewModel,
    formatCommand: FormatCommand,
    onColumnFocused: (String) -> Unit,
    onSelectionAndStyle: (TextRange, InlineStyle) -> Unit
) {
    val count = TextEditing.columnCount(block.kind)
    if (count <= 0) return
    val texts = TextEditing.normalizeColumnTexts(block.columns, count)
    var liveWeights by remember(block.id, block.columnWeights) {
        mutableStateOf(TextEditing.normalizeColumnWeights(block.columnWeights, count))
    }
    val density = LocalDensity.current
    val dividerWidth = 14.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val totalDividerPx = with(density) { (dividerWidth * (count - 1)).toPx() }
        val availableWidthPx = (constraints.maxWidth.toFloat() - totalDividerPx).coerceAtLeast(1f)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            for (col in 0 until count) {
                val cellKey = "${block.id}:$col"
                val cellSpans = block.columnSpans.getOrElse(col) { emptyList() }
                Box(
                    modifier = Modifier
                        .weight(liveWeights.getOrElse(col) { 1f / count })
                        .clip(BlockShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, BlockShape)
                        .padding(8.dp)
                ) {
                    ColumnCellField(
                        cellKey = cellKey,
                        blockId = block.id,
                        columnIndex = col,
                        text = texts[col],
                        spans = cellSpans,
                        textColor = block.textColor,
                        vm = vm,
                        formatCommand = formatCommand,
                        onFocused = { onColumnFocused(cellKey) },
                        onSelectionAndStyle = onSelectionAndStyle
                    )
                }
                if (col < count - 1) {
                    val dividerIdx = col
                    Box(
                        modifier = Modifier
                            .width(dividerWidth)
                            .heightIn(min = 48.dp)
                            .padding(vertical = 6.dp)
                            .pointerInput(block.id, dividerIdx, availableWidthPx) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        val reset = TextEditing.defaultColumnWeights(count)
                                        liveWeights = reset
                                        vm.updateColumnWeights(block.id, reset)
                                    }
                                )
                            }
                            .pointerInput(block.id, dividerIdx, availableWidthPx) {
                                detectHorizontalDragGestures(
                                    onDragEnd = { vm.updateColumnWeights(block.id, liveWeights) },
                                    onDragCancel = { liveWeights = TextEditing.normalizeColumnWeights(block.columnWeights, count) },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        liveWeights = TextEditing.adjustColumnWeights(
                                            liveWeights,
                                            dividerIdx,
                                            dragAmount / availableWidthPx
                                        )
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .height(32.dp)
                                .clip(PillShape)
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnCellField(
    cellKey: String,
    blockId: String,
    columnIndex: Int,
    text: String,
    spans: List<InlineSpan>,
    textColor: String,
    vm: DocumentViewModel,
    formatCommand: FormatCommand,
    onFocused: () -> Unit,
    onSelectionAndStyle: (TextRange, InlineStyle) -> Unit
) {
    var value by remember(cellKey) { mutableStateOf(TextFieldValue(text)) }
    var localStyle by remember(cellKey) { mutableStateOf(InlineStyle()) }
    var focused by remember { mutableStateOf(false) }
    val visual = remember(spans) { spansVisualTransformation(spans) }
    LaunchedEffect(text) {
        if (value.text != text) {
            val sel = TextRange(text.length)
            value = TextFieldValue(text, sel)
            localStyle = RichText.styleForRange(spans, sel.start, sel.end)
            if (focused) onSelectionAndStyle(sel, localStyle)
        }
    }
    fun applyFormat(kind: String, color: String? = null, range: TextRange? = null) {
        val target = range ?: value.selection
        when (kind) {
            "bold" -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(bold = !localStyle.bold)
                } else {
                    val updated = RichText.toggleBold(spans, target.start, target.end, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
            "italic" -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(italic = !localStyle.italic)
                } else {
                    val updated = RichText.toggleItalic(spans, target.start, target.end, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
            "color" -> {
                if (!target.collapsed) {
                    val updated = RichText.applyColor(spans, target.start, target.end, color, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
        }
        onSelectionAndStyle(value.selection, localStyle)
    }
    LaunchedEffect(formatCommand.seq) {
        if (formatCommand.targetKey == cellKey && formatCommand.seq > 0) {
            applyFormat(formatCommand.kind, formatCommand.color, formatCommand.range)
        }
    }
    val style = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.SansSerif,
        color = if (textColor == "default") MaterialTheme.colorScheme.onSurface else colors[textColor] ?: MaterialTheme.colorScheme.onSurface
    )
    BasicTextField(
        value = value,
        onValueChange = { next ->
            if (next.text == value.text) {
                value = next
                localStyle = RichText.styleForRange(spans, next.selection.start, next.selection.end)
                onSelectionAndStyle(next.selection, localStyle)
            } else {
                val updatedSpans = RichText.applyEdit(value.text, spans, next.text, localStyle)
                value = next
                vm.updateColumnRichText(blockId, columnIndex, next.text, updatedSpans)
                onSelectionAndStyle(next.selection, localStyle)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocused()
                    localStyle = RichText.styleForRange(spans, value.selection.start, value.selection.end)
                    onSelectionAndStyle(value.selection, localStyle)
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) false
                else {
                    val ctrl = event.isCtrlPressed || event.isMetaPressed
                    when {
                        ctrl && event.key == Key.B -> { applyFormat("bold"); true }
                        ctrl && event.key == Key.I -> { applyFormat("italic"); true }
                        ctrl && event.key == Key.Z -> { vm.undo(event.isShiftPressed); true }
                        ctrl && event.key == Key.Y -> { vm.undo(true); true }
                        else -> false
                    }
                }
            },
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        visualTransformation = visual,
        decorationBox = { inner ->
            Box {
                if (value.text.isEmpty()) {
                    Text(
                        "Column ${columnIndex + 1}",
                        style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                    )
                }
                inner()
            }
        }
    )
}

@Composable
private fun BlockField(
    block: TextBlock,
    vm: DocumentViewModel,
    formatCommand: FormatCommand,
    allowCommands: Boolean = true,
    isCaption: Boolean = false,
    centerText: Boolean = false,
    onFocused: () -> Unit = {},
    onSelectionAndStyle: (TextRange, InlineStyle) -> Unit = { _, _ -> },
    onCommand: (TextBlockKind) -> Unit
) {
    var value by remember(block.id) { mutableStateOf(TextFieldValue(block.text)) }
    var localStyle by remember(block.id) { mutableStateOf(InlineStyle()) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val visual = remember(block.spans) { spansVisualTransformation(block.spans) }
    LaunchedEffect(block.text) {
        if (value.text != block.text) {
            val sel = TextRange(block.text.length)
            value = TextFieldValue(block.text, sel)
            localStyle = RichText.styleForRange(block.spans, sel.start, sel.end)
            if (focused) onSelectionAndStyle(sel, localStyle)
        }
    }
    LaunchedEffect(vm.focusId) { if (vm.focusId == block.id && !focused) runCatching { requester.requestFocus() } }
    fun applyFormat(kind: String, color: String? = null, range: TextRange? = null) {
        val target = range ?: value.selection
        when (kind) {
            "bold" -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(bold = !localStyle.bold)
                } else {
                    val updated = RichText.toggleBold(block.spans, target.start, target.end, value.text.length)
                    vm.updateSpans(block.id, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
            "italic" -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(italic = !localStyle.italic)
                } else {
                    val updated = RichText.toggleItalic(block.spans, target.start, target.end, value.text.length)
                    vm.updateSpans(block.id, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
            "color" -> {
                if (!target.collapsed) {
                    val updated = RichText.applyColor(block.spans, target.start, target.end, color, value.text.length)
                    vm.updateSpans(block.id, updated)
                    localStyle = RichText.styleForRange(updated, target.start, target.end)
                }
            }
        }
        onSelectionAndStyle(value.selection, localStyle)
    }

    LaunchedEffect(formatCommand.seq) {
        if (formatCommand.targetKey == block.id && formatCommand.seq > 0) {
            applyFormat(formatCommand.kind, formatCommand.color, formatCommand.range)
        }
    }
    val baseStyle = when {
        isCaption -> MaterialTheme.typography.bodyMedium
        block.kind == TextBlockKind.H1 -> MaterialTheme.typography.headlineLarge
        block.kind == TextBlockKind.H2 -> MaterialTheme.typography.headlineMedium
        block.kind == TextBlockKind.H3 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.bodyLarge
    }
    val style = baseStyle.copy(
        fontFamily = FontFamily.SansSerif,
        textAlign = if (centerText) TextAlign.Center else TextAlign.Unspecified,
        color = when {
            block.textColor != "default" -> colors[block.textColor] ?: MaterialTheme.colorScheme.onSurface
            isCaption -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        }
    )
    BasicTextField(value, { next ->
        if (next.text == value.text) {
            value = next
            localStyle = RichText.styleForRange(block.spans, next.selection.start, next.selection.end)
            onSelectionAndStyle(next.selection, localStyle)
        } else {
            val markdown = if (allowCommands && next.text.length == value.text.length + 1) TextEditing.markdown(next.text) else null
            val newline = (next.selection.start - 1).takeIf { it >= 0 && next.text.getOrNull(it) == '\n' } ?: -1
            when {
                markdown != null -> {
                    value = TextFieldValue("")
                    localStyle = InlineStyle()
                    onCommand(markdown)
                }
                newline >= 0 && next.composition == null && next.text.length == value.text.length + 1 -> {
                    val cmd = if (allowCommands) TextEditing.matchCommand(value.text) else null
                    if (cmd != null) {
                        value = TextFieldValue("")
                        localStyle = InlineStyle()
                        onCommand(cmd)
                    } else {
                        vm.split(block.id, next.text.substring(0, newline), next.text.substring(newline + 1))
                    }
                }
                else -> {
                    val updatedSpans = RichText.applyEdit(value.text, block.spans, next.text, localStyle)
                    value = next
                    vm.updateRichText(block.id, next.text, updatedSpans)
                    onSelectionAndStyle(next.selection, localStyle)
                }
            }
        }
    }, modifier = Modifier.fillMaxWidth().padding(if (isCaption) 4.dp else 8.dp).heightIn(min = if (isCaption) 24.dp else 32.dp).focusRequester(requester)
        .onFocusChanged {
            focused = it.isFocused
            if (it.isFocused) {
                onFocused()
                vm.focusId = block.id
                localStyle = RichText.styleForRange(block.spans, value.selection.start, value.selection.end)
                onSelectionAndStyle(value.selection, localStyle)
            }
        }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false
            else {
                val ctrl = event.isCtrlPressed || event.isMetaPressed
                when {
                    ctrl && event.key == Key.B -> { applyFormat("bold"); true }
                    ctrl && event.key == Key.I -> { applyFormat("italic"); true }
                    ctrl && event.key == Key.Z -> { vm.undo(event.isShiftPressed); true }
                    ctrl && event.key == Key.Y -> { vm.undo(true); true }
                    allowCommands && ctrl && event.isAltPressed && event.key == Key.Zero -> {
                        vm.update(block.id) { it.copy(kind = TextBlockKind.TEXT) }; true
                    }
                    allowCommands && ctrl && event.isAltPressed && event.key in listOf(Key.One, Key.Two, Key.Three) -> {
                        vm.update(block.id) { it.copy(kind = when (event.key) { Key.One -> TextBlockKind.H1; Key.Two -> TextBlockKind.H2; else -> TextBlockKind.H3 }) }; true
                    }
                    allowCommands && ctrl && event.isShiftPressed && event.key == Key.Four -> {
                        vm.update(block.id) { it.copy(kind = TextBlockKind.TODO) }; true
                    }
                    allowCommands && ctrl && event.isShiftPressed && event.key in listOf(Key.Seven, Key.Eight) -> {
                        vm.update(block.id) { it.copy(kind = if (event.key == Key.Seven) TextBlockKind.NUMBER else TextBlockKind.BULLET) }; true
                    }
                    allowCommands && ctrl && event.isShiftPressed && event.key == Key.Nine -> {
                        vm.update(block.id) { it.copy(kind = TextBlockKind.TOGGLE) }; true
                    }
                    allowCommands && event.key == Key.Enter -> {
                        val command = TextEditing.matchCommand(value.text)
                        if (command != null) { value = TextFieldValue(""); onCommand(command); true } else false
                    }
                    event.key == Key.Tab -> { vm.indent(block.id, event.isShiftPressed); true }
                    allowCommands && event.key == Key.Backspace && value.text.isEmpty() -> {
                        when {
                            block.depth > 0 -> vm.indent(block.id, true)
                            block.kind != TextBlockKind.TEXT -> vm.update(block.id) { it.copy(kind = TextBlockKind.TEXT) }
                            else -> vm.remove(block.id)
                        }
                        true
                    }
                    else -> false
                }
            }
        }, textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        visualTransformation = visual,
        decorationBox = { inner ->
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (centerText) Alignment.Center else Alignment.TopStart
            ) {
                if (value.text.isEmpty() && (isCaption || block.kind == TextBlockKind.IMAGE || block.kind == TextBlockKind.AUDIO)) {
                    Text(
                        "Add a caption…",
                        style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f))
                    )
                }
                inner()
            }
        }
    )
    if (allowCommands && focused) {
        val matches = TextEditing.filterCommands(value.text)
        if (matches.isNotEmpty()) {
            ElevatedCard(
                shape = CardShape,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    matches.forEach { cmd ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { value = TextFieldValue(""); onCommand(cmd.kind) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("/${cmd.key}", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            Text(cmd.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

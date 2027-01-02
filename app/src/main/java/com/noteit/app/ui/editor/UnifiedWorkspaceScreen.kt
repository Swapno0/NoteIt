package com.noteit.app.ui.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.data.repository.toDocumentFolder
import com.noteit.app.documents.DocumentGraphScreen
import com.noteit.app.documents.DocumentMarkdownExporter
import com.noteit.app.documents.GraphScopeMode
import com.noteit.app.model.EditorTabKind
import com.noteit.app.pdf.PdfExportManager
import kotlinx.coroutines.launch

/**
 * Unified editor workspace hosting a single pinned tab bar for Notebooks, PDFs, and Documents,
 * plus all-combination side-by-side split screen (N+N, N+D, D+N, D+D) remembered per tab.
 */
@Composable
fun UnifiedWorkspaceScreen(
    ws: UnifiedWorkspaceViewModel,
    onBack: () -> Unit,
    onSwitchTab: (String, EditorTabKind) -> Unit
) {
    val container = ws.container
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val tabsState by container.tabsManager.state.collectAsState()
    val notebooks by container.noteRepository.observeNotebooks().collectAsState(initial = emptyList())
    val folders by container.noteRepository.observeFolders().collectAsState(initial = emptyList())
    val docSummaries by container.documentStore.summaries.collectAsState()
    val docIndex by container.documentStore.index.collectAsState()
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val autoCorrectEnabled by ws.documentAutoCorrectEnabled.collectAsState()

    val notebooksById = remember(notebooks) { notebooks.associateBy { it.id } }
    val activeDocs = remember(docSummaries) { docSummaries.filterNot { it.deleted } }
    val documentsById = remember(activeDocs) { activeDocs.associateBy { it.id } }

    var showOpenTabPicker by remember { mutableStateOf(false) }
    var showSplitPicker by remember { mutableStateOf(false) }
    var graphLocalDocId by remember { mutableStateOf<String?>(null) }
    var isDraggingSplitDivider by remember { mutableStateOf(false) }

    var pendingSaveDocMdId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSaveDocPdfId by rememberSaveable { mutableStateOf<String?>(null) }

    val saveMarkdownLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        val id = pendingSaveDocMdId
        pendingSaveDocMdId = null
        if (uri != null && id != null) {
            scope.launch {
                val doc = ws.loadDocumentForExport(id)
                val ok = doc != null && container.documentMarkdownExporter.exportToUri(doc, uri)
                ws.showToast(if (ok) "Saved as Markdown" else "Could not save Markdown")
            }
        }
    }

    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val id = pendingSaveDocPdfId
        pendingSaveDocPdfId = null
        if (uri != null && id != null) {
            scope.launch {
                val doc = ws.loadDocumentForExport(id)
                val ok = doc != null && container.documentPdfExporter.exportToUri(doc, uri)
                ws.showToast(if (ok) "Saved as PDF" else "Could not save PDF")
            }
        }
    }

    fun shareMarkdown(docId: String) {
        scope.launch {
            val doc = ws.loadDocumentForExport(docId)
            val file = doc?.let { container.documentMarkdownExporter.exportToCacheFile(it) }
            if (file != null) DocumentMarkdownExporter.shareMarkdownFile(context, file)
            else ws.showToast("Markdown export failed")
        }
    }

    fun saveAsMarkdown(docId: String, title: String) {
        pendingSaveDocMdId = docId
        saveMarkdownLauncher.launch(DocumentMarkdownExporter.suggestedMarkdownFileName(title, fallback = "document"))
    }

    fun sharePdf(docId: String) {
        scope.launch {
            val doc = ws.loadDocumentForExport(docId)
            val file = doc?.let { container.documentPdfExporter.exportToCacheFile(it) }
            if (file != null) PdfExportManager.sharePdfFile(context, file)
            else ws.showToast("PDF export failed")
        }
    }

    fun saveAsPdf(docId: String, title: String) {
        pendingSaveDocPdfId = docId
        savePdfLauncher.launch(PdfExportManager.suggestedPdfFileName(title, fallback = "document"))
    }

    BackHandler(enabled = graphLocalDocId != null) {
        graphLocalDocId = null
    }

    DisposableEffect(lifecycleOwner, ws) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> ws.onForeground()
                Lifecycle.Event.ON_STOP -> ws.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // If the currently split secondary item was deleted/trashed externally, close the split cleanly.
    val split = ws.activeSplit
    LaunchedEffect(split, notebooksById, documentsById, container.documentStore.loaded.value) {
        if (split == null) return@LaunchedEffect
        val valid = when (split.secondaryKind) {
            EditorTabKind.NOTEBOOK -> notebooks.isEmpty() || split.secondaryId in notebooksById
            EditorTabKind.DOCUMENT -> !container.documentStore.loaded.value || split.secondaryId in documentsById
        }
        if (!valid) ws.closeSplit()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
    ) {
        val localGraphId = graphLocalDocId
        if (localGraphId != null) {
            val docFoldersById = remember(folders) { folders.associate { it.id to it.toDocumentFolder() } }
            DocumentGraphScreen(
                activeDocs = activeDocs,
                docIndex = docIndex,
                foldersById = docFoldersById,
                initialScope = GraphScopeMode.LOCAL,
                initialLocalDocId = localGraphId,
                isWide = true,
                onClose = { graphLocalDocId = null },
                onOpenDocument = { id ->
                    graphLocalDocId = null
                    onSwitchTab(id, EditorTabKind.DOCUMENT)
                },
                onOpenInSplit = { id ->
                    graphLocalDocId = null
                    ws.openSplit(id, EditorTabKind.DOCUMENT)
                },
                onCreateDocument = { title ->
                    graphLocalDocId = null
                    ws.createDocumentInNewTab(title = title)
                }
            )
        } else {
            Column(Modifier.fillMaxSize()) {
                if (tabsState.tabs.isNotEmpty()) {
                    EditorTabBar(
                        tabs = tabsState.tabs,
                        activeNotebookId = ws.activeId,
                        notebooksById = notebooksById,
                        documentsById = documentsById,
                        secondaryOpenId = split?.secondaryId,
                        onSelectTab = { id ->
                            onSwitchTab(id, tabsState.tabKindFor(id))
                        },
                        onCloseTab = { closedId ->
                            if (ws.closeTab(closedId) == null) onBack()
                        },
                        onOpenTabPicker = { showOpenTabPicker = true },
                        onReorderTab = container.tabsManager::reorderTab
                    )
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (ws.activeKind == EditorTabKind.NOTEBOOK) {
                        val primaryVm = ws.primaryEditorVm
                        if (primaryVm != null) {
                            val secondaryDocContent: (@Composable (Modifier) -> Unit)? =
                                if (split?.secondaryKind == EditorTabKind.DOCUMENT) {
                                    { mod ->
                                        UnifiedDocumentPane(
                                            vm = ws.secondaryDocVm,
                                            slot = UnifiedPaneSlot.SECONDARY,
                                            isSplitOpen = true,
                                            folders = folders,
                                            documentsById = documentsById,
                                            activeDocs = activeDocs,
                                            docIndex = docIndex,
                                            autoCorrectEnabled = autoCorrectEnabled,
                                            onBackToLibrary = onBack,
                                            onOpenSplitPicker = { showSplitPicker = true },
                                            onCloseSplit = ws::closeSplit,
                                            onToggleFavorite = ws::toggleDocumentFavorite,
                                            onMoveDocument = ws::moveDocument,
                                            onDuplicateDocument = ws::duplicateDocument,
                                            onShareMarkdown = ::shareMarkdown,
                                            onSaveAsMarkdown = ::saveAsMarkdown,
                                            onSharePdf = ::sharePdf,
                                            onSaveAsPdf = ::saveAsPdf,
                                            onTrashDocument = { id -> ws.trashDocument(id, onBack) },
                                            onOpenLocalGraph = { graphLocalDocId = it },
                                            onOpenLinkedDocInSameSlot = { targetId ->
                                                ws.openSplit(targetId, EditorTabKind.DOCUMENT)
                                            },
                                            onOpenLinkedDocInSplit = { targetId ->
                                                ws.openSplit(targetId, EditorTabKind.DOCUMENT)
                                            },
                                            onCreateLinkedDoc = { title, onCreated ->
                                                ws.createLinkedDocument(title, ws.secondaryDocVm.document?.folderId, onCreated)
                                            },
                                            onToggleAutoCorrect = { ws.setDocumentAutoCorrect(!autoCorrectEnabled) },
                                            modifier = mod
                                        )
                                    }
                                } else null

                            key(primaryVm) {
                                EditorScreen(
                                    container = container,
                                    viewModel = primaryVm,
                                    onBack = {
                                        ws.onBackground()
                                        onBack()
                                    },
                                    onSwitchTab = onSwitchTab,
                                    onCloseTab = { closedId ->
                                        if (ws.closeTab(closedId) == null) onBack()
                                    },
                                    showTabBar = false,
                                    externalSplit = split,
                                    onOpenSplitPicker = { showSplitPicker = true },
                                    onSplitRatioChanged = ws::updateSplitRatio,
                                    onSwapSplitSides = ws::swapSplitSides,
                                    onCloseExternalSplit = ws::closeSplit,
                                    secondaryDocumentContent = secondaryDocContent
                                )
                            }
                        }
                    } else {
                        // Primary is a typed Document (optionally split with a Notebook or another Document).
                        val primaryDocPane: @Composable (Modifier) -> Unit = { mod ->
                            UnifiedDocumentPane(
                                vm = ws.primaryDocVm,
                                slot = UnifiedPaneSlot.PRIMARY,
                                isSplitOpen = split != null,
                                folders = folders,
                                documentsById = documentsById,
                                activeDocs = activeDocs,
                                docIndex = docIndex,
                                autoCorrectEnabled = autoCorrectEnabled,
                                onBackToLibrary = {
                                    ws.onBackground()
                                    onBack()
                                },
                                onOpenSplitPicker = { showSplitPicker = true },
                                onCloseSplit = ws::closeSplit,
                                onToggleFavorite = ws::toggleDocumentFavorite,
                                onMoveDocument = ws::moveDocument,
                                onDuplicateDocument = ws::duplicateDocument,
                                onShareMarkdown = ::shareMarkdown,
                                onSaveAsMarkdown = ::saveAsMarkdown,
                                onSharePdf = ::sharePdf,
                                onSaveAsPdf = ::saveAsPdf,
                                onTrashDocument = { id -> ws.trashDocument(id, onBack) },
                                onOpenLocalGraph = { graphLocalDocId = it },
                                onOpenLinkedDocInSameSlot = { targetId ->
                                    onSwitchTab(targetId, EditorTabKind.DOCUMENT)
                                },
                                onOpenLinkedDocInSplit = { targetId ->
                                    ws.openSplit(targetId, EditorTabKind.DOCUMENT)
                                },
                                onCreateLinkedDoc = { title, onCreated ->
                                    ws.createLinkedDocument(title, ws.primaryDocVm.document?.folderId, onCreated)
                                },
                                onToggleAutoCorrect = { ws.setDocumentAutoCorrect(!autoCorrectEnabled) },
                                modifier = mod
                            )
                        }

                        if (split == null) {
                            primaryDocPane(Modifier.fillMaxSize())
                        } else {
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                val workspaceWidthPx = constraints.maxWidth.toFloat()
                                val workspaceHeightPx = constraints.maxHeight.toFloat()
                                val ratio = split.splitRatio.coerceIn(0.25f, 0.75f)
                                val order = if (split.swapped) SplitPaneOrder.Swapped else SplitPaneOrder.Normal
                                Row(Modifier.fillMaxSize(), horizontalArrangement = order) {
                                    primaryDocPane(Modifier.weight(ratio).fillMaxHeight())
                                    SplitDividerLine(isDragging = isDraggingSplitDivider)
                                    if (split.secondaryKind == EditorTabKind.DOCUMENT) {
                                        UnifiedDocumentPane(
                                            vm = ws.secondaryDocVm,
                                            slot = UnifiedPaneSlot.SECONDARY,
                                            isSplitOpen = true,
                                            folders = folders,
                                            documentsById = documentsById,
                                            activeDocs = activeDocs,
                                            docIndex = docIndex,
                                            autoCorrectEnabled = autoCorrectEnabled,
                                            onBackToLibrary = onBack,
                                            onOpenSplitPicker = { showSplitPicker = true },
                                            onCloseSplit = ws::closeSplit,
                                            onToggleFavorite = ws::toggleDocumentFavorite,
                                            onMoveDocument = ws::moveDocument,
                                            onDuplicateDocument = ws::duplicateDocument,
                                            onShareMarkdown = ::shareMarkdown,
                                            onSaveAsMarkdown = ::saveAsMarkdown,
                                            onSharePdf = ::sharePdf,
                                            onSaveAsPdf = ::saveAsPdf,
                                            onTrashDocument = { id -> ws.trashDocument(id, onBack) },
                                            onOpenLocalGraph = { graphLocalDocId = it },
                                            onOpenLinkedDocInSameSlot = { targetId ->
                                                ws.openSplit(targetId, EditorTabKind.DOCUMENT)
                                            },
                                            onOpenLinkedDocInSplit = { targetId ->
                                                ws.openSplit(targetId, EditorTabKind.DOCUMENT)
                                            },
                                            onCreateLinkedDoc = { title, onCreated ->
                                                ws.createLinkedDocument(title, ws.secondaryDocVm.document?.folderId, onCreated)
                                            },
                                            onToggleAutoCorrect = { ws.setDocumentAutoCorrect(!autoCorrectEnabled) },
                                            modifier = Modifier.weight(1f - ratio).fillMaxHeight()
                                        )
                                    } else {
                                        val secEditorVm = ws.secondaryEditorVm
                                        if (secEditorVm != null) {
                                            SecondaryPaneHost(secEditorVm, prefs) {
                                                UnifiedSecondaryPane(
                                                    container = container,
                                                    viewModel = secEditorVm,
                                                    role = EditorPaneRole.SPLIT_SECONDARY,
                                                    isMinimized = false,
                                                    allowPopupMode = false,
                                                    onTitleClick = { showSplitPicker = true },
                                                    onReferenceLinkClicked = { nbId, _ ->
                                                        onSwitchTab(nbId, EditorTabKind.NOTEBOOK)
                                                    },
                                                    onToggleMode = {},
                                                    onToggleMinimize = {},
                                                    onClose = ws::closeSplit,
                                                    workspaceWidthPx = workspaceWidthPx,
                                                    workspaceHeightPx = workspaceHeightPx,
                                                    modifier = Modifier.weight(1f - ratio).fillMaxHeight()
                                                )
                                            }
                                        } else {
                                            Box(Modifier.weight(1f - ratio).fillMaxHeight())
                                        }
                                    }
                                }
                                SplitDividerHandle(
                                    order = order,
                                    workspaceWidthPx = workspaceWidthPx,
                                    primaryRatio = ratio,
                                    isDragging = isDraggingSplitDivider,
                                    onDraggingChanged = { isDraggingSplitDivider = it },
                                    onSwap = ws::swapSplitSides,
                                    onReset = { ws.updateSplitRatio(0.5f) },
                                    onResize = { delta -> ws.updateSplitRatio(ratio + delta) },
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .zIndex(35f)
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = ws.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 52.dp, end = 16.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 6.dp
            ) {
                Text(
                    text = ws.toastMessage.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                )
            }
        }
    }

    if (showOpenTabPicker) {
        OpenTabPickerDialog(
            notebooks = notebooks,
            documents = activeDocs,
            openTabIds = tabsState.tabs.mapTo(HashSet()) { it.notebookId },
            onDismiss = { showOpenTabPicker = false },
            onCreateNewNote = {
                showOpenTabPicker = false
                ws.createNotebookInNewTab()
            },
            onCreateNewDocument = {
                showOpenTabPicker = false
                ws.createDocumentInNewTab()
            },
            onSelectNotebook = { id ->
                showOpenTabPicker = false
                onSwitchTab(id, EditorTabKind.NOTEBOOK)
            },
            onSelectDocument = { id ->
                showOpenTabPicker = false
                onSwitchTab(id, EditorTabKind.DOCUMENT)
            }
        )
    }

    if (showSplitPicker) {
        UnifiedSplitPickerDialog(
            primaryId = ws.activeId,
            primaryKind = ws.activeKind,
            currentSecondaryId = split?.secondaryId,
            currentSecondaryKind = split?.secondaryKind,
            notebooks = notebooks,
            documents = activeDocs,
            onDismiss = { showSplitPicker = false },
            onCreateSplitNotebook = {
                showSplitPicker = false
                ws.createSplitNotebook()
            },
            onCreateSplitDocument = {
                showSplitPicker = false
                ws.createSplitDocument()
            },
            onSelect = { id, kind ->
                showSplitPicker = false
                ws.openSplit(id, kind)
            }
        )
    }
}

package com.noteit.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.Toc
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.repository.toDocumentFolder
import com.noteit.app.documents.DocumentEditorBody
import com.noteit.app.documents.DocumentFolderLogic
import com.noteit.app.documents.DocumentIndexSnapshot
import com.noteit.app.documents.DocumentOutlineDialog
import com.noteit.app.documents.DocumentQuickSwitcherDialog
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.documents.DocumentViewModel
import com.noteit.app.documents.DocumentWritingGuideDialog
import com.noteit.app.documents.TextEditing
import com.noteit.app.ui.library.MoveToFolderDialog
import com.noteit.app.ui.theme.LocalDocumentTheme

/**
 * Compact Document editor pane used inside [UnifiedWorkspaceScreen] for both
 * primary Document tabs and secondary split panes (next to a Notebook or another Document).
 */
@Composable
internal fun UnifiedDocumentPane(
    vm: DocumentViewModel,
    slot: UnifiedPaneSlot,
    isSplitOpen: Boolean,
    folders: List<FolderEntity>,
    documentsById: Map<String, DocumentSummary>,
    activeDocs: List<DocumentSummary>,
    docIndex: DocumentIndexSnapshot,
    autoCorrectEnabled: Boolean,
    onBackToLibrary: () -> Unit,
    onOpenSplitPicker: () -> Unit,
    onCloseSplit: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onMoveDocument: (String, String?) -> Unit,
    onDuplicateDocument: (String) -> Unit,
    onShareMarkdown: (String) -> Unit,
    onSaveAsMarkdown: (String, String) -> Unit,
    onSharePdf: (String) -> Unit,
    onSaveAsPdf: (String, String) -> Unit,
    onTrashDocument: (String) -> Unit,
    onOpenLocalGraph: (String) -> Unit,
    onOpenLinkedDocInSameSlot: (String) -> Unit,
    onOpenLinkedDocInSplit: (String) -> Unit,
    onCreateLinkedDoc: (title: String, onCreated: (String) -> Unit) -> Unit,
    onToggleAutoCorrect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val doc = vm.document
    val docFoldersById = remember(folders) { folders.associate { it.id to it.toDocumentFolder() } }

    var moreMenuOpen by remember(vm) { mutableStateOf(false) }
    var isReaderMode by remember(vm) { mutableStateOf(false) }
    var findBarOpen by remember(vm, doc?.id) { mutableStateOf(false) }
    var propertiesRequest by remember(vm) { mutableIntStateOf(0) }
    var paletteRequest by remember(vm) { mutableStateOf<String?>(null) }
    var showOutline by remember(vm) { mutableStateOf(false) }
    var showQuickSwitcher by remember(vm) { mutableStateOf(false) }
    var showWritingGuide by remember(vm) { mutableStateOf(false) }
    var showMoveDialog by remember(vm) { mutableStateOf(false) }
    var jumpToHeadingBlockId by remember(vm) { mutableStateOf<String?>(null) }

    val breadcrumb = remember(doc?.folderId, doc?.title, docFoldersById) {
        val folderPath = doc?.folderId
            ?.let { DocumentFolderLogic.breadcrumbs(it, docFoldersById) }
            .orEmpty()
            .joinToString(" / ") { it.name }
        val title = doc?.title?.ifBlank { "Untitled document" } ?: "Document"
        if (folderPath.isNotEmpty() && slot == UnifiedPaneSlot.PRIMARY) "$folderPath / $title" else title
    }

    Column(modifier = modifier.background(docTheme.editorCanvas)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(docTheme.editorCanvas)
                .padding(horizontal = 4.dp)
        ) {
            if (slot == UnifiedPaneSlot.PRIMARY) {
                IconButton(onClick = onBackToLibrary, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = docTheme.bodyTextColor,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Text(
                text = breadcrumb,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = docTheme.chromeFontFamily,
                    fontWeight = FontWeight.SemiBold
                ),
                color = docTheme.bodyTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = slot == UnifiedPaneSlot.SECONDARY) { onOpenSplitPicker() }
                    .padding(horizontal = 6.dp)
            )
            if (doc != null) {
                if (!isReaderMode) {
                    IconButton(onClick = { findBarOpen = !findBarOpen }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = "Find and replace",
                            tint = if (findBarOpen) docTheme.linkColor else docTheme.mutedTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = { showOutline = true }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Toc,
                        contentDescription = "Outline",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        isReaderMode = !isReaderMode
                        if (isReaderMode) findBarOpen = false
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        if (isReaderMode) Icons.Default.Edit else Icons.Default.Visibility,
                        contentDescription = if (isReaderMode) "Edit mode" else "Reader mode",
                        tint = if (isReaderMode) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (slot == UnifiedPaneSlot.PRIMARY) {
                    IconButton(onClick = onOpenSplitPicker, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.VerticalSplit,
                            contentDescription = "Split Screen",
                            tint = if (isSplitOpen) docTheme.linkColor else docTheme.mutedTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = { onToggleFavorite(doc.id) }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (doc.favorite) Icons.Default.Star else Icons.Default.StarOutline,
                        contentDescription = if (doc.favorite) "Remove from favorites" else "Add to favorites",
                        tint = if (doc.favorite) docTheme.linkColor else docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box {
                    IconButton(onClick = { moreMenuOpen = true }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Document options",
                            tint = docTheme.mutedTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Quick Switcher") },
                            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreMenuOpen = false; showQuickSwitcher = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Local Graph") },
                            leadingIcon = { Icon(Icons.Outlined.Hub, null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreMenuOpen = false; onOpenLocalGraph(doc.id) }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Share Markdown") },
                            leadingIcon = { Icon(Icons.Outlined.Share, null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreMenuOpen = false; onShareMarkdown(doc.id) }
                        )
                        DropdownMenuItem(
                            text = { Text("Save as Markdown") },
                            onClick = { moreMenuOpen = false; onSaveAsMarkdown(doc.id, doc.title) }
                        )
                        DropdownMenuItem(
                            text = { Text("Share PDF") },
                            leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreMenuOpen = false; onSharePdf(doc.id) }
                        )
                        DropdownMenuItem(
                            text = { Text("Save as PDF") },
                            onClick = { moreMenuOpen = false; onSaveAsPdf(doc.id, doc.title) }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Move to folder") },
                            onClick = { moreMenuOpen = false; showMoveDialog = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            onClick = { moreMenuOpen = false; onDuplicateDocument(doc.id) }
                        )
                        DropdownMenuItem(
                            text = { Text("Cover color") },
                            onClick = { moreMenuOpen = false; paletteRequest = "cover" }
                        )
                        DropdownMenuItem(
                            text = { Text("Page background") },
                            onClick = { moreMenuOpen = false; paletteRequest = "page" }
                        )
                        DropdownMenuItem(
                            text = { Text("Properties") },
                            onClick = { moreMenuOpen = false; isReaderMode = false; propertiesRequest++ }
                        )
                        DropdownMenuItem(
                            text = { Text("Autocorrect") },
                            trailingIcon = {
                                Text(
                                    text = if (autoCorrectEnabled) "On" else "Off",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (autoCorrectEnabled) docTheme.linkColor else docTheme.mutedTextColor
                                )
                            },
                            onClick = { moreMenuOpen = false; onToggleAutoCorrect() }
                        )
                        DropdownMenuItem(
                            text = { Text("Writing shortcuts") },
                            onClick = { moreMenuOpen = false; showWritingGuide = true }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Move to Trash", color = docTheme.dangerColor) },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = docTheme.dangerColor, modifier = Modifier.size(18.dp)) },
                            onClick = { moreMenuOpen = false; onTrashDocument(doc.id) }
                        )
                    }
                }
            }
            if (slot == UnifiedPaneSlot.SECONDARY) {
                IconButton(onClick = onCloseSplit, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close split",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = docTheme.hairlineBorder)

        val currentDocId = doc?.id
        val backlinks = remember(docIndex, currentDocId) {
            if (currentDocId != null) docIndex.backlinksFor(currentDocId) else emptyList()
        }
        val outgoingLinks = remember(docIndex, currentDocId) {
            if (currentDocId != null) docIndex.outgoingFor(currentDocId) else emptyList()
        }

        DocumentEditorBody(
            vm = vm,
            paletteRequest = paletteRequest,
            onPaletteHandled = { paletteRequest = null },
            helpRequest = false,
            onHelpHandled = {},
            isReaderMode = isReaderMode,
            findBarOpen = findBarOpen,
            onToggleFindBar = { if (!isReaderMode) findBarOpen = !findBarOpen },
            onCloseFindBar = { findBarOpen = false },
            propertiesRequest = propertiesRequest,
            onPropertiesRequestHandled = { propertiesRequest = 0 },
            jumpToHeadingBlockId = jumpToHeadingBlockId,
            onJumpToHeadingHandled = { jumpToHeadingBlockId = null },
            documentsById = documentsById,
            backlinks = backlinks,
            outgoingLinks = outgoingLinks,
            onOpenLinkedDoc = onOpenLinkedDocInSameSlot,
            onOpenLinkedDocInSplit = onOpenLinkedDocInSplit,
            onCreateLinkedDoc = onCreateLinkedDoc,
            onOpenQuickSwitcher = { showQuickSwitcher = true },
            onPaneFocused = {},
            autoCorrectEnabled = autoCorrectEnabled,
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
    }

    if (showOutline) {
        val headings = remember(doc?.blocks) {
            doc?.blocks.orEmpty().filter { TextEditing.headingLevel(it.kind) != null }
        }
        DocumentOutlineDialog(
            docTitle = doc?.title.orEmpty(),
            headings = headings,
            onDismiss = { showOutline = false },
            onJumpToHeading = { blockId ->
                showOutline = false
                jumpToHeadingBlockId = blockId
            }
        )
    }

    if (showQuickSwitcher) {
        DocumentQuickSwitcherDialog(
            documents = activeDocs,
            foldersById = docFoldersById,
            tagsByDocId = docIndex.tagsByDocId,
            onDismiss = { showQuickSwitcher = false },
            onOpenDocument = { id ->
                showQuickSwitcher = false
                onOpenLinkedDocInSameSlot(id)
            },
            onOpenInSplit = { id ->
                showQuickSwitcher = false
                onOpenLinkedDocInSplit(id)
            },
            onCreateDocument = { title ->
                showQuickSwitcher = false
                onCreateLinkedDoc(title) { id -> onOpenLinkedDocInSameSlot(id) }
            }
        )
    }

    if (showWritingGuide) {
        DocumentWritingGuideDialog(onDismiss = { showWritingGuide = false })
    }

    if (showMoveDialog && doc != null) {
        MoveToFolderDialog(
            dialogTitle = "Move Document",
            folders = folders,
            currentFolderId = doc.folderId,
            onDismiss = { showMoveDialog = false },
            onSelect = { folderId ->
                showMoveDialog = false
                onMoveDocument(doc.id, folderId)
            }
        )
    }
}

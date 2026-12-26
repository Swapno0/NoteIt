package com.noteit.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.parseHexColor

private const val DEFAULT_BOOKMARK = "#E45D36"

@Composable
internal fun PageBookmarkButton(
    page: PageEntity?,
    repo: NoteRepository,
    modifier: Modifier = Modifier,
    iconSize: Dp = 21.dp
) {
    var editing by remember(page?.id) { mutableStateOf(false) }
    val marked = page?.bookmarkLabel != null
    IconButton(
        enabled = page != null,
        modifier = modifier,
        onClick = {
            if (page != null) {
                if (marked) editing = true
                else repo.setBookmark(page.notebookId, page.id, "", DEFAULT_BOOKMARK)
            }
        }
    ) {
        Icon(
            if (marked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            contentDescription = if (marked) "Edit bookmark" else "Bookmark page",
            tint = if (marked) parseHexColor(page?.bookmarkColorHex ?: DEFAULT_BOOKMARK) else LocalContentColor.current,
            modifier = Modifier.size(iconSize)
        )
    }
    if (editing && page != null) BookmarkEditor(page, repo) { editing = false }
}

@Composable
internal fun BookmarkListButton(
    pages: List<PageEntity>,
    repo: NoteRepository,
    modifier: Modifier = Modifier,
    iconSize: Dp = 21.dp,
    onSelect: (Int) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = modifier) {
        Icon(Icons.Default.Bookmarks, contentDescription = "View bookmarks", modifier = Modifier.size(iconSize))
    }
    if (!open) return
    val marked = remember(pages) { pages.filter { it.bookmarkLabel != null } }
    var editingId by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Bookmarks (${marked.size})") },
        text = {
            if (marked.isEmpty()) Text("Tap the bookmark icon on a page to save it here.")
            else LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(marked, key = { it.id }) { page ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            open = false
                            onSelect(page.pageIndex)
                        }.padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Bookmark, null, tint = parseHexColor(page.bookmarkColorHex ?: DEFAULT_BOOKMARK))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            if (!page.bookmarkLabel.isNullOrBlank()) {
                                Text(page.bookmarkLabel, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Text("Page ${page.pageIndex + 1}", style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton(onClick = { editingId = page.id }) {
                            Icon(Icons.Default.Edit, "Edit bookmark")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } }
    )
    marked.firstOrNull { it.id == editingId }?.let { page ->
        BookmarkEditor(page, repo) { editingId = null }
    }
}

@Composable
private fun BookmarkEditor(page: PageEntity, repo: NoteRepository, dismiss: () -> Unit) {
    var label by remember(page.id) { mutableStateOf(page.bookmarkLabel.orEmpty()) }
    var color by remember(page.id) { mutableStateOf(page.bookmarkColorHex ?: DEFAULT_BOOKMARK) }
    var removing by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Bookmark page ${page.pageIndex + 1}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = label, onValueChange = { label = it.take(100) },
                    label = { Text("Name (optional)") }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf(DEFAULT_BOOKMARK) + CoverColorPalette.options).distinct().forEach { hex ->
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(parseHexColor(hex))
                                .border(3.dp, if (color == hex) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                                .semantics { contentDescription = "Bookmark color $hex" }
                                .clickable { color = hex }
                        )
                    }
                }
                TextButton(onClick = { removing = true }) { Text("Remove bookmark", color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = {
                repo.setBookmark(page.notebookId, page.id, label, color)
                dismiss()
            }) { Text("Save") }
        }
    )
    if (removing) ConfirmDeleteDialog(
        title = "Remove bookmark?",
        message = "Page ${page.pageIndex + 1} and its contents will be kept.",
        confirmLabel = "Remove",
        onDismiss = { removing = false },
        onConfirm = {
            repo.setBookmark(page.notebookId, page.id, null, null)
            dismiss()
        }
    )
}

package com.noteit.app.documents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.ui.theme.LocalDocumentTheme

@Composable
fun DocumentOutlineDialog(
    docTitle: String,
    headings: List<TextBlock>,
    onDismiss: () -> Unit,
    onJumpToHeading: (String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Column {
                Text(
                    "Outline",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.headingPrimaryColor
                )
                Text(
                    docTitle.ifBlank { "Untitled document" },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            if (headings.isEmpty()) {
                Text(
                    "No headings yet. Start a line with # , ## , or ### to build an outline.",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(headings, key = { it.id }) { heading ->
                        val level = TextEditing.headingLevel(heading.kind) ?: 1
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToHeading(heading.id) }
                                .padding(start = ((level - 1) * 14).dp, end = 6.dp, top = 7.dp, bottom = 7.dp)
                        ) {
                            Text(
                                text = "H$level",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = docTheme.editorFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = docTheme.linkColor,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                            Text(
                                text = heading.text.ifBlank { "Untitled heading" },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = docTheme.editorFontFamily,
                                    fontWeight = if (level == 1) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = docTheme.bodyTextColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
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

@Composable
fun DocumentQuickSwitcherDialog(
    documents: List<DocumentSummary>,
    foldersById: Map<String, DocumentFolder>,
    tagsByDocId: Map<String, List<String>>,
    onDismiss: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onOpenInSplit: (String) -> Unit,
    onCreateDocument: (String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var query by remember { mutableStateOf("") }
    val trimmed = query.trim()
    val filtered = remember(documents, foldersById, tagsByDocId, trimmed) {
        val q = trimmed.lowercase().removePrefix("#")
        documents.filterNot { it.deleted }
            .filter { doc ->
                if (q.isEmpty()) true
                else {
                    val folderName = doc.folderId?.let { foldersById[it]?.name.orEmpty() }.orEmpty().lowercase()
                    val tags = tagsByDocId[doc.id].orEmpty()
                    doc.title.lowercase().contains(q) ||
                        folderName.contains(q) ||
                        tags.any { it.contains(q) }
                }
            }
            .sortedByDescending { it.updatedAt }
    }
    val exactTitleExists = trimmed.isNotEmpty() &&
        documents.any { !it.deleted && it.title.equals(trimmed, ignoreCase = true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Text(
                "Quick Switcher",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = docTheme.chromeFontFamily,
                    fontWeight = FontWeight.SemiBold
                ),
                color = docTheme.headingPrimaryColor
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Jump to document, folder, or #tag…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (trimmed.isNotEmpty() && !exactTitleExists) {
                    Button(
                        onClick = { onCreateDocument(trimmed) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Create \"$trimmed\"",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily)
                        )
                    }
                }
                if (filtered.isEmpty()) {
                    Text(
                        "No matching documents.",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filtered, key = { it.id }) { doc ->
                            val folderName = doc.folderId?.let { foldersById[it]?.name } ?: "Documents"
                            val tags = tagsByDocId[doc.id].orEmpty().take(3)
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = docTheme.elevatedSurface.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenDocument(doc.id) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp)
                                ) {
                                    Icon(Icons.Outlined.Article, null, tint = docTheme.linkColor, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            doc.title.ifBlank { "Untitled document" },
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.bodyTextColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val meta = buildString {
                                            append(folderName)
                                            if (tags.isNotEmpty()) {
                                                append(" · ")
                                                append(tags.joinToString(" ") { "#$it" })
                                            }
                                        }
                                        Text(
                                            meta,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = docTheme.chromeFontFamily,
                                                fontSize = 10.sp
                                            ),
                                            color = docTheme.mutedTextColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onOpenInSplit(doc.id) },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Outlined.VerticalSplit,
                                            contentDescription = "Open in Split Pane",
                                            tint = docTheme.mutedTextColor,
                                            modifier = Modifier.size(16.dp)
                                        )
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

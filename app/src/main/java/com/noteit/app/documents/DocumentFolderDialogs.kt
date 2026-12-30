package com.noteit.app.documents

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import com.noteit.app.R
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.LocalDocumentTheme

val DocumentFolderSwatches = listOf(
    "#4C8BF5", "#31845B", "#D66B19", "#9062BC",
    "#C65E95", "#CA5454", "#C39511", "#64748B"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateOrEditDocumentFolderDialog(
    initialName: String = "",
    initialColorHex: String = DocumentFolderSwatches.first(),
    title: String = "New Document Folder",
    confirmLabel: String = "Create",
    onDismiss: () -> Unit,
    onConfirm: (name: String, colorHex: String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var name by remember(initialName) { mutableStateOf(initialName) }
    var colorHex by remember(initialColorHex) { mutableStateOf(initialColorHex) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.label_folder_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.label_folder_color),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    DocumentFolderSwatches.forEach { hex ->
                        val selected = colorHex.equals(hex, ignoreCase = true)
                        val swatchColor = parseHexColor(hex)
                        val swatchDesc = stringResource(R.string.cd_select_folder_color, hex)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable { colorHex = hex }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .then(
                                        if (selected) Modifier.border(2.dp, docTheme.bodyTextColor, CircleShape)
                                        else Modifier
                                    )
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = swatchDesc,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim(), colorHex) }
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
fun MoveDocumentToFolderDialog(
    dialogTitle: String,
    folders: List<DocumentFolder>,
    currentFolderId: String?,
    excludedFolderId: String? = null,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val activeMap = remember(folders) { folders.associateBy { it.id } }
    val children = remember(folders, activeMap) {
        folders.groupBy { DocumentFolderLogic.effectiveFolderId(it.parentFolderId, activeMap.keys) }
    }
    val rows = remember(children, excludedFolderId, activeMap) {
        DocumentFolderLogic.treeRows(children, expanded = null).filter { row ->
            excludedFolderId == null || (
                row.folder.id != excludedFolderId &&
                    !DocumentFolderLogic.wouldCreateCycle(excludedFolderId, row.folder.id, activeMap)
                )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Text(dialogTitle, style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily))
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                item(key = "__root__") {
                    val selected = currentFolderId == null
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) docTheme.activePillBackground else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(null) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                Icons.Outlined.Home,
                                contentDescription = null,
                                tint = if (selected) docTheme.activePillContent else docTheme.mutedTextColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "Documents (Root)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                color = if (selected) docTheme.activePillContent else docTheme.bodyTextColor,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
                items(rows, key = { it.folder.id }) { row ->
                    val selected = row.folder.id == currentFolderId
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) docTheme.activePillBackground else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(row.folder.id) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(
                                start = (10 + row.depth.coerceAtMost(6) * 16).dp,
                                end = 10.dp,
                                top = 9.dp,
                                bottom = 9.dp
                            )
                        ) {
                            Icon(
                                Icons.Default.Folder,
                                contentDescription = null,
                                tint = if (selected) docTheme.activePillContent else parseHexColor(row.folder.colorHex),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                row.folder.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                color = if (selected) docTheme.activePillContent else docTheme.bodyTextColor,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun ManageDocumentFoldersDialog(
    folders: List<DocumentFolder>,
    onDismiss: () -> Unit,
    onCreate: (parentId: String?) -> Unit,
    onEdit: (DocumentFolder) -> Unit,
    onMove: (DocumentFolder) -> Unit,
    onDelete: (DocumentFolder) -> Unit,
    onReorder: (parentId: String?, fromId: String, toId: String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val activeIds = remember(folders) { folders.mapTo(HashSet()) { it.id } }
    val children = remember(folders, activeIds) {
        folders.groupBy { DocumentFolderLogic.effectiveFolderId(it.parentFolderId, activeIds) }
    }
    val rows = remember(children) { DocumentFolderLogic.treeRows(children, expanded = null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = docTheme.editorCanvas,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Manage Document Folders",
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { onCreate(null) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "Create folder", tint = docTheme.linkColor)
                }
            }
        },
        text = {
            if (rows.isEmpty()) {
                Text(
                    "No document folders yet. Tap + to create one.",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                ) {
                    items(rows, key = { it.folder.id }) { row ->
                        val folder = row.folder
                        val parentKey = DocumentFolderLogic.effectiveFolderId(folder.parentFolderId, activeIds)
                        val siblings = children[parentKey].orEmpty()
                        val idx = siblings.indexOfFirst { it.id == folder.id }
                        var menuOpen by remember { mutableStateOf(false) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (row.depth.coerceAtMost(6) * 16).dp, top = 2.dp, bottom = 2.dp)
                        ) {
                            Icon(
                                Icons.Default.Folder,
                                contentDescription = null,
                                tint = parseHexColor(folder.colorHex),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                folder.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.bodyTextColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Box {
                                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Folder actions", modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("New subfolder") },
                                        onClick = { menuOpen = false; onCreate(folder.id) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename / Color") },
                                        onClick = { menuOpen = false; onEdit(folder) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Move") },
                                        onClick = { menuOpen = false; onMove(folder) }
                                    )
                                    if (idx > 0) {
                                        DropdownMenuItem(
                                            text = { Text("Move up") },
                                            onClick = { menuOpen = false; onReorder(parentKey, folder.id, siblings[idx - 1].id) }
                                        )
                                    }
                                    if (idx in 0 until siblings.lastIndex) {
                                        DropdownMenuItem(
                                            text = { Text("Move down") },
                                            onClick = { menuOpen = false; onReorder(parentKey, folder.id, siblings[idx + 1].id) }
                                        )
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = docTheme.dangerColor) },
                                        onClick = { menuOpen = false; onDelete(folder) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

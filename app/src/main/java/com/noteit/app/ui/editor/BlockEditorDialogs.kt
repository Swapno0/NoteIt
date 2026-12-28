package com.noteit.app.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.noteit.app.ui.components.dismissKeyboardOnOutsideTouch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.model.BlockType
import com.noteit.app.model.BlockCommand
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.ColumnItem
import com.noteit.app.model.NotionColor
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.NotionTemplates
import com.noteit.app.model.TabItem
import com.noteit.app.ui.components.parseHexColor
import java.util.UUID

private data class BlockInsertOption(
    val label: String,
    val subtitle: String,
    val type: BlockType,
    val icon: ImageVector,
    val columnCount: Int = 2
)

@Composable
fun InsertBlockAndTemplateDialog(
    onDismiss: () -> Unit,
    onInsertBlock: (type: BlockType, color: NotionColor, columnCount: Int, prefix: String?) -> Unit,
    onApplyTemplateToCurrentPage: (NotionPageTemplate) -> Unit,
    onNewPageFromTemplate: (NotionPageTemplate) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedColor by remember { mutableStateOf(NotionColor.BLUE) }

    val blockOptions = remember {
        listOf(
            BlockInsertOption("Heading 1", "Banner title & rule", BlockType.HEADER_1, Icons.Default.Title),
            BlockInsertOption("Heading 2", "Section header", BlockType.HEADER_2, Icons.Default.Title),
            BlockInsertOption("Heading 3", "Compact subhead", BlockType.HEADER_3, Icons.Default.Title),
            BlockInsertOption("Callout", "Icon & highlight box", BlockType.CALLOUT, Icons.Default.Lightbulb),
            BlockInsertOption("Quote", "Accent bar & quote", BlockType.QUOTE, Icons.Default.FormatQuote),
            BlockInsertOption("Tabs", "Interactive 3-tab card", BlockType.TABS, Icons.Default.Tab),
            BlockInsertOption("2 Columns", "Side-by-side cards", BlockType.COLUMNS, Icons.Default.ViewColumn, columnCount = 2),
            BlockInsertOption("3 Columns", "Kanban / compare board", BlockType.COLUMNS, Icons.Default.ViewColumn, columnCount = 3),
            BlockInsertOption("Toggle", "Expand / collapse note", BlockType.TOGGLE, Icons.Default.ExpandMore),
            BlockInsertOption("Color Box", "Tinted writing zone", BlockType.COLOR_SECTION, Icons.Default.Palette)
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .dismissKeyboardOnOutsideTouch()
                .fillMaxWidth(0.92f)
                .heightIn(max = 680.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Blocks & Notion Templates",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Insert Block") }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Page Templates") }
                    )
                }

                Spacer(Modifier.height(14.dp))

                if (selectedTab == 0) {
                    var shortcut by remember { mutableStateOf("") }
                    BlockShortcutField(
                        value = shortcut,
                        onValueChange = { shortcut = it.take(32) },
                        label = { Text("Type / for commands or # and a space") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    ) { command ->
                        onInsertBlock(command.type, selectedColor, command.columns, command.prefix)
                        onDismiss()
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Choose background color",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    NotionColorSwatchRow(
                        selected = selectedColor,
                        onSelect = { selectedColor = it }
                    )
                    Spacer(Modifier.height(14.dp))

                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        blockOptions.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                pair.forEach { opt ->
                                    Surface(
                                        shape = MaterialTheme.shapes.medium,
                                        color = Color(selectedColor.lightBgArgb),
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            Color(selectedColor.borderArgb)
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                onInsertBlock(opt.type, selectedColor, opt.columnCount, null)
                                                onDismiss()
                                            }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(12.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(MaterialTheme.shapes.small)
                                                    .background(Color(selectedColor.accentArgb).copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    opt.icon,
                                                    contentDescription = null,
                                                    tint = Color(selectedColor.accentArgb),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    opt.label,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = Color(0xFF0F172A),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    opt.subtitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color(0xFF475569),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NotionPageTemplate.entries.forEach { template ->
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = parseHexColor(template.paperColorHex),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        template.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F172A)
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        template.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF475569)
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                onApplyTemplateToCurrentPage(template)
                                                onDismiss()
                                            }
                                        ) {
                                            Text("Apply to Page")
                                        }
                                        Button(
                                            onClick = {
                                                onNewPageFromTemplate(template)
                                                onDismiss()
                                            }
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("New Page")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BlockEditorDialog(
    block: CanvasBlock,
    onDismiss: () -> Unit,
    onSave: (CanvasBlock) -> Unit,
    onDuplicate: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var type by remember(block.id) { mutableStateOf(block.blockType) }
    val applyCommand: (BlockCommand) -> Unit = { command ->
        if (command.prefix == null) type = command.type
    }
    var title by remember(block.id) { mutableStateOf(block.title) }
    var body by remember(block.id) { mutableStateOf(block.body) }
    var icon by remember(block.id) { mutableStateOf(block.icon) }
    var color by remember(block.id) { mutableStateOf(block.color) }
    var isExpanded by remember(block.id) { mutableStateOf(block.isExpanded) }
    var tabs by remember(block.id) { mutableStateOf(block.tabs) }
    var activeTabIndex by remember(block.id) { mutableIntStateOf(block.activeTabIndex) }
    var columns by remember(block.id) { mutableStateOf(block.columns) }
    var confirmDeleteBlock by remember(block.id) { mutableStateOf(false) }

    AlertDialog(
        modifier = Modifier.dismissKeyboardOnOutsideTouch(),
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Edit ${type.displayName}", modifier = Modifier.weight(1f))
                IconButton(onClick = { onDuplicate(block.id); onDismiss() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { confirmDeleteBlock = true }, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Background Color", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                NotionColorSwatchRow(selected = color, onSelect = { color = it })

                Text(
                    "Start a field with / for commands. Use # for headings, - for bullets or [] for tasks, followed by a space. Use **bold**, *italic* or ~~strike~~.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when (type) {
                    BlockType.CALLOUT, BlockType.HEADER_1, BlockType.HEADER_2, BlockType.HEADER_3 -> {
                        Text("Icon", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = icon.isBlank(),
                                onClick = { icon = "" },
                                label = { Text("None") }
                            )
                            NotionTemplates.quickIcons.forEach { emoji ->
                                FilterChip(
                                    selected = icon == emoji,
                                    onClick = { icon = emoji },
                                    label = { Text(emoji) }
                                )
                            }
                        }
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = body,
                            onValueChange = { body = it },
                            label = { Text(if (type == BlockType.CALLOUT) "Message" else "Subtitle (optional)") },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    BlockType.QUOTE -> {
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = body,
                            onValueChange = { body = it },
                            label = { Text("Quote text") },
                            minLines = 2,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Attribution (e.g. — Author)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    BlockType.TABS -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Tabs (${tabs.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            TextButton(
                                enabled = tabs.size < 5,
                                onClick = {
                                    tabs = tabs + TabItem(UUID.randomUUID().toString(), "")
                                }
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Add Tab")
                            }
                        }
                        tabs.forEachIndexed { idx, tab ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FilterChip(
                                            selected = activeTabIndex == idx,
                                            onClick = { activeTabIndex = idx },
                                            label = { Text("Active") }
                                        )
                                        Spacer(Modifier.weight(1f))
                                        if (tabs.size > 1) {
                                            IconButton(
                                                onClick = {
                                                    val next = tabs.toMutableList().apply { removeAt(idx) }
                                                    tabs = next
                                                    activeTabIndex = activeTabIndex.coerceIn(0, next.lastIndex)
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "Remove tab", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                    BlockShortcutField(
                                        editing = type,
                                        onCommand = applyCommand,
                                        value = tab.title,
                                        onValueChange = { v ->
                                            tabs = tabs.mapIndexed { i, t -> if (i == idx) t.copy(title = v) else t }
                                        },
                                        label = { Text("Tab Title") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    BlockShortcutField(
                                        editing = type,
                                        onCommand = applyCommand,
                                        value = tab.body,
                                        onValueChange = { v ->
                                            tabs = tabs.mapIndexed { i, t -> if (i == idx) t.copy(body = v) else t }
                                        },
                                        label = { Text("Tab Content") },
                                        minLines = 2,
                                        maxLines = 4,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    BlockType.COLUMNS -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = columns.size == 2,
                                onClick = {
                                    if (columns.size > 2) columns = columns.take(2)
                                    else if (columns.size < 2) {
                                        columns = columns + ColumnItem(UUID.randomUUID().toString(), color = NotionColor.GRAY)
                                    }
                                },
                                label = { Text("2 Columns") }
                            )
                            FilterChip(
                                selected = columns.size == 3,
                                onClick = {
                                    if (columns.size < 3) {
                                        val extra = (columns.size until 3).map {
                                            ColumnItem(UUID.randomUUID().toString(), color = NotionColor.GREEN)
                                        }
                                        columns = columns + extra
                                    }
                                },
                                label = { Text("3 Columns") }
                            )
                        }
                        columns.forEachIndexed { idx, col ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = Color(col.color.lightBgArgb),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(col.color.borderArgb)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "Column ${idx + 1} Color",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF334155),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    NotionColorSwatchRow(
                                        selected = col.color,
                                        onSelect = { newColor ->
                                            columns = columns.mapIndexed { i, c ->
                                                if (i == idx) c.copy(color = newColor) else c
                                            }
                                        }
                                    )
                                    BlockShortcutField(
                                        editing = type,
                                        onCommand = applyCommand,
                                        value = col.header,
                                        onValueChange = { v ->
                                            columns = columns.mapIndexed { i, c -> if (i == idx) c.copy(header = v) else c }
                                        },
                                        label = { Text("Header") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    BlockShortcutField(
                                        editing = type,
                                        onCommand = applyCommand,
                                        value = col.body,
                                        onValueChange = { v ->
                                            columns = columns.mapIndexed { i, c -> if (i == idx) c.copy(body = v) else c }
                                        },
                                        label = { Text("Notes") },
                                        minLines = 2,
                                        maxLines = 4,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    BlockType.TOGGLE -> {
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Toggle Header") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = body,
                            onValueChange = { body = it },
                            label = { Text("Hidden Content") },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Expanded", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            Switch(checked = isExpanded, onCheckedChange = { isExpanded = it })
                        }
                    }

                    BlockType.COLOR_SECTION -> {
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Label (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        BlockShortcutField(
                            editing = type,
                            onCommand = applyCommand,
                            value = body,
                            onValueChange = { body = it },
                            label = { Text("Text (optional)") },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    block.copy(
                        blockType = type,
                        height = if (type == block.blockType) block.height else
                            maxOf(block.height, NotionTemplates.createSingleBlock(type).height),
                        title = title,
                        body = body,
                        icon = icon,
                        color = color,
                        isExpanded = isExpanded,
                        tabs = tabs,
                        activeTabIndex = activeTabIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)),
                        columns = columns
                    )
                )
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (confirmDeleteBlock) {
        ConfirmDeleteDialog(
            title = "Delete Block?",
            message = "Delete this ${type.displayName} block?",
            onConfirm = {
                confirmDeleteBlock = false
                onDelete(block.id)
                onDismiss()
            },
            onDismiss = { confirmDeleteBlock = false }
        )
    }
}

@Composable
fun NotionColorSwatchRow(
    selected: NotionColor,
    onSelect: (NotionColor) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        NotionColor.entries.forEach { nc ->
            val isSel = nc == selected
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(nc.lightBgArgb))
                    .border(
                        width = if (isSel) 2.5.dp else 1.5.dp,
                        color = if (isSel) Color(nc.accentArgb) else Color(nc.borderArgb),
                        shape = CircleShape
                    )
                    .clickable { onSelect(nc) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isSel) 11.dp else 7.dp)
                        .clip(CircleShape)
                        .background(Color(nc.accentArgb))
                )
            }
        }
    }
}

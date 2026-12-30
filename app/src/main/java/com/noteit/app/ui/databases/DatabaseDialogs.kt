package com.noteit.app.ui.databases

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noteit.app.model.CellValue
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.model.DatabaseFactory
import com.noteit.app.model.DatabaseFilterRule
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseSortRule
import com.noteit.app.model.DatabaseStarterTemplate
import com.noteit.app.model.DatabaseViewLayout
import com.noteit.app.model.DateGroupGranularity
import com.noteit.app.model.FilterOperator
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RowModel
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.StatusGroup
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.planner.DueCountdownPill
import com.noteit.app.ui.planner.NotionPill
import com.noteit.app.ui.planner.showAndroidDatePicker
import com.noteit.app.ui.planner.showAndroidTimePicker
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateDatabaseDialog(
    dialogTitle: String = "New Database",
    initialName: String = "",
    initialIcon: String = "📋",
    initialColor: String = "#4F46E5",
    showTemplates: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (name: String, icon: String, colorHex: String, template: DatabaseStarterTemplate) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var icon by remember { mutableStateOf(initialIcon) }
    var colorHex by remember { mutableStateOf(initialColor) }
    var selectedTemplate by remember { mutableStateOf(DatabaseStarterTemplate.BLANK) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Database name") },
                    placeholder = { Text("e.g. Daily Tasks, Long Term Goals") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Icon", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DatabaseFactory.quickEmojis.forEach { emoji ->
                        val selected = emoji == icon
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .size(38.dp)
                                .border(
                                    width = if (selected) 2.dp else 0.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    shape = MaterialTheme.shapes.small
                                )
                                .clickable { icon = emoji }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(emoji, fontSize = 18.sp)
                            }
                        }
                    }
                }

                Text("Color", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CoverColorPalette.options.forEach { hex ->
                        val selected = hex == colorHex
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { colorHex = hex }
                        )
                    }
                }

                if (showTemplates) {
                    Text("Start with", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DatabaseStarterTemplate.entries.forEach { tpl ->
                            val selected = tpl == selectedTemplate
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedTemplate = tpl }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        tpl.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        tpl.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                onClick = { onConfirm(name.trim().ifEmpty { "Untitled Database" }, icon, colorHex, selectedTemplate) }
            ) {
                Text(if (showTemplates) "Create" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RowDetailDialog(
    row: RowModel,
    schema: DatabaseSchema,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    headerSubtitle: String? = null,
    onOpenDatabase: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (title: String, props: Map<String, CellValue>) -> Unit,
    onDelete: () -> Unit,
    onSaveAndOpenNotebook: (title: String, props: Map<String, CellValue>, propertyId: String) -> Unit,
    onUnlinkNotebook: (propertyId: String) -> Unit,
    onAddOption: (propertyId: String, option: PropertyOption) -> Unit
) {
    val context = LocalContext.current
    var title by remember(row.id) { mutableStateOf(row.title) }
    var props by remember(row.id) { mutableStateOf(row.props) }
    var newOptionForPropId by remember { mutableStateOf<String?>(null) }
    var newOptionText by remember { mutableStateOf("") }
    var deleted by remember(row.id) { mutableStateOf(false) }
    var confirmDeleteRow by remember(row.id) { mutableStateOf(false) }
    var confirmUnlinkProp by remember(row.id) { mutableStateOf<DatabaseProperty?>(null) }

    Dialog(
        onDismissRequest = {
            if (!deleted) {
                onSave(title, props)
            }
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 720.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                if (!headerSubtitle.isNullOrBlank()) {
                    Text(
                        headerSubtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { confirmDeleteRow = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete row", tint = MaterialTheme.colorScheme.error)
                    }
                    IconButton(onClick = {
                        onSave(title, props)
                        onDismiss()
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    schema.properties.filter { it.type != PropertyType.TITLE }.forEach { prop ->
                        val cell = props[prop.id]
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                prop.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold
                            )
                            when (prop.type) {
                                PropertyType.TEXT -> {
                                    OutlinedTextField(
                                        value = cell?.text.orEmpty(),
                                        onValueChange = { t ->
                                            props = props + (prop.id to (cell?.copy(text = t) ?: CellValue(text = t)))
                                        },
                                        placeholder = { Text("Empty") },
                                        shape = MaterialTheme.shapes.medium,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                PropertyType.NUMBER -> {
                                    var numStr by remember(row.id, prop.id) {
                                        mutableStateOf(cell?.number?.let { PlannerEngine.formatNumber(it) }.orEmpty())
                                    }
                                    var numError by remember(row.id, prop.id) { mutableStateOf(false) }
                                    OutlinedTextField(
                                        value = numStr,
                                        onValueChange = { raw ->
                                            numStr = raw
                                            val normalized = raw.trim().replace(',', '.')
                                            if (normalized.isEmpty()) {
                                                numError = false
                                                props = props - prop.id
                                            } else {
                                                val parsed = normalized.toDoubleOrNull()
                                                if (parsed != null && parsed.isFinite()) {
                                                    numError = false
                                                    props = props + (prop.id to CellValue(number = parsed))
                                                } else {
                                                    numError = true
                                                }
                                            }
                                        },
                                        isError = numError,
                                        supportingText = if (numError) {
                                            { Text("Enter a valid number") }
                                        } else null,
                                        placeholder = { Text("0") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        shape = MaterialTheme.shapes.medium,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                PropertyType.CHECKBOX -> {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = cell?.checkbox == true,
                                            onCheckedChange = { checked ->
                                                props = props + (prop.id to CellValue(checkbox = checked))
                                            }
                                        )
                                        Text(if (cell?.checkbox == true) "Checked" else "Unchecked")
                                    }
                                }

                                PropertyType.SELECT, PropertyType.STATUS -> {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        prop.options.forEach { opt ->
                                            val selected = cell?.optionId == opt.id
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    props = if (selected && prop.type == PropertyType.SELECT) {
                                                        props - prop.id
                                                    } else {
                                                        props + (prop.id to CellValue(optionId = opt.id))
                                                    }
                                                },
                                                label = { Text(opt.name) }
                                            )
                                        }
                                        FilterChip(
                                            selected = false,
                                            onClick = {
                                                newOptionForPropId = prop.id
                                                newOptionText = ""
                                            },
                                            label = { Text("+ Option") }
                                        )
                                    }
                                }

                                PropertyType.MULTI_SELECT -> {
                                    val selectedIds = cell?.optionIds.orEmpty()
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        prop.options.forEach { opt ->
                                            val selected = opt.id in selectedIds
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    val next = if (selected) selectedIds - opt.id else selectedIds + opt.id
                                                    props = props + (prop.id to CellValue(optionIds = next))
                                                },
                                                label = { Text(opt.name) }
                                            )
                                        }
                                        FilterChip(
                                            selected = false,
                                            onClick = {
                                                newOptionForPropId = prop.id
                                                newOptionText = ""
                                            },
                                            label = { Text("+ Tag") }
                                        )
                                    }
                                }

                                PropertyType.DATE -> {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        OutlinedButton(onClick = {
                                            showAndroidDatePicker(context, cell?.dateEpochDay) { day ->
                                                val prev = cell ?: CellValue()
                                                val nextEnd = prev.endDateEpochDay?.takeIf { it >= day }
                                                props = props + (prop.id to prev.copy(dateEpochDay = day, endDateEpochDay = nextEnd))
                                            }
                                        }) {
                                            Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(cell?.dateEpochDay?.let { PlannerEngine.formatEpochDay(it) } ?: "Set Date")
                                        }
                                        if (cell?.dateEpochDay != null) {
                                            OutlinedButton(onClick = {
                                                showAndroidTimePicker(context, cell.startTimeMinutes) { mins ->
                                                    props = props + (prop.id to cell.copy(startTimeMinutes = mins))
                                                }
                                            }) {
                                                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(cell.startTimeMinutes?.let { PlannerEngine.formatTimeMinutes(it) } ?: "Add Time")
                                            }
                                            if (cell.startTimeMinutes != null) {
                                                OutlinedButton(onClick = {
                                                    showAndroidTimePicker(context, cell.endTimeMinutes ?: (cell.startTimeMinutes + 60)) { mins ->
                                                        props = props + (prop.id to cell.copy(endTimeMinutes = mins))
                                                    }
                                                }) {
                                                    Text(cell.endTimeMinutes?.let { "→ ${PlannerEngine.formatTimeMinutes(it)}" } ?: "End Time")
                                                }
                                            }
                                            OutlinedButton(onClick = {
                                                showAndroidDatePicker(context, cell.endDateEpochDay ?: cell.dateEpochDay) { endDay ->
                                                    val safeEnd = maxOf(cell.dateEpochDay, endDay)
                                                    props = props + (prop.id to cell.copy(endDateEpochDay = safeEnd))
                                                }
                                            }) {
                                                Text(cell.endDateEpochDay?.let { "Until ${PlannerEngine.formatEpochDay(it, false)}" } ?: "End Date")
                                            }
                                            TextButton(onClick = { props = props - prop.id }) {
                                                Text("Clear")
                                            }
                                        }
                                    }
                                }

                                PropertyType.DUE_COUNTDOWN -> {
                                    val tempRow = row.copy(title = title, props = props)
                                    val targetDay = PlannerEngine.resolveTargetDateEpochDay(tempRow, prop, schema)
                                    DueCountdownPill(PlannerEngine.computeDueCountdown(targetDay, todayEpochDay))
                                }

                                PropertyType.NOTEBOOK -> {
                                    val nbId = cell?.notebookId
                                    val meta = nbId?.let { notebookMap[it] }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                onSaveAndOpenNotebook(title, props, prop.id)
                                            }
                                        ) {
                                            Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                if (meta != null) "Open \"${meta.title}\" (${meta.pageCount}p)"
                                                else "Create & Write Notebook"
                                            )
                                        }
                                        if (nbId != null) {
                                            IconButton(onClick = { confirmUnlinkProp = prop }) {
                                                Icon(Icons.Default.LinkOff, contentDescription = "Unlink notebook")
                                            }
                                        }
                                    }
                                }

                                PropertyType.TITLE -> Unit
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onOpenDatabase != null) {
                        TextButton(onClick = {
                            onSave(title, props)
                            onDismiss()
                            onOpenDatabase()
                        }) {
                            Text("Open DB")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        onSave(title, props)
                        onDismiss()
                    }) {
                        Text("Save")
                    }
                }
            }
        }
    }

    newOptionForPropId?.let { targetPropId ->
        AlertDialog(
            onDismissRequest = { newOptionForPropId = null },
            title = { Text("Add Option") },
            text = {
                OutlinedTextField(
                    value = newOptionText,
                    onValueChange = { newOptionText = it },
                    label = { Text("Option name") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newOptionText.isNotBlank(),
                    onClick = {
                        val prop = schema.properties.firstOrNull { it.id == targetPropId }
                        val palette = NotionColor.entries.filter { it != NotionColor.DEFAULT }
                        val color = palette[(prop?.options?.size ?: 0) % palette.size]
                        val newOpt = PropertyOption(
                            id = "opt-${UUID.randomUUID()}",
                            name = newOptionText.trim(),
                            color = color,
                            statusGroup = StatusGroup.TO_DO
                        )
                        onAddOption(targetPropId, newOpt)
                        if (prop?.type == PropertyType.MULTI_SELECT) {
                            val cur = props[targetPropId]?.optionIds.orEmpty()
                            props = props + (targetPropId to CellValue(optionIds = cur + newOpt.id))
                        } else {
                            props = props + (targetPropId to CellValue(optionId = newOpt.id))
                        }
                        newOptionForPropId = null
                    }
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { newOptionForPropId = null }) { Text("Cancel") } }
        )
    }

    if (confirmDeleteRow) {
        ConfirmDeleteDialog(
            title = "Delete Entry?",
            message = "Delete \"${title.ifBlank { "Untitled" }}\"? This entry and its linked database data will be deleted.",
            onConfirm = {
                confirmDeleteRow = false
                deleted = true
                onDelete()
                onDismiss()
            },
            onDismiss = { confirmDeleteRow = false }
        )
    }

    confirmUnlinkProp?.let { prop ->
        ConfirmDeleteDialog(
            title = "Unlink Notebook?",
            message = "Unlink the notebook from \"${prop.name}\"?",
            confirmLabel = "Unlink",
            onConfirm = {
                props = props - prop.id
                onUnlinkNotebook(prop.id)
                confirmUnlinkProp = null
            },
            onDismiss = { confirmUnlinkProp = null }
        )
    }
}

@Composable
fun PropertyManagerDialog(
    schema: DatabaseSchema,
    onDismiss: () -> Unit,
    onAddProperty: (DatabaseProperty) -> Unit,
    onUpdateProperty: (DatabaseProperty) -> Unit,
    onDeleteProperty: (String) -> Unit,
    onMoveProperty: (String, Int) -> Unit
) {
    var editingProperty by remember { mutableStateOf<DatabaseProperty?>(null) }
    var showAddNew by remember { mutableStateOf(false) }
    var confirmDeleteProp by remember { mutableStateOf<DatabaseProperty?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 680.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Properties", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
                }
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    schema.properties.forEachIndexed { idx, prop ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(prop.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(prop.type.displayName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(enabled = idx > 0, onClick = { onMoveProperty(prop.id, -1) }) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                                }
                                IconButton(enabled = idx < schema.properties.lastIndex, onClick = { onMoveProperty(prop.id, 1) }) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { editingProperty = prop }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit property", modifier = Modifier.size(18.dp))
                                }
                                if (prop.type != PropertyType.TITLE) {
                                    IconButton(onClick = { confirmDeleteProp = prop }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete property", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { showAddNew = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add Property")
                }
            }
        }
    }

    if (showAddNew) {
        PropertyEditorDialog(
            initial = null,
            dateProperties = schema.properties.filter { it.type == PropertyType.DATE },
            onDismiss = { showAddNew = false },
            onSave = { prop ->
                onAddProperty(prop)
                showAddNew = false
            }
        )
    }

    editingProperty?.let { target ->
        PropertyEditorDialog(
            initial = target,
            dateProperties = schema.properties.filter { it.type == PropertyType.DATE },
            onDismiss = { editingProperty = null },
            onSave = { prop ->
                onUpdateProperty(prop)
                editingProperty = null
            }
        )
    }

    confirmDeleteProp?.let { prop ->
        ConfirmDeleteDialog(
            title = "Delete Property?",
            message = "Delete property \"${prop.name}\"? Values stored in this column across all entries will be removed.",
            onConfirm = {
                onDeleteProperty(prop.id)
                confirmDeleteProp = null
            },
            onDismiss = { confirmDeleteProp = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PropertyEditorDialog(
    initial: DatabaseProperty?,
    dateProperties: List<DatabaseProperty>,
    onDismiss: () -> Unit,
    onSave: (DatabaseProperty) -> Unit
) {
    val isNew = initial == null
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var type by remember(initial) { mutableStateOf(initial?.type ?: PropertyType.TEXT) }
    var options by remember(initial) {
        mutableStateOf(
            initial?.options ?: if (type == PropertyType.STATUS) DatabaseFactory.defaultStatusOptions() else emptyList()
        )
    }
    var targetDateId by remember(initial) { mutableStateOf(initial?.targetDatePropertyId ?: dateProperties.firstOrNull()?.id) }
    var newOptName by remember { mutableStateOf("") }
    var newOptColor by remember { mutableStateOf(NotionColor.BLUE) }
    var newOptGroup by remember { mutableStateOf(StatusGroup.TO_DO) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add Property" else "Edit Property") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Property name") },
                    placeholder = { Text(type.displayName) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isNew) {
                    Text("Type", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PropertyType.entries.filter { it != PropertyType.TITLE }.forEach { pt ->
                            FilterChip(
                                selected = type == pt,
                                onClick = {
                                    type = pt
                                    if (pt == PropertyType.STATUS && options.isEmpty()) {
                                        options = DatabaseFactory.defaultStatusOptions()
                                    }
                                    if (name.isBlank()) name = pt.displayName
                                },
                                label = { Text(pt.displayName) }
                            )
                        }
                    }
                }
                if (type == PropertyType.DUE_COUNTDOWN) {
                    Text("Countdown target Date property", style = MaterialTheme.typography.labelMedium)
                    if (dateProperties.isEmpty()) {
                        Text(
                            "Add a Date property first so Due can calculate days remaining.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            dateProperties.forEach { dp ->
                                FilterChip(
                                    selected = targetDateId == dp.id,
                                    onClick = { targetDateId = dp.id },
                                    label = { Text(dp.name) }
                                )
                            }
                        }
                    }
                }
                if (type == PropertyType.SELECT || type == PropertyType.MULTI_SELECT || type == PropertyType.STATUS) {
                    Text("Options", style = MaterialTheme.typography.labelMedium)
                    options.forEach { opt ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            NotionPill(text = opt.name, notionColor = opt.color)
                            if (type == PropertyType.STATUS) {
                                Text(opt.statusGroup.displayName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { options = options.filterNot { it.id == opt.id } }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Remove option", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = newOptName,
                            onValueChange = { newOptName = it },
                            placeholder = { Text("New option…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            enabled = newOptName.isNotBlank(),
                            onClick = {
                                options = options + PropertyOption(
                                    id = "opt-${UUID.randomUUID()}",
                                    name = newOptName.trim(),
                                    color = newOptColor,
                                    statusGroup = newOptGroup
                                )
                                newOptName = ""
                            }
                        ) { Text("Add") }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        NotionColor.entries.forEach { c ->
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(c.accentArgb))
                                    .border(if (c == newOptColor) 2.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    .clickable { newOptColor = c }
                            )
                        }
                    }
                    if (type == PropertyType.STATUS) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusGroup.entries.forEach { g ->
                                FilterChip(
                                    selected = newOptGroup == g,
                                    onClick = { newOptGroup = g },
                                    label = { Text(g.displayName) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val finalProp = DatabaseProperty(
                    id = initial?.id ?: "prop-${UUID.randomUUID()}",
                    name = name.trim().ifEmpty { type.displayName },
                    type = type,
                    options = options,
                    targetDatePropertyId = targetDateId,
                    sortOrder = initial?.sortOrder ?: 0
                )
                onSave(finalProp)
            }) { Text(if (isNew) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupEditorDialog(
    schema: DatabaseSchema,
    activeView: SavedDatabaseView,
    onDismiss: () -> Unit,
    onApply: (groupById: String?, dateGranularity: DateGroupGranularity, subGroupById: String?, hideEmpty: Boolean) -> Unit
) {
    var groupById by remember(activeView) { mutableStateOf(activeView.groupByPropertyId) }
    var granularity by remember(activeView) { mutableStateOf(activeView.dateGroupGranularity) }
    var subGroupById by remember(activeView) { mutableStateOf(activeView.subGroupByPropertyId) }
    var hideEmpty by remember(activeView) { mutableStateOf(activeView.hideEmptyGroups) }

    val selectedProp = schema.properties.firstOrNull { it.id == groupById }
    val groupableProps = schema.properties.filter { it.type != PropertyType.TITLE }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Group Rows") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Group by", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = groupById == null,
                        onClick = { groupById = null },
                        label = { Text("None") }
                    )
                    groupableProps.forEach { prop ->
                        FilterChip(
                            selected = groupById == prop.id,
                            onClick = { groupById = prop.id },
                            label = { Text(prop.name) }
                        )
                    }
                }
                if (selectedProp?.type == PropertyType.DATE || selectedProp?.type == PropertyType.DUE_COUNTDOWN) {
                    Text("Date grouping", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DateGroupGranularity.entries.forEach { g ->
                            FilterChip(
                                selected = granularity == g,
                                onClick = { granularity = g },
                                label = { Text(g.displayName) }
                            )
                        }
                    }
                }
                if (activeView.layout == DatabaseViewLayout.BOARD && groupById != null) {
                    Text("Board sub-group by", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = subGroupById == null,
                            onClick = { subGroupById = null },
                            label = { Text("None") }
                        )
                        groupableProps.filter { it.id != groupById }.forEach { prop ->
                            FilterChip(
                                selected = subGroupById == prop.id,
                                onClick = { subGroupById = prop.id },
                                label = { Text(prop.name) }
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Hide empty groups", modifier = Modifier.weight(1f))
                    Switch(checked = hideEmpty, onCheckedChange = { hideEmpty = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onApply(groupById, granularity, subGroupById, hideEmpty)
                onDismiss()
            }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private data class EditableFilterEntry(
    val key: String = UUID.randomUUID().toString(),
    val rule: DatabaseFilterRule
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterEditorDialog(
    schema: DatabaseSchema,
    initialFilters: List<DatabaseFilterRule>,
    onDismiss: () -> Unit,
    onApply: (List<DatabaseFilterRule>) -> Unit
) {
    val context = LocalContext.current
    var entries by remember(initialFilters) {
        mutableStateOf(initialFilters.map { EditableFilterEntry(rule = it) })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filters") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (entries.isEmpty()) {
                    Text("No active filters.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                entries.forEachIndexed { idx, entry ->
                    val rule = entry.rule
                    val prop = schema.properties.firstOrNull { it.id == rule.propertyId } ?: schema.properties.firstOrNull()
                    if (prop != null) {
                        key(entry.key) {
                            var propMenu by remember { mutableStateOf(false) }
                            var opMenu by remember { mutableStateOf(false) }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box {
                                            FilterChip(selected = true, onClick = { propMenu = true }, label = { Text(prop.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                                            DropdownMenu(expanded = propMenu, onDismissRequest = { propMenu = false }) {
                                                schema.properties.forEach { p ->
                                                    DropdownMenuItem(text = { Text(p.name) }, onClick = {
                                                        val ops = operatorsFor(p.type)
                                                        entries = entries.toMutableList().also {
                                                            it[idx] = entry.copy(rule = rule.copy(propertyId = p.id, operator = ops.first(), value = "", values = emptyList(), numberValue = null, dateEpochDay = null))
                                                        }
                                                        propMenu = false
                                                    })
                                                }
                                            }
                                        }
                                        Box {
                                            FilterChip(selected = false, onClick = { opMenu = true }, label = { Text(rule.operator.displayName) })
                                            DropdownMenu(expanded = opMenu, onDismissRequest = { opMenu = false }) {
                                                operatorsFor(prop.type).forEach { op ->
                                                    DropdownMenuItem(text = { Text(op.displayName) }, onClick = {
                                                        entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(operator = op)) }
                                                        opMenu = false
                                                    })
                                                }
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        IconButton(onClick = { entries = entries.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Remove filter", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    val needsValue = rule.operator !in setOf(
                                        FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY,
                                        FilterOperator.IS_CHECKED, FilterOperator.IS_UNCHECKED,
                                        FilterOperator.DATE_IS_TODAY, FilterOperator.DATE_IS_TOMORROW,
                                        FilterOperator.DATE_IS_PAST, FilterOperator.DATE_IS_THIS_WEEK, FilterOperator.DATE_IS_THIS_MONTH
                                    )
                                    if (needsValue) {
                                        when {
                                            rule.operator == FilterOperator.STATUS_GROUP_IS || rule.operator == FilterOperator.STATUS_GROUP_IS_NOT -> {
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    StatusGroup.entries.forEach { g ->
                                                        val sel = rule.value == g.name || g.name in rule.values
                                                        FilterChip(selected = sel, onClick = {
                                                            entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(value = g.name, values = listOf(g.name))) }
                                                        }, label = { Text(g.displayName) })
                                                    }
                                                }
                                            }
                                            prop.type == PropertyType.SELECT || prop.type == PropertyType.MULTI_SELECT || prop.type == PropertyType.STATUS -> {
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    prop.options.forEach { opt ->
                                                        val sel = opt.id == rule.value || opt.id in rule.values
                                                        FilterChip(selected = sel, onClick = {
                                                            val next = if (sel) rule.values - opt.id else rule.values + opt.id
                                                            entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(value = next.firstOrNull().orEmpty(), values = next)) }
                                                        }, label = { Text(opt.name) })
                                                    }
                                                }
                                            }
                                            prop.type == PropertyType.NUMBER -> {
                                                var numStr by remember(entry.key, rule.propertyId) {
                                                    mutableStateOf(rule.numberValue?.let { PlannerEngine.formatNumber(it) }.orEmpty())
                                                }
                                                var numError by remember(entry.key, rule.propertyId) { mutableStateOf(false) }
                                                OutlinedTextField(
                                                    value = numStr,
                                                    onValueChange = { raw ->
                                                        numStr = raw
                                                        val normalized = raw.trim().replace(',', '.')
                                                        if (normalized.isEmpty()) {
                                                            numError = false
                                                            entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(numberValue = null)) }
                                                        } else {
                                                            val parsed = normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
                                                            if (parsed != null) {
                                                                numError = false
                                                                entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(numberValue = parsed)) }
                                                            } else {
                                                                numError = true
                                                            }
                                                        }
                                                    },
                                                    isError = numError,
                                                    supportingText = if (numError) {
                                                        { Text("Enter a valid number") }
                                                    } else null,
                                                    singleLine = true,
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                    placeholder = { Text("Value") },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            prop.type == PropertyType.DATE -> {
                                                OutlinedButton(onClick = {
                                                    showAndroidDatePicker(context, rule.dateEpochDay) { day ->
                                                        entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(dateEpochDay = day)) }
                                                    }
                                                }) {
                                                    Text(rule.dateEpochDay?.let { PlannerEngine.formatEpochDay(it) } ?: "Pick Date")
                                                }
                                            }
                                            else -> {
                                                OutlinedTextField(
                                                    value = rule.value,
                                                    onValueChange = { v ->
                                                        entries = entries.toMutableList().also { it[idx] = entry.copy(rule = rule.copy(value = v)) }
                                                    },
                                                    singleLine = true,
                                                    placeholder = { Text("Text…") },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        val first = schema.properties.firstOrNull() ?: return@OutlinedButton
                        entries = entries + EditableFilterEntry(
                            rule = DatabaseFilterRule(
                                propertyId = first.id,
                                operator = operatorsFor(first.type).first()
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add Filter Rule")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onApply(entries.map { it.rule })
                onDismiss()
            }) { Text("Apply") }
        },
        dismissButton = {
            Row {
                if (entries.isNotEmpty()) {
                    TextButton(onClick = { entries = emptyList() }) { Text("Clear all") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

private fun operatorsFor(type: PropertyType): List<FilterOperator> = when (type) {
    PropertyType.TITLE, PropertyType.TEXT -> listOf(
        FilterOperator.CONTAINS, FilterOperator.DOES_NOT_CONTAIN, FilterOperator.IS, FilterOperator.IS_NOT, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY
    )
    PropertyType.NUMBER -> listOf(
        FilterOperator.EQ, FilterOperator.NEQ, FilterOperator.GT, FilterOperator.GTE, FilterOperator.LT, FilterOperator.LTE, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY
    )
    PropertyType.SELECT -> listOf(
        FilterOperator.IS, FilterOperator.IS_NOT, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY
    )
    PropertyType.STATUS -> listOf(
        FilterOperator.STATUS_GROUP_IS_NOT, FilterOperator.STATUS_GROUP_IS, FilterOperator.IS, FilterOperator.IS_NOT
    )
    PropertyType.MULTI_SELECT -> listOf(
        FilterOperator.CONTAINS, FilterOperator.DOES_NOT_CONTAIN, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY
    )
    PropertyType.CHECKBOX -> listOf(
        FilterOperator.IS_UNCHECKED, FilterOperator.IS_CHECKED
    )
    PropertyType.DATE -> listOf(
        FilterOperator.DATE_IS_TODAY, FilterOperator.DATE_IS_TOMORROW, FilterOperator.DATE_IS_PAST,
        FilterOperator.DATE_IS_THIS_WEEK, FilterOperator.DATE_IS_THIS_MONTH,
        FilterOperator.DATE_BEFORE, FilterOperator.DATE_AFTER, FilterOperator.IS, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY
    )
    PropertyType.DUE_COUNTDOWN -> listOf(
        FilterOperator.CONTAINS, FilterOperator.IS_EMPTY, FilterOperator.IS_NOT_EMPTY, FilterOperator.DATE_IS_PAST, FilterOperator.DATE_IS_TODAY
    )
    PropertyType.NOTEBOOK -> listOf(
        FilterOperator.IS_NOT_EMPTY, FilterOperator.IS_EMPTY
    )
}

@Composable
fun SortEditorDialog(
    schema: DatabaseSchema,
    initialSorts: List<DatabaseSortRule>,
    onDismiss: () -> Unit,
    onApply: (List<DatabaseSortRule>) -> Unit
) {
    var sorts by remember(initialSorts) { mutableStateOf(initialSorts) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sort") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (sorts.isEmpty()) {
                    Text("Default manual order.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                sorts.forEachIndexed { idx, rule ->
                    val prop = schema.properties.firstOrNull { it.id == rule.propertyId }
                    var propMenu by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(modifier = Modifier.weight(1f)) {
                            FilterChip(selected = true, onClick = { propMenu = true }, label = { Text(prop?.name ?: "Property") })
                            DropdownMenu(expanded = propMenu, onDismissRequest = { propMenu = false }) {
                                schema.properties.forEach { p ->
                                    DropdownMenuItem(text = { Text(p.name) }, onClick = {
                                        sorts = sorts.toMutableList().also { it[idx] = rule.copy(propertyId = p.id) }
                                        propMenu = false
                                    })
                                }
                            }
                        }
                        FilterChip(
                            selected = false,
                            onClick = { sorts = sorts.toMutableList().also { it[idx] = rule.copy(ascending = !rule.ascending) } },
                            label = { Text(if (rule.ascending) "Asc" else "Desc") }
                        )
                        IconButton(onClick = { sorts = sorts.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove sort", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        val first = schema.properties.firstOrNull() ?: return@OutlinedButton
                        sorts = sorts + DatabaseSortRule(first.id, ascending = true)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add Sort")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onApply(sorts)
                onDismiss()
            }) { Text("Apply") }
        },
        dismissButton = {
            Row {
                if (sorts.isNotEmpty()) TextButton(onClick = { sorts = emptyList() }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddViewDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, layout: DatabaseViewLayout) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var layout by remember { mutableStateOf(DatabaseViewLayout.TABLE) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New View") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("View name") },
                    placeholder = { Text(layout.displayName) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DatabaseViewLayout.entries.forEach { l ->
                        FilterChip(
                            selected = layout == l,
                            onClick = { layout = l },
                            label = { Text(l.displayName) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onCreate(name.trim().ifEmpty { layout.displayName }, layout)
                onDismiss()
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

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
                                            if (raw.isBlank()) {
                                                numError = false
                                                props = props - prop.id
                                            } else {
                                                val parsed = parseDatabaseNumberInput(raw)
                                                if (parsed != null) {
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

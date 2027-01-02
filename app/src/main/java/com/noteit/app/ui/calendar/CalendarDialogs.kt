package com.noteit.app.ui.calendar

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.heightIn
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.repository.DeviceCalendarEvent
import com.noteit.app.data.repository.DeviceCalendarInfo
import com.noteit.app.model.CellValue
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.RowModel
import com.noteit.app.model.StatusGroup
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.databases.RowDetailDialog
import com.noteit.app.ui.planner.DueCountdownPill
import com.noteit.app.ui.planner.showAndroidDatePicker
import com.noteit.app.ui.planner.showAndroidTimePicker
import java.util.UUID
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalendarEventEditorDialog(
    initial: CalendarEventEntity?,
    occurrenceEpochDay: Long? = null,
    defaultEpochDay: Long,
    writableGoogleCalendars: List<DeviceCalendarInfo> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (
        title: String,
        description: String,
        location: String,
        colorHex: String,
        startEpochDay: Long,
        endEpochDay: Long,
        startTimeMinutes: Int?,
        endTimeMinutes: Int?,
        isAllDay: Boolean,
        recurrenceRule: RecurrenceRule
    ) -> Unit,
    onSaveToGoogleCalendar: ((
        calendarId: Long,
        title: String,
        description: String,
        location: String,
        startEpochDay: Long,
        endEpochDay: Long,
        startTimeMinutes: Int?,
        endTimeMinutes: Int?,
        isAllDay: Boolean,
        recurrenceRule: RecurrenceRule
    ) -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val initialSpec = remember(initial) { RecurrenceSpec.parse(initial?.recurrenceRule) }
    var title by remember(initial) { mutableStateOf(initial?.title.orEmpty()) }
    var description by remember(initial) { mutableStateOf(initial?.description.orEmpty()) }
    var location by remember(initial) { mutableStateOf(initial?.location.orEmpty()) }
    var colorHex by remember(initial) { mutableStateOf(initial?.colorHex ?: "#4F46E5") }
    var startDay by remember(initial) { mutableStateOf(initial?.startDateEpochDay ?: defaultEpochDay) }
    var endDay by remember(initial) { mutableStateOf(initial?.endDateEpochDay ?: defaultEpochDay) }
    var isAllDay by remember(initial) { mutableStateOf(initial?.isAllDay ?: true) }
    var startMin by remember(initial) { mutableStateOf(initial?.startTimeMinutes ?: 9 * 60) }
    var endMin by remember(initial) { mutableStateOf(initial?.endTimeMinutes ?: 10 * 60) }
    var targetGoogleCalendarId by remember(initial) { mutableStateOf<Long?>(null) }
    var recurrence by remember(initial) { mutableStateOf(initialSpec.rule) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(if (initial == null) "New Event" else "Edit Event", modifier = Modifier.weight(1f))
                    if (onDelete != null) {
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete event", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (initial != null && initialSpec.isRepeating && occurrenceEpochDay != null) {
                    Text(
                        "Occurrence: ${PlannerEngine.formatEpochDay(occurrenceEpochDay)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                if (initial == null && writableGoogleCalendars.isNotEmpty() && onSaveToGoogleCalendar != null) {
                    Text("Save to", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = targetGoogleCalendarId == null,
                            onClick = { targetGoogleCalendarId = null },
                            label = { Text("NoteIt Calendar") }
                        )
                        writableGoogleCalendars.forEach { cal ->
                            FilterChip(
                                selected = targetGoogleCalendarId == cal.id,
                                onClick = { targetGoogleCalendarId = cal.id },
                                label = { Text(cal.displayName, maxLines = 1) }
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("All day", modifier = Modifier.weight(1f))
                    Switch(checked = isAllDay, onCheckedChange = { isAllDay = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        showAndroidDatePicker(context, startDay) { d ->
                            startDay = d
                            if (endDay < d) endDay = d
                        }
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(PlannerEngine.formatEpochDay(startDay, false), maxLines = 1)
                    }
                    OutlinedButton(onClick = {
                        showAndroidDatePicker(context, endDay) { d -> endDay = maxOf(startDay, d) }
                    }, modifier = Modifier.weight(1f)) {
                        Text("→ ${PlannerEngine.formatEpochDay(endDay, false)}", maxLines = 1)
                    }
                }
                if (!isAllDay) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            showAndroidTimePicker(context, startMin) { m ->
                                startMin = m
                                if (endMin <= m) endMin = minOf(m + 60, 1439)
                            }
                        }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(PlannerEngine.formatTimeMinutes(startMin))
                        }
                        OutlinedButton(onClick = {
                            showAndroidTimePicker(context, endMin) { m -> endMin = maxOf(m, startMin + 15).coerceAtMost(1439) }
                        }, modifier = Modifier.weight(1f)) {
                            Text("→ ${PlannerEngine.formatTimeMinutes(endMin)}")
                        }
                    }
                }
                Text("Repeat", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RecurrenceRule.entries.forEach { r ->
                        FilterChip(selected = recurrence == r, onClick = { recurrence = r }, label = { Text(r.displayName) })
                    }
                }
                val effectiveUntilDay = when {
                    recurrence == RecurrenceRule.NONE -> null
                    initial != null && recurrence == initialSpec.rule && startDay == initial.startDateEpochDay ->
                        initialSpec.untilEpochDay ?: RecurrenceSpec.defaultUntilEpochDay(recurrence, startDay)
                    else -> RecurrenceSpec.defaultUntilEpochDay(recurrence, startDay)
                }
                if (effectiveUntilDay != null) {
                    val isDefaultSixMonths = effectiveUntilDay == RecurrenceSpec.defaultUntilEpochDay(recurrence, startDay)
                    Text(
                        if (isDefaultSixMonths) {
                            "Repeats for 6 months (until ${PlannerEngine.formatEpochDay(effectiveUntilDay)})"
                        } else {
                            "Repeats until ${PlannerEngine.formatEpochDay(effectiveUntilDay)}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("Color", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CoverColorPalette.options.forEach { hex ->
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .border(if (hex == colorHex) 2.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                .clickable { colorHex = hex }
                        )
                    }
                }
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Location (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Notes (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val gCalId = targetGoogleCalendarId
                if (gCalId != null && onSaveToGoogleCalendar != null) {
                    onSaveToGoogleCalendar(
                        gCalId,
                        title.trim().ifEmpty { "Untitled Event" },
                        description,
                        location,
                        startDay,
                        endDay,
                        if (isAllDay) null else startMin,
                        if (isAllDay) null else endMin,
                        isAllDay,
                        recurrence
                    )
                } else {
                    onSave(
                        title.trim().ifEmpty { "Untitled Event" },
                        description,
                        location,
                        colorHex,
                        startDay,
                        endDay,
                        if (isAllDay) null else startMin,
                        if (isAllDay) null else endMin,
                        isAllDay,
                        recurrence
                    )
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewDatabaseEntryDialog(
    datedDatabases: List<UserDatabaseEntity>,
    selectedDatabase: UserDatabaseEntity,
    schemaForDatabase: (UserDatabaseEntity) -> DatabaseSchema,
    defaultEpochDay: Long,
    todayEpochDay: Long,
    onSelectDatabase: (String) -> Unit,
    onAddOption: (databaseId: String, propertyId: String, option: PropertyOption) -> Unit,
    onDismiss: () -> Unit,
    onSave: (databaseId: String, title: String, props: Map<String, CellValue>) -> Unit
) {
    val context = LocalContext.current
    val schema = remember(selectedDatabase.id, selectedDatabase.schemaJson) {
        schemaForDatabase(selectedDatabase)
    }
    val primaryDatePropId = remember(schema) {
        schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
    }

    var title by remember { mutableStateOf("") }
    var props by remember(selectedDatabase.id, defaultEpochDay) {
        mutableStateOf<Map<String, CellValue>>(
            if (primaryDatePropId != null) {
                mapOf(primaryDatePropId to CellValue(dateEpochDay = defaultEpochDay))
            } else emptyMap()
        )
    }
    var newOptionForPropId by remember { mutableStateOf<String?>(null) }
    var newOptionText by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 700.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${selectedDatabase.icon}  New ${selectedDatabase.name} Entry",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                if (datedDatabases.size > 1) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        datedDatabases.forEach { db ->
                            FilterChip(
                                selected = db.id == selectedDatabase.id,
                                onClick = { onSelectDatabase(db.id) },
                                label = { Text("${db.icon} ${db.name}", maxLines = 1) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    schema.properties
                        .filter { it.type != PropertyType.TITLE && it.type != PropertyType.NOTEBOOK }
                        .forEach { prop ->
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
                                        var numStr by remember(selectedDatabase.id, prop.id) {
                                            mutableStateOf(cell?.number?.let { PlannerEngine.formatNumber(it) }.orEmpty())
                                        }
                                        OutlinedTextField(
                                            value = numStr,
                                            onValueChange = { raw ->
                                                numStr = raw
                                                val parsed = raw.toDoubleOrNull()
                                                props = if (parsed == null && raw.isBlank()) {
                                                    props - prop.id
                                                } else if (parsed != null) {
                                                    props + (prop.id to CellValue(number = parsed))
                                                } else props
                                            },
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
                                                showAndroidDatePicker(context, cell?.dateEpochDay ?: defaultEpochDay) { day ->
                                                    val prev = cell ?: CellValue()
                                                    val nextEnd = prev.endDateEpochDay?.takeIf { it >= day }
                                                    props = props + (prop.id to prev.copy(dateEpochDay = day, endDateEpochDay = nextEnd))
                                                }
                                            }) {
                                                Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(5.dp))
                                                Text(cell?.dateEpochDay?.let { PlannerEngine.formatEpochDay(it) } ?: "Set Date")
                                            }
                                            if (cell?.dateEpochDay != null) {
                                                OutlinedButton(onClick = {
                                                    showAndroidTimePicker(context, cell.startTimeMinutes) { mins ->
                                                        props = props + (prop.id to cell.copy(startTimeMinutes = mins))
                                                    }
                                                }) {
                                                    Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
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
                                                        props = props + (prop.id to cell.copy(endDateEpochDay = maxOf(cell.dateEpochDay, endDay)))
                                                    }
                                                }) {
                                                    Text(cell.endDateEpochDay?.let { "Until ${PlannerEngine.formatEpochDay(it, false)}" } ?: "End Date")
                                                }
                                            }
                                        }
                                    }

                                    PropertyType.DUE_COUNTDOWN -> {
                                        val tempRow = RowModel("temp", selectedDatabase.id, title, props)
                                        val targetDay = PlannerEngine.resolveTargetDateEpochDay(tempRow, prop, schema)
                                        DueCountdownPill(PlannerEngine.computeDueCountdown(targetDay, todayEpochDay))
                                    }

                                    PropertyType.TITLE, PropertyType.NOTEBOOK -> Unit
                                }
                            }
                        }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        onSave(selectedDatabase.id, title.trim().ifEmpty { "Untitled" }, props)
                    }) {
                        Text("Add Entry")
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
                        onAddOption(selectedDatabase.id, targetPropId, newOpt)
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
}

@Composable
internal fun GoogleCalendarSyncDialog(
    calendars: List<CalendarLayer>,
    onToggleCalendar: (String) -> Unit,
    onShowAll: () -> Unit,
    onHideAll: () -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val visibleCount = calendars.count { it.isVisible }
    val grouped = remember(calendars) {
        calendars.groupBy { it.accountName.ifBlank { "Device Calendars" } }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Google Calendar Sync",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh calendars")
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Choose which calendars to show. Your selection is remembered when the app closes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (calendars.isEmpty()) {
                    Text(
                        "No synced calendars found on this device. Make sure a Google account is signed in and Calendar sync is enabled in Android Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "$visibleCount of ${calendars.size} shown",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onShowAll,
                            enabled = visibleCount < calendars.size,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) { Text("All") }
                        TextButton(
                            onClick = onHideAll,
                            enabled = visibleCount > 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) { Text("None") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        grouped.forEach { (account, accountCalendars) ->
                            Text(
                                account,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                            accountCalendars.forEach { layer ->
                                val badges = buildList {
                                    if (layer.isPrimary) add("Primary")
                                    if (!layer.isWritable) add("Read-only")
                                }.joinToString(" · ")
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable { onToggleCalendar(layer.id) }
                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(parseHexColor(layer.colorHex))
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            layer.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (layer.isVisible) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (badges.isNotEmpty()) {
                                            Text(
                                                badges,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Checkbox(
                                        checked = layer.isVisible,
                                        onCheckedChange = { onToggleCalendar(layer.id) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            TextButton(onClick = onDisconnect) {
                Text("Disconnect", color = MaterialTheme.colorScheme.error)
            }
        }
    )
}

@Composable
internal fun DeleteRepeatingEventDialog(
    eventTitle: String,
    occurrenceEpochDay: Long,
    onSelectScope: (RecurringDeleteScope) -> Unit,
    onDismiss: () -> Unit
) {
    val dateLabel = PlannerEngine.formatEpochDay(occurrenceEpochDay)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete Repeating Event") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "How would you like to delete \"$eventTitle\" ($dateLabel)?",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(
                    onClick = { onSelectScope(RecurringDeleteScope.THIS_ONLY) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("This event only ($dateLabel)")
                }
                OutlinedButton(
                    onClick = { onSelectScope(RecurringDeleteScope.THIS_AND_FOLLOWING) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("This and all following events")
                }
                OutlinedButton(
                    onClick = { onSelectScope(RecurringDeleteScope.ALL) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("All events in series", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

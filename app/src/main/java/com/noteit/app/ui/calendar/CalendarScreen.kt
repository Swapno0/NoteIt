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

@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    isWideScreen: Boolean,
    onOpenNotebook: (String, Int?) -> Unit,
    onOpenDatabase: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val monthTitleFmt = remember { DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()) }

    DisposableEffect(viewModel) {
        viewModel.onScreenActive(true)
        onDispose { viewModel.onScreenActive(false) }
    }

    var showEventDialog by remember { mutableStateOf(false) }
    var editingEvent by remember { mutableStateOf<CalendarEventEntity?>(null) }
    var editingEventOccurrenceDay by remember { mutableStateOf<Long?>(null) }
    var viewingDeviceEvent by remember { mutableStateOf<Pair<DeviceCalendarEvent, Boolean>?>(null) }
    var confirmDeleteEvent by remember { mutableStateOf<CalendarEventEntity?>(null) }
    var confirmDeleteRecurringEvent by remember { mutableStateOf<Pair<CalendarEventEntity, Long>?>(null) }
    var confirmDeleteDeviceEvent by remember { mutableStateOf<DeviceCalendarEvent?>(null) }
    var editingDatabaseRowTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showAddChooser by remember { mutableStateOf(false) }
    var showTopDbChooser by remember { mutableStateOf(false) }
    var showAgendaDbChooser by remember { mutableStateOf(false) }
    var addToDatabaseTargetId by remember { mutableStateOf<String?>(null) }
    var showGoogleCalendarDialog by remember { mutableStateOf(false) }
    var openGoogleCalendarChooserAfterConnect by remember { mutableStateOf(false) }

    val openDbEntryPicker: (onMultiple: () -> Unit) -> Unit = { onMultiple ->
        when {
            state.datedDatabases.size == 1 -> addToDatabaseTargetId = state.datedDatabases.first().id
            state.datedDatabases.size > 1 -> onMultiple()
            else -> Unit
        }
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val readGranted = grants[Manifest.permission.READ_CALENDAR] == true
        viewModel.onGoogleCalendarPermissionResult(readGranted)
        if (readGranted && openGoogleCalendarChooserAfterConnect) {
            showGoogleCalendarDialog = true
        }
        openGoogleCalendarChooserAfterConnect = false
    }

    val handleItemClick: (UnifiedCalendarItem) -> Unit = { item ->
        when {
            item.deviceEvent != null -> viewingDeviceEvent = item.deviceEvent to item.deviceCalendarWritable
            item.eventEntity != null -> {
                editingEvent = item.eventEntity
                editingEventOccurrenceDay = item.startEpochDay
                showEventDialog = true
            }
            item.databaseId != null && item.rowId != null && item.rowId in state.rowsById -> {
                editingDatabaseRowTarget = item.databaseId to item.rowId
            }
            item.databaseId != null -> onOpenDatabase(item.databaseId)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            Box {
                FloatingActionButton(
                    onClick = {
                        if (state.datedDatabases.isEmpty()) {
                            editingEvent = null
                            editingEventOccurrenceDay = null
                            showEventDialog = true
                        } else {
                            showAddChooser = true
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add event or task")
                }
                DropdownMenu(expanded = showAddChooser, onDismissRequest = { showAddChooser = false }) {
                    DropdownMenuItem(
                        text = { Text("📅  New Event") },
                        onClick = {
                            showAddChooser = false
                            editingEvent = null
                            editingEventOccurrenceDay = null
                            showEventDialog = true
                        }
                    )
                    state.datedDatabases.forEach { db ->
                        DropdownMenuItem(
                            text = { Text("${db.icon}  Add to ${db.name}") },
                            onClick = {
                                showAddChooser = false
                                addToDatabaseTargetId = db.id
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Header
            Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 1.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            state.anchorDate.format(monthTitleFmt),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.shiftPeriod(-1) }) {
                            Icon(Icons.Default.ChevronLeft, contentDescription = "Previous")
                        }
                        TextButton(onClick = { viewModel.goToday() }) {
                            Text("Today")
                        }
                        IconButton(onClick = { viewModel.shiftPeriod(1) }) {
                            Icon(Icons.Default.ChevronRight, contentDescription = "Next")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CalendarViewMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.viewMode == mode,
                                onClick = { viewModel.setViewMode(mode) },
                                label = { Text(mode.displayName) }
                            )
                        }
                        if (state.datedDatabases.isNotEmpty()) {
                            Box {
                                FilterChip(
                                    selected = false,
                                    onClick = { openDbEntryPicker { showTopDbChooser = true } },
                                    leadingIcon = {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                    },
                                    label = { Text("DB Entry", maxLines = 1) }
                                )
                                DropdownMenu(expanded = showTopDbChooser, onDismissRequest = { showTopDbChooser = false }) {
                                    state.datedDatabases.forEach { db ->
                                        DropdownMenuItem(
                                            text = { Text("${db.icon}  ${db.name}") },
                                            onClick = {
                                                showTopDbChooser = false
                                                addToDatabaseTargetId = db.id
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        if (state.isGoogleCalendarEnabled) {
                            IconButton(onClick = { viewModel.refreshDeviceCalendars() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh Google Calendar")
                            }
                        }
                        val totalGcalCount = state.googleCalendarLayers.size
                        val visibleGcalCount = state.googleCalendarLayers.count { it.isVisible }
                        FilterChip(
                            selected = state.isGoogleCalendarEnabled,
                            onClick = {
                                if (state.isGoogleCalendarEnabled) {
                                    viewModel.refreshDeviceCalendars()
                                    showGoogleCalendarDialog = true
                                } else {
                                    openGoogleCalendarChooserAfterConnect = true
                                    calendarPermissionLauncher.launch(
                                        arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
                                    )
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = {
                                val labelText = when {
                                    !state.isGoogleCalendarEnabled -> "Connect Google Cal"
                                    totalGcalCount == 0 -> "Google Cal"
                                    visibleGcalCount == totalGcalCount -> "Google Cal ($totalGcalCount)"
                                    else -> "Google Cal ($visibleGcalCount/$totalGcalCount)"
                                }
                                Text(labelText, maxLines = 1)
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        // NoteIt layer toggles (Events + dated Databases; Google calendars are managed via Google Cal chooser)
                        state.layers.filterNot { it.isGoogleCalendar }.forEach { layer ->
                            FilterChip(
                                selected = layer.isVisible,
                                onClick = { viewModel.toggleLayer(layer.id) },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(parseHexColor(layer.colorHex))
                                    )
                                },
                                label = { Text(layer.name, maxLines = 1) }
                            )
                        }
                    }
                }
            }

            when (state.viewMode) {
                CalendarViewMode.MONTH -> MonthCalendarView(
                    state = state,
                    isWideScreen = isWideScreen,
                    onSelectDate = viewModel::selectDate,
                    onItemClick = handleItemClick,
                    onOpenNotebook = onOpenNotebook,
                    onDailyNote = { viewModel.openOrCreateDailyNote(state.selectedDate) { nbId -> onOpenNotebook(nbId, null) } },
                    onAddEventOnSelectedDate = {
                        editingEvent = null
                        editingEventOccurrenceDay = null
                        showEventDialog = true
                    },
                    showDbEntryDropdown = showAgendaDbChooser,
                    onDismissDbEntryDropdown = { showAgendaDbChooser = false },
                    onClickAddDbEntry = { openDbEntryPicker { showAgendaDbChooser = true } },
                    onSelectDbForEntry = { dbId ->
                        showAgendaDbChooser = false
                        addToDatabaseTargetId = dbId
                    }
                )

                CalendarViewMode.WEEK -> WeekTimelineView(
                    state = state,
                    viewModel = viewModel,
                    onSelectDate = viewModel::selectDate,
                    onItemClick = handleItemClick
                )

                CalendarViewMode.AGENDA -> AgendaCalendarView(
                    state = state,
                    onItemClick = handleItemClick,
                    onOpenNotebook = onOpenNotebook
                )
            }
        }
    }

    if (showEventDialog) {
        CalendarEventEditorDialog(
            initial = editingEvent,
            occurrenceEpochDay = editingEventOccurrenceDay,
            defaultEpochDay = state.selectedDate.toEpochDay(),
            writableGoogleCalendars = if (editingEvent == null) state.writableGoogleCalendars else emptyList(),
            onDismiss = {
                showEventDialog = false
                editingEventOccurrenceDay = null
            },
            onSave = { title, desc, loc, color, startDay, endDay, startMin, endMin, isAllDay, recurrence ->
                viewModel.saveEvent(editingEvent, title, desc, loc, color, startDay, endDay, startMin, endMin, isAllDay, recurrence)
                showEventDialog = false
                editingEventOccurrenceDay = null
            },
            onSaveToGoogleCalendar = { calId, title, desc, loc, startDay, endDay, startMin, endMin, isAllDay, recurrence ->
                viewModel.saveEventToGoogleCalendar(calId, title, desc, loc, startDay, endDay, startMin, endMin, isAllDay, recurrence)
                showEventDialog = false
                editingEventOccurrenceDay = null
            },
            onDelete = editingEvent?.let { ev ->
                {
                    val spec = RecurrenceSpec.parse(ev.recurrenceRule)
                    if (spec.isRepeating) {
                        confirmDeleteRecurringEvent = ev to (editingEventOccurrenceDay ?: ev.startDateEpochDay)
                    } else {
                        confirmDeleteEvent = ev
                    }
                }
            }
        )
    }

    viewingDeviceEvent?.let { (devEvent, writable) ->
        AlertDialog(
            onDismissRequest = { viewingDeviceEvent = null },
            title = { Text(devEvent.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "🗓️ ${devEvent.calendarName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = parseHexColor(devEvent.colorHex),
                        fontWeight = FontWeight.SemiBold
                    )
                    val dateLabel = if (devEvent.startEpochDay == devEvent.endEpochDay) {
                        PlannerEngine.formatEpochDay(devEvent.startEpochDay)
                    } else {
                        "${PlannerEngine.formatEpochDay(devEvent.startEpochDay, false)} – ${PlannerEngine.formatEpochDay(devEvent.endEpochDay)}"
                    }
                    val timeLabel = if (devEvent.isAllDay || devEvent.startTimeMinutes == null) {
                        "All day"
                    } else {
                        val endPart = devEvent.endTimeMinutes?.let { " – ${PlannerEngine.formatTimeMinutes(it)}" }.orEmpty()
                        "${PlannerEngine.formatTimeMinutes(devEvent.startTimeMinutes)}$endPart"
                    }
                    Text("$dateLabel · $timeLabel", style = MaterialTheme.typography.bodyMedium)
                    if (devEvent.location.isNotBlank()) {
                        Text("Location: ${devEvent.location}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (devEvent.description.isNotBlank()) {
                        Text(devEvent.description, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingDeviceEvent = null }) { Text("Close") }
            },
            dismissButton = if (writable) {
                {
                    TextButton(onClick = {
                        confirmDeleteDeviceEvent = devEvent
                    }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else null
        )
    }

    addToDatabaseTargetId?.let { initialDbId ->
        if (state.datedDatabases.isNotEmpty()) {
            val activeDb = state.datedDatabases.firstOrNull { it.id == initialDbId } ?: state.datedDatabases.first()
            NewDatabaseEntryDialog(
                datedDatabases = state.datedDatabases,
                selectedDatabase = activeDb,
                schemaForDatabase = viewModel::schemaForDatabase,
                defaultEpochDay = state.selectedDate.toEpochDay(),
                todayEpochDay = state.todayEpochDay,
                onSelectDatabase = { addToDatabaseTargetId = it },
                onAddOption = viewModel::addOptionToDatabaseProperty,
                onDismiss = { addToDatabaseTargetId = null },
                onSave = { dbId, title, props ->
                    viewModel.createRowInDatabase(dbId, title, props, state.selectedDate.toEpochDay())
                    addToDatabaseTargetId = null
                }
            )
        }
    }

    if (showGoogleCalendarDialog && state.isGoogleCalendarEnabled) {
        GoogleCalendarSyncDialog(
            calendars = state.googleCalendarLayers,
            onToggleCalendar = viewModel::toggleLayer,
            onShowAll = { viewModel.setAllGoogleCalendarsVisible(true) },
            onHideAll = { viewModel.setAllGoogleCalendarsVisible(false) },
            onRefresh = viewModel::refreshDeviceCalendars,
            onDisconnect = {
                viewModel.disconnectGoogleCalendar()
                showGoogleCalendarDialog = false
            },
            onDismiss = { showGoogleCalendarDialog = false }
        )
    }

    editingDatabaseRowTarget?.let { (dbId, rowId) ->
        val db = state.databasesById[dbId]
        val row = state.rowsById[rowId]
        if (db != null && row != null) {
            val schema = remember(db.id, db.schemaJson) { viewModel.schemaForDatabase(db) }
            RowDetailDialog(
                row = row,
                schema = schema,
                notebookMap = state.notebookMap,
                todayEpochDay = state.todayEpochDay,
                headerSubtitle = "${db.icon}  ${db.name}",
                onOpenDatabase = { onOpenDatabase(db.id) },
                onDismiss = { editingDatabaseRowTarget = null },
                onSave = { title, props ->
                    viewModel.updateDatabaseRow(db.id, row.id, title, props)
                },
                onDelete = {
                    viewModel.deleteDatabaseRow(db.id, row.id)
                    editingDatabaseRowTarget = null
                },
                onSaveAndOpenNotebook = { title, props, propertyId ->
                    editingDatabaseRowTarget = null
                    viewModel.saveRowAndOpenNotebook(db.id, row.id, title, props, propertyId) { nbId ->
                        onOpenNotebook(nbId, null)
                    }
                },
                onUnlinkNotebook = { propertyId ->
                    viewModel.unlinkNotebookFromRow(db.id, row.id, propertyId)
                },
                onAddOption = { propertyId, option ->
                    viewModel.addOptionToDatabaseProperty(db.id, propertyId, option)
                }
            )
        } else {
            editingDatabaseRowTarget = null
        }
    }

    confirmDeleteEvent?.let { ev ->
        ConfirmDeleteDialog(
            title = "Delete Event?",
            message = "Delete \"${ev.title}\"?",
            onConfirm = {
                viewModel.deleteEvent(ev.id)
                confirmDeleteEvent = null
                showEventDialog = false
                editingEventOccurrenceDay = null
            },
            onDismiss = { confirmDeleteEvent = null }
        )
    }

    confirmDeleteRecurringEvent?.let { (ev, occDay) ->
        DeleteRepeatingEventDialog(
            eventTitle = ev.title,
            occurrenceEpochDay = occDay,
            onSelectScope = { scope ->
                viewModel.deleteEventOccurrence(ev.id, occDay, scope)
                confirmDeleteRecurringEvent = null
                showEventDialog = false
                editingEventOccurrenceDay = null
            },
            onDismiss = { confirmDeleteRecurringEvent = null }
        )
    }

    confirmDeleteDeviceEvent?.let { ev ->
        if (ev.isRecurring) {
            AlertDialog(
                onDismissRequest = { confirmDeleteDeviceEvent = null },
                title = { Text("Delete Repeating Event?") },
                text = { Text("\"${ev.title}\" is a recurring event in ${ev.calendarName}.") },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            viewModel.deleteDeviceCalendarOccurrence(ev)
                            confirmDeleteDeviceEvent = null
                            viewingDeviceEvent = null
                        }) {
                            Text("This event only")
                        }
                        TextButton(onClick = {
                            viewModel.deleteDeviceCalendarEvent(ev.eventId)
                            confirmDeleteDeviceEvent = null
                            viewingDeviceEvent = null
                        }) {
                            Text("Entire series", color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDeleteDeviceEvent = null }) {
                        Text("Cancel")
                    }
                }
            )
        } else {
            ConfirmDeleteDialog(
                title = "Delete Calendar Event?",
                message = "Delete \"${ev.title}\" from ${ev.calendarName}?",
                onConfirm = {
                    viewModel.deleteDeviceCalendarEvent(ev.eventId)
                    confirmDeleteDeviceEvent = null
                    viewingDeviceEvent = null
                },
                onDismiss = { confirmDeleteDeviceEvent = null }
            )
        }
    }
}

@Composable
private fun MonthCalendarView(
    state: CalendarUiState,
    isWideScreen: Boolean,
    onSelectDate: (LocalDate) -> Unit,
    onItemClick: (UnifiedCalendarItem) -> Unit,
    onOpenNotebook: (String, Int?) -> Unit,
    onDailyNote: () -> Unit,
    onAddEventOnSelectedDate: () -> Unit,
    showDbEntryDropdown: Boolean,
    onDismissDbEntryDropdown: () -> Unit,
    onClickAddDbEntry: () -> Unit,
    onSelectDbForEntry: (String) -> Unit
) {
    val ym = YearMonth.from(state.anchorDate)
    val firstDay = ym.atDay(1)
    val offset = (firstDay.dayOfWeek.value + 1) % 7
    val totalDays = ym.lengthOfMonth()
    val today = LocalDate.ofEpochDay(state.todayEpochDay)

    val grid: @Composable () -> Unit = {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("Sat", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri").forEach { d ->
                    Text(
                        d,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).padding(vertical = 4.dp)
                    )
                }
            }
            val cellCount = ((offset + totalDays + 6) / 7) * 7
            for (week in 0 until (cellCount / 7)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (col in 0 until 7) {
                        val dayNum = week * 7 + col - offset + 1
                        if (dayNum in 1..totalDays) {
                            val date = ym.atDay(dayNum)
                            val dayItems = state.itemsByDay[date.toEpochDay()].orEmpty()
                            val isSelected = date == state.selectedDate
                            val isToday = date == today
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(if (isWideScreen) 1.05f else 0.92f)
                                    .padding(2.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(
                                        when {
                                            isSelected -> MaterialTheme.colorScheme.primaryContainer
                                            isToday -> MaterialTheme.colorScheme.surfaceVariant
                                            else -> Color.Transparent
                                        }
                                    )
                                    .border(
                                        width = if (isToday && !isSelected) 1.dp else 0.dp,
                                        color = if (isToday && !isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = MaterialTheme.shapes.small
                                    )
                                    .clickable { onSelectDate(date) }
                                    .padding(3.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        "$dayNum",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (dayItems.isNotEmpty()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                            dayItems.take(3).forEach { item ->
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(parseHexColor(item.colorHex))
                                                )
                                            }
                                            if (dayItems.size > 3) {
                                                Text("+${dayItems.size - 3}", fontSize = 8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f).aspectRatio(if (isWideScreen) 1.05f else 0.92f))
                        }
                    }
                }
            }
        }
    }

    val agenda: @Composable () -> Unit = {
        val dayItems = state.itemsByDay[state.selectedDate.toEpochDay()].orEmpty()
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        PlannerEngine.formatEpochDay(state.selectedDate.toEpochDay()),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (dayItems.isEmpty()) "No items" else "${dayItems.size} item(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.datedDatabases.isNotEmpty()) {
                    Box {
                        OutlinedButton(
                            onClick = onClickAddDbEntry,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("DB Entry", style = MaterialTheme.typography.labelSmall)
                        }
                        DropdownMenu(expanded = showDbEntryDropdown, onDismissRequest = onDismissDbEntryDropdown) {
                            state.datedDatabases.forEach { db ->
                                DropdownMenuItem(
                                    text = { Text("${db.icon}  ${db.name}") },
                                    onClick = { onSelectDbForEntry(db.id) }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                OutlinedButton(onClick = onDailyNote, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Daily Note", style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(10.dp))
            if (dayItems.isEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onAddEventOnSelectedDate) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add event on this day")
                    }
                    if (state.datedDatabases.isNotEmpty()) {
                        TextButton(onClick = onClickAddDbEntry) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add to database")
                        }
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 84.dp)) {
                    items(dayItems, key = { it.uniqueKey }) { item ->
                        CalendarItemCard(item = item, onClick = { onItemClick(item) }, onOpenNotebook = onOpenNotebook)
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (isWideScreen || maxWidth >= 720.dp) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(1.15f).fillMaxHeight()) { grid() }
                HorizontalDivider(modifier = Modifier.fillMaxHeight().width(1.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Box(modifier = Modifier.weight(0.85f).fillMaxHeight()) { agenda() }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                grid()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(modifier = Modifier.weight(1f)) { agenda() }
            }
        }
    }
}

@Composable
private fun WeekTimelineView(
    state: CalendarUiState,
    viewModel: CalendarViewModel,
    onSelectDate: (LocalDate) -> Unit,
    onItemClick: (UnifiedCalendarItem) -> Unit
) {
    val weekStart = state.anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
    val days = (0..6).map { weekStart.plusDays(it.toLong()) }
    val today = LocalDate.ofEpochDay(state.todayEpochDay)
    val hourHeightDp = 52.dp
    val selectedDayItems = state.itemsByDay[state.selectedDate.toEpochDay()].orEmpty()
    val allDayItems = selectedDayItems.filter { it.isAllDay }
    val timedItems = selectedDayItems.filter { !it.isAllDay && it.startTimeMinutes != null }
    val positioned = remember(timedItems) { viewModel.layoutDayTimedEvents(timedItems) }
    val timedByKey = remember(timedItems) { timedItems.associateBy { it.uniqueKey } }

    Column(modifier = Modifier.fillMaxSize()) {
        // 7-day strip
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                days.forEach { d ->
                    val isSelected = d == state.selectedDate
                    val isToday = d == today
                    val count = state.itemsByDay[d.toEpochDay()]?.size ?: 0
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable { onSelectDate(d) }
                            .padding(vertical = 6.dp)
                    ) {
                        Text(
                            d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${d.dayOfMonth}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        if (count > 0) {
                            Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                        }
                    }
                }
            }
        }

        // All-day strip
        if (allDayItems.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("ALL DAY", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterVertically))
                    allDayItems.forEach { item ->
                        Surface(
                            color = parseHexColor(item.colorHex).copy(alpha = 0.18f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.clickable { onItemClick(item) }
                        ) {
                            Text(
                                "${item.sourceIcon} ${item.title}",
                                style = MaterialTheme.typography.labelSmall,
                                color = parseHexColor(item.colorHex),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Hourly grid
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 84.dp)
        ) {
            val labelColWidth = 58.dp
            val timelineWidth = (maxWidth - labelColWidth).coerceAtLeast(120.dp)

            Box(modifier = Modifier.fillMaxWidth().height(hourHeightDp * 24)) {
                // Hour lines
                for (hour in 0..23) {
                    val y = hourHeightDp * hour
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset(y = y),
                        verticalAlignment = Alignment.Top
                    ) {
                        val hLabel = when {
                            hour == 0 -> "12 AM"
                            hour < 12 -> "$hour AM"
                            hour == 12 -> "12 PM"
                            else -> "${hour - 12} PM"
                        }
                        Text(
                            hLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(labelColWidth).padding(start = 8.dp)
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            modifier = Modifier.weight(1f).padding(top = 6.dp)
                        )
                    }
                }

                // Current time line if viewing today
                if (state.selectedDate == today) {
                    val nowMinutes = LocalTime.now().let { it.hour * 60 + it.minute }
                    val nowY = hourHeightDp * (nowMinutes / 60f)
                    Box(
                        modifier = Modifier
                            .offset(x = labelColWidth, y = nowY)
                            .width(timelineWidth)
                            .height(2.dp)
                            .background(MaterialTheme.colorScheme.error)
                    )
                }

                // Overlap-positioned timed events
                positioned.forEach { pos ->
                    val item = timedByKey[pos.id] ?: return@forEach
                    val colW = timelineWidth / pos.columnCount
                    val xOff = labelColWidth + colW * pos.columnIndex
                    val yOff = hourHeightDp * (pos.startMinutes / 60f)
                    val hDp = (hourHeightDp * ((pos.endMinutes - pos.startMinutes) / 60f)).coerceAtLeast(24.dp)
                    val tint = parseHexColor(item.colorHex)
                    Surface(
                        color = tint.copy(alpha = 0.2f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .offset(x = xOff + 2.dp, y = yOff)
                            .width((colW - 4.dp).coerceAtLeast(24.dp))
                            .height(hDp)
                            .border(1.dp, tint, MaterialTheme.shapes.small)
                            .clickable { onItemClick(item) }
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                PlannerEngine.formatTimeMinutes(pos.startMinutes),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgendaCalendarView(
    state: CalendarUiState,
    onItemClick: (UnifiedCalendarItem) -> Unit,
    onOpenNotebook: (String, Int?) -> Unit
) {
    val sortedDays = remember(state.itemsByDay) {
        state.itemsByDay.entries.sortedBy { it.key }
    }
    if (sortedDays.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No upcoming events or dated database items.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        sortedDays.forEach { (epochDay, dayItems) ->
            item(key = "ag-hdr-$epochDay") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                ) {
                    Text(
                        PlannerEngine.formatEpochDay(epochDay),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    DueCountdownPill(PlannerEngine.computeDueCountdown(epochDay, state.todayEpochDay))
                }
            }
            items(dayItems, key = { "ag-$epochDay-${it.uniqueKey}" }) { item ->
                CalendarItemCard(item = item, onClick = { onItemClick(item) }, onOpenNotebook = onOpenNotebook)
            }
        }
    }
}

@Composable
private fun CalendarItemCard(
    item: UnifiedCalendarItem,
    onClick: () -> Unit,
    onOpenNotebook: (String, Int?) -> Unit
) {
    val tint = parseHexColor(item.colorHex)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(tint)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (item.isCompleted) TextDecoration.LineThrough else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val timePart = if (item.isAllDay || item.startTimeMinutes == null) {
                    "All day"
                } else {
                    val endPart = item.endTimeMinutes?.let { " – ${PlannerEngine.formatTimeMinutes(it)}" }.orEmpty()
                    "${PlannerEngine.formatTimeMinutes(item.startTimeMinutes)}$endPart"
                }
                Text(
                    "${item.sourceIcon} ${item.sourceName} · $timePart",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!item.linkedNotebookId.isNullOrBlank()) {
                IconButton(onClick = { onOpenNotebook(item.linkedNotebookId, item.linkedPageIndex) }) {
                    Icon(Icons.Default.MenuBook, contentDescription = "Open linked notebook", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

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
private fun NewDatabaseEntryDialog(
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
private fun GoogleCalendarSyncDialog(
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
private fun DeleteRepeatingEventDialog(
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

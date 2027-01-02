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
            FloatingActionButton(
                onClick = {
                    editingEvent = null
                    editingEventOccurrenceDay = null
                    showEventDialog = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add event")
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
                    onAddEventOnSelectedDate = {
                        editingEvent = null
                        editingEventOccurrenceDay = null
                        showEventDialog = true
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

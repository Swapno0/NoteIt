package com.noteit.app.ui.calendar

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.model.CoverColorPalette
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.planner.DueCountdownPill
import com.noteit.app.ui.planner.showAndroidDatePicker
import com.noteit.app.ui.planner.showAndroidTimePicker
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
    onOpenDrawer: () -> Unit,
    onOpenNotebook: (String, Int?) -> Unit,
    onOpenDatabase: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val monthTitleFmt = remember { DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()) }

    var showEventDialog by remember { mutableStateOf(false) }
    var editingEvent by remember { mutableStateOf<CalendarEventEntity?>(null) }
    var showAddChooser by remember { mutableStateOf(false) }
    var addToDatabaseTargetId by remember { mutableStateOf<String?>(null) }
    var newDbRowTitle by remember { mutableStateOf("") }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            Box {
                FloatingActionButton(
                    onClick = {
                        if (state.datedDatabases.isEmpty()) {
                            editingEvent = null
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
                            showEventDialog = true
                        }
                    )
                    state.datedDatabases.forEach { db ->
                        DropdownMenuItem(
                            text = { Text("${db.icon}  Add to ${db.name}") },
                            onClick = {
                                showAddChooser = false
                                newDbRowTitle = ""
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
                        if (!isWideScreen) {
                            IconButton(onClick = onOpenDrawer) {
                                Icon(Icons.Default.Menu, contentDescription = "Menu")
                            }
                        }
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
                        Spacer(Modifier.width(8.dp))
                        // Layer toggles
                        state.layers.forEach { layer ->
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
                    onItemClick = { item ->
                        when {
                            item.eventEntity != null -> {
                                editingEvent = item.eventEntity
                                showEventDialog = true
                            }
                            item.databaseId != null -> onOpenDatabase(item.databaseId)
                        }
                    },
                    onOpenNotebook = onOpenNotebook,
                    onDailyNote = { viewModel.openOrCreateDailyNote(state.selectedDate) { nbId -> onOpenNotebook(nbId, null) } },
                    onAddEventOnSelectedDate = {
                        editingEvent = null
                        showEventDialog = true
                    }
                )

                CalendarViewMode.WEEK -> WeekTimelineView(
                    state = state,
                    viewModel = viewModel,
                    onSelectDate = viewModel::selectDate,
                    onItemClick = { item ->
                        when {
                            item.eventEntity != null -> {
                                editingEvent = item.eventEntity
                                showEventDialog = true
                            }
                            item.databaseId != null -> onOpenDatabase(item.databaseId)
                        }
                    }
                )

                CalendarViewMode.AGENDA -> AgendaCalendarView(
                    state = state,
                    onItemClick = { item ->
                        when {
                            item.eventEntity != null -> {
                                editingEvent = item.eventEntity
                                showEventDialog = true
                            }
                            item.databaseId != null -> onOpenDatabase(item.databaseId)
                        }
                    },
                    onOpenNotebook = onOpenNotebook
                )
            }
        }
    }

    if (showEventDialog) {
        CalendarEventEditorDialog(
            initial = editingEvent,
            defaultEpochDay = state.selectedDate.toEpochDay(),
            onDismiss = { showEventDialog = false },
            onSave = { title, desc, loc, color, startDay, endDay, startMin, endMin, isAllDay, recurrence ->
                viewModel.saveEvent(editingEvent, title, desc, loc, color, startDay, endDay, startMin, endMin, isAllDay, recurrence)
                showEventDialog = false
            },
            onDelete = editingEvent?.let { ev ->
                {
                    viewModel.deleteEvent(ev.id)
                    showEventDialog = false
                }
            }
        )
    }

    addToDatabaseTargetId?.let { targetDbId ->
        val db = state.datedDatabases.firstOrNull { it.id == targetDbId }
        AlertDialog(
            onDismissRequest = { addToDatabaseTargetId = null },
            title = { Text("Add to ${db?.name ?: "Database"}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Date: ${PlannerEngine.formatEpochDay(state.selectedDate.toEpochDay())}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newDbRowTitle,
                        onValueChange = { newDbRowTitle = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createRowInDatabaseOnDate(targetDbId, newDbRowTitle, state.selectedDate.toEpochDay())
                    addToDatabaseTargetId = null
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addToDatabaseTargetId = null }) { Text("Cancel") } }
        )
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
    onAddEventOnSelectedDate: () -> Unit
) {
    val ym = YearMonth.from(state.anchorDate)
    val firstDay = ym.atDay(1)
    val offset = firstDay.dayOfWeek.value - 1
    val totalDays = ym.lengthOfMonth()
    val today = LocalDate.now()

    val grid: @Composable () -> Unit = {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEach { d ->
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
                OutlinedButton(onClick = onDailyNote, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Daily Note", style = MaterialTheme.typography.labelSmall)
                }
            }
            Spacer(Modifier.height(10.dp))
            if (dayItems.isEmpty()) {
                TextButton(onClick = onAddEventOnSelectedDate) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add event on this day")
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
    val weekStart = state.anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val days = (0..6).map { weekStart.plusDays(it.toLong()) }
    val today = LocalDate.now()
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
    defaultEpochDay: Long,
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
    onDelete: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var title by remember(initial) { mutableStateOf(initial?.title.orEmpty()) }
    var description by remember(initial) { mutableStateOf(initial?.description.orEmpty()) }
    var location by remember(initial) { mutableStateOf(initial?.location.orEmpty()) }
    var colorHex by remember(initial) { mutableStateOf(initial?.colorHex ?: "#4F46E5") }
    var startDay by remember(initial) { mutableStateOf(initial?.startDateEpochDay ?: defaultEpochDay) }
    var endDay by remember(initial) { mutableStateOf(initial?.endDateEpochDay ?: defaultEpochDay) }
    var isAllDay by remember(initial) { mutableStateOf(initial?.isAllDay ?: true) }
    var startMin by remember(initial) { mutableStateOf(initial?.startTimeMinutes ?: 9 * 60) }
    var endMin by remember(initial) { mutableStateOf(initial?.endTimeMinutes ?: 10 * 60) }
    var recurrence by remember(initial) {
        mutableStateOf(
            initial?.recurrenceRule?.let { runCatching { RecurrenceRule.valueOf(it) }.getOrNull() } ?: RecurrenceRule.NONE
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(if (initial == null) "New Event" else "Edit Event", modifier = Modifier.weight(1f))
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete event", tint = MaterialTheme.colorScheme.error)
                    }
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
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

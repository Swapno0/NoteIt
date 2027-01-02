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
internal fun MonthCalendarView(
    state: CalendarUiState,
    isWideScreen: Boolean,
    onSelectDate: (LocalDate) -> Unit,
    onItemClick: (UnifiedCalendarItem) -> Unit,
    onOpenNotebook: (String, Int?) -> Unit,
    onAddEventOnSelectedDate: () -> Unit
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
internal fun WeekTimelineView(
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
internal fun AgendaCalendarView(
    state: CalendarUiState,
    onItemClick: (UnifiedCalendarItem) -> Unit,
    onOpenNotebook: (String, Int?) -> Unit
) {
    val sortedDays = remember(state.itemsByDay) {
        state.itemsByDay.entries.sortedBy { it.key }
    }
    if (sortedDays.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No upcoming events.", color = MaterialTheme.colorScheme.onSurfaceVariant)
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

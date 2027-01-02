package com.noteit.app.ui.databases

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GroupWork
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noteit.app.model.CalculationResult
import com.noteit.app.model.CellValue
import com.noteit.app.model.ColumnCalculation
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseViewLayout
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RowGroup
import com.noteit.app.model.RowModel
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.StatusGroup
import com.noteit.app.ui.components.ConfirmDeleteDialog
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.planner.DueCountdownPill
import com.noteit.app.ui.planner.NotionPill
import com.noteit.app.ui.planner.showAndroidDatePicker
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DatabaseBoardView(
    groups: List<RowGroup>,
    activeView: SavedDatabaseView,
    schema: DatabaseSchema,
    visibleProps: List<DatabaseProperty>,
    groupCalculations: Map<String, Map<String, CalculationResult>>,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    groupProperty: DatabaseProperty?,
    onRowClick: (RowModel) -> Unit,
    onSetCalculation: (String, ColumnCalculation) -> Unit,
    onOpenNotebook: (RowModel, DatabaseProperty) -> Unit,
    onAddRowInGroup: (RowGroup) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(groups, key = { it.key }) { group ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .width(276.dp)
                    .fillMaxHeight()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (group.color != null) {
                            NotionPill(text = group.label, notionColor = group.color)
                        } else {
                            Text(group.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        }
                        Text("${group.rows.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val numberProps = visibleProps.filter { it.type == PropertyType.NUMBER }
                    val calcs = groupCalculations[group.key].orEmpty()
                    if (numberProps.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(top = 6.dp)
                        ) {
                            numberProps.forEach { prop ->
                                val calc = PlannerEngine.effectiveCalculationFor(prop, activeView)
                                val result = calcs[prop.id]
                                if (result != null) {
                                    CalculationPill(
                                        propName = prop.name,
                                        result = result,
                                        currentCalc = calc,
                                        onSelectCalc = { onSetCalculation(prop.id, it) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (group.subGroups.isNotEmpty()) {
                            group.subGroups.forEach { sg ->
                                item(key = "sg-${group.key}-${sg.key}") {
                                    Text(
                                        "${sg.label} (${sg.rows.size})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                                    )
                                }
                                items(sg.rows, key = { "${group.key}-${sg.key}-${it.id}" }) { row ->
                                    BoardCard(row, schema, visibleProps, notebookMap, todayEpochDay, groupProperty?.id, onRowClick, onOpenNotebook)
                                }
                            }
                        } else {
                            items(group.rows, key = { "${group.key}-${it.id}" }) { row ->
                                BoardCard(row, schema, visibleProps, notebookMap, todayEpochDay, groupProperty?.id, onRowClick, onOpenNotebook)
                            }
                        }
                        item(key = "add-${group.key}") {
                            TextButton(onClick = { onAddRowInGroup(group) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("New")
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
private fun BoardCard(
    row: RowModel,
    schema: DatabaseSchema,
    visibleProps: List<DatabaseProperty>,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    groupPropertyId: String?,
    onRowClick: (RowModel) -> Unit,
    onOpenNotebook: (RowModel, DatabaseProperty) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onRowClick(row) }
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                row.title.ifBlank { "Untitled" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                visibleProps
                    .filter { it.type != PropertyType.TITLE && it.id != groupPropertyId }
                    .forEach { prop ->
                        val cell = row.props[prop.id]
                        when (prop.type) {
                            PropertyType.DATE -> cell?.dateEpochDay?.let {
                                NotionPill(PlannerEngine.formatEpochDay(it, false), NotionColor.GRAY)
                            }
                            PropertyType.DUE_COUNTDOWN -> {
                                val day = PlannerEngine.resolveTargetDateEpochDay(row, prop, schema)
                                if (day != null) DueCountdownPill(PlannerEngine.computeDueCountdown(day, todayEpochDay))
                            }
                            PropertyType.SELECT, PropertyType.STATUS -> {
                                val opt = prop.options.firstOrNull { it.id == cell?.optionId }
                                if (opt != null) NotionPill(opt.name, opt.color)
                            }
                            PropertyType.MULTI_SELECT -> {
                                cell?.optionIds.orEmpty().mapNotNull { id -> prop.options.firstOrNull { it.id == id } }
                                    .forEach { opt -> NotionPill(opt.name, opt.color) }
                            }
                            PropertyType.NUMBER -> cell?.number?.let {
                                NotionPill("${prop.name}: ${PlannerEngine.formatNumber(it)}", NotionColor.DEFAULT)
                            }
                            PropertyType.NOTEBOOK -> {
                                val meta = cell?.notebookId?.let { notebookMap[it] }
                                Surface(
                                    color = if (meta != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.clickable { onOpenNotebook(row, prop) }
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(12.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (meta != null) "Note" else "+ Note", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DatabaseListView(
    groups: List<RowGroup>,
    activeView: SavedDatabaseView,
    schema: DatabaseSchema,
    visibleProps: List<DatabaseProperty>,
    groupCalculations: Map<String, Map<String, CalculationResult>>,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    onRowClick: (RowModel) -> Unit,
    onUpdateCell: (String, DatabaseProperty, CellValue?) -> Unit,
    onSetCalculation: (String, ColumnCalculation) -> Unit,
    onOpenNotebook: (RowModel, DatabaseProperty) -> Unit
) {
    var collapsedKeys by remember { mutableStateOf(setOf<String>()) }
    val showGroupHeaders = groups.size > 1 || groups.firstOrNull()?.key != "__all__"
    val checkboxProp = schema.properties.firstOrNull { it.type == PropertyType.CHECKBOX }
    val notebookProp = schema.properties.firstOrNull { it.type == PropertyType.NOTEBOOK }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        groups.forEach { group ->
            val collapsed = group.key in collapsedKeys
            if (showGroupHeaders) {
                item(key = "lg-${group.key}") {
                    GroupHeaderBar(
                        group = group,
                        collapsed = collapsed,
                        visibleProps = visibleProps,
                        activeView = activeView,
                        calculations = groupCalculations[group.key].orEmpty(),
                        onSetCalculation = onSetCalculation
                    ) {
                        collapsedKeys = if (collapsed) collapsedKeys - group.key else collapsedKeys + group.key
                    }
                }
            }
            if (!collapsed) {
                items(group.rows, key = { "li-${group.key}-${it.id}" }) { row ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRowClick(row) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (checkboxProp != null) {
                                Checkbox(
                                    checked = row.props[checkboxProp.id]?.checkbox == true,
                                    onCheckedChange = { onUpdateCell(row.id, checkboxProp, CellValue(checkbox = it)) },
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(row.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    visibleProps.filter { it.type != PropertyType.TITLE && it.type != PropertyType.CHECKBOX && it.type != PropertyType.NOTEBOOK }
                                        .forEach { prop ->
                                            val cell = row.props[prop.id]
                                            when (prop.type) {
                                                PropertyType.DATE -> cell?.dateEpochDay?.let {
                                                    NotionPill(PlannerEngine.formatEpochDay(it, false), NotionColor.GRAY)
                                                }
                                                PropertyType.DUE_COUNTDOWN -> {
                                                    val day = PlannerEngine.resolveTargetDateEpochDay(row, prop, schema)
                                                    if (day != null) DueCountdownPill(PlannerEngine.computeDueCountdown(day, todayEpochDay))
                                                }
                                                PropertyType.SELECT, PropertyType.STATUS -> {
                                                    prop.options.firstOrNull { it.id == cell?.optionId }?.let { NotionPill(it.name, it.color) }
                                                }
                                                PropertyType.MULTI_SELECT -> {
                                                    cell?.optionIds.orEmpty().mapNotNull { id -> prop.options.firstOrNull { it.id == id } }
                                                        .take(2).forEach { NotionPill(it.name, it.color) }
                                                }
                                                else -> Unit
                                            }
                                        }
                                }
                            }
                            if (notebookProp != null) {
                                val meta = row.props[notebookProp.id]?.notebookId?.let { notebookMap[it] }
                                IconButton(onClick = { onOpenNotebook(row, notebookProp) }) {
                                    Icon(
                                        Icons.Default.MenuBook,
                                        contentDescription = "Open notebook",
                                        tint = if (meta != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DatabaseCalendarView(
    rows: List<RowModel>,
    schema: DatabaseSchema,
    datePropertyId: String?,
    accentColor: Color,
    isWideScreen: Boolean,
    onRowClick: (RowModel) -> Unit,
    onAddRowOnDate: (Long) -> Unit
) {
    if (datePropertyId == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "Add a Date property to view items on a calendar.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    var currentMonth by remember { mutableStateOf(YearMonth.now()) }
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }
    val monthFmt = remember { DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()) }

    val rowsByDay = remember(rows, datePropertyId) {
        val map = mutableMapOf<Long, MutableList<RowModel>>()
        rows.forEach { r ->
            val cell = r.props[datePropertyId] ?: return@forEach
            val start = cell.dateEpochDay ?: return@forEach
            val end = maxOf(start, cell.endDateEpochDay ?: start)
            var d = start
            var guard = 0
            while (d <= end && guard++ < 60) {
                map.getOrPut(d) { mutableListOf() }.add(r)
                d++
            }
        }
        map
    }

    val gridContent: @Composable () -> Unit = {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { currentMonth = currentMonth.minusMonths(1) }) { Icon(Icons.Default.ChevronLeft, contentDescription = "Previous month") }
                Text(currentMonth.format(monthFmt), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { currentMonth = YearMonth.now(); selectedDate = LocalDate.now() }) { Text("Today") }
                IconButton(onClick = { currentMonth = currentMonth.plusMonths(1) }) { Icon(Icons.Default.ChevronRight, contentDescription = "Next month") }
            }
            val firstDay = currentMonth.atDay(1)
            val offset = (firstDay.dayOfWeek.value - 1) // Monday = 0
            val totalDays = currentMonth.lengthOfMonth()
            val today = LocalDate.now()
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEach { d ->
                    Text(d, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(vertical = 4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            val cellCount = ((offset + totalDays + 6) / 7) * 7
            for (week in 0 until (cellCount / 7)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (col in 0 until 7) {
                        val idx = week * 7 + col
                        val dayNum = idx - offset + 1
                        if (dayNum in 1..totalDays) {
                            val date = currentMonth.atDay(dayNum)
                            val count = rowsByDay[date.toEpochDay()]?.size ?: 0
                            val isSelected = date == selectedDate
                            val isToday = date == today
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .padding(2.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(
                                        when {
                                            isSelected -> MaterialTheme.colorScheme.primaryContainer
                                            isToday -> MaterialTheme.colorScheme.surfaceVariant
                                            else -> Color.Transparent
                                        }
                                    )
                                    .clickable { selectedDate = date },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "$dayNum",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                    if (count > 0) {
                                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(accentColor))
                                    }
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f).aspectRatio(1f))
                        }
                    }
                }
            }
        }
    }

    val agendaContent: @Composable () -> Unit = {
        val dayItems = rowsByDay[selectedDate.toEpochDay()].orEmpty()
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    PlannerEngine.formatEpochDay(selectedDate.toEpochDay()),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { onAddRowOnDate(selectedDate.toEpochDay()) }) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (dayItems.isEmpty()) {
                Text("No items scheduled.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(dayItems, key = { it.id }) { row ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().clickable { onRowClick(row) }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(accentColor))
                                Spacer(Modifier.width(10.dp))
                                Text(row.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (isWideScreen || maxWidth >= 720.dp) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(1.1f).fillMaxHeight()) { gridContent() }
                Box(modifier = Modifier.weight(0.9f).fillMaxHeight()) { agendaContent() }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                gridContent()
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(modifier = Modifier.weight(1f)) { agendaContent() }
            }
        }
    }
}

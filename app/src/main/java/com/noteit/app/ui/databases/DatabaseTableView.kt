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

private fun columnWidthFor(type: PropertyType): Dp = when (type) {
    PropertyType.TITLE -> 210.dp
    PropertyType.TEXT -> 160.dp
    PropertyType.NUMBER -> 96.dp
    PropertyType.SELECT, PropertyType.STATUS -> 136.dp
    PropertyType.MULTI_SELECT -> 180.dp
    PropertyType.DATE -> 150.dp
    PropertyType.DUE_COUNTDOWN -> 124.dp
    PropertyType.CHECKBOX -> 76.dp
    PropertyType.NOTEBOOK -> 154.dp
}

@Composable
internal fun DatabaseTableView(
    groups: List<RowGroup>,
    allRows: List<RowModel>,
    activeView: SavedDatabaseView,
    schema: DatabaseSchema,
    visibleProps: List<DatabaseProperty>,
    groupCalculations: Map<String, Map<String, CalculationResult>>,
    overallCalculations: Map<String, CalculationResult>,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    onRowClick: (RowModel) -> Unit,
    onUpdateCell: (String, DatabaseProperty, CellValue?) -> Unit,
    onSetCalculation: (String, ColumnCalculation) -> Unit,
    onOpenNotebook: (RowModel, DatabaseProperty) -> Unit,
    onAddRow: () -> Unit,
    onAddProperty: () -> Unit
) {
    val hScroll = rememberScrollState()
    var collapsedKeys by remember { mutableStateOf(setOf<String>()) }
    val showGroupHeaders = groups.size > 1 || groups.firstOrNull()?.key != "__all__"
    val hasAnyCalculation = visibleProps.any {
        PlannerEngine.effectiveCalculationFor(it, activeView) != ColumnCalculation.NONE
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(hScroll),
        contentPadding = PaddingValues(bottom = 96.dp)
    ) {
        // Header row
        item(key = "__table_header__") {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    visibleProps.forEach { prop ->
                        Text(
                            text = prop.name,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(columnWidthFor(prop.type))
                                .padding(end = 8.dp)
                        )
                    }
                    TextButton(onClick = onAddProperty, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Property", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        groups.forEach { group ->
            val collapsed = group.key in collapsedKeys
            if (showGroupHeaders) {
                item(key = "grp-${group.key}") {
                    GroupHeaderBar(
                        group = group,
                        collapsed = collapsed,
                        visibleProps = visibleProps,
                        activeView = activeView,
                        calculations = groupCalculations[group.key].orEmpty(),
                        onSetCalculation = onSetCalculation,
                        onToggle = {
                            collapsedKeys = if (collapsed) collapsedKeys - group.key else collapsedKeys + group.key
                        }
                    )
                }
            }
            if (!collapsed) {
                items(group.rows, key = { "${group.key}-${it.id}" }) { row ->
                    DatabaseTableRow(
                        row = row,
                        schema = schema,
                        visibleProps = visibleProps,
                        notebookMap = notebookMap,
                        todayEpochDay = todayEpochDay,
                        onClick = { onRowClick(row) },
                        onUpdateCell = { prop, value -> onUpdateCell(row.id, prop, value) },
                        onOpenNotebook = { prop -> onOpenNotebook(row, prop) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                if (showGroupHeaders && hasAnyCalculation) {
                    item(key = "calc-${group.key}") {
                        CalculationFooterRow(
                            visibleProps = visibleProps,
                            activeView = activeView,
                            calculations = groupCalculations[group.key].orEmpty(),
                            labelPrefix = null,
                            onSetCalculation = onSetCalculation
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }

        item(key = "__new_row__") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clickable(onClick = onAddRow)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("New item", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (allRows.isNotEmpty() || hasAnyCalculation) {
            item(key = "__overall_calc__") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CalculationFooterRow(
                    visibleProps = visibleProps,
                    activeView = activeView,
                    calculations = overallCalculations,
                    labelPrefix = if (showGroupHeaders) "Total" else null,
                    onSetCalculation = onSetCalculation
                )
            }
        }
    }
}

@Composable
private fun CalculationFooterRow(
    visibleProps: List<DatabaseProperty>,
    activeView: SavedDatabaseView,
    calculations: Map<String, CalculationResult>,
    labelPrefix: String?,
    onSetCalculation: (String, ColumnCalculation) -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            visibleProps.forEachIndexed { idx, prop ->
                val calc = PlannerEngine.effectiveCalculationFor(prop, activeView)
                val result = calculations[prop.id]
                var menuOpen by remember(prop.id, calc) { mutableStateOf(false) }
                val options = if (prop.type == PropertyType.NUMBER) {
                    ColumnCalculation.entries
                } else {
                    listOf(
                        ColumnCalculation.NONE,
                        ColumnCalculation.COUNT_ALL,
                        ColumnCalculation.COUNT_VALUES,
                        ColumnCalculation.COUNT_EMPTY
                    )
                }

                Box(
                    modifier = Modifier
                        .width(columnWidthFor(prop.type))
                        .padding(end = 8.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { menuOpen = true }
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    when {
                        result != null -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = result.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 10.sp
                                )
                                Text(
                                    text = result.formattedValue,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        idx == 0 && labelPrefix != null -> {
                            Text(
                                text = labelPrefix.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        else -> {
                            Text(
                                text = "Calc",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            )
                        }
                    }

                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        options.forEach { opt ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        opt.displayName,
                                        fontWeight = if (opt == calc) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    onSetCalculation(prop.id, opt)
                                    menuOpen = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupHeaderBar(
    group: RowGroup,
    collapsed: Boolean,
    visibleProps: List<DatabaseProperty>,
    activeView: SavedDatabaseView,
    calculations: Map<String, CalculationResult>,
    onSetCalculation: (String, ColumnCalculation) -> Unit,
    onToggle: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(
            if (collapsed) Icons.Default.ChevronRight else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        if (group.color != null) {
            NotionPill(text = group.label, notionColor = group.color)
        } else {
            Text(group.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        Text(
            "${group.rows.size}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Compact inline summaries for Number columns when collapsed or in List view
        visibleProps.filter { it.type == PropertyType.NUMBER }.forEach { prop ->
            val calc = PlannerEngine.effectiveCalculationFor(prop, activeView)
            val result = calculations[prop.id]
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

@Composable
internal fun CalculationPill(
    propName: String,
    result: com.noteit.app.model.CalculationResult,
    currentCalc: ColumnCalculation,
    onSelectCalc: (ColumnCalculation) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.clickable { open = true }
        ) {
            Text(
                text = "$propName · ${result.label}: ${result.formattedValue}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ColumnCalculation.entries.forEach { opt ->
                DropdownMenuItem(
                    text = {
                        Text(
                            opt.displayName,
                            fontWeight = if (opt == currentCalc) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    onClick = {
                        onSelectCalc(opt)
                        open = false
                    }
                )
            }
        }
    }
}

@Composable
private fun DatabaseTableRow(
    row: RowModel,
    schema: DatabaseSchema,
    visibleProps: List<DatabaseProperty>,
    notebookMap: Map<String, NotebookMeta>,
    todayEpochDay: Long,
    onClick: () -> Unit,
    onUpdateCell: (DatabaseProperty, CellValue?) -> Unit,
    onOpenNotebook: (DatabaseProperty) -> Unit
) {
    val context = LocalContext.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        visibleProps.forEach { prop ->
            val cell = row.props[prop.id]
            Box(
                modifier = Modifier
                    .width(columnWidthFor(prop.type))
                    .padding(end = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                when (prop.type) {
                    PropertyType.TITLE -> Text(
                        row.title.ifBlank { "Untitled" },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    PropertyType.TEXT -> Text(
                        cell?.text.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    PropertyType.NUMBER -> Text(
                        cell?.number?.let { PlannerEngine.formatNumber(it) }.orEmpty(),
                        style = MaterialTheme.typography.bodySmall
                    )

                    PropertyType.CHECKBOX -> Checkbox(
                        checked = cell?.checkbox == true,
                        onCheckedChange = { checked -> onUpdateCell(prop, CellValue(checkbox = checked)) },
                        modifier = Modifier.size(28.dp)
                    )

                    PropertyType.SELECT, PropertyType.STATUS -> {
                        var menuOpen by remember { mutableStateOf(false) }
                        val optId = cell?.optionId ?: if (prop.type == PropertyType.STATUS) {
                            prop.options.firstOrNull { it.statusGroup == StatusGroup.TO_DO }?.id
                        } else null
                        val opt = prop.options.firstOrNull { it.id == optId }
                        Box {
                            Box(modifier = Modifier.clickable { menuOpen = true }) {
                                if (opt != null) {
                                    NotionPill(text = opt.name, notionColor = opt.color)
                                } else {
                                    Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (prop.type == PropertyType.SELECT) {
                                    DropdownMenuItem(text = { Text("Clear") }, onClick = {
                                        onUpdateCell(prop, null)
                                        menuOpen = false
                                    })
                                }
                                prop.options.forEach { option ->
                                    DropdownMenuItem(
                                        text = { NotionPill(text = option.name, notionColor = option.color) },
                                        onClick = {
                                            onUpdateCell(prop, CellValue(optionId = option.id))
                                            menuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    PropertyType.MULTI_SELECT -> {
                        val selectedOpts = cell?.optionIds.orEmpty().mapNotNull { id -> prop.options.firstOrNull { it.id == id } }
                        if (selectedOpts.isEmpty()) {
                            Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                selectedOpts.take(2).forEach { opt ->
                                    NotionPill(text = opt.name, notionColor = opt.color)
                                }
                                if (selectedOpts.size > 2) {
                                    NotionPill(text = "+${selectedOpts.size - 2}", notionColor = NotionColor.GRAY)
                                }
                            }
                        }
                    }

                    PropertyType.DATE -> {
                        val label = buildString {
                            cell?.dateEpochDay?.let {
                                append(PlannerEngine.formatEpochDay(it, includeYear = false))
                                cell.startTimeMinutes?.let { mins ->
                                    append(" · ")
                                    append(PlannerEngine.formatTimeMinutes(mins))
                                }
                            }
                        }
                        Text(
                            text = label.ifEmpty { "Set date" },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (label.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clickable {
                                showAndroidDatePicker(context, cell?.dateEpochDay) { day ->
                                    val prev = cell ?: CellValue()
                                    onUpdateCell(prop, prev.copy(dateEpochDay = day))
                                }
                            }
                        )
                    }

                    PropertyType.DUE_COUNTDOWN -> {
                        val day = PlannerEngine.resolveTargetDateEpochDay(row, prop, schema)
                        DueCountdownPill(PlannerEngine.computeDueCountdown(day, todayEpochDay))
                    }

                    PropertyType.NOTEBOOK -> {
                        val nbId = cell?.notebookId
                        val meta = nbId?.let { notebookMap[it] }
                        Surface(
                            color = if (meta != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.clickable { onOpenNotebook(prop) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    Icons.Default.MenuBook,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = if (meta != null) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    if (meta != null) "Open (${meta.pageCount}p)" else "New Note",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (meta != null) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

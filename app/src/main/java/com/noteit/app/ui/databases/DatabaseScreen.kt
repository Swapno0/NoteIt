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
import androidx.compose.material.icons.filled.Menu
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

@Composable
fun DatabaseScreen(
    viewModel: DatabaseViewModel,
    isWideScreen: Boolean,
    onOpenDrawer: () -> Unit,
    onOpenNotebook: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val db = state.database
    val activeView = state.activeView

    DisposableEffect(viewModel) {
        viewModel.onScreenActive(true)
        onDispose { viewModel.onScreenActive(false) }
    }

    var showSearch by remember { mutableStateOf(false) }
    var showPropertyManager by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showGroupDialog by remember { mutableStateOf(false) }
    var confirmDeleteView by remember { mutableStateOf<SavedDatabaseView?>(null) }
    var showVisibilityMenu by remember { mutableStateOf(false) }
    var showAddViewDialog by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var editingAppearance by remember { mutableStateOf(false) }
    var editingRow by remember { mutableStateOf<RowModel?>(null) }
    var showQuickAddRow by remember { mutableStateOf(false) }
    var quickAddInitialProps by remember { mutableStateOf<Map<String, CellValue>>(emptyMap()) }
    var quickAddTitle by remember { mutableStateOf("") }
    var renameViewTarget by remember { mutableStateOf<SavedDatabaseView?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (db != null) {
                FloatingActionButton(
                    onClick = {
                        quickAddTitle = ""
                        quickAddInitialProps = emptyMap()
                        showQuickAddRow = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New row")
                }
            }
        }
    ) { innerPadding ->
        if (db == null || activeView == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (state.isLoaded) "Database not found" else "Loading database…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top bar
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
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = parseHexColor(db.colorHex).copy(alpha = 0.16f),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(db.icon, fontSize = 18.sp)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                db.name,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${state.filteredRowCount}" +
                                    if (state.filteredRowCount != state.allRowCount) " of ${state.allRowCount} items"
                                    else if (state.allRowCount == 1) " item" else " items",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { showSearch = !showSearch }) {
                            Icon(if (showSearch) Icons.Default.Close else Icons.Default.Search, contentDescription = "Search")
                        }
                        IconButton(onClick = { showPropertyManager = true }) {
                            Icon(Icons.Default.Tune, contentDescription = "Manage Properties")
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Edit Name & Icon") },
                                    onClick = { showMoreMenu = false; editingAppearance = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (db.showInCalendar) "Hide from Calendar" else "Show on Calendar") },
                                    onClick = { showMoreMenu = false; viewModel.setShowInCalendar(!db.showInCalendar) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Manage Properties") },
                                    onClick = { showMoreMenu = false; showPropertyManager = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename Current View") },
                                    onClick = { showMoreMenu = false; renameViewTarget = activeView }
                                )
                                if (state.views.size > 1) {
                                    DropdownMenuItem(
                                        text = { Text("Delete Current View") },
                                        onClick = { showMoreMenu = false; confirmDeleteView = activeView }
                                    )
                                }
                            }
                        }
                    }

                    if (showSearch) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = state.searchQuery,
                            onValueChange = { viewModel.setSearchQuery(it) },
                            placeholder = { Text("Search rows…") },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    // Saved views strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.views.forEach { v ->
                            val selected = v.id == activeView.id
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.selectView(v.id) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = when (v.layout) {
                                            DatabaseViewLayout.TABLE -> Icons.Default.TableChart
                                            DatabaseViewLayout.BOARD -> Icons.Default.ViewColumn
                                            DatabaseViewLayout.LIST -> Icons.AutoMirrored.Filled.ViewList
                                            DatabaseViewLayout.CALENDAR -> Icons.Default.CalendarMonth
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text(v.name, maxLines = 1) }
                            )
                        }
                        FilterChip(
                            selected = false,
                            onClick = { showAddViewDialog = true },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("View") }
                        )
                    }

                    // View controls bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val filterCount = activeView.filters.size
                        FilterChip(
                            selected = filterCount > 0,
                            onClick = { showFilterDialog = true },
                            leadingIcon = { Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(15.dp)) },
                            label = { Text(if (filterCount > 0) "Filter ($filterCount)" else "Filter") }
                        )
                        val sortCount = activeView.sorts.size
                        FilterChip(
                            selected = sortCount > 0,
                            onClick = { showSortDialog = true },
                            leadingIcon = { Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(15.dp)) },
                            label = { Text(if (sortCount > 0) "Sort ($sortCount)" else "Sort") }
                        )
                        val groupProp = state.schema.properties.firstOrNull { it.id == activeView.groupByPropertyId }
                        val groupLabel = when {
                            groupProp == null -> "Group"
                            groupProp.type == PropertyType.DATE || groupProp.type == PropertyType.DUE_COUNTDOWN ->
                                "${groupProp.name} · ${activeView.dateGroupGranularity.displayName}"
                            else -> "Group: ${groupProp.name}"
                        }
                        FilterChip(
                            selected = groupProp != null,
                            onClick = { showGroupDialog = true },
                            leadingIcon = { Icon(Icons.Default.GroupWork, contentDescription = null, modifier = Modifier.size(15.dp)) },
                            label = { Text(groupLabel) }
                        )
                        Box {
                            FilterChip(
                                selected = false,
                                onClick = { showVisibilityMenu = true },
                                leadingIcon = { Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                label = { Text("Columns") }
                            )
                            DropdownMenu(expanded = showVisibilityMenu, onDismissRequest = { showVisibilityMenu = false }) {
                                state.schema.properties.forEach { prop ->
                                    val visible = activeView.visiblePropertyIds.isEmpty() || prop.id in activeView.visiblePropertyIds
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Checkbox(checked = visible, onCheckedChange = null)
                                                Spacer(Modifier.width(8.dp))
                                                Text(prop.name)
                                            }
                                        },
                                        onClick = { viewModel.togglePropertyVisibility(prop.id) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Content body
            when (activeView.layout) {
                DatabaseViewLayout.TABLE -> DatabaseTableView(
                    groups = state.groups,
                    allRows = state.allRows,
                    activeView = activeView,
                    schema = state.schema,
                    visibleProps = state.visibleProperties,
                    groupCalculations = state.groupCalculations,
                    overallCalculations = state.overallCalculations,
                    notebookMap = state.notebookMap,
                    todayEpochDay = state.todayEpochDay,
                    onRowClick = { editingRow = it },
                    onUpdateCell = viewModel::updateCell,
                    onSetCalculation = viewModel::setColumnCalculation,
                    onOpenNotebook = { row, prop ->
                        viewModel.openOrCreateRowNotebook(row.id, prop.id, row.title, onOpenNotebook)
                    },
                    onAddRow = {
                        quickAddTitle = ""
                        quickAddInitialProps = emptyMap()
                        showQuickAddRow = true
                    },
                    onAddProperty = { showPropertyManager = true }
                )

                DatabaseViewLayout.BOARD -> DatabaseBoardView(
                    groups = state.groups,
                    activeView = activeView,
                    schema = state.schema,
                    visibleProps = state.visibleProperties,
                    groupCalculations = state.groupCalculations,
                    notebookMap = state.notebookMap,
                    todayEpochDay = state.todayEpochDay,
                    groupProperty = state.schema.properties.firstOrNull { it.id == activeView.groupByPropertyId },
                    onRowClick = { editingRow = it },
                    onSetCalculation = viewModel::setColumnCalculation,
                    onOpenNotebook = { row, prop ->
                        viewModel.openOrCreateRowNotebook(row.id, prop.id, row.title, onOpenNotebook)
                    },
                    onAddRowInGroup = { group ->
                        val groupProp = state.schema.properties.firstOrNull { it.id == activeView.groupByPropertyId }
                        val initial = mutableMapOf<String, CellValue>()
                        if (groupProp != null && group.optionId != null) {
                            when (groupProp.type) {
                                PropertyType.SELECT, PropertyType.STATUS -> initial[groupProp.id] = CellValue(optionId = group.optionId)
                                PropertyType.MULTI_SELECT -> initial[groupProp.id] = CellValue(optionIds = listOf(group.optionId))
                                else -> Unit
                            }
                        }
                        quickAddTitle = ""
                        quickAddInitialProps = initial
                        showQuickAddRow = true
                    }
                )

                DatabaseViewLayout.LIST -> DatabaseListView(
                    groups = state.groups,
                    activeView = activeView,
                    schema = state.schema,
                    visibleProps = state.visibleProperties,
                    groupCalculations = state.groupCalculations,
                    notebookMap = state.notebookMap,
                    todayEpochDay = state.todayEpochDay,
                    onRowClick = { editingRow = it },
                    onUpdateCell = viewModel::updateCell,
                    onSetCalculation = viewModel::setColumnCalculation,
                    onOpenNotebook = { row, prop ->
                        viewModel.openOrCreateRowNotebook(row.id, prop.id, row.title, onOpenNotebook)
                    }
                )

                DatabaseViewLayout.CALENDAR -> DatabaseCalendarView(
                    rows = state.allRows,
                    schema = state.schema,
                    datePropertyId = activeView.calendarDatePropertyId
                        ?: state.schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id,
                    accentColor = parseHexColor(db.colorHex),
                    isWideScreen = isWideScreen,
                    onRowClick = { editingRow = it },
                    onAddRowOnDate = { epochDay ->
                        val dateProp = activeView.calendarDatePropertyId?.let { id ->
                            state.schema.properties.firstOrNull { it.id == id }
                        } ?: state.schema.properties.firstOrNull { it.type == PropertyType.DATE }
                        quickAddTitle = ""
                        quickAddInitialProps = if (dateProp != null) {
                            mapOf(dateProp.id to CellValue(dateEpochDay = epochDay))
                        } else emptyMap()
                        showQuickAddRow = true
                    }
                )
            }
        }
    }

    if (showQuickAddRow) {
        AlertDialog(
            onDismissRequest = { showQuickAddRow = false },
            title = { Text("New Item") },
            text = {
                OutlinedTextField(
                    value = quickAddTitle,
                    onValueChange = { quickAddTitle = it },
                    label = { Text("Title") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createRow(quickAddTitle, quickAddInitialProps)
                    showQuickAddRow = false
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showQuickAddRow = false }) { Text("Cancel") } }
        )
    }

    editingRow?.let { target ->
        val freshRow = state.unfilteredRowsById[target.id] ?: target
        RowDetailDialog(
            row = freshRow,
            schema = state.schema,
            notebookMap = state.notebookMap,
            todayEpochDay = state.todayEpochDay,
            onDismiss = { editingRow = null },
            onSave = { title, props -> viewModel.updateRow(freshRow.id, title, props) },
            onDelete = { viewModel.deleteRow(freshRow.id) },
            onSaveAndOpenNotebook = { title, props, propId ->
                editingRow = null
                viewModel.saveRowAndOpenNotebook(freshRow.id, title, props, propId, onOpenNotebook)
            },
            onUnlinkNotebook = { propId -> viewModel.unlinkNotebook(freshRow.id, propId) },
            onAddOption = viewModel::addOptionToProperty
        )
    }

    if (showPropertyManager) {
        PropertyManagerDialog(
            schema = state.schema,
            onDismiss = { showPropertyManager = false },
            onAddProperty = viewModel::addProperty,
            onUpdateProperty = viewModel::updateProperty,
            onDeleteProperty = viewModel::deleteProperty,
            onMoveProperty = viewModel::moveProperty
        )
    }

    if (showFilterDialog && activeView != null) {
        FilterEditorDialog(
            schema = state.schema,
            initialFilters = activeView.filters,
            onDismiss = { showFilterDialog = false },
            onApply = viewModel::setFilters
        )
    }

    if (showSortDialog && activeView != null) {
        SortEditorDialog(
            schema = state.schema,
            initialSorts = activeView.sorts,
            onDismiss = { showSortDialog = false },
            onApply = viewModel::setSorts
        )
    }

    if (showGroupDialog && activeView != null) {
        GroupEditorDialog(
            schema = state.schema,
            activeView = activeView,
            onDismiss = { showGroupDialog = false },
            onApply = viewModel::setGrouping
        )
    }

    if (showAddViewDialog) {
        AddViewDialog(
            onDismiss = { showAddViewDialog = false },
            onCreate = viewModel::addView
        )
    }

    if (editingAppearance && db != null) {
        CreateDatabaseDialog(
            dialogTitle = "Edit Database",
            initialName = db.name,
            initialIcon = db.icon,
            initialColor = db.colorHex,
            showTemplates = false,
            onDismiss = { editingAppearance = false },
            onConfirm = { name, icon, color, _ ->
                viewModel.updateDatabaseAppearance(name, icon, color)
                editingAppearance = false
            }
        )
    }

    renameViewTarget?.let { target ->
        var newName by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameViewTarget = null },
            title = { Text("Rename View") },
            text = {
                OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                Button(onClick = { viewModel.renameView(target.id, newName); renameViewTarget = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameViewTarget = null }) { Text("Cancel") } }
        )
    }

    confirmDeleteView?.let { target ->
        ConfirmDeleteDialog(
            title = "Delete View?",
            message = "Delete view \"${target.name}\"? Your database entries will not be deleted.",
            onConfirm = {
                viewModel.deleteView(target.id)
                confirmDeleteView = null
            },
            onDismiss = { confirmDeleteView = null }
        )
    }
}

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
private fun DatabaseTableView(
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
private fun GroupHeaderBar(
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
private fun CalculationPill(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DatabaseBoardView(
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
private fun DatabaseListView(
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
private fun DatabaseCalendarView(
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

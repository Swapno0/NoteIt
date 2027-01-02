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

@Composable
fun DatabaseScreen(
    viewModel: DatabaseViewModel,
    isWideScreen: Boolean,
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

package com.noteit.app.ui.databases

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.model.CellValue
import com.noteit.app.model.ColumnCalculation
import com.noteit.app.model.DatabaseFilterRule
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseSortRule
import com.noteit.app.model.DatabaseViewLayout
import com.noteit.app.model.DateGroupGranularity
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RowGroup
import com.noteit.app.model.RowModel
import com.noteit.app.model.SavedDatabaseView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

data class NotebookMeta(
    val id: String,
    val title: String,
    val pageCount: Int
)

data class DatabaseUiState(
    val database: UserDatabaseEntity? = null,
    val schema: DatabaseSchema = DatabaseSchema(),
    val views: List<SavedDatabaseView> = emptyList(),
    val activeView: SavedDatabaseView? = null,
    val allRowCount: Int = 0,
    val filteredRowCount: Int = 0,
    val groups: List<RowGroup> = emptyList(),
    val allRows: List<RowModel> = emptyList(),
    val visibleProperties: List<DatabaseProperty> = emptyList(),
    val notebookMap: Map<String, NotebookMeta> = emptyMap(),
    val searchQuery: String = "",
    val todayEpochDay: Long = LocalDate.now().toEpochDay(),
    val isLoaded: Boolean = false
)

class DatabaseViewModel(
    private val container: AppContainer,
    private val databaseId: String
) : ViewModel() {

    private val plannerRepo = container.plannerRepository
    private val noteRepo = container.noteRepository

    private val _activeViewId = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")

    val uiState: StateFlow<DatabaseUiState> = combine(
        plannerRepo.observeDatabase(databaseId),
        plannerRepo.observeRows(databaseId),
        noteRepo.observeNotebooks(),
        _activeViewId,
        _searchQuery
    ) { dbEntity, rowEntities, notebooks, requestedViewId, search ->
        if (dbEntity == null) {
            return@combine DatabaseUiState(isLoaded = true)
        }
        val schema = PlannerSerializer.decodeSchema(dbEntity.schemaJson)
        val views = PlannerSerializer.decodeViews(dbEntity.viewsJson).ifEmpty {
            listOf(
                SavedDatabaseView(
                    id = "view-default",
                    name = "Table",
                    layout = DatabaseViewLayout.TABLE,
                    visiblePropertyIds = schema.properties.map { it.id }
                )
            )
        }
        val activeView = views.firstOrNull { it.id == requestedViewId } ?: views.first()
        val today = LocalDate.now().toEpochDay()

        val rowModels = rowEntities.map { r ->
            RowModel(
                id = r.id,
                databaseId = r.databaseId,
                title = r.title,
                props = PlannerSerializer.decodeProps(r.propsJson),
                sortOrder = r.sortOrder,
                createdAt = r.createdAt,
                updatedAt = r.updatedAt
            )
        }

        val query = search.trim()
        val searched = if (query.isEmpty()) {
            rowModels
        } else {
            rowModels.filter { row ->
                row.title.contains(query, ignoreCase = true) ||
                    row.props.values.any { cell ->
                        cell.text?.contains(query, ignoreCase = true) == true
                    }
            }
        }

        val filtered = PlannerEngine.applyFilters(searched, schema, activeView.filters, today)
        val sorted = PlannerEngine.applySorts(filtered, schema, activeView.sorts, today)
        val groups = PlannerEngine.groupRows(
            rows = sorted,
            schema = schema,
            groupByPropertyId = activeView.groupByPropertyId,
            dateGranularity = activeView.dateGroupGranularity,
            hideEmptyGroups = activeView.hideEmptyGroups,
            subGroupByPropertyId = if (activeView.layout == DatabaseViewLayout.BOARD) activeView.subGroupByPropertyId else null,
            todayEpochDay = today
        )

        val propById = schema.properties.associateBy { it.id }
        val visibleProps = if (activeView.visiblePropertyIds.isEmpty()) {
            schema.properties
        } else {
            activeView.visiblePropertyIds.mapNotNull { propById[it] }
                .ifEmpty { schema.properties }
        }
        val nbMap = notebooks.associate { nb ->
            nb.id to NotebookMeta(nb.id, nb.title, nb.pageCount)
        }

        DatabaseUiState(
            database = dbEntity,
            schema = schema,
            views = views,
            activeView = activeView,
            allRowCount = rowModels.size,
            filteredRowCount = sorted.size,
            groups = groups,
            allRows = sorted,
            visibleProperties = visibleProps,
            notebookMap = nbMap,
            searchQuery = search,
            todayEpochDay = today,
            isLoaded = true
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DatabaseUiState())

    fun selectView(viewId: String) {
        _activeViewId.value = viewId
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun addView(name: String, layout: DatabaseViewLayout) {
        viewModelScope.launch {
            val state = uiState.value
            val defaultGroupProp = if (layout == DatabaseViewLayout.BOARD) {
                state.schema.properties.firstOrNull {
                    it.type == PropertyType.STATUS || it.type == PropertyType.SELECT
                }?.id
            } else null
            val defaultDateProp = if (layout == DatabaseViewLayout.CALENDAR) {
                state.schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            } else null
            val newView = SavedDatabaseView(
                id = "view-${UUID.randomUUID()}",
                name = name.trim().ifEmpty { layout.displayName },
                layout = layout,
                visiblePropertyIds = state.schema.properties.map { it.id },
                groupByPropertyId = defaultGroupProp,
                calendarDatePropertyId = defaultDateProp
            )
            plannerRepo.updateViews(databaseId, state.views + newView)
            _activeViewId.value = newView.id
        }
    }

    fun renameView(viewId: String, newName: String) {
        updateView(viewId) { it.copy(name = newName.trim().ifEmpty { it.name }) }
    }

    fun deleteView(viewId: String) {
        viewModelScope.launch {
            val views = uiState.value.views
            if (views.size <= 1) return@launch
            val next = views.filterNot { it.id == viewId }
            plannerRepo.updateViews(databaseId, next)
            if (_activeViewId.value == viewId) {
                _activeViewId.value = next.firstOrNull()?.id
            }
        }
    }

    fun updateActiveView(transform: (SavedDatabaseView) -> SavedDatabaseView) {
        val active = uiState.value.activeView ?: return
        updateView(active.id, transform)
    }

    private fun updateView(viewId: String, transform: (SavedDatabaseView) -> SavedDatabaseView) {
        viewModelScope.launch {
            val views = uiState.value.views
            val updated = views.map { if (it.id == viewId) transform(it) else it }
            plannerRepo.updateViews(databaseId, updated)
        }
    }

    fun togglePropertyVisibility(propertyId: String) {
        updateActiveView { view ->
            val current = view.visiblePropertyIds.ifEmpty { uiState.value.schema.properties.map { it.id } }
            val next = if (propertyId in current) {
                if (current.size <= 1) current else current - propertyId
            } else {
                current + propertyId
            }
            view.copy(visiblePropertyIds = next)
        }
    }

    fun setFilters(filters: List<DatabaseFilterRule>) {
        updateActiveView { it.copy(filters = filters) }
    }

    fun setSorts(sorts: List<DatabaseSortRule>) {
        updateActiveView { it.copy(sorts = sorts) }
    }

    fun setGrouping(
        groupByPropertyId: String?,
        dateGranularity: DateGroupGranularity,
        subGroupByPropertyId: String?,
        hideEmptyGroups: Boolean
    ) {
        updateActiveView {
            it.copy(
                groupByPropertyId = groupByPropertyId,
                dateGroupGranularity = dateGranularity,
                subGroupByPropertyId = subGroupByPropertyId,
                hideEmptyGroups = hideEmptyGroups
            )
        }
    }

    fun setColumnCalculation(propertyId: String, calculation: ColumnCalculation) {
        updateActiveView { view ->
            val next = view.columnCalculations.toMutableMap()
            next[propertyId] = calculation
            view.copy(columnCalculations = next)
        }
    }

    fun setLayout(layout: DatabaseViewLayout) {
        updateActiveView { view ->
            val groupProp = if (layout == DatabaseViewLayout.BOARD && view.groupByPropertyId == null) {
                uiState.value.schema.properties.firstOrNull {
                    it.type == PropertyType.STATUS || it.type == PropertyType.SELECT
                }?.id
            } else view.groupByPropertyId
            val calDate = if (layout == DatabaseViewLayout.CALENDAR && view.calendarDatePropertyId == null) {
                uiState.value.schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            } else view.calendarDatePropertyId
            view.copy(layout = layout, groupByPropertyId = groupProp, calendarDatePropertyId = calDate)
        }
    }

    // region Properties
    fun addProperty(property: DatabaseProperty) {
        viewModelScope.launch {
            val schema = uiState.value.schema
            val nextProps = schema.properties + property.copy(sortOrder = schema.properties.size)
            plannerRepo.updateSchema(databaseId, DatabaseSchema(nextProps))
            // Make newly added property visible in the active view
            val active = uiState.value.activeView
            if (active != null && active.visiblePropertyIds.isNotEmpty() && property.id !in active.visiblePropertyIds) {
                val updatedViews = uiState.value.views.map { v ->
                    if (v.id == active.id) v.copy(visiblePropertyIds = v.visiblePropertyIds + property.id) else v
                }
                plannerRepo.updateViews(databaseId, updatedViews)
            }
        }
    }

    fun updateProperty(updatedProp: DatabaseProperty) {
        viewModelScope.launch {
            val schema = uiState.value.schema
            val nextProps = schema.properties.map { if (it.id == updatedProp.id) updatedProp else it }
            plannerRepo.updateSchema(databaseId, DatabaseSchema(nextProps))
        }
    }

    fun deleteProperty(propertyId: String) {
        viewModelScope.launch {
            val schema = uiState.value.schema
            val target = schema.properties.firstOrNull { it.id == propertyId } ?: return@launch
            if (target.type == PropertyType.TITLE) return@launch
            val nextProps = schema.properties.filterNot { it.id == propertyId }
            plannerRepo.updateSchema(databaseId, DatabaseSchema(nextProps))
        }
    }

    fun moveProperty(propertyId: String, delta: Int) {
        viewModelScope.launch {
            val list = uiState.value.schema.properties.toMutableList()
            val idx = list.indexOfFirst { it.id == propertyId }
            val targetIdx = idx + delta
            if (idx == -1 || targetIdx !in list.indices) return@launch
            val item = list.removeAt(idx)
            list.add(targetIdx, item)
            plannerRepo.updateSchema(databaseId, DatabaseSchema(list))
        }
    }

    fun addOptionToProperty(propertyId: String, option: PropertyOption) {
        viewModelScope.launch {
            val schema = uiState.value.schema
            val nextProps = schema.properties.map { prop ->
                if (prop.id == propertyId) {
                    prop.copy(options = prop.options + option)
                } else prop
            }
            plannerRepo.updateSchema(databaseId, DatabaseSchema(nextProps))
        }
    }
    // endregion

    // region Rows
    fun createRow(
        title: String,
        initialProps: Map<String, CellValue> = emptyMap(),
        onCreated: ((String) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val created = plannerRepo.createRow(databaseId, title, initialProps)
            if (created != null) onCreated?.invoke(created.id)
        }
    }

    fun updateRow(rowId: String, title: String, props: Map<String, CellValue>) {
        viewModelScope.launch {
            plannerRepo.updateRow(databaseId, rowId, title, props)
        }
    }

    fun updateCell(rowId: String, property: DatabaseProperty, value: CellValue?) {
        viewModelScope.launch {
            plannerRepo.updateRowCell(databaseId, rowId, property, value)
        }
    }

    fun deleteRow(rowId: String) {
        viewModelScope.launch {
            plannerRepo.deleteRow(databaseId, rowId)
        }
    }

    fun openOrCreateRowNotebook(
        rowId: String,
        propertyId: String,
        defaultTitle: String? = null,
        onOpenNotebook: (String) -> Unit
    ) {
        viewModelScope.launch {
            val nbId = plannerRepo.createOrGetNotebookForCell(
                databaseId = databaseId,
                rowId = rowId,
                propertyId = propertyId,
                defaultTitle = defaultTitle
            )
            if (nbId != null) onOpenNotebook(nbId)
        }
    }

    fun unlinkNotebook(rowId: String, propertyId: String) {
        viewModelScope.launch {
            plannerRepo.unlinkNotebookFromCell(databaseId, rowId, propertyId)
        }
    }

    fun updateDatabaseAppearance(name: String, icon: String, colorHex: String) {
        viewModelScope.launch {
            plannerRepo.updateDatabaseAppearance(databaseId, name, icon, colorHex)
        }
    }

    fun setShowInCalendar(show: Boolean) {
        viewModelScope.launch {
            plannerRepo.setDatabaseShowInCalendar(databaseId, show)
        }
    }

    fun onScreenActive(active: Boolean) {
        if (active) {
            container.driveSyncManager.setPlannerActive(true)
        } else {
            container.driveSyncManager.requestSyncAfterPlannerExit()
        }
    }
    // endregion
}

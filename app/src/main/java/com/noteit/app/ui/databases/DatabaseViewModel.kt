package com.noteit.app.ui.databases

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.model.CalculationResult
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
    val unfilteredRowsById: Map<String, RowModel> = emptyMap(),
    val groupCalculations: Map<String, Map<String, CalculationResult>> = emptyMap(),
    val overallCalculations: Map<String, CalculationResult> = emptyMap(),
    val visibleProperties: List<DatabaseProperty> = emptyList(),
    val notebookMap: Map<String, NotebookMeta> = emptyMap(),
    val searchQuery: String = "",
    val todayEpochDay: Long = LocalDate.now().toEpochDay(),
    val isLoaded: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val plannerRepo = container.plannerRepository
    private val noteRepo = container.noteRepository

    private val _databaseId = MutableStateFlow<String?>(null)
    private val _activeViewId = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")
    private val lastActiveViewIdByDb = mutableMapOf<String, String>()

    private data class CachedDecodedRow(
        val updatedAt: Long,
        val propsHash: Int,
        val model: RowModel
    )

    private val notebookMapFlow = noteRepo.observeNotebooks().map { notebooks ->
        notebooks.associate { nb ->
            nb.id to NotebookMeta(nb.id, nb.title, nb.pageCount)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private data class ViewParams(
        val requestedViewId: String?,
        val search: String,
        val todayEpochDay: Long
    )

    val uiState: StateFlow<DatabaseUiState> = _databaseId.flatMapLatest { dbId ->
        if (dbId == null) {
            return@flatMapLatest flowOf(DatabaseUiState())
        }
        // Per-database decode cache so search, view switching, and unrelated notebook edits
        // never re-parse unchanged row JSON payloads.
        val rowDecodeCache = mutableMapOf<String, CachedDecodedRow>()
        val decodedRowsFlow = plannerRepo.observeRows(dbId).map { rowEntities ->
            val liveIds = HashSet<String>(rowEntities.size)
            val decoded = rowEntities.map { r ->
                liveIds.add(r.id)
                val propsHash = r.propsJson.hashCode()
                val cached = rowDecodeCache[r.id]
                if (cached != null &&
                    cached.updatedAt == r.updatedAt &&
                    cached.propsHash == propsHash &&
                    cached.model.title == r.title &&
                    cached.model.sortOrder == r.sortOrder
                ) {
                    cached.model
                } else {
                    RowModel(
                        id = r.id,
                        databaseId = r.databaseId,
                        title = r.title,
                        props = PlannerSerializer.decodeProps(r.propsJson),
                        sortOrder = r.sortOrder,
                        createdAt = r.createdAt,
                        updatedAt = r.updatedAt
                    ).also { model ->
                        rowDecodeCache[r.id] = CachedDecodedRow(r.updatedAt, propsHash, model)
                    }
                }
            }
            rowDecodeCache.keys.retainAll(liveIds)
            decoded
        }.flowOn(Dispatchers.Default)

        combine(
            plannerRepo.observeDatabase(dbId),
            decodedRowsFlow,
            notebookMapFlow,
            combine(_activeViewId, _searchQuery, container.todayEpochDay) { vId, search, today ->
                ViewParams(vId, search, today)
            }
        ) { dbEntity, rowModels, nbMap, params ->
            if (dbEntity == null) {
                return@combine DatabaseUiState(isLoaded = true, todayEpochDay = params.todayEpochDay)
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
            val activeView = views.firstOrNull { it.id == params.requestedViewId } ?: views.first()
            val today = params.todayEpochDay

            val query = params.search.trim()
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

            // Precompute all group & overall column calculations off the Main Thread.
            val groupCalcs = HashMap<String, Map<String, CalculationResult>>(groups.size)
            groups.forEach { group ->
                val perProp = HashMap<String, CalculationResult>()
                visibleProps.forEach { prop ->
                    val calc = PlannerEngine.effectiveCalculationFor(prop, activeView)
                    if (calc != ColumnCalculation.NONE) {
                        PlannerEngine.computeColumnCalculation(group.rows, prop, calc, schema)?.let { res ->
                            perProp[prop.id] = res
                        }
                    }
                }
                groupCalcs[group.key] = perProp
            }
            val overallCalcs = HashMap<String, CalculationResult>()
            visibleProps.forEach { prop ->
                val calc = PlannerEngine.effectiveCalculationFor(prop, activeView)
                if (calc != ColumnCalculation.NONE) {
                    PlannerEngine.computeColumnCalculation(sorted, prop, calc, schema)?.let { res ->
                        overallCalcs[prop.id] = res
                    }
                }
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
                unfilteredRowsById = rowModels.associateBy { it.id },
                groupCalculations = groupCalcs,
                overallCalculations = overallCalcs,
                visibleProperties = visibleProps,
                notebookMap = nbMap,
                searchQuery = params.search,
                todayEpochDay = today,
                isLoaded = true
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DatabaseUiState())

    fun selectDatabase(id: String) {
        if (_databaseId.value == id) return
        _databaseId.value = id
        _activeViewId.value = lastActiveViewIdByDb[id]
        _searchQuery.value = ""
    }

    fun selectView(viewId: String) {
        _activeViewId.value = viewId
        _databaseId.value?.let { dbId ->
            lastActiveViewIdByDb[dbId] = viewId
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun addView(name: String, layout: DatabaseViewLayout) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            val newViewId = "view-${UUID.randomUUID()}"
            plannerRepo.mutateViews(dbId) { schema, views ->
                val defaultGroupProp = if (layout == DatabaseViewLayout.BOARD) {
                    schema.properties.firstOrNull {
                        it.type == PropertyType.STATUS || it.type == PropertyType.SELECT
                    }?.id
                } else null
                val defaultDateProp = if (layout == DatabaseViewLayout.CALENDAR) {
                    schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
                } else null
                val newView = SavedDatabaseView(
                    id = newViewId,
                    name = name.trim().ifEmpty { layout.displayName },
                    layout = layout,
                    visiblePropertyIds = schema.properties.map { it.id },
                    groupByPropertyId = defaultGroupProp,
                    calendarDatePropertyId = defaultDateProp
                )
                views + newView
            }
            if (_databaseId.value == dbId) {
                selectView(newViewId)
            }
        }
    }

    fun renameView(viewId: String, newName: String) {
        updateView(viewId) { _, view -> view.copy(name = newName.trim().ifEmpty { view.name }) }
    }

    fun deleteView(viewId: String) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            var fallbackViewId: String? = null
            plannerRepo.mutateViews(dbId) { _, views ->
                if (views.size <= 1) {
                    views
                } else {
                    val next = views.filterNot { it.id == viewId }
                    fallbackViewId = next.firstOrNull()?.id
                    next
                }
            }
            if (_databaseId.value == dbId && _activeViewId.value == viewId && fallbackViewId != null) {
                selectView(fallbackViewId!!)
            }
        }
    }

    fun updateActiveView(transform: (DatabaseSchema, SavedDatabaseView) -> SavedDatabaseView) {
        val activeId = uiState.value.activeView?.id ?: return
        updateView(activeId, transform)
    }

    private fun updateView(
        viewId: String,
        transform: (DatabaseSchema, SavedDatabaseView) -> SavedDatabaseView
    ) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.mutateViews(dbId) { schema, views ->
                views.map { if (it.id == viewId) transform(schema, it) else it }
            }
        }
    }

    fun togglePropertyVisibility(propertyId: String) {
        updateActiveView { schema, view ->
            val current = view.visiblePropertyIds.ifEmpty { schema.properties.map { it.id } }
            val next = if (propertyId in current) {
                if (current.size <= 1) current else current - propertyId
            } else {
                current + propertyId
            }
            view.copy(visiblePropertyIds = next)
        }
    }

    fun setFilters(filters: List<DatabaseFilterRule>) {
        updateActiveView { _, view -> view.copy(filters = filters) }
    }

    fun setSorts(sorts: List<DatabaseSortRule>) {
        updateActiveView { _, view -> view.copy(sorts = sorts) }
    }

    fun setGrouping(
        groupByPropertyId: String?,
        dateGranularity: DateGroupGranularity,
        subGroupByPropertyId: String?,
        hideEmptyGroups: Boolean
    ) {
        updateActiveView { _, view ->
            view.copy(
                groupByPropertyId = groupByPropertyId,
                dateGroupGranularity = dateGranularity,
                subGroupByPropertyId = subGroupByPropertyId,
                hideEmptyGroups = hideEmptyGroups
            )
        }
    }

    fun setColumnCalculation(propertyId: String, calculation: ColumnCalculation) {
        updateActiveView { _, view ->
            val next = view.columnCalculations.toMutableMap()
            next[propertyId] = calculation
            view.copy(columnCalculations = next)
        }
    }

    fun setLayout(layout: DatabaseViewLayout) {
        updateActiveView { schema, view ->
            val groupProp = if (layout == DatabaseViewLayout.BOARD && view.groupByPropertyId == null) {
                schema.properties.firstOrNull {
                    it.type == PropertyType.STATUS || it.type == PropertyType.SELECT
                }?.id
            } else view.groupByPropertyId
            val calDate = if (layout == DatabaseViewLayout.CALENDAR && view.calendarDatePropertyId == null) {
                schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            } else view.calendarDatePropertyId
            view.copy(layout = layout, groupByPropertyId = groupProp, calendarDatePropertyId = calDate)
        }
    }

    // region Properties
    fun addProperty(property: DatabaseProperty) {
        val dbId = _databaseId.value ?: return
        val activeViewId = uiState.value.activeView?.id
        viewModelScope.launch {
            plannerRepo.mutateSchema(dbId, makeVisibleInViewId = activeViewId) { schema ->
                val nextProps = schema.properties + property.copy(sortOrder = schema.properties.size)
                DatabaseSchema(nextProps)
            }
        }
    }

    fun updateProperty(updatedProp: DatabaseProperty) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.mutateSchema(dbId) { schema ->
                val nextProps = schema.properties.map { if (it.id == updatedProp.id) updatedProp else it }
                DatabaseSchema(nextProps)
            }
        }
    }

    fun deleteProperty(propertyId: String) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.mutateSchema(dbId) { schema ->
                val target = schema.properties.firstOrNull { it.id == propertyId } ?: return@mutateSchema schema
                if (target.type == PropertyType.TITLE) return@mutateSchema schema
                DatabaseSchema(schema.properties.filterNot { it.id == propertyId })
            }
        }
    }

    fun moveProperty(propertyId: String, delta: Int) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.mutateSchema(dbId) { schema ->
                val list = schema.properties.toMutableList()
                val idx = list.indexOfFirst { it.id == propertyId }
                val targetIdx = idx + delta
                if (idx == -1 || targetIdx !in list.indices) return@mutateSchema schema
                val item = list.removeAt(idx)
                list.add(targetIdx, item)
                DatabaseSchema(list)
            }
        }
    }

    fun addOptionToProperty(propertyId: String, option: PropertyOption) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.mutateSchema(dbId) { schema ->
                val nextProps = schema.properties.map { prop ->
                    if (prop.id == propertyId) {
                        prop.copy(options = prop.options + option)
                    } else prop
                }
                DatabaseSchema(nextProps)
            }
        }
    }
    // endregion

    // region Rows
    fun createRow(
        title: String,
        initialProps: Map<String, CellValue> = emptyMap(),
        onCreated: ((String) -> Unit)? = null
    ) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            val created = plannerRepo.createRow(dbId, title, initialProps)
            if (created != null) onCreated?.invoke(created.id)
        }
    }

    fun updateRow(rowId: String, title: String, props: Map<String, CellValue>) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.updateRow(dbId, rowId, title, props)
        }
    }

    fun updateCell(rowId: String, property: DatabaseProperty, value: CellValue?) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.updateRowCell(dbId, rowId, property, value)
        }
    }

    fun deleteRow(rowId: String) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.deleteRow(dbId, rowId)
        }
    }

    fun saveRowAndOpenNotebook(
        rowId: String,
        title: String,
        props: Map<String, CellValue>,
        propertyId: String,
        onOpenNotebook: (String) -> Unit
    ) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            val nbId = plannerRepo.saveRowAndCreateOrGetNotebook(
                databaseId = dbId,
                rowId = rowId,
                title = title,
                props = props,
                propertyId = propertyId
            )
            if (nbId != null) onOpenNotebook(nbId)
        }
    }

    fun openOrCreateRowNotebook(
        rowId: String,
        propertyId: String,
        defaultTitle: String? = null,
        onOpenNotebook: (String) -> Unit
    ) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            val nbId = plannerRepo.createOrGetNotebookForCell(
                databaseId = dbId,
                rowId = rowId,
                propertyId = propertyId,
                defaultTitle = defaultTitle
            )
            if (nbId != null) onOpenNotebook(nbId)
        }
    }

    fun unlinkNotebook(rowId: String, propertyId: String) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.unlinkNotebookFromCell(dbId, rowId, propertyId)
        }
    }

    fun updateDatabaseAppearance(name: String, icon: String, colorHex: String) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.updateDatabaseAppearance(dbId, name, icon, colorHex)
        }
    }

    fun setShowInCalendar(show: Boolean) {
        val dbId = _databaseId.value ?: return
        viewModelScope.launch {
            plannerRepo.setDatabaseShowInCalendar(dbId, show)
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

package com.noteit.app.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.data.repository.DeviceCalendarEvent
import com.noteit.app.data.repository.DeviceCalendarInfo
import com.noteit.app.model.CellValue
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.RowModel
import com.noteit.app.model.StatusGroup
import com.noteit.app.model.TimelineEventItem
import com.noteit.app.ui.databases.NotebookMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

enum class CalendarViewMode(val displayName: String) {
    MONTH("Month"),
    WEEK("Week"),
    AGENDA("Agenda")
}

data class CalendarLayer(
    val id: String,
    val name: String,
    val icon: String,
    val colorHex: String,
    val isEventsLayer: Boolean,
    val isVisible: Boolean,
    val isGoogleCalendar: Boolean = false,
    val accountName: String = "",
    val isPrimary: Boolean = false,
    val isWritable: Boolean = true
)

data class UnifiedCalendarItem(
    val uniqueKey: String,
    val sourceId: String, // "events" or databaseId
    val sourceName: String,
    val sourceIcon: String,
    val title: String,
    val colorHex: String,
    val startEpochDay: Long,
    val endEpochDay: Long,
    val startTimeMinutes: Int?,
    val endTimeMinutes: Int?,
    val isAllDay: Boolean,
    val isCompleted: Boolean,
    val eventEntity: CalendarEventEntity? = null,
    val databaseId: String? = null,
    val rowId: String? = null,
    val deviceEvent: DeviceCalendarEvent? = null,
    val deviceCalendarWritable: Boolean = false,
    val linkedNotebookId: String? = null,
    val linkedPageIndex: Int? = null
)

data class CalendarUiState(
    val viewMode: CalendarViewMode = CalendarViewMode.MONTH,
    val anchorDate: LocalDate = LocalDate.now(),
    val selectedDate: LocalDate = LocalDate.now(),
    val layers: List<CalendarLayer> = emptyList(),
    val googleCalendarLayers: List<CalendarLayer> = emptyList(),
    val datedDatabases: List<UserDatabaseEntity> = emptyList(),
    val databasesById: Map<String, UserDatabaseEntity> = emptyMap(),
    val rowsById: Map<String, RowModel> = emptyMap(),
    val notebookMap: Map<String, NotebookMeta> = emptyMap(),
    val isGoogleCalendarEnabled: Boolean = false,
    val hasCalendarPermission: Boolean = false,
    val writableGoogleCalendars: List<DeviceCalendarInfo> = emptyList(),
    val items: List<UnifiedCalendarItem> = emptyList(),
    val itemsByDay: Map<Long, List<UnifiedCalendarItem>> = emptyMap(),
    val todayEpochDay: Long = LocalDate.now().toEpochDay()
)

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModel(private val container: AppContainer) : ViewModel() {

    private val plannerRepo = container.plannerRepository
    private val noteRepo = container.noteRepository
    private val deviceCalendarRepo = container.deviceCalendarRepository
    private val prefsRepo = container.preferencesRepository

    private val _viewMode = MutableStateFlow(CalendarViewMode.MONTH)
    private val _anchorDate = MutableStateFlow(LocalDate.now())
    private val _selectedDate = MutableStateFlow(LocalDate.now())
    private val _deviceRefreshTick = MutableStateFlow(0)

    private val hiddenLayerIdsFlow = prefsRepo.preferencesFlow
        .map { it.hiddenCalendarLayerIds }
        .distinctUntilChanged()

    private val hiddenGoogleLayerIdsFlow = hiddenLayerIdsFlow
        .map { ids -> ids.filterTo(mutableSetOf()) { it.startsWith(GCAL_LAYER_PREFIX) } }
        .distinctUntilChanged()

    private val notebookMapFlow = noteRepo.observeNotebooks().map { notebooks ->
        notebooks.associate { nb ->
            nb.id to NotebookMeta(nb.id, nb.title, nb.pageCount)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private val windowFlow = combine(_viewMode, _anchorDate) { mode, anchor ->
        when (mode) {
            CalendarViewMode.MONTH -> {
                val ym = YearMonth.from(anchor)
                val start = ym.atDay(1).minusDays(7).toEpochDay()
                val end = ym.atEndOfMonth().plusDays(7).toEpochDay()
                start to end
            }
            CalendarViewMode.WEEK -> {
                val sat = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
                sat.toEpochDay() to sat.plusDays(6).toEpochDay()
            }
            CalendarViewMode.AGENDA -> {
                anchor.minusDays(7).toEpochDay() to anchor.plusDays(60).toEpochDay()
            }
        }
    }

    private data class DeviceCalendarQueryParams(
        val window: Pair<Long, Long>,
        val syncEnabled: Boolean,
        val hiddenGoogleIds: Set<String>,
        val hasPermission: Boolean
    )

    private data class DeviceCalendarSnapshot(
        val enabled: Boolean = false,
        val hasPermission: Boolean = false,
        val calendars: List<DeviceCalendarInfo> = emptyList(),
        val events: List<DeviceCalendarEvent> = emptyList()
    )

    private val deviceCalendarFlow = combine(
        windowFlow.distinctUntilChanged(),
        prefsRepo.preferencesFlow.map { it.googleCalendarSyncEnabled }.distinctUntilChanged(),
        hiddenGoogleLayerIdsFlow,
        _deviceRefreshTick
    ) { window, syncEnabled, hiddenGoogleIds, _ ->
        DeviceCalendarQueryParams(window, syncEnabled, hiddenGoogleIds, deviceCalendarRepo.hasReadPermission())
    }.flatMapLatest { params ->
        flow {
            if (!params.syncEnabled || !params.hasPermission) {
                emit(DeviceCalendarSnapshot(enabled = false, hasPermission = params.hasPermission))
            } else {
                val (winStart, winEnd) = params.window
                val cals = deviceCalendarRepo.listCalendars()
                val calMap = cals.associateBy { it.id }
                val visibleIds = visibleGoogleCalendarIds(cals, params.hiddenGoogleIds)
                val evs = deviceCalendarRepo.queryInstancesInWindow(
                    startEpochDay = winStart,
                    endEpochDay = winEnd,
                    calendarsById = calMap,
                    includedCalendarIds = visibleIds
                )
                emit(DeviceCalendarSnapshot(enabled = true, hasPermission = true, calendars = cals, events = evs))
            }
        }.flowOn(Dispatchers.IO)
    }

    val uiState: StateFlow<CalendarUiState> = windowFlow.distinctUntilChanged().flatMapLatest { (winStart, winEnd) ->
        combine(
            plannerRepo.observeCalendarEntriesInWindow(winStart, winEnd),
            plannerRepo.observeDatabases(),
            combine(_viewMode, _anchorDate, _selectedDate, hiddenLayerIdsFlow, container.todayEpochDay) { m, a, s, h, t ->
                NavParams(m, a, s, h, t)
            },
            deviceCalendarFlow,
            notebookMapFlow
        ) { windowBundle, allDbs, params, deviceSnap, notebookMap ->
            val hasPerm = deviceSnap.hasPermission
            val gcalEnabled = deviceSnap.enabled && hasPerm
            val deviceCalendars = deviceSnap.calendars
            val deviceCalMap = deviceCalendars.associateBy { it.id }
            val deviceEvents = deviceSnap.events

            // Decode each database schema ONCE instead of re-decoding per row.
            val allSchemasById = allDbs.associate { db ->
                db.id to PlannerSerializer.decodeSchema(db.schemaJson)
            }
            val datedDbs = allDbs.filter { db ->
                db.showInCalendar && allSchemasById[db.id]?.properties?.any { it.type == PropertyType.DATE } == true
            }
            val dbMap = datedDbs.associateBy { it.id }

            val googleCalendarLayers = deviceCalendars.map { cal ->
                val layerId = googleCalendarLayerId(cal.id)
                CalendarLayer(
                    id = layerId,
                    name = cal.displayName,
                    icon = "🗓️",
                    colorHex = cal.colorHex,
                    isEventsLayer = false,
                    isVisible = layerId !in params.hiddenIds,
                    isGoogleCalendar = true,
                    accountName = cal.accountName,
                    isPrimary = cal.isPrimary,
                    isWritable = cal.isWritable
                )
            }

            val layers = buildList {
                add(
                    CalendarLayer(
                        id = EVENTS_LAYER_ID,
                        name = "Events",
                        icon = "📅",
                        colorHex = "#4F46E5",
                        isEventsLayer = true,
                        isVisible = EVENTS_LAYER_ID !in params.hiddenIds
                    )
                )
                datedDbs.forEach { db ->
                    add(
                        CalendarLayer(
                            id = db.id,
                            name = db.name,
                            icon = db.icon,
                            colorHex = db.colorHex,
                            isEventsLayer = false,
                            isVisible = db.id !in params.hiddenIds
                        )
                    )
                }
                addAll(googleCalendarLayers)
            }

            val items = mutableListOf<UnifiedCalendarItem>()

            // Standalone non-recurring events
            if (EVENTS_LAYER_ID !in params.hiddenIds) {
                windowBundle.events.forEach { ev ->
                    items.add(
                        UnifiedCalendarItem(
                            uniqueKey = "ev-${ev.id}-${ev.startDateEpochDay}",
                            sourceId = EVENTS_LAYER_ID,
                            sourceName = "Events",
                            sourceIcon = "📅",
                            title = ev.title,
                            colorHex = ev.colorHex,
                            startEpochDay = ev.startDateEpochDay,
                            endEpochDay = ev.endDateEpochDay,
                            startTimeMinutes = ev.startTimeMinutes,
                            endTimeMinutes = ev.endTimeMinutes,
                            isAllDay = ev.isAllDay,
                            isCompleted = false,
                            eventEntity = ev,
                            linkedNotebookId = ev.linkedNotebookId,
                            linkedPageIndex = ev.linkedPageIndex
                        )
                    )
                }
                // Recurring events expanded strictly into the active window
                windowBundle.recurringEvents.forEach { ev ->
                    val spec = RecurrenceSpec.parse(ev.recurrenceRule)
                    val occurrences = PlannerEngine.expandRecurrenceInWindow(
                        startEpochDay = ev.startDateEpochDay,
                        endEpochDay = ev.endDateEpochDay,
                        recurrenceSpec = spec,
                        windowStart = winStart,
                        windowEnd = winEnd
                    )
                    occurrences.forEach { (occStart, occEnd) ->
                        items.add(
                            UnifiedCalendarItem(
                                uniqueKey = "rec-${ev.id}-$occStart",
                                sourceId = EVENTS_LAYER_ID,
                                sourceName = "Events",
                                sourceIcon = "📅",
                                title = ev.title,
                                colorHex = ev.colorHex,
                                startEpochDay = occStart,
                                endEpochDay = occEnd,
                                startTimeMinutes = ev.startTimeMinutes,
                                endTimeMinutes = ev.endTimeMinutes,
                                isAllDay = ev.isAllDay,
                                isCompleted = false,
                                eventEntity = ev,
                                linkedNotebookId = ev.linkedNotebookId,
                                linkedPageIndex = ev.linkedPageIndex
                            )
                        )
                    }
                }
            }

            // Database rows with dates
            val rowsById = mutableMapOf<String, RowModel>()
            windowBundle.datedRows.forEach { row ->
                val db = dbMap[row.databaseId] ?: return@forEach
                val schema = allSchemasById[db.id] ?: return@forEach
                val props = PlannerSerializer.decodeProps(row.propsJson)
                rowsById[row.id] = RowModel(
                    id = row.id,
                    databaseId = row.databaseId,
                    title = row.title,
                    props = props,
                    sortOrder = row.sortOrder,
                    createdAt = row.createdAt,
                    updatedAt = row.updatedAt
                )
                if (row.databaseId in params.hiddenIds) return@forEach
                val start = row.primaryDateEpochDay ?: return@forEach
                val end = maxOf(start, row.primaryEndDateEpochDay ?: start)
                val statusProp = schema.properties.firstOrNull { it.type == PropertyType.STATUS }
                val isCompleted = if (statusProp != null) {
                    val optId = props[statusProp.id]?.optionId
                    statusProp.options.firstOrNull { it.id == optId }?.statusGroup == StatusGroup.COMPLETE
                } else {
                    val cbProp = schema.properties.firstOrNull { it.type == PropertyType.CHECKBOX }
                    cbProp != null && props[cbProp.id]?.checkbox == true
                }
                val notebookProp = schema.properties.firstOrNull { it.type == PropertyType.NOTEBOOK }
                val nbId = notebookProp?.let { props[it.id]?.notebookId }

                items.add(
                    UnifiedCalendarItem(
                        uniqueKey = "row-${row.id}",
                        sourceId = db.id,
                        sourceName = db.name,
                        sourceIcon = db.icon,
                        title = row.title,
                        colorHex = db.colorHex,
                        startEpochDay = start,
                        endEpochDay = end,
                        startTimeMinutes = row.primaryStartTimeMinutes,
                        endTimeMinutes = row.primaryEndTimeMinutes,
                        isAllDay = row.primaryStartTimeMinutes == null,
                        isCompleted = isCompleted,
                        databaseId = db.id,
                        rowId = row.id,
                        linkedNotebookId = nbId
                    )
                )
            }

            // Synced Google / Device Calendar events
            deviceEvents.forEach { dev ->
                val layerId = "$GCAL_LAYER_PREFIX${dev.calendarId}"
                if (layerId in params.hiddenIds) return@forEach
                val cal = deviceCalMap[dev.calendarId]
                items.add(
                    UnifiedCalendarItem(
                        uniqueKey = "gcal-${dev.instanceId}-${dev.startEpochDay}",
                        sourceId = layerId,
                        sourceName = dev.calendarName,
                        sourceIcon = "🗓️",
                        title = dev.title,
                        colorHex = dev.colorHex,
                        startEpochDay = dev.startEpochDay,
                        endEpochDay = dev.endEpochDay,
                        startTimeMinutes = dev.startTimeMinutes,
                        endTimeMinutes = dev.endTimeMinutes,
                        isAllDay = dev.isAllDay,
                        isCompleted = false,
                        deviceEvent = dev,
                        deviceCalendarWritable = cal?.isWritable == true && deviceCalendarRepo.hasWritePermission()
                    )
                )
            }

            val byDay = mutableMapOf<Long, MutableList<UnifiedCalendarItem>>()
            items.forEach { item ->
                var d = maxOf(item.startEpochDay, winStart)
                val cappedEnd = minOf(item.endEpochDay, winEnd)
                while (d <= cappedEnd) {
                    byDay.getOrPut(d) { mutableListOf() }.add(item)
                    d++
                }
            }
            val sortedByDay = byDay.mapValues { (_, list) ->
                list.sortedWith(compareBy({ !it.isAllDay }, { it.startTimeMinutes ?: Int.MAX_VALUE }, { it.title.lowercase() }))
            }

            CalendarUiState(
                viewMode = params.mode,
                anchorDate = params.anchor,
                selectedDate = params.selected,
                layers = layers,
                googleCalendarLayers = googleCalendarLayers,
                datedDatabases = datedDbs,
                databasesById = dbMap,
                rowsById = rowsById,
                notebookMap = notebookMap,
                isGoogleCalendarEnabled = gcalEnabled,
                hasCalendarPermission = hasPerm,
                writableGoogleCalendars = if (gcalEnabled && deviceCalendarRepo.hasWritePermission()) {
                    visibleWritableGoogleCalendars(deviceCalendars, params.hiddenIds)
                } else emptyList(),
                items = items,
                itemsByDay = sortedByDay,
                todayEpochDay = params.todayEpochDay
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CalendarUiState())

    private data class NavParams(
        val mode: CalendarViewMode,
        val anchor: LocalDate,
        val selected: LocalDate,
        val hiddenIds: Set<String>,
        val todayEpochDay: Long
    )

    fun setViewMode(mode: CalendarViewMode) {
        _viewMode.value = mode
    }

    fun selectDate(date: LocalDate) {
        _selectedDate.value = date
        if (_viewMode.value == CalendarViewMode.WEEK) {
            _anchorDate.value = date
        }
    }

    fun goToday() {
        val today = LocalDate.now()
        _anchorDate.value = today
        _selectedDate.value = today
    }

    fun shiftPeriod(delta: Int) {
        _anchorDate.value = when (_viewMode.value) {
            CalendarViewMode.MONTH -> _anchorDate.value.plusMonths(delta.toLong())
            CalendarViewMode.WEEK -> _anchorDate.value.plusWeeks(delta.toLong())
            CalendarViewMode.AGENDA -> _anchorDate.value.plusWeeks((delta * 2).toLong())
        }
    }

    fun toggleLayer(layerId: String) {
        viewModelScope.launch {
            prefsRepo.toggleCalendarLayerHidden(layerId)
        }
    }

    fun setAllGoogleCalendarsVisible(visible: Boolean) {
        val gcalIds = uiState.value.googleCalendarLayers.map { it.id }
        if (gcalIds.isEmpty()) return
        viewModelScope.launch {
            prefsRepo.setCalendarLayersVisibility(gcalIds, visible)
        }
    }

    fun saveEvent(
        existing: CalendarEventEntity?,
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
    ) {
        viewModelScope.launch {
            if (existing == null) {
                plannerRepo.createCalendarEvent(
                    title = title,
                    description = description,
                    location = location,
                    colorHex = colorHex,
                    startDateEpochDay = startEpochDay,
                    endDateEpochDay = endEpochDay,
                    startTimeMinutes = startTimeMinutes,
                    endTimeMinutes = endTimeMinutes,
                    isAllDay = isAllDay,
                    recurrenceRule = recurrenceRule
                )
            } else {
                val previousSpec = RecurrenceSpec.parse(existing.recurrenceRule)
                val updatedSpec = when {
                    recurrenceRule == RecurrenceRule.NONE -> RecurrenceSpec()
                    recurrenceRule != previousSpec.rule || startEpochDay != existing.startDateEpochDay ->
                        RecurrenceSpec.forNewEvent(recurrenceRule, startEpochDay)
                    else -> previousSpec
                }
                plannerRepo.updateCalendarEvent(
                    existing.copy(
                        title = title,
                        description = description,
                        location = location,
                        colorHex = colorHex,
                        startDateEpochDay = startEpochDay,
                        endDateEpochDay = endEpochDay,
                        startTimeMinutes = startTimeMinutes,
                        endTimeMinutes = endTimeMinutes,
                        isAllDay = isAllDay,
                        recurrenceRule = updatedSpec.encode()
                    )
                )
            }
        }
    }

    fun deleteEvent(eventId: String) {
        viewModelScope.launch {
            plannerRepo.deleteCalendarEvent(eventId)
        }
    }

    fun deleteEventOccurrence(
        eventId: String,
        occurrenceStartEpochDay: Long,
        scope: RecurringDeleteScope
    ) {
        viewModelScope.launch {
            plannerRepo.deleteCalendarEventOccurrence(eventId, occurrenceStartEpochDay, scope)
        }
    }

    fun onGoogleCalendarPermissionResult(granted: Boolean) {
        viewModelScope.launch {
            prefsRepo.setGoogleCalendarSyncEnabled(granted)
            _deviceRefreshTick.value += 1
        }
    }

    fun disconnectGoogleCalendar() {
        viewModelScope.launch {
            prefsRepo.setGoogleCalendarSyncEnabled(false)
            _deviceRefreshTick.value += 1
        }
    }

    fun refreshDeviceCalendars() {
        _deviceRefreshTick.value += 1
    }

    fun onScreenActive(active: Boolean) {
        if (active) {
            container.driveSyncManager.setPlannerActive(true)
        } else {
            container.driveSyncManager.requestSyncAfterPlannerExit()
        }
    }

    fun saveEventToGoogleCalendar(
        calendarId: Long,
        title: String,
        description: String,
        location: String,
        startEpochDay: Long,
        endEpochDay: Long,
        startTimeMinutes: Int?,
        endTimeMinutes: Int?,
        isAllDay: Boolean,
        recurrenceRule: RecurrenceRule = RecurrenceRule.NONE
    ) {
        viewModelScope.launch {
            deviceCalendarRepo.insertEvent(
                calendarId = calendarId,
                title = title,
                description = description,
                location = location,
                startEpochDay = startEpochDay,
                endEpochDay = endEpochDay,
                startTimeMinutes = startTimeMinutes,
                endTimeMinutes = endTimeMinutes,
                isAllDay = isAllDay,
                recurrenceRule = recurrenceRule
            )
            _deviceRefreshTick.value += 1
        }
    }

    fun deleteDeviceCalendarEvent(eventId: Long) {
        viewModelScope.launch {
            deviceCalendarRepo.deleteEvent(eventId)
            _deviceRefreshTick.value += 1
        }
    }

    fun deleteDeviceCalendarOccurrence(event: DeviceCalendarEvent) {
        viewModelScope.launch {
            deviceCalendarRepo.deleteSingleOccurrence(
                eventId = event.eventId,
                originalInstanceTimeMillis = event.instanceBeginMillis,
                isAllDay = event.isAllDay
            )
            _deviceRefreshTick.value += 1
        }
    }

    fun schemaForDatabase(db: UserDatabaseEntity): DatabaseSchema =
        PlannerSerializer.decodeSchema(db.schemaJson)

    fun createRowInDatabase(
        databaseId: String,
        title: String,
        props: Map<String, CellValue>,
        fallbackEpochDay: Long
    ) {
        viewModelScope.launch {
            val db = plannerRepo.getDatabaseById(databaseId) ?: return@launch
            val schema = PlannerSerializer.decodeSchema(db.schemaJson)
            val dateProp = schema.properties.firstOrNull { it.type == PropertyType.DATE } ?: return@launch
            val finalProps = props.toMutableMap()
            val existingDateCell = finalProps[dateProp.id]
            if (existingDateCell?.dateEpochDay == null) {
                finalProps[dateProp.id] = (existingDateCell ?: CellValue()).copy(dateEpochDay = fallbackEpochDay)
            }
            plannerRepo.createRow(databaseId, title, finalProps)
        }
    }

    fun updateDatabaseRow(
        databaseId: String,
        rowId: String,
        title: String,
        props: Map<String, CellValue>
    ) {
        viewModelScope.launch {
            plannerRepo.updateRow(databaseId, rowId, title, props)
        }
    }

    fun deleteDatabaseRow(databaseId: String, rowId: String) {
        viewModelScope.launch {
            plannerRepo.deleteRow(databaseId, rowId)
        }
    }

    fun saveRowAndOpenNotebook(
        databaseId: String,
        rowId: String,
        title: String,
        props: Map<String, CellValue>,
        propertyId: String,
        onOpenNotebook: (String) -> Unit
    ) {
        viewModelScope.launch {
            val nbId = plannerRepo.saveRowAndCreateOrGetNotebook(
                databaseId = databaseId,
                rowId = rowId,
                title = title,
                props = props,
                propertyId = propertyId
            )
            if (nbId != null) onOpenNotebook(nbId)
        }
    }

    fun unlinkNotebookFromRow(databaseId: String, rowId: String, propertyId: String) {
        viewModelScope.launch {
            plannerRepo.unlinkNotebookFromCell(databaseId, rowId, propertyId)
        }
    }

    fun addOptionToDatabaseProperty(databaseId: String, propertyId: String, option: PropertyOption) {
        viewModelScope.launch {
            plannerRepo.mutateSchema(databaseId) { schema ->
                val updatedProps = schema.properties.map { prop ->
                    if (prop.id == propertyId) prop.copy(options = prop.options + option) else prop
                }
                DatabaseSchema(updatedProps)
            }
        }
    }

    fun openOrCreateDailyNote(date: LocalDate, onOpenNotebook: (String) -> Unit) {
        viewModelScope.launch {
            val targetTitle = "${com.noteit.app.data.local.DAILY_NOTE_TITLE_PREFIX}${PlannerEngine.formatEpochDay(date.toEpochDay())}"
            val existing = noteRepo.getAllNotebooksIncludingDeleted()
                .firstOrNull { !it.isDeleted && !it.isDatabaseNotebook && it.title == targetTitle }
            if (existing != null) {
                onOpenNotebook(existing.id)
                return@launch
            }
            val prefs = prefsRepo.current()
            val created = noteRepo.createNotebook(
                title = targetTitle,
                folderId = null,
                coverColorHex = "#4F46E5",
                coverStyle = CoverStyle.MINIMAL,
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex
            )
            onOpenNotebook(created.id)
        }
    }

    fun layoutDayTimedEvents(dayItems: List<UnifiedCalendarItem>) =
        PlannerEngine.layoutTimedEvents(
            dayItems.filter { !it.isAllDay && it.startTimeMinutes != null }.map { item ->
                val start = item.startTimeMinutes!!
                val end = maxOf(item.endTimeMinutes ?: (start + 60), start + 15)
                TimelineEventItem(item.uniqueKey, start, end)
            }
        )

    companion object {
        const val EVENTS_LAYER_ID = "__events__"
        const val GCAL_LAYER_PREFIX = "gcal_"

        fun googleCalendarLayerId(calendarId: Long): String = "$GCAL_LAYER_PREFIX$calendarId"

        fun visibleGoogleCalendarIds(
            calendars: List<DeviceCalendarInfo>,
            hiddenLayerIds: Set<String>
        ): Set<Long> = calendars
            .asSequence()
            .filter { googleCalendarLayerId(it.id) !in hiddenLayerIds }
            .map { it.id }
            .toSet()

        fun visibleWritableGoogleCalendars(
            calendars: List<DeviceCalendarInfo>,
            hiddenLayerIds: Set<String>
        ): List<DeviceCalendarInfo> = calendars.filter {
            it.isWritable && googleCalendarLayerId(it.id) !in hiddenLayerIds
        }

        fun applyLayerVisibility(
            currentHiddenIds: Set<String>,
            targetLayerIds: Collection<String>,
            visible: Boolean
        ): Set<String> = if (visible) {
            currentHiddenIds - targetLayerIds.toSet()
        } else {
            currentHiddenIds + targetLayerIds
        }
    }
}

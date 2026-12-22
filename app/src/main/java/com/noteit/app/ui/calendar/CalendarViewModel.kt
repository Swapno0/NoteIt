package com.noteit.app.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.data.local.UserDatabaseEntity
import com.noteit.app.model.CellValue
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.StatusGroup
import com.noteit.app.model.TimelineEventItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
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
    val isVisible: Boolean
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
    val linkedNotebookId: String? = null,
    val linkedPageIndex: Int? = null
)

data class CalendarUiState(
    val viewMode: CalendarViewMode = CalendarViewMode.MONTH,
    val anchorDate: LocalDate = LocalDate.now(),
    val selectedDate: LocalDate = LocalDate.now(),
    val layers: List<CalendarLayer> = emptyList(),
    val datedDatabases: List<UserDatabaseEntity> = emptyList(),
    val items: List<UnifiedCalendarItem> = emptyList(),
    val itemsByDay: Map<Long, List<UnifiedCalendarItem>> = emptyMap(),
    val todayEpochDay: Long = LocalDate.now().toEpochDay()
)

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModel(private val container: AppContainer) : ViewModel() {

    private val plannerRepo = container.plannerRepository
    private val noteRepo = container.noteRepository

    private val _viewMode = MutableStateFlow(CalendarViewMode.MONTH)
    private val _anchorDate = MutableStateFlow(LocalDate.now())
    private val _selectedDate = MutableStateFlow(LocalDate.now())
    private val _hiddenSourceIds = MutableStateFlow<Set<String>>(emptySet())

    private val windowFlow = combine(_viewMode, _anchorDate) { mode, anchor ->
        when (mode) {
            CalendarViewMode.MONTH -> {
                val ym = YearMonth.from(anchor)
                val start = ym.atDay(1).minusDays(7).toEpochDay()
                val end = ym.atEndOfMonth().plusDays(7).toEpochDay()
                start to end
            }
            CalendarViewMode.WEEK -> {
                val mon = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                mon.toEpochDay() to mon.plusDays(6).toEpochDay()
            }
            CalendarViewMode.AGENDA -> {
                anchor.minusDays(7).toEpochDay() to anchor.plusDays(60).toEpochDay()
            }
        }
    }

    val uiState: StateFlow<CalendarUiState> = windowFlow.flatMapLatest { (winStart, winEnd) ->
        combine(
            plannerRepo.observeCalendarEntriesInWindow(winStart, winEnd),
            plannerRepo.observeDatabases(),
            combine(_viewMode, _anchorDate, _selectedDate, _hiddenSourceIds) { m, a, s, h ->
                NavParams(m, a, s, h)
            }
        ) { windowBundle, allDbs, params ->
            val datedDbs = allDbs.filter { db ->
                db.showInCalendar && PlannerSerializer.decodeSchema(db.schemaJson).properties.any { it.type == PropertyType.DATE }
            }
            val dbMap = datedDbs.associateBy { it.id }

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
                    val rule = runCatching { RecurrenceRule.valueOf(ev.recurrenceRule) }.getOrDefault(RecurrenceRule.NONE)
                    val occurrences = PlannerEngine.expandRecurrenceInWindow(
                        startEpochDay = ev.startDateEpochDay,
                        endEpochDay = ev.endDateEpochDay,
                        recurrenceRule = rule,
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
            windowBundle.datedRows.forEach { row ->
                if (row.databaseId in params.hiddenIds) return@forEach
                val db = dbMap[row.databaseId] ?: return@forEach
                val start = row.primaryDateEpochDay ?: return@forEach
                val end = maxOf(start, row.primaryEndDateEpochDay ?: start)
                val schema = PlannerSerializer.decodeSchema(db.schemaJson)
                val props = PlannerSerializer.decodeProps(row.propsJson)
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
                datedDatabases = datedDbs,
                items = items,
                itemsByDay = sortedByDay,
                todayEpochDay = LocalDate.now().toEpochDay()
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CalendarUiState())

    private data class NavParams(
        val mode: CalendarViewMode,
        val anchor: LocalDate,
        val selected: LocalDate,
        val hiddenIds: Set<String>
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
        val cur = _hiddenSourceIds.value
        _hiddenSourceIds.value = if (layerId in cur) cur - layerId else cur + layerId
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
                        recurrenceRule = recurrenceRule.name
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

    fun createRowInDatabaseOnDate(databaseId: String, title: String, epochDay: Long) {
        viewModelScope.launch {
            val db = plannerRepo.getDatabaseById(databaseId) ?: return@launch
            val schema = PlannerSerializer.decodeSchema(db.schemaJson)
            val dateProp = schema.properties.firstOrNull { it.type == PropertyType.DATE }
            val initialProps = if (dateProp != null) {
                mapOf(dateProp.id to CellValue(dateEpochDay = epochDay))
            } else emptyMap()
            plannerRepo.createRow(databaseId, title, initialProps)
        }
    }

    fun openOrCreateDailyNote(date: LocalDate, onOpenNotebook: (String) -> Unit) {
        viewModelScope.launch {
            val targetTitle = "Daily Note — ${PlannerEngine.formatEpochDay(date.toEpochDay())}"
            val existing = noteRepo.getAllNotebooksIncludingDeleted()
                .firstOrNull { !it.isDeleted && !it.isDatabaseNotebook && it.title == targetTitle }
            if (existing != null) {
                onOpenNotebook(existing.id)
                return@launch
            }
            val created = noteRepo.createNotebook(
                title = targetTitle,
                folderId = null,
                coverColorHex = "#4F46E5",
                coverStyle = CoverStyle.MINIMAL,
                template = PaperTemplate.RULED,
                paperColorHex = "#FFFFFF"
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
    }
}

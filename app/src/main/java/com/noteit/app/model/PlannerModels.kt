package com.noteit.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.UUID

@Serializable
enum class PropertyType(val displayName: String) {
    TITLE("Title"),
    TEXT("Text"),
    NUMBER("Number"),
    SELECT("Select"),
    MULTI_SELECT("Multi-select"),
    STATUS("Status"),
    DATE("Date"),
    DUE_COUNTDOWN("Due"),
    CHECKBOX("Checkbox"),
    NOTEBOOK("Notebook")
}

@Serializable
enum class StatusGroup(val displayName: String) {
    TO_DO("To-do"),
    IN_PROGRESS("In progress"),
    COMPLETE("Complete")
}

@Serializable
data class PropertyOption(
    val id: String,
    val name: String,
    val color: NotionColor = NotionColor.DEFAULT,
    val statusGroup: StatusGroup = StatusGroup.TO_DO
)

@Serializable
data class DatabaseProperty(
    val id: String,
    val name: String,
    val type: PropertyType,
    val options: List<PropertyOption> = emptyList(),
    val targetDatePropertyId: String? = null,
    val sortOrder: Int = 0,
    val deletedOptionIds: Set<String> = emptySet()
)

@Serializable
data class CellValue(
    val text: String? = null,
    val number: Double? = null,
    val optionId: String? = null,
    val optionIds: List<String> = emptyList(),
    val checkbox: Boolean? = null,
    val dateEpochDay: Long? = null,
    val endDateEpochDay: Long? = null,
    val startTimeMinutes: Int? = null,
    val endTimeMinutes: Int? = null,
    val notebookId: String? = null
)

@Serializable
enum class DatabaseViewLayout(val displayName: String) {
    TABLE("Table"),
    BOARD("Board"),
    LIST("List"),
    CALENDAR("Calendar")
}

@Serializable
enum class ColumnCalculation(val displayName: String, val shortLabel: String) {
    NONE("None", ""),
    SUM("Sum", "Sum"),
    AVERAGE("Average", "Avg"),
    MIN("Min", "Min"),
    MAX("Max", "Max"),
    MEDIAN("Median", "Med"),
    RANGE("Range", "Range"),
    COUNT_VALUES("Count values", "Values"),
    COUNT_EMPTY("Count empty", "Empty"),
    COUNT_ALL("Count all", "Count")
}

@Serializable
enum class DateGroupGranularity(val displayName: String) {
    DAY("Day"),
    WEEK("Week"),
    MONTH("Month"),
    YEAR("Year"),
    RELATIVE("Relative")
}

@Serializable
enum class FilterOperator(val displayName: String) {
    IS("is"),
    IS_NOT("is not"),
    CONTAINS("contains"),
    DOES_NOT_CONTAIN("does not contain"),
    IS_EMPTY("is empty"),
    IS_NOT_EMPTY("is not empty"),
    EQ("="),
    NEQ("≠"),
    GT(">"),
    GTE("≥"),
    LT("<"),
    LTE("≤"),
    IS_CHECKED("is checked"),
    IS_UNCHECKED("is unchecked"),
    STATUS_GROUP_IS("group is"),
    STATUS_GROUP_IS_NOT("group is not"),
    DATE_IS_TODAY("is today"),
    DATE_IS_TOMORROW("is tomorrow"),
    DATE_IS_PAST("is past"),
    DATE_IS_THIS_WEEK("is this week"),
    DATE_IS_THIS_MONTH("is this month"),
    DATE_BEFORE("is before"),
    DATE_AFTER("is after")
}

@Serializable
data class DatabaseFilterRule(
    val id: String = UUID.randomUUID().toString(),
    val propertyId: String,
    val operator: FilterOperator,
    val value: String = "",
    val values: List<String> = emptyList(),
    val numberValue: Double? = null,
    val dateEpochDay: Long? = null
)

@Serializable
data class DatabaseSortRule(
    val propertyId: String,
    val ascending: Boolean = true
)

@Serializable
data class SavedDatabaseView(
    val id: String,
    val name: String,
    val layout: DatabaseViewLayout = DatabaseViewLayout.TABLE,
    val visiblePropertyIds: List<String> = emptyList(),
    val filters: List<DatabaseFilterRule> = emptyList(),
    val sorts: List<DatabaseSortRule> = emptyList(),
    val groupByPropertyId: String? = null,
    val dateGroupGranularity: DateGroupGranularity = DateGroupGranularity.MONTH,
    val subGroupByPropertyId: String? = null,
    val hideEmptyGroups: Boolean = false,
    val calendarDatePropertyId: String? = null,
    val columnCalculations: Map<String, ColumnCalculation> = emptyMap()
)

@Serializable
data class DatabaseSchema(
    val properties: List<DatabaseProperty> = emptyList(),
    val deletedPropertyIds: Set<String> = emptySet()
)

@Serializable
data class DatabaseViewsPayload(
    val views: List<SavedDatabaseView> = emptyList(),
    val deletedViewIds: Set<String> = emptySet()
)

@Serializable
enum class RecurrenceRule(val displayName: String) {
    NONE("Does not repeat"),
    DAILY("Daily"),
    WEEKDAYS("Weekdays (Mon–Fri)"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly")
}

enum class RecurringDeleteScope {
    THIS_ONLY,
    THIS_AND_FOLLOWING,
    ALL
}

data class RecurrenceSpec(
    val rule: RecurrenceRule = RecurrenceRule.NONE,
    val untilEpochDay: Long? = null,
    val excludedEpochDays: Set<Long> = emptySet(),
    val untilUpdatedAt: Long? = null
) {
    val isRepeating: Boolean get() = rule != RecurrenceRule.NONE

    fun encode(): String {
        if (rule == RecurrenceRule.NONE) return RecurrenceRule.NONE.name
        val parts = mutableListOf(rule.name)
        untilEpochDay?.let { parts.add("UNTIL=$it") }
        if (excludedEpochDays.isNotEmpty()) {
            parts.add("EX=${excludedEpochDays.sorted().joinToString(",")}")
        }
        untilUpdatedAt?.let { parts.add("UTS=$it") }
        return parts.joinToString(";")
    }

    companion object {
        const val DEFAULT_DAILY_WEEKLY_MONTHS = 6L

        fun defaultUntilEpochDay(rule: RecurrenceRule, startEpochDay: Long): Long? = when (rule) {
            RecurrenceRule.DAILY, RecurrenceRule.WEEKLY ->
                LocalDate.ofEpochDay(startEpochDay).plusMonths(DEFAULT_DAILY_WEEKLY_MONTHS).toEpochDay()
            RecurrenceRule.NONE, RecurrenceRule.WEEKDAYS, RecurrenceRule.MONTHLY -> null
        }

        fun forNewEvent(rule: RecurrenceRule, startEpochDay: Long): RecurrenceSpec =
            RecurrenceSpec(
                rule = rule,
                untilEpochDay = defaultUntilEpochDay(rule, startEpochDay),
                excludedEpochDays = emptySet()
            )

        fun parse(raw: String?): RecurrenceSpec {
            if (raw.isNullOrBlank()) return RecurrenceSpec()
            val tokens = raw.split(';')
            val rule = runCatching { RecurrenceRule.valueOf(tokens.first().trim()) }
                .getOrDefault(RecurrenceRule.NONE)
            if (rule == RecurrenceRule.NONE) return RecurrenceSpec()
            var until: Long? = null
            var untilUpdatedAt: Long? = null
            val excluded = linkedSetOf<Long>()
            for (i in 1 until tokens.size) {
                val part = tokens[i].trim()
                when {
                    part.startsWith("UNTIL=") -> {
                        until = part.removePrefix("UNTIL=").toLongOrNull()
                    }
                    part.startsWith("EX=") -> {
                        part.removePrefix("EX=").split(',').forEach { tok ->
                            tok.trim().toLongOrNull()?.let { excluded.add(it) }
                        }
                    }
                    part.startsWith("UTS=") -> {
                        untilUpdatedAt = part.removePrefix("UTS=").toLongOrNull()
                    }
                }
            }
            return RecurrenceSpec(
                rule = rule,
                untilEpochDay = until,
                excludedEpochDays = excluded,
                untilUpdatedAt = untilUpdatedAt
            )
        }
    }
}

enum class DatabaseStarterTemplate(val displayName: String, val description: String) {
    BLANK("Blank", "Starts with just a Name column — add any properties you want"),
    TASK_TRACKER("Task Tracker", "Name, Status, Date, Due countdown, Tags, and Notebook"),
    GOAL_PLANNER("Goal Planner", "Name, Status, Target Date, Progress %, Priority, and Notebook")
}

@Serializable
data class DatabaseRowSyncRecord(
    val id: String,
    val databaseId: String,
    val title: String,
    val propsJson: String = "{}",
    val primaryDateEpochDay: Long? = null,
    val primaryEndDateEpochDay: Long? = null,
    val primaryStartTimeMinutes: Int? = null,
    val primaryEndTimeMinutes: Int? = null,
    val sortOrder: Int = 0,
    val isDeleted: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@Serializable
data class UserDatabaseExportBundle(
    val schemaVersion: Int = 1,
    val id: String,
    val name: String,
    val icon: String = "📋",
    val colorHex: String = "#4F46E5",
    val schema: DatabaseSchema,
    val views: List<SavedDatabaseView>,
    val showInCalendar: Boolean = true,
    val isDeleted: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val rows: List<DatabaseRowSyncRecord> = emptyList(),
    val folderId: String? = null,
    val metaUpdatedAt: Long? = null,
    val deletedViewIds: Set<String> = emptySet()
)

@Serializable
data class CalendarEventSyncRecord(
    val id: String,
    val title: String,
    val description: String = "",
    val location: String = "",
    val colorHex: String = "#4F46E5",
    val startDateEpochDay: Long,
    val endDateEpochDay: Long,
    val startTimeMinutes: Int? = null,
    val endTimeMinutes: Int? = null,
    val isAllDay: Boolean = true,
    val recurrenceRule: String = RecurrenceRule.NONE.name,
    val linkedNotebookId: String? = null,
    val linkedPageIndex: Int? = null,
    val isDeleted: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@Serializable
data class CalendarEventsPayload(
    val updatedAt: Long,
    val events: List<CalendarEventSyncRecord> = emptyList()
)

object PlannerSerializer {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeSchema(schema: DatabaseSchema): String = json.encodeToString(schema)
    fun decodeSchema(raw: String): DatabaseSchema {
        if (raw.isBlank()) return DatabaseSchema()
        return runCatching { json.decodeFromString<DatabaseSchema>(raw) }.getOrDefault(DatabaseSchema())
    }

    fun decodeSchemaStrict(raw: String): DatabaseSchema {
        if (raw.isBlank()) return DatabaseSchema()
        return try {
            json.decodeFromString<DatabaseSchema>(raw)
        } catch (e: Exception) {
            throw IllegalStateException("Corrupt database schema JSON", e)
        }
    }

    fun encodeViews(views: List<SavedDatabaseView>): String =
        encodeViewsPayload(DatabaseViewsPayload(views))
    fun encodeViewsPayload(payload: DatabaseViewsPayload): String =
        json.encodeToString(payload)
    fun decodeViews(raw: String): List<SavedDatabaseView> {
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<DatabaseViewsPayload>(raw).views }.getOrDefault(emptyList())
    }

    fun decodeViewsPayloadStrict(raw: String): DatabaseViewsPayload {
        if (raw.isBlank()) return DatabaseViewsPayload()
        return try {
            json.decodeFromString<DatabaseViewsPayload>(raw)
        } catch (e: Exception) {
            throw IllegalStateException("Corrupt database views JSON", e)
        }
    }

    fun decodeViewsStrict(raw: String): List<SavedDatabaseView> = decodeViewsPayloadStrict(raw).views

    fun encodeProps(props: Map<String, CellValue>): String = json.encodeToString(props)
    fun decodeProps(raw: String): Map<String, CellValue> {
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return runCatching { json.decodeFromString<Map<String, CellValue>>(raw) }.getOrDefault(emptyMap())
    }

    fun decodePropsStrict(raw: String): Map<String, CellValue> {
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return try {
            json.decodeFromString<Map<String, CellValue>>(raw)
        } catch (e: Exception) {
            throw IllegalStateException("Corrupt database row properties JSON", e)
        }
    }
}

data class DatabaseBlueprint(
    val id: String,
    val name: String,
    val icon: String,
    val colorHex: String,
    val schema: DatabaseSchema,
    val views: List<SavedDatabaseView>
)

object DatabaseFactory {
    val quickEmojis = listOf("📋", "✅", "🎯", "📅", "📚", "💼", "💡", "🧠", "🚀", "🏋️", "💰", "📝")

    fun defaultStatusOptions(): List<PropertyOption> = listOf(
        PropertyOption(
            id = "status-todo",
            name = "Not started",
            color = NotionColor.GRAY,
            statusGroup = StatusGroup.TO_DO
        ),
        PropertyOption(
            id = "status-in-progress",
            name = "In progress",
            color = NotionColor.BLUE,
            statusGroup = StatusGroup.IN_PROGRESS
        ),
        PropertyOption(
            id = "status-done",
            name = "Done",
            color = NotionColor.GREEN,
            statusGroup = StatusGroup.COMPLETE
        )
    )

    fun createBlankDatabase(
        name: String,
        icon: String = "📋",
        colorHex: String = "#4F46E5",
        id: String = UUID.randomUUID().toString()
    ): DatabaseBlueprint {
        val titleProp = DatabaseProperty(
            id = "prop-title",
            name = "Name",
            type = PropertyType.TITLE,
            sortOrder = 0
        )
        val defaultView = SavedDatabaseView(
            id = "view-${UUID.randomUUID()}",
            name = "Table",
            layout = DatabaseViewLayout.TABLE,
            visiblePropertyIds = listOf(titleProp.id)
        )
        return DatabaseBlueprint(
            id = id,
            name = name.trim().ifEmpty { "Untitled Database" },
            icon = icon.ifBlank { "📋" },
            colorHex = colorHex.ifBlank { "#4F46E5" },
            schema = DatabaseSchema(listOf(titleProp)),
            views = listOf(defaultView)
        )
    }

    fun createFromTemplate(
        name: String,
        icon: String,
        colorHex: String,
        template: DatabaseStarterTemplate,
        id: String = UUID.randomUUID().toString()
    ): DatabaseBlueprint {
        if (template == DatabaseStarterTemplate.BLANK) {
            return createBlankDatabase(name, icon, colorHex, id)
        }
        val titleProp = DatabaseProperty("prop-title", "Name", PropertyType.TITLE, sortOrder = 0)
        return when (template) {
            DatabaseStarterTemplate.TASK_TRACKER -> {
                val statusProp = DatabaseProperty(
                    id = "prop-status",
                    name = "Status",
                    type = PropertyType.STATUS,
                    options = defaultStatusOptions(),
                    sortOrder = 1
                )
                val dateProp = DatabaseProperty("prop-date", "Date", PropertyType.DATE, sortOrder = 2)
                val dueProp = DatabaseProperty(
                    id = "prop-due",
                    name = "Due",
                    type = PropertyType.DUE_COUNTDOWN,
                    targetDatePropertyId = dateProp.id,
                    sortOrder = 3
                )
                val tagsProp = DatabaseProperty(
                    id = "prop-tags",
                    name = "Tags",
                    type = PropertyType.MULTI_SELECT,
                    options = listOf(
                        PropertyOption("tag-personal", "Personal", NotionColor.BLUE),
                        PropertyOption("tag-work", "Work", NotionColor.ORANGE),
                        PropertyOption("tag-study", "Study", NotionColor.PURPLE)
                    ),
                    sortOrder = 4
                )
                val notebookProp = DatabaseProperty("prop-notebook", "Notebook", PropertyType.NOTEBOOK, sortOrder = 5)
                val props = listOf(titleProp, statusProp, dateProp, dueProp, tagsProp, notebookProp)
                val visibleIds = props.map { it.id }
                val views = listOf(
                    SavedDatabaseView(
                        id = "view-table",
                        name = "Active",
                        layout = DatabaseViewLayout.TABLE,
                        visiblePropertyIds = visibleIds,
                        filters = listOf(
                            DatabaseFilterRule(
                                id = "f-not-done",
                                propertyId = statusProp.id,
                                operator = FilterOperator.STATUS_GROUP_IS_NOT,
                                value = StatusGroup.COMPLETE.name
                            )
                        ),
                        sorts = listOf(DatabaseSortRule(dateProp.id, ascending = true))
                    ),
                    SavedDatabaseView(
                        id = "view-board",
                        name = "Board",
                        layout = DatabaseViewLayout.BOARD,
                        visiblePropertyIds = listOf(titleProp.id, dateProp.id, dueProp.id, tagsProp.id, notebookProp.id),
                        groupByPropertyId = statusProp.id,
                        sorts = listOf(DatabaseSortRule(dateProp.id, ascending = true))
                    ),
                    SavedDatabaseView(
                        id = "view-all",
                        name = "All",
                        layout = DatabaseViewLayout.TABLE,
                        visiblePropertyIds = visibleIds,
                        sorts = listOf(DatabaseSortRule(dateProp.id, ascending = true))
                    )
                )
                DatabaseBlueprint(
                    id = id,
                    name = name.trim().ifEmpty { "Tasks" },
                    icon = icon.ifBlank { "✅" },
                    colorHex = colorHex.ifBlank { "#4F46E5" },
                    schema = DatabaseSchema(props),
                    views = views
                )
            }

            DatabaseStarterTemplate.GOAL_PLANNER -> {
                val statusProp = DatabaseProperty(
                    id = "prop-status",
                    name = "Status",
                    type = PropertyType.STATUS,
                    options = defaultStatusOptions(),
                    sortOrder = 1
                )
                val targetDateProp = DatabaseProperty("prop-target-date", "Target Date", PropertyType.DATE, sortOrder = 2)
                val dueProp = DatabaseProperty(
                    id = "prop-due",
                    name = "Due",
                    type = PropertyType.DUE_COUNTDOWN,
                    targetDatePropertyId = targetDateProp.id,
                    sortOrder = 3
                )
                val progressProp = DatabaseProperty("prop-progress", "Progress %", PropertyType.NUMBER, sortOrder = 4)
                val priorityProp = DatabaseProperty(
                    id = "prop-priority",
                    name = "Priority",
                    type = PropertyType.SELECT,
                    options = listOf(
                        PropertyOption("pri-high", "High", NotionColor.RED),
                        PropertyOption("pri-med", "Medium", NotionColor.YELLOW),
                        PropertyOption("pri-low", "Low", NotionColor.GREEN)
                    ),
                    sortOrder = 5
                )
                val notebookProp = DatabaseProperty("prop-notebook", "Notebook", PropertyType.NOTEBOOK, sortOrder = 6)
                val props = listOf(titleProp, statusProp, targetDateProp, dueProp, progressProp, priorityProp, notebookProp)
                val visibleIds = props.map { it.id }
                val views = listOf(
                    SavedDatabaseView(
                        id = "view-table",
                        name = "Table",
                        layout = DatabaseViewLayout.TABLE,
                        visiblePropertyIds = visibleIds,
                        sorts = listOf(DatabaseSortRule(targetDateProp.id, ascending = true))
                    ),
                    SavedDatabaseView(
                        id = "view-by-month",
                        name = "By Month",
                        layout = DatabaseViewLayout.LIST,
                        visiblePropertyIds = visibleIds,
                        groupByPropertyId = targetDateProp.id,
                        dateGroupGranularity = DateGroupGranularity.MONTH,
                        sorts = listOf(DatabaseSortRule(targetDateProp.id, ascending = true))
                    ),
                    SavedDatabaseView(
                        id = "view-board",
                        name = "Board",
                        layout = DatabaseViewLayout.BOARD,
                        visiblePropertyIds = listOf(titleProp.id, targetDateProp.id, progressProp.id, priorityProp.id, notebookProp.id),
                        groupByPropertyId = statusProp.id
                    )
                )
                DatabaseBlueprint(
                    id = id,
                    name = name.trim().ifEmpty { "Goals" },
                    icon = icon.ifBlank { "🎯" },
                    colorHex = colorHex.ifBlank { "#10B981" },
                    schema = DatabaseSchema(props),
                    views = views
                )
            }

            DatabaseStarterTemplate.BLANK -> createBlankDatabase(name, icon, colorHex, id)
        }
    }
}

package com.noteit.app.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs

data class CalculationResult(
    val calculation: ColumnCalculation,
    val label: String,
    val formattedValue: String
)

enum class DueUrgency {
    NONE,
    OVERDUE,
    TODAY,
    SOON,
    UPCOMING
}

data class DueCountdownResult(
    val label: String,
    val urgency: DueUrgency,
    val daysDiff: Long?
)

data class RowModel(
    val id: String,
    val databaseId: String,
    val title: String,
    val props: Map<String, CellValue>,
    val sortOrder: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

data class RowSubGroup(
    val key: String,
    val label: String,
    val color: NotionColor?,
    val rows: List<RowModel>
)

data class RowGroup(
    val key: String,
    val label: String,
    val color: NotionColor?,
    val optionId: String? = null,
    val rows: List<RowModel>,
    val subGroups: List<RowSubGroup> = emptyList()
)

data class TimelineEventItem(
    val id: String,
    val startMinutes: Int,
    val endMinutes: Int
)

data class PositionedTimelineEvent(
    val id: String,
    val startMinutes: Int,
    val endMinutes: Int,
    val columnIndex: Int,
    val columnCount: Int
)

data class MergedDatabaseResult(
    val id: String,
    val name: String,
    val icon: String,
    val colorHex: String,
    val schema: DatabaseSchema,
    val views: List<SavedDatabaseView>,
    val showInCalendar: Boolean,
    val isDeleted: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val rows: List<DatabaseRowSyncRecord>,
    val folderId: String? = null,
    val metaUpdatedAt: Long? = null,
    val deletedViewIds: Set<String> = emptySet()
)

object PlannerEngine {
    private val dayFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
    private val shortDayFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
    private val monthYearFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())

    fun computeDueCountdown(dateEpochDay: Long?, todayEpochDay: Long): DueCountdownResult {
        if (dateEpochDay == null) {
            return DueCountdownResult("No deadline", DueUrgency.NONE, null)
        }
        val diff = dateEpochDay - todayEpochDay
        return when {
            diff == 0L -> DueCountdownResult("Due", DueUrgency.TODAY, 0L)
            diff == 1L -> DueCountdownResult("Tomorrow", DueUrgency.SOON, 1L)
            diff > 1L -> DueCountdownResult(
                label = "$diff days",
                urgency = if (diff <= 3L) DueUrgency.SOON else DueUrgency.UPCOMING,
                daysDiff = diff
            )
            diff == -1L -> DueCountdownResult("Yesterday", DueUrgency.OVERDUE, -1L)
            else -> DueCountdownResult("${abs(diff)} days overdue", DueUrgency.OVERDUE, diff)
        }
    }

    fun resolveTargetDateEpochDay(
        row: RowModel,
        property: DatabaseProperty,
        schema: DatabaseSchema
    ): Long? {
        val targetId = property.targetDatePropertyId
            ?: schema.properties.firstOrNull { it.type == PropertyType.DATE }?.id
            ?: return null
        return row.props[targetId]?.dateEpochDay
    }

    fun applyFilters(
        rows: List<RowModel>,
        schema: DatabaseSchema,
        filters: List<DatabaseFilterRule>,
        todayEpochDay: Long
    ): List<RowModel> {
        if (filters.isEmpty()) return rows
        val propsById = schema.properties.associateBy { it.id }
        val today = LocalDate.ofEpochDay(todayEpochDay)
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY)).toEpochDay()
        val weekEnd = weekStart + 6L
        val monthStart = today.withDayOfMonth(1).toEpochDay()
        val monthEnd = today.withDayOfMonth(today.lengthOfMonth()).toEpochDay()

        return rows.filter { row ->
            filters.all { rule ->
                val prop = propsById[rule.propertyId] ?: return@all true
                matchesFilter(row, prop, schema, rule, todayEpochDay, weekStart, weekEnd, monthStart, monthEnd)
            }
        }
    }

    private fun matchesFilter(
        row: RowModel,
        prop: DatabaseProperty,
        schema: DatabaseSchema,
        rule: DatabaseFilterRule,
        todayEpochDay: Long,
        weekStart: Long,
        weekEnd: Long,
        monthStart: Long,
        monthEnd: Long
    ): Boolean {
        val cell = row.props[prop.id]
        return when (prop.type) {
            PropertyType.TITLE -> {
                val text = row.title
                matchText(text, rule)
            }
            PropertyType.TEXT -> {
                matchText(cell?.text.orEmpty(), rule)
            }
            PropertyType.NUMBER -> {
                val num = cell?.number
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> num == null
                    FilterOperator.IS_NOT_EMPTY -> num != null
                    FilterOperator.EQ -> num != null && rule.numberValue != null && num == rule.numberValue
                    FilterOperator.NEQ -> num == null || rule.numberValue == null || num != rule.numberValue
                    FilterOperator.GT -> num != null && rule.numberValue != null && num > rule.numberValue
                    FilterOperator.GTE -> num != null && rule.numberValue != null && num >= rule.numberValue
                    FilterOperator.LT -> num != null && rule.numberValue != null && num < rule.numberValue
                    FilterOperator.LTE -> num != null && rule.numberValue != null && num <= rule.numberValue
                    else -> true
                }
            }
            PropertyType.SELECT -> {
                val optId = cell?.optionId
                val allowed = if (rule.values.isNotEmpty()) rule.values else listOfNotNull(rule.value.takeIf { it.isNotEmpty() })
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> optId.isNullOrBlank()
                    FilterOperator.IS_NOT_EMPTY -> !optId.isNullOrBlank()
                    FilterOperator.IS -> optId != null && (allowed.isEmpty() || optId in allowed)
                    FilterOperator.IS_NOT -> optId == null || optId !in allowed
                    else -> true
                }
            }
            PropertyType.STATUS -> {
                val optId = cell?.optionId ?: prop.options.firstOrNull { it.statusGroup == StatusGroup.TO_DO }?.id
                val optGroup = prop.options.firstOrNull { it.id == optId }?.statusGroup ?: StatusGroup.TO_DO
                val allowed = if (rule.values.isNotEmpty()) rule.values else listOfNotNull(rule.value.takeIf { it.isNotEmpty() })
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> cell?.optionId.isNullOrBlank()
                    FilterOperator.IS_NOT_EMPTY -> !cell?.optionId.isNullOrBlank()
                    FilterOperator.IS -> optId != null && optId in allowed
                    FilterOperator.IS_NOT -> optId == null || optId !in allowed
                    FilterOperator.STATUS_GROUP_IS -> optGroup.name in allowed
                    FilterOperator.STATUS_GROUP_IS_NOT -> optGroup.name !in allowed
                    else -> true
                }
            }
            PropertyType.MULTI_SELECT -> {
                val selected = cell?.optionIds.orEmpty()
                val targets = if (rule.values.isNotEmpty()) rule.values else listOfNotNull(rule.value.takeIf { it.isNotEmpty() })
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> selected.isEmpty()
                    FilterOperator.IS_NOT_EMPTY -> selected.isNotEmpty()
                    FilterOperator.CONTAINS, FilterOperator.IS -> targets.isEmpty() || targets.any { it in selected }
                    FilterOperator.DOES_NOT_CONTAIN, FilterOperator.IS_NOT -> targets.none { it in selected }
                    else -> true
                }
            }
            PropertyType.CHECKBOX -> {
                val checked = cell?.checkbox == true
                when (rule.operator) {
                    FilterOperator.IS_CHECKED -> checked
                    FilterOperator.IS_UNCHECKED -> !checked
                    FilterOperator.IS -> rule.value.toBooleanStrictOrNull()?.let { checked == it } ?: true
                    else -> true
                }
            }
            PropertyType.DATE -> {
                matchDate(cell?.dateEpochDay, cell?.endDateEpochDay, rule, todayEpochDay, weekStart, weekEnd, monthStart, monthEnd)
            }
            PropertyType.DUE_COUNTDOWN -> {
                val dateDay = resolveTargetDateEpochDay(row, prop, schema)
                val due = computeDueCountdown(dateDay, todayEpochDay)
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> dateDay == null
                    FilterOperator.IS_NOT_EMPTY -> dateDay != null
                    FilterOperator.CONTAINS -> due.label.contains(rule.value, ignoreCase = true)
                    FilterOperator.DOES_NOT_CONTAIN -> !due.label.contains(rule.value, ignoreCase = true)
                    else -> matchDate(dateDay, dateDay, rule, todayEpochDay, weekStart, weekEnd, monthStart, monthEnd)
                }
            }
            PropertyType.NOTEBOOK -> {
                val hasNotebook = !cell?.notebookId.isNullOrBlank()
                when (rule.operator) {
                    FilterOperator.IS_EMPTY -> !hasNotebook
                    FilterOperator.IS_NOT_EMPTY -> hasNotebook
                    else -> true
                }
            }
        }
    }

    private fun matchText(text: String, rule: DatabaseFilterRule): Boolean {
        return when (rule.operator) {
            FilterOperator.IS_EMPTY -> text.isBlank()
            FilterOperator.IS_NOT_EMPTY -> text.isNotBlank()
            FilterOperator.IS -> text.equals(rule.value, ignoreCase = true)
            FilterOperator.IS_NOT -> !text.equals(rule.value, ignoreCase = true)
            FilterOperator.CONTAINS -> text.contains(rule.value, ignoreCase = true)
            FilterOperator.DOES_NOT_CONTAIN -> !text.contains(rule.value, ignoreCase = true)
            else -> true
        }
    }

    private fun matchDate(
        startDay: Long?,
        endDay: Long?,
        rule: DatabaseFilterRule,
        todayEpochDay: Long,
        weekStart: Long,
        weekEnd: Long,
        monthStart: Long,
        monthEnd: Long
    ): Boolean {
        val effectiveEnd = endDay ?: startDay
        return when (rule.operator) {
            FilterOperator.IS_EMPTY -> startDay == null
            FilterOperator.IS_NOT_EMPTY -> startDay != null
            FilterOperator.DATE_IS_TODAY -> startDay != null && startDay <= todayEpochDay && effectiveEnd!! >= todayEpochDay
            FilterOperator.DATE_IS_TOMORROW -> startDay != null && startDay == todayEpochDay + 1L
            FilterOperator.DATE_IS_PAST -> startDay != null && effectiveEnd!! < todayEpochDay
            FilterOperator.DATE_IS_THIS_WEEK -> startDay != null && startDay <= weekEnd && effectiveEnd!! >= weekStart
            FilterOperator.DATE_IS_THIS_MONTH -> startDay != null && startDay <= monthEnd && effectiveEnd!! >= monthStart
            FilterOperator.DATE_BEFORE -> startDay != null && rule.dateEpochDay != null && startDay < rule.dateEpochDay
            FilterOperator.DATE_AFTER -> startDay != null && rule.dateEpochDay != null && startDay > rule.dateEpochDay
            FilterOperator.IS -> startDay != null && rule.dateEpochDay != null && startDay == rule.dateEpochDay
            FilterOperator.IS_NOT -> startDay == null || rule.dateEpochDay == null || startDay != rule.dateEpochDay
            else -> true
        }
    }

    fun applySorts(
        rows: List<RowModel>,
        schema: DatabaseSchema,
        sorts: List<DatabaseSortRule>,
        todayEpochDay: Long
    ): List<RowModel> {
        if (sorts.isEmpty()) return rows.sortedWith(compareBy({ it.sortOrder }, { it.createdAt }))
        val propsById = schema.properties.associateBy { it.id }
        val activeRules = sorts.mapNotNull { rule ->
            propsById[rule.propertyId]?.let { prop -> rule to prop }
        }
        if (activeRules.isEmpty()) return rows.sortedWith(compareBy({ it.sortOrder }, { it.createdAt }))

        val locale = Locale.getDefault()
        // Precompute per-rule option lookup maps and per-row sort keys once (O(N * R))
        // instead of allocating HashMaps and sorting option strings inside the comparator (O(N log N)).
        val ruleKeys: List<Array<Any?>> = activeRules.map { (_, prop) ->
            when (prop.type) {
                PropertyType.TITLE -> Array<Any?>(rows.size) { i -> rows[i].title.lowercase(locale) }
                PropertyType.TEXT -> Array<Any?>(rows.size) { i ->
                    rows[i].props[prop.id]?.text?.takeIf { it.isNotBlank() }?.lowercase(locale)
                }
                PropertyType.NUMBER -> Array<Any?>(rows.size) { i ->
                    rows[i].props[prop.id]?.number
                }
                PropertyType.CHECKBOX -> Array<Any?>(rows.size) { i ->
                    rows[i].props[prop.id]?.checkbox == true
                }
                PropertyType.DATE -> Array<Any?>(rows.size) { i ->
                    val cell = rows[i].props[prop.id]
                    val day = cell?.dateEpochDay
                    if (day == null) null else day to (cell.startTimeMinutes ?: Int.MAX_VALUE)
                }
                PropertyType.DUE_COUNTDOWN -> Array<Any?>(rows.size) { i ->
                    computeDueCountdown(resolveTargetDateEpochDay(rows[i], prop, schema), todayEpochDay).daysDiff
                }
                PropertyType.SELECT, PropertyType.STATUS -> {
                    val indexMap = prop.options.mapIndexed { idx, opt -> opt.id to idx }.toMap()
                    Array<Any?>(rows.size) { i ->
                        rows[i].props[prop.id]?.optionId?.let { indexMap[it] } ?: Int.MAX_VALUE
                    }
                }
                PropertyType.MULTI_SELECT -> {
                    val optNames = prop.options.associate { it.id to it.name.lowercase(locale) }
                    Array<Any?>(rows.size) { i ->
                        rows[i].props[prop.id]?.optionIds
                            ?.mapNotNull { optNames[it] }
                            ?.sorted()
                            ?.joinToString(",")
                            ?.ifEmpty { null }
                    }
                }
                PropertyType.NOTEBOOK -> Array<Any?>(rows.size) { i ->
                    !rows[i].props[prop.id]?.notebookId.isNullOrBlank()
                }
            }
        }

        val order = Array(rows.size) { it }
        order.sortWith { ia, ib ->
            for (r in activeRules.indices) {
                val (rule, prop) = activeRules[r]
                val ka = ruleKeys[r][ia]
                val kb = ruleKeys[r][ib]
                val cmp = when (prop.type) {
                    PropertyType.TITLE -> (ka as String).compareTo(kb as String)
                    PropertyType.TEXT, PropertyType.MULTI_SELECT -> compareNullableStringsPreLower(ka as String?, kb as String?)
                    PropertyType.NUMBER -> compareNullableNumbers(ka as Double?, kb as Double?)
                    PropertyType.CHECKBOX -> (ka as Boolean).compareTo(kb as Boolean)
                    PropertyType.DATE -> {
                        @Suppress("UNCHECKED_CAST")
                        val da = ka as Pair<Long, Int>?
                        @Suppress("UNCHECKED_CAST")
                        val db = kb as Pair<Long, Int>?
                        compareNullableLongs(da?.first, db?.first, da?.second ?: Int.MAX_VALUE, db?.second ?: Int.MAX_VALUE)
                    }
                    PropertyType.DUE_COUNTDOWN -> compareNullableLongs(ka as Long?, kb as Long?, 0, 0)
                    PropertyType.SELECT, PropertyType.STATUS -> (ka as Int).compareTo(kb as Int)
                    PropertyType.NOTEBOOK -> (kb as Boolean).compareTo(ka as Boolean)
                }
                if (cmp != 0) {
                    return@sortWith if (rule.ascending) cmp else -cmp
                }
            }
            val a = rows[ia]
            val b = rows[ib]
            val orderCmp = a.sortOrder.compareTo(b.sortOrder)
            if (orderCmp != 0) orderCmp else a.createdAt.compareTo(b.createdAt)
        }
        return ArrayList<RowModel>(rows.size).also { out ->
            for (idx in order) out.add(rows[idx])
        }
    }

    private fun compareNullableStringsPreLower(na: String?, nb: String?): Int = when {
        na == null && nb == null -> 0
        na == null -> 1
        nb == null -> -1
        else -> na.compareTo(nb)
    }

    private fun compareByProperty(
        a: RowModel,
        b: RowModel,
        prop: DatabaseProperty,
        schema: DatabaseSchema,
        todayEpochDay: Long
    ): Int {
        val ca = a.props[prop.id]
        val cb = b.props[prop.id]
        return when (prop.type) {
            PropertyType.TITLE -> a.title.lowercase(Locale.getDefault()).compareTo(b.title.lowercase(Locale.getDefault()))
            PropertyType.TEXT -> compareNullableStrings(ca?.text, cb?.text)
            PropertyType.NUMBER -> compareNullableNumbers(ca?.number, cb?.number)
            PropertyType.CHECKBOX -> (ca?.checkbox == true).compareTo(cb?.checkbox == true)
            PropertyType.DATE -> compareNullableLongs(
                ca?.dateEpochDay,
                cb?.dateEpochDay,
                ca?.startTimeMinutes ?: Int.MAX_VALUE,
                cb?.startTimeMinutes ?: Int.MAX_VALUE
            )
            PropertyType.DUE_COUNTDOWN -> {
                val da = computeDueCountdown(resolveTargetDateEpochDay(a, prop, schema), todayEpochDay).daysDiff
                val db = computeDueCountdown(resolveTargetDateEpochDay(b, prop, schema), todayEpochDay).daysDiff
                compareNullableLongs(da, db, 0, 0)
            }
            PropertyType.SELECT, PropertyType.STATUS -> {
                val indexMap = prop.options.mapIndexed { i, opt -> opt.id to i }.toMap()
                val ia = ca?.optionId?.let { indexMap[it] } ?: Int.MAX_VALUE
                val ib = cb?.optionId?.let { indexMap[it] } ?: Int.MAX_VALUE
                ia.compareTo(ib)
            }
            PropertyType.MULTI_SELECT -> {
                val optNames = prop.options.associate { it.id to it.name.lowercase(Locale.getDefault()) }
                val sa = ca?.optionIds?.mapNotNull { optNames[it] }?.sorted()?.joinToString(",").orEmpty()
                val sb = cb?.optionIds?.mapNotNull { optNames[it] }?.sorted()?.joinToString(",").orEmpty()
                compareNullableStrings(sa.ifEmpty { null }, sb.ifEmpty { null })
            }
            PropertyType.NOTEBOOK -> {
                val ha = !ca?.notebookId.isNullOrBlank()
                val hb = !cb?.notebookId.isNullOrBlank()
                hb.compareTo(ha)
            }
        }
    }

    private fun compareNullableStrings(a: String?, b: String?): Int {
        val na = a?.takeIf { it.isNotBlank() }?.lowercase(Locale.getDefault())
        val nb = b?.takeIf { it.isNotBlank() }?.lowercase(Locale.getDefault())
        return when {
            na == null && nb == null -> 0
            na == null -> 1
            nb == null -> -1
            else -> na.compareTo(nb)
        }
    }

    private fun compareNullableNumbers(a: Double?, b: Double?): Int = when {
        a == null && b == null -> 0
        a == null -> 1
        b == null -> -1
        else -> a.compareTo(b)
    }

    private fun compareNullableLongs(a: Long?, b: Long?, aTie: Int, bTie: Int): Int = when {
        a == null && b == null -> 0
        a == null -> 1
        b == null -> -1
        a != b -> a.compareTo(b)
        else -> aTie.compareTo(bTie)
    }

    fun groupRows(
        rows: List<RowModel>,
        schema: DatabaseSchema,
        groupByPropertyId: String?,
        dateGranularity: DateGroupGranularity = DateGroupGranularity.MONTH,
        hideEmptyGroups: Boolean = false,
        subGroupByPropertyId: String? = null,
        todayEpochDay: Long
    ): List<RowGroup> {
        val groupProp = groupByPropertyId?.let { id -> schema.properties.firstOrNull { it.id == id } }
        if (groupProp == null) {
            return listOf(
                RowGroup(
                    key = "__all__",
                    label = "All",
                    color = null,
                    rows = rows
                )
            )
        }

        val rawGroups: List<RowGroup> = when (groupProp.type) {
            PropertyType.SELECT, PropertyType.STATUS -> {
                val defaultOptId = if (groupProp.type == PropertyType.STATUS) {
                    groupProp.options.firstOrNull { it.statusGroup == StatusGroup.TO_DO }?.id
                } else null
                val buckets = LinkedHashMap<String, MutableList<RowModel>>()
                groupProp.options.forEach { buckets[it.id] = mutableListOf() }
                val emptyKey = "__none__"
                val emptyBucket = mutableListOf<RowModel>()
                rows.forEach { row ->
                    val optId = row.props[groupProp.id]?.optionId ?: defaultOptId
                    val target = optId?.let { buckets[it] }
                    if (target != null) target.add(row) else emptyBucket.add(row)
                }
                buildList {
                    groupProp.options.forEach { opt ->
                        val items = buckets[opt.id].orEmpty()
                        if (!hideEmptyGroups || items.isNotEmpty()) {
                            add(RowGroup(opt.id, opt.name, opt.color, optionId = opt.id, rows = items))
                        }
                    }
                    if (emptyBucket.isNotEmpty() || (!hideEmptyGroups && groupProp.type == PropertyType.SELECT)) {
                        add(RowGroup(emptyKey, "No ${groupProp.name}", NotionColor.GRAY, optionId = null, rows = emptyBucket))
                    }
                }
            }

            PropertyType.MULTI_SELECT -> {
                val buckets = LinkedHashMap<String, MutableList<RowModel>>()
                groupProp.options.forEach { buckets[it.id] = mutableListOf() }
                val emptyBucket = mutableListOf<RowModel>()
                rows.forEach { row ->
                    val ids = row.props[groupProp.id]?.optionIds.orEmpty().filter { buckets.containsKey(it) }
                    if (ids.isEmpty()) {
                        emptyBucket.add(row)
                    } else {
                        ids.forEach { buckets[it]?.add(row) }
                    }
                }
                buildList {
                    groupProp.options.forEach { opt ->
                        val items = buckets[opt.id].orEmpty()
                        if (!hideEmptyGroups || items.isNotEmpty()) {
                            add(RowGroup(opt.id, opt.name, opt.color, optionId = opt.id, rows = items))
                        }
                    }
                    if (emptyBucket.isNotEmpty()) {
                        add(RowGroup("__none__", "No ${groupProp.name}", NotionColor.GRAY, rows = emptyBucket))
                    }
                }
            }

            PropertyType.CHECKBOX -> {
                val checked = rows.filter { it.props[groupProp.id]?.checkbox == true }
                val unchecked = rows.filter { it.props[groupProp.id]?.checkbox != true }
                listOf(
                    RowGroup("false", "Unchecked", NotionColor.GRAY, rows = unchecked),
                    RowGroup("true", "Checked", NotionColor.GREEN, rows = checked)
                ).filter { !hideEmptyGroups || it.rows.isNotEmpty() }
            }

            PropertyType.NOTEBOOK -> {
                val linked = rows.filter { !it.props[groupProp.id]?.notebookId.isNullOrBlank() }
                val unlinked = rows.filter { it.props[groupProp.id]?.notebookId.isNullOrBlank() }
                listOf(
                    RowGroup("linked", "Has Notebook", NotionColor.BLUE, rows = linked),
                    RowGroup("none", "No Notebook", NotionColor.GRAY, rows = unlinked)
                ).filter { !hideEmptyGroups || it.rows.isNotEmpty() }
            }

            PropertyType.DATE, PropertyType.DUE_COUNTDOWN -> {
                val dated = rows.map { row ->
                    val day = if (groupProp.type == PropertyType.DUE_COUNTDOWN) {
                        resolveTargetDateEpochDay(row, groupProp, schema)
                    } else {
                        row.props[groupProp.id]?.dateEpochDay
                    }
                    row to day
                }
                if (dateGranularity == DateGroupGranularity.RELATIVE) {
                    val today = LocalDate.ofEpochDay(todayEpochDay)
                    val weekEnd = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY)).toEpochDay()
                    val overdue = mutableListOf<RowModel>()
                    val todayList = mutableListOf<RowModel>()
                    val thisWeek = mutableListOf<RowModel>()
                    val upcoming = mutableListOf<RowModel>()
                    val noDate = mutableListOf<RowModel>()
                    dated.forEach { (row, day) ->
                        when {
                            day == null -> noDate.add(row)
                            day < todayEpochDay -> overdue.add(row)
                            day == todayEpochDay -> todayList.add(row)
                            day <= weekEnd -> thisWeek.add(row)
                            else -> upcoming.add(row)
                        }
                    }
                    listOf(
                        RowGroup("overdue", "Overdue", NotionColor.RED, rows = overdue),
                        RowGroup("today", "Today", NotionColor.ORANGE, rows = todayList),
                        RowGroup("this_week", "This Week", NotionColor.BLUE, rows = thisWeek),
                        RowGroup("upcoming", "Upcoming", NotionColor.GREEN, rows = upcoming),
                        RowGroup("no_date", "No Date", NotionColor.GRAY, rows = noDate)
                    ).filter { !hideEmptyGroups || it.rows.isNotEmpty() }
                } else {
                    data class DateBucketKey(val sortKey: Long, val key: String, val label: String)
                    val map = sortedMapOf<Long, Pair<DateBucketKey, MutableList<RowModel>>>()
                    val noDate = mutableListOf<RowModel>()
                    dated.forEach { (row, day) ->
                        if (day == null) {
                            noDate.add(row)
                        } else {
                            val date = LocalDate.ofEpochDay(day)
                            val bucket = when (dateGranularity) {
                                DateGroupGranularity.DAY -> DateBucketKey(day, "d-$day", date.format(dayFormatter))
                                DateGroupGranularity.WEEK -> {
                                    val sat = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
                                    val fri = sat.plusDays(6)
                                    DateBucketKey(
                                        sat.toEpochDay(),
                                        "w-${sat.toEpochDay()}",
                                        "${sat.format(shortDayFormatter)} – ${fri.format(dayFormatter)}"
                                    )
                                }
                                DateGroupGranularity.MONTH -> {
                                    val key = date.year * 100L + date.monthValue
                                    DateBucketKey(key, "m-$key", date.format(monthYearFormatter))
                                }
                                DateGroupGranularity.YEAR -> {
                                    DateBucketKey(date.year.toLong(), "y-${date.year}", "${date.year}")
                                }
                                DateGroupGranularity.RELATIVE -> DateBucketKey(day, "d-$day", date.format(dayFormatter))
                            }
                            map.getOrPut(bucket.sortKey) { bucket to mutableListOf() }.second.add(row)
                        }
                    }
                    buildList {
                        map.values.forEach { (bucket, items) ->
                            add(RowGroup(bucket.key, bucket.label, NotionColor.BLUE, rows = items))
                        }
                        if (noDate.isNotEmpty() || !hideEmptyGroups) {
                            if (noDate.isNotEmpty()) {
                                add(RowGroup("__no_date__", "No Date", NotionColor.GRAY, rows = noDate))
                            }
                        }
                    }
                }
            }

            PropertyType.NUMBER -> {
                val map = sortedMapOf<Double, MutableList<RowModel>>()
                val empty = mutableListOf<RowModel>()
                rows.forEach { row ->
                    val n = row.props[groupProp.id]?.number
                    if (n == null) empty.add(row) else map.getOrPut(n) { mutableListOf() }.add(row)
                }
                buildList {
                    map.forEach { (num, items) ->
                        val label = formatNumber(num)
                        add(RowGroup("num-$num", label, NotionColor.DEFAULT, rows = items))
                    }
                    if (empty.isNotEmpty()) {
                        add(RowGroup("__none__", "Empty", NotionColor.GRAY, rows = empty))
                    }
                }
            }

            PropertyType.TITLE, PropertyType.TEXT -> {
                val map = sortedMapOf<String, MutableList<RowModel>>()
                val empty = mutableListOf<RowModel>()
                rows.forEach { row ->
                    val raw = if (groupProp.type == PropertyType.TITLE) row.title else row.props[groupProp.id]?.text.orEmpty()
                    if (raw.isBlank()) empty.add(row) else map.getOrPut(raw.trim()) { mutableListOf() }.add(row)
                }
                buildList {
                    map.forEach { (txt, items) ->
                        add(RowGroup("txt-$txt", txt, NotionColor.DEFAULT, rows = items))
                    }
                    if (empty.isNotEmpty()) {
                        add(RowGroup("__none__", "Empty", NotionColor.GRAY, rows = empty))
                    }
                }
            }
        }

        val subProp = subGroupByPropertyId
            ?.takeIf { it != groupProp.id }
            ?.let { id -> schema.properties.firstOrNull { it.id == id } }
        if (subProp == null) return rawGroups

        return rawGroups.map { group ->
            val subs = groupRows(
                rows = group.rows,
                schema = schema,
                groupByPropertyId = subProp.id,
                dateGranularity = dateGranularity,
                hideEmptyGroups = true,
                subGroupByPropertyId = null,
                todayEpochDay = todayEpochDay
            ).map { sg ->
                RowSubGroup(key = sg.key, label = sg.label, color = sg.color, rows = sg.rows)
            }
            group.copy(subGroups = subs)
        }
    }

    fun expandRecurrenceInWindow(
        startEpochDay: Long,
        endEpochDay: Long,
        recurrenceRule: RecurrenceRule,
        windowStart: Long,
        windowEnd: Long
    ): List<Pair<Long, Long>> = expandRecurrenceInWindow(
        startEpochDay = startEpochDay,
        endEpochDay = endEpochDay,
        recurrenceSpec = RecurrenceSpec.forNewEvent(recurrenceRule, startEpochDay),
        windowStart = windowStart,
        windowEnd = windowEnd
    )

    fun expandRecurrenceInWindow(
        startEpochDay: Long,
        endEpochDay: Long,
        recurrenceSpec: RecurrenceSpec,
        windowStart: Long,
        windowEnd: Long
    ): List<Pair<Long, Long>> {
        val duration = (endEpochDay - startEpochDay).coerceAtLeast(0L)
        val recurrenceRule = recurrenceSpec.rule
        if (recurrenceRule == RecurrenceRule.NONE) {
            return if (startEpochDay <= windowEnd && endEpochDay >= windowStart &&
                startEpochDay !in recurrenceSpec.excludedEpochDays
            ) {
                listOf(startEpochDay to endEpochDay)
            } else {
                emptyList()
            }
        }
        val effectiveUntil = recurrenceSpec.untilEpochDay
            ?: RecurrenceSpec.defaultUntilEpochDay(recurrenceRule, startEpochDay)
        if (effectiveUntil != null && effectiveUntil < startEpochDay) {
            return emptyList()
        }
        val maxOccStart = if (effectiveUntil != null) minOf(windowEnd, effectiveUntil) else windowEnd
        if (maxOccStart < startEpochDay) return emptyList()

        val baseStart = LocalDate.ofEpochDay(startEpochDay)
        val winStartForDuration = LocalDate.ofEpochDay(windowStart - duration)
        val maxStartDate = LocalDate.ofEpochDay(maxOccStart)
        val excluded = recurrenceSpec.excludedEpochDays
        val results = mutableListOf<Pair<Long, Long>>()
        var iterations = 0
        val maxIterations = 20_000

        when (recurrenceRule) {
            RecurrenceRule.DAILY -> {
                var day = maxOf(startEpochDay, windowStart - duration)
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    val occEnd = day + duration
                    if (occEnd >= windowStart && day !in excluded) results.add(day to occEnd)
                    day += 1L
                }
            }
            RecurrenceRule.WEEKDAYS -> {
                var day = maxOf(startEpochDay, windowStart - duration)
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    val d = LocalDate.ofEpochDay(day)
                    if (d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY) {
                        val occEnd = day + duration
                        if (occEnd >= windowStart && day !in excluded) results.add(day to occEnd)
                    }
                    day += 1L
                }
            }
            RecurrenceRule.WEEKLY -> {
                var day = startEpochDay
                if (day < windowStart - duration) {
                    val diff = (windowStart - duration) - day
                    val weeksToSkip = (diff / 7L).coerceAtLeast(0L)
                    day += weeksToSkip * 7L
                }
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    val occEnd = day + duration
                    if (occEnd >= windowStart && day !in excluded) results.add(day to occEnd)
                    day += 7L
                }
            }
            RecurrenceRule.MONTHLY -> {
                val anchorDayOfMonth = baseStart.dayOfMonth
                var monthIndex = 0L
                val approxMonths = ((winStartForDuration.year - baseStart.year) * 12L + (winStartForDuration.monthValue - baseStart.monthValue)) - 1L
                if (approxMonths > 0L) monthIndex = approxMonths
                while (iterations++ < maxIterations) {
                    val firstOfMonth = baseStart.withDayOfMonth(1).plusMonths(monthIndex)
                    val clampedDay = minOf(anchorDayOfMonth, firstOfMonth.lengthOfMonth())
                    val occDate = firstOfMonth.withDayOfMonth(clampedDay)
                    if (occDate.isAfter(maxStartDate)) break
                    val occStart = occDate.toEpochDay()
                    val occEnd = occStart + duration
                    if (occStart >= startEpochDay && occEnd >= windowStart && occStart !in excluded) {
                        results.add(occStart to occEnd)
                    }
                    monthIndex++
                }
            }
            RecurrenceRule.NONE -> Unit
        }
        return results
    }

    private fun hasAnyOccurrenceInWindow(
        startEpochDay: Long,
        endEpochDay: Long,
        recurrenceSpec: RecurrenceSpec,
        windowStart: Long,
        windowEnd: Long
    ): Boolean {
        val duration = (endEpochDay - startEpochDay).coerceAtLeast(0L)
        val rule = recurrenceSpec.rule
        if (rule == RecurrenceRule.NONE) {
            return startEpochDay <= windowEnd && endEpochDay >= windowStart &&
                startEpochDay !in recurrenceSpec.excludedEpochDays
        }
        val effectiveUntil = recurrenceSpec.untilEpochDay
            ?: RecurrenceSpec.defaultUntilEpochDay(rule, startEpochDay)
        if (effectiveUntil != null && effectiveUntil < startEpochDay) return false
        val maxOccStart = if (effectiveUntil != null) minOf(windowEnd, effectiveUntil) else windowEnd
        if (maxOccStart < startEpochDay) return false
        val excluded = recurrenceSpec.excludedEpochDays
        val baseStart = LocalDate.ofEpochDay(startEpochDay)
        val maxStartDate = LocalDate.ofEpochDay(maxOccStart)
        var iterations = 0
        val maxIterations = 20_000
        when (rule) {
            RecurrenceRule.DAILY -> {
                var day = maxOf(startEpochDay, windowStart - duration)
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    if (day + duration >= windowStart && day !in excluded) return true
                    day += 1L
                }
            }
            RecurrenceRule.WEEKDAYS -> {
                var day = maxOf(startEpochDay, windowStart - duration)
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    val d = LocalDate.ofEpochDay(day)
                    if (d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY &&
                        day + duration >= windowStart && day !in excluded
                    ) return true
                    day += 1L
                }
            }
            RecurrenceRule.WEEKLY -> {
                var day = startEpochDay
                if (day < windowStart - duration) {
                    val weeksToSkip = (((windowStart - duration) - day) / 7L).coerceAtLeast(0L)
                    day += weeksToSkip * 7L
                }
                while (day <= maxOccStart && iterations++ < maxIterations) {
                    if (day + duration >= windowStart && day !in excluded) return true
                    day += 7L
                }
            }
            RecurrenceRule.MONTHLY -> {
                val anchorDayOfMonth = baseStart.dayOfMonth
                val winStartForDuration = LocalDate.ofEpochDay(windowStart - duration)
                var monthIndex = (((winStartForDuration.year - baseStart.year) * 12L + (winStartForDuration.monthValue - baseStart.monthValue)) - 1L).coerceAtLeast(0L)
                while (iterations++ < maxIterations) {
                    val firstOfMonth = baseStart.withDayOfMonth(1).plusMonths(monthIndex)
                    val clampedDay = minOf(anchorDayOfMonth, firstOfMonth.lengthOfMonth())
                    val occDate = firstOfMonth.withDayOfMonth(clampedDay)
                    if (occDate.isAfter(maxStartDate)) break
                    val occStart = occDate.toEpochDay()
                    if (occStart >= startEpochDay && occStart + duration >= windowStart && occStart !in excluded) return true
                    monthIndex++
                }
            }
            RecurrenceRule.NONE -> Unit
        }
        return false
    }

    /**
     * Applies a recurring-event delete scope at [occurrenceStartEpochDay].
     * Returns the updated [RecurrenceSpec], or `null` when no occurrences remain and the event should be deleted.
     */
    fun applyRecurringDelete(
        startEpochDay: Long,
        endEpochDay: Long,
        spec: RecurrenceSpec,
        occurrenceStartEpochDay: Long,
        scope: RecurringDeleteScope,
        nowMs: Long? = null
    ): RecurrenceSpec? {
        if (!spec.isRepeating || scope == RecurringDeleteScope.ALL) return null
        val effectiveUntil = spec.untilEpochDay
            ?: RecurrenceSpec.defaultUntilEpochDay(spec.rule, startEpochDay)

        return when (scope) {
            RecurringDeleteScope.ALL -> null
            RecurringDeleteScope.THIS_AND_FOLLOWING -> {
                if (occurrenceStartEpochDay <= startEpochDay) return null
                val candidateUntil = occurrenceStartEpochDay - 1L
                val newUntil = if (effectiveUntil != null) minOf(effectiveUntil, candidateUntil) else candidateUntil
                if (newUntil < startEpochDay) return null
                val prunedExcluded = spec.excludedEpochDays.filterTo(linkedSetOf()) { it <= newUntil }
                val updated = spec.copy(
                    untilEpochDay = newUntil,
                    excludedEpochDays = prunedExcluded,
                    untilUpdatedAt = nowMs?.let { maxOf(it, (spec.untilUpdatedAt ?: 0L) + 1L) } ?: spec.untilUpdatedAt
                )
                if (!hasAnyOccurrenceInWindow(startEpochDay, endEpochDay, updated, startEpochDay, newUntil)) null else updated
            }
            RecurringDeleteScope.THIS_ONLY -> {
                val updated = spec.copy(
                    untilEpochDay = effectiveUntil,
                    excludedEpochDays = spec.excludedEpochDays + occurrenceStartEpochDay
                )
                if (effectiveUntil != null &&
                    !hasAnyOccurrenceInWindow(startEpochDay, endEpochDay, updated, startEpochDay, effectiveUntil)
                ) {
                    return null
                }
                updated
            }
        }
    }

    /**
     * Assigns non-overlapping columns to timed events so concurrent blocks render cleanly side-by-side.
     */
    fun layoutTimedEvents(items: List<TimelineEventItem>): List<PositionedTimelineEvent> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedWith(compareBy({ it.startMinutes }, { -it.endMinutes }, { it.id }))
        val results = mutableListOf<PositionedTimelineEvent>()

        var cluster = mutableListOf<TimelineEventItem>()
        var clusterEnd = -1

        fun flushCluster() {
            if (cluster.isEmpty()) return
            val columnEnds = mutableListOf<Int>()
            val assigned = mutableListOf<Pair<TimelineEventItem, Int>>()
            for (ev in cluster) {
                val safeEnd = maxOf(ev.endMinutes, ev.startMinutes + 15)
                var col = columnEnds.indexOfFirst { it <= ev.startMinutes }
                if (col == -1) {
                    col = columnEnds.size
                    columnEnds.add(safeEnd)
                } else {
                    columnEnds[col] = safeEnd
                }
                assigned.add(ev to col)
            }
            val totalCols = columnEnds.size.coerceAtLeast(1)
            assigned.forEach { (ev, col) ->
                results.add(
                    PositionedTimelineEvent(
                        id = ev.id,
                        startMinutes = ev.startMinutes,
                        endMinutes = maxOf(ev.endMinutes, ev.startMinutes + 15),
                        columnIndex = col,
                        columnCount = totalCols
                    )
                )
            }
            cluster = mutableListOf()
            clusterEnd = -1
        }

        for (ev in sorted) {
            val safeEnd = maxOf(ev.endMinutes, ev.startMinutes + 15)
            if (cluster.isEmpty() || ev.startMinutes < clusterEnd) {
                cluster.add(ev)
                clusterEnd = maxOf(clusterEnd, safeEnd)
            } else {
                flushCluster()
                cluster.add(ev)
                clusterEnd = safeEnd
            }
        }
        flushCluster()
        return results
    }

    private fun compareDatabaseMetaCanonical(a: UserDatabaseExportBundle, b: UserDatabaseExportBundle): Int {
        var c = a.name.compareTo(b.name)
        if (c != 0) return c
        c = a.icon.compareTo(b.icon)
        if (c != 0) return c
        c = a.colorHex.compareTo(b.colorHex)
        if (c != 0) return c
        c = a.folderId.orEmpty().compareTo(b.folderId.orEmpty())
        if (c != 0) return c
        return a.showInCalendar.compareTo(b.showInCalendar)
    }

    private fun compareRowContent(a: DatabaseRowSyncRecord, b: DatabaseRowSyncRecord): Int {
        var c = a.title.compareTo(b.title)
        if (c != 0) return c
        c = a.propsJson.compareTo(b.propsJson)
        if (c != 0) return c
        c = a.sortOrder.compareTo(b.sortOrder)
        if (c != 0) return c
        c = (a.primaryDateEpochDay ?: Long.MIN_VALUE).compareTo(b.primaryDateEpochDay ?: Long.MIN_VALUE)
        if (c != 0) return c
        c = (a.primaryEndDateEpochDay ?: Long.MIN_VALUE).compareTo(b.primaryEndDateEpochDay ?: Long.MIN_VALUE)
        if (c != 0) return c
        c = (a.primaryStartTimeMinutes ?: Int.MIN_VALUE).compareTo(b.primaryStartTimeMinutes ?: Int.MIN_VALUE)
        if (c != 0) return c
        return (a.primaryEndTimeMinutes ?: Int.MIN_VALUE).compareTo(b.primaryEndTimeMinutes ?: Int.MIN_VALUE)
    }

    private fun compareCalendarEventContent(a: CalendarEventSyncRecord, b: CalendarEventSyncRecord): Int {
        var c = a.title.compareTo(b.title)
        if (c != 0) return c
        c = a.description.compareTo(b.description)
        if (c != 0) return c
        c = a.location.compareTo(b.location)
        if (c != 0) return c
        c = a.colorHex.compareTo(b.colorHex)
        if (c != 0) return c
        c = a.startDateEpochDay.compareTo(b.startDateEpochDay)
        if (c != 0) return c
        c = a.endDateEpochDay.compareTo(b.endDateEpochDay)
        if (c != 0) return c
        c = (a.startTimeMinutes ?: Int.MIN_VALUE).compareTo(b.startTimeMinutes ?: Int.MIN_VALUE)
        if (c != 0) return c
        c = (a.endTimeMinutes ?: Int.MIN_VALUE).compareTo(b.endTimeMinutes ?: Int.MIN_VALUE)
        if (c != 0) return c
        c = a.isAllDay.compareTo(b.isAllDay)
        if (c != 0) return c
        c = a.recurrenceRule.compareTo(b.recurrenceRule)
        if (c != 0) return c
        c = a.linkedNotebookId.orEmpty().compareTo(b.linkedNotebookId.orEmpty())
        if (c != 0) return c
        return (a.linkedPageIndex ?: Int.MIN_VALUE).compareTo(b.linkedPageIndex ?: Int.MIN_VALUE)
    }

    fun mergeDatabaseBundles(
        local: UserDatabaseExportBundle?,
        remote: UserDatabaseExportBundle
    ): MergedDatabaseResult {
        val base = when {
            local == null -> remote
            local.metaUpdatedAt != null && remote.metaUpdatedAt != null -> when {
                remote.metaUpdatedAt > local.metaUpdatedAt -> remote
                remote.metaUpdatedAt < local.metaUpdatedAt -> local
                compareDatabaseMetaCanonical(remote, local) >= 0 -> remote
                else -> local
            }
            local.metaUpdatedAt != null && remote.metaUpdatedAt == null -> local
            local.metaUpdatedAt == null && remote.metaUpdatedAt != null -> remote
            remote.updatedAt > local.updatedAt -> remote
            remote.updatedAt < local.updatedAt -> local
            compareDatabaseMetaCanonical(remote, local) >= 0 -> remote
            else -> local
        }
        val other = if (local == null) null else if (base === remote) local else remote

        val allDeletedProps = (local?.schema?.deletedPropertyIds.orEmpty() + remote.schema.deletedPropertyIds)
        val mergedPropsById = LinkedHashMap<String, DatabaseProperty>()
        base.schema.properties.forEach { prop ->
            if (prop.id !in allDeletedProps) {
                val filteredOpts = if (prop.deletedOptionIds.isEmpty()) prop.options else {
                    prop.options.filter { it.id !in prop.deletedOptionIds }
                }
                val liveOptIds = filteredOpts.mapTo(HashSet()) { it.id }
                mergedPropsById[prop.id] = prop.copy(
                    options = filteredOpts,
                    deletedOptionIds = prop.deletedOptionIds - liveOptIds
                )
            }
        }
        other?.schema?.properties?.forEach { prop ->
            if (prop.id in allDeletedProps) return@forEach
            val existing = mergedPropsById[prop.id]
            if (existing == null) {
                val filteredOpts = if (prop.deletedOptionIds.isEmpty()) prop.options else {
                    prop.options.filter { it.id !in prop.deletedOptionIds }
                }
                val liveOptIds = filteredOpts.mapTo(HashSet()) { it.id }
                mergedPropsById[prop.id] = prop.copy(
                    options = filteredOpts,
                    deletedOptionIds = prop.deletedOptionIds - liveOptIds
                )
            } else if (existing.type == prop.type &&
                prop.type in setOf(PropertyType.SELECT, PropertyType.MULTI_SELECT, PropertyType.STATUS)
            ) {
                val allDeletedOpts = existing.deletedOptionIds + prop.deletedOptionIds
                val mergedOptions = LinkedHashMap<String, PropertyOption>()
                existing.options.forEach { opt ->
                    if (opt.id !in allDeletedOpts) mergedOptions[opt.id] = opt
                }
                prop.options.forEach { opt ->
                    if (opt.id !in allDeletedOpts && opt.id !in mergedOptions) mergedOptions[opt.id] = opt
                }
                val remainingDeletedOpts = allDeletedOpts - mergedOptions.keys
                if (mergedOptions.values.toList() != existing.options || remainingDeletedOpts != existing.deletedOptionIds) {
                    mergedPropsById[prop.id] = existing.copy(
                        options = mergedOptions.values.toList(),
                        deletedOptionIds = remainingDeletedOpts
                    )
                }
            }
        }
        val validPropIds = mergedPropsById.keys
        val orderedProps = mergedPropsById.values.mapIndexed { idx, prop ->
            val safeTarget = if (prop.type == PropertyType.DUE_COUNTDOWN) {
                prop.targetDatePropertyId?.takeIf { it in validPropIds }
            } else {
                prop.targetDatePropertyId
            }
            prop.copy(sortOrder = idx, targetDatePropertyId = safeTarget)
        }
        val orderedPropIds = orderedProps.map { it.id }
        val mergedSchema = DatabaseSchema(
            properties = orderedProps,
            deletedPropertyIds = allDeletedProps - validPropIds
        )

        val allDeletedViews = (local?.deletedViewIds.orEmpty() + remote.deletedViewIds)
        val mergedViewsById = LinkedHashMap<String, SavedDatabaseView>()
        base.views.forEach { view ->
            if (view.id !in allDeletedViews) mergedViewsById[view.id] = view
        }
        other?.views?.forEach { view ->
            if (view.id !in allDeletedViews && view.id !in mergedViewsById) {
                mergedViewsById[view.id] = view
            }
        }
        val sanitizedViews = mergedViewsById.values.map { view ->
            val filteredVisible = if (view.visiblePropertyIds.isEmpty()) {
                emptyList()
            } else {
                view.visiblePropertyIds.filter { it in validPropIds }.ifEmpty { orderedPropIds }
            }
            view.copy(
                visiblePropertyIds = filteredVisible,
                filters = view.filters.filter { it.propertyId in validPropIds },
                sorts = view.sorts.filter { it.propertyId in validPropIds },
                columnCalculations = view.columnCalculations.filterKeys { it in validPropIds },
                groupByPropertyId = view.groupByPropertyId?.takeIf { it in validPropIds },
                subGroupByPropertyId = view.subGroupByPropertyId?.takeIf { it in validPropIds },
                calendarDatePropertyId = view.calendarDatePropertyId?.takeIf { it in validPropIds }
            )
        }

        val rowMap = LinkedHashMap<String, DatabaseRowSyncRecord>()
        local?.rows?.forEach { rowMap[it.id] = it }
        remote.rows.forEach { rem ->
            val existing = rowMap[rem.id]
            when {
                existing == null -> rowMap[rem.id] = rem
                existing.isDeleted && rem.isDeleted ->
                    rowMap[rem.id] = when {
                        rem.updatedAt > existing.updatedAt -> rem
                        rem.updatedAt < existing.updatedAt -> existing
                        compareRowContent(rem, existing) >= 0 -> rem
                        else -> existing
                    }
                existing.isDeleted ->
                    rowMap[rem.id] = existing.copy(updatedAt = maxOf(existing.updatedAt, rem.updatedAt))
                rem.isDeleted ->
                    rowMap[rem.id] = rem.copy(updatedAt = maxOf(existing.updatedAt, rem.updatedAt))
                rem.updatedAt > existing.updatedAt -> rowMap[rem.id] = rem
                rem.updatedAt == existing.updatedAt && compareRowContent(rem, existing) > 0 -> rowMap[rem.id] = rem
            }
        }
        val mergedUpdatedAt = maxOf(local?.updatedAt ?: 0L, remote.updatedAt)
        val mergedMetaUpdatedAt = listOfNotNull(local?.metaUpdatedAt, remote.metaUpdatedAt).maxOrNull()
        val createdAt = when {
            local == null -> remote.createdAt
            local.createdAt <= 0L -> remote.createdAt
            remote.createdAt <= 0L -> local.createdAt
            else -> minOf(local.createdAt, remote.createdAt)
        }
        return MergedDatabaseResult(
            id = base.id,
            name = base.name,
            icon = base.icon,
            colorHex = base.colorHex,
            folderId = base.folderId,
            schema = mergedSchema,
            views = sanitizedViews,
            showInCalendar = base.showInCalendar,
            isDeleted = base.isDeleted || (local?.isDeleted == true) || remote.isDeleted,
            createdAt = createdAt,
            updatedAt = mergedUpdatedAt,
            rows = rowMap.values.toList(),
            metaUpdatedAt = mergedMetaUpdatedAt,
            deletedViewIds = allDeletedViews - mergedViewsById.keys
        )
    }

    fun mergeRecurrenceSpecs(local: RecurrenceSpec, remote: RecurrenceSpec): RecurrenceSpec {
        if (local.rule == remote.rule && local.rule != RecurrenceRule.NONE) {
            val hasTimestamp = local.untilUpdatedAt != null || remote.untilUpdatedAt != null
            val (untilEpochDay, untilUpdatedAt) = if (hasTimestamp) {
                val lTs = local.untilUpdatedAt ?: 0L
                val rTs = remote.untilUpdatedAt ?: 0L
                when {
                    lTs > rTs -> local.untilEpochDay to local.untilUpdatedAt
                    rTs > lTs -> remote.untilEpochDay to remote.untilUpdatedAt
                    else -> listOfNotNull(local.untilEpochDay, remote.untilEpochDay).minOrNull() to local.untilUpdatedAt
                }
            } else {
                listOfNotNull(local.untilEpochDay, remote.untilEpochDay).minOrNull() to null
            }
            val excludedEpochDays = (local.excludedEpochDays + remote.excludedEpochDays).let { all ->
                if (untilEpochDay != null) all.filterTo(linkedSetOf()) { it <= untilEpochDay } else all
            }
            return RecurrenceSpec(local.rule, untilEpochDay, excludedEpochDays, untilUpdatedAt)
        }
        return remote
    }

    fun mergeCalendarEvents(
        local: List<CalendarEventSyncRecord>,
        remote: List<CalendarEventSyncRecord>
    ): List<CalendarEventSyncRecord> {
        val merged = LinkedHashMap<String, CalendarEventSyncRecord>()
        local.forEach { merged[it.id] = it }
        remote.forEach { rem ->
            val existing = merged[rem.id]
            if (existing == null) {
                merged[rem.id] = rem
            } else {
                val winner = when {
                    rem.updatedAt > existing.updatedAt -> rem
                    rem.updatedAt < existing.updatedAt -> existing
                    compareCalendarEventContent(rem, existing) >= 0 -> rem
                    else -> existing
                }
                val maxUpdatedAt = maxOf(existing.updatedAt, rem.updatedAt)
                merged[rem.id] = when {
                    existing.isDeleted || rem.isDeleted ->
                        (if (rem.isDeleted) rem else existing).copy(isDeleted = true, updatedAt = maxUpdatedAt)
                    else -> {
                        val localSpec = RecurrenceSpec.parse(existing.recurrenceRule)
                        val remoteSpec = RecurrenceSpec.parse(rem.recurrenceRule)
                        if (localSpec.rule != RecurrenceRule.NONE && localSpec.rule == remoteSpec.rule) {
                            val mergedSpec = if (existing.startDateEpochDay == rem.startDateEpochDay) {
                                mergeRecurrenceSpecs(localSpec, remoteSpec)
                            } else {
                                val winnerSpec = if (winner === rem) remoteSpec else localSpec
                                val filteredExcluded = (localSpec.excludedEpochDays + remoteSpec.excludedEpochDays)
                                    .filterTo(linkedSetOf()) { day ->
                                        day >= winner.startDateEpochDay &&
                                            (winnerSpec.untilEpochDay == null || day <= winnerSpec.untilEpochDay)
                                    }
                                RecurrenceSpec(
                                    winnerSpec.rule,
                                    winnerSpec.untilEpochDay,
                                    filteredExcluded,
                                    winnerSpec.untilUpdatedAt
                                )
                            }
                            winner.copy(
                                recurrenceRule = mergedSpec.encode(),
                                updatedAt = maxUpdatedAt
                            )
                        } else {
                            winner
                        }
                    }
                }
            }
        }
        return merged.values.toList()
    }

    fun effectiveCalculationFor(
        property: DatabaseProperty,
        view: SavedDatabaseView
    ): ColumnCalculation {
        return view.columnCalculations[property.id]
            ?: if (property.type == PropertyType.NUMBER) ColumnCalculation.SUM else ColumnCalculation.NONE
    }

    fun computeColumnCalculation(
        rows: List<RowModel>,
        property: DatabaseProperty,
        calculation: ColumnCalculation,
        schema: DatabaseSchema? = null
    ): CalculationResult? {
        if (calculation == ColumnCalculation.NONE) return null

        val nonEmptyCount = rows.count { row -> isCellNonEmpty(row, property, schema) }
        val totalCount = rows.size
        val emptyCount = totalCount - nonEmptyCount

        val numericValues = if (property.type == PropertyType.NUMBER) {
            rows.mapNotNull { it.props[property.id]?.number }.sorted()
        } else {
            emptyList()
        }

        val valueText = when (calculation) {
            ColumnCalculation.NONE -> return null
            ColumnCalculation.COUNT_ALL -> totalCount.toString()
            ColumnCalculation.COUNT_VALUES -> nonEmptyCount.toString()
            ColumnCalculation.COUNT_EMPTY -> emptyCount.toString()
            ColumnCalculation.SUM -> if (numericValues.isEmpty()) "0" else formatNumber(numericValues.sum())
            ColumnCalculation.AVERAGE -> if (numericValues.isEmpty()) "—" else formatNumber(numericValues.average())
            ColumnCalculation.MIN -> numericValues.firstOrNull()?.let { formatNumber(it) } ?: "—"
            ColumnCalculation.MAX -> numericValues.lastOrNull()?.let { formatNumber(it) } ?: "—"
            ColumnCalculation.MEDIAN -> {
                if (numericValues.isEmpty()) {
                    "—"
                } else {
                    val mid = numericValues.size / 2
                    val median = if (numericValues.size % 2 == 1) {
                        numericValues[mid]
                    } else {
                        (numericValues[mid - 1] + numericValues[mid]) / 2.0
                    }
                    formatNumber(median)
                }
            }
            ColumnCalculation.RANGE -> {
                if (numericValues.isEmpty()) "—"
                else formatNumber(numericValues.last() - numericValues.first())
            }
        }
        return CalculationResult(
            calculation = calculation,
            label = calculation.shortLabel,
            formattedValue = valueText
        )
    }

    private fun isCellNonEmpty(row: RowModel, prop: DatabaseProperty, schema: DatabaseSchema? = null): Boolean {
        val cell = row.props[prop.id]
        return when (prop.type) {
            PropertyType.TITLE -> row.title.isNotBlank()
            PropertyType.TEXT -> !cell?.text.isNullOrBlank()
            PropertyType.NUMBER -> cell?.number != null
            PropertyType.SELECT, PropertyType.STATUS -> !cell?.optionId.isNullOrBlank()
            PropertyType.MULTI_SELECT -> cell?.optionIds?.isNotEmpty() == true
            PropertyType.DATE -> cell?.dateEpochDay != null
            PropertyType.DUE_COUNTDOWN -> if (schema != null) {
                resolveTargetDateEpochDay(row, prop, schema) != null
            } else {
                val targetId = prop.targetDatePropertyId
                if (targetId != null) row.props[targetId]?.dateEpochDay != null
                else cell?.dateEpochDay != null
            }
            PropertyType.CHECKBOX -> cell?.checkbox == true
            PropertyType.NOTEBOOK -> !cell?.notebookId.isNullOrBlank()
        }
    }

    /**
     * Converts Android CalendarContract all-day timestamps (stored in UTC with exclusive end)
     * into inclusive local epoch days. Also handles non-standard inclusive 23:59:59Z and 0-length ranges.
     */
    fun convertAllDayUtcRangeToEpochDays(beginMillisUtc: Long, endMillisUtc: Long): Pair<Long, Long> {
        val startDay = Instant.ofEpochMilli(beginMillisUtc).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
        val inclusiveEndMillis = (endMillisUtc - 1L).coerceAtLeast(beginMillisUtc)
        val inclusiveEnd = Instant.ofEpochMilli(inclusiveEndMillis).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay().coerceAtLeast(startDay)
        return startDay to inclusiveEnd
    }

    fun formatNumber(value: Double): String {
        return if (value % 1.0 == 0.0 && abs(value) < 1e12) {
            value.toLong().toString()
        } else {
            "%.2f".format(Locale.US, value).trimEnd('0').trimEnd('.')
        }
    }

    fun formatTimeMinutes(minutes: Int): String {
        val clamped = minutes.coerceIn(0, 1439)
        val h24 = clamped / 60
        val m = clamped % 60
        val amPm = if (h24 < 12) "AM" else "PM"
        val h12 = when {
            h24 == 0 -> 12
            h24 > 12 -> h24 - 12
            else -> h24
        }
        return "%d:%02d %s".format(Locale.US, h12, m, amPm)
    }

    fun formatEpochDay(epochDay: Long, includeYear: Boolean = true): String {
        val date = LocalDate.ofEpochDay(epochDay)
        return if (includeYear) date.format(dayFormatter) else date.format(shortDayFormatter)
    }
}

package com.noteit.app

import com.noteit.app.model.CellValue
import com.noteit.app.model.ColumnCalculation
import com.noteit.app.model.DatabaseFilterRule
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.DatabaseSortRule
import com.noteit.app.model.DateGroupGranularity
import com.noteit.app.model.DueUrgency
import com.noteit.app.model.FilterOperator
import com.noteit.app.model.NotionColor
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PropertyOption
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.RowModel
import com.noteit.app.model.StatusGroup
import com.noteit.app.model.TimelineEventItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlannerEngineTest {

    private val today = LocalDate.of(2026, 12, 22).toEpochDay()

    private val statusProp = DatabaseProperty(
        id = "p-status",
        name = "Status",
        type = PropertyType.STATUS,
        options = listOf(
            PropertyOption("s-todo", "Not started", NotionColor.GRAY, StatusGroup.TO_DO),
            PropertyOption("s-prog", "In progress", NotionColor.BLUE, StatusGroup.IN_PROGRESS),
            PropertyOption("s-done", "Done", NotionColor.GREEN, StatusGroup.COMPLETE)
        )
    )
    private val dateProp = DatabaseProperty("p-date", "Date", PropertyType.DATE)
    private val dueProp = DatabaseProperty("p-due", "Due", PropertyType.DUE_COUNTDOWN, targetDatePropertyId = "p-date")
    private val numProp = DatabaseProperty("p-num", "Score", PropertyType.NUMBER)
    private val tagProp = DatabaseProperty(
        id = "p-tags",
        name = "Tags",
        type = PropertyType.MULTI_SELECT,
        options = listOf(
            PropertyOption("t-a", "Alpha", NotionColor.BLUE),
            PropertyOption("t-b", "Beta", NotionColor.RED)
        )
    )
    private val cbProp = DatabaseProperty("p-cb", "Flag", PropertyType.CHECKBOX)
    private val nbProp = DatabaseProperty("p-nb", "Notebook", PropertyType.NOTEBOOK)
    private val titleProp = DatabaseProperty("p-title", "Name", PropertyType.TITLE)

    private val schema = DatabaseSchema(listOf(titleProp, statusProp, dateProp, dueProp, numProp, tagProp, cbProp, nbProp))

    @Test
    fun dueCountdown_coversAllCases() {
        assertEquals("No deadline", PlannerEngine.computeDueCountdown(null, today).label)
        assertEquals(DueUrgency.NONE, PlannerEngine.computeDueCountdown(null, today).urgency)

        assertEquals("Due", PlannerEngine.computeDueCountdown(today, today).label)
        assertEquals(DueUrgency.TODAY, PlannerEngine.computeDueCountdown(today, today).urgency)

        assertEquals("Tomorrow", PlannerEngine.computeDueCountdown(today + 1, today).label)
        assertEquals("5 days", PlannerEngine.computeDueCountdown(today + 5, today).label)
        assertEquals("Yesterday", PlannerEngine.computeDueCountdown(today - 1, today).label)
        assertEquals("3 days overdue", PlannerEngine.computeDueCountdown(today - 3, today).label)
    }

    @Test
    fun filters_workAcrossPropertyTypes() {
        val rows = listOf(
            RowModel("1", "db", "Alpha Task", mapOf(
                "p-status" to CellValue(optionId = "s-todo"),
                "p-num" to CellValue(number = 10.0),
                "p-tags" to CellValue(optionIds = listOf("t-a")),
                "p-cb" to CellValue(checkbox = true),
                "p-date" to CellValue(dateEpochDay = today),
                "p-nb" to CellValue(notebookId = "nb-1")
            )),
            RowModel("2", "db", "Beta Done", mapOf(
                "p-status" to CellValue(optionId = "s-done"),
                "p-num" to CellValue(number = 3.0),
                "p-tags" to CellValue(optionIds = listOf("t-b")),
                "p-cb" to CellValue(checkbox = false),
                "p-date" to CellValue(dateEpochDay = today + 15)
            ))
        )

        val activeOnly = PlannerEngine.applyFilters(
            rows, schema,
            listOf(DatabaseFilterRule(propertyId = "p-status", operator = FilterOperator.STATUS_GROUP_IS_NOT, value = StatusGroup.COMPLETE.name)),
            today
        )
        assertEquals(listOf("1"), activeOnly.map { it.id })

        val highScore = PlannerEngine.applyFilters(
            rows, schema,
            listOf(DatabaseFilterRule(propertyId = "p-num", operator = FilterOperator.GTE, numberValue = 5.0)),
            today
        )
        assertEquals(listOf("1"), highScore.map { it.id })

        val hasNotebook = PlannerEngine.applyFilters(
            rows, schema,
            listOf(DatabaseFilterRule(propertyId = "p-nb", operator = FilterOperator.IS_NOT_EMPTY)),
            today
        )
        assertEquals(listOf("1"), hasNotebook.map { it.id })

        val isToday = PlannerEngine.applyFilters(
            rows, schema,
            listOf(DatabaseFilterRule(propertyId = "p-date", operator = FilterOperator.DATE_IS_TODAY)),
            today
        )
        assertEquals(listOf("1"), isToday.map { it.id })
    }

    @Test
    fun grouping_byDateMonthAndSubGroups_works() {
        val dec = LocalDate.of(2026, 12, 15).toEpochDay()
        val jan = LocalDate.of(2027, 1, 10).toEpochDay()
        val rows = listOf(
            RowModel("1", "db", "Dec item", mapOf("p-date" to CellValue(dateEpochDay = dec), "p-tags" to CellValue(optionIds = listOf("t-a")))),
            RowModel("2", "db", "Jan item", mapOf("p-date" to CellValue(dateEpochDay = jan), "p-tags" to CellValue(optionIds = listOf("t-a", "t-b")))),
            RowModel("3", "db", "No date", emptyMap())
        )

        val monthGroups = PlannerEngine.groupRows(
            rows = rows,
            schema = schema,
            groupByPropertyId = "p-date",
            dateGranularity = DateGroupGranularity.MONTH,
            hideEmptyGroups = true,
            todayEpochDay = today
        )
        assertEquals(3, monthGroups.size)
        assertEquals("December 2026", monthGroups[0].label)
        assertEquals("January 2027", monthGroups[1].label)
        assertEquals("No Date", monthGroups[2].label)

        val multiSub = PlannerEngine.groupRows(
            rows = rows,
            schema = schema,
            groupByPropertyId = "p-tags",
            hideEmptyGroups = true,
            todayEpochDay = today
        )
        assertEquals(listOf("Alpha", "Beta", "No Tags"), multiSub.map { it.label })
        assertEquals(2, multiSub[0].rows.size)
        assertEquals(1, multiSub[1].rows.size)
    }

    @Test
    fun sorting_sortsByDateAscendingWithNullsLast() {
        val rows = listOf(
            RowModel("none", "db", "No Date", emptyMap()),
            RowModel("later", "db", "Later", mapOf("p-date" to CellValue(dateEpochDay = today + 10))),
            RowModel("soon", "db", "Soon", mapOf("p-date" to CellValue(dateEpochDay = today + 1)))
        )
        val sorted = PlannerEngine.applySorts(rows, schema, listOf(DatabaseSortRule("p-date", ascending = true)), today)
        assertEquals(listOf("soon", "later", "none"), sorted.map { it.id })
    }

    @Test
    fun recurrenceMonthly_clampsJan31ToFeb28() {
        val jan31 = LocalDate.of(2026, 1, 31).toEpochDay()
        val winStart = LocalDate.of(2026, 1, 1).toEpochDay()
        val winEnd = LocalDate.of(2026, 4, 30).toEpochDay()
        val occ = PlannerEngine.expandRecurrenceInWindow(jan31, jan31, RecurrenceRule.MONTHLY, winStart, winEnd)
        val dates = occ.map { LocalDate.ofEpochDay(it.first) }
        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2026, 3, 31),
                LocalDate.of(2026, 4, 30)
            ),
            dates
        )
    }

    @Test
    fun layoutTimedEvents_assignsSideBySideColumnsForOverlaps() {
        val items = listOf(
            TimelineEventItem("a", 540, 660), // 9:00 - 11:00
            TimelineEventItem("b", 600, 720), // 10:00 - 12:00 (overlaps a)
            TimelineEventItem("c", 780, 840)  // 13:00 - 14:00 (separate cluster)
        )
        val positioned = PlannerEngine.layoutTimedEvents(items).associateBy { it.id }
        assertEquals(2, positioned["a"]!!.columnCount)
        assertEquals(2, positioned["b"]!!.columnCount)
        assertTrue(positioned["a"]!!.columnIndex != positioned["b"]!!.columnIndex)
        assertEquals(1, positioned["c"]!!.columnCount)
        assertEquals(0, positioned["c"]!!.columnIndex)
    }

    @Test
    fun columnCalculations_computeAllModesAndEmptySafely() {
        val rowsOdd = listOf(
            RowModel("1", "db", "A", mapOf("p-num" to CellValue(number = 10.0))),
            RowModel("2", "db", "B", mapOf("p-num" to CellValue(number = 20.0))),
            RowModel("3", "db", "C", mapOf("p-num" to CellValue(number = 30.0))),
            RowModel("4", "db", "D", emptyMap())
        )
        assertEquals("60", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.SUM)!!.formattedValue)
        assertEquals("20", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.AVERAGE)!!.formattedValue)
        assertEquals("10", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.MIN)!!.formattedValue)
        assertEquals("30", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.MAX)!!.formattedValue)
        assertEquals("20", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.MEDIAN)!!.formattedValue)
        assertEquals("20", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.RANGE)!!.formattedValue)
        assertEquals("3", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.COUNT_VALUES)!!.formattedValue)
        assertEquals("1", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.COUNT_EMPTY)!!.formattedValue)
        assertEquals("4", PlannerEngine.computeColumnCalculation(rowsOdd, numProp, ColumnCalculation.COUNT_ALL)!!.formattedValue)

        // Even count median
        val rowsEven = listOf(
            RowModel("1", "db", "A", mapOf("p-num" to CellValue(number = 2.0))),
            RowModel("2", "db", "B", mapOf("p-num" to CellValue(number = 4.0))),
            RowModel("3", "db", "C", mapOf("p-num" to CellValue(number = 6.0))),
            RowModel("4", "db", "D", mapOf("p-num" to CellValue(number = 8.0)))
        )
        assertEquals("5", PlannerEngine.computeColumnCalculation(rowsEven, numProp, ColumnCalculation.MEDIAN)!!.formattedValue)

        // Empty list
        assertEquals("0", PlannerEngine.computeColumnCalculation(emptyList(), numProp, ColumnCalculation.SUM)!!.formattedValue)
        assertEquals("—", PlannerEngine.computeColumnCalculation(emptyList(), numProp, ColumnCalculation.AVERAGE)!!.formattedValue)
        assertEquals("—", PlannerEngine.computeColumnCalculation(emptyList(), numProp, ColumnCalculation.MIN)!!.formattedValue)
        assertEquals("0", PlannerEngine.computeColumnCalculation(emptyList(), numProp, ColumnCalculation.COUNT_ALL)!!.formattedValue)
    }

    @Test
    fun convertAllDayUtcRangeToEpochDays_treatsEndAsExclusive() {
        val dec22Utc = LocalDate.of(2026, 12, 22).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val dec23Utc = LocalDate.of(2026, 12, 23).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val dec25Utc = LocalDate.of(2026, 12, 25).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

        val single = PlannerEngine.convertAllDayUtcRangeToEpochDays(dec22Utc, dec23Utc)
        assertEquals(LocalDate.of(2026, 12, 22).toEpochDay(), single.first)
        assertEquals(LocalDate.of(2026, 12, 22).toEpochDay(), single.second)

        val multi = PlannerEngine.convertAllDayUtcRangeToEpochDays(dec22Utc, dec25Utc)
        assertEquals(LocalDate.of(2026, 12, 22).toEpochDay(), multi.first)
        assertEquals(LocalDate.of(2026, 12, 24).toEpochDay(), multi.second)
    }

    @Test
    fun recurrenceDailyAndWeekly_boundToSixMonthsByDefault() {
        val start = LocalDate.of(2026, 12, 25).toEpochDay()
        val sixMonthsLater = LocalDate.of(2027, 6, 25).toEpochDay()
        val farEnd = LocalDate.of(2027, 9, 1).toEpochDay()

        val weeklySpec = RecurrenceSpec.forNewEvent(RecurrenceRule.WEEKLY, start)
        assertEquals(sixMonthsLater, weeklySpec.untilEpochDay)
        val weeklyOcc = PlannerEngine.expandRecurrenceInWindow(start, start, weeklySpec, start, farEnd)
        assertEquals(start, weeklyOcc.first().first)
        assertEquals(sixMonthsLater, weeklyOcc.last().first)
        assertEquals(27, weeklyOcc.size)

        val dailySpec = RecurrenceSpec.forNewEvent(RecurrenceRule.DAILY, start)
        assertEquals(sixMonthsLater, dailySpec.untilEpochDay)
        val dailyOcc = PlannerEngine.expandRecurrenceInWindow(start, start, dailySpec, start, farEnd)
        assertEquals(start, dailyOcc.first().first)
        assertEquals(sixMonthsLater, dailyOcc.last().first)
        assertEquals((sixMonthsLater - start + 1).toInt(), dailyOcc.size)
    }

    @Test
    fun recurrenceSpec_roundTripsAndSupportsPartialDeletion() {
        val start = LocalDate.of(2026, 12, 25).toEpochDay()
        val week2 = start + 7L
        val week3 = start + 14L
        val week4 = start + 21L
        val windowEnd = LocalDate.of(2027, 8, 1).toEpochDay()

        val initial = RecurrenceSpec.forNewEvent(RecurrenceRule.WEEKLY, start)
        // Delete only week 2
        val afterSkipWeek2 = PlannerEngine.applyRecurringDelete(
            startEpochDay = start,
            endEpochDay = start,
            spec = initial,
            occurrenceStartEpochDay = week2,
            scope = RecurringDeleteScope.THIS_ONLY
        )!!
        val reparsed = RecurrenceSpec.parse(afterSkipWeek2.encode())
        assertEquals(afterSkipWeek2, reparsed)
        val occAfterSkip = PlannerEngine.expandRecurrenceInWindow(start, start, reparsed, start, week4).map { it.first }
        assertEquals(listOf(start, week3, week4), occAfterSkip)

        // Delete week 4 and all subsequent occurrences
        val afterTruncate = PlannerEngine.applyRecurringDelete(
            startEpochDay = start,
            endEpochDay = start,
            spec = reparsed,
            occurrenceStartEpochDay = week4,
            scope = RecurringDeleteScope.THIS_AND_FOLLOWING
        )!!
        val occAfterTruncate = PlannerEngine.expandRecurrenceInWindow(start, start, afterTruncate, start, windowEnd).map { it.first }
        assertEquals(listOf(start, week3), occAfterTruncate)

        // Deleting from the first occurrence onward deletes the whole series
        assertNull(
            PlannerEngine.applyRecurringDelete(
                startEpochDay = start,
                endEpochDay = start,
                spec = afterTruncate,
                occurrenceStartEpochDay = start,
                scope = RecurringDeleteScope.THIS_AND_FOLLOWING
            )
        )

        // Deleting the last remaining occurrences individually deletes the whole series
        val onlyWeek3Left = PlannerEngine.applyRecurringDelete(
            startEpochDay = start,
            endEpochDay = start,
            spec = afterTruncate,
            occurrenceStartEpochDay = start,
            scope = RecurringDeleteScope.THIS_ONLY
        )!!
        assertNull(
            PlannerEngine.applyRecurringDelete(
                startEpochDay = start,
                endEpochDay = start,
                spec = onlyWeek3Left,
                occurrenceStartEpochDay = week3,
                scope = RecurringDeleteScope.THIS_ONLY
            )
        )
    }

    @Test
    fun saturdayWeekBoundaries_groupAndFilterSaturdayThroughFriday() {
        // 2026-12-26 is Saturday, 2026-12-28 is Monday, 2027-01-01 is Friday
        val sat = LocalDate.of(2026, 12, 26)
        val mon = LocalDate.of(2026, 12, 28)
        val fri = LocalDate.of(2027, 1, 1)
        val nextSat = LocalDate.of(2027, 1, 2)

        assertEquals(0, (sat.dayOfWeek.value + 1) % 7)
        assertEquals(1, (LocalDate.of(2026, 12, 27).dayOfWeek.value + 1) % 7)
        assertEquals(2, (mon.dayOfWeek.value + 1) % 7)
        assertEquals(6, (fri.dayOfWeek.value + 1) % 7)

        val prop = DatabaseProperty(id = "d", name = "Date", type = PropertyType.DATE)
        val schema = DatabaseSchema(listOf(prop))
        val rows = listOf(
            RowModel("r-sat", "db", "Sat", mapOf("d" to CellValue(dateEpochDay = sat.toEpochDay()))),
            RowModel("r-fri", "db", "Fri", mapOf("d" to CellValue(dateEpochDay = fri.toEpochDay()))),
            RowModel("r-next-sat", "db", "NextSat", mapOf("d" to CellValue(dateEpochDay = nextSat.toEpochDay())))
        )

        val thisWeek = PlannerEngine.applyFilters(
            rows = rows,
            schema = schema,
            filters = listOf(DatabaseFilterRule(id = "f1", propertyId = "d", operator = FilterOperator.DATE_IS_THIS_WEEK)),
            todayEpochDay = mon.toEpochDay()
        )
        assertEquals(listOf("r-sat", "r-fri"), thisWeek.map { it.id })

        val weekGroups = PlannerEngine.groupRows(
            rows = rows,
            schema = schema,
            groupByPropertyId = "d",
            dateGranularity = DateGroupGranularity.WEEK,
            hideEmptyGroups = true,
            todayEpochDay = mon.toEpochDay()
        )
        assertEquals(2, weekGroups.size)
        assertEquals(listOf("r-sat", "r-fri"), weekGroups[0].rows.map { it.id })
        assertEquals(listOf("r-next-sat"), weekGroups[1].rows.map { it.id })
    }
}

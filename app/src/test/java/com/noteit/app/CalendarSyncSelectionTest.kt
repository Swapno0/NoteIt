package com.noteit.app

import com.noteit.app.data.repository.DeviceCalendarInfo
import com.noteit.app.ui.calendar.CalendarViewModel
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarSyncSelectionTest {

    private val primaryCal = DeviceCalendarInfo(
        id = 1L,
        displayName = "Personal",
        accountName = "user@gmail.com",
        accountType = "com.google",
        colorHex = "#4285F4",
        isGoogle = true,
        isPrimary = true,
        isWritable = true
    )

    private val holidaysCal = DeviceCalendarInfo(
        id = 2L,
        displayName = "Holidays",
        accountName = "user@gmail.com",
        accountType = "com.google",
        colorHex = "#0B8043",
        isGoogle = true,
        isPrimary = false,
        isWritable = false
    )

    private val workCal = DeviceCalendarInfo(
        id = 3L,
        displayName = "Work",
        accountName = "work@gmail.com",
        accountType = "com.google",
        colorHex = "#D50000",
        isGoogle = true,
        isPrimary = false,
        isWritable = true
    )

    private val allCalendars = listOf(primaryCal, holidaysCal, workCal)

    @Test
    fun visibleGoogleCalendarIdsFiltersHiddenCalendars() {
        assertEquals(
            setOf(1L, 2L, 3L),
            CalendarViewModel.visibleGoogleCalendarIds(allCalendars, emptySet())
        )

        val hidden = setOf(
            CalendarViewModel.googleCalendarLayerId(2L),
            CalendarViewModel.EVENTS_LAYER_ID
        )
        assertEquals(
            setOf(1L, 3L),
            CalendarViewModel.visibleGoogleCalendarIds(allCalendars, hidden)
        )
    }

    @Test
    fun visibleWritableGoogleCalendarsExcludesHiddenAndReadOnly() {
        val hidden = setOf(CalendarViewModel.googleCalendarLayerId(3L))
        val writableVisible = CalendarViewModel.visibleWritableGoogleCalendars(allCalendars, hidden)
        assertEquals(listOf(primaryCal), writableVisible)
    }

    @Test
    fun bulkGoogleVisibilityPreservesNoteItLayerSettings() {
        val initialHidden = setOf(CalendarViewModel.EVENTS_LAYER_ID, "db-tasks")
        val gcalLayerIds = allCalendars.map { CalendarViewModel.googleCalendarLayerId(it.id) }

        val afterHideAll = CalendarViewModel.applyLayerVisibility(
            currentHiddenIds = initialHidden,
            targetLayerIds = gcalLayerIds,
            visible = false
        )
        assertEquals(
            setOf(
                CalendarViewModel.EVENTS_LAYER_ID,
                "db-tasks",
                "gcal_1",
                "gcal_2",
                "gcal_3"
            ),
            afterHideAll
        )
        assertEquals(emptySet<Long>(), CalendarViewModel.visibleGoogleCalendarIds(allCalendars, afterHideAll))

        val afterShowAll = CalendarViewModel.applyLayerVisibility(
            currentHiddenIds = afterHideAll,
            targetLayerIds = gcalLayerIds,
            visible = true
        )
        assertEquals(initialHidden, afterShowAll)
        assertEquals(setOf(1L, 2L, 3L), CalendarViewModel.visibleGoogleCalendarIds(allCalendars, afterShowAll))
    }
}

package com.noteit.app

import com.noteit.app.model.CalendarEventSyncRecord
import com.noteit.app.model.DatabaseFactory
import com.noteit.app.model.DatabaseRowSyncRecord
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.RemoteDriveItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerSyncMergerTest {

    @Test
    fun filterRemoteAppDataNotebooks_excludesDatabasesAndCalendarFiles() {
        val items = listOf(
            RemoteDriveItem("1", "nb-1.noteit.gz", "application/gzip", null, 100L, false, "nb-1", "notebook"),
            RemoteDriveItem("2", "db_123.noteit.gz", "application/gzip", null, 100L, false, "123", DriveSyncPlanner.KIND_USER_DATABASE),
            RemoteDriveItem("3", "db_legacy.noteit.gz", "application/gzip", null, 100L, false, "legacy", null),
            RemoteDriveItem("4", DriveSyncPlanner.CALENDAR_EVENTS_GZ_FILE, "application/gzip", null, 100L, false, "cal", DriveSyncPlanner.KIND_CALENDAR_EVENTS),
            RemoteDriveItem("5", DriveSyncPlanner.FOLDERS_INDEX_GZ_FILE, "application/gzip", null, 100L, false, "idx", DriveSyncPlanner.KIND_FOLDERS_INDEX)
        )
        val filtered = DriveSyncPlanner.filterRemoteAppDataNotebooks(items)
        assertEquals(listOf("nb-1.noteit.gz"), filtered.map { it.name })
    }

    @Test
    fun mergeDatabaseBundles_keepsNewerRowsAndTombstones() {
        val bp = DatabaseFactory.createBlankDatabase("Tasks", id = "db-1")
        val local = UserDatabaseExportBundle(
            id = "db-1",
            name = "Tasks Old",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 100L,
            rows = listOf(
                DatabaseRowSyncRecord("r1", "db-1", "Local newer", updatedAt = 500L),
                DatabaseRowSyncRecord("r2", "db-1", "Will be deleted remotely", updatedAt = 200L)
            )
        )
        val remote = UserDatabaseExportBundle(
            id = "db-1",
            name = "Tasks Renamed",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 300L,
            rows = listOf(
                DatabaseRowSyncRecord("r1", "db-1", "Remote older", updatedAt = 300L),
                DatabaseRowSyncRecord("r2", "db-1", "Deleted", isDeleted = true, updatedAt = 400L),
                DatabaseRowSyncRecord("r3", "db-1", "Remote only", updatedAt = 350L)
            )
        )
        val merged = PlannerEngine.mergeDatabaseBundles(local, remote)
        assertEquals("Tasks Renamed", merged.name)
        val byId = merged.rows.associateBy { it.id }
        assertEquals("Local newer", byId["r1"]!!.title)
        assertTrue(byId["r2"]!!.isDeleted)
        assertEquals("Remote only", byId["r3"]!!.title)
    }

    @Test
    fun mergeCalendarEvents_keepsNewerByUpdatedAt() {
        val local = listOf(
            CalendarEventSyncRecord("e1", "Local Meeting", startDateEpochDay = 100, endDateEpochDay = 100, updatedAt = 500L)
        )
        val remote = listOf(
            CalendarEventSyncRecord("e1", "Old Remote", startDateEpochDay = 100, endDateEpochDay = 100, updatedAt = 200L),
            CalendarEventSyncRecord("e2", "New Event", startDateEpochDay = 101, endDateEpochDay = 101, isDeleted = true, updatedAt = 400L)
        )
        val merged = PlannerEngine.mergeCalendarEvents(local, remote).associateBy { it.id }
        assertEquals("Local Meeting", merged["e1"]!!.title)
        assertTrue(merged["e2"]!!.isDeleted)
    }
}

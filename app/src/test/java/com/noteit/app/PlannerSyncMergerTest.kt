package com.noteit.app

import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.model.CalendarEventSyncRecord
import com.noteit.app.model.CellValue
import com.noteit.app.model.DatabaseFactory
import com.noteit.app.model.DatabaseRowSyncRecord
import com.noteit.app.model.DatabaseSchema
import com.noteit.app.model.FolderSyncRecord
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.SavedDatabaseView
import com.noteit.app.model.UserDatabaseExportBundle
import com.noteit.app.sync.DriveSyncManager
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.RemoteDriveItem
import com.noteit.app.sync.SyncMetadataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
            RemoteDriveItem("5", DriveSyncPlanner.FOLDERS_INDEX_GZ_FILE, "application/gzip", null, 100L, false, "idx", DriveSyncPlanner.KIND_FOLDERS_INDEX),
            RemoteDriveItem("6", DriveSyncPlanner.databasePurgeFileName("db-gone"), "application/json", null, 100L, false, "db-gone", DriveSyncPlanner.KIND_DATABASE_PURGE)
        )
        val filtered = DriveSyncPlanner.filterRemoteAppDataNotebooks(items)
        assertEquals(listOf("nb-1.noteit.gz"), filtered.map { it.name })
    }

    @Test
    fun databasePurgeFileName_andParser_roundTrip() {
        val name = DriveSyncPlanner.databasePurgeFileName("db-42")
        assertEquals("db.db-42.PURGE.json", name)
        assertEquals(
            "db-42",
            DriveSyncPlanner.parseDatabasePurgeId(
                RemoteDriveItem("1", name, "application/json", null, 100L, false, null, null)
            )
        )
        assertEquals(
            "db-99",
            DriveSyncPlanner.parseDatabasePurgeId(
                RemoteDriveItem("2", "custom.json", "application/json", null, 100L, false, "db-99", DriveSyncPlanner.KIND_DATABASE_PURGE)
            )
        )
        assertNull(
            DriveSyncPlanner.parseDatabasePurgeId(
                RemoteDriveItem("3", name, "application/json", null, 100L, true, "db-42", DriveSyncPlanner.KIND_DATABASE_PURGE)
            )
        )
        assertNull(
            DriveSyncPlanner.parseDatabasePurgeId(
                RemoteDriveItem("4", "db_42.noteit.gz", "application/gzip", null, 100L, false, "42", DriveSyncPlanner.KIND_USER_DATABASE)
            )
        )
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
        assertEquals(listOf("r1", "r2", "r3"), merged.rows.map { it.id })
    }

    @Test
    fun mergeDatabaseBundles_usesMetaUpdatedAtSoRowEditsDoNotClobberSchemaOrName() {
        val bp = DatabaseFactory.createBlankDatabase("Old Name", id = "db-meta")
        val local = UserDatabaseExportBundle(
            id = "db-meta",
            name = "Renamed By Local",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 200L,
            metaUpdatedAt = 200L,
            rows = listOf(DatabaseRowSyncRecord("r1", "db-meta", "Old Row", updatedAt = 100L))
        )
        val remote = UserDatabaseExportBundle(
            id = "db-meta",
            name = "Old Name",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 900L,
            metaUpdatedAt = 100L,
            rows = listOf(DatabaseRowSyncRecord("r1", "db-meta", "Edited Row", updatedAt = 900L))
        )
        val merged = PlannerEngine.mergeDatabaseBundles(local, remote)
        assertEquals("Renamed By Local", merged.name)
        assertEquals(200L, merged.metaUpdatedAt)
        assertEquals(900L, merged.updatedAt)
        assertEquals("Edited Row", merged.rows.single().title)
    }

    @Test
    fun mergeDatabaseBundles_handlesMixedVersionMetaUpdatedAtCompatibility() {
        val bp = DatabaseFactory.createBlankDatabase("Base", id = "db-compat")
        val withMeta = UserDatabaseExportBundle(
            id = "db-compat",
            name = "New Client Rename",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 200L,
            metaUpdatedAt = 200L,
            rows = listOf(DatabaseRowSyncRecord("r1", "db-compat", "Row v1", updatedAt = 100L))
        )
        val legacyRowEdit = UserDatabaseExportBundle(
            id = "db-compat",
            name = "Old Client Name",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 999L,
            metaUpdatedAt = null,
            rows = listOf(DatabaseRowSyncRecord("r1", "db-compat", "Row v2", updatedAt = 999L))
        )
        val localNew = PlannerEngine.mergeDatabaseBundles(withMeta, legacyRowEdit)
        assertEquals("New Client Rename", localNew.name)
        assertEquals("Row v2", localNew.rows.single().title)
        assertEquals(200L, localNew.metaUpdatedAt)

        val remoteNew = PlannerEngine.mergeDatabaseBundles(legacyRowEdit, withMeta)
        assertEquals("New Client Rename", remoteNew.name)
        assertEquals("Row v2", remoteNew.rows.single().title)
        assertEquals(200L, remoteNew.metaUpdatedAt)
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

    @Test
    fun mergeCalendarEvents_unionsRecurringExclusionsAndKeepsEarlierUntil() {
        val localSpec = RecurrenceSpec(
            rule = RecurrenceRule.WEEKLY,
            untilEpochDay = 300L,
            excludedEpochDays = setOf(107L)
        )
        val remoteSpec = RecurrenceSpec(
            rule = RecurrenceRule.WEEKLY,
            untilEpochDay = 250L,
            excludedEpochDays = setOf(114L)
        )
        val local = listOf(
            CalendarEventSyncRecord(
                id = "rec-1",
                title = "Standup Updated",
                startDateEpochDay = 100L,
                endDateEpochDay = 100L,
                recurrenceRule = localSpec.encode(),
                updatedAt = 500L
            )
        )
        val remote = listOf(
            CalendarEventSyncRecord(
                id = "rec-1",
                title = "Standup",
                startDateEpochDay = 100L,
                endDateEpochDay = 100L,
                recurrenceRule = remoteSpec.encode(),
                updatedAt = 400L
            )
        )
        val mergedEvent = PlannerEngine.mergeCalendarEvents(local, remote).single()
        assertEquals("Standup Updated", mergedEvent.title)
        assertEquals(500L, mergedEvent.updatedAt)
        val mergedSpec = RecurrenceSpec.parse(mergedEvent.recurrenceRule)
        assertEquals(RecurrenceRule.WEEKLY, mergedSpec.rule)
        assertEquals(250L, mergedSpec.untilEpochDay)
        assertEquals(setOf(107L, 114L), mergedSpec.excludedEpochDays)
    }

    @Test
    fun mergeFolderSyncRecords_deletionsAreMonotoneRegardlessOfClockSkew() {
        val localDeleted = FolderEntity(
            id = "f1",
            name = "Old Folder",
            parentFolderId = null,
            colorHex = "#4F46E5",
            isDeleted = true,
            createdAt = 10L,
            updatedAt = 100L
        )
        val remoteActiveNewer = FolderSyncRecord(
            id = "f1",
            name = "Renamed With Fast Clock",
            parentFolderId = null,
            colorHex = "#4F46E5",
            isDeleted = false,
            createdAt = 10L,
            updatedAt = 999L
        )
        val localActiveNewer = FolderEntity(
            id = "f2",
            name = "Active With Fast Clock",
            parentFolderId = null,
            colorHex = "#4F46E5",
            isDeleted = false,
            createdAt = 10L,
            updatedAt = 999L
        )
        val remoteDeletedOlder = FolderSyncRecord(
            id = "f2",
            name = "Deleted Folder",
            parentFolderId = null,
            colorHex = "#4F46E5",
            isDeleted = true,
            createdAt = 10L,
            updatedAt = 100L
        )

        val merged = DriveSyncManager.mergeFolderSyncRecords(
            localFolders = listOf(localDeleted, localActiveNewer),
            remoteRecords = listOf(remoteActiveNewer, remoteDeletedOlder)
        )
        assertTrue(merged["f1"]!!.isDeleted)
        assertEquals(999L, merged["f1"]!!.updatedAt)
        assertTrue(merged["f2"]!!.isDeleted)
        assertEquals(999L, merged["f2"]!!.updatedAt)
    }

    @Test
    fun syncMetadataStore_helpersWorkPurely() {
        val raw = SyncMetadataStore.appendId(
            SyncMetadataStore.appendId(
                SyncMetadataStore.appendId(" \n", "db-1"),
                "db-1"
            ),
            "db-2"
        )
        assertEquals(setOf("db-1", "db-2"), SyncMetadataStore.parseIdSet(raw))
        assertEquals(listOf("db-1", "db-2"), raw.lines())

        assertFalse(SyncMetadataStore.hasRemoteRevisionChanged("id:5", "id:5", fallbackChanged = true))
        assertTrue(SyncMetadataStore.hasRemoteRevisionChanged("id:5", "id:6", fallbackChanged = false))
        assertTrue(SyncMetadataStore.hasRemoteRevisionChanged(null, "id:5", fallbackChanged = true))
        assertFalse(SyncMetadataStore.hasRemoteRevisionChanged(null, "id:5", fallbackChanged = false))

        assertTrue(SyncMetadataStore.shouldClearDirty(currentGeneration = 5L, expectedGeneration = 5L))
        assertFalse(SyncMetadataStore.shouldClearDirty(currentGeneration = 6L, expectedGeneration = 5L))

        assertEquals(201L, SyncMetadataStore.nextMonotonicTimestamp(now = 100L, previous = 200L))
        assertEquals(500L, SyncMetadataStore.nextMonotonicTimestamp(now = 500L, previous = 200L))
        assertEquals(100L, SyncMetadataStore.nextMonotonicTimestamp(now = 100L, previous = null))
    }

    @Test
    fun planCalendarSyncUpsert_protectsNewerEditsDeletionsAndMidSyncAdditions() {
        val localEdited = CalendarEventSyncRecord("e1", "Edited Locally", startDateEpochDay = 10, endDateEpochDay = 10, updatedAt = 500L)
        val incomingStale = CalendarEventSyncRecord("e1", "Stale Incoming", startDateEpochDay = 10, endDateEpochDay = 10, updatedAt = 300L)

        val localDeleted = CalendarEventSyncRecord("e2", "Deleted Locally", startDateEpochDay = 11, endDateEpochDay = 11, isDeleted = true, updatedAt = 500L)
        val incomingUndel = CalendarEventSyncRecord("e2", "Old Active", startDateEpochDay = 11, endDateEpochDay = 11, isDeleted = false, updatedAt = 300L)

        val remoteNew = CalendarEventSyncRecord("e3", "Remote New", startDateEpochDay = 12, endDateEpochDay = 12, updatedAt = 400L)
        val localAdded = CalendarEventSyncRecord("e4", "Added Mid-Sync", startDateEpochDay = 13, endDateEpochDay = 13, updatedAt = 450L)

        val protectedPlan = PlannerRepository.planCalendarSyncUpsert(
            existingLocal = listOf(localEdited, localDeleted, localAdded),
            mergedIncoming = listOf(incomingStale, incomingUndel, remoteNew)
        )
        assertEquals(listOf("e3"), protectedPlan.eventsToUpsert.map { it.id })
        assertTrue(protectedPlan.hasNewerOrAddedLocalEvents)

        val cleanLocal = CalendarEventSyncRecord("e1", "Same", startDateEpochDay = 10, endDateEpochDay = 10, updatedAt = 300L)
        val cleanPlan = PlannerRepository.planCalendarSyncUpsert(
            existingLocal = listOf(cleanLocal),
            mergedIncoming = listOf(incomingStale, remoteNew)
        )
        assertEquals(listOf("e1", "e3"), cleanPlan.eventsToUpsert.map { it.id })
        assertFalse(cleanPlan.hasNewerOrAddedLocalEvents)
    }

    @Test
    fun planDatabaseRowUpsert_keepsDirtyForNewLocalRowCreatedBeforeSyncedAt() {
        val r1Local = DatabaseRowSyncRecord("r1", "db-1", "Row 1", updatedAt = 100L)
        val r2MidSync = DatabaseRowSyncRecord("r2", "db-1", "Created Mid-Sync", updatedAt = 150L)
        val r1Incoming = DatabaseRowSyncRecord("r1", "db-1", "Row 1 Incoming", updatedAt = 200L)

        val addedPlan = PlannerRepository.planDatabaseRowUpsert(
            existingLocalRows = listOf(r1Local, r2MidSync),
            mergedIncomingRows = listOf(r1Incoming)
        )
        assertEquals(listOf("r1"), addedPlan.rowsToUpsert.map { it.id })
        assertTrue(addedPlan.hasNewerOrAddedLocalRow)

        val r1Newer = DatabaseRowSyncRecord("r1", "db-1", "Edited Locally", updatedAt = 600L)
        val r1Stale = DatabaseRowSyncRecord("r1", "db-1", "Stale Incoming", updatedAt = 300L)
        val editedPlan = PlannerRepository.planDatabaseRowUpsert(
            existingLocalRows = listOf(r1Newer),
            mergedIncomingRows = listOf(r1Stale)
        )
        assertTrue(editedPlan.rowsToUpsert.isEmpty())
        assertTrue(editedPlan.hasNewerOrAddedLocalRow)

        val cleanPlan = PlannerRepository.planDatabaseRowUpsert(
            existingLocalRows = listOf(r1Local),
            mergedIncomingRows = listOf(r1Incoming)
        )
        assertEquals(listOf("r1"), cleanPlan.rowsToUpsert.map { it.id })
        assertFalse(cleanPlan.hasNewerOrAddedLocalRow)
    }

    @Test
    fun deleteFolderDatabaseMetaTimestamp_beatsRemoteTieInMerge() {
        val bp = DatabaseFactory.createBlankDatabase("Notes DB", id = "db-folder")
        val bumpedMeta = SyncMetadataStore.nextMonotonicTimestamp(now = 100L, previous = 200L)
        assertEquals(201L, bumpedMeta)

        val local = UserDatabaseExportBundle(
            id = "db-folder",
            name = "Notes DB",
            folderId = null,
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 100L,
            metaUpdatedAt = bumpedMeta,
            rows = emptyList()
        )
        val remote = UserDatabaseExportBundle(
            id = "db-folder",
            name = "Notes DB",
            folderId = "deleted-folder",
            schema = bp.schema,
            views = bp.views,
            createdAt = 10L,
            updatedAt = 200L,
            metaUpdatedAt = 200L,
            rows = emptyList()
        )
        val merged = PlannerEngine.mergeDatabaseBundles(local, remote)
        assertNull(merged.folderId)
        assertEquals(201L, merged.metaUpdatedAt)
    }

    @Test
    fun strictPlannerDecodersThrowOnCorruptJsonAndAllowBlank() {
        assertEquals(DatabaseSchema(), PlannerSerializer.decodeSchemaStrict(""))
        assertEquals(emptyList<SavedDatabaseView>(), PlannerSerializer.decodeViewsStrict("   "))
        assertEquals(emptyMap<String, CellValue>(), PlannerSerializer.decodePropsStrict("{}"))
        assertEquals(emptyMap<String, CellValue>(), PlannerSerializer.decodePropsStrict(""))

        assertTrue(runCatching { PlannerSerializer.decodeSchemaStrict("{corrupt") }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { PlannerSerializer.decodeViewsStrict("{corrupt") }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { PlannerSerializer.decodePropsStrict("{corrupt") }.exceptionOrNull() is IllegalStateException)
    }
}
